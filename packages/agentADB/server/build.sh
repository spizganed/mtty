#!/bin/sh
# Builds the phone parts that pp embeds: pp/ppserve.jar (PpServe.java, Match.java) and pp/locked.dex (LockedDisplay.java).
# Needs javac and the Android SDK (android.jar, d8). Commit both files after a change.
set -eu
cd "$(dirname "$0")"
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/android-sdk}}
JAR=$(ls -d "$SDK"/platforms/android-*/android.jar | sort -V | tail -1)
D8=$(ls -d "$SDK"/build-tools/*/lib/d8.jar | sort -V | tail -1)
dex() { # MIN_API OUTPUT SOURCE...
  api=$1 out=$2; shift 2
  rm -rf build && mkdir build
  javac -source 11 -target 11 -nowarn -cp "$JAR" -d build "$@"
  java -cp "$D8" com.android.tools.r8.D8 --min-api "$api" --lib "$JAR" --output "$out" build/*.class
}
dex 28 ../pp/ppserve.jar PpServe.java Match.java
dex 34 build LockedDisplay.java # virtual devices came with Android 14
mv build/classes.dex ../pp/locked.dex
rm -rf build
echo "built pp/ppserve.jar and pp/locked.dex"
