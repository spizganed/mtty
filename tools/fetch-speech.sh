#!/bin/sh
# Fetches the speech engines of voice mode: sherpa-onnx for Android (Apache-2.0) into app/libs, Silero VAD (MIT) into assets,
# and libdoosha.so (48 kHz TTS) into jniLibs. The app downloads the speech and voice models on demand (SpeechModel.kt).
# Needs curl and sha256sum.
set -eu
T=$(realpath "${1:-$(dirname "$0")/../app}")
R=https://github.com/k2-fsa/sherpa-onnx/releases/download
D=https://github.com/spizganed/doosha/releases/download/v4.0.0/doosha.apk
SUM_A=0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087
SUM_V=c36d490aff5ab924ca6c7aeec4d8f6bd3d22db6fa17611b9c5b17eae58ac3a20
SUM_D=324b59ad8cff0377ed4d65168bd6f061c2b7ec62e00a9590cc717ccd618bc124
W=$(mktemp -d)
curl -fsSL "$R/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar" -o "$W/a"
curl -fsSL "$R/asr-models/silero_vad.int8.onnx" -o "$W/v"
curl -fsSL -r 61128704-61181271 "$D" -o "$W/d"
printf '%s  %s\n' "$SUM_A" "$W/a" "$SUM_V" "$W/v" "$SUM_D" "$W/d" | sha256sum -c --quiet
mkdir -p "$T/libs" "$T/src/main/assets/speech" "$T/src/main/jniLibs/arm64-v8a"
cp "$W/a" "$T/libs/sherpa-onnx.aar"
cp "$W/v" "$T/src/main/assets/speech/vad.onnx"
cp "$W/d" "$T/src/main/jniLibs/arm64-v8a/libdoosha.so"
chmod 755 "$T/src/main/jniLibs/arm64-v8a/libdoosha.so"
rm -rf "$W"
ls -la "$T/libs/sherpa-onnx.aar" "$T/src/main/assets/speech/vad.onnx" "$T/src/main/jniLibs/arm64-v8a/libdoosha.so"
