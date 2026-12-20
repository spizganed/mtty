#!/bin/sh
# Builds server/ppserve.jar (a dex jar for app_process) from PpServe.java. Needs javac and the Android SDK (android.jar, d8).
set -eu
cd "$(dirname "$0")"
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/android-sdk}}
JAR=$(ls -d "$SDK"/platforms/android-*/android.jar | sort -V | tail -1)
D8=$(ls -d "$SDK"/build-tools/*/lib/d8.jar | sort -V | tail -1)
rm -rf build && mkdir build
javac -source 11 -target 11 -nowarn -cp "$JAR" -d build PpServe.java
java -cp "$D8" com.android.tools.r8.D8 --min-api 28 --lib "$JAR" --output ppserve.jar build/*.class
rm -rf build
echo "built $(pwd)/ppserve.jar"
