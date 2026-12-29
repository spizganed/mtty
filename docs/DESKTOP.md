# Desktop module

How a Linux desktop (KDE Plasma) runs on the phone and reaches the screen. For developers who change `Desktop.kt`, `screen.sh` or the X server.

Settings, Linux & Terminal, KDE Plasma downloads a desktop, and **Open** starts it full screen. With "Start when opened" on, opening it from the side menu starts it at once. Each install brings Firefox ESR, a file manager, a text editor, an image viewer, a PDF viewer, a terminal and a system monitor. The terminal starts `mtty-shell` (written by mttyd): the same shell, PATH and `IS_SANDBOX` as a mtty window.

- **KDE Plasma** (X11, picked first) needs `kwin-x11`: Debian 13 and Ubuntu 26.04. Ubuntu has no `startplasma-x11`, so the script starts `kwin_x11`, `kded6` and `plasmashell` itself. Colours: `plasma/mtty.colors`, `plasma/theme.sh` (OLED black, orange accent, wallpaper).
- An older Fedora or Arch system has no built-in desktop. A folder in `~/.config/mtty/desktops` adds one.

## How the picture reaches the screen

`screen.sh` and the app choose by what the guest has:

1. **Native X server (default).** `spizganed/mtty-xvfb` (MIT) is X.Org Xvfb plus our DRI3, GLX and Android patches, built for Android (bionic, API 28) as one static 2 MB file. Termux:X11 has the same idea, but its code is GPL-3 and the app takes no outside code.
   - The APK carries it as `libmtty-xvfb.so` (run `tools/fetch-xvfb.sh` before a debug build). Android lets an app start a program only from its native library folder. `Userland.startNativeX` starts it in the root folder of the Linux system before `start.sh`; `screen.sh` then starts no Xvfb (`MTTY_NATIVE_X=1`). The server runs with `-noreset`: a reset sets up the screen again and asks for the buffer again, but the app sends it once, so without `-noreset` the desktop fails after a cold start. Log: `/tmp/mtty-xserver.log`. The file `/etc/mtty-xvfb` starts Xvfb in the Linux system in place of the native server.
   - The screen is a `HardwareBuffer` (RGBX) that the app makes and sends over the abstract socket `mtty-xbuf-<package>` (`XBuffer.kt`). The server draws into it and the app shows it with no copy. After a change report the app redraws at each display frame for 0.5 s (60 per second at most). After a restart of the app process the app has no handle, so a start of the desktop starts the server again.
   - Source patches (`patch-android.py`): lock file and socket in the guest `/tmp`, no hard links, an absolute `xkbcomp` output path (`MTTY_XKBCOMP`), no `setuid` or `setgid` (Android kills an app for them).
   - GPU: clients render with their own Mesa through DRI3 (Freedreno on the Adreno). GLX is a provider with no GL (`vfb-glx.c`): direct rendering works, indirect contexts fail. MIT-SHM works with fds only (`memfd_create`): Android kills a SysV attach.
2. **Mapped file.** The distro Xvfb keeps the screen in a file (`-fbdir /tmp/mtty-fb`, an XWD image) and the app maps it (`FbClient` in `DesktopFb.kt`). The helper `mttyd/desktop/fb.py` (python3-xlib) sends the changed areas (XDamage, 8 ms batches) and the pointer shape (XFixes), and takes the input (XTest) on 127.0.0.1. Keys and buttons that are down go up when the app disconnects. `FbRenderer` (`DesktopGl.kt`) uploads only the changed area into an RGBA texture; the shader swaps blue and red. No change copies the whole screen.
3. **VNC (old fallback).** Xvnc and the own `RfbClient`, raw pixels. `screen.sh` uses it when Xvfb or python3-xlib is missing, or with `MTTY_VNC=1`.

The screen size is the phone screen in landscape (`MTTY_W`, `MTTY_H`). `/root/.config/mtty/desktop-width` (at least 640) caps the width; the app scales the picture up.

### Ports and displays

**Secret.** Each desktop start writes a random 32-character secret to `~/.config/mtty/desktop-token` (mode 600) of the Linux system. Other apps reach `127.0.0.1` but cannot read that file. The helper `fb.py` (login in `fbauth.py`) closes a client that does not send the secret first, and drops a silent one after 3 s. The Xvnc fallback uses VNC authentication with the first 8 characters as the password (`screen.sh`, `RfbClient`). PulseAudio on `127.0.0.1` needs its cookie (`~/.config/pulse/cookie` of the Linux system): programs in the system read it, other apps cannot, and a client with no cookie gets "Access denied". With no cookie check any app could record and load modules.

The apps share the phone network, so each has its own. The base is `DESKTOP_SLOT` in `app/build.gradle.kts`; the app passes `MTTY_DISPLAY`, `MTTY_FB_PORT` and `MTTY_VNC_PORT` to `screen.sh`.

| App | X display | Helper port (`fb.py`) | Xvnc port |
| --- | --- | --- | --- |
| Release | `:2` | 5903 | 5902 |
| Dev | `:12` | 5913 | 5912 |

## GPU and compositing

On an Adreno GPU (`/dev/kgsl-3d0`), `gpu.sh` installs the Mesa build of `lfdevs/mesa-for-android-container` (MIT, downloaded at desktop install) and writes `/etc/mtty-gpu`. Delete that file to go back to llvmpipe. `screen.sh` then picks the driver by X server:
- **Native server and `Xvfb-mtty`** (the DRI3 patch as a binary from the release `XVFB_TAG`, checked by SHA-256): `MESA_LOADER_DRIVER_OVERRIDE=kgsl` (Freedreno with DRI3). SDL and Qt keep EGL (`SDL_VIDEO_X11_FORCE_EGL`, `QT_XCB_GL_INTEGRATION=xcb_egl`).
- **Distro Xvfb:** `zink` with `LIBGL_KOPPER_DRI2=1 MESA_VK_WSI_DEBUG=sw`. Freedreno cannot run there (needs DRI3: "XIO: fatal IO error 25"); `GALLIUM_DRIVER=zink` alone shows a black window.
- No GPU file: `LIBGL_ALWAYS_SOFTWARE=1`. The distro llvmpipe of Ubuntu 26.04 (LLVM 21) stops with "Illegal instruction"; the llvmpipe of the new Mesa runs.

Mesa 27 r1 is 5 times slower on Wayland (issue 111 of that repo). X11 is not affected.

Compositing is off (`KWIN_COMPOSE=N`, `QT_QUICK_BACKEND=software`). KWin with OpenGL needs dma-buf import in the client Mesa, and kgsl is no DRM node. A fork (`spizganed/mesa-for-android-container`, branch `mtty-dmabuf`) makes it work, but it gave no speed gain (compositing costs about 25 % in a 720p video). Its gain is the look.

Open: WebGL in Firefox ESR; Plasma with a GL compositor.

## Video and Firefox

- VLC: `screen.sh` sets `vout=xcb_x11` in `vlcrc` when the user set no output (the `gl` output caused late pictures). `xcb_x11` needs SysV shared memory, which fastroot has; `screen.sh` tests `shmget` and sets `vout=gl` where it fails. `gl` was black in an `import` screenshot (not seen on the real screen). `gles2`, `glx` and `xcb_xv` fail.
- Firefox (`desktops/firefox.sh`, `screen.sh`) drops 1.2 % of 1080p60 H.264 frames with these steps: `MOZ_WEBRENDER=1` through the wrapper `/usr/local/bin/firefox-esr` when `/etc/mtty-gpu` exists (Firefox sees the driver as software); `layout.frame_rate=120` in `mtty.cfg` (software vsync ran at 59 Hz); h264ify (YouTube sent VP9); the desktop pinned to the fast cores with a priority loop for Firefox, VLC and Xvfb; a 1600 px wide screen. Also uBlock Origin, the sandbox bar hidden and a fractional scale (`layout.css.devPixelsPerPx`).
- Firefox 157 and 159 crash their content processes under proot and fastroot ("Shared memory PlatformHandle is not safe to map"): SELinux denies `open("/proc/self/fd/N")` on a memfd. `MOZ_SHM_NO_SEALS=1` (set by `screen.sh`) ends the seal check.

## Sound

`screen.sh` starts PulseAudio with a TCP module on 127.0.0.1 (cookie check, `auth-cookie-enabled=1`) and a pipe sink that writes raw PCM (16 bit, 48 kHz, stereo) into the FIFO `/tmp/mtty-audio`. Programs use `PULSE_SERVER=tcp:127.0.0.1:<port>` (a free port, written to `/tmp/mtty-pulse-port`). The app reads the FIFO while the desktop shows and plays it with an AudioTrack (`PipeAudio.kt`).
Sound outside the desktop is Linux sound (`docs/SERVICES.md`): a second PulseAudio with its own socket and pipe.

## Scale and clipboard

- **Size and Sharpness** on the desktop page write `desktop-scale` and `desktop-width`.
- **Scale:** `screen.sh` sets 200 % (`QT_SCREEN_SCALE_FACTORS`, `GDK_SCALE`, kdeglobals `ScaleFactor`), less on a smaller screen width (1.33 at 1600 px). A number in `/root/.config/mtty/desktop-scale` overrides it. GTK takes only whole numbers.
- **Clipboard** (mapped-file path only): `fb.py` owns CLIPBOARD and PRIMARY with the Android text (message `P`; Shift+Insert and a middle click paste PRIMARY). A copy in X goes to the app as `P`. No INCR: 1 MB at most. The app reads the Android clipboard at open and at each change. A highlight in X (PRIMARY) does not go to Android.

## Controls (trackpad style)

- Drag moves the pointer by the finger distance. Tap clicks; two taps double click. A tap where the pointer is a text cursor opens the Android keyboard. Hold, then drag keeps the button down (move a window).
- Two fingers drag: scroll. Two fingers tap: right click. Three fingers tap: middle click.
- Four round buttons at the right edge: Close, the Android keyboard, the gamepad and the keys row (the one of the terminal, Settings, Linux & Terminal, Terminal; Ctrl and Alt latch; a key holds down with the finger). The keyboard is a hidden text field.
- The gamepad has a camera drag (message `R` of `fb.py`).
- The desktop opens in landscape only. It flips between the two landscape sides (`SCREEN_ORIENTATION_SENSOR_LANDSCAPE`), takes the screen size at open (RFB ExtendedDesktopSize) and hands the orientation back to the phone (auto-rotate) on close.
- Not done: open the keyboard when a text field gets focus with no tap (needs a focus signal from the guest, for example AT-SPI), and hardware keys.

## A desktop is a folder

Each desktop is a folder of plain files in `~/.config/mtty/desktops/<id>/` inside the Linux system. The app copies its built-in desktops there (`app/src/main/assets/desktops/`). To add a desktop, make a new folder. No app rebuild.

| File | Meaning |
| --- | --- |
| `label`, `line` | Name and one line of text on the Desktop page |
| `size` | Install size in MB (a hint) |
| `probe` | A path from the system root. It exists when the desktop is installed |
| `order` | Optional number. Lower comes first |
| `distros` | Distro ids, for example `debian ubuntu`. No file: all |
| `install.sh` | Installs the programs, as root. It reads `/etc/os-release` and picks the package manager |
| `start.sh` | Sources `../screen.sh` (X screen, helper, environment), then starts the desktop |

- A built-in folder holds a file `.default`: the app replaces the folder at each start. Delete `.default` to keep your changes.
- A failed start shows "The desktop did not start. The log is below." with the end of `/tmp/mtty-desktop-install.log` and `/tmp/mtty-desktop.log` (`Userland.desktopLog`).
- Before a start, the app puts a stand-in for bubblewrap in `/usr/local/bin/bwrap` and the wallpaper in `~/.local/share/mtty/wallpaper.png`. GTK 4 and libwnck load icons through glycin, which starts `bwrap` (Arch, Ubuntu 26.04), and bwrap does not run under fastroot.
- The client does not depend on the distro. The guest needs a desktop, an X server (native, Xvfb with python3-xlib, or Xvnc) and the bwrap stand-in where GTK needs it.

## Benchmark

`tools/desktop-bench.sh` runs on the phone host while the desktop of the Dev app shows on the `pp display hidden` screen. The first run installs VLC, ffmpeg and Neverball and downloads Big Buck Bunny (CC BY 3.0, Blender Foundation). It measures VLC on 720p60 and 1080p60 clips (30 s, full screen), Neverball for 20 s at 2400x1080 with no vsync (`GALLIUM_HUD`), and the frames per second that the app draws (the `fb` lines of the debug log).
Two runs differ by about 10 frames/s: compare medians of 2 or 3 runs. Keep the phone awake and the Dev app on the hidden display: when it leaves, the result says "app: no log" (the log buffer is 256 KB). A loaded phone (for example right after a Gradle build) causes late VLC pictures.
