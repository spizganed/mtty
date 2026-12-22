# systems: the Linux system, other systems, modules

- You run in one Linux system of the app (Ubuntu 26.04 by default; also Debian 13, Fedora 45, Arch) under fastroot: root without real root. No systemd, no Docker, no kernel modules, no x86 programs.
- Install packages with the package manager of the system (apt, dnf, pacman).
- `mtty-as-user <program>`: runs a program that refuses root (makepkg, Homebrew, a browser, PostgreSQL) as the user "user". sudo works there with no password.
- `mtty-run list` names the installed systems. `mtty-run <system> <command>` runs a command there. `mtty-run copy <system> projects|logins|everything` copies from that system into this one.
- Large optional installs are modules: `mtty-module list`, `mtty-module install <id>`. `android-builds`: JDK 21 and the Android SDK (several minutes). `agentadb`: the command pp (see `mtty-help android`). `sound`: programs play sound on the phone (`paplay file.wav`, `ffplay`, `mpv`).
- Slow file work: prefix one-thread file commands with `mtty-fast` (the fastest CPU core). Not for builds.
- The user installs, switches and copies systems in Settings, Advanced, Linux system.
