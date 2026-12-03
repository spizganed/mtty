<p align="center"><img src="art/icon.svg" width="160" alt="mtty: a cat head shaped as a terminal window, on orange"></p>

# mtty

**A real Linux computer for AI coding agents, on your Android phone.**

Give your phone a real Linux system, then let an AI coding agent work in it. You ask in a chat. The agent reads files, runs commands, installs tools, writes code and builds apps. You see the work as a clean chat, and the real terminal is one tap away.

No PC, no root and no unlocked phone are needed.

<p align="center">
  <img src="docs/img/chats.png" width="24%" alt="The chat list with agents of several makers">
  <img src="docs/img/chat.png" width="24%" alt="A chat with an agent">
  <img src="docs/img/newchat.png" width="24%" alt="New Chat: a greeting, Quick Start, and a message box with the folder, the agent and the model">
  <img src="docs/img/tools.png" width="24%" alt="Tools: usage and the agents that mtty installs with one tap">
</p>

## Install

1. Open the [latest release](https://github.com/spizganed/mtty/releases/latest) on your phone and download `mtty-<version>.apk`.
2. Open the file and allow the install from your browser when Android asks.
3. Open mtty. The setup guide installs the Linux system and then your first agent. Sign in to the agent with your own account.

You need an arm64 Android phone with Android 9 or newer, free space for the Linux system and a network. mtty updates itself: it asks GitHub for a new release (Settings, About mtty, Check Now; turn off Check for Updates on Start to stop it).

Two channels: **Stable** (the default) gets tested releases from the `main` branch. **Beta** gets builds of the newest work from the `beta` branch, and can break. Pick one in Settings, About mtty, Update Channel. Beta builds show on the [releases page](https://github.com/spizganed/mtty/releases) as pre-releases. Details: [docs/RELEASES.md](docs/RELEASES.md).

## Is it private?

mtty has no account and no telemetry. Your chats, logins and files stay on your phone. The agents talk to their own services with your own login. [docs/PRIVACY.md](docs/PRIVACY.md) lists everything that leaves the phone. Report a security problem as [SECURITY.md](SECURITY.md) says.

Status: version 1.6.0, used every day on a Nothing Phone 3a. [docs/HARNESSES.md](docs/HARNESSES.md) says what each agent can do.

## Why

A phone is a small ARM computer, and Android runs on the Linux kernel. Only the normal Linux programs are missing. With them, an agent can do real work with no PC. mtty itself was built partly in mtty.

## How it works

```text
 mtty app (chat, terminal, settings)
        │  WebSocket on 127.0.0.1
 mttyd (inside Linux: starts the agents, reads their chats, tells the app)
        │
 Linux system (Ubuntu, Debian, Arch or Fedora) ── runs under fastroot, no root needed
```

- **The Linux system** is a real ARM64 distribution in the app folder: `apt`, `git`, `node`, compilers. Nothing is faked.
- **[fastroot](tools/fastroot/README.md)** makes the programs see that folder as `/`. It needs no root and no unlocked phone.
  It patches the system calls instead of tracing them, so file work is many times faster than proot, the usual no-root tool, which traces each system call (`find` 86x, git 4 to 8x).
- **mttyd** (the mtty service, one static Rust binary) runs inside the system. It starts each agent in its own session, follows its chat and questions, and sends them to the app. Chat runs through the agent's own protocol: Claude Code with `claude -p` (stream-json), OpenCode with `opencode acp`, Codex through its ACP adapter, Antigravity, Hermes, Cursor, Grok and DeepSeek through the ACP bridge (`mttyd acp-bridge`), pi and Oh My Pi through `pi-rpc-bridge.mjs`. The terminal is a plain terminal: mttyd does not read the screen.
- **The app** draws the chat, the terminal (our own) and the settings.

## What you can do

- Chat with several agents at once. They keep working with the screen off. A notification says when one finishes or asks you something.
- Switch any chat to its terminal and back. Reopen old chats from History.
- Pick the model, effort and permission mode in the chat. Use free models.
- At a usage limit, continue the same chat on another Claude account with one tap.
- Let the agent set up its own tools: "install Rust and set up a project" works, because the shell is real.
- Let the agent use the phone: clipboard, notifications, questions to you, location, share (`mtty-api`, also as an MCP server).
- Dictate a message with the speech service of the phone, and have replies read aloud offline (Settings, Voice).
- Schedule a chat: it runs at the set time, also when the app is closed.
- Let the agent build an Android app and test it on this phone by tapping ([agentADB](https://github.com/spizganed/agentADB)).
- Run servers and scripts in the background, with home screen widgets.
- Install a Linux desktop with one tap (KDE Plasma on Debian and Ubuntu, XFCE on all systems) ([docs/DESKTOP.md](docs/DESKTOP.md)).
- Browse, copy and edit the files of the Linux system and the logs in the system Files app of the phone.
- Connect GitHub and GitLab, so agents can clone, push and open pull requests.
- See what the agent changed: the Edit cards of a chat show the diff of each edit. The file viewer finds text, shows images and edits small files.

## Limits

- No root, no systemd, no Docker, no kernel modules.
- Programs built only for x86 do not run.
- File work is slower than on a PC, and phones have little memory.

## Build

The build runs on arm64 Linux with JDK 21 and the Android SDK. [docs/BUILD.md](docs/BUILD.md) has the steps from a clean clone, the install and the tests.

## Contributing

Bug reports with logs help the most. [docs/CONTRIBUTING.md](docs/CONTRIBUTING.md) says how to report a bug, where the code is, and the rules for a pull request.

## Parts

`app/` (Android app, Kotlin, Compose), `mttyd-rs/` (the daemon inside the Linux system, Rust), `mttyd/` (its helper files: shell hooks, modules, the pi bridge, prebuilt helpers), `term/` (terminal core, submodule), `tools/` (fastroot submodule, native build scripts, PTY host), `setup/`, `scripts/`, `docs/`, `art/`.

[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) explains the parts and flows. [docs/PROTOCOL.md](docs/PROTOCOL.md) lists the messages between the app and mttyd.

## Support

mtty is free. You can support it on [Ko-fi](https://ko-fi.com/spizganed).

## Credits

mtty ships these programs. Each keeps its own license.

- **[libghostty-vt](https://github.com/ghostty-org/ghostty)** (MIT), the VT core of the terminal.
- **[Xvfb](https://gitlab.freedesktop.org/xorg/xserver)** (MIT/X11), the X server of the desktop, built by [mtty-xvfb](https://github.com/spizganed/mtty-xvfb).
- **[Cascadia Mono](https://github.com/microsoft/cascadia-code)** (SIL OFL 1.1, by Microsoft), the default terminal font.
- **[multiplatform-markdown-renderer](https://github.com/mikepenz/multiplatform-markdown-renderer)** (Apache-2.0), the Markdown view of the file viewer.
- **[Highlights](https://github.com/SnipMeDev/Highlights)** (Apache-2.0), the code colours of the file viewer, the diffs and the chat.

## License

mtty is licensed under the [GNU Affero General Public License v3.0](LICENSE), with additional conditions under AGPLv3 Section 7:

- **Attribution (7b):** Any use of this code, including derivative works, must preserve all original notices and disclaimers.
- **Name & Branding Restrictions (7c & 7e):** Derivative works must use their own distinct branding. The **"mtty"** name, logos, and trademarks may not be used for the branding or title of derivative works (e.g., names like *"mtty Plus"*, *"mtty Pro"*, or *"mtty Extra"* are strictly prohibited).

See the [LICENSE](LICENSE) file for the full AGPLv3 terms and the [NOTICE](NOTICE) file for the full conditions of AGPLv3 Section 7.
The terminal core (`term/`) and fastroot (`tools/fastroot/`) are licensed under the Apache License 2.0.
