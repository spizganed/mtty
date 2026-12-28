# desktop: graphical Linux apps

The user installs KDE Plasma in Settings, Linux & Terminal, KDE Plasma (Debian and Ubuntu only). It shows full screen in landscape. It brings Firefox ESR, a file manager, a text editor, an image viewer, a PDF viewer, a terminal and a system monitor.
- A graphical app runs on the X display of the app: `DISPLAY=:2` in the mtty app, `DISPLAY=:12` in mtty dev. Start it only while the desktop runs; ask the user to open the desktop (the Desktop button) to see it.
- The GPU (Adreno) works through Mesa (Freedreno with DRI3). Delete `/etc/mtty-gpu` to fall back to software rendering.
- `/root/.config/mtty/desktop-width` (640 or more) caps the screen width; the app scales the picture up.
- Logs: `/tmp/mtty-xserver.log` (the X server), `/tmp/mtty-desktop.log` (the start).
- For a web page, `mtty-browser` (see `mtty-help browser`) needs no desktop.
