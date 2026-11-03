#!/bin/sh
# The MeowTTY look for Plasma: Breeze Dark as the base, then the MeowTTY colours (OLED black, the orange accent of the
# app, #C88814) and the wallpaper with the logo. start.sh runs it once Plasma is up. Edit it to keep your own look
# (delete .default in this folder first, or the app replaces the folder).
D=/root/.config/meowtty/desktops/plasma
mkdir -p /root/.local/share/color-schemes
cp "$D/MeowTTY.colors" /root/.local/share/color-schemes/
command -v plasma-apply-desktoptheme >/dev/null && plasma-apply-desktoptheme breeze-dark
plasma-apply-colorscheme MeowTTY
# The accent of the colour scheme, not one taken from the wallpaper.
kwriteconfig6 --file kdeglobals --group General --key AccentColor 200,136,20 2>/dev/null
kwriteconfig6 --file kdeglobals --group General --key accentColorFromWallpaper false 2>/dev/null
plasma-apply-wallpaperimage /root/.local/share/meowtty/wallpaper.png
