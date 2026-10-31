#!/bin/sh
# Starts KDE Plasma (X11 session) under Xvnc on 127.0.0.1:5902. The app starts and stops this.
export DISPLAY=:2 XDG_RUNTIME_DIR=/tmp/xdg LIBGL_ALWAYS_SOFTWARE=1 QT_QUICK_BACKEND=software KWIN_COMPOSE=N
mkdir -p "$XDG_RUNTIME_DIR"; chmod 700 "$XDG_RUNTIME_DIR"
Xvnc :2 -geometry 1080x1920 -depth 24 -SecurityTypes None -localhost yes -rfbport 5902 -AlwaysShared >/tmp/xvnc.log 2>&1 &
sleep 3
exec dbus-launch --exit-with-session startplasma-x11
