A desktop is a folder in ~/.config/meowtty/desktops/<id>/ with these files:
  label      the name on the Desktop page
  line       one line of text under the name
  size       the install size in MB (a hint)
  probe      a path (from the root of the system) that exists when the desktop is installed
  order      a number: lower comes first (optional)
  distros    the distro ids this desktop is for, for example "debian ubuntu" (optional: no file means all)
  install.sh installs the programs (runs as root in the Linux system)
  start.sh   starts Xvnc on 127.0.0.1:5902 and the desktop (the app shows port 5902)
To add your own desktop, make a new folder with these files. No rebuild of the app is needed.
A built-in folder holds a file named .default: the app then replaces it at each start. Delete .default to keep your changes.
Logs: /tmp/meowtty-desktop-install.log and /tmp/meowtty-desktop.log in the Linux system.
