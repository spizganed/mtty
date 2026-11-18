# Linux systems

This is a reference for the Linux systems that MeowTTY installs: where each image comes from, how the app checks it and what differs. It is for developers who add or change a distro.

Ubuntu is the one default. Settings, Linux systems and the setup screen show it first, then a short "Other systems" list. Each image comes from the distro itself, never from Termux. The code is `Distro` and `download()` in `Userland.kt`.

## The list

| System | Source | Check | Size | Package manager |
|---|---|---|---|---|
| Ubuntu 26.04 LTS | `cdimage.ubuntu.com/ubuntu-base` | GPG-signed SHA256SUMS | 35 MB | apt |
| Debian 13 | Debian's Docker image (`debuerreotype/docker-debian-artifacts`) | HTTPS | 50 MB | apt |
| Fedora 45 | The official Docker image `library/fedora` (made by the Fedora project) | sha256 of the layer, from the registry manifest | 68 MB | dnf |
| Arch Linux | `images.linuxcontainers.org` (archlinux current arm64, `rootfs.tar.xz`, built each day from the Arch Linux ARM packages) | signature of `SHA256SUMS` (key "LXC pre-built images", `assets/lxc-images.gpg`), then the sum of the file | 171 MB | pacman |

The app unpacks the Arch xz with `org.tukaani:xz`. gpg needs `lock-never`: Android allows no hard links in app storage. Arch comes from the LXC image server: it is signed (SHA256SUMS), not a third person's Docker image.
Alpine is not offered (musl, too many gaps).

## Why these

- The reference was the list of proot-distro (Termux). It has about 20 distros. Most are close relatives of these four (Rocky, Alma, Oracle: like Fedora; Manjaro, Artix: like Arch; Pardus, deepin: like Debian).
- Each one has a small official arm64 image with a check, and a package manager that runs under fastroot.
- Debian: the same apt as Ubuntu, slower releases. Fedora: newer packages, and the RPM world.

## Notes per system

- Fedora: the image skips docs (`tsflags=nodocs`). The setup takes that line out, so man pages install. It sets `install_weak_deps=False`. dnf ran under proot in the test: 119 packages installed with no error.
- The desktop: Plasma on Debian and Ubuntu, XFCE on all (recipes in `app/src/main/assets/desktops/xfce/install.sh`). The Android builds module needs apt.

## Not done

- A custom distro from any URL (BACKLOG): the `Distro` enum is code, not data.
