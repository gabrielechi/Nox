#!/bin/bash
# Builds NOX for Linux (x86-64, self-contained: no .NET needed on the target) into publish/NOX-Linux-x64/:
#
#   NOX-Linux-x64.tar.gz (+ .sha256)   the folder NOX/, installed per user by install-nox-linux.sh, which also
#                                     updates it (copied here too, because releases carry it)
#   nox_<version>_amd64.deb           /opt/nox, /usr/bin/nox, menu entry and icon (needs dpkg-deb)
#   NOX-Linux-x64.AppImage            one file that runs anywhere (needs appimagetool; skipped when it is
#                                     missing, unless NOX_REQUIRE_APPIMAGE=1)
#
# Run from any folder, on Linux: bash src/Client.Linux/packaging/build-packages.sh
# Environment: APPIMAGETOOL (path of appimagetool), NOX_REQUIRE_APPIMAGE=1 (fail without it).
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../../.." && pwd)"
PROJECT="$ROOT/src/Client.Linux/Client.Linux.csproj"
OUT="$ROOT/publish/NOX-Linux-x64"
APP_ID="com.gabrielechi.nox"
ICON="$ROOT/src/Client.MacOS/Assets/NoxAppIcon.png"
VERSION="$(sed -n 's:.*<Version>\(.*\)</Version>.*:\1:p' "$PROJECT" | head -1 | tr -d '\r')"
[ -n "$VERSION" ] || { echo "No <Version> in $PROJECT" >&2; exit 1; }

rm -rf "$OUT"
mkdir -p "$OUT"
APP="$OUT/NOX"

echo "==> dotnet publish (linux-x64, $VERSION)"
dotnet publish "$PROJECT" -c Release -r linux-x64 --self-contained true \
    -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=false -p:DebugType=none \
    -o "$APP"
rm -f "$APP"/*.pdb "$APP"/*.dbg
cp "$ICON" "$APP/$APP_ID.png"
cp "$HERE/$APP_ID.desktop" "$APP/$APP_ID.desktop"
printf '%s\n' "$VERSION" >"$APP/VERSION"
chmod 755 "$APP/NOX"

# ---------------------------------------------------------------- tar.gz
echo "==> NOX-Linux-x64.tar.gz"
tar -C "$OUT" --owner=0 --group=0 --numeric-owner -czf "$OUT/NOX-Linux-x64.tar.gz" NOX
(cd "$OUT" && sha256sum NOX-Linux-x64.tar.gz >NOX-Linux-x64.tar.gz.sha256)
cp "$ROOT/install-nox-linux.sh" "$OUT/install-nox-linux.sh"

# ---------------------------------------------------------------- .deb
if command -v dpkg-deb >/dev/null 2>&1; then
    DEB_NAME="nox_${VERSION}_amd64.deb"
    echo "==> $DEB_NAME"
    DEB="$OUT/deb"
    mkdir -p "$DEB/DEBIAN" "$DEB/opt" "$DEB/usr/bin" "$DEB/usr/share/applications" \
        "$DEB/usr/share/icons/hicolor/256x256/apps"
    cp -a "$APP" "$DEB/opt/nox"
    ln -s /opt/nox/NOX "$DEB/usr/bin/nox"
    sed 's|^Exec=.*|Exec=/opt/nox/NOX|' "$HERE/$APP_ID.desktop" >"$DEB/usr/share/applications/$APP_ID.desktop"
    cp "$ICON" "$DEB/usr/share/icons/hicolor/256x256/apps/$APP_ID.png"
    SIZE="$(du -sk "$DEB/opt" "$DEB/usr" | awk '{s += $1} END {print s}')"
    # ICU: the package names change with each distribution release (Debian 11-13, Ubuntu 20.04-25.10).
    cat >"$DEB/DEBIAN/control" <<EOF
Package: nox
Version: $VERSION
Architecture: amd64
Maintainer: gabrielechi <252227157+gabrielechi@users.noreply.github.com>
Installed-Size: $SIZE
Depends: libc6 (>= 2.27), libgcc-s1, libstdc++6, zlib1g, libssl3 | libssl1.1, libicu78 | libicu77 | libicu76 | libicu75 | libicu74 | libicu73 | libicu72 | libicu71 | libicu70 | libicu69 | libicu68 | libicu67 | libicu66, libfontconfig1, libx11-6, libice6, libsm6
Recommends: libsecret-1-0, xdg-utils
Section: net
Priority: optional
Homepage: https://github.com/gabrielechi/Nox
Description: End-to-end encrypted chat and file transfer
 NOX is a one-to-one chat and file transfer client with end-to-end
 encryption and post-quantum key agreement and signatures (ML-KEM-768,
 ML-DSA-65). It works with any NOX server, including a self-hosted one.
EOF
    cat >"$DEB/DEBIAN/postinst" <<'EOF'
#!/bin/sh
set -e
command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database -q /usr/share/applications || true
command -v gtk-update-icon-cache >/dev/null 2>&1 && gtk-update-icon-cache -q -t /usr/share/icons/hicolor || true
exit 0
EOF
    cp "$DEB/DEBIAN/postinst" "$DEB/DEBIAN/postrm"
    chmod 755 "$DEB/DEBIAN/postinst" "$DEB/DEBIAN/postrm"
    dpkg-deb --root-owner-group -Zxz --build "$DEB" "$OUT/$DEB_NAME" >/dev/null
    rm -rf "$DEB"
else
    echo "dpkg-deb not found: no .deb" >&2
fi

# ---------------------------------------------------------------- AppImage
TOOL="${APPIMAGETOOL:-$(command -v appimagetool || true)}"
if [ -n "$TOOL" ]; then
    echo "==> NOX-Linux-x64.AppImage"
    DIR="$OUT/NOX.AppDir"
    mkdir -p "$DIR/usr/lib" "$DIR/usr/share/applications" "$DIR/usr/share/icons/hicolor/256x256/apps"
    cp -a "$APP" "$DIR/usr/lib/nox"
    cp "$HERE/$APP_ID.desktop" "$DIR/$APP_ID.desktop"
    cp "$HERE/$APP_ID.desktop" "$DIR/usr/share/applications/$APP_ID.desktop"
    cp "$ICON" "$DIR/$APP_ID.png"
    cp "$ICON" "$DIR/usr/share/icons/hicolor/256x256/apps/$APP_ID.png"
    ln -s "$APP_ID.png" "$DIR/.DirIcon"
    cat >"$DIR/AppRun" <<'EOF'
#!/bin/sh
HERE="$(dirname "$(readlink -f "$0")")"
exec "$HERE/usr/lib/nox/NOX" "$@"
EOF
    chmod 755 "$DIR/AppRun"
    ARCH=x86_64 APPIMAGE_EXTRACT_AND_RUN=1 "$TOOL" --no-appstream "$DIR" "$OUT/NOX-Linux-x64.AppImage" >/dev/null
    rm -rf "$DIR"
elif [ "${NOX_REQUIRE_APPIMAGE:-}" = "1" ]; then
    echo "appimagetool not found (set APPIMAGETOOL)" >&2
    exit 1
else
    echo "appimagetool not found: no AppImage" >&2
fi

echo "==> $OUT"
ls -la "$OUT"
