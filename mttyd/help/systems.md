# systems: Ubuntu, other systems, modules

- You run in the Ubuntu of the app (26.04; an older phone can have Debian, Fedora or Arch, see `/etc/os-release`) under fastroot: root without real root. No systemd, no Docker, no kernel modules, no x86 programs.
- Your commands run in bash. The terminal windows of the user run fish.
- `command -v <program>` tells if a program is there. Install packages with the package manager of the system (apt; dnf on Fedora, pacman on Arch).
- `mtty-as-user <program>`: runs a program that refuses root (makepkg, Homebrew, a browser, PostgreSQL) as the user "user". sudo works there with no password.
- `mtty-run list` names the installed systems. `mtty-run <system> <command>` runs a command there. `mtty-run copy <system> projects|logins|everything` copies from that system into this one.
- Large optional installs are modules: `mtty-module list`, `mtty-module install <id>`. `android-builds`: JDK 21 and the Android SDK (several minutes). `sound`: programs play sound on the phone (`paplay file.wav`, `ffplay`, `mpv`).
- File-heavy commands (git status in a big repo, find, a build) are slower than on a PC: prefer narrow paths. Prefix one-thread file work with `mtty-fast` (`mtty-fast git status`): it runs on the fastest CPU core. Not for builds or other parallel work.
- mtty installs only Ubuntu. The user moves from an older system to it in Settings, Update Ubuntu. Updates of the apt packages are on the same page.
