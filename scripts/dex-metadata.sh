#!/bin/sh
# Copies the dex metadata of the release build next to its APK and prints their paths (docs/RELEASES.md).
# Usage: sh scripts/dex-metadata.sh <apk path without .apk>
#   <base>.dm is for Android 12 and newer (API 31+), <base>-api28.dm for Android 9 to 11 (API 28 to 30).
# The in-app updater installs the one for its Android next to the APK, so Android compiles the app at the install.
set -eu
BASE=$1
DIR=app/build/outputs/apk/release
META=$DIR/output-metadata.json
for row in $(jq -r '.baselineProfiles[] | "\(.minApi):\(.baselineProfiles[0])"' "$META"); do
  min=${row%%:*}; file=$DIR/${row#*:}
  if [ "$min" -ge 31 ]; then out=$BASE.dm; else out=$BASE-api28.dm; fi
  cp "$file" "$out"
  echo "$out"
done
