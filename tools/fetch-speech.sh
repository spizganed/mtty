#!/bin/sh
# Fetches libdoosha.so (48 kHz TTS) into jniLibs.
# Speech-to-text uses ai.moonshine:moonshine-voice from Maven Central, and models download on demand (SpeechModel.kt).
# Needs curl and sha256sum.
set -eu
T=$(realpath "${1:-$(dirname "$0")/../app}")
D=https://github.com/spizganed/doosha/releases/download/v4.0.0/doosha.apk
SUM_D=324b59ad8cff0377ed4d65168bd6f061c2b7ec62e00a9590cc717ccd618bc124
W=$(mktemp -d)
curl -fsSL -r 61128704-61181271 "$D" -o "$W/d"
printf '%s  %s\n' "$SUM_D" "$W/d" | sha256sum -c --quiet
mkdir -p "$T/src/main/jniLibs/arm64-v8a"
cp "$W/d" "$T/src/main/jniLibs/arm64-v8a/libdoosha.so"
chmod 755 "$T/src/main/jniLibs/arm64-v8a/libdoosha.so"
rm -rf "$W" "$T/libs/sherpa-onnx.aar" "$T/src/main/assets/speech/vad.onnx"
ls -la "$T/src/main/jniLibs/arm64-v8a/libdoosha.so"
