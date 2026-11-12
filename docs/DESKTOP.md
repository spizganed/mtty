# Desktop module

One tap installs and starts a desktop. Each install brings a small set of apps: Firefox ESR, a file manager, a text editor, an image viewer, a PDF viewer, a terminal and a system monitor. The terminal of the desktop starts `meowtty-shell` (written by meowttyd): the same shell, PATH and `IS_SANDBOX` as a MeowTTY window. Plasma gets the MeowTTY colours (`plasma/MeowTTY.colors`, `plasma/theme.sh`): OLED black, the orange accent, the wallpaper. Two desktops: KDE Plasma (X11, where the distro has `kwin-x11`: Debian 13 and Ubuntu 26.04; Ubuntu has no `startplasma-x11`, so the script starts `kwin_x11`, `kded6` and `plasmashell` itself) and XFCE (light, all distros). Arch offers XFCE only (no X11 KWin). The app picks Plasma first.

Settings, System, Desktop shows a Linux desktop full screen. No other app is involved.

## The picture path

- Fast path (2026-11-03): Xvfb keeps the screen in a file (`-fbdir /tmp/meowtty-fb`, an XWD image). The app maps the same file (`FbClient` in `DesktopFb.kt`). The helper `meowttyd/desktop/fb.py` (python3-xlib) sends the changed areas (XDamage, 8 ms batches) and the pointer shape (XFixes), and takes the input (XTest) on 127.0.0.1:5903. The changed areas add up until the next display frame. `FbRenderer` (`DesktopGl.kt`, a GLSurfaceView under the Compose layer) then uploads only that area from the mapped file into an RGBA texture (`GL_UNPACK_ROW_LENGTH`). The bytes stay B G R X; the shader swaps blue and red. The Compose layer draws only the pointer. No pixel goes through a socket, and the app makes no copy of the screen.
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
  - DRI3 (2026-11-03): `spizganed/meowtty-xvfb` (public) adds a small DRI3 to Xvfb (`vfb-dri3.c`, MIT, our own code after the idea of Termux:X11). PixmapFromBuffers takes one linear fd (modifier `LINEAR` or 1274, the "raw mappable fd" of the Adreno Mesa), maps it and uses the memory as the pixmap; Present copies it into the screen. `build.sh` builds it from the distro source into `/usr/local/bin/Xvfb-meowtty`; its workflow builds it for Ubuntu 26.04 and Debian 13 at each `v*` tag, and `gpu.sh` downloads the binary of the release `XVFB_TAG` and checks its SHA-256. With it, `screen.sh` sets `MESA_LOADER_DRIVER_OVERRIDE=kgsl`: Freedreno with no Zink. glmark2-es2 (same 6 scenes): 291 (Zink 180, CPU 59); glmark2 (GL): 257. The frames land in the `-fbdir` file, so the app needs no change.
  - Next steps: Plasma with a GL compositor and Qt Quick on GL (today `KWIN_COMPOSE=N`, `QT_QUICK_BACKEND=software`); a small DRI3 in Xvfb to skip the Vulkan copy; WebGL in Firefox ESR.
- The screen size is the phone screen in landscape (`MEOWTTY_W`, `MEOWTTY_H`); Xvfb keeps it while it runs.
- Firefox 157 and 159 crash their content processes under proot and fastroot ("Shared memory PlatformHandle is not safe to map"). Cause: Android's SELinux denies `open("/proc/self/fd/N")` on a memfd, and the child waits for memfd seals. `MOZ_SHM_NO_SEALS=1` ends the seal check; with the sandbox off, Firefox 159 runs. `screen.sh` sets the `MOZ_*` variables.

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

## A native X server

Termux:X11 is fast because its X server runs natively in the app (not under proot) and draws into an AHardwareBuffer that Android shows with no copy. We write our own (its code is GPL-3, and the app takes no outside code): `spizganed/meowtty-xvfb` (MIT, X.Org Xvfb plus our DRI3, GLX and Android patches), built for Android (bionic, API 28) as one static file of 2 MB. Natively it is faster than under proot (x11perf: rectangles 17 M/s against 6.7 M/s, PutImage 1.8x).

How it runs (all done, `meowtty-xvfb` v5):
- The APK carries it as `libmeowtty-xvfb.so` (`tools/fetch-xvfb.sh` before a debug build). Android lets an app start a program only from its native library folder. `Userland.startNativeX` starts it in the root folder of the Linux system before `start.sh`; `screen.sh` then starts no Xvfb (`MEOWTTY_NATIVE_X=1`). Log: `/tmp/meowtty-xserver.log`. The file `/etc/meowtty-proot-x` in the Linux system gives the old Xvfb under proot.
- The source patches (`patch-android.py`): the lock file and the socket in the `/tmp` of the guest, no hard links, an absolute `xkbcomp` output path (`MEOWTTY_XKBCOMP` runs `xkbcomp` through proot), and no `setuid` or `setgid` (Android kills an app for them).
- The screen is a `HardwareBuffer` (RGBX) that the app makes and sends over the abstract socket `meowtty-xbuf-<package>` (`XBuffer.kt`). The server draws into it; the app shows it with no copy. After each change report the app redraws at each display frame for 0.5 s, at most 60 times a second. After a restart of the app process the app has no handle: a start of the desktop starts the server again.
- GPU: clients render with their own Mesa through DRI3 (Freedreno on the Adreno). GLX is a provider with no GL (`vfb-glx.c`): direct rendering works (`glxinfo -B`: freedreno, OpenGL 4.6), indirect contexts fail. MIT-SHM works with fds only (`memfd_create`): a SysV attach is killed by Android.
- Speed (the app drawing, phone awake): glmark2-es2 153 fps, VLC 720p60 52 fps, 1080p60 38 fps, Neverball 36 fps. The guest is the limit: VLC decodes on the CPU.

Compositing is off. KWin with OpenGL compositing needs dma-buf import in the client Mesa; kgsl is no DRM node, so it reports none. A fork with 1 line in `fd_init_screen_caps` (`spizganed/mesa-for-android-container`, branch `meowtty-dmabuf`) makes it work, but a fair test showed no speed gain: compositing costs about 25 % in a 720p video. Its gain is the look (shadows, translucent windows). Rule for benchmarks: keep the phone awake, or the test display runs at 30 Hz.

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

PulseAudio starts with the desktop (`screen.sh`) with only two modules: a TCP port on 127.0.0.1 for the programs (`PULSE_SERVER=tcp:127.0.0.1:<port>`; `screen.sh` takes a free port and writes it to `/tmp/meowtty-pulse-port`, because all apps share the phone network) and a pipe sink that writes raw PCM (16 bit, 48 kHz, stereo) into the FIFO `/tmp/meowtty-audio`. The app reads the FIFO while the desktop shows and plays it with an AudioTrack (`DesktopAudio.kt`). A `pacat` noise from a shell reached the track (2026-11-03).
- Was (until 2026-11-06): a Unix socket. Under fastroot a client dies right after the login (the socket credentials fail), so VLC logged "alsa audio output error" and dropped video frames. Is: TCP, which VLC uses with `--aout pulse` with no error.

## Scale and clipboard

- Scale: `screen.sh` sets 200 % (`QT_SCREEN_SCALE_FACTORS`, `GDK_SCALE`, kdeglobals `ScaleFactor`). A number in `/root/.config/meowtty/desktop-scale` changes it. GTK takes only whole numbers.
- Clipboard: `fb.py` owns CLIPBOARD and PRIMARY with the Android text (PRIMARY: Shift+Insert and a middle click paste it) (message `P` from the app) and sends a copy in X to the app (XFixes owner change, message `P`). No INCR: at most 1 MB. The app reads the Android clipboard at open and at each change (`Desktop.kt`). Only the fast path (`FbClient`) has it. A highlight in X (PRIMARY) does not go to Android: only a copy (CLIPBOARD) does. Tested 2026-11-06 with Xvfb, `fb.py` and `xclip` in the Dev app: both ways for CLIPBOARD.
- Ports and display (2026-11-06): the apps share the network of the phone, so each has its own. Release: X display `:2`, helper port 5903, Xvnc 5902. Dev: `:12`, 5913, 5912 (`DESKTOP_SLOT` in `app/build.gradle.kts`; the app passes `MEOWTTY_DISPLAY`, `MEOWTTY_FB_PORT` and `MEOWTTY_VNC_PORT` to `screen.sh`). Was: both used 5903 and `:2`, so a Dev desktop blocked the release desktop (it showed, but took no input).

## Controls (trackpad style)

- Drag: the pointer moves by the finger distance and stays where it is. Tap: click at the pointer. Tap twice: double click.
- Hold, then drag: the button stays down (move a window). Lift the finger to let go.
- Two fingers drag: scroll. Two fingers tap: right click.
- Three round buttons at the right edge: Close, the Android keyboard, and the keys row. The keys row is the one of the terminal (Settings, Terminal), and it floats over the bottom of the desktop. Ctrl and Alt latch; the arrows and the terminal sequences become X keys.
- The Android keyboard: a hidden text field sends what you type.
- The desktop opens in landscape only. It flips between the two landscape sides with the phone (`SCREEN_ORIENTATION_SENSOR_LANDSCAPE`) and never goes to portrait (user choice, 2026-11-06; was: fixed landscape). The flip works on the phone (user, 2026-11-07). It takes the size of the screen when it opens (RFB ExtendedDesktopSize). The app goes back to portrait when you close it.

## Seen (2026-10-31, Dev app, Arch)

- Full XFCE (panel, dock, wallpaper, terminal) fills the screen. A tap clicks at the pointer. Typing with the Android keyboard is exact: `echo hello world` ran.
- Not done: open the keyboard by itself when a text field has focus (needs a focus signal from the guest, for example AT-SPI), start from the app, hardware keys, speed measurement.
- Other distros: the client does not depend on the distro. Needed in the guest: Xvnc (Debian and Ubuntu: `tigervnc-standalone-server`; Arch: `tigervnc`), a desktop, and the bwrap stand-in where GTK needs it. Only Arch is tested.

- Measured 2026-11-06 (Dev Ubuntu, 1080p60 H.264 in VLC, fullscreen, 1200 frames): 26 to 71 late pictures (2 to 6 %) on a quiet phone, 285 right after a Gradle build. VLC and the X server use little CPU: a loaded phone causes the late pictures, not the frame copy. `vblank_mode=0` and `--avcodec-hw=none` did not help.
- Found 2026-11-06: VLC's `gl` output is the cause of the late pictures (8 % with no sound, 15 to 40 % with sound: the app reads the sound pipe at the same time). VLC `xcb_x11` gave 0 late pictures and 0 sound stalls in 9 runs. `screen.sh` sets `vout=xcb_x11` in `vlcrc` when the user has not set an output.
  Found 2026-11-07 in the release app (fastroot): `xcb_x11` needs SysV shared memory and `shmget` fails there ("Function not implemented"), so VLC made no picture. Is: `screen.sh` tests `shmget` and sets `vout=gl` where it fails. `gl` was black in an `import` screenshot: not seen on the real screen yet. `gles2`, `glx` and `xcb_xv` fail to create a video output.
- Video (`desktops/firefox.sh`, `screen.sh`; test: 1080p60 H.264, fullscreen, 5459 frames): 26 % dropped at the start, 1.2 % at the end. Steps, in order of effect: `MOZ_WEBRENDER=1` through the wrapper `/usr/local/bin/firefox-esr` when `/etc/meowtty-gpu` exists (Firefox sees the driver as software and blocks hardware WebRender); `layout.frame_rate=120` in `meowtty.cfg` (the software vsync ran at 59 Hz and beat against 60 fps); h264ify (YouTube sent VP9); the desktop pinned to the fast cores; a priority loop for Firefox, VLC and Xvfb; a 1600 px wide screen. Also: uBlock Origin, the sandbox bar hidden, a fractional scale (`layout.css.devPixelsPerPx`).
- Smaller screen: `/root/.config/meowtty/desktop-width` (at least 640) caps the X screen width; the app scales the picture up. The default scale follows the width (2 at 2400 px). The desktop hides the system bars. Keys of the row hold down with the finger; a side button shows a gamepad with a camera drag (`R` of fb.py).
