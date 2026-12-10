#!/usr/bin/env bash
# How NOX opens on the connected device (adb), filmed: the splash screen and the first screen, with the system in the
# dark and in the light theme. Videos are <out>/<name>-<theme>.mp4 (and frames <name>-<theme>-NN.png when ffmpeg is
# installed); with "launcher" also a screenshot of the list of apps (<name>-apps.png).
#
#   startup-look.sh <app.apk> <name> <output folder> [package] [launcher]
#
# With a debuggable APK (package ending in .debug) it also films the splash when Notte is picked inside NOX while the
# system is light: from Android 13 the next launch must open dark ("picked-dark").
set -euo pipefail

apk=$1
name=$2
out=$3
app=${4:-com.gabrielechi.nox}
launcher=${5:-}
activity="$app/com.gabrielechi.nox.MainActivity"
video=/sdcard/nox-start.mp4
mkdir -p "$out"

adb uninstall "$app" > /dev/null 2>&1 || true
adb install -r "$apk" > /dev/null
adb shell pm grant "$app" android.permission.POST_NOTIFICATIONS || true

# The emulator of the workflow runs without animations: the splash screen and its exit need them.
animations() {
  for setting in window_animation_scale transition_animation_scale animator_duration_scale; do
    adb shell settings put global "$setting" "$1"
  done
}
animations 1

night() {
  adb shell cmd uimode night "$1" > /dev/null
  sleep 2
}

# Cold start of the app, filmed for 4 seconds.
film() {
  local label=$1
  adb shell am force-stop "$app"
  adb shell input keyevent KEYCODE_HOME
  sleep 2
  adb shell rm -f "$video"
  adb shell screenrecord --time-limit 4 "$video" &
  local recorder=$!
  sleep 1
  adb shell am start -W -n "$activity" > /dev/null
  wait "$recorder" || true
  adb pull "$video" "$out/$name-$label.mp4" > /dev/null
  if command -v ffmpeg > /dev/null; then
    ffmpeg -loglevel error -y -i "$out/$name-$label.mp4" -vf "fps=10,scale=360:-2" "$out/$name-$label-%02d.png"
  fi
}

night yes
film dark
night no
film light

if [[ $app == *.debug ]]; then
  # Notte picked in NOX's settings, system light: the first launch reads it and keeps the dark splash for the next.
  adb shell am force-stop "$app"
  printf '%s\n' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>" '<map>' \
    '    <string name="theme">Dark</string>' '</map>' > "$out/nox_settings.xml"
  adb push "$out/nox_settings.xml" /data/local/tmp/nox_settings.xml > /dev/null
  adb shell "cat /data/local/tmp/nox_settings.xml | run-as $app sh -c 'mkdir -p shared_prefs && cat > shared_prefs/nox_settings.xml'"
  adb shell am start -W -n "$activity" > /dev/null
  sleep 3
  film picked-dark
fi

if [[ $launcher == launcher ]]; then
  size=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1)
  width=${size%x*}
  height=${size#*x}
  adb shell input keyevent KEYCODE_HOME
  sleep 1
  adb shell input swipe $((width / 2)) $((height * 4 / 5)) $((width / 2)) $((height / 5)) 300
  sleep 2
  adb exec-out screencap -p > "$out/$name-apps.png"
  adb shell input keyevent KEYCODE_HOME
fi

animations 0
night no
