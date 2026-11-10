# Plan

## Shape

- One app. It needs no other app.
- The terminal is our own (`com.spizganed.meowtty.term`), written from the public specs. No Termux code is in the app.
- Userland: a normal Linux distro, run by fastroot (proot is the fallback). The user picks it at first start: Ubuntu (default), or Debian or Fedora as other systems (`docs/DISTROS.md`); Arch Linux ARM is no longer offered for a new install.
  - The APK ships `fastroot-launch`, `libfastroot.so`, `proot`, its loader, `libtalloc` and `libandroid-shmem` in the native lib folder (`lib*.so`), because Android starts programs only from there. proot is GPL-2: the repo links its source.
  - The engine starts the distro's own glibc loader, so glibc programs run with no glibc-runner.
  - Packages come from the distro's official repositories. Agents install with their official install scripts.
  - Was: our own Termux build, and Termux's bootstrap as the core. Is: a normal distro under fastroot.
- `agentd` runs inside the userland. It owns one tmux session for each project, with one window for each harness.
- The UI talks to `agentd` over a loopback WebSocket inside the app.
- Android tools come from the app: clipboard, open a link or file, share, notifications. agentd asks the app over its link.
- `/sdcard` shows in the userland only when Settings, Permissions, "Agents can use phone storage" is on (off by default).

## Proot findings (2026-10-27, Android 16; proot is the fallback)

The test app is in git history before 2026-10-29. What still holds:
- proot, its loader, libtalloc and libandroid-shmem start from the APK native library folder. No root is needed.
- Options: `--kill-on-exit --link2symlink --sysvipc -L`, and binds for `/dev/random` (to `/dev/urandom`), `/dev/fd`, `/dev/stdin`, `/dev/stdout`, `/dev/stderr`. Keep seccomp on (Termux's default; `PROOT_NO_SECCOMP=1` turns it off): process starts are 1.6 times faster. `-L` costs about 6 % on file work; keep it for Debian and Ubuntu (dpkg).
- Against native Termux, proot is about 1.1x slower on process starts and compute, but 7x to 11x slower on file work (`git status`, `find`): each path call stops in the tracer. No option fixes it. `core.untrackedCache` helps git a little. fastroot is the fix (`tools/fastroot`).
- `/etc/resolv.conf` can be a link to systemd's resolver: remove it, then write the file. A tarball can hold read-only folders: `chmod -R u+w` before `rm -rf` of an old userland.
- apt runs as root under proot `-0` with no extra settings. HTTPS to GitHub works.
- Claude Code installs with `curl -fsSL https://claude.ai/install.sh | bash` and runs with the glibc of the distro, with no glibc-runner.

Downloads and images (now `Userland.kt`, `Pgp.kt`, `TarExtract.kt`):
- Resume: the download goes to `name.part`; a restart sends `Range: bytes=N-` and appends on 206.
- Signatures: `Pgp.kt` checks a detached OpenPGP v4 RSA signature with `java.security`, with no gpg and no library. The app ships the signing keys in assets.
- Android's toybox `sha256sum -c` does not check stdin and returns 0 for a wrong hash: compare the hash in Kotlin.
- Ubuntu: the official Ubuntu Base tarball (26.04.1, 35 MB, HTTPS), signature of `SHA256SUMS`, then the SHA-256 of the tarball. Debian 13: the official Docker rootfs (debuerreotype, 50 MB), no signature of its own. Fedora: see `docs/DISTROS.md`. Arch Linux ARM has no image under 790 MB: it is no longer offered for a new install.
- Unpack: `TarExtract.kt` reads the gzip tar with plain file calls, with no proot, while the download still writes it. Was: toybox `tar` under proot used about 2 cores and was about 10 times slower.

## First start

One screen with steps and a progress bar for each download and install. The work goes on in the foreground service when the user leaves the screen.

Now: the user picks a distro (Ubuntu by default, or Debian or Fedora). The app downloads it, unpacks it, sets up the package manager, runs a full system upgrade and installs bash, tmux, node, git, curl, gh, glab, fastfetch, python3 and tools for agents. agentd starts. Nothing else is installed.

After the first connect, the empty main screen shows cards: **Choose your agents** (Settings, Agents: Claude Code, pi, OpenCode, Codex, each on its own) and **Connect GitHub and GitLab** (Settings, Accounts).

Planned (not built):
- Keep alive before anything runs: Android 12 and later kill child processes (the phantom process killer). Show how to switch it off (Developer options, "Disable child process restrictions" on Android 14 and later, or ADB). Ask for the battery optimisation exemption with one button.
- Optional packages with checkmarks and one line on each: shells (fish, zsh), archives (zip, unzip, p7zip), search (ripgrep, fd), editors (nano, micro, vim), build (make, gcc, python), network (openssh, tailscale, syncthing).
- Move the agent and account cards into the setup flow itself, so the first start ends with a working agent.
- Every distro package is arm64. Programs only for x86 do not run (for example Google's `aapt2`; Android builds need the arm64 one). `box64` can run some of them.
- A temporary import button for a config archive helps debugging; the clean app has none of the developer's own settings.

## Network

- Tailscale: `tailscaled` in userspace mode runs inside the userland by default. An option uses the Tailscale Android app instead.
  - SSH: Tailscale SSH (Servers, Tailscale, Set up). No sshd is built.
  - Outgoing connections to tailnet peers go through tailscaled's SOCKS5 proxy (port 1055 in the release app). Syncthing uses `ALL_PROXY`.
  - The phone is its own device in the tailnet. With the Tailscale app and tailscaled both on, it shows twice.
- Ports: no port below 1024 (Android gives no app that right). Dev servers use 8080 and up. `tailscale serve` can map 443 to a local port.
- All apps share one network: a port that another app uses is not free. The app shows "port in use" with the program that holds it, if it can see it.
- LAN access is a separate switch. Default: key login only.
- No `ping` (no raw sockets), no `systemd` (agentd starts the services), no Docker.

## Guides in the app

A Guides screen. Each guide has a "Copy prompt" button: a prompt for a coding agent on the user's PC that does the setup, and the manual steps below it.
- Always-on ADB: wireless debugging, pairing, `adb tcpip`, and the local ADB link on the phone itself. With it, the app can switch off the phantom process killer.
- Tailscale on PC and phone, SSH both ways (PC to phone, phone to PC), and Syncthing between them.

## Harnesses

A session runs one harness in a tmux window. New session picks it; a model of the chosen harness picks the real command.

| Harness | What runs | Account |
| --- | --- | --- |
| `claude` | Claude Code | Claude login or API key |
| `openrouter` | Claude Code on OpenRouter models (own config folder `~/.claude-or`) | OpenRouter key |
| `pi`, `local` | Oh My Pi (`omp`): cloud providers, or a llama.cpp model on the phone | provider key, or none |
| `antigravity` | Antigravity CLI (`agy`): chat view and terminal | Google sign-in or Gemini key |
| `hermes` | Hermes Agent: terminal only | API key or provider |
| `opencode` | OpenCode (terminal screen and chat view); free models need no account | none or Go key |
| `codex` | Codex CLI (its own models only) | ChatGPT login (the free plan works) |
| `shell` | the shell from Settings | none |

- Agents are installed on request (Settings, Agents), not shipped.
- Go serves Qwen 3.8, MiniMax M3 and Claude Haiku 5.5 on its Anthropic route, so Claude Code uses them with no proxy. Models on Go's OpenAI chat route need a translating proxy for Claude Code (for example claude-code-router). Codex speaks the Responses API, which Go provides for every model.
- Pi is the recommended harness for models on the phone (a prompt of about 1,300 tokens, against 7,900 for OpenCode).
- `dsh` (DeepSeek Harness) was dropped: DeepSeek is a pi provider.

## Screens

Done:
- **Main:** the top bar (menu, one orange pill with the agent icon and the project, busy dot, terminal or chat switch, a shell button, usage ring), the chat or terminal, the prompt card, the model pill, the composer. The empty screen has two buttons and the newest chats.
- **Chat:** orange and grey bubbles, live streaming, thinking cards, tool cards, diffs, images, error cards, file links.
- **Terminal:** the keys row (editable), orange links.
- **Image viewer**, **Files** (Projects and System tabs, viewer with colours and line numbers), **History**, **Guides**, **Settings** (a list of pages: Appearance, Agents, accounts, Terminal, Notifications and bubbles, Models, Local AI, Linux systems, Backup and restore, Syncthing, Tailscale, Desktop, Permissions and more), **New session** (project, agent, model list, effort).
- Sheets only for short pickers: model, effort and mode; usage; keys.

Planned:
- A diff viewer for the changes of a project (`git diff`), a first-run setup, share into MeowTTY from other apps, a Files explorer for `/sdcard`, a tree of subagents.

## Projects

- Every project lives in `~/projects`. The app reads only that folder.
- agentd watches `~/projects`. A folder that an agent or a shell makes shows in the app at once.
- The project list shows the git branch and the count of changed files.
- "+" makes a folder with `git init -b main`, or clones one of the user's repos with `gh repo clone`.
- Trash moves a folder to `~/.local/share/meowtty/trash`. Nothing is deleted.

## Sessions and hosts

- A session is one tmux session: one project folder and its harness. Many sessions can run at the same time.
- The drawer has a card for each session (name, harness, title, folder, busy dot, close), then the New session card, and a Settings gear.
- Sessions keep running when the app closes. The app attaches again when it opens. A notification comes when an agent finishes or waits.
- A host is a machine that runs `agentd`. The phone userland is the first host.
- Planned: a remote host is a PC on Tailscale. The app opens an SSH tunnel to the `agentd` on that PC; the protocol is the same, so every screen works the same. The PC runs `agentd` with Node and tmux.
- Planned: a swipe on the terminal goes to the next session; a long press on a card renames it.
- Claude Remote Control in the official Claude app is a separate path. MeowTTY does not use its private protocol.

## Keys bar

Done: a two-row keys bar (Esc, Tab, Shift-Tab, Ctrl, Alt, Ctrl-C, arrows, `/ @ | ~ -`), Ctrl and Alt latch for one key, and **Settings, Terminal and windows, Keys row** lets the user reorder, remove and add keys (a label and the text to send: `\e` Escape, `\t` Tab, `^D` Ctrl+D).

Ideas, not built: a cursor pad key, a swipe up for a second key, a full PC panel (F1 to F12, Home, End, PgUp, PgDn), macros.

## Sync and SSH

- Syncthing runs in the userland. A native screen shows folders, devices, the sync state, and pause and resume. It uses the Syncthing REST API on the loopback port of the build (`SYNC_PORT`: 18384 in the release app, 28384 in the Dev app).
- An import step copies an existing Syncthing config and keys, so the device ID stays the same.
- Tailscale: `tailscaled` in userspace mode by default; the Tailscale Android app as an option (see Network).
- The switch and the Syncthing state also show in the notification.

## Keep alive

- Now: `LinkService`, a foreground service of type `specialUse`, keeps the agentd link and the alerts alive. Its notification has an Exit action.
- Planned: the same service owns the userland processes, as `EngineService` in Misa. A partial wakelock is on by default; a notification action turns it off.
- First start asks for the battery optimisation exemption and explains the phantom process killer (see First start).

## Logo

The black cat: `art/source` (the drawings), `art/*.svg` (traced), `art/trace.py` (makes the SVGs, the Android drawables and `colors.xml`). In use: the launcher icon (adaptive, with a monochrome layer), the notification icon, the top bar and drawer (head), the empty screens and the README (full cat).

## History

- Exec test (2026-10-27, Android 16, targetSdk 37): a file in app data does not start (`EACCES`); `/system/bin/linker64 <file>` and files in the APK native lib folder do. `linker64` cannot load the glibc loader. Was: a native core with our own Termux build and the glibc loader in the APK. Is: a distro under proot (see Shape).

## Publish rules

- Do not use "Termux" or "Claude" in the app name or logo.
- The app never stores credentials. Each user signs in with each CLI's own flow. agentd puts a key the user gives (OpenCode Go) into the tool's own config. It never reads, exports or imports a login file of an agent: each agent CLI signs in with its own flow and keeps its own files (decision 2026-11-10).
- The app runs the unmodified `claude` binary. It adds only `--settings` (status line, hooks) and `--append-system-prompt-file`. It types into the terminal, or runs `claude -p` for chat only.
- Licenses: the app is AGPL-3.0 with Section 7 conditions in `NOTICE`. No commercial license (2026-11-06). proot (GPL-2) ships in the APK with a source link.

## Desktop

Done: see `docs/DESKTOP.md` (KDE Plasma or XFCE, a native X server, the screen without a copy, GPU through Zink or DRI3).

## Subagents across harnesses (idea, 2026-10-29)

Goal: an agent can hand a part of its work to an agent in another harness (for example Claude Code starts a Codex or pi run). The person sees every running subagent in the app and can open it.

Now (done): the environment note for every agent says it can start other agents from the shell (`claude -p`, `pi -p`, `opencode run`, `codex exec`) and must say what it started. Such a run is invisible to the app: it is a plain child process of the parent's shell.

Plan:
1. A small `meowtty` command in the userland that talks to agentd over its socket: `meowtty spawn <harness> "<task>"` starts a new tmux window for that harness in the same project, with the task as the first message, and prints the window id. `meowtty list` shows the child windows and their state. `meowtty read <id>` prints the last reply of a child. `meowtty send <id> "<text>"` sends it a message.
2. agentd records the parent of each child (session and window). The drawer shows children under their parent, with the busy dot, and a count on the parent card.
3. The agent note then names `meowtty spawn` instead of the raw CLIs, so every subagent is visible. A guide in the app explains the feature to the person.
4. Open: how a child returns its result to the parent (the parent polls `meowtty read`, or the child writes a file); limits on how many children run at once on a phone with little memory; cost warnings when a child uses a paid model.

Codex has a chat view too (`codexItems` reads `~/.codex/sessions`).

## Local models in other harnesses (2026-10-29)

Pi is the recommended harness for models on the phone: its prompt is about 1,300 tokens. OpenCode sends about 7,900 and Claude Code more. At the measured read speed of LFM3 (about 100 to 150 tokens/s) that is about 10 s of reading for pi and over a minute for OpenCode before the first word. llama.cpp keeps the prompt in its cache, so the next turns are faster.
Done: the app says so (harness hints, Local AI page). Idea, not built: offer local models in OpenCode as a "slow" option through its OpenAI-compatible provider settings pointing at the llama.cpp server. Claude Code with a local model needs a translation layer (its system prompt breaks some chat templates; see the 2026-10-28 notes).

## Icons

`Brands.kt` draws brand marks from Simple Icons (CC0) and Lobe Icons (MIT, github.com/lobehub/lobe-icons) for the harnesses, models and providers, each in the real colour of its brand, never the accent.
The desktop research notes of 2026-10-31 (Plasma on Arch, Debian and Ubuntu, the KWin crash, reading the Termux:X11 code) are in the git history of this file. The GPU of the phone is an Adreno 810, not a 710.

