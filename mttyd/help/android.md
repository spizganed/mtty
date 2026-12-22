# android: build, install and test Android apps

- adb sees this phone as `emulator-5554`. It is not an emulator: `adb install` installs on this phone.
- No device in `adb devices`: always-on ADB is not set up, or the phone restarted. The user sets it up in Tools, Always-on ADB (or Settings, Phone access, Setup guide, More Guides, "Always-on ADB"). After a restart, the user turns on Wireless debugging again; `adb-ready` then reconnects.
- Builds: `mtty-module install android-builds` (JDK 21, SDK in `~/android-sdk`). No Gradle: use the gradlew of the project.
- pp (module agentadb) drives an app: `PP_PKG=<app id> pp texts` reads the screen as text, `pp tap "label"`, `pp shot` takes a screenshot, `pp audit` checks touch targets; `pp` alone lists the rest.
- Run `pp display hidden` first: a second, hidden screen, so the user keeps the phone. `pp display off` when you finish. pp acts only while the app is in front.
- Read `pp texts` before you take a screenshot. Never rotate the phone.
