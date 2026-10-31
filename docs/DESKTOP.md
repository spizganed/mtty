# Desktop module

One tap installs and starts a desktop. Both desktops start dark, with a black wallpaper and the MeowTTY logo (`assets/wallpaper.png`, made from `art/head.svg`). Two desktops: KDE Plasma (X11, where the distro has `kwin-x11`: Debian 13 and Ubuntu 26.04; Ubuntu has no `startplasma-x11`, so the script starts `kwin_x11`, `kded6` and `plasmashell` itself) and XFCE (light, all distros). Arch Linux ARM has no X11 KWin, so Arch offers XFCE only. The app picks Plasma first when it can. The code is in `Desktop.kt` and `Userland.kt` (`DesktopKind`, `installDesktop`, `startDesktop`); the start scripts are `app/src/main/assets/desktop-plasma.sh` and `desktop-xfce.sh`.

Settings, System, Desktop shows a Linux desktop full screen. The app has its own VNC client (`Desktop.kt`): no other app is involved.

## Start the desktop in the Linux system

Install on Arch: `pacman -S tigervnc xfce4`. Then run this script. Xvnc listens on 127.0.0.1:5902 only, with no login.

```sh
#!/bin/sh
export DISPLAY=:2 LIBGL_ALWAYS_SOFTWARE=1 XDG_RUNTIME_DIR=/tmp/xdg
mkdir -p $XDG_RUNTIME_DIR; chmod 700 $XDG_RUNTIME_DIR
pgrep Xvnc >/dev/null || { Xvnc :2 -geometry 1080x1920 -depth 24 -SecurityTypes None -localhost yes -rfbport 5902 & sleep 3; }
eval $(dbus-launch --sh-syntax)
xfwm4 --compositor=off &
sleep 2
xfdesktop &
xfce4-panel &
sleep 3
xfce4-terminal &
wait
```

The app puts a stand-in for bubblewrap in `/usr/local/bin/bwrap` when it starts the desktop (`app/src/main/assets/bwrap`; by hand: `cp` it there and `chmod +x`). GTK 4 and libwnck load icons through glycin, which starts `bwrap` (Arch, Ubuntu 26.04); bwrap does not work under proot, and without the stand-in xfce4-panel and xfdesktop crash.

Do not use `dbus-run-session xfce4-session`: it exits after about 10 s under proot.

## Controls (trackpad style)

- Drag: the pointer moves by the finger distance and stays where it is. Tap: click at the pointer. Tap twice: double click.
- Hold, then drag: the button stays down (move a window). Lift the finger to let go.
- Two fingers drag: scroll. Two fingers tap: right click.
- The Keyboard button opens the Android keyboard. A hidden text field sends what you type. Esc, Tab and Enter are buttons.
- The desktop opens in landscape only, with no rotation (user choice, 2026-10-31). It takes the size of the screen when it opens (RFB ExtendedDesktopSize). The app goes back to portrait when you close it.

## Seen (2026-10-31, Dev app, Arch)

- Full XFCE (panel, dock, wallpaper, terminal) fills the screen. A tap clicks at the pointer. Typing with the Android keyboard is exact: `echo hello world` ran.
- Not done: open the keyboard by itself when a text field has focus (needs a focus signal from the guest, for example AT-SPI), start from the app, hardware keys, clipboard, speed measurement, GPU.
- Other distros: the client does not depend on the distro. Needed in the guest: Xvnc (Debian and Ubuntu: `tigervnc-standalone-server`; Arch: `tigervnc`), a desktop, and the bwrap stand-in where GTK needs it. Only Arch is tested.
