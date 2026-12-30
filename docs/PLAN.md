# Product design

The product decisions of mtty: shape, first start, network, screens, plans. Code structure: `docs/ARCHITECTURE.md`.

## Shape

- One app. It needs no other app. The terminal is our own (`com.spizganed.mtty.term`), written from public specs, with no Termux code.
- The userland is Ubuntu, run by sidepod (`docs/DISTROS.md`).
  - The APK ships `libsidepod-launch.so` and `libsidepod.so` in the native lib folder (`lib*.so`), because Android starts programs only from there.
  - The engine starts the glibc loader of the distro, so glibc programs run with no glibc-runner.
  - Packages come from the official repositories. Agents install with their official install scripts.
- `mttyd` runs inside the userland; the UI talks to it with WebSocket messages over a socket file that only the app can reach.
- The app provides the Android tools (clipboard, open a link or file, share, notifications). mttyd asks the app over its link (`mtty-api`).
- `/sdcard` shows in the userland only when Settings, Permissions & access, "Phone storage" is on (off by default).

## First start

The setup guide has 4 pages: Ubuntu installs while the user picks an agent and lets mtty run in the background, then the agent installs and one button signs in (`docs/ARCHITECTURE.md`). The install shows its steps with progress bars. The foreground service continues when the user leaves. The app downloads Ubuntu, unpacks it, sets up the package manager, runs a full upgrade and installs bash, tmux, node, git, curl, gh, glab, fastfetch, python3 and agent tools. Then mttyd starts. Nothing else is installed.
A new install asks when a step is risky (permission mode `auto`).

Downloads and images (`DistroInstaller.kt`, `Pgp.kt`, `TarExtract.kt`):
- A download goes to `name.part`. A restart sends `Range: bytes=N-` and appends on a 206 answer.
- `Pgp.kt` checks a detached OpenPGP v4 RSA signature with `java.security` (no gpg). The signing keys are in assets.
- Android's toybox `sha256sum -c` returns 0 for a wrong hash, so the app compares the hash in Kotlin.
- `TarExtract.kt` reads the gzip tar with plain file calls while the download still writes it: no program of the Linux system runs yet.

Built: the phantom process killer (Android 12 and later). The app reads the setting, records a kill of mttyd, and opens Settings, Permissions & access, Child process limit with the fix. The setup guide also asks for the battery exemption. Planned: optional package checkmarks (shells, archives, editors, build tools).

## Network

- Tailscale: `tailscaled` runs in userspace mode inside the userland. SSH comes from Tailscale SSH (Settings, Tunnels). No sshd.
  - Outgoing connections to tailnet peers go through the SOCKS5 proxy of tailscaled (port 1055 in the release app).
  - With the Tailscale app and tailscaled both on, the phone shows twice in the tailnet.
- No port below 1024 (Android gives no app that right). Dev servers use 8080 and up; `tailscale serve` can map 443. All apps share one network, so a port another app uses is not free.
- On Android 17 and later, LAN access needs the Local network permission (Settings, Permissions & access).
- No `systemd` (mttyd starts the services), no Docker. Every distro package is arm64: x86-only programs do not run (for example Google's `aapt2`; Android builds need the arm64 one).

## Harnesses

A session runs one harness. New session picks it, and the model picks the real command. Agents install on request (Settings, Agents) and do not ship in the APK. What each agent can do and its account: `docs/HARNESSES.md`.

## Screens

- **Home:** up to 3 chats that need you, work or are done, a greeting, and the message box with folder and agent pills. One dialog holds every folder choice.
- **Chat:** top bar (menu, title with project icon, folder and context, usage ring). A tap on the title opens a menu with every action of the chat. Replies are plain text at full width (a bubble is a choice), your messages are bubbles, with live streaming, thinking, step cards, diffs, images, error cards and file links. Subagents and the hidden screen sit in a dock at the side. The message box holds attach, the model pill (model, effort), the permission shield, mic, voice mode and Send.
- **Terminal:** a tap on the title opens its menu (search, copy all, clear screen, text size, settings, close). The editable keys tray has Esc, Tab, Ctrl, Alt and the arrows in the lower row, and a scrolling row over it: Paste, Ctrl-C, `/ ~ - _ | &&`, Home, End, PgUp, PgDn, Shift-Tab. Ctrl and Alt hold for one key; a double tap locks. Links are tappable. Settings, Linux & Terminal, Terminal sets the text, the behavior, the keys and the shell.
- **Others:** image viewer, Files (viewer with find, editor), Settings (one list in 5 groups, a search). Usage, model, servers, subagents and folder are dialogs over the chat.
- **Outside the app:** Share sends text and files into the message box. A home screen widget shows the chats, New Chat, Voice and the servers.

## Projects and sessions

- Every project lives in `~/projects`. mttyd watches the folder, so a new folder shows in the app at once, with the git branch and the count of changed files.
- "+" makes a folder with `git init -b main`, or clones a repo with `gh repo clone`. Trash moves a folder to `~/.local/share/mtty/trash`. Nothing is deleted.
- A session is one project folder and one harness. Many run at once and keep running when the app closes. The app attaches again when it opens, and a notification comes when an agent finishes or waits.
- The menu drawer has the one list of chats: open ones (title, agent, folder, state; hold one to close it: its agent ends) and closed ones, newest first. A tap opens a closed chat again. New and Search are at the bottom of the menu drawer, over the tools. Settings, the pinned tools (Terminal is one) and More are at its foot.
- Planned: a PC on Tailscale as a remote host (an SSH tunnel to its `mttyd`, same protocol). Claude Remote Control in the official app is a separate path; mtty does not use its private protocol.
- `LinkService` is a foreground service of type `specialUse`: it keeps the link and alerts alive, holds a partial wakelock while there is work and has the action "Quit".

## Subagents across harnesses

An agent hands work to an agent of another harness with `mtty-delegate` (or the MCP tool `delegate`). The run uses `mttyd-go/cli_extra.go`, and the chat shows it as a helper: `HandOverCard` and `SubagentsDialog` show it, and a running one can be stopped. `docs/ARCHITECTURE.md` has the details. Open: the child limit on a low-memory phone, cost warnings for paid models.

## Logo and icons

- The mark: the cat head as a terminal window, black, with an orange prompt (`>` and the cursor). `art/icon.py` makes the launcher icon (adaptive, with a monochrome layer), the notification icon, the splash, the logo in the app (`logo_head_cut`) and `art/icon.svg` (the README, the web site). `art/icons.py` writes `colors.xml`.
- `Brands.kt` draws brand marks of harnesses, models and providers from Simple Icons (CC0) and Lobe Icons (MIT), each in its real brand colour, never the accent. Claude Code (the agent, `claudecode`) has the Claude Code mascot; the Claude models and Anthropic have the Claude mark.

## Publish rules

- No "Termux" or "Claude" in the app name or logo.
- The app never stores credentials. Each CLI has its own sign-in flow (opened in a temporary terminal). For an agent with no interactive login (DeepSeek), mttyd writes the API key into that tool's own config file. It reads the Claude Code OAuth token only to poll the plan usage (the user allowed it), and never logs, stores or sends it. A copy between Linux systems moves agent logins only when the user picks it.
- The app runs the unmodified `claude` binary with its own flags: `--settings` (status line, hooks), `--append-system-prompt-file`, the MCP config, the mode, the model, the effort and the chat to resume. It types into the terminal, or runs `claude -p` for chat only.
- Licenses: the app is AGPL-3.0 with the Section 7 conditions in `NOTICE`. No commercial license.
