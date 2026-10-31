#!/bin/sh
# Starts the desktop: Xvnc (an X server and a VNC server) on 127.0.0.1:5902, then XFCE. The app starts and stops this.
export DISPLAY=:2 LIBGL_ALWAYS_SOFTWARE=1 XDG_RUNTIME_DIR=/tmp/xdg
mkdir -p "$XDG_RUNTIME_DIR"; chmod 700 "$XDG_RUNTIME_DIR"
Xvnc :2 -geometry 1080x1920 -depth 24 -SecurityTypes None -localhost yes -rfbport 5902 -AlwaysShared >/tmp/xvnc.log 2>&1 &
sleep 3
eval "$(dbus-launch --sh-syntax)"
xfwm4 --compositor=off &
sleep 1
xfdesktop &
xfce4-panel &
wait
