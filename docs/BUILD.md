# Build mtty

This guide builds the app from a clean clone. The build runs on arm64 Linux: an arm64 PC or server, or a phone with mtty itself.

## What you need

- arm64 Linux. The terminal core and the PTY host build with an arm64 Zig, which the build script downloads. An x86 PC cannot build them yet.
- JDK 21 and the Android SDK (platform 37). Set `ANDROID_HOME`, or write `sdk.dir=<path>` into `local.properties`.
- `git`, `curl`, `tar`, `unzip`, `python3`, `strip`, `make`, `gcc`, `sha256sum` and Node 22.
- About 2 GB of free space. The first build of the terminal core downloads about 700 MB and takes about 7 minutes.

## Steps

```sh
git clone --recurse-submodules https://github.com/spizganed/mtty.git
cd mtty
bash tools/libghostty/build.sh android   # the terminal core: app/src/main/jniLibs/arm64-v8a/libmtty-vt.so
make -C tools/fastroot CC=gcc install-app # fastroot: libfastroot.so and the launcher
sh tools/fetch-xvfb.sh                    # the X server of the desktop (checks SHA256SUMS)
sh tools/fetch-mtty-sync.sh               # the mtty sync daemon (checks a fixed sha256)
sh setup/pack-mttyd.sh                    # mttyd into the app assets
sh gradlew assembleDebug                  # app/build/outputs/apk/debug/mtty-debug.apk
```

On a PC with the cross compiler (`aarch64-linux-gnu-gcc`), leave out `CC=gcc`.

Run `sh setup/pack-mttyd.sh` again after each change in `mttyd/`. Run the fastroot step again after a change in `tools/fastroot`.

## Install

```sh
adb install -r app/build/outputs/apk/debug/mtty-debug.apk
```

The debug build is the app `com.spizganed.mtty.dev` ("mtty dev"). It installs beside the release app and has its own Linux system and data. Its mttyd listens on port 18767.

## Tests

```sh
node --test mttyd/*.test.js               # mttyd: about 280 tests, under 1 minute
bash tools/libghostty/build.sh host       # once: the host library that the terminal tests load
sh gradlew :app:testDebugUnitTest :term:testDebugUnitTest
sh scripts/docs-lint.sh                   # each path in the docs exists
```

The check workflow (`.github/workflows/check.yml`) runs the mttyd tests and the docs lint on each push and pull request.

## Release build

A release build needs the release key, which only the owner has. `scripts/release.sh` builds it and makes the GitHub release.
