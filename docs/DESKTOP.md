# Desktop module

One tap installs and starts a desktop. Each install brings a small set of apps: Firefox ESR, a file manager, a text editor, an image viewer, a PDF viewer, a terminal and a system monitor (Plasma: Dolphin, KWrite, Gwenview, Okular, Konsole, the system monitor; XFCE: Thunar, Mousepad, Ristretto, Atril, the XFCE terminal, the task manager). The terminal of the desktop starts `meowtty-shell` (written by agentd): the same shell, PATH and `IS_SANDBOX` as a MeowTTY window. Plasma gets the MeowTTY colours (`plasma/MeowTTY.colors`, `plasma/theme.sh`): OLED black, the orange accent, the wallpaper. Both desktops start dark, with a black wallpaper and the MeowTTY logo (`assets/wallpaper.png`, made from `art/head.svg`). Two desktops: KDE Plasma (X11, where the distro has `kwin-x11`: Debian 13 and Ubuntu 26.04; Ubuntu has no `startplasma-x11`, so the script starts `kwin_x11`, `kded6` and `plasmashell` itself) and XFCE (light, all distros). Arch Linux ARM has no X11 KWin, so Arch offers XFCE only. The app picks Plasma first when it can. The code is in `Desktop.kt` and `Userland.kt` (`DesktopDef`, `desktopDefs`, `installDesktop`, `startDesktop`).

Settings, System, Desktop shows a Linux desktop full screen. No other app is involved.

## The picture path

- Fast path (2026-11-03): Xvfb keeps the screen in a file (`-fbdir /tmp/meowtty-fb`, an XWD image). The app maps the same file (`FbClient` in `DesktopFb.kt`). The helper `agentd/desktop/fb.py` (python3-xlib) sends the changed areas (XDamage, 8 ms batches) and the pointer shape (XFixes), and takes the input (XTest) on 127.0.0.1:5903. The changed areas add up until the next display frame. `FbRenderer` (`DesktopGl.kt`, a GLSurfaceView under the Compose layer) then uploads only that area from the mapped file into an RGBA texture (`GL_UNPACK_ROW_LENGTH`). The bytes stay B G R X; the shader swaps blue and red. The Compose layer draws only the pointer. No pixel goes through a socket, and the app makes no copy of the screen.
  - Was (until 2026-11-03): each change copied the whole screen into a Bitmap (3 ms), and Android uploaded the whole Bitmap to the GPU at each frame. One Bitmap also tore: the copy wrote into it while the GPU thread read it.
  - Measured: an upload of the full screen (2400x1080) takes 3.6 ms. An RGBA upload needs no conversion in the driver.
  - The SurfaceView shows in the Compose dialog: its hole in the dialog window works.
- Old path: Xvnc on 127.0.0.1:5902 and the own VNC client (`RfbClient`), Raw pixels. `screen.sh` uses it when Xvfb or python3-xlib is missing (an older install), or with `MEOWTTY_VNC=1`.
- Measured (Dev app, Plasma, Firefox ESR on a Wikipedia page, 30 wheel steps a second, 2400x1080): VNC 43 updates/s (37 MB/s through the socket); fast path 80 to 90 updates/s. The app used about 36 % CPU in both.
- GPU (2026-11-03): on an Adreno GPU (`/dev/kgsl-3d0`), `gpu.sh` installs the Mesa build of `lfdevs/mesa-for-android-container` (MIT, release `mesa-27.0.0-devel-20261025-r1`, a download at desktop install) and writes `/etc/meowtty-gpu`. Then `screen.sh` sets `MESA_LOADER_DRIVER_OVERRIDE=zink LIBGL_KOPPER_DRI2=1 MESA_VK_WSI_DEBUG=sw`: OpenGL runs in Zink on Turnip (Vulkan), and the Vulkan driver copies each frame to Xvfb with the CPU. Delete `/etc/meowtty-gpu` to go back to llvmpipe.
  - Why Zink: the Freedreno OpenGL driver (`MESA_LOADER_DRIVER_OVERRIDE=kgsl`) needs DRI3 in the X server. Xvfb has no DRI3: the client stops with "XIO: fatal IO error 25". Termux:X11 has a small DRI3 that maps a linear dma-buf fd as the pixmap.
  - `GALLIUM_DRIVER=zink` alone renders on the GPU but shows a black window. `LIBGL_KOPPER_DRI2=1` is necessary.
  - Measured (Dev Ubuntu, Adreno 810, glmark2-es2 800x600, build, texture, phong, blur, jellyfish, terrain): GPU 180, llvmpipe 59. Terrain: 73 fps against 4 fps. The distro llvmpipe of Ubuntu 26.04 (LLVM 21) stopped with "Illegal instruction"; the llvmpipe of the new Mesa runs.
  - Mesa 27 r1 has a 5x slowdown on Wayland (issue 111 of that repo). Our X11 path is not affected.
  - DRI3 (2026-11-03): `spizganed/meowtty-xvfb` (public) adds a small DRI3 to Xvfb (`vfb-dri3.c`, MIT, our own code after the idea of Termux:X11). PixmapFromBuffers takes one linear fd (modifier `LINEAR` or 1274, the "raw mappable fd" of the Adreno Mesa), maps it and uses the memory as the pixmap; Present copies it into the screen. `build.sh` builds it from the distro source into `/usr/local/bin/Xvfb-meowtty`; its workflow builds it for Ubuntu 26.04 and Debian 13 at each `v*` tag, and `gpu.sh` downloads the binary of the release `XVFB_TAG` and checks its SHA-256. With it, `screen.sh` sets `MESA_LOADER_DRIVER_OVERRIDE=kgsl`: Freedreno with no Zink. glmark2-es2 (same 6 scenes): 291 (Zink 180, CPU 59); glmark2 (GL): 257. The frames land in the `-fbdir` file, so the app needs no change. Seen in the Dev Ubuntu with Plasma: glmark2 in a KWin window at 368 fps.
  - Next steps: Plasma with a GL compositor and Qt Quick on GL (today `KWIN_COMPOSE=N`, `QT_QUICK_BACKEND=software`); a small DRI3 in Xvfb to skip the Vulkan copy; WebGL in Firefox ESR.
- The screen size is the phone screen in landscape (`MEOWTTY_W`, `MEOWTTY_H`); Xvfb keeps it while it runs.
- Tried and dropped: a GL texture in a SurfaceView, then a TextureView. The SurfaceView sat under the dialog window. The TextureView drew right (a readback matched the file) but did not show in the Compose dialog. The Bitmap path is simpler and fast enough.
- Firefox: 157 and 159 crash their content processes under proot and fastroot ("Shared memory PlatformHandle is not safe to map"). Cause (found 2026-11-06 with `MOZ_LOG=SharedMemory:5`): Android's SELinux denies `open("/proc/self/fd/N")` on a memfd, so the parent cannot make a read-only copy and falls back to `shm_open`, but the child still waits for the seals of a memfd ("shm is shrinkable??"). `MOZ_SHM_NO_SEALS=1` ends the seal check. With it and the sandbox off, a headless screenshot of Firefox 159 works under fastroot. `screen.sh` sets the `MOZ_*` variables. Firefox ESR 153 ran before with the sandbox off.

## Benchmark

`tools/desktop-bench.sh` runs on the phone host while the desktop of the Dev app shows (on the `pp display hidden` screen). The first run installs VLC, ffmpeg and Neverball and downloads Big Buck Bunny (CC BY 3.0, Blender Foundation). It measures 3 things:

- VLC plays a 720p60 and a 1080p60 clip (30 s each, full screen). Result: the frames that VLC shows per second. VLC writes each lost frame in its verbose log.
- Neverball plays a level for 20 s at 2400x1080, with no vsync. Result: the game frames per second (Mesa `GALLIUM_HUD`).
- For each test: the frames per second that the app draws (the `fb` lines of the debug log).

Two runs differ by about 10 frames/s. Compare the medians of 2 or 3 runs.

Measured (2026-11-03, Dev Ubuntu, Plasma, Xvfb with DRI3), 2 or 3 runs each:

| Test | Bitmap path: guest / app | GL path: guest / app |
|---|---|---|
| 720p60 | 40 to 55 / 40 to 50 frames/s | 44 to 57 / 33 to 48 frames/s |
| 1080p60 | 34 to 53 / 16 to 17 frames/s | 29 to 45 / 23 to 30 frames/s |
| Neverball | 30 to 38 / 26 to 31 fps | 31 to 50 / 28 to 29 fps |

- With the app not in front (no draw), VLC showed 55 (720p) and 53 (1080p).
- The GL path takes 3.6 ms in the app for a full frame. The limit is now in the guest: VLC decodes on the CPU, and Xvfb copies each GL frame into the screen file on the CPU. glmark2 runs at 368 fps in a window, so the GPU is not the limit.
- The phone log buffer is 256 KB: the script records the log while a test runs. Keep the Dev app on the `pp display hidden` screen: when it leaves, the result says "app: no log".

## A native X server (plan, 2026-11-03)

Termux:X11 is fast for 2 reasons: its X server runs natively in the app (not under proot), and it draws into an AHardwareBuffer that Android shows with no copy. Its code is GPL-3: it cannot go into the dual-licensed app. The X.Org server is MIT, and so are Xvfb and our DRI3 (`spizganed/meowtty-xvfb`). So we build our own native server from them.

Test (2026-11-03, Dev Ubuntu): `Xvfb-meowtty` ran natively through `adb shell run-as` with the glibc loader of the guest (`ld-linux-aarch64.so.1 --library-path`). A client under proot connected through the socket in the guest `/tmp/.X11-unix`. x11perf, the same client, the server under proot against native:

| Test | proot | native |
|---|---|---|
| 10x10 rectangle | 6.7 M/s | 17.2 M/s |
| PutImage 500x500 | 605/s | 1090/s |
| GetImage 500x500 | 373/s | 475/s |
| GetProperty (a round trip) | 2420/s | 3610/s |
| Copy 500x500 window to window | 8700/s | 5550/s |

The test needed 4 changes. The plan must make them in the source, not as binary patches:
- The lock file and the socket path: `/tmp` of Android does not exist. Use the `/tmp` of the guest.
- Android does not allow hard links in app data: the lock file needs a symlink or no lock.
- Xvfb starts `xkbcomp` from a built-in path, and `xkbcomp -R` changes the folder: the output path must be absolute.
- The app cannot start a program from its data folder (targetSdk 29 and up). A program in the native library folder of the APK can start.

Steps:
1. Done (2026-11-03): `build-android.sh` in `meowtty-xvfb` builds the server for Android (bionic, API 28) with 13 libraries from their release tarballs, linked in statically: one file of 2 MB. `patch-android.py` makes the 4 changes above in the source. No `xkbcomp` for Android: the server runs the command in `MEOWTTY_XKBCOMP`, a script that runs the `xkbcomp` of the Linux system. No GLX yet (`-Dglx=false`): OpenGL clients use EGL. No MIT-SHM (Android has no SysV shared memory). Measured through `run-as`, a client under proot:
   - x11perf: PutImage 500x500 1270/s, copy 500x500 window to window 12000/s, 10x10 rectangles 17.0 M/s, GetProperty 3620/s.
   - glmark2-es2 through the DRI3, Freedreno: 331.
2. The app starts the server from its native library folder (`libmeowtty-xvfb.so`), in the root folder of the Linux system: `-nolock`, `-xkbdir` and `-fp` of the Linux system, `MEOWTTY_XKBCOMP` runs `xkbcomp` through proot, `MEOWTTY_XKM_DIR` is the guest `/tmp`. GLX: GL clients that use GLX (glxgears, SDL games by default) need it; add it, or set `SDL_VIDEO_X11_FORCE_EGL=1` and `QT_XCB_GL_INTEGRATION=xcb_egl`.
   - Done (2026-11-03): `Userland.startNativeX` starts it before `start.sh`, and `screen.sh` then starts no Xvfb (`MEOWTTY_NATIVE_X=1`). `tools/fetch-xvfb.sh` puts the release binary into `jniLibs`. Its log: `/tmp/meowtty-xserver.log`. The file `/etc/meowtty-proot-x` in the Linux system gives the old Xvfb under proot.
   - Android kills an app for `setuid` and `setgid`, even to its own ids (seccomp, SIGSYS). `patch-android.py` skips them (`v3`).
   - Seen: Plasma runs on it and shows in the app. Benchmark: VLC 720p60 39, 1080p60 36 frames/s; Neverball (EGL) 38 fps. No gain for GL and video: each GL frame still goes through a copy on the CPU (Present copies the DRI3 buffer into the screen), and the CPU reads GPU memory slowly. Step 3 removes that copy.
   - No GLX: `screen.sh` sets `SDL_VIDEO_X11_FORCE_EGL=1` and `QT_XCB_GL_INTEGRATION=xcb_egl`. glxgears and other GLX-only programs do not run on it yet.
3. Done (2026-11-03, `meowtty-xvfb` v4): the screen in an AHardwareBuffer. The app makes a `HardwareBuffer` (RGBX, CPU read and write often, GPU sampled) and listens on the abstract socket `meowtty-xbuf-<package>`. The server connects at its screen setup (`MEOWTTY_XBUF`), takes the buffer (`vfb-android.c`), locks it for the CPU once and draws the screen into it. `XBuffer.send` (JNI, `libmeowtty-xbuf.so`, `xbuf-jni.c`) sends it. The app draws it as a hardware `Bitmap` with the colour swap. No file, no copy, no upload. The `GLSurfaceView` path stays for the Xvfb under proot.
   - The helper reports changes late when the CPU is busy. After each report, the app redraws at each display frame for 0.5 s, at most 60 times a second (`LIVE_NS`, `REDRAW_NS`). At 120 redraws a second, Neverball lost about 10 fps.
   - After a restart of the app process, the app has no handle to the buffer: a start of the desktop then starts it again.
   - glmark2-es2 at full screen with the app drawing: 153 to 154 fps (the GL path: 130 to 143; with no draw: 163 to 199).
   - Benchmark with the app drawing: VLC 720p60 52, 1080p60 38 frames/s; Neverball 36 fps. The app draws 65 frames/s in each test (the GL path: 14 to 30 at 1080p). The guest is the limit now: VLC decodes on the CPU.
   - Not seen: the CPU writes of the server reach the GPU with no cache flush on this phone (the picture updates). Another phone can need an unlock and lock after each change.
4. GLX, MIT-SHM and the window pixmaps for a compositor (2026-11-03, `meowtty-xvfb` v5):
   - GLX: done. `vfb-glx.c` is a GL provider with no GL: the server keeps the GLX records, and the clients render with their own Mesa through DRI3. Its fbconfigs copy the values of the gallium driver configs, so the client keeps them. Indirect contexts fail. `glxinfo -B`: direct rendering, freedreno, Adreno 810, OpenGL 4.6. glxgears: 549 fps in a window, 159 at full screen.
   - MIT-SHM: on, with fds only (`memfd_create`). A SysV attach fails with BadAccess: Android kills an app for `shmat`. Most clients get no gain: under proot `shmget` fails (EACCES), x11perf has only SysV, and Qt tests SysV first and then turns SHM off ("Has MIT-SHM FD: true", then "disabling SHM").
   - KWin: `KWIN_COMPOSE=O2 kwin_x11 --replace` starts OpenGL compositing over GLX on the GPU, but the window contents are black. The EGL interface fails at once ("Invalid QOpenGLContext::globalShareContext()").
   - The server side works: the window pixmaps of the composite extension are dma-bufs from `/dev/dma_heap/system`, and `BuffersFromPixmap` gives the fd (a test client maps it and reads the right pixel). The block handler flushes their CPU cache after a drawing (`DMA_BUF_IOCTL_SYNC`).
   - The block is in the client Mesa: its kgsl path reports no dma-buf import (`pscreen->caps.dmabuf` comes from the DRM node, and `/dev/kgsl-3d0` is no DRM node), so `glXBindTexImageEXT` and `eglCreateImage` (EGL error 0x300C) fail. The driver has the import code (`kgsl_bo_from_dmabuf`). Fix: set the dma-buf caps for kgsl in the freedreno screen, in a Mesa of our own or upstream in `lfdevs/mesa-for-android-container`.
   - Test (2026-11-03): the patch works. Fork `spizganed/mesa-for-android-container`, branch `meowtty-dmabuf`: the release tag `mesa-27.0.0-devel-20261025-r1` plus 1 line in `fd_init_screen_caps` (`caps->dmabuf` = import and export when it is 0), and the workflow `meowtty.yml` that builds the Ubuntu 26.04 tarball (6 min). Put into the Dev Ubuntu over the lfdevs files. `ei.c`: `EGL_EXT_image_dma_buf_import` shows and both imports work; `tfp.c` reads the right colours. KWin (`KWIN_COMPOSE=O2`, GLX) shows the windows with shadows and round corners.
   - Benchmark with compositing (before: no compositor):
     - KWin with vsync: VLC 720p60 57 (52), 1080p60 35 (38), Neverball 47 fps (36). The app gets only 30 frames/s (65).
     - `KWIN_X11_REFRESH_RATE=60000`: no change.
     - `vblank_mode=0` for KWin: VLC 58 and 37, Neverball 37 fps. The app gets 30 frames/s in the videos and 70 in Neverball.
     - Found: the 30 comes from the test display (`pp display hidden`) while the phone screen is off; it is no cap of KWin. With the phone awake, the app gets 65 to 74 frames/s with compositing.
     - Fair test, both with the phone awake (YouTube played on the phone at the same time), `vblank_mode=0`: compositing VLC 38 and 33, Neverball 29 fps; no compositor VLC 51 and 33, Neverball 30 fps. Compositing gives no speed: it costs about 25 % in the 720p video. Its gains are the look (shadows, translucent windows) and windows with no tearing.
     - Benchmark rule: keep the phone awake, or the test display runs at 30 Hz.
   - Undo the test Mesa in the Dev Ubuntu: extract the lfdevs release tarball again (`gpu.sh`).
   - Test programs: `/root/tfp` in the Dev Ubuntu (`tfp.c` binds a window pixmap, `bp.c` reads its fd, `ei.c` tries the EGL import).

## A desktop is a folder

Each desktop is a folder of plain files in `~/.config/meowtty/desktops/<id>/` inside the Linux system. The app copies its built-in desktops there (`app/src/main/assets/desktops/`). To add a desktop, make a new folder. No rebuild of the app is needed.

| File | Meaning |
|---|---|
| `label`, `line` | The name and one line of text on the Desktop page. |
| `size` | The install size in MB (a hint). |
| `probe` | A path from the root of the system. It exists when the desktop is installed. |
| `order` | A number. A lower number comes first. Optional. |
| `distros` | The distro ids this desktop is for, for example `debian ubuntu`. No file: all distros. |
| `install.sh` | Installs the programs. It runs as root in the Linux system. It reads `/etc/os-release` and picks the package manager. |
| `start.sh` | Sources `../screen.sh` (the X screen, the helper and the environment), then starts the desktop. |

A built-in folder holds a file named `.default`: the app replaces the folder at each start. Delete `.default` to keep your own changes. Settings, System, Desktop has "Reload the list" and "Show the log". The logs are `/tmp/meowtty-desktop-install.log` and `/tmp/meowtty-desktop.log`.

The app also puts a stand-in for bubblewrap in `/usr/local/bin/bwrap` and the wallpaper in `~/.local/share/meowtty/wallpaper.png` before it starts a desktop. GTK 4 and libwnck load icons through glycin, which starts `bwrap` (Arch, Ubuntu 26.04); bwrap does not run under proot.

Do not use `dbus-run-session xfce4-session` in a `start.sh`: it exits after about 10 s under proot.

## Sound

PulseAudio starts with the desktop (`screen.sh`) with only two modules: a socket for the programs (`PULSE_SERVER=unix:/tmp/meowtty-pulse`) and a pipe sink that writes raw PCM (16 bit, 48 kHz, stereo) into the FIFO `/tmp/meowtty-audio`. The app reads the FIFO while the desktop shows and plays it with an AudioTrack (`DesktopAudio.kt`). Tested 2026-11-03: `pacat` noise from a shell reached the track (AudioFlinger: the track of the app active, 1.75 million frames played). Not heard yet: the test display has no speaker check. A video in the browser is not tested.

## Scale and clipboard

- Scale: `screen.sh` sets 200 % (`QT_SCREEN_SCALE_FACTORS`, `GDK_SCALE`, kdeglobals `ScaleFactor`). A number in `/root/.config/meowtty/desktop-scale` changes it. GTK takes only whole numbers.
- Clipboard: `fb.py` owns CLIPBOARD and PRIMARY with the Android text (PRIMARY: Shift+Insert and a middle click paste it) (message `P` from the app) and sends a copy in X to the app (XFixes owner change, message `P`). No INCR: at most 1 MB. The app reads the Android clipboard at open and at each change (`Desktop.kt`). Only the fast path (`FbClient`) has it. A highlight in X (PRIMARY) does not go to Android: only a copy (CLIPBOARD) does. Tested 2026-11-06 with Xvfb, `fb.py` and `xclip` in the Dev app: both ways for CLIPBOARD.
- Known: the Dev and the release desktop cannot run at the same time. Both use port 5903 and the abstract X socket of `:2`.

## Controls (trackpad style)

- Drag: the pointer moves by the finger distance and stays where it is. Tap: click at the pointer. Tap twice: double click.
- Hold, then drag: the button stays down (move a window). Lift the finger to let go.
- Two fingers drag: scroll. Two fingers tap: right click.
- Three round buttons at the right edge: Close, the Android keyboard, and the keys row. The keys row is the one of the terminal (Settings, Terminal), and it floats over the bottom of the desktop. Ctrl and Alt latch; the arrows and the terminal sequences become X keys.
- The Android keyboard: a hidden text field sends what you type.
- The desktop opens in landscape only, with no rotation (user choice, 2026-10-31). It takes the size of the screen when it opens (RFB ExtendedDesktopSize). The app goes back to portrait when you close it.

## Seen (2026-10-31, Dev app, Arch)

- Full XFCE (panel, dock, wallpaper, terminal) fills the screen. A tap clicks at the pointer. Typing with the Android keyboard is exact: `echo hello world` ran.
- Not done: open the keyboard by itself when a text field has focus (needs a focus signal from the guest, for example AT-SPI), start from the app, hardware keys, speed measurement.
- Other distros: the client does not depend on the distro. Needed in the guest: Xvnc (Debian and Ubuntu: `tigervnc-standalone-server`; Arch: `tigervnc`), a desktop, and the bwrap stand-in where GTK needs it. Only Arch is tested.
