#!/bin/sh
# Starts KDE Plasma (X11) under Xvnc on 127.0.0.1:5902. The app starts and stops this.
# Debian has startplasma-x11. Ubuntu 26.04 (Plasma 6.6) has only kwin_x11 and plasmashell: start those two.
export DISPLAY=:2 XDG_RUNTIME_DIR=/tmp/xdg LIBGL_ALWAYS_SOFTWARE=1 QT_QUICK_BACKEND=software KWIN_COMPOSE=N
mkdir -p "$XDG_RUNTIME_DIR"; chmod 700 "$XDG_RUNTIME_DIR"
Xvnc :2 -geometry 1080x1920 -depth 24 -SecurityTypes None -localhost yes -rfbport 5902 -dpi 144 -AlwaysShared >/tmp/xvnc.log 2>&1 &
sleep 3
exec dbus-launch --exit-with-session sh -c '
  # After Plasma is up: the dark colour scheme and the black wallpaper with the logo.
  ( sleep 25
    plasma-apply-colorscheme BreezeDark
    plasma-apply-wallpaperimage /root/.local/share/meowtty/wallpaper.png ) &
  if command -v startplasma-x11 >/dev/null; then exec startplasma-x11; fi
  kwin_x11 &
  sleep 3
  kded6 &
  exec plasmashell'
