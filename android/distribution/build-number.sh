#!/usr/bin/env bash
# The build number of the checked out commit: how many commits changed the app since android/version.txt was last
# written. Gradle adds it to the last number of the version (-Pnox.build), so every push that changes the app is a
# newer version, and the same commit always gives the same one. Needs the whole history (checkout with fetch-depth 0).
#
# Everything in android/ counts except what does not end up in the APK: a folder added later counts by default.
set -euo pipefail
cd "$(dirname "$0")/../.."

if [ "$(git rev-parse --is-shallow-repository)" = true ]; then
  echo "build-number.sh needs the whole git history: this clone is shallow." >&2
  exit 1
fi

since=$(git log -1 --format=%H -- android/version.txt)
if [ -z "$since" ]; then
  echo "android/version.txt has no commit yet." >&2
  exit 1
fi

git rev-list --count "$since..HEAD" -- android \
  ':(exclude)android/distribution' ':(exclude)android/smoke' ':(exclude)android/interop' ':(exclude)android/tools' \
  ':(exclude)android/docs' ':(exclude,glob)android/*/src/test/**' ':(exclude,glob)android/*/src/androidTest/**'
