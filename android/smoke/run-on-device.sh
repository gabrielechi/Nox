#!/usr/bin/env bash
# The published APK on the connected device (adb): installed from nothing, then PublishedApkTest drives it.
#
#   run-on-device.sh <app.apk> <smoke.apk> <server as the device sees it> <output folder>
#
# The output folder gets the test's output, screenshots (steps/ along the way, published-apk.png at the end) and the
# log of the device.
set -euo pipefail

apk=$1
smoke_apk=$2
server=$3
out=$4
app=com.gabrielechi.nox
mkdir -p "$out"

adb uninstall "$app" > /dev/null 2>&1 || true
adb shell rm -rf /data/local/tmp/nox-smoke
adb install -r "$apk"
adb install -r "$smoke_apk"
adb shell pm grant "$app" android.permission.POST_NOTIFICATIONS
adb logcat -c || true

# am instrument exits 0 even when the test fails: the verdict is in its output.
adb shell am instrument -w -e noxServer "$server" -e appPackage "$app" \
  com.gabrielechi.nox.smoke/androidx.test.runner.AndroidJUnitRunner | tee "$out/instrumentation.txt"

adb exec-out screencap -p > "$out/published-apk.png" || true
adb pull /data/local/tmp/nox-smoke "$out/steps" > /dev/null 2>&1 || true
adb logcat -d > "$out/logcat.txt" || true

grep -q '^OK (1 test)' "$out/instrumentation.txt" || { echo "::error::the published APK failed on the device"; exit 1; }
