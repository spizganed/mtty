#!/bin/sh
# Starts the desktop: Xvnc (an X server and a VNC server) on 127.0.0.1:5902, then XFCE. The app starts and stops this.
export DISPLAY=:2 LIBGL_ALWAYS_SOFTWARE=1 XDG_RUNTIME_DIR=/tmp/xdg
mkdir -p "$XDG_RUNTIME_DIR"; chmod 700 "$XDG_RUNTIME_DIR"
Xvnc :2 -geometry 1080x1920 -depth 24 -SecurityTypes None -localhost yes -rfbport 5902 -dpi 144 -AlwaysShared >/tmp/xvnc.log 2>&1 &
sleep 3
eval "$(dbus-launch --sh-syntax)"
# Dark theme and the black wallpaper with the logo (image style 5 is "zoomed"). xfsettingsd hands the theme to the programs.
xfsettingsd &
sleep 1
xfconf-query -c xsettings -p /Net/ThemeName --create -t string -s Adwaita-dark
xfconf-query -c xsettings -p /Net/IconThemeName --create -t string -s Adwaita
xfconf-query -c xfwm4 -p /general/theme --create -t string -s Default-hdpi
xfwm4 --compositor=off &
sleep 1
xfdesktop &
sleep 3
W=/root/.local/share/meowtty/wallpaper.png
for m in monitor0 monitorVNC-0 $(xfconf-query -c xfce4-desktop -l | sed -n 's|^/backdrop/screen0/\(monitor[^/]*\)/.*|\1|p' | sort -u); do
  xfconf-query -c xfce4-desktop -p /backdrop/screen0/$m/workspace0/last-image --create -t string -s "$W"
  xfconf-query -c xfce4-desktop -p /backdrop/screen0/$m/workspace0/image-style --create -t int -s 5
done
xfce4-panel &
wait
