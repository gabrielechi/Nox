#!/usr/bin/env bash
# From the release APK that passed on the emulator to the folder that GitHub Pages serves. The Android button of
# noxft.it points to NOX-Android.apk there: the address never changes, the file is always the latest version. The app
# reads android.json, published together with the APK, to offer a newer version.
#
#   prepare-site.sh <tested.apk> <output folder>
#
# Environment:
#   NOX_KEYSTORE_BASE64, NOX_KEYSTORE_PASSWORD   the release key (PKCS12, alias nox)
#   NOX_SITE                                     address of the published folder, without the final slash
#   ANDROID_HOME                                 SDK with build-tools 36.0.0
#
# Writes publish=true|false to $GITHUB_OUTPUT: false when this version is already online, or when the repository does
# not have the release key. An APK signed with any other key is refused, because Android would not install it over NOX.
set -euo pipefail

apk=$1
out=$2
here=$(cd "$(dirname "$0")" && pwd)
tools="$ANDROID_HOME/build-tools/36.0.0"
app=com.gabrielechi.nox

finish() {
  echo "publish=$1" >> "${GITHUB_OUTPUT:-/dev/null}"
  echo "$2" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
  exit 0
}
fail() {
  echo "::error::$1"
  exit 1
}

badging=$("$tools/aapt2" dump badging "$apk" | sed -n 1p)
field() { sed -n "s/.* $1='\([^']*\)'.*/\1/p" <<< "$badging"; }
package=$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<< "$badging")
version=$(field versionName)
code=$(field versionCode)
[ "$package" = "$app" ] || fail "The APK is $package instead of $app."
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && "$code" =~ ^[0-9]+$ ]] || fail "Unexpected version: '$version' ($code)."

work=$(mktemp -d)
trap 'rm -rf "${work:?}"' EXIT

# What is online now. 404 means nothing yet; any other failure stops here instead of publishing blindly.
status=$(curl --silent --show-error --location --retry 5 --output "$work/online.json" --write-out '%{http_code}' \
  "$NOX_SITE/android.json")
case "$status" in
  200) online=$(jq -er .versionCode "$work/online.json") ;;
  404) online=0 ;;
  *) fail "$NOX_SITE/android.json answered $status." ;;
esac
[ "$code" -ne "$online" ] || finish false "NOX for Android $version is already online: nothing to publish."
[ "$code" -gt "$online" ] || fail "NOX for Android $version ($code) is older than the one online ($online): raise android/version.txt."

if [ -z "${NOX_KEYSTORE_BASE64:-}" ] || [ -z "${NOX_KEYSTORE_PASSWORD:-}" ]; then
  echo "::warning::The release key is missing (secrets NOX_KEYSTORE_BASE64 and NOX_KEYSTORE_PASSWORD)."
  finish false "NOX for Android $version was not published: the repository does not have the release key."
fi

mkdir -p "$out"
(umask 077 && base64 --decode --ignore-garbage <<< "$NOX_KEYSTORE_BASE64" > "$work/release.jks")
# A pasted secret can end with a line break, which is not part of the password.
NOX_KEYSTORE_PASSWORD=$(tr -d '\r\n' <<< "$NOX_KEYSTORE_PASSWORD")
export NOX_KEYSTORE_PASSWORD
"$tools/apksigner" sign --ks "$work/release.jks" --ks-pass env:NOX_KEYSTORE_PASSWORD --ks-key-alias nox \
  --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
  --out "$out/NOX-Android.apk" "$apk"

certificate=$("$tools/apksigner" verify --print-certs "$out/NOX-Android.apk" |
  sed -n 's/^.*certificate SHA-256 digest: //p' | sort -u)
[ "$certificate" = "$(cat "$here/certificate.sha256")" ] || fail "The APK is not signed with the NOX key: $certificate."

sha256=$(sha256sum "$out/NOX-Android.apk" | cut -d ' ' -f 1)
echo "$sha256  NOX-Android.apk" > "$out/NOX-Android.apk.sha256"
jq -n --arg versionName "$version" --argjson versionCode "$code" --arg sha256 "$sha256" \
  --arg url "$NOX_SITE/NOX-Android.apk" --arg commit "${GITHUB_SHA:-}" \
  '{versionCode: $versionCode, versionName: $versionName, url: $url, sha256: $sha256, commit: $commit}' \
  > "$out/android.json"
cp "$here/index.html" "$out/index.html"

finish true "NOX for Android $version: $NOX_SITE/NOX-Android.apk (SHA-256 $sha256)"
