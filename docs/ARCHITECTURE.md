# Architecture

This file describes the parts of MeowTTY, how they connect, and why. The terminal core has its own file
(`term/docs/ARCHITECTURE.md`), and so has fastroot (`tools/fastroot/docs/ARCHITECTURE.md`).
`docs/architecture.html` draws the same facts as an interactive map: update it in the same commit.

## The parts

```
Android app (Kotlin, Compose)                      Linux system (files/<distro>/, run by fastroot)
┌──────────────────────────────┐                   ┌──────────────────────────────────────────────┐
│ MainActivity, Screens, Chat  │                   │ meowttyd (node server.js)                      │
│ Session, Term (term module)  │  WebSocket        │  ├─ tmux -L <sock>: one session per chat      │
│ Meowttyd.kt (OkHttp client) ───┼──127.0.0.1:port──▶│  │   └─ windows: claude, codex, opencode, pi,  │
│ App.kt, LinkService          │  text = JSON      │  │       shell                                │
│ Userland.kt (install, start) │  binary = bytes   │  ├─ readers: transcripts + screen captures    │
│ Services.kt, Sync.kt, Backup │                   │  ├─ pi-bridge.ts (unix socket per pi window)  │
└──────────────┬───────────────┘                   │  └─ meowtty-svc / -run / -screen (CLI tools)  │
               │ ProcessBuilder: libproot.so or     └──────────────────────────────────────────────┘
               └─ libfastroot-launch.so, then "node server.js"
```

- **The app** (`app/`, package `com.spizganed.meowtty`). It installs the Linux system, starts meowttyd, and shows the
  sessions as a chat or a terminal. `App.kt` owns the meowttyd link and the userland, so both live on in the background.
  `LinkService.kt` is the foreground service (wakelock) that keeps the process alive.
- **Userland** (`Userland.kt`). It downloads a distro image (Ubuntu 26.04 by default, also Debian 13, Fedora 45,
  Arch from the LXC image server, unpacked from xz), checks it (`Pgp.kt`), and unpacks it with `TarExtract.kt`. Each distro is a folder `files/<distro>/`.
  The unpack keeps the file modes and the non-root owners of the tarball (`Owners.kt`), and marks the system (var/lib/fastroot/modes-kept):
  fastroot then checks the rights of fake users (`FR_DAC=1`).
  Every program in it runs under fastroot (`libfastroot-launch.so`). proot (`libproot.so`) is only the fallback, see "Why" below.
  The phone storage (`/sdcard`, `/storage`) is bound only when the file `phone-storage` exists (Settings, Permissions).
- **meowttyd** (`meowttyd/server.js`, Node). It runs inside the Linux system and listens on `127.0.0.1`: port 18766 in
  the Dev app, 8765 in the release app (`BuildConfig.MEOWTTYD_PORT`). The token is in `~/.config/meowtty/token`.
  Messages: `docs/PROTOCOL.md`. `workspaces.js` has the saved workspaces and the branch work.
- **The harnesses** (Claude Code, Codex, OpenCode, pi, Oh My Pi, the ACP agents, a shell). Each one runs in a PTY host session. meowttyd
  types into it and reads what it does from its transcript and its screen.
  `exactTargets()` makes every `-t` target exact (`=name:`).
- **The terminal core** (`term/`, Gradle module `:term`). `Term.kt` in the app joins it to the meowttyd link.
- **CLI tools** for agents in the Linux system: `meowtty-svc`, `meowtty-run`, `meowtty-api` and `meowtty-screen`
  (`meowttyd/*.mjs`). Each one opens a WebSocket to meowttyd. meowttyd passes `meowtty-svc`, `meowtty-run` and `meowtty-api`
  requests to the app, because the app runs the services and the other Linux systems and owns the phone (`ApiCommand.kt`:
  clipboard, toast, vibrate, battery, open a link).
- **Home screen** (`ServicesWidget.kt`, `ScriptsWidget.kt`): the services widget and the scripts widget
  (the files of `~/.shortcuts`, run in the background). Was: a boot switch. Is: removed (Play Protect).
- **QA tools** (`Perf.kt`, Dev build only). Was: a shake report with a screen recording. Is: removed (Play Protect). `CountRedraws` logs redraw counts
  (tag `Perf`).

## Main flows

**App start.**
1. `App.kt` starts `LinkService`. If no distro is installed, `Setup.kt` shows the install screen.
2. `Userland.startMeowttyd()` reads `assets/meowttyd.tar` and hashes it with the files of the overlay
   `~/.config/meowtty/meowttyd`. When the hash changed, it stops the old meowttyd and waits until the port is free.
3. It unpacks the tar to `/opt/meowtty/meowttyd`, copies the overlay on top, and runs `node server.js` under fastroot
   (proot only as the fallback). The log goes to `files/meowttyd.log`.
4. It waits up to 15 s for the port and the token file. Then `Meowttyd.kt` connects with OkHttp. A dropped link connects
   again after 2 s.
5. At its start, meowttyd installs the `meowtty-svc` and `meowtty-module` commands. `setup()` sets the tmux server options
   (no status bar, 50000 lines of history, mouse, links). Then `serve()` opens the port and sets the npm prefix and the
   git defaults, and installs missing tools for agents (`ensureTools`).

**A new session.** The app sends `new` (cwd, harness, mode, model, effort). `newSession()` makes a tmux session with
the command from `harnessCommand()`. For Claude Code it writes a settings file with a `statusLine` command that writes
`$MEOWTTY_STATUS` (`<session>.<harness>.json`): that is how meowttyd learns the transcript path, the model and the usage.

**A message.** The app sends `send`. If the window is idle, meowttyd pastes the text (bracketed paste), then sends Enter.
If Claude Code is busy, the text goes into Claude Code at once, and Claude Code queues it: meowttyd lists it in `queue`
(`claude: true`) until the screen shows no queued message. The app shows it as its bubble (`showQueued`). A tap takes it back (`claudeUnqueue`: Up moves the queued
messages into the input box, Ctrl+U clears it, the others go in again; Esc would stop the turn). Other harnesses use the meowttyd
queue (`drainQueue`), which sends the text when the turn ends.

**The chat.** `reader()` in `server.js` follows the transcript of the window in front:
- Claude Code: the JSONL in `~/.claude*/projects/<slug>/` (`chatItems`).
- Codex: the rollout JSONL (`codexItems` in `parsers.js`).
- OpenCode: `opencode export` (`opencodeItems`).
- pi: the session JSONL (`piItems`). The pi extension `pi-bridge.ts` sends live deltas over a unix socket.

Each line becomes chat items (`user`, `text`, `thinking`, `tool`, `result`, `image`, `error`), sent as `chat`.
A transcript holds a text block only when it ends, so meowttyd also reads the screen every 600 ms for the live reply
(`liveClaude`). Busy: OSC 7501 of a host session, else "a spinner in the last 2.5 s" (`steadyBusy`).
Show Steps sends `subagent`: Claude Code's `subagents/` folder, OpenCode's child chat in its database, Oh My Pi's
`<chat>/<agent>.jsonl`, Hermes's `state.db`.

In the app, `Meowttyd.kt` turns the items into `ChatItem`s. `Chat.kt` draws them in Classic, `GlassChat.kt` in Glass. In compact mode, 2 or more tool cards
in a row show as one card. A thinking card ends that run and shows open.

**The terminal.** The app sends `attach` with the size. meowttyd spawns `tmux attach` in a node-pty and sends its output
as binary frames. Keys go back as binary frames. `Term.kt` feeds the bytes to the `TermCore` of the `term` module (`GhosttyTerminal`).
`tmux()` routes the calls for a host session to `hostTmux()`. The C host `meowtty-ptyhost` (`tools/ptyhost/host.c`, libghostty-vt) owns its PTY and screen (`docs/PTYHOST.md`).

**A usage limit.** `limitOf()` marks a Claude Code window at 100 % or with the limit line. The Glass card offers the other
accounts; `account` runs `switchAccount()`: `--resume` of the same chat under the other config folder.

**meowtty-api.** The CLI sends `{t:'api', cmd, text}` to meowttyd. meowttyd gives it to the app links with a request number; the
main link runs `ApiCommand.run` and answers once; meowttyd sends `api-res` to the CLI (12 s time out). A bubble link stays silent.

**Services.** The list is `~/.config/meowtty/services.toml`. `Services.kt` in the app reads it and starts each entry in
the Linux system. Syncthing and Tailscale are features of the app with their own pages (`Sync.kt`, `Userland.kt`).

**Backup.** `Backup.kt` writes one `.meowbak` file (AES-256-GCM) with each Linux system, the fonts and the settings.
A restore into the other app moves the link2symlink files to its own folder (`Backup.moveLink`).
toybox `tar` keeps no xattrs: the export writes the stored owners of fastroot to a list in each system, the restore puts them back (`Owners.kt`).

## Why it is built this way

- **No root, no kernel module.** fastroot runs a normal Linux system as an app. The app has no Termux code.
- **fastroot is the engine, proot the fallback.** proot stops at each system call with ptrace, which is slow on many files. fastroot patches
  the system call sites instead (15 to 90 times faster on file work). It is on by default. Settings, Linux systems,
  "Fast files (fastroot)" writes `files/fastroot-off` when off. Extra binds go in `FR_BINDS`. If meowttyd dies at start under fastroot, `fastrootFailed` makes proot run until the app restarts. No feature needs proot.
- **meowttyd inside the Linux system.** The agents, tmux and their files are there. One small server reads transcripts
  and screens where they are, and the app only draws. A second client (`pt`) uses the same protocol.
- **A PTY host for every session.** It lives on when the app closes or meowttyd restarts. Was: tmux. Is: the host (`docs/PTYHOST.md`).
- **Transcript plus screen.** The transcript gives the chat items. The screen gives the spinner, prompts and login cards.
  Was: the screen also gave the live reply of a terminal window. Is: no, screen rows leaked into the chat.
- **The harness is not changed.** meowttyd types into the real CLI. So a new version of Claude Code or Codex needs no new
  app, only a parser fix when its transcript changes (`docs/HARNESSES.md`).
- **The meowttyd overlay.** A change to meowttyd is tested with no APK build: edit `~/.config/meowtty/meowttyd`, then stop
  node. The app starts it again within 10 s.
- **Two apps side by side.** The Dev app (`com.spizganed.meowtty.dev`, port 18766) is for tests. The release app
  (`com.spizganed.meowtty`, port 8765) is for real work and runs Syncthing. Each has its own Linux system.

**Use what the harness already has.** meowttyd does not copy Claude Code features. History: `chatHistory()` reads the chat files and
shows the title Claude Code stores in them (`agentName`, `customTitle`, `aiTitle`), the same order as its `/resume`. A new window
reads only the last 3 MB of a big chat file. Slash commands: `commands()` takes the names from the first message of
`claude -p --output-format stream-json` (`probeClaudeCommands`, cached 12 h in `claude-commands.json`), per config folder and project.

**Approvals by hook.** For Claude Code, meowttyd writes a `PermissionRequest` hook into `claude-settings.json`. `meowttyd/hook.mjs` writes the request
(tool, input, suggestions) to `<status file>.perm.<id>.json` and waits for `.answer`. `pendingPermission()` turns it into the card of the app, and
`answer()` writes the answer: Claude Code then closes its own dialog. The hooks `PostToolUse`, `PostToolUseFailure`, `UserPromptSubmit` and `Stop` release a
request that the user answered in the terminal. A dead hook process or a dialog gone from the screen also ends a request. The questions of Claude Code (`AskUserQuestion`) come in the same request:
the app shows a form and `answer` sends `answers`, which the hook returns as `updatedInput`. The plan card (`ExitPlanMode`) and the sign-in screens still
come from `parsePrompt()`. The status line JSON also gives the prompt cache time (`prompt_cache.expires_at`) to the Usage screen.

**A dialog with no card.** `sessions()` adds `waiting` for a Claude Code window that has no prompt card and no sign-in: the `Notification` hook (`hook.mjs`
writes `<status file>.notify`) or a dialog footer in the last 3 lines of the screen (`WAIT_FOOT`) sets it. The app shows `WaitingCard`: "Open terminal" and
"Save report". `report` makes a text file in `~/.local/share/meowtty/reports` (screen, hook log `<status file>.log`, version). `docs/CLAUDE-FEATURES.md`
lists what is native and what is terminal only. The tests: `meowttyd/fixtures/claude` (recorded screens and hook payloads) and the canary in whiskerADB-meowtty.

**Chat only (headless).** `new` with `headless: true` starts Claude Code as `claude -p --input-format stream-json --output-format stream-json
--include-partial-messages --permission-prompt-tool stdio` in a tmux window with no screen. The window shell makes a pipe
`<status file>.in` (opened with `<>`, so Claude Code starts with the chat, not at the first message) and redirects stdout to `<status file>.stream`; the marker `<status file>.headless` names such a window (written by `fresh()`).
`headlessFor()` keeps the state of each run for all clients (`headless.js`: `streamParser`): busy, the model, the `can_use_tool` requests. meowttyd writes
the pipe (`headlessWrite`): user messages (with images as content blocks), `interrupt`, `set_model`, `set_permission_mode` and the answers to `can_use_tool`.
`pendingPermission()` turns a `can_use_tool` request into the same card as the hook path, so the app has one card for both modes. The reader of a client follows
the stream file with its own parser (`follow`): live text grows one item, the assistant line replaces it. The usage pill shows the model and the context of the
last request and the plan limits (`rate_limit_event`); the last limits of each account stay in `limits.json` for the next chat, and the context window of each model in `context-windows.json` (a turn end reports it; until then the kept size gives the context ring). Sessions, kill, alerts and the queue work as before because the window is a tmux window.
The chat is the transcript file of Claude Code, which meowttyd follows; the stream adds the text that grows now. `interface` (`switchInterface`) swaps the window between
chat only and the terminal with `respawn-window -k` and the same session id. Slash commands that `claude -p` refuses are answered in `local-commands.js` (`tryLocalCommand`).

**Chat only for Codex.** The same window shape, but the process is `codex-bridge.mjs`: it runs `codex app-server` (JSON-RPC lines on stdio), turns the events into the stream of `claude -p` and writes a Claude-format transcript to
`~/.local/share/meowtty/codex-chat/<thread id>.jsonl`, which meowttyd follows. So the chat code is shared. `slash`
control requests carry `/model`, `/compact`, `/review` and the other commands (`tryCodexSlash`). The way back to the terminal is `codex resume <thread id>`.
**Agent notes.** `notes.js` builds them from facts (distro, engine, tools, modules) at each session start; each agent gets them in the file it reads (Hermes: a marked block in its SOUL.md).

**Chat only for the ACP agents.** The same shape; `acp-bridge.mjs` runs `agy acp`, `hermes acp`, `cursor-agent acp` or `dsh --profile acp` (`ACP_CHAT` in `server.js`). A permission request becomes a `can_use_tool` card. Resume and the model list: `docs/ANTIGRAVITY.md`.
**Glass style.** The default look (Settings, Appearance, Style), from `docs/APPLE-HIG.md`. The other style is Material (`classic` in the code). `GlassShell` is the home: five pages in a `HorizontalPager`
(Chats, History, Storage, Tools, Settings) under a floating tab bar whose lens follows the swipe. A chat opens as a push (`GlassMotion.push`, a spring).
The open tab and chat live in `MainActivity`, so they stay while a shared screen covers Glass. Storage and Settings are the shared screens: `GlassTheme`
gives them the Glass palette, type and shapes, and `LocalGlassStyle` makes `ScreenFrame` a large-title frame with no back arrow (the system Back goes back).
Each shared page branches to a Glass layout from the kit in `GlassKit.kt`; the logic stays shared. A shell, and the
terminal of a chat, open the Classic session screen in `GlassTheme`, no drawer, top bar `GlassTerminalBar`. Chat and terminal share one top bar with tabs (`GlassSessionTop`): a switch changes only the content and the bottom. A bubble in Glass shows `GlassChat`.

**Chat only for OpenCode.** The same shape with `opencode-bridge.mjs`. It starts `opencode serve` on a free port (basic auth, a random password), follows `GET /api/event`
(server-sent events) and sends `POST /api/session/<id>/prompt`. Text, reasoning and tool events become the stream of `claude -p` and a transcript in
`~/.local/share/meowtty/opencode-chat/<session id>.jsonl`. A form of OpenCode (`form.created`) becomes the `AskUserQuestion` card and the answer goes to `.../form/<id>/reply`.
A permission request (`permission.asked`) becomes a `can_use_tool` card (`once`, `always` or `reject`). Stop is `POST .../interrupt`. The model is set with `POST .../model`
(`provider/model`, a variant for the effort). `/new`, `/model`, `/compact`, `/status` and `/help` run in the bridge. There is no way back to the terminal yet.
The keys of the OpenCode accounts (`~/.config/meowtty/opencode.env`) are read before the bridge starts. Not checked: a permission request, images, resume of an old chat.

**Terminal core.** `term` has one core behind `TermCore`: `GhosttyTerminal` (libghostty-vt through `tools/libghostty/shim.c`).

**Slash hints of the chat-only agents.** Claude Code names its commands in the init message. The Codex and OpenCode bridges do the same: the init message
carries the skills that the agent lists (`skills/list`, `GET /api/skill`, `GET /api/command`) and the personal skills of Claude Code (`meowttyd/skills.mjs`:
`~/.claude/skills/<name>/SKILL.md` and `~/.claude/commands/<name>.md`, which these agents do not load). `streamParser` keeps them in `state.commands`, and `commands()` adds
them to the list of the bridge. A `/name args` of a personal skill goes to the agent as the text of the skill (the chat keeps the `/name args`). The window command opens its pipe
with `<>` so that the bridge starts with the window, not at the first message.
