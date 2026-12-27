# android: build, install and test Android apps

- adb sees this phone as `emulator-5554`. It is not an emulator: `adb install` installs on this phone.
- No device in `adb devices`: always-on ADB is not set up, or the phone restarted. The user sets it up in Tools, Always-on ADB (or Settings, Phone access, Setup guide, More Guides, "Always-on ADB"). After a restart, the user turns on Wireless debugging again; the next `pp` command then reconnects.
- Builds: `mtty-module install android-builds` (JDK 21, SDK in `~/android-sdk`). No Gradle: use the gradlew of the project.
- pp (agentADB, built into mtty) drives an app. `pp help` has all of it on one screen, `pp help tap` more about one command. Use it for all that touches or reads an app; `adb` is for install, logcat, push and pull. When pp cannot do something, tell the user. Start: `pp use <app id>`, then `pp display hidden --open`: a second, hidden screen, so the user keeps the phone. End: `pp display off`. pp acts only while the app is on top there.
- Send known steps in one `pp run`. `tap` and `open` wait: never write `sleep`. A step prints what changed on the screen.
- Take a `pp shot` only when `pp texts` and `pp ui` are not enough. Never rotate the phone.
