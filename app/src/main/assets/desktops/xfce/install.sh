#!/bin/sh
# Installs XFCE and Xvnc. The app runs this inside the Linux system. Edit it, or add a case for your distro.
set -e
. /etc/os-release
case "$ID" in
  debian|ubuntu)
    export DEBIAN_FRONTEND=noninteractive
    apt-get update
    apt-get -y install --no-install-recommends tigervnc-standalone-server dbus-x11 xfonts-base adwaita-icon-theme gnome-themes-extra xfce4 xfce4-terminal ;;
  arch)
    pacman -Syu --noconfirm --needed tigervnc xfce4 xfce4-terminal gnome-themes-extra ;;
  fedora)
    dnf -y install tigervnc-server dbus-x11 xfce4-session xfwm4 xfce4-panel xfdesktop xfce4-settings xfconf xfce4-terminal adwaita-icon-theme gnome-themes-extra dejavu-sans-fonts ;;
  alpine)
    apk add tigervnc dbus-x11 xfce4 xfce4-terminal adwaita-icon-theme gnome-themes-extra font-dejavu ;;
  *) echo "No recipe for $ID in this file. Add one."; exit 1 ;;
esac
