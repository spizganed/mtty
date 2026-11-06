# Architecture

This file describes the parts of MeowTTY, how they connect, and why. The terminal core has its own file
(`term/docs/ARCHITECTURE.md`), and so has fastroot (`tools/fastroot/docs/ARCHITECTURE.md`).

## The parts

```
Android app (Kotlin, Compose)                      Linux system (files/<distro>/, under proot or fastroot)
┌──────────────────────────────┐                   ┌──────────────────────────────────────────────┐
│ MainActivity, Screens, Chat  │                   │ agentd (node server.js)                      │
│ Session, Term (term module)  │  WebSocket        │  ├─ tmux -L <sock>: one session per chat      │
│ Agentd.kt (OkHttp client) ───┼──127.0.0.1:port──▶│  │   └─ windows: claude, codex, opencode, pi,  │
│ App.kt, LinkService          │  text = JSON      │  │       shell                                │
│ Userland.kt (install, start) │  binary = bytes   │  ├─ readers: transcripts + screen captures    │
│ Services.kt, Sync.kt, Backup │                   │  ├─ pi-bridge.ts (unix socket per pi window)  │
└──────────────┬───────────────┘                   │  └─ meowtty-svc / -run / -screen (CLI tools)  │
               │ ProcessBuilder: libproot.so or     └──────────────────────────────────────────────┘
               └─ libfastroot-launch.so, then "node server.js"
```

- **The app** (`app/`, package `com.spizganed.meowtty`). It installs the Linux system, starts agentd, and shows the
  sessions as a chat or a terminal. `App.kt` owns the agentd link and the userland, so both live on in the background.
  `LinkService.kt` is the foreground service that keeps the process alive, with a wakelock.
- **Userland** (`Userland.kt`). It downloads a distro image (Ubuntu 26.04 by default, also Debian 13, Fedora 45,
  Alpine 3.24), checks it (`Pgp.kt`), and unpacks it with `TarExtract.kt`. Each distro is a folder `files/<distro>/`.
  Every program in it runs under proot (`libproot.so`) or fastroot (`libfastroot-launch.so`), see "Why" below.
- **agentd** (`agentd/server.js`, Node). It runs inside the Linux system and listens on `127.0.0.1`: port 18766 in
  the Dev app, 8765 in the release app (`BuildConfig.AGENTD_PORT`). The token is in `~/.config/meowtty/token`.
  The messages are in `docs/PROTOCOL.md`.
- **The harnesses** (Claude Code, Codex, OpenCode, pi and Oh My Pi, a shell). Each one runs as a tmux window. agentd
  types into it with `tmux send-keys` and paste buffers, and reads what it does from its transcript and its screen.
- **The terminal core** (`term/`, Gradle module `:term`). `Term.kt` in the app joins it to the agentd link.
- **CLI tools** for agents in the Linux system: `meowtty-svc`, `meowtty-run`, `meowtty-api` and `meowtty-screen`
  (`agentd/*.mjs`). Each one opens a WebSocket to agentd. agentd passes `meowtty-svc`, `meowtty-run` and `meowtty-api`
  requests to the app, because the app runs the services and the other Linux systems and owns the phone (`ApiCommand.kt`:
  clipboard, toast, vibrate, battery, open a link).
- **Home screen and boot** (`ServicesWidget.kt`, `ScriptsWidget.kt`, `BootReceiver.kt`): the services widget, the scripts widget
  (the files of `~/.shortcuts`, run in the background, a notification shows the result), and the switch "Start at phone boot"
  that starts the app service after a restart of the phone.

## Main flows

**App start.**
1. `App.kt` starts `LinkService`. If no distro is installed, `Setup.kt` shows the install screen.
2. `Userland.startAgentd()` reads `assets/agentd.tar` and hashes it with the files of the overlay
   `~/.config/meowtty/agentd`. When the hash changed, it stops the old agentd and waits until the port is free.
3. It unpacks the tar to `/opt/meowtty/agentd`, copies the overlay on top, and runs `node server.js` under proot or
   fastroot. The log goes to `files/agentd.log`.
4. It waits up to 15 s for the port and the token file. Then `Agentd.kt` connects with OkHttp. A dropped link connects
   again after 2 s.
5. At its start, agentd installs the `meowtty-svc` and `meowtty-module` commands. `setup()` sets the tmux server options
   (no status bar, 50000 lines of history, mouse, links). Then `serve()` opens the port and sets the npm prefix and the
   git defaults, and installs missing tools for agents (`ensureTools`).

**A new session.** The app sends `new` (cwd, harness, mode, model, effort). `newSession()` makes a tmux session with
the command from `harnessCommand()`. For Claude Code it writes a settings file with a `statusLine` command that writes
`$MEOWTTY_STATUS` (`<session>.<harness>.json`): that is how agentd learns the transcript path, the model and the usage.

**A message.** The app sends `send`. If the window is idle, agentd pastes the text (bracketed paste), then sends Enter.
If Claude Code is busy, the text goes into Claude Code at once, and Claude Code queues it: agentd lists it as a chip
(`claude: true`) until the screen shows no queued message. A tap on the chip takes it back (`claudeUnqueue`: Up moves the queued
messages into the input box, Ctrl+U clears it, the others go in again; Esc would stop the turn). Other harnesses use the agentd
queue (`drainQueue`), which sends the text when the turn ends.

**The chat.** `reader()` in `server.js` follows the transcript of the window in front:
- Claude Code: the JSONL in `~/.claude*/projects/<slug>/` (`chatItems`).
- Codex: the rollout JSONL (`codexItems` in `parsers.js`).
- OpenCode: `opencode export` (`opencodeItems`).
- pi: the session JSONL (`piItems`). The pi extension `pi-bridge.ts` sends live deltas over a unix socket.

Each line becomes chat items (`user`, `text`, `thinking`, `tool`, `result`, `image`, `error`), sent as `chat`.
A transcript holds a text block only when it ends. So agentd also captures the screen (`tmux capture-pane`) every
600 ms for the live reply and the spinner word (`liveClaude`, `screen.js`). The busy state is "a spinner in the last
2.5 s" (`steadyBusy`): one capture with no spinner during a redraw does not end the turn.

In the app, `Agentd.kt` turns the items into `ChatItem`s. `Chat.kt` draws them. In compact mode, 2 or more tool cards
in a row show as one card. A thinking card ends that run and shows open.

**The terminal.** The app sends `attach` with the size. agentd spawns `tmux attach` in a node-pty and sends its output
as binary frames. Keys go back as binary frames. `Term.kt` feeds the bytes to `Terminal` from the `term` module.

**meowtty-api.** The CLI sends `{t:'api', cmd, text}` to agentd. agentd gives it to the app links with a request number; the
main link runs `ApiCommand.run` and answers once; agentd sends `api-res` to the CLI (12 s time out). A bubble link stays silent.

**Services.** The list is `~/.config/meowtty/services.toml`. `Services.kt` in the app reads it and starts each entry in
the Linux system. Syncthing and Tailscale are features of the app with their own pages (`Sync.kt`, `Userland.kt`).

**Backup.** `Backup.kt` writes one `.meowbak` file (AES-256-GCM) with each Linux system, the fonts and the settings.
A restore into the other app moves the link2symlink files to its own folder (`Backup.moveLink`).

## Why it is built this way

- **No root, no kernel module.** proot runs a normal Linux system as an app. Was: Termux as the host. Is: the app has
  its own proot and its own terminal, and no Termux code.
- **fastroot as an option.** proot stops at each system call with ptrace, which is slow on many files. fastroot patches
  the system call sites instead (5 to 90 times faster on file work). The switch is Settings, Linux systems,
  "Fast files (fastroot)", which writes `files/fastroot-on`. A call that needs extra binds still uses proot.
- **agentd inside the Linux system.** The agents, tmux and their files are there. One small server reads transcripts
  and screens where they are, and the app only draws. A second client (`pt`, a CLI tool) uses the same protocol.
- **tmux for every session.** A session lives on when the app closes or the link drops. The user can open the real
  terminal of any chat.
- **Transcript plus screen.** The transcript gives exact items. The screen gives the live text, the spinner, prompts
  and login cards, which the transcript does not have.
- **The harness is not changed.** agentd types into the real CLI. So a new version of Claude Code or Codex needs no new
  app, only a parser fix when its transcript changes (`docs/HARNESSES.md`).
- **The agentd overlay.** A change to agentd is tested with no APK build: edit `~/.config/meowtty/agentd`, then stop
  node. The app starts it again within 10 s.
- **Two apps side by side.** The Dev app (`com.spizganed.meowtty.dev`, port 18766) is for tests. The release app
  (`com.spizganed.meowtty`, port 8765) is for real work and runs Syncthing. Each has its own Linux system.
