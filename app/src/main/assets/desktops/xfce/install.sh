#!/bin/sh
# Installs XFCE, the X screen (Xvfb and python3-xlib for the helper of the app) and a small set of apps: Firefox,
# Thunar (files), Mousepad (text), Ristretto (images), Atril (PDF), the XFCE terminal and the task manager.
# The app runs this inside the Linux system. Edit it, or add a case for your distro.
set -e
. /etc/os-release
case "$ID" in
  debian|ubuntu)
    export DEBIAN_FRONTEND=noninteractive
    apt-get update
    apt-get -y install --no-install-recommends xvfb python3-xlib pulseaudio pulseaudio-utils dbus-x11 xfonts-base adwaita-icon-theme gnome-themes-extra xfce4 xfce4-terminal thunar mousepad ristretto atril xfce4-taskmanager ;;
  arch)
    pacman -Syu --noconfirm --needed xorg-server-xvfb python-xlib pulseaudio xfce4 xfce4-terminal mousepad ristretto atril xfce4-taskmanager gnome-themes-extra ;;
  fedora)
    dnf -y install xorg-x11-server-Xvfb python3-xlib pulseaudio pulseaudio-utils dbus-x11 xfce4-session xfwm4 xfce4-panel xfdesktop xfce4-settings xfconf xfce4-terminal Thunar mousepad ristretto atril xfce4-taskmanager adwaita-icon-theme gnome-themes-extra dejavu-sans-fonts ;;
  alpine)
    apk add xvfb py3-xlib pulseaudio pulseaudio-utils dbus-x11 xfce4 xfce4-terminal thunar mousepad ristretto atril xfce4-taskmanager adwaita-icon-theme gnome-themes-extra font-dejavu ;;
  *) echo "No recipe for $ID in this file. Add one."; exit 1 ;;
esac
. /root/.config/meowtty/desktops/firefox.sh
. /root/.config/meowtty/desktops/gpu.sh
