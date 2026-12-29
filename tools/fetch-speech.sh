#!/bin/sh
# Fetches sherpa-onnx (speech to text) into app/libs, only its arm64 part. The models download on demand (SpeechModel.kt).
# Needs curl, sha256sum, unzip and zip.
set -eu
T=$(realpath "${1:-$(dirname "$0")/../app}")
W=$(mktemp -d)
A=https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar
SUM_A=0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087
curl -fsSL "$A" -o "$W/a.aar"
printf '%s  %s\n' "$SUM_A" "$W/a.aar" | sha256sum -c --quiet
zip -qd "$W/a.aar" 'jni/x86*' 'jni/armeabi*'
mkdir -p "$T/libs"
mv "$W/a.aar" "$T/libs/sherpa-onnx.aar"
rm -rf "$W" "$T/src/main/assets/speech/vad.onnx"
ls -la "$T/libs/sherpa-onnx.aar"
