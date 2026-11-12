<p align="center"><img src="art/cat.svg" width="200" alt="MeowTTY, a black cat with a terminal tag"></p>

# MeowTTY

**A real Linux computer for AI coding agents, in your pocket.**

MeowTTY is an Android app. It gives your phone a complete Linux system and a chat screen on top of it.
You talk to a coding agent (Claude Code, Codex, OpenCode, pi). The agent works inside the Linux system: it reads files, runs commands, installs packages, writes code, builds apps and tests them.
You see the work as a clean chat. The real terminal is always one tap away.

MeowTTY tries to be a full all-in-one development environment for developers and their agents: a clean, useful first screen, and everything customizable.
MeowTTY was built partly on a PC and partly in MeowTTY itself. So were [QuickBuds](https://github.com/spizganed/QuickBuds) and other projects of the author.
You do not need a PC or a laptop to build what you want. The only limit is packages and tools that exist only for x86.

Status: a working prototype. Most features below run on a real phone. [What is tested](#what-is-tested) says which.

## Why does this work on a phone?

A modern phone is a small ARM computer. The processor is the same kind that runs many Linux servers and laptops.
Android is built on the Linux kernel. What it lacks is the normal Linux programs: a shell, a package manager, git, compilers.

MeowTTY adds them:

- **Userland.** This word means "all the programs above the kernel". MeowTTY downloads a real ARM64 Linux system (Ubuntu, Debian or Fedora) into the app. You get `apt` or `dnf`, `git`, `node`, `tmux`, `gh` and `glab`. Nothing is faked.
- **fastroot.** Our own small program that makes the Linux system think it is a normal computer. It needs **no root** on your phone and no unlocked bootloader. It patches the system calls instead of tracing them, so it is many times faster on file work. **proot** is only the fallback for the few systems fastroot cannot run yet. The app is built so proot can go in the future.
- **meowttyd.** The app's own helper program. It runs inside the Linux system, starts the agents, watches what they do and tells the app.

**Speed.** proot stops each file call of the Linux system, which is slow on many files. fastroot (on by default; Settings, Linux systems, "Fast files")
does the same job with no tracing. Benchmark on the phone (one clean run, 2026-11-07; the table with the method is in
[tools/fastroot/README.md](tools/fastroot/README.md)): `find` 86x faster than proot, `du` 67x, `tree` 21x, `rg` 15x, git operations 4 to 8x,
package installs 3 to 6x. Compilers gain little (1.0x to 1.5x), and starting many small programs is not much faster yet.

Because the system is real, **any agent that runs on Linux ARM64 runs here**. The agent can install what it needs, write a program, run it and check the result. It can drive the phone itself over ADB: build an Android app, install it on the phone and test it by tapping.

## What you can do

- Work with an agent from the sofa, the bus or the bed. The agent keeps running when you switch apps.
- Run several agents at once, each in its own session.
- Let an agent set up its own tools. Tell it what you want; it installs and configures it.
- Use cheap or free models, or models on the phone itself, when you do not want to pay for a big one.

## Features

**Chat**
- The agent's conversation as native UI: Markdown, code blocks with a copy button, tool cards, diffs, images, error cards.
- Live replies: the text streams into one bubble, with one spinner below the chat while the agent works.
- Your message shows the moment you send it.
- Slash command hints that match the agent in front (Claude Code, pi, OpenCode).
- Attach files and images.
- A usage ring and sheet: your Claude plan limits, the Codex limits, the cost of an OpenCode or pi chat, and the context window.

**Agents and models**
- Claude Code, OpenCode, Oh My Pi, pi, Codex, Antigravity, Hermes, Cursor and a plain shell. A new app installs none: you choose your agents and install or remove them in Settings.
- One button updates the Linux system and every installed agent.
- Models from Anthropic, OpenRouter (free models too), DeepSeek, OpenAI, Google and more through pi.
- Optional small models that run **on the phone**, with no internet.
- Pick model, effort and permission mode from one sheet. Change it while the agent runs.
- Web search and web fetch tools for pi, with no API key.

**Sessions**
- Many sessions. The drawer lists all that still run. The app reopens the one you used last.
- Close a session with a slow swipe to the left. A fast flick closes the drawer instead, so a slip cannot end your
  work.
- **History:** reopen an old Claude Code, Codex, OpenCode or pi chat and continue it.
- Notifications when an agent finishes or waits for your answer, with a Reply button and answer buttons.
- A session list with search, folding groups and swipe to close.

**Terminal**
- The real terminal, with a keys row for Esc, Tab, Ctrl, arrows and more. It is MeowTTY's own terminal: the view and the keys are our code, and the VT core is libghostty-vt. It has 24-bit color, all underline styles, links (OSC 8), box drawing drawn as lines, reflow on resize, the Kitty keyboard protocol, mouse, pinch to zoom, and a position bar at the edge while you scroll back.
- **Agents read the screen:** `meowtty-screen <session>` prints a session's screen, `meowtty-screen last` the output and exit code of the last command of a shell (`--json` for styles).
- **fish or bash:** your own terminal windows use fish by default (suggestions as you type, colors). Agents always run their commands in bash. Pick bash in Settings if you prefer it. In a fish window, `bash` starts bash.
- **Agents test Android apps with [whiskerADB](https://github.com/spizganed/whiskerADB) (`pp`):** a module installs it (`meowtty-module install whiskeradb`). An agent reads the screen as text, taps by label, takes screenshots and checks touch targets. With `pp display hidden` it works on a second screen with no window, so you keep the phone. Ask your agent to test an app with `pp`.
- **Edit the keys row:** reorder keys, remove keys, add your own (for example Ctrl+D).

**The phone from a shell and the home screen**
- **Agents use the phone:** `meowtty-api` sets and reads the Android clipboard, shows a toast, vibrates, reports the battery, the network and the location, opens a link, posts a notification, asks you a question (`dialog`) and shares a file (`docs/PROTOCOL.md`).
- **Servers and services:** background programs from `~/.config/meowtty/services.toml`, with a widget, `meowtty-svc`, and an option to start them after a restart of the phone.
- **Scripts widget:** the files of `~/.shortcuts` as one-tap buttons on the home screen; a notification shows how each run ended.

**Linux desktop**
- Optional. One tap installs KDE Plasma (Debian, Ubuntu) or XFCE and shows it in the app, with touch as a trackpad. See [docs/DESKTOP.md](docs/DESKTOP.md).

**Files**
- Browse the Linux system. Markdown files show rendered. Code files show syntax colours.

**Accounts and setup**
- Connect GitHub (with a one-time code) and GitLab (with a token) from Settings. Agents can then clone, push and open pull requests with `gh` and `glab`.
- Guides with copy buttons for ADB over Wi-Fi, Tailscale and SSH.
- One Settings list with a page for each topic.

## Make it yours

The Linux system is fully open. You do not need a settings menu for everything. **Tell your agent:**

- "Install Python and Rust, and set up a project."
- "Install the `ripgrep` and `fd` packages."
- "Add this skill / extension / plugin to my agent."
- "Change my agent's system prompt so it answers in short sentences."
- "Set up ADB to this phone, then build and test my app."

The agent has a normal shell, so it can do what you would do on a PC.

## Limits

Be aware of what the Linux system cannot do:

- No root, no systemd, no Docker, no kernel modules.
- Programs built only for x86 PCs do not run.
- File-heavy work is slower than on a PC. Under fastroot, `git status` took 240 ms in one benchmark run; under proot it took 1.2 s.
- Phones have little memory. Big local models need other apps closed.

## What is tested

Tested on a Nothing Phone 3a with Claude Code, pi (a cloud model and a local model) and the Debian userland:
chat, live replies, History, the session list, the keys row editor, Guides, rendered Markdown and syntax colours, slash hints for pi.

The list of what works and what does not is in [docs/STATUS.md](docs/STATUS.md). Not done yet: resume for local-model chats.

## Parts

```text
app/      Android app, Kotlin + Compose, OLED black
meowttyd/   Node daemon: tmux sessions, the transcript reader, alerts; runs inside the userland
setup/    pack-meowttyd.sh (packs meowttyd into the app)
tools/    fastroot/ (submodule), libghostty/ (builds the VT core), fetch-proot.sh (proot, the fallback: our fork build, GPL-2,
          source in each release), fetch-xvfb.sh (the native X server of the desktop), build-node-pty.sh (how the prebuilt
          node-pty was made), gen-width.py and gen-box.py (the terminal's tables from the Unicode data), meowtty-demo (test output)
term/     the terminal core (submodule)
docs/     the plan, the protocol, the handoff notes
art/      the cat logo: sources, SVGs, and trace.py, which also makes the Android icons
```

Read [docs/PLAN.md](docs/PLAN.md) for the design, [docs/PROTOCOL.md](docs/PROTOCOL.md) for the messages between app and meowttyd, and [docs/HANDOFF.md](docs/HANDOFF.md) for the newest state.

## Build

You need JDK 21 and the Android SDK.

```sh
git submodule update --init            # tools/fastroot and term
sh tools/fetch-proot.sh                # proot (the fallback) into app/src/main/jniLibs
sh tools/fetch-xvfb.sh                 # the native X server of the desktop into app/src/main/jniLibs
bash tools/libghostty/build.sh android # the VT core (libghostty-vt, about 7 min) into app/src/main/jniLibs
make -C tools/fastroot install-app     # fastroot libraries into app/src/main/jniLibs
sh setup/pack-meowttyd.sh                # packs meowttyd into the app assets
sh gradlew assembleRelease             # APK: app/build/outputs/apk/release/
```

## Support

MeowTTY is free. You can support it on [Ko-fi](https://ko-fi.com/spizganed).

## Credits

MeowTTY ships these programs. Each keeps its own license.

- **[PRoot](https://proot-me.github.io/)** (GPL-2.0) runs the Linux system with no root when fastroot cannot. MeowTTY would not exist without it. The app ships a build of [our fork](https://github.com/spizganed/proot) of [termux/proot](https://github.com/termux/proot) with one netlink fix; each release names its source commit.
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
