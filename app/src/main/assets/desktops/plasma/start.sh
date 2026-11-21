#!/bin/sh
# Starts KDE Plasma (X11). The app starts and stops this.
# The screen: Xvfb with its screen in a file that the app maps, and the helper mttyd/desktop/fb.py on 127.0.0.1:5903
# (docs/DESKTOP.md). Without Xvfb or python3-xlib (an older install): Xvnc on 127.0.0.1:5902.
# Debian has startplasma-x11. Ubuntu 26.04 (Plasma 6.6) has only kwin_x11 and plasmashell: start those two.
. /root/.config/mtty/desktops/screen.sh
export KWIN_COMPOSE=N
# Qt Quick draws on the GPU when gpu.sh installed Mesa (screen.sh then set the Freedreno driver). Else it draws on the CPU.
[ -e /etc/mtty-gpu ] || export QT_QUICK_BACKEND=software
# The session values that startplasma-x11 sets. Without XDG_MENU_PREFIX the start menu finds no menu file and shows no apps.
export XDG_MENU_PREFIX=plasma- XDG_CURRENT_DESKTOP=KDE XDG_SESSION_TYPE=x11 KDE_FULL_SESSION=true KDE_SESSION_VERSION=6
# The colours and the theme go in before Plasma starts; the wallpaper and the pins as soon as plasmashell answers.
sh /root/.config/mtty/desktops/plasma/theme.sh before
exec dbus-launch --exit-with-session sh -c '
  sh /root/.config/mtty/desktops/plasma/theme.sh after &
  if command -v startplasma-x11 >/dev/null; then exec startplasma-x11; fi
  kbuildsycoca6 --noincremental >/dev/null 2>&1
  kwin_x11 &
  sleep 3
  kded6 &
  exec plasmashell'
