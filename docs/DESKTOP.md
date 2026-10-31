# Desktop (test)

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

Install the stand-in for bubblewrap first: `cp docs/bwrap-proot.sh /usr/local/bin/bwrap; chmod +x /usr/local/bin/bwrap`. GTK 4 and libwnck load icons through glycin, which starts `bwrap`; bwrap does not work under proot, and without the stand-in xfce4-panel and xfdesktop crash.

Do not use `dbus-run-session xfce4-session`: it exits after about 10 s under proot.

## Seen (2026-10-31, Dev app, Arch)

- The picture shows in the app. A tap clicks. The Type button sends text. Enter sends Enter: `uname -m` ran in the desktop terminal.
- With the bwrap stand-in, the full XFCE desktop runs: panel, dock, wallpaper, terminal. Raw updates only: the speed is not measured.
- Not done: start from the app, resize to the screen, right click, scroll, clipboard, hardware keys, GPU.
