# Desktop module

One tap installs and starts a desktop. Both desktops start dark, with a black wallpaper and the MeowTTY logo (`assets/wallpaper.png`, made from `art/head.svg`). Two desktops: KDE Plasma (X11, where the distro has `kwin-x11`: Debian 13 and Ubuntu 26.04; Ubuntu has no `startplasma-x11`, so the script starts `kwin_x11`, `kded6` and `plasmashell` itself) and XFCE (light, all distros). Arch Linux ARM has no X11 KWin, so Arch offers XFCE only. The app picks Plasma first when it can. The code is in `Desktop.kt` and `Userland.kt` (`DesktopDef`, `desktopDefs`, `installDesktop`, `startDesktop`).

Settings, System, Desktop shows a Linux desktop full screen. The app has its own VNC client (`Desktop.kt`): no other app is involved.

## A desktop is a folder

Each desktop is a folder of plain files in `~/.config/meowtty/desktops/<id>/` inside the Linux system. The app copies its built-in desktops there (`app/src/main/assets/desktops/`). To add a desktop, make a new folder. No rebuild of the app is needed.

| File | Meaning |
|---|---|
| `label`, `line` | The name and one line of text on the Desktop page. |
| `size` | The install size in MB (a hint). |
| `probe` | A path from the root of the system. It exists when the desktop is installed. |
| `order` | A number. A lower number comes first. Optional. |
| `distros` | The distro ids this desktop is for, for example `debian ubuntu`. No file: all distros. |
| `install.sh` | Installs the programs. It runs as root in the Linux system. It reads `/etc/os-release` and picks the package manager. |
| `start.sh` | Starts Xvnc on 127.0.0.1:5902 (`-SecurityTypes None -localhost yes`) and the desktop. |

A built-in folder holds a file named `.default`: the app replaces the folder at each start. Delete `.default` to keep your own changes. Settings, System, Desktop has "Reload the list" and "Show the log". The logs are `/tmp/meowtty-desktop-install.log` and `/tmp/meowtty-desktop.log`.

The app also puts a stand-in for bubblewrap in `/usr/local/bin/bwrap` and the wallpaper in `~/.local/share/meowtty/wallpaper.png` before it starts a desktop. GTK 4 and libwnck load icons through glycin, which starts `bwrap` (Arch, Ubuntu 26.04); bwrap does not run under proot.

Do not use `dbus-run-session xfce4-session` in a `start.sh`: it exits after about 10 s under proot.

## Controls (trackpad style)

- Drag: the pointer moves by the finger distance and stays where it is. Tap: click at the pointer. Tap twice: double click.
- Hold, then drag: the button stays down (move a window). Lift the finger to let go.
- Two fingers drag: scroll. Two fingers tap: right click.
- The Keyboard button opens the Android keyboard. A hidden text field sends what you type. Esc, Tab and Enter are buttons.
- The desktop opens in landscape only, with no rotation (user choice, 2026-10-31). It takes the size of the screen when it opens (RFB ExtendedDesktopSize). The app goes back to portrait when you close it.

## Seen (2026-10-31, Dev app, Arch)

- Full XFCE (panel, dock, wallpaper, terminal) fills the screen. A tap clicks at the pointer. Typing with the Android keyboard is exact: `echo hello world` ran.
- Not done: open the keyboard by itself when a text field has focus (needs a focus signal from the guest, for example AT-SPI), start from the app, hardware keys, clipboard, speed measurement, GPU.
- Other distros: the client does not depend on the distro. Needed in the guest: Xvnc (Debian and Ubuntu: `tigervnc-standalone-server`; Arch: `tigervnc`), a desktop, and the bwrap stand-in where GTK needs it. Only Arch is tested.
