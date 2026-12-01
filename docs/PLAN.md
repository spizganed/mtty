# Product design

The product decisions of mtty: shape, first start, network, screens, plans. Code structure: `docs/ARCHITECTURE.md`.

## Shape

- One app. It needs no other app. The terminal is our own (`com.spizganed.mtty.term`), written from public specs, with no Termux code.
- The userland is a normal Linux distro run by fastroot. The user picks it at first start: Ubuntu (default), Debian, Fedora or Arch (`docs/DISTROS.md`).
  - The APK ships `libfastroot-launch.so` and `libfastroot.so` in the native lib folder (`lib*.so`), because Android starts programs only from there.
  - The engine starts the glibc loader of the distro, so glibc programs run with no glibc-runner.
  - Packages come from the official repositories. Agents install with their official install scripts.
- `mttyd` runs inside the userland; the UI talks to it over a loopback WebSocket.
- The app provides the Android tools (clipboard, open a link or file, share, notifications). mttyd asks the app over its link (`mtty-api`).
- `/sdcard` shows in the userland only when Settings, Permissions, "Agents can use phone storage" is on (off by default).

## First start

One screen shows the steps, with a progress bar for each download and install. The foreground service continues when the user leaves. The app downloads the distro, unpacks it, sets up the package manager, runs a full upgrade and installs bash, tmux, node, git, curl, gh, glab, fastfetch, python3 and agent tools. Then mttyd starts. Nothing else is installed.
After the first connect, the empty main screen shows two cards: **Choose your agents** (Settings, Agents) and **Connect GitHub and GitLab** (Settings, Accounts).

Downloads and images (`Userland.kt`, `Pgp.kt`, `TarExtract.kt`):
- A download goes to `name.part`. A restart sends `Range: bytes=N-` and appends on a 206 answer.
- `Pgp.kt` checks a detached OpenPGP v4 RSA signature with `java.security` (no gpg). The signing keys are in assets.
- Android's toybox `sha256sum -c` returns 0 for a wrong hash, so the app compares the hash in Kotlin.
- `TarExtract.kt` reads the gzip tar with plain file calls while the download still writes it: no program of the Linux system runs yet.

Built: the phantom process killer (Android 12 and later). The app reads the setting, records a kill of mttyd, and opens Settings, Permissions, Child process limit with the fix. Planned: ask for the battery exemption with one button; optional package checkmarks (shells, archives, editors, build tools); agent and account cards inside the setup flow.

## Network

- Tailscale: `tailscaled` runs in userspace mode inside the userland. SSH comes from Tailscale SSH (Servers, Tailscale, Set up). No sshd.
  - Outgoing connections to tailnet peers go through the SOCKS5 proxy of tailscaled (port 1055 in the release app). Syncthing uses `ALL_PROXY`.
  - With the Tailscale app and tailscaled both on, the phone shows twice in the tailnet.
- No port below 1024 (Android gives no app that right). Dev servers use 8080 and up; `tailscale serve` can map 443. All apps share one network, so a port another app uses is not free.
- LAN access is a separate switch. The default is key login only.
- No `ping` (no raw sockets), no `systemd` (mttyd starts the services), no Docker. Every distro package is arm64: x86-only programs do not run (for example Google's `aapt2`; Android builds need the arm64 one).
- Syncthing runs in the userland of the release app. A native screen shows folders, devices and sync state through the REST API on the loopback port `SYNC_PORT` (18384 release, 28384 Dev).

## Harnesses

A session runs one harness. New session picks it, and the model picks the real command. Agents install on request (Settings, Agents) and do not ship in the APK. What each agent can do and its account: `docs/HARNESSES.md`.
Pi is the recommended harness for models on the phone: its prompt is smaller than the prompt of OpenCode (unverified: about 1,300 against 7,900 tokens), so the first word comes sooner.
Go serves some models on its Anthropic route, so Claude Code uses them with no proxy. Models on the OpenAI chat route of Go need a translating proxy (for example claude-code-router).

## Screens

- **Main:** top bar (sessions button; one pill with the folder and, under it, the agent icon and the chat title; usage ring; More menu with Changes and the terminal or chat switch), the chat or terminal, prompt card, the model chip (model and effort, a tap changes them), composer. The empty screen has two buttons and the newest chats.
- **Chat:** bubbles, live streaming, thinking cards, tool cards, diffs, images, error cards, file links.
- **Terminal:** the editable keys row (Esc, Tab, Shift-Tab, Ctrl, Alt, Ctrl-C, arrows, `/ @ | ~ -`; Ctrl and Alt latch for one key) and orange links. Settings, Terminal and windows, Keys row adds keys: a label and the text to send (`\e` Escape, `\t` Tab, `^D` Ctrl+D).
- **Others:** image viewer, Files (viewer with find, editor), Changes (git diff, stage and revert per hunk), History, Guides, Settings (a list of pages), New session (project, agent, model list, effort). Sheets are for short pickers only: model, effort, mode, usage, keys.
- **Guides:** each has a "Copy prompt" button (a prompt for a coding agent on the user's PC that does the setup), then the manual steps. Guides: always-on ADB and Tailscale with SSH and Syncthing between PC and phone.

Planned: share into mtty from other apps, a Files explorer for `/sdcard`, a tree of subagents.

## Projects and sessions

- Every project lives in `~/projects`. mttyd watches the folder, so a new folder shows in the app at once, with the git branch and the count of changed files.
- "+" makes a folder with `git init -b main`, or clones a repo with `gh repo clone`. Trash moves a folder to `~/.local/share/mtty/trash`. Nothing is deleted.
- A session is one project folder and one harness. Many run at once and keep running when the app closes. The app attaches again when it opens, and a notification comes when an agent finishes or waits.
- The Chats page of Glass has a row for each session (title, agent, folder, state; swipe or hold to close), the recent chats. New Chat and New Shell are at the foot of the menu drawer.
- Planned: a PC on Tailscale as a remote host (an SSH tunnel to its `mttyd`, same protocol). Claude Remote Control in the official app is a separate path; mtty does not use its private protocol.
- `LinkService` is a foreground service of type `specialUse`: it keeps the link and alerts alive, holds a partial wakelock while there is work and has the action "Stop mtty".

## Subagents across harnesses (idea)

Goal: an agent hands work to an agent of another harness, and the app shows every running subagent. Now: the environment note says an agent can start others from the shell (`claude -p`, `pi -p`, `opencode run`, `codex exec`) and must say what it started. The app does not see such a run.
Plan: (1) a `mtty` command: `spawn <harness> "<task>"`, `list`, `read <id>`, `send <id> "<text>"`, over the mttyd socket; (2) mttyd records the parent of each child, and the Chats page shows children under it; (3) the agent note names `mtty spawn`. Open: how a child returns its result, the child limit on a low-memory phone, cost warnings for paid models.

## Local models

A model on the phone reads slowly; the harness hints and the Local AI page say so. Pi sends the smallest prompt, and llama.cpp caches the prompt, so later turns are faster. Idea, not built: local models in OpenCode as a "slow" option through its OpenAI-compatible provider. Claude Code with a local model needs a translation layer.

## Logo and icons

- The mark: the cat head as a terminal window, black, with an orange prompt (`>` and the cursor). `art/icon.py` makes the launcher icon (adaptive, with a monochrome layer), the notification icon, the splash, the logo in the app (`logo_head_cut`) and `art/icon.svg` (the README, the web site). `art/icons.py` writes `colors.xml`.
- `Brands.kt` draws brand marks of harnesses, models and providers from Simple Icons (CC0) and Lobe Icons (MIT), each in its real brand colour, never the accent. Claude Code (the agent, `claudecode`) has the Claude Code mascot; the Claude models and Anthropic have the Claude mark.

## Publish rules

- No "Termux" or "Claude" in the app name or logo.
- The app never stores credentials. Each CLI has its own sign-in flow. mttyd puts a key that the user gives (OpenCode Go) into the config of the tool. It reads the Claude Code OAuth token only to poll the plan usage (the user allowed it), and never logs, stores or sends it. A copy between Linux systems moves agent logins only when the user picks it.
- The app runs the unmodified `claude` binary with only `--settings` (status line, hooks) and `--append-system-prompt-file`. It types into the terminal, or runs `claude -p` for chat only.
- Licenses: the app is AGPL-3.0 with the Section 7 conditions in `NOTICE`. No commercial license.
