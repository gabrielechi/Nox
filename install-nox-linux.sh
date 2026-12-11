#!/bin/bash
# Installs (or updates) NOX on Linux (x86-64) for the current user, straight from the terminal, without root:
#
#     curl -fsSL https://raw.githubusercontent.com/gabrielechi/Nox/main/install-nox-linux.sh | bash
#
# Uninstall:
#
#     curl -fsSL https://raw.githubusercontent.com/gabrielechi/Nox/main/install-nox-linux.sh | bash -s -- --uninstall
#
# The script asks the GitHub API for the newest published release of gabrielechi/Nox that carries
# NOX-Linux-x64.tar.gz, downloads it, checks it against the SHA-256 digest published by GitHub (or the .sha256
# file of the same release), and installs it:
#   ~/.local/share/nox/                                        the application (self-contained, no .NET needed)
#   ~/.local/bin/nox                                           link to start it from a terminal
#   ~/.local/share/applications/com.gabrielechi.nox.desktop     entry in the applications menu
#   ~/.local/share/icons/hicolor/256x256/apps/com.gabrielechi.nox.png
# Settings and chats in ~/.local/share/NOX are never touched. The .deb package and the AppImage of the same
# release are alternatives that do not need this script.
#
# The script itself lives in the root of the main branch of gabrielechi/Nox (the command above). A copy is also
# attached to each release, because NOX downloads it from there when it updates itself
# (src/Client.Linux/Platform/DesktopIntegration.Linux.cs): it has already downloaded and verified the archive,
# passes it with NOX_TAR_FILE/NOX_TAR_SHA256, installs over its own folder (NOX_INSTALL_DIR) and quits; the script
# waits for that process (NOX_WAIT_PID) to end first.
#
# Options (environment variables):
#   NOX_BASE_URL         downloads NOX-Linux-x64.tar.gz and its .sha256 from this HTTPS folder instead of the
#                        GitHub releases (e.g. a test server)
#   NOX_SKIP_CHECKSUM=1  with NOX_BASE_URL, installs even without a .sha256 file (not recommended)
#   NOX_NO_OPEN=1        does not start NOX at the end
#   NOX_INSTALL_DIR      installs the application into this folder instead of ~/.local/share/nox
#   NOX_TAR_FILE         installs this local archive instead of downloading it (needs NOX_TAR_SHA256)
#   NOX_TAR_SHA256       expected SHA-256 of NOX_TAR_FILE
#   NOX_WAIT_PID         waits for this process (the NOX being updated) to exit before installing
#   NOX_LOG              appends all output to this file
#   NOX_GUI=1            also shows errors as a desktop notification (no terminal when NOX starts the update)
#
# Everything lives inside main(), called on the last line: if the download of this script is
# cut short, bash runs nothing.

main() {
    set -euo pipefail

    local REPO="gabrielechi/Nox"
    local RELEASES_API="https://api.github.com/repos/$REPO/releases?per_page=30"
    local DOWNLOAD_PREFIX="https://github.com/$REPO/releases/download/"
    local LATEST_PREFIX="https://github.com/$REPO/releases/latest/download/"

    local ASSET="NOX-Linux-x64.tar.gz"
    local APP_ID="com.gabrielechi.nox"
    local DATA_HOME="${XDG_DATA_HOME:-$HOME/.local/share}"
    local DEST="${NOX_INSTALL_DIR:-$DATA_HOME/nox}"
    local BIN_LINK="$HOME/.local/bin/nox"
    local DESKTOP_FILE="$DATA_HOME/applications/$APP_ID.desktop"
    local ICON_FILE="$DATA_HOME/icons/hicolor/256x256/apps/$APP_ID.png"
    local MARKER=".nox-install"

    if [ -n "${NOX_LOG:-}" ]; then
        mkdir -p "$(dirname "$NOX_LOG")" && exec >>"$NOX_LOG" 2>&1
        echo "---- $(date '+%Y-%m-%d %H:%M:%S') install-nox-linux.sh ${1:-}"
    fi

    say()  { printf '\033[1;34m==>\033[0m %s\n' "$*"; }
    warn() { printf '\033[1;33mAttenzione:\033[0m %s\n' "$*" >&2; }
    die() {
        printf '\033[1;31mErrore:\033[0m %s\n' "$*" >&2
        if [ "${NOX_GUI:-}" = "1" ] && command -v notify-send >/dev/null 2>&1; then
            notify-send --app-name=NOX --icon="$APP_ID" "Aggiornamento di NOX non riuscito" "$*" >/dev/null 2>&1 || true
        fi
        exit 1
    }
    sha256_of() { sha256sum "$1" | awk '{print $1}'; }

    [ "$(uname -s)" = "Linux" ] || die "questo script funziona solo su Linux."
    case "$(uname -m)" in
        x86_64 | amd64) ;;
        *) die "NOX per Linux richiede un processore x86-64 (questo è $(uname -m))." ;;
    esac
    command -v curl >/dev/null 2>&1 || die "serve curl."
    command -v tar >/dev/null 2>&1 || die "serve tar."

    quit_running_nox() {
        # Only the NOX installed here: its executable is $DEST/NOX.
        local pids
        pids="$(pgrep -f "^$DEST/NOX( |$)" 2>/dev/null || true)"
        [ -n "$pids" ] || return 0
        say "Chiudo NOX in esecuzione..."
        # shellcheck disable=SC2086
        kill $pids 2>/dev/null || true
        local tries=0
        while [ "$tries" -lt 10 ]; do
            pgrep -f "^$DEST/NOX( |$)" >/dev/null 2>&1 || return 0
            sleep 0.5
            tries=$((tries + 1))
        done
        # shellcheck disable=SC2086
        kill -9 $pids 2>/dev/null || true
    }

    refresh_desktop() {
        if command -v update-desktop-database >/dev/null 2>&1; then
            update-desktop-database -q "$DATA_HOME/applications" 2>/dev/null || true
        fi
        if command -v gtk-update-icon-cache >/dev/null 2>&1; then
            gtk-update-icon-cache -q -t "$DATA_HOME/icons/hicolor" 2>/dev/null || true
        fi
    }

    if [ "${1:-}" = "--uninstall" ]; then
        if [ ! -f "$DEST/$MARKER" ]; then
            say "NOX non risulta installato in $DEST."
        else
            quit_running_nox
            rm -rf "${DEST:?}" || die "non riesco a rimuovere $DEST."
            say "Rimosso $DEST"
        fi
        [ ! -L "$BIN_LINK" ] || rm -f "$BIN_LINK"
        rm -f "$DESKTOP_FILE" "$ICON_FILE"
        refresh_desktop
        say "Le impostazioni e le chat restano in $DATA_HOME/NOX (cancellale a mano se non servono)."
        say "La password eventualmente salvata resta nel portachiavi di sistema (voce «NOX: …»)."
        return 0
    fi
    [ -z "${1:-}" ] || die "opzione sconosciuta: $1 (unica opzione: --uninstall)"

    local TMP
    TMP="$(mktemp -d -t nox-install.XXXXXXXX)"
    # shellcheck disable=SC2064
    trap "rm -rf '$TMP'" EXIT

    local TAR expected actual
    if [ -n "${NOX_TAR_FILE:-}" ]; then
        # Update started by NOX: the archive is already on disk, checked again here before installing.
        TAR="$NOX_TAR_FILE"
        [ -f "$TAR" ] || die "file di aggiornamento non trovato: $TAR"
        expected="$(printf '%s' "${NOX_TAR_SHA256:-}" | tr 'A-F' 'a-f')"
        [ "${#expected}" = 64 ] || die "manca lo SHA-256 atteso del file di aggiornamento (NOX_TAR_SHA256)."
        actual="$(sha256_of "$TAR")"
        [ "$expected" = "$actual" ] || die "lo SHA-256 del file di aggiornamento non corrisponde. Aggiornamento annullato."
        say "SHA-256 verificato."
    else
        local URL SUM_URL DIGEST="" TAG="latest" KIND="tar"
        if [ -n "${NOX_BASE_URL:-}" ]; then
            # Test server: a plain HTTPS folder with the archive and its .sha256.
            local BASE_URL="${NOX_BASE_URL%/}"
            case "$BASE_URL" in
                https://*) ;;
                *) die "l'indirizzo di download deve essere HTTPS: $BASE_URL" ;;
            esac
            URL="$BASE_URL/$ASSET"
            SUM_URL="$BASE_URL/$ASSET.sha256"
        else
            # GitHub: newest published release (not draft, not pre-release) that carries the Linux archive, or a
            # zip with it inside (NOX-Linux-<version>.zip, uploaded by hand: NOX-Linux-x64.tar.gz and its .sha256
            # in a folder). The digest computed by GitHub comes from the API; the API is read with Python when
            # there is one, otherwise the "latest" release and its .sha256 file are used.
            say "Cerco l'ultima versione per Linux..."
            URL="$LATEST_PREFIX$ASSET"
            SUM_URL="$LATEST_PREFIX$ASSET.sha256"
            if command -v python3 >/dev/null 2>&1 &&
                curl -fsSL --proto '=https' --tlsv1.2 -H 'Accept: application/vnd.github+json' \
                    -A 'NOX-Install-Script' -o "$TMP/releases.json" "$RELEASES_API"; then
                local found
                found="$(python3 -I -c '
import json, re, sys
releases = json.load(open(sys.argv[1], encoding="utf-8"))
asset, prefix = sys.argv[2], sys.argv[3]
for release in releases:
    if release.get("draft") or release.get("prerelease"):
        continue
    files = {a.get("name"): a for a in release.get("assets") or []
             if str(a.get("browser_download_url", "")).startswith(prefix)}
    kind, name = "tar", asset
    if asset not in files:
        bundles = sorted(n for n in files if re.fullmatch(r"NOX-Linux-[0-9A-Za-z.]+\.zip", n or ""))
        if not bundles:
            continue
        kind, name = "zip", bundles[-1]
    digest = re.fullmatch(r"sha256:([0-9a-fA-F]{64})", files[name].get("digest") or "")
    total = files.get(name + ".sha256")
    print(release.get("tag_name", ""))
    print(files[name]["browser_download_url"])
    print(digest.group(1).lower() if digest else "")
    print(total["browser_download_url"] if total else "")
    print(kind)
    break
' "$TMP/releases.json" "$ASSET" "$DOWNLOAD_PREFIX")" || die "risposta di GitHub non leggibile."
                [ -n "$found" ] || die "nessuna release pubblicata di $REPO contiene $ASSET."
                { IFS= read -r TAG; IFS= read -r URL; IFS= read -r DIGEST; IFS= read -r SUM_URL; IFS= read -r KIND; } <<<"$found" || true
            else
                warn "API di GitHub non disponibile (o python3 assente): uso l'ultima release e il suo file .sha256."
            fi
            case "$URL" in
                "$DOWNLOAD_PREFIX"* | "$LATEST_PREFIX"*) ;;
                *) die "indirizzo di download inatteso: $URL" ;;
            esac
        fi

        if [ -n "$DIGEST" ]; then
            expected="$DIGEST"
        elif [ -n "${SUM_URL:-}" ] && curl -fsSL --proto '=https' --tlsv1.2 -o "$TMP/$ASSET.sha256" "$SUM_URL"; then
            expected="$(awk '{print tolower($1); exit}' "$TMP/$ASSET.sha256")"
        elif [ -n "${NOX_BASE_URL:-}" ] && [ "${NOX_SKIP_CHECKSUM:-}" = "1" ]; then
            warn "nessun file $ASSET.sha256: installo senza verificare l'integrità (NOX_SKIP_CHECKSUM=1)."
            expected=""
        else
            die "la release $TAG non pubblica lo SHA-256 di $ASSET: installazione annullata."
        fi
        [ -z "$expected" ] || [ "${#expected}" = 64 ] || die "SHA-256 atteso non valido per la release $TAG."

        local DOWNLOADED="$TMP/download"
        say "Scarico NOX $TAG..."
        curl -fL --proto '=https' --tlsv1.2 --progress-bar -o "$DOWNLOADED" "$URL" || die "download non riuscito da $URL"
        if [ -n "$expected" ]; then
            actual="$(sha256_of "$DOWNLOADED")"
            [ "$expected" = "$actual" ] || die "lo SHA-256 dell'archivio non corrisponde: file corrotto o manomesso. Installazione annullata."
            say "SHA-256 verificato."
        fi

        TAR="$TMP/$ASSET"
        if [ "${KIND:-tar}" = "zip" ]; then
            # The zip carries the archive and its .sha256: both are taken out and checked against each other.
            mkdir "$TMP/zip"
            if command -v unzip >/dev/null 2>&1; then
                unzip -q -j -o "$DOWNLOADED" "*/$ASSET" "*/$ASSET.sha256" -d "$TMP/zip" \
                    || die "lo zip non contiene $ASSET e $ASSET.sha256."
            else
                python3 -I -c '
import os, sys, zipfile
names = {sys.argv[3], sys.argv[3] + ".sha256"}
with zipfile.ZipFile(sys.argv[1]) as bundle:
    for info in bundle.infolist():
        base = os.path.basename(info.filename)
        if base in names and not info.is_dir():
            with bundle.open(info) as source, open(os.path.join(sys.argv[2], base), "wb") as target:
                target.write(source.read())
' "$DOWNLOADED" "$TMP/zip" "$ASSET" || die "lo zip è danneggiato."
            fi
            if [ ! -f "$TMP/zip/$ASSET" ] || [ ! -f "$TMP/zip/$ASSET.sha256" ]; then
                die "lo zip non contiene $ASSET e $ASSET.sha256."
            fi
            expected="$(awk '{print tolower($1); exit}' "$TMP/zip/$ASSET.sha256")"
            actual="$(sha256_of "$TMP/zip/$ASSET")"
            if [ "${#expected}" != 64 ] || [ "$expected" != "$actual" ]; then
                die "lo SHA-256 di $ASSET nello zip non corrisponde. Installazione annullata."
            fi
            mv "$TMP/zip/$ASSET" "$TAR"
            rm -f "$DOWNLOADED"
        else
            mv "$DOWNLOADED" "$TAR"
        fi
    fi

    say "Estraggo..."
    mkdir "$TMP/x"
    tar -xzf "$TAR" -C "$TMP/x" --no-same-owner || die "l'archivio è danneggiato."
    local SRC="$TMP/x/NOX"
    [ -f "$SRC/NOX" ] || die "l'archivio non contiene NOX/NOX."

    local PARENT
    PARENT="$(dirname "$DEST")"
    mkdir -p "$PARENT" || die "non riesco a creare $PARENT."
    [ -w "$PARENT" ] || die "non ho i permessi per scrivere in $PARENT."
    if [ -e "$DEST" ] && [ ! -f "$DEST/$MARKER" ]; then
        die "$DEST esiste ma non è un'installazione di NOX: scegli un'altra cartella con NOX_INSTALL_DIR."
    fi

    # Prepare the new folder next to the old one, so the swap below is two renames.
    local NEW="$DEST.new-$$" OLD="$DEST.old-$$"
    rm -rf "$NEW" "$OLD"
    cp -a "$SRC" "$NEW" || { rm -rf "$NEW"; die "non riesco a copiare NOX in $PARENT."; }
    chmod 755 "$NEW/NOX"
    printf 'installed-by=install-nox-linux.sh\n' >"$NEW/$MARKER"

    if [ -n "${NOX_WAIT_PID:-}" ]; then
        say "Attendo la chiusura di NOX (processo $NOX_WAIT_PID)..."
        local waited=0
        while kill -0 "$NOX_WAIT_PID" 2>/dev/null; do
            [ "$waited" -lt 120 ] || { rm -rf "$NEW"; die "NOX non si è chiuso: aggiornamento annullato."; }
            sleep 0.5
            waited=$((waited + 1))
        done
    else
        quit_running_nox
    fi

    if [ -d "$DEST" ]; then
        say "Sostituisco la versione già installata..."
        mv "$DEST" "$OLD" || { rm -rf "$NEW"; die "non riesco a sostituire la versione in $DEST."; }
    fi
    if ! mv "$NEW" "$DEST"; then
        [ -d "$OLD" ] && mv "$OLD" "$DEST"
        rm -rf "$NEW"
        die "non riesco a installare NOX in $DEST."
    fi
    rm -rf "$OLD"
    [ -z "${NOX_TAR_FILE:-}" ] || rm -f "$NOX_TAR_FILE"

    # Menu entry, icon and the "nox" command.
    mkdir -p "$(dirname "$DESKTOP_FILE")" "$(dirname "$ICON_FILE")" "$(dirname "$BIN_LINK")"
    cp "$DEST/$APP_ID.png" "$ICON_FILE"
    sed "s|^Exec=.*|Exec=\"$DEST/NOX\"|" "$DEST/$APP_ID.desktop" >"$DESKTOP_FILE"
    if [ ! -e "$BIN_LINK" ] || [ -L "$BIN_LINK" ]; then
        ln -sfn "$DEST/NOX" "$BIN_LINK"
    else
        warn "$BIN_LINK esiste già e non è un collegamento: non lo modifico."
    fi
    refresh_desktop

    local VERSION
    VERSION="$(cat "$DEST/VERSION" 2>/dev/null || echo '?')"
    say "NOX $VERSION installato in $DEST"
    say "Lo trovi nel menu delle applicazioni; da terminale: nox"
    case ":$PATH:" in
        *":$HOME/.local/bin:"*) ;;
        *) warn "$HOME/.local/bin non è nel PATH: il comando «nox» funzionerà dopo averlo aggiunto." ;;
    esac

    if [ "${NOX_NO_OPEN:-}" != "1" ] && [ -n "${DISPLAY:-}${WAYLAND_DISPLAY:-}" ]; then
        (cd "$HOME" && setsid "$DEST/NOX" >/dev/null 2>&1 &) || warn "avvia NOX dal menu delle applicazioni."
    fi
}

main "$@"
