#!/usr/bin/env bash
# The published APK on a phone and on a tablet held in both ways: the running emulator (adb) takes each size and
# run-on-device.sh does the whole path again, new account, loading page, chats, with the real keyboard. Fails when a
# sign-in button ends up under the keyboard or anything else in PublishedApkTest does not hold there.
#
#   device-look.sh <app.apk> <smoke.apk> <server as the device sees it> <output folder>
#
# The output folder gets a folder per device with what run-on-device.sh writes, and <device>.mp4, the path filmed with
# the animations on.
set -euo pipefail

apk=$1
smoke_apk=$2
server=$3
out=$4
here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$out"

animations() {
  for setting in window_animation_scale transition_animation_scale animator_duration_scale; do
    adb shell settings put global "$setting" "$1"
  done
}

restore() {
  adb shell wm size reset
  adb shell wm density reset
  animations 0
}
trap restore EXIT

adb shell settings put secure show_ime_with_hard_keyboard 1
animations 1

failed=0
look() {
  local name=$1 size=$2 density=$3
  echo "== $name: $size at $density dpi"
  adb shell wm size "$size"
  adb shell wm density "$density"
  sleep 5
  adb shell rm -f /sdcard/nox-look.mp4
  adb shell screenrecord --time-limit 170 --bit-rate 6000000 /sdcard/nox-look.mp4 &
  local recorder=$!
  bash "$here/run-on-device.sh" "$apk" "$smoke_apk" "$server" "$out/$name" || failed=1
  adb shell pkill -INT screenrecord || true
  wait "$recorder" || true
  sleep 1
  adb pull /sdcard/nox-look.mp4 "$out/$name.mp4" > /dev/null || true
}

look phone 1080x2400 420
look tablet 1600x2560 320
look tablet-sideways 2560x1600 320

exit "$failed"
