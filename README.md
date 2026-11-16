<p align="center"><img src="art/icon.svg" width="160" alt="MeowTTY: a black cat head on orange"></p>

# MeowTTY

**A real Linux computer for AI coding agents, on your Android phone.**

MeowTTY puts a full Linux system on your phone and a chat screen on top of it.
You talk to a coding agent: Claude Code, Codex, OpenCode, pi and others. The agent works inside the Linux system. It reads files, runs commands, installs packages, builds apps and tests them.
You see the work as a clean chat. The real terminal is one tap away.

Status: a working prototype, used every day on a Nothing Phone 3a. [docs/STATUS.md](docs/STATUS.md) says what works.

## Why

A phone is a small ARM computer, and Android runs on the Linux kernel. Only the normal Linux programs are missing.
With them, an agent can do real work from the sofa or the bus, with no PC. MeowTTY itself was built partly in MeowTTY.

## How it works

```text
 MeowTTY app (chat, terminal, settings)
        │  WebSocket on 127.0.0.1
 meowttyd (inside Linux: starts the agents, reads their chats, tells the app)
        │
 Linux system (Ubuntu, Debian, Arch or Fedora) ── runs under fastroot, no root needed
```

- **The Linux system** is a real ARM64 distribution in the app folder: `apt`, `git`, `node`, compilers. Nothing is faked.
- **[fastroot](tools/fastroot/README.md)** makes the programs see that folder as `/`. It needs no root and no unlocked phone.
  It patches the system calls instead of tracing them, so file work is many times faster than proot (`find` 86x, git 4 to 8x).
  proot is only the fallback.
- **meowttyd** runs inside the system. It starts each agent in its own session, follows its chat and its questions, and sends them to the app.
- **The app** draws the chat, the terminal (our own, with the libghostty-vt core) and the settings.

## What you can do

- Chat with several agents at once. They keep working with the screen off. A notification says when one finishes or asks you something.
- Switch any chat to its terminal and back. Reopen old chats from History.
- Pick the model, effort and permission mode in the chat. Use free models, or small models on the phone with no internet.
- At a usage limit, continue the same chat on another Claude account with one tap.
- Let the agent set up its own tools: "install Rust and set up a project" works, because the shell is real.
- Let the agent use the phone: clipboard, notifications, questions to you, location, share (`meowtty-api`).
- Let the agent build an Android app and test it on this phone by tapping ([whiskerADB](https://github.com/spizganed/whiskerADB)).
- Run servers and scripts in the background, with home screen widgets.
- Install a Linux desktop (KDE Plasma or XFCE) with one tap ([docs/DESKTOP.md](docs/DESKTOP.md)).
- Connect GitHub and GitLab, so agents can clone, push and open pull requests.

## Limits

- No root, no systemd, no Docker, no kernel modules.
- Programs built only for x86 do not run.
- File work is slower than on a PC, and phones have little memory.

## Build

You need JDK 21 and the Android SDK.

```sh
git submodule update --init            # tools/fastroot and term
sh tools/fetch-proot.sh                # proot (the fallback)
sh tools/fetch-xvfb.sh                 # the X server of the desktop
bash tools/libghostty/build.sh android # the terminal core (about 7 min)
make -C tools/fastroot install-app     # fastroot
sh setup/pack-meowttyd.sh              # meowttyd into the app assets
sh gradlew assembleRelease             # the APK: app/build/outputs/apk/release/
```

## Parts

```text
app/        the Android app (Kotlin, Compose)
meowttyd/   the daemon inside the Linux system (Node)
term/       the terminal core (submodule)
tools/      fastroot (submodule), the build scripts of the native parts, the PTY host (tools/ptyhost)
setup/      pack-meowttyd.sh: puts meowttyd into the app assets
scripts/    docs lint and the helpers for work at night
docs/       architecture, protocol, status, handoff notes
art/        the cat logo and the script that makes the Android icons
```

[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) explains the parts and the flows. [docs/PROTOCOL.md](docs/PROTOCOL.md) lists the messages between the app and meowttyd.

## Support

MeowTTY is free. You can support it on [Ko-fi](https://ko-fi.com/spizganed).

## Credits

MeowTTY ships these programs. Each keeps its own license.

- **[PRoot](https://proot-me.github.io/)** (GPL-2.0) runs the Linux system when fastroot cannot. MeowTTY would not exist without it. The app ships a build of [our fork](https://github.com/spizganed/proot) of [termux/proot](https://github.com/termux/proot) with one netlink fix; each release names its source commit.
- **[libghostty-vt](https://github.com/ghostty-org/ghostty)** (MIT), the VT core of the terminal.
- **[Xvfb](https://gitlab.freedesktop.org/xorg/xserver)** (MIT/X11), the X server of the desktop, built by [meowtty-xvfb](https://github.com/spizganed/meowtty-xvfb).
- **[talloc](https://talloc.samba.org/)** (LGPL-3.0), a memory library that PRoot uses.
- **[Cascadia Mono](https://github.com/microsoft/cascadia-code)** (SIL OFL 1.1, by Microsoft), the default terminal font.
- **[libandroid-shmem](https://github.com/termux/libandroid-shmem)** (BSD-3-Clause), shared memory for PRoot on Android.

## License

MeowTTY is licensed under the [GNU Affero General Public License v3.0](LICENSE), with additional conditions under AGPLv3 Section 7:

- **Attribution (7b):** Any use of this code, including derivative works, must preserve all original notices and disclaimers.
- **Name & Branding Restrictions (7c & 7e):** Derivative works must use their own distinct branding. The **"MeowTTY"** name, logos, and trademarks may not be used for the branding or title of derivative works (e.g., names like *"MeowTTY Plus"*, *"MeowTTY Pro"*, or *"MeowTTY Extra"* are strictly prohibited).

See the [LICENSE](LICENSE) file for the full AGPLv3 terms and the [NOTICE](NOTICE) file for the full conditions of AGPLv3 Section 7.
The terminal core (`term/`) and fastroot (`tools/fastroot/`) are licensed under the Apache License 2.0.
