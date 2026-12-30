# Build mtty

This guide builds the app from a clean clone. The build runs on arm64 Linux: an arm64 PC or server, or a phone with mtty itself.

## What you need

- arm64 Linux. The terminal core builds with an arm64 Zig, which the build script downloads, so an x86 PC cannot build it yet. The PTY host comes prebuilt (`mttyd/prebuilt`).
- In mtty itself: install the module "Android app builds" (Settings, Linux & Terminal, Android builds) for JDK 21, the SDK in `~/android-sdk` and an aapt2 that runs on arm64. The aapt2 of a stock SDK runs on x86 only.
- JDK 21 and the Android SDK (platform 37). Set `ANDROID_HOME`, or write `sdk.dir=<path>` into `local.properties`.
- `git`, `curl`, `tar`, `unzip`, `python3`, `strip`, `make`, `gcc`, `file`, `sha256sum`.
- Go, at the version of `mttyd-go/go.mod`. `setup/pack-mttyd.sh` builds mttyd as a static binary (`CGO_ENABLED=0`, linux arm64).
- Node 22 with npm: `setup/pack-mttyd.sh` builds the page for the browser of a PC (`web/`), and the protocol and Node tests run on it.
- About 2 GB of free space. The first build of the terminal core downloads about 700 MB and takes about 7 minutes.

## Steps

```sh
git clone https://github.com/spizganed/mtty.git
cd mtty
bash tools/libghostty/build.sh android   # the terminal core: app/src/main/jniLibs/arm64-v8a/libmtty-vt.so
make -C packages/sidepod CC=gcc install-app # sidepod: libsidepod.so and the launcher
sh tools/fetch-speech.sh                  # the voice and the speech library of voice mode (checks their hashes)
sh tools/fetch-xvfb.sh                    # the X server of the desktop (checks SHA256SUMS)
sh setup/pack-mttyd.sh                    # builds mttyd (Go, static) and packs it into the app assets
sh gradlew assembleDebug                  # app/build/outputs/apk/debug/mtty-debug.apk
```

With the cross compiler (`aarch64-linux-gnu-gcc`, the Makefile default), leave out `CC=gcc`.

Run `sh setup/pack-mttyd.sh` again after each change in `mttyd-go/`, `mttyd/` or `web/`. `MTTYD_BIN=<file>` packs a binary built elsewhere (it must be static). Run the sidepod step again after a change in `packages/sidepod`.

## Install

```sh
adb install -r app/build/outputs/apk/debug/mtty-debug.apk
```

The debug build is the app `com.spizganed.mtty.dev` ("mtty dev"). It installs beside the release app and has its own Linux system and data. Its mttyd listens on port 18767.

## Tests

```sh
CGO_ENABLED=0 go vet -C mttyd-go ./...   # mttyd (Go)
sh scripts/go-test.sh                      # all Go tests in 3 parts at once; one: CGO_ENABLED=0 go test -C mttyd-go -run <name> .
CGO_ENABLED=0 go build -C mttyd-go -o /tmp/mttyd . && MTTYD_BIN=/tmp/mttyd node packages/agentADB/mtty/tests/run.mjs   # protocol tests (once: npm ci in packages/agentADB/mtty)
node --test mttyd/desktop-audio.test.js mttyd/desktop/fbauth.test.js mttyd/shell.test.js   # the Node parts and the shell scripts of mttyd
npm test --prefix web                    # the page for PCs (after setup/pack-mttyd.sh installed its modules)
bash tools/libghostty/build.sh host       # once: the host library that the terminal tests load
sh gradlew :app:testDebugUnitTest :term:testDebugUnitTest
sh scripts/docs-lint.sh                   # each path in the docs exists
sh gradlew :app:connectedDebugAndroidTest # smoke tests of the mttyd client on the phone (app/src/androidTest); needs the Dev app's Linux system set up, else they skip
```

The check workflow (`.github/workflows/check.yml`) runs the Go vet and tests of mttyd and agentADB, the protocol tests, the Node tests (not those of `web/`), the docs lint (with no path check) and the Kotlin unit tests (`:app` and `:term`, on x64: the terminal tests that need the arm64 host library from `tools/libghostty/build.sh host` skip there) on each push and pull request. A push of only docs, the changelog or `VERSION` runs just the docs lint, when the commit before it passed. The Go tests run in 3 parts at once (`scripts/go-test.sh`). `BigArchiveTest` (a backup over 4 GB, a minute) runs only for a release, or with `MTTY_BIG=1`.

## Release build

A release build needs the release key, which only the owner has. `scripts/release.sh` builds it and makes the GitHub release.

## Measure frames and start-up

- `sh gradlew assembleDebug -PmttyProfile` builds the Dev app without the debuggable flag: ART runs it at about release speed. It stays profileable (`app/src/debug/AndroidManifest.xml`), so Perfetto shows its trace sections (`traceBegin` in `Perf.kt`) and the Compose sections. `pt` needs a debuggable build: install a normal debug build after the measurement.
- Frame times: `adb shell dumpsys gfxinfo com.spizganed.mtty.dev framestats`. GPU time is IssueDrawCommandsStart to GpuCompleted.
- A cold start as a fresh install: `adb shell cmd package compile -m verify -f <pkg>` (no compiled code), as an installed update with dex metadata: `-m speed-profile`.
- Parts of a composition in a trace: wrap them in `traceBegin` and `traceEnd` (`Perf.kt`), then record with atrace for `com.spizganed.mtty.dev`. The Compose trace library is not in the build: its cold-start switch made the Dev app crash at each start.
