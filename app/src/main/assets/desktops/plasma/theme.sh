#!/bin/sh
# The mtty look for Plasma: Breeze Dark as the base, then the mtty colours (OLED black, the orange accent of the
# app, #C88814), the wallpaper with the logo and the taskbar pins. Edit it to keep your own look
# (delete .default in this folder first, or the app replaces the folder).
#   theme.sh before   start.sh runs it before Plasma starts: the colours and the theme are in place at the first frame.
#   theme.sh after    start.sh runs it in the background: it waits for plasmashell, then sets the wallpaper and the pins.
D=/root/.config/mtty/desktops/plasma
if [ "$1" = before ]; then
  mkdir -p /root/.local/share/color-schemes
  cp "$D/mtty.colors" /root/.local/share/color-schemes/
  kwriteconfig6 --file plasmarc --group Theme --key name breeze-dark
  plasma-apply-colorscheme mtty >/dev/null 2>&1
  # The accent of the colour scheme, not one taken from the wallpaper.
  kwriteconfig6 --file kdeglobals --group General --key AccentColor 200,136,20
  kwriteconfig6 --file kdeglobals --group General --key accentColorFromWallpaper false
  exit 0
fi
# The pins: the apps of install.sh that exist. A pin of an app that is not installed shows an empty icon.
pins=
for a in org.kde.konsole org.kde.dolphin firefox org.kde.kwrite; do
  [ -e /usr/share/applications/$a.desktop ] && pins="$pins${pins:+,}applications:$a.desktop"
done
# Set the pins once: later changes of the user stay. Delete the marker to set them again.
[ -e /root/.config/mtty/plasma-pins-set ] && pins=
script="
  for (const d of desktops()) {
    d.wallpaperPlugin = 'org.kde.image';
    d.currentConfigGroup = ['Wallpaper', 'org.kde.image', 'General'];
    d.writeConfig('Image', 'file:///root/.local/share/mtty/wallpaper.png');
  }
  let found = false;
  for (const p of panels()) for (const id of p.widgetIds) {
    const w = p.widgetById(id);
    if (w.type == 'org.kde.plasma.icontasks' || w.type == 'org.kde.plasma.taskmanager') {
      found = true;
      if ('$pins') { w.currentConfigGroup = ['General']; w.writeConfig('launchers', '$pins'.split(',')); }
    }
  }
  print(found ? 'ready' : 'wait');"
# plasmashell makes its panel a moment after it takes its D-Bus name: try every 0.5 s, for 60 s at most.
i=0
while [ $i -lt 120 ]; do
  out=$(dbus-send --session --print-reply --dest=org.kde.plasmashell /PlasmaShell org.kde.PlasmaShell.evaluateScript string:"$script" 2>/dev/null)
  case "$out" in *ready*) [ -n "$pins" ] && touch /root/.config/mtty/plasma-pins-set; exit 0 ;; esac
  sleep 0.5; i=$((i + 1))
done
