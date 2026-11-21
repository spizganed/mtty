#!/bin/sh
# Fetches the native X server for Android and the JNI library that shares the screen buffer with it, from a release of
# spizganed/mtty-xvfb (MIT). Puts them into app/src/main/jniLibs/arm64-v8a of the app, or of the app folder in $1, as
# libmtty-xvfb.so and libmtty-xbuf.so: Android starts a program of an app only from its native library folder.
# The app starts the server for the desktop (Userland.startNativeX).
# Needs curl and sha256sum.
set -eu
T=$(realpath "${1:-$(dirname "$0")/../app}")
TAG=v6
U=https://github.com/spizganed/mtty-xvfb/releases/download/$TAG
F=Xvfb-mtty-android-arm64
J=$T/src/main/jniLibs/arm64-v8a
W=$(mktemp -d)
L=libmtty-xbuf-android-arm64.so
curl -fsSL "$U/SHA256SUMS" -o "$W/SHA256SUMS"
for f in $F $L; do
  curl -fsSL "$U/$f" -o "$W/$f"
  (cd "$W" && grep " $f\$" SHA256SUMS | sha256sum -c --quiet)
done
mkdir -p "$J"
cp "$W/$F" "$J/libmtty-xvfb.so"
cp "$W/$L" "$J/libmtty-xbuf.so"
chmod 755 "$J/libmtty-xvfb.so" "$J/libmtty-xbuf.so"
rm -rf "$W"
ls -la "$J/libmtty-xvfb.so" "$J/libmtty-xbuf.so"
