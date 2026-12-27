#!/bin/sh
# Fetches libdoosha.so (48 kHz TTS) into jniLibs.
# Fetches sherpa-onnx (speech to text of the debug build) into app/libs, only its arm64 part.
# The release build uses ai.moonshine:moonshine-voice from Maven Central. The models download on demand (SpeechModel.kt).
# Needs curl, sha256sum, unzip and zip.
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
A=https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar
SUM_A=0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087
curl -fsSL "$A" -o "$W/a.aar"
printf '%s  %s\n' "$SUM_A" "$W/a.aar" | sha256sum -c --quiet
zip -qd "$W/a.aar" 'jni/x86*' 'jni/armeabi*'
mkdir -p "$T/libs"
mv "$W/a.aar" "$T/libs/sherpa-onnx.aar"
rm -rf "$W" "$T/src/main/assets/speech/vad.onnx"
ls -la "$T/src/main/jniLibs/arm64-v8a/libdoosha.so" "$T/libs/sherpa-onnx.aar"
