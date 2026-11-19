#!/bin/sh
# Installs KDE Plasma (X11), the X screen (Xvfb and python3-xlib for the helper of the app) and a small set of apps:
# Firefox, Dolphin (files), KWrite (text), Gwenview (images), Okular (PDF), Konsole (terminal), the system monitor.
# The app runs this inside the Linux system. Edit it, or add a case for your distro.
set -e
. /etc/os-release
case "$ID" in
  debian|ubuntu)
    export DEBIAN_FRONTEND=noninteractive
    # Finish an install that stopped halfway (the app closed); apt refuses to work until then.
    dpkg --configure -a
    apt-get update
    apt-get -y install --no-install-recommends xvfb python3-xlib pulseaudio pulseaudio-utils dbus-x11 xfonts-base adwaita-icon-theme gnome-themes-extra \
      plasma-desktop kwin-x11 plasma-workspace breeze konsole dolphin kwrite gwenview okular plasma-systemmonitor ;;
  *) echo "No recipe for $ID in this file. Add one."; exit 1 ;;
esac
. /root/.config/meowtty/desktops/firefox.sh
. /root/.config/meowtty/desktops/gpu.sh
