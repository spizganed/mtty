#!/bin/sh
# Fetches the speech engine of voice mode: the sherpa-onnx library for Android (Apache-2.0) into app/libs, and its small voice
# detector (Silero VAD, MIT) into the assets. The app downloads the speech model itself (SpeechModel.kt).
# Needs curl and sha256sum.
set -eu
T=$(realpath "${1:-$(dirname "$0")/../app}")
R=https://github.com/k2-fsa/sherpa-onnx/releases/download
SUM_A=0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087
SUM_V=c36d490aff5ab924ca6c7aeec4d8f6bd3d22db6fa17611b9c5b17eae58ac3a20
W=$(mktemp -d)
curl -fsSL "$R/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar" -o "$W/a"
curl -fsSL "$R/asr-models/silero_vad.int8.onnx" -o "$W/v"
printf '%s  %s\n' "$SUM_A" "$W/a" "$SUM_V" "$W/v" | sha256sum -c --quiet
mkdir -p "$T/libs" "$T/src/main/assets/speech"
cp "$W/a" "$T/libs/sherpa-onnx.aar"
cp "$W/v" "$T/src/main/assets/speech/vad.onnx"
rm -rf "$W"
ls -la "$T/libs/sherpa-onnx.aar" "$T/src/main/assets/speech/vad.onnx"
