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
  *) echo "No recipe for $ID in this file. Add one."; exit 1 ;;
esac
