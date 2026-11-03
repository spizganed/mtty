#!/bin/sh
# Starts XFCE on the X screen of screen.sh (Xvfb and the helper, or Xvnc). The app starts and stops this.
. /root/.config/meowtty/desktops/screen.sh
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
