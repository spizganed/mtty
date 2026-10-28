# Task: build a calculator Android app

Write a simple calculator app. Build it. Install it over adb. Start it.

## Requirements
- One screen. Digits 0-9, + - × ÷, =, C, decimal point.
- Division by zero shows "Error". No crash.
- Kotlin or Java. Package `bench.calc`. App name "Calc".

## Environment
- Work only in `~/bench/calc/app`.
- SDK: `ANDROID_HOME=$HOME/android-sdk`. Platform: `android-37.0`. Build tools: `37.0.0`. `aapt2` and `java` are on PATH.
- Gradle wrapper example: `~/QuickBuds/gradlew`. Build with `sh ./gradlew assembleDebug --offline`.
- If Gradle fails, build the APK by hand with `aapt2`, `javac`, `d8` and `apksigner` from build-tools.
- Device: run `adb devices`. Use the device that shows `device`.
- Install: `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
- Start: `adb shell am start -n bench.calc/.MainActivity`.
- Check: `adb shell uiautomator dump` or `adb exec-out screencap -p > shot.png`.

## Done when
`adb shell pm list packages | grep bench.calc` prints the package, and the app opens.
