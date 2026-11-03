#!/bin/sh
# Fetches the native X server for Android from a release of spizganed/meowtty-xvfb (MIT) and puts it into
# app/src/main/jniLibs/arm64-v8a of the app, or of the app folder in $1, as libmeowtty-xvfb.so: Android starts a
# program of an app only from its native library folder. The app starts it for the desktop (Userland.startNativeX).
# Needs curl and sha256sum.
set -eu
T=$(realpath "${1:-$(dirname "$0")/../app}")
TAG=v3
U=https://github.com/spizganed/meowtty-xvfb/releases/download/$TAG
F=Xvfb-meowtty-android-arm64
J=$T/src/main/jniLibs/arm64-v8a
W=$(mktemp -d)
curl -fsSL "$U/$F" -o "$W/$F"
curl -fsSL "$U/SHA256SUMS" -o "$W/SHA256SUMS"
(cd "$W" && grep " $F\$" SHA256SUMS | sha256sum -c --quiet)
mkdir -p "$J"
cp "$W/$F" "$J/libmeowtty-xvfb.so"
chmod 755 "$J/libmeowtty-xvfb.so"
rm -rf "$W"
ls -la "$J/libmeowtty-xvfb.so"
