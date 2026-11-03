#!/bin/sh
# Starts KDE Plasma (X11). The app starts and stops this.
# The screen: Xvfb with its screen in a file that the app maps, and the helper agentd/desktop/fb.py on 127.0.0.1:5903
# (docs/DESKTOP.md). Without Xvfb or python3-xlib (an older install): Xvnc on 127.0.0.1:5902.
# Debian has startplasma-x11. Ubuntu 26.04 (Plasma 6.6) has only kwin_x11 and plasmashell: start those two.
. /root/.config/meowtty/desktops/screen.sh
export QT_QUICK_BACKEND=software KWIN_COMPOSE=N
exec dbus-launch --exit-with-session sh -c '
  # After Plasma is up: the MeowTTY look (dark colours, the orange accent, the wallpaper with the logo).
  ( sleep 25; sh /root/.config/meowtty/desktops/plasma/theme.sh ) &
  if command -v startplasma-x11 >/dev/null; then exec startplasma-x11; fi
  kwin_x11 &
  sleep 3
  kded6 &
  exec plasmashell'
