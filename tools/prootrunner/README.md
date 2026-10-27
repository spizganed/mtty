# prootrunner

Test app for the userland under proot (PLAN "Shape"). Not part of Purrminal.

A foreground service gets `fetch.txt` ("url[|url...] name [sig-url key-asset]" lines) and `run.sh` from Termux on `127.0.0.1:8899`,
downloads the missing files (fastest mirror, resume, signature check with the keys in `app/src/main/assets`), runs `run.sh` with `sh`, and sends each output line to `127.0.0.1:9999`.
The script gets `NLD` (the native lib folder with proot) and `FILES` (the app files folder).

1. `./fetch-proot.sh` (PC: curl, bsdtar, patchelf).
2. Build: `sh ../../gradlew -p . assembleDebug`, then `adb install -r` the APK.
3. On the phone: put `rt/` in `~/rt`, copy one step script to `~/rt/run.sh`, then `bash rt-go.sh`.
   Read the output in `~/rt/log.txt`.

`rt/run3.sh`: pacman setup and nodejs, npm, git, with signatures off. `rt/run4.sh`: Claude Code and the speed test (`rt/bench-tasks.sh`).
`rt/run5.sh`: a fresh unpack, the keyring, `pacman -Syu` and nodejs, npm, git, with signatures on (the proot options of proot-distro).
`rt/run6.sh`: the HTTPS check inside Arch and the speed test with and without `-L` and seccomp.
`rt/run7.sh` with `rt/fetch7.txt`: the downloads, Ubuntu and Debian under proot, and Arch without the kernel and firmware.
