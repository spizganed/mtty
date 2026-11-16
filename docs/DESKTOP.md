# Desktop module

This is an explanation and reference for the desktop module: how a Linux desktop (KDE Plasma or XFCE) runs on the phone and reaches the screen. It is for developers who change `Desktop.kt`, `screen.sh` or the X server.

One tap in Settings, System, Desktop installs and starts a desktop. It shows full screen, and no other app is involved. Each install brings Firefox ESR, a file manager, a text editor, an image viewer, a PDF viewer, a terminal and a system monitor.
The terminal of the desktop starts `meowtty-shell` (written by meowttyd): the same shell, PATH and `IS_SANDBOX` as a MeowTTY window.

Two desktops exist. The app picks Plasma first.
- **KDE Plasma** (X11) needs `kwin-x11`: Debian 13 and Ubuntu 26.04. Ubuntu has no `startplasma-x11`, so the script starts `kwin_x11`, `kded6` and `plasmashell` itself. Plasma gets the MeowTTY colours (`plasma/MeowTTY.colors`, `plasma/theme.sh`): OLED black, the orange accent and the wallpaper.
- **XFCE** is the light option and works on all distros. Arch offers XFCE only (no X11 KWin).

## How the picture reaches the screen

Three paths exist. `screen.sh` and the app choose by what the guest has: the native server (`MEOWTTY_NATIVE_X=1`), the distro Xvfb with `fb.py`, or Xvnc.

1. **Native X server (default).** `spizganed/meowtty-xvfb` (MIT) is X.Org Xvfb plus our DRI3, GLX and Android patches, built for Android (bionic, API 28) as one static file of 2 MB. Termux:X11 has the same idea, but its code is GPL-3 and the app takes no outside code.
   - The APK carries it as `libmeowtty-xvfb.so` (run `tools/fetch-xvfb.sh` before a debug build). Android lets an app start a program only from its native library folder. `Userland.startNativeX` starts it in the root folder of the Linux system before `start.sh`. `screen.sh` then starts no Xvfb (`MEOWTTY_NATIVE_X=1`). The log is `/tmp/meowtty-xserver.log`. The file `/etc/meowtty-proot-x` gives the old Xvfb under proot.
   - The screen is a `HardwareBuffer` (RGBX) that the app makes and sends over the abstract socket `meowtty-xbuf-<package>` (`XBuffer.kt`). The server draws into it and the app shows it with no copy. After each change report the app redraws at each display frame for 0.5 s, at most 60 times a second. After a restart of the app process the app has no handle, so a start of the desktop starts the server again.
   - The source patches (`patch-android.py`): the lock file and the socket in the `/tmp` of the guest, no hard links, an absolute `xkbcomp` output path (`MEOWTTY_XKBCOMP` runs `xkbcomp` through proot) and no `setuid` or `setgid` (Android kills an app for them).
   - GPU: clients render with their own Mesa through DRI3 (Freedreno on the Adreno). GLX is a provider with no GL (`vfb-glx.c`): direct rendering works (`glxinfo -B`: freedreno, OpenGL 4.6), indirect contexts fail. MIT-SHM works with fds only (`memfd_create`): Android kills a SysV attach.
2. **Mapped file.** The distro Xvfb keeps the screen in a file (`-fbdir /tmp/meowtty-fb`, an XWD image). The app maps the same file (`FbClient` in `DesktopFb.kt`).
   - The helper `meowttyd/desktop/fb.py` (python3-xlib) sends the changed areas (XDamage, 8 ms batches) and the pointer shape (XFixes), and takes the input (XTest) on 127.0.0.1.
   - `FbRenderer` (`DesktopGl.kt`, a GLSurfaceView under the Compose layer) uploads only the changed area from the file into an RGBA texture. The bytes stay B G R X, and the shader swaps blue and red. No pixel goes through a socket.
   - Was: each change copied the whole screen into a Bitmap, and Android uploaded it at each frame. Is: the area upload (a full 2400x1080 upload takes 3.6 ms).
3. **VNC (old).** Xvnc on 127.0.0.1 and the own client (`RfbClient`), raw pixels. `screen.sh` uses it when Xvfb or python3-xlib is missing (an older install), or with `MEOWTTY_VNC=1`.

The screen size is the phone screen in landscape (`MEOWTTY_W`, `MEOWTTY_H`). `/root/.config/meowtty/desktop-width` (at least 640) caps the width, and the app scales the picture up.

### Ports and displays

The apps share the phone network, so each has its own. The base is `DESKTOP_SLOT` in `app/build.gradle.kts`; the app passes `MEOWTTY_DISPLAY`, `MEOWTTY_FB_PORT` and `MEOWTTY_VNC_PORT` to `screen.sh`.

| App | X display | Helper port (`fb.py`) | Xvnc port |
| --- | --- | --- | --- |
| Release | `:2` | 5903 | 5902 |
| Dev | `:12` | 5913 | 5912 |

## GPU and compositing

On an Adreno GPU (`/dev/kgsl-3d0`), `gpu.sh` installs the Mesa build of `lfdevs/mesa-for-android-container` (MIT, a download at desktop install) and writes `/etc/meowtty-gpu`. Delete that file to go back to llvmpipe.
Then `screen.sh` picks the driver by X server:
- **Native server:** `MESA_LOADER_DRIVER_OVERRIDE=kgsl` (Freedreno with DRI3). SDL and Qt keep EGL (`SDL_VIDEO_X11_FORCE_EGL`, `QT_XCB_GL_INTEGRATION=xcb_egl`).
- **`Xvfb-meowtty`** (the same DRI3 patch as a binary from the release `XVFB_TAG`, checked by SHA-256): also `kgsl`.
- **Distro Xvfb:** `zink` with `LIBGL_KOPPER_DRI2=1 MESA_VK_WSI_DEBUG=sw` (OpenGL on Turnip, the Vulkan driver copies each frame with the CPU). Freedreno cannot run there: it needs DRI3, and the client stops with "XIO: fatal IO error 25". `GALLIUM_DRIVER=zink` alone shows a black window.
- No GPU file: `LIBGL_ALWAYS_SOFTWARE=1`. The distro llvmpipe of Ubuntu 26.04 (LLVM 21) stops with "Illegal instruction"; the llvmpipe of the new Mesa runs.

Mesa 27 r1 is 5 times slower on Wayland (issue 111 of that repo). The X11 path is not affected.

Compositing is off (`KWIN_COMPOSE=N`, `QT_QUICK_BACKEND=software`). KWin with OpenGL needs dma-buf import in the client Mesa, and kgsl is no DRM node. A fork with 1 line in `fd_init_screen_caps` (`spizganed/mesa-for-android-container`, branch `meowtty-dmabuf`) makes it work, but a test showed no speed gain: compositing costs about 25 % in a 720p video. Its gain is the look (shadows, translucent windows).

Open: WebGL in Firefox ESR; Plasma with a GL compositor.

## Video and Firefox

- VLC: `screen.sh` sets `vout=xcb_x11` in `vlcrc` when the user has set no output, because VLC's `gl` output caused late pictures. `xcb_x11` needs SysV shared memory, and `shmget` fails under fastroot, so `screen.sh` tests `shmget` and sets `vout=gl` where it fails. Not seen on the real screen: `gl` was black in an `import` screenshot. `gles2`, `glx` and `xcb_xv` fail to create a video output.
- Firefox (`desktops/firefox.sh`, `screen.sh`). A 1080p60 H.264 test dropped 26 % of the frames at the start and 1.2 % at the end with these steps:
  - `MOZ_WEBRENDER=1` through the wrapper `/usr/local/bin/firefox-esr` when `/etc/meowtty-gpu` exists (Firefox sees the driver as software and blocks hardware WebRender).
  - `layout.frame_rate=120` in `meowtty.cfg` (the software vsync ran at 59 Hz and beat against 60 fps).
  - h264ify (YouTube sent VP9), the desktop pinned to the fast cores, a priority loop for Firefox, VLC and Xvfb, and a 1600 px wide screen.
  - Also uBlock Origin, the sandbox bar hidden and a fractional scale (`layout.css.devPixelsPerPx`).
- Firefox 157 and 159 crash their content processes under proot and fastroot ("Shared memory PlatformHandle is not safe to map"). Android's SELinux denies `open("/proc/self/fd/N")` on a memfd, and the child waits for memfd seals. `MOZ_SHM_NO_SEALS=1` ends the seal check. `screen.sh` sets the `MOZ_*` variables.

## Sound

`screen.sh` starts PulseAudio with two modules: a TCP port on 127.0.0.1 for the programs and a pipe sink that writes raw PCM (16 bit, 48 kHz, stereo) into the FIFO `/tmp/meowtty-audio`.
- Programs use `PULSE_SERVER=tcp:127.0.0.1:<port>`. `screen.sh` takes a free port and writes it to `/tmp/meowtty-pulse-port`.
- The app reads the FIFO while the desktop shows and plays it with an AudioTrack (`DesktopAudio.kt`).
- Was: a Unix socket. Under fastroot a client dies right after the login (the socket credentials fail). Is: TCP, which VLC uses with `--aout pulse` with no error.

## Scale and clipboard

- **Scale:** `screen.sh` sets 200 % (`QT_SCREEN_SCALE_FACTORS`, `GDK_SCALE`, kdeglobals `ScaleFactor`). It shrinks with a smaller screen width (1.33 at 1600 px). A number in `/root/.config/meowtty/desktop-scale` overrides it. GTK takes only whole numbers.
- **Clipboard:** `fb.py` owns CLIPBOARD and PRIMARY with the Android text (message `P` from the app; Shift+Insert and a middle click paste PRIMARY). A copy in X (XFixes owner change) goes to the app as message `P`. There is no INCR: 1 MB at most.
  The app reads the Android clipboard at open and at each change (`Desktop.kt`). A highlight in X (PRIMARY) does not go to Android: only a copy (CLIPBOARD) does. Only the mapped-file path (`FbClient`) has it.

## Controls (trackpad style)

- Drag: the pointer moves by the finger distance and stays where it is. Tap: click at the pointer. Tap twice: double click.
- Hold, then drag: the button stays down (move a window). Lift the finger to let go.
- Two fingers drag: scroll. Two fingers tap: right click.
- Three round buttons at the right edge: Close, the Android keyboard and the keys row. The keys row is the one of the terminal (Settings, Terminal) and floats over the bottom of the desktop. Ctrl and Alt latch; the arrows and the terminal sequences become X keys. A key of the row holds down with the finger.
- The Android keyboard: a hidden text field sends what you type.
- A side button shows a gamepad with a camera drag (message `R` of `fb.py`).
- The desktop opens in landscape only. It flips between the two landscape sides with the phone (`SCREEN_ORIENTATION_SENSOR_LANDSCAPE`), takes the screen size when it opens (RFB ExtendedDesktopSize) and goes back to portrait when you close it. The flip works on the phone.
- Not done: open the keyboard by itself when a text field gets focus (needs a focus signal from the guest, for example AT-SPI), and hardware keys.

## A desktop is a folder

Each desktop is a folder of plain files in `~/.config/meowtty/desktops/<id>/` inside the Linux system. The app copies its built-in desktops there (`app/src/main/assets/desktops/`). To add a desktop, make a new folder. No rebuild of the app is needed.

| File | Meaning |
| --- | --- |
| `label`, `line` | The name and one line of text on the Desktop page. |
| `size` | The install size in MB (a hint). |
| `probe` | A path from the root of the system. It exists when the desktop is installed. |
| `order` | A number. A lower number comes first. Optional. |
| `distros` | The distro ids this desktop is for, for example `debian ubuntu`. No file: all distros. |
| `install.sh` | Installs the programs. It runs as root in the Linux system. It reads `/etc/os-release` and picks the package manager. |
| `start.sh` | Sources `../screen.sh` (the X screen, the helper and the environment), then starts the desktop. |

- A built-in folder holds a file named `.default`: the app replaces the folder at each start. Delete `.default` to keep your own changes.
- Settings, System, Desktop has "Reload the list" and "Show the log". The logs are `/tmp/meowtty-desktop-install.log` and `/tmp/meowtty-desktop.log`.
- Before it starts a desktop, the app puts a stand-in for bubblewrap in `/usr/local/bin/bwrap` and the wallpaper in `~/.local/share/meowtty/wallpaper.png`. GTK 4 and libwnck load icons through glycin, which starts `bwrap` (Arch, Ubuntu 26.04), and bwrap does not run under proot.
- Do not use `dbus-run-session xfce4-session` in a `start.sh`: it exits after about 10 s under proot.
- Other distros: the client does not depend on the distro. The guest needs a desktop, an X server (native, Xvfb with python3-xlib, or Xvnc) and the bwrap stand-in where GTK needs it.

## Benchmark

`tools/desktop-bench.sh` runs on the phone host while the desktop of the Dev app shows on the `pp display hidden` screen. The first run installs VLC, ffmpeg and Neverball and downloads Big Buck Bunny (CC BY 3.0, Blender Foundation).
It measures VLC on a 720p60 and a 1080p60 clip (30 s each, full screen), Neverball for 20 s at 2400x1080 with no vsync (Mesa `GALLIUM_HUD`), and the frames per second that the app draws (the `fb` lines of the debug log).
Two runs differ by about 10 frames/s, so compare the medians of 2 or 3 runs. Keep the phone awake and the Dev app on the hidden display: when it leaves, the result says "app: no log" (the phone log buffer is 256 KB).

Measurements on the Dev Ubuntu with Plasma (guest frames per second; unverified in this check, from earlier runs):
- Native server, the app drawing: glmark2-es2 153 fps, VLC 720p60 52, 1080p60 38, Neverball 36. The guest is the limit: VLC decodes on the CPU.
- Mapped file with the `Xvfb-meowtty` DRI3 build: glmark2-es2 291 (Zink 180, llvmpipe 59), glmark2 (GL) 257.
- Native X is faster than the same server under proot (x11perf: rectangles 17 M/s against 6.7 M/s, PutImage 1.8 times).
- The app uses about 36 % CPU in both the VNC and the mapped-file path. VNC gives 43 updates/s (37 MB/s through the socket) and the mapped file 80 to 90 updates/s (Firefox ESR, 30 wheel steps a second).
- VLC 1080p60 H.264 (1200 frames) shows 2 to 6 % late pictures on a quiet phone and 285 late pictures right after a Gradle build: a loaded phone causes them.
