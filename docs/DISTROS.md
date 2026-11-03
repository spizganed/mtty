# Linux systems

Ubuntu is the one default. Settings, Linux systems and the setup screen show it first, then a short "Other systems" list. Each image comes from the distro itself, never from Termux. The code is `Distro` and `download()` in `Userland.kt`.

## The list (2026-11-03)

| System | Source | Check | Size | Package manager |
|---|---|---|---|---|
| Ubuntu 26.04 LTS | `cdimage.ubuntu.com/ubuntu-base` | GPG-signed SHA256SUMS | 35 MB | apt |
| Debian 13 | Debian's Docker image (`debuerreotype/docker-debian-artifacts`) | HTTPS | 50 MB | apt |
| Fedora 45 | The official Docker image `library/fedora` (made by the Fedora project) | sha256 of the layer, from the registry manifest | 68 MB | dnf |
| Alpine 3.24 | The minirootfs of `dl-cdn.alpinelinux.org` | sha256 from `latest-releases.yaml` | 4 MB | apk |

Arch Linux is not in the list any more. Its official arm64 image (`ArchLinuxARM-aarch64-latest.tar.gz`) is 830 MB, with a kernel and firmware that proot does not use. The app used a Docker image of a third person (`menci/archlinuxarm`). An installed Arch still shows, so the user can use or remove it.

## Why these

- The reference was the list of proot-distro (Termux). It has about 20 distros. Most are close relatives of these four (Rocky, Alma, Oracle: like Fedora; Manjaro, Artix: like Arch; Pardus, deepin: like Debian).
- Each one has a small official arm64 image with a check, and a package manager that runs under proot.
- Debian: the same apt as Ubuntu, slower releases. Fedora: newer packages, and the RPM world. Alpine: very small, with musl.

## Notes per system

- Fedora: the image skips docs (`tsflags=nodocs`). The setup takes that line out, so man pages install. It sets `install_weak_deps=False`. dnf runs under proot: 119 packages installed with no error in the test.
- Alpine: there is no bash at first. The setup runs `apk add bash` with `/bin/sh`. musl: agentd loads its glibc build of node-pty through `gcompat` and `libstdc++` (tested: a pty runs). Claude Code needs `libgcc`, `libstdc++` and `ripgrep`. GNU `tar`, `findutils` and `coreutils` replace busybox for the copy between systems.
- The desktop: Plasma on Debian and Ubuntu, XFCE on all (recipes in `assets/desktops/xfce/install.sh`). The Android builds module needs apt.

## Not done

- A custom distro from any URL (BACKLOG): the `Distro` enum is code, not data.
