#!/bin/sh
# Fetches the native X server for Android and the JNI library that shares the screen buffer with it, from a release of
# spizganed/mtty-xvfb (MIT). Puts them into app/src/main/jniLibs/arm64-v8a of the app, or of the app folder in $1, as
# libmtty-xvfb.so and libmtty-xbuf.so: Android starts a program of an app only from its native library folder.
# The app starts the server for the desktop (Userland.startNativeX).
# The hashes are those of the release $TAG: change them with it. A list from the release itself would accept changed files.
# Needs curl and sha256sum.
set -eu
T=$(realpath "${1:-$(dirname "$0")/../app}")
TAG=v6
SUM_F=f8fafdad3c9b0bd3afb61b854982c13dd5edea197e04ff36a4b5241077e10844
SUM_L=1fe94df90d8471c7877234c3c8a71452ccf90452a3129ddc450c0db64223e9cb
U=https://github.com/spizganed/mtty-xvfb/releases/download/$TAG
F=Xvfb-mtty-android-arm64
J=$T/src/main/jniLibs/arm64-v8a
W=$(mktemp -d)
L=libmtty-xbuf-android-arm64.so
for f in $F $L; do curl -fsSL "$U/$f" -o "$W/$f"; done
printf '%s  %s\n' "$SUM_F" "$W/$F" "$SUM_L" "$W/$L" | sha256sum -c --quiet
mkdir -p "$J"
cp "$W/$F" "$J/libmtty-xvfb.so"
cp "$W/$L" "$J/libmtty-xbuf.so"
chmod 755 "$J/libmtty-xvfb.so" "$J/libmtty-xbuf.so"
rm -rf "$W"
ls -la "$J/libmtty-xvfb.so" "$J/libmtty-xbuf.so"
