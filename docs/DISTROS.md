# Linux system

This is a reference for the Linux system that mtty installs: where the image comes from, how the app checks it, and what stays for older systems.

mtty installs only Ubuntu. No screen offers a choice. The code is `DistroInstaller.kt`; the page is Settings, Update Ubuntu (`UbuntuPage.kt`).

## Ubuntu

| System | Source | Check | Size | Package manager |
|---|---|---|---|---|
| Ubuntu 26.04 LTS | `cdimage.ubuntu.com/ubuntu-base` | GPG-signed SHA256SUMS (key `assets/ubuntu-cdimage.gpg`, `Pgp.kt`) | 35 MB | apt |

The setup turns the download sandbox of apt off, keeps the man pages, and leaves out docs, info files and other locales. The desktop (Plasma) and the Android builds module need apt.

## Debian, Fedora and Arch

mtty does not install them. A phone that has one keeps it:

- The `Distro` enum keeps their entries: the name is the folder (`files/debian`) and the saved choice (the pref `distro`). Do not rename or remove one.
- The app starts on it. `mtty-run`, the backups, the sound module and (on Debian) the desktop work in it.
- Settings, Update Ubuntu shows it only when it is installed (`LinuxSystemsPanel` in `Distros.kt`). The way out: Install Ubuntu, Use, Copy from it to Ubuntu, Remove.
- The fix of the file modes needs the tarball, so only Ubuntu has it.

A restore:

- An `.mttybak` file holds whole systems. It brings back an old system as it was, with no download.
- The backup of `PhoneBackup.kt` holds the homes and the changed files of `/etc`, not the system. For an old system it restores only on a phone that has that system. Else it stops with an error before it changes anything.
- A small backup, and a home backup of an old version, go into the home of the system in use.
