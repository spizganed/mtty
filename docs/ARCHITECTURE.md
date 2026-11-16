# Architecture

This is an explanation of how MeowTTY is built: the parts, how they connect, how the main flows run and why. It is for developers who change the app or meowttyd.
The terminal core has its own file (`term/docs/ARCHITECTURE.md`), and so has fastroot (`tools/fastroot/docs/ARCHITECTURE.md`).
`docs/architecture.html` draws the same facts as an interactive map: update it in the same commit. To find code, use `docs/CODEMAP.md`. For the messages, use `docs/PROTOCOL.md`.

## Overview

```text
Android app (Kotlin, Compose)                  Linux system (files/<distro>/, run by fastroot)
┌──────────────────────────────┐               ┌───────────────────────────────────────────────┐
│ MainActivity, Screens, Chat  │               │ meowttyd (node server.js)                       │
│ Session, Term (term module)  │  WebSocket    │  ├─ PTY host (meowtty-ptyhost): one session     │
│ Meowttyd.kt (OkHttp client) ─┼─127.0.0.1────▶│  │   for each chat: claude, codex, opencode,    │
│ App.kt, LinkService          │  text = JSON  │  │   pi, shell (tmux only as a fallback)        │
│ Userland.kt (install, start) │  binary=bytes │  ├─ readers: transcripts + screen reads         │
│ Services.kt, Sync.kt, Backup │               │  ├─ bridges: codex, opencode, acp, pi           │
└──────────────┬───────────────┘               │  └─ CLI tools: meowtty-svc, -run, -api, -screen │
               │ ProcessBuilder                └───────────────────────────────────────────────┘
               └─ libfastroot-launch.so (or libproot.so), then "node server.js"
```

The app draws the screens and owns the phone (services, backup, notifications, clipboard). meowttyd runs inside the Linux system, starts the agents, reads their transcripts and screens, and sends the result to the app.
The Linux system is a real ARM64 distribution in the app folder. fastroot lets its programs see that folder as `/`.

## The parts

**The app** (`app/`, package `com.spizganed.meowtty`) installs the Linux system, starts meowttyd and shows each session as a chat or a terminal.
`App.kt` owns the meowttyd link and the userland, so both live on in the background. `LinkService.kt` is the foreground service (wakelock) that keeps the process alive.

**Userland** (`Userland.kt`) installs a distro into the folder `files/<distro>/`:
- Ubuntu 26.04 (default) comes from `cdimage.ubuntu.com`, Debian 13 and Fedora 45 from Docker images, Arch from the LXC image server. `Pgp.kt` checks the signed sums, and `TarExtract.kt` unpacks the image.
- The unpack keeps the file modes and the non-root owners of the tarball (`Owners.kt`) and marks the system (`var/lib/fastroot/modes-kept`). fastroot then checks the rights of fake users (`FR_DAC=1`).
- Every program runs under fastroot (`libfastroot-launch.so`). proot (`libproot.so`) is only the fallback.
- The phone storage (`/sdcard`, `/storage`) is bound only when the file `phone-storage` exists (Settings, Permissions).

**meowttyd** (`meowttyd/server.js`, Node) listens on `127.0.0.1`: port 18766 in the Dev app, 8765 in the release app (`BuildConfig.MEOWTTYD_PORT`).
The token is in `~/.config/meowtty/token`.

**The harnesses** are Claude Code, Codex, OpenCode, pi, Oh My Pi, the ACP agents (Antigravity, Hermes, Cursor, DeepSeek Harness) and a shell.
Each one runs in a PTY host session. meowttyd types into it and reads what it does from its transcript and its screen. `exactTargets()` makes every tmux `-t` target exact (`=name:`).

**The terminal core** (`term/`, Gradle module `:term`, one core `GhosttyTerminal` behind `TermCore`). `Term.kt` joins it to the meowttyd link.

**CLI tools** for agents in the Linux system are `meowtty-svc`, `meowtty-run`, `meowtty-api` and `meowtty-screen` (`meowttyd/*.mjs`).
Each opens a WebSocket to meowttyd, which passes the `meowtty-svc`, `meowtty-run` and `meowtty-api` requests to the app, because the app runs the services and the other Linux systems and owns the phone (`ApiCommand.kt`).

**Home screen**: `ServicesWidget.kt` (services) and `ScriptsWidget.kt` (the files of `~/.shortcuts`). Was: a boot switch. Is: removed (Play Protect).


## Main flows

### App start

1. `App.kt` starts `LinkService`. With no distro installed, `Setup.kt` shows the install screen.
2. `Userland.startMeowttyd()` reads `assets/meowttyd.tar` and hashes it with the files of the overlay `~/.config/meowtty/meowttyd`. When the hash changed, it stops the old meowttyd and waits until the port is free.
3. It unpacks the tar to `/opt/meowtty/meowttyd`, copies the overlay on top and runs `node server.js` under fastroot. The log goes to `files/meowttyd.log`.
4. It waits up to 15 s for the port and the token file. Then `Meowttyd.kt` connects with OkHttp. A dropped link connects again after 2 s.
5. meowttyd installs the `meowtty-svc` and `meowtty-module` commands. `setup()` sets the tmux server options (no status bar, 50000 lines of history, mouse, links). `serve()` opens the port, sets the npm prefix and the git defaults, and installs missing tools for agents (`ensureTools`).

### A new session

The app sends `new` (cwd, harness, mode, model, effort). `newSession()` starts a PTY host session (or a tmux session when the file `ptyhost-off` exists) with the command from `harnessCommand()`.
For Claude Code it writes a settings file with a `statusLine` command that writes `$MEOWTTY_STATUS` (`<session>.<harness>.json`). That is how meowttyd learns the transcript path, the model and the usage.

### A message

The app sends `send`. If the window is idle, meowttyd pastes the text (bracketed paste), then sends Enter.
- **Claude Code, busy:** the text goes in at once and Claude Code queues it. meowttyd lists it in `queue` (`claude: true`) until the screen shows no queued message. The app shows a bubble (`showQueued`).
  A tap takes it back (`claudeUnqueue`): Up moves the queued messages into the input box, Ctrl+U clears it, and the others go in again.
- **Other harnesses:** the meowttyd queue (`drainQueue`) holds the text and sends it when the turn ends.

### The chat

`reader()` in `server.js` follows the transcript of the window in front. Every 200 ms it reads what is new and sends only new items.
- Claude Code: the JSONL in `~/.claude*/projects/<slug>/` (`chatItems`).
- Codex: the rollout JSONL (`codexItems` in `parsers.js`).
- OpenCode: its 2.x database, else `opencode export` (`opencodeItems`).
- pi: the session JSONL (`piItems`). The extension `pi-bridge.ts` sends live deltas over a unix socket.
- Hermes terminal: `~/.hermes/state.db` (`hermesItems`).

Each line becomes chat items (`user`, `notice`, `text`, `thinking`, `tool`, `result`, `image`, `error`), sent as `chat`.
A transcript holds a text block only when it ends, so meowttyd also reads the screen at most every 600 ms for the live reply (`liveClaude`).
Busy comes from the OSC 7501 state of a host session. Without it, a spinner in the last 2.5 s counts (`steadyBusy`).
Show Steps (`subagent`) reads Claude Code's `subagents/`, OpenCode's child chat, Oh My Pi's `<chat>/<agent>.jsonl` and Hermes' `state.db`.

In the app, `Meowttyd.kt` turns the items into `ChatItem`s. `Chat.kt` draws them in Material, `GlassChat.kt` in Glass.
In compact mode, 2 or more tool cards in a row show as one card; a thinking card ends the run.

### The terminal

The app sends `attach` with the size. For a host session, meowttyd gives the view its own host connection: first a snapshot, then the live bytes. For a tmux session, it spawns `tmux attach` in a node-pty.
Output goes to the app as binary frames, and keys come back as binary frames. `Term.kt` feeds the bytes to `TermCore` (`GhosttyTerminal`) of the `term` module.
`tmux()` sends each call for a host session to `hostTmux()`. The C host `meowtty-ptyhost` (`tools/ptyhost/host.c`) owns the PTYs and the screens: see `docs/PTYHOST.md`.

### A usage limit

`limitOf()` marks a Claude Code window at 100 % or with the limit line. The Glass card offers the other accounts. `account` runs `switchAccount()`: `--resume` of the same chat under the other config folder.

### meowtty-api

The CLI sends `{t:'api', cmd, text}` to meowttyd. meowttyd gives it to the app links with a request number. The main link runs `ApiCommand.run` and answers once. meowttyd then sends `api-res` to the CLI.
After 18 s with no answer (5 min for `dialog`) the CLI gets an error. A bubble link stays silent.

### Services

`Services.kt` reads `~/.config/meowtty/services.toml` and starts each entry in the Linux system. Syncthing and Tailscale are features of the app (`Sync.kt`, `Userland.kt`). See `docs/SERVICES.md`.

### Backup

`Backup.kt` writes one `.meowbak` file (AES-256-GCM) with each Linux system, the fonts and the settings.
A restore into the other app moves the link2symlink files to its own folder (`Backup.moveLink`).
toybox `tar` keeps no xattrs, so the export lists the fastroot owners in each system and the restore puts them back (`Owners.kt`).

## Claude Code in detail

**Use what the harness already has.** meowttyd does not copy Claude Code features.
- History: `chatHistory()` reads the chat files and shows the title that Claude Code stores in them (`agentName`, `customTitle`, `aiTitle`), in the order of its `/resume`. A new window reads only the head of a big chat file (up to 4 MB).
- Slash commands: `commands()` takes the names from the first message of `claude -p --output-format stream-json` (`probeClaudeCommands`, cached 12 h in `claude-commands.json`) for each config folder and project.

**Approvals by hook.** meowttyd writes a `PermissionRequest` hook into `claude-settings.json`.
- `meowttyd/hook.mjs` writes the request (tool, input, suggestions) to `<status file>.perm.<id>.json` and waits for `.answer`.
- `pendingPermission()` turns the request into the card of the app. `answer()` writes the answer, and Claude Code closes its own dialog.
- The hooks `PostToolUse`, `PostToolUseFailure`, `UserPromptSubmit` and `Stop` release a request that the user answered in the terminal. A dead hook process or a vanished dialog also ends a request.
- The questions of Claude Code (`AskUserQuestion`) use the same request: the app shows a form, and `answer` sends `answers`, which the hook returns as `updatedInput`.
- The plan card (`ExitPlanMode`) and the sign-in screens come from `parsePrompt()`.
- The status line JSON gives the prompt cache time (`prompt_cache.expires_at`) to the Usage screen.

**A dialog with no card.** `sessions()` adds `waiting` for a Claude Code window that has no prompt card and no sign-in. The `Notification` hook (`hook.mjs` writes `<status file>.notify`) or a dialog footer in the last 3 lines of the screen (`WAIT_FOOT` in `livestate.js`) sets it.
The app shows `WaitingCard` with "Open terminal" and "Save report". `report` writes a text file to `~/.local/share/meowtty/reports` (screen, hook log `<status file>.log`, version).
`docs/CLAUDE-FEATURES.md` lists what is native and what is terminal only. The tests use `meowttyd/fixtures/claude` (recorded screens and hook payloads).

## Chat only (headless)

Chat only means: no terminal screen, only a chat. Each agent has its own bridge, and all bridges write the same stream, so the chat code is shared.

**Claude Code.** `new` with `headless: true` starts `claude -p --input-format stream-json --output-format stream-json --include-partial-messages --permission-prompt-tool stdio` in a window with no screen.
- The shell makes a pipe `<status file>.in` (opened with `<>`, so Claude Code starts with the chat, not at the first message) and redirects stdout to `<status file>.stream`. The marker `<status file>.headless` names such a window (written by `fresh()`).
- `headlessFor()` keeps the state of each run for all clients (`headless.js`: `streamParser`): busy, the model and the `can_use_tool` requests.
- meowttyd writes the pipe (`headlessWrite`): user messages (images as content blocks), `interrupt`, `set_model`, `set_permission_mode` and the answers to `can_use_tool`.
- `pendingPermission()` turns a `can_use_tool` request into the same card as the hook path, so the app has one card for both modes.
- The chat is the transcript file of Claude Code, which meowttyd follows. The stream adds the text that grows now: live text grows one item, and the assistant line replaces it.
- The usage pill shows the model, the context of the last request and the plan limits (`rate_limit_event`). The last limits of each account stay in `limits.json`, and the context window of each model in `context-windows.json`. Model windows (Fable) come from a `claude -p` `get_usage` (`probeClaudeUsage`, 5 min).
- `interface` (`switchInterface`) swaps the window between chat only and the terminal with `respawn-window -k` and the same session id.
- `local-commands.js` (`tryLocalCommand`) answers the slash commands that `claude -p` refuses.

**Codex.** The same window shape, but the process is `codex-bridge.mjs`. It runs `codex app-server` (JSON-RPC lines on stdio), turns the events into the stream of `claude -p` and writes a Claude-format transcript to `~/.local/share/meowtty/codex-chat/<thread id>.jsonl`.
`slash` control requests carry `/model`, `/compact` and `/review` (`tryCodexSlash`). The way back to the terminal is `codex resume <thread id>`.

**OpenCode.** `opencode-bridge.mjs` starts `opencode serve` on a free port (basic auth, a random password), follows `GET /api/event` (server-sent events) and sends `POST /api/session/<id>/prompt`.
- Events become the stream of `claude -p` and a transcript in `~/.local/share/meowtty/opencode-chat/<session id>.jsonl`.
- A form of OpenCode (`form.created`) becomes the `AskUserQuestion` card. The answer goes to `.../form/<id>/reply`.
- A permission request (`permission.asked`) becomes a `can_use_tool` card (`once`, `always` or `reject`). Stop is `POST .../interrupt`.
- The model is set with `POST .../model` (`provider/model`, a variant for the effort). `/new`, `/model`, `/compact`, `/status` and `/help` run in the bridge.
- The bridge reads the account keys (`~/.config/meowtty/opencode.env`) at its start. There is no way back to the terminal yet.

**ACP agents.** `acp-bridge.mjs` runs `agy acp`, `hermes acp`, `cursor-agent acp` or `dsh --profile acp` (`ACP_CHAT` in `server.js`). A permission request becomes a `can_use_tool` card.
Hermes: a switch resumes the session id (`hermes chat -r`), and a new terminal gets `-m` and `--provider`.

**Slash hints.** Claude Code names its commands in the init message. The Codex and OpenCode bridges do the same.
Their init message carries the skills that the agent lists (`skills/list`, `GET /api/skill`, `GET /api/command`) and the personal skills of Claude Code (`meowttyd/skills.mjs`), which these agents do not load.
`streamParser` keeps them in `state.commands`, and `commands()` adds them to the list. A `/name args` of a personal skill goes to the agent as the text of the skill. The chat keeps the `/name args`.

**Agent notes.** At each session start `notes.js` builds notes from facts (distro, engine, tools, modules). Each agent gets them in the file it reads.

**The feature table.** `meowttyd/agents.js` lists for each agent what it can do (terminal, chat, switch, attach, stop, model, effort, subagents, history, resume, slash). `server.js` dispatches on it (`adapterOf`), and the app gets the `caps` booleans from it.

## The app UI

**Glass** is the default look (Settings, Appearance, Style), from `docs/APPLE-HIG.md`. The other style is Material (`classic` in the code).
- `GlassShell` is the home: five pages in a pager (Chats, History, Storage, Tools, Settings) under a floating tab bar whose lens follows the swipe. A chat opens as a push (`GlassMotion.push`, a spring).
- The open tab and chat live in `MainActivity`, so they stay while a shared screen covers Glass.
- Storage and Settings are shared screens. `GlassTheme` gives them the Glass palette, type and shapes. `LocalGlassStyle` makes `ScreenFrame` a large-title frame with no back arrow (the system Back goes back). Each shared page branches to a Glass layout from the kit in `GlassKit.kt`; the logic stays shared.
- A shell and the terminal of a chat open the Classic session screen in `GlassTheme`, with no drawer and the top bar `GlassTerminalBar`. Chat and terminal share one top bar with tabs (`GlassSessionTop`): a switch changes only the content and the bottom.
- A bubble in Glass shows `GlassChat`. A Classic bubble and the app share `SessionColumnContent`, `SessionSheets` and the link effects of `SessionScreen.kt`.

## Why it is built this way

- **No root, no kernel module.** fastroot runs a normal Linux system as an app. The app has no Termux code.
- **fastroot is the engine, proot the fallback.** proot stops at each system call with ptrace, which is slow on many files. fastroot patches the system call sites instead (15 to 90 times faster on file work). It is on by default.
  Settings, Linux systems, "Fast files (fastroot)" writes `files/fastroot-off` when off. Extra binds go in `FR_BINDS`. If meowttyd dies at start under fastroot, `fastrootFailed` makes proot run until the app restarts. No feature needs proot.
- **meowttyd inside the Linux system.** The agents and their files are there, so one small server reads them in place and the app only draws. A second client (`pt`) uses the same protocol.
- **A PTY host for every session.** It lives on when the app closes or meowttyd restarts. Was: tmux. Is: the host (`docs/PTYHOST.md`).
- **Transcript plus screen.** The transcript gives the chat items; the screen gives the spinner, prompts and login cards.
- **The harness is not changed.** meowttyd types into the real CLI. A new Claude Code or Codex needs only a parser fix when its transcript changes (`docs/HARNESSES.md`).
- **The meowttyd overlay.** To test a change with no APK build, edit `~/.config/meowtty/meowttyd`, then stop node. The app restarts it within 10 s.
- **Two apps side by side.** The Dev app (`com.spizganed.meowtty.dev`) is for tests. The release app (`com.spizganed.meowtty`) is for real work and runs Syncthing. Each has its own Linux system and port.
