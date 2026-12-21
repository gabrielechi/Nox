#!/usr/bin/env bash
# Downloads the APK from its public address, as the button of noxft.it does, until it is the one just published.
#
#   check-online.sh <folder of prepare-site.sh>
set -euo pipefail

expected=$(cut -d ' ' -f 1 "$1/NOX-Android.apk.sha256")
url=$(jq -er .url "$1/android.json")
work=$(mktemp -d)
trap 'rm -rf "${work:?}"' EXIT

for _ in $(seq 30); do
  if curl --fail --silent --show-error --location --output "$work/online.apk" "$url" &&
    [ "$(sha256sum "$work/online.apk" | cut -d ' ' -f 1)" = "$expected" ]; then
    echo "Online: $url"
    exit 0
  fi
  sleep 10
done
echo "::error::$url does not serve the APK just published."
exit 1
