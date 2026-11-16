# Product design

This is an explanation of the product decisions of MeowTTY: its shape, the first start, the network, the screens and what is planned. It is for the developer and the agents that change the app.
How the code is built is in `docs/ARCHITECTURE.md`. What works today is in `docs/STATUS.md`. The open work is in `docs/HANDOFF.md`.

## Shape

- One app. It needs no other app.
- The terminal is our own (`com.spizganed.meowtty.term`), written from the public specs. No Termux code is in the app.
- The userland is a normal Linux distro, run by fastroot (proot is the fallback). The user picks it at the first start: Ubuntu (default), Debian, Fedora or Arch Linux (`docs/DISTROS.md`).
  - The APK ships `fastroot-launch`, `libfastroot.so`, `proot`, its loader, `libtalloc` and `libandroid-shmem` in the native lib folder (`lib*.so`), because Android starts programs only from there. proot is GPL-2: the repo links its source.
  - The engine starts the glibc loader of the distro, so glibc programs run with no glibc-runner.
  - Packages come from the official repositories of the distro. Agents install with their official install scripts.
  - Was: our own Termux build, and the bootstrap of Termux as the core. Is: a normal distro under fastroot.
- `meowttyd` runs inside the userland. The UI talks to it over a loopback WebSocket inside the app.
- The app provides the Android tools: clipboard, open a link or file, share, notifications. meowttyd asks the app over its link (`meowtty-api`).
- `/sdcard` shows in the userland only when Settings, Permissions, "Agents can use phone storage" is on (off by default).

## First start

One screen shows the steps, with a progress bar for each download and install. The work goes on in the foreground service when the user leaves the screen.
The user picks a distro. The app downloads it, unpacks it, sets up the package manager, runs a full system upgrade and installs bash, tmux, node, git, curl, gh, glab, fastfetch, python3 and tools for agents. Then meowttyd starts. Nothing else is installed.

After the first connect, the empty main screen shows two cards: **Choose your agents** (Settings, Agents) and **Connect GitHub and GitLab** (Settings, Accounts).

Downloads and images (`Userland.kt`, `Pgp.kt`, `TarExtract.kt`):
- A download goes to `name.part`. A restart sends `Range: bytes=N-` and appends on a 206 answer.
- `Pgp.kt` checks a detached OpenPGP v4 RSA signature with `java.security`, with no gpg and no library. The app ships the signing keys in assets.
- Android's toybox `sha256sum -c` returns 0 for a wrong hash, so the app compares the hash in Kotlin.
- `TarExtract.kt` reads the gzip tar with plain file calls, with no proot, while the download still writes it. Was: toybox `tar` under proot (2 cores, about 10 times slower).

Planned (not built):
- Keep alive before anything runs: Android 12 and later kill child processes (the phantom process killer). Show how to switch it off and ask for the battery optimisation exemption with one button.
- Optional packages with checkmarks (shells, archives, search, editors, build tools, network tools).
- Agent and account cards inside the setup flow, so the first start ends with a working agent.

## Network

- Tailscale: `tailscaled` runs in userspace mode inside the userland. SSH comes from Tailscale SSH (Servers, Tailscale, Set up). No sshd is built.
  - Outgoing connections to tailnet peers go through the SOCKS5 proxy of tailscaled (port 1055 in the release app). Syncthing uses `ALL_PROXY`.
  - The phone is its own device in the tailnet. With the Tailscale app and tailscaled both on, it shows twice.
- No port below 1024 (Android gives no app that right). Dev servers use 8080 and up. `tailscale serve` can map 443 to a local port.
- All apps share one network, so a port that another app uses is not free.
- LAN access is a separate switch. The default is key login only.
- No `ping` (no raw sockets), no `systemd` (meowttyd starts the services), no Docker. Every distro package is arm64, so programs only for x86 do not run (for example Google's `aapt2`; Android builds need the arm64 one).
- Syncthing runs in the userland in the release app. A native screen shows folders, devices and the sync state through the REST API on the loopback port `SYNC_PORT` (18384 in the release app, 28384 in the Dev app).

## Harnesses

A session runs one harness. New session picks it, and the model of the harness picks the real command. Agents install on request (Settings, Agents) and do not ship in the APK.

| Harness | What runs | Account |
| --- | --- | --- |
| `claude` | Claude Code (accounts, and the OpenRouter and Go variants, are Claude Code too) | Claude login or API key |
| Oh My Pi (`omp`), pi | Cloud providers, or a llama.cpp model on the phone | Provider key, or none |
| `opencode` | OpenCode (terminal and chat only); free models need no account | None or Go key |
| `codex` | Codex CLI (its own models only) | ChatGPT login (the free plan works) |
| `hermes` | Hermes Agent (terminal and chat only over ACP) | API key or provider |
| `antigravity` | Antigravity CLI `agy` (terminal and chat only) | Google sign-in or Gemini key |
| `cursor` | Cursor CLI (terminal and chat only over ACP) | Own sign-in |
| `deepseek` | DeepSeek Harness `dsh` (chat only over ACP) | Own provider keys in `~/.dsh` |
| `shell` | The shell from Settings | None |

What each agent can do: `docs/HARNESSES.md`. Pi is the recommended harness for models on the phone: its prompt is smaller than the prompt of OpenCode (unverified: about 1,300 against 7,900 tokens), so the first word comes sooner.
Go serves some models on its Anthropic route, so Claude Code uses them with no proxy. Models on the OpenAI chat route of Go need a translating proxy for Claude Code (for example claude-code-router).

## Screens

- **Main:** the top bar (menu, one pill with the agent icon and the project, busy dot, terminal or chat switch, a shell button, usage ring), the chat or terminal, the prompt card, the model pill and the composer. The empty screen has two buttons and the newest chats.
- **Chat:** bubbles, live streaming, thinking cards, tool cards, diffs, images, error cards and file links.
- **Terminal:** the keys row (editable) and orange links. The keys row has Esc, Tab, Shift-Tab, Ctrl, Alt, Ctrl-C, the arrows and `/ @ | ~ -`. Ctrl and Alt latch for one key. Settings, Terminal and windows, Keys row reorders, removes and adds keys (a label and the text to send: `\e` Escape, `\t` Tab, `^D` Ctrl+D).
- **Other screens:** image viewer, Files, History, Guides, Settings (a list of pages) and New session (project, agent, model list, effort).
- Sheets are for short pickers only: model, effort, mode, usage and keys.
- **Guides:** each guide has a "Copy prompt" button. The prompt is for a coding agent on the user's PC that does the setup, and the manual steps follow below it. Guides: always-on ADB (wireless debugging, `adb tcpip`) and Tailscale with SSH and Syncthing between PC and phone.

Planned: a diff viewer for `git diff`, share into MeowTTY from other apps, a Files explorer for `/sdcard`, a tree of subagents.

## Projects and sessions

- Every project lives in `~/projects`. meowttyd watches that folder, so a folder that an agent or a shell makes shows in the app at once. The project list shows the git branch and the count of changed files.
- "+" makes a folder with `git init -b main`, or clones one of the user's repos with `gh repo clone`. Trash moves a folder to `~/.local/share/meowtty/trash`. Nothing is deleted.
- A session is one project folder and one harness. Many sessions run at the same time and keep running when the app closes. The app attaches again when it opens, and a notification comes when an agent finishes or waits.
- The Classic drawer has a card for each session (name, harness, title, folder, busy dot, close), then the New session card, and a Settings gear.
- A host is a machine that runs `meowttyd`. The phone userland is the first host. Planned: a PC on Tailscale as a remote host, with an SSH tunnel to its `meowttyd` (same protocol, so every screen works the same).
- Claude Remote Control in the official Claude app is a separate path. MeowTTY does not use its private protocol.

## Keep alive

`LinkService` is a foreground service of type `specialUse`. It keeps the meowttyd link and the alerts alive, holds a partial wakelock and has the notification action "Stop MeowTTY".

## Subagents across harnesses (idea)

Goal: an agent hands a part of its work to an agent of another harness, and the person sees every running subagent in the app.
Now: the environment note for every agent says it can start other agents from the shell (`claude -p`, `pi -p`, `opencode run`, `codex exec`) and must say what it started. Such a run is invisible to the app.

Plan:
1. A `meowtty` command in the userland: `spawn <harness> "<task>"`, `list`, `read <id>`, `send <id> "<text>"`. It talks to meowttyd over its socket.
2. meowttyd records the parent of each child. The drawer shows children under their parent.
3. The agent note names `meowtty spawn` instead of the raw CLIs.
4. Open: how a child returns its result, the limit of children on a phone with little memory, and cost warnings for paid models.

## Local models

The app says in its harness hints and on the Local AI page that a model on the phone reads slowly. A small prompt matters: pi sends the smallest prompt. llama.cpp keeps the prompt in its cache, so the next turns are faster.
Idea, not built: local models in OpenCode as a "slow" option through its OpenAI-compatible provider settings. Claude Code with a local model needs a translation layer.

## Logo and icons

- The black cat: `art/source` (the drawings), `art/*.svg` (traced), `art/trace.py` (makes the SVGs, the Android drawables and `colors.xml`). It shows in the launcher icon (adaptive, with a monochrome layer), the notification icon, the top bar and drawer (head), the empty screens and the README (full cat).
- `Brands.kt` draws the brand marks of harnesses, models and providers from Simple Icons (CC0) and Lobe Icons (MIT), each in the real colour of its brand, never the accent.

## Publish rules

- Do not use "Termux" or "Claude" in the app name or logo.
- The app never stores credentials. Each user signs in with the own flow of each CLI. meowttyd puts a key that the user gives (OpenCode Go) into the config of the tool. It never reads, exports or imports a login file of an agent.
- The app runs the unmodified `claude` binary. It adds only `--settings` (status line, hooks) and `--append-system-prompt-file`. It types into the terminal, or runs `claude -p` for chat only.
- Licenses: the app is AGPL-3.0 with the Section 7 conditions in `NOTICE`. No commercial license. proot (GPL-2) ships in the APK with a source link.
