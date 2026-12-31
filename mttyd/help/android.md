# android: build, install and test Android apps

- adb sees this phone as `emulator-5554`. It is not an emulator: `adb install -r <apk>` installs on this phone. Do that yourself when the user wants to try a build: a share sheet or a copy in Downloads leaves the work to them.
- No device in `adb devices`: always-on ADB is not set up, or the phone restarted. The user sets it up in Settings, Linux & Terminal, Always-on ADB. After a restart, the user turns on Wireless debugging again; the next `pp` command then reconnects.
- Builds: JDK 21 and the SDK in `~/android-sdk`. Not there yet: `mtty-module install android-builds` (several minutes). No Gradle: use the gradlew of the project.
- pp (agentADB, built into mtty) drives an app. `pp help` has all of it on one screen, `pp help tap` more about one command. Use it for all that touches or reads an app; `adb` is for install, logcat, push and pull. When pp cannot do something, tell the user. Start: `pp use <app id>`, then `pp display hidden --open`: a second, hidden screen, so the user keeps the phone. End: `pp display off`. pp acts only while the app is on top there.
- The MCP tool `app` of the server `mtty` does the same: one step per line, and also `use`, `display` and `help` lines. It stops after 5 minutes.
- Send known steps in one `pp run`. `tap` and `open` wait: never write `sleep`. A step prints what changed on the screen.
- Take a `pp shot` only when `pp texts` and `pp ui` are not enough. Never rotate the phone.
