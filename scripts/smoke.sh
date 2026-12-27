#!/bin/sh
# Starts the release build on a hidden screen of this phone before a release: R8 can break a start that no debug build shows
# (docs/RELEASES.md). It installs the build under an id of its own beside the real app, lets it load what is found by name
# (app/src/smoke), opens it, and removes it. A crash or an empty screen stops the release.
# Usage: sh scripts/smoke.sh [--keep]   --keep leaves the app installed, for a longer test by hand.
# Needs: adb to this phone, pp (agentADB), aapt2, the release key. It leaves the smoke build in app/build: build the real APK after it.
set -eu
cd "$(dirname "$0")/.."
ID=com.spizganed.mtty.smoke
APK=app/build/outputs/apk/release/mtty-release.apk
export PP_PKG=$ID PP_SESSION=smoke
sh gradlew -q assembleRelease -PmttySmoke
AAPT=$(ls "${ANDROID_HOME:-$HOME/android-sdk}"/build-tools/*/aapt2 | tail -1)
[ "$("$AAPT" dump packagename "$APK")" = "$ID" ] || { echo "smoke: $APK is not the smoke build" >&2; exit 1; }
adb install -r "$APK" >/dev/null
end() {
  pp display off >/dev/null 2>&1 || true
  [ "${KEEP:-}" ] || adb uninstall $ID >/dev/null 2>&1 || true
}
[ "${1:-}" = "--keep" ] && KEEP=1
trap end EXIT
fail() {
  echo "smoke: $1" >&2
  adb logcat -d -s AndroidRuntime:E DEBUG:F SelfTest | tail -40 >&2
  exit 1
}
adb logcat -c
pp display hidden --open >/dev/null || fail "it does not open"
adb shell am broadcast -n $ID/com.spizganed.mtty.SelfTest >/dev/null
i=0
until adb logcat -d -s SelfTest | grep -q 'SelfTest: '; do
  i=$((i + 1))
  [ $i -lt 30 ] || fail "no answer of the self test"
  sleep 1
done
adb logcat -d -s SelfTest | grep -q 'SelfTest: ok' || fail "the self test failed"
pp texts | grep -q . || fail "the first screen is empty"
if adb logcat -d -s AndroidRuntime:E | grep -q "Process: $ID"; then fail "it crashed"; fi
adb shell pidof $ID >/dev/null || fail "it is not running"
echo "smoke: ok"
