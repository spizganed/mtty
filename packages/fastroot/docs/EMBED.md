# Use fastroot in your own app

How an Android app ships fastroot and runs a Linux system in its own folder, with no Termux. fastroot is [chroot without root](../README.md): the programs see user 0, the phone stays unrooted.
[`example/`](../example) is a complete app that does it: three small Java files, no library. It installs Debian on the first start and runs what you type.

## What you need

- An arm64 phone. The example sets `minSdk 28` (Android 9) and `targetSdk 37`.
- A glibc system for arm64: Ubuntu, Debian, Arch or Fedora. Alpine (musl) does not run.
- Two files: `libfastroot.so` and `fastroot-launch`. Build them ([README](../README.md#build)) or take them from the [latest release](https://github.com/spizganed/fastroot/releases/latest).

## 1. Put the two files into the APK

Android starts a program only from the native library folder of the app. The files there must be named `lib*.so`, so rename the launcher:

| File | In the app |
| --- | --- |
| `libfastroot.so` | `src/main/jniLibs/arm64-v8a/libfastroot.so` |
| `fastroot-launch` | `src/main/jniLibs/arm64-v8a/libfastroot-launch.so` |

They must be real files on the phone, not entries inside the APK:

```kotlin
android {
    defaultConfig { ndk { abiFilters += "arm64-v8a" } }
    packaging { jniLibs { useLegacyPackaging = true } }
}
```

At run time they are in `context.applicationInfo.nativeLibraryDir`.

## 2. Unpack a Linux system

Unpack a root file system into the files folder of the app, for example `files/linux`. [`Tar.java`](../example/src/main/java/com/example/fastroot/Tar.java) does it with plain file calls. If you write your own:

- **Hard links:** Android forbids them to an app. Write a copy. (Under fastroot, `ln` works.)
- **File times:** keep them. The image can hold package lists. With the time of the unpack, `apt` believes that old lists are new, the server answers "not modified", and `apt update` fails with "Release file is expired".
- **Modes:** keep them, and add read and write for the owner, or the app cannot change and delete the files. `sudo` and `su` need their set-user-ID bit; the example drops it.
- **Owners and device nodes:** leave them out. The app cannot set them. Every file then belongs to root.
- **Half an install:** unpack into a second folder and rename it at the end.

Then write three files:

| File | Content | Why |
| --- | --- | --- |
| `etc/resolv.conf` | `nameserver 1.1.1.1` | The image has no name server. Delete the file first: it can be a symbolic link. |
| `etc/hosts` | `127.0.0.1 localhost` | |
| `etc/apt/apt.conf.d/90sandbox` (Debian, Ubuntu) | `APT::Sandbox::User "root";` | `apt` downloads as the user `_apt`, which cannot read its folders here. |

## 3. Start a program

The command line, with `$LIB` for the native library folder and `$ROOT` for the Linux system:

```
$LIB/libfastroot-launch.so $ROOT/usr/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1 \
    --library-path $FR_LIBPATH --preload $LIB/libfastroot.so \
    $ROOT/usr/bin/env -i HOME=/root PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    /bin/sh -c 'umask 022; your command'
```

The environment of that process:

| Variable | Value |
| --- | --- |
| `FR_ROOT` | the folder of the Linux system, at most 255 bytes |
| `FR_SHIM` | the path of `libfastroot.so` |
| `FR_LAUNCH` | the path of `libfastroot-launch.so`: each new program starts through it |
| `FR_LIBPATH` | the library folders of the system as real paths, joined with `:` |
| `FR_EXE` | the program as the system sees it: `/usr/bin/env` |
| `FR_BINDS` | folders and files from outside, `guest=host` joined with `;` |
| `FR_DAC=1` | optional: check the rights of users other than root, as Linux does. Only when the unpack kept the modes |
| `FR_LOG` | optional: a file for blocked calls and failed starts |

All other variables: [ARCHITECTURE.md](ARCHITECTURE.md#environment-variables).

These things go wrong easily:

- **Set `FR_ROOT`, `FR_SHIM` and `FR_LIBPATH`, all three.** When one is missing, or one of the first two is too long, fastroot changes no path and says nothing.
- **Binds have limits:** 48 binds, 127 bytes for the guest path, 255 for the host path. fastroot leaves out a bind over a limit and says nothing. Keep the whole variable under 8000 bytes, or the binds are gone after `env -i`.
- **Use canonical paths** (`getCanonicalFile()`). `getFilesDir()` can say `/data/user/0/...`, the kernel says `/data/data/...`, and fastroot compares the text.
- **Remove `LD_PRELOAD` and `LD_LIBRARY_PATH`** from the environment. The Linux programs must not load Android libraries.
- **Set the umask.** An app has 077, so every new file is private to its owner. `umask 022` is the normal value.
- **The loader has another place on other systems:** `usr/lib/ld-linux-aarch64.so.1` or `usr/lib64/ld-linux-aarch64.so.1`.

[`Fastroot.java`](../example/src/main/java/com/example/fastroot/Fastroot.java) has all of it, with the search for the loader and the library folders.

### Useful binds

- `/dev/shm=<a folder of the app>`: shared memory (Python, Chromium, PostgreSQL). Empty it when no Linux program runs, as a start of Linux does.
- `/dev/fd=/proc/self/fd`, `/dev/stdin=/proc/self/fd/0`, `/dev/stdout=/proc/self/fd/1`, `/dev/stderr=/proc/self/fd/2`.
- `/proc/stat`, `/proc/loadavg`, `/proc/uptime` and `/proc/version` on files with made-up content. Android does not let an app read the real ones, and some programs break: Node sees no CPU, and `npm` then runs no install scripts.
- `/sdcard=/storage/emulated/0`, only if the user asks for it and the app has the storage permission.

## 4. Keep it running

- **Use a foreground service** while a program runs. Android freezes an app soon after it leaves the screen, and all its Linux programs stop with it until it comes back.
- **Android 12 and newer end child processes** when all apps together have more than 32 of them. A big parallel build can reach that. The user can turn the limit off in the developer options ("Disable child process restrictions", Android 14 and newer).
- **Sweep the hard link store.** Files that your app or `adb` deletes in the Linux system can leave their data in `/.l2s`. Some time after the start of the app, run `libfastroot-launch.so --sweep $ROOT <data folder of the app> due` in the background; Linux can run. After a restore from an archive with no xattrs, run it with `counts` before Linux starts. [How it works](ARCHITECTURE.md#the-sweep).
- **A terminal needs a pty.** `ProcessBuilder` gives pipes. That is enough for commands, not for `vim` or `top`.

## Limits

- fastroot is **not a sandbox**. A Linux program has all rights of your app: its files, its permissions, its network.
- No Docker, no `systemd`, no real mounts, no ports below 1024.
- Only 64-bit arm programs run.
- What else differs from Linux: [GAPS.md](GAPS.md).

## License

fastroot is Apache-2.0. Ship its `LICENSE` and `NOTICE` with your app, for example on the licenses page. The Linux system you download has licenses of its own.

## Tested

The example app on a Nothing Phone (3a), Android 17, Debian 13, 2026-12-25: a fresh install, `apt` with gcc, git and Python, a parallel build of Lua, and `compat.sh`.
