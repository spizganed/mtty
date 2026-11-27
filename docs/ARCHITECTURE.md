# Architecture

How mtty is built: the parts, the main flows and the reasons. The terminal core has `term/docs/ARCHITECTURE.md`, fastroot has `tools/fastroot/docs/ARCHITECTURE.md`.
`docs/architecture.html` draws the same facts as a map: update it in the same commit. To find code, use `docs/CODEMAP.md`. For the messages, use `docs/PROTOCOL.md`.

## Overview

```text
Android app (Kotlin, Compose)                  Linux system (files/<distro>/, run by fastroot)
┌──────────────────────────────┐               ┌───────────────────────────────────────────────┐
│ MainActivity, Screens, Chat  │               │ mttyd (node server.js)                       │
│ Session, Term (term module)  │  WebSocket    │  ├─ PTY host (mtty-ptyhost): one session     │
│ Mttyd.kt (OkHttp client) ─┼─127.0.0.1────▶│  │   for each chat: claude, codex, opencode,    │
│ App.kt, LinkService          │  text = JSON  │  │   pi, shell (tmux only as a fallback)        │
│ Userland.kt (install, start) │  binary=bytes │  ├─ readers: transcripts + screen reads         │
│ Services.kt, Sync.kt, Backup │               │  ├─ bridges: codex, opencode, acp, pi           │
└──────────────┬───────────────┘               │  └─ CLI tools: mtty-svc, -run, -api, -screen │
               │ ProcessBuilder                └───────────────────────────────────────────────┘
               └─ libfastroot-launch.so, then "node server.js"
```

The app draws the screens and owns the phone (services, backup, notifications, clipboard). mttyd runs inside the Linux system, starts the agents, reads their transcripts and screens, and sends the result to the app.
The Linux system is a real ARM64 distribution in the app folder. fastroot lets its programs see that folder as `/`.

## The parts

- **App** (`app/`, package `com.spizganed.mtty`). `App.kt` owns the mttyd link and the userland. `LinkService.kt` is the foreground service that keeps the process alive. It holds a wake lock while an agent works (mttyd sends `wake`), a service runs or the link is down; with all idle for 2 minutes the lock goes, so an idle phone can sleep. A schedule alarm sets the busy state until mttyd answers.
- **Userland** (`Userland.kt`) installs a distro into `files/<distro>/`: Ubuntu 26.04 (default, `cdimage.ubuntu.com`), Debian 13 and Fedora 45 (Docker images), Arch (LXC image server). `Pgp.kt` checks the signed sums.
  - The unpack keeps the file modes and non-root owners of the tarball (`Owners.kt`) and marks the system (`var/lib/fastroot/modes-kept`). fastroot then checks the rights of fake users (`FR_DAC=1`).
  - Every program runs under fastroot (`libfastroot-launch.so`). The app ships no proot.
  - The phone storage (`/sdcard`, `/storage`) is bound only when the file `phone-storage` exists (Settings, Permissions).
- **mttyd** (`mttyd/server.js`, Node) listens on `127.0.0.1`: port 18767 in the Dev app, 8767 in the release app (`BuildConfig.MTTYD_PORT`). The token is in `~/.config/mtty/token`.
- **Harnesses**: Claude Code, Codex, OpenCode, pi, Oh My Pi, the ACP agents (Antigravity, Hermes, Cursor, Grok, DeepSeek Harness) and a shell. A terminal window runs in a PTY host session; a chat-only window runs its bridge in a session with no screen. mttyd types into it and reads its transcript and screen.
- **Terminal core** (`term/`, Gradle module `:term`): one core, `GhosttyTerminal`, behind `TermCore`. `Term.kt` joins it to the mttyd link.
- **CLI tools** for agents: `mtty-svc`, `mtty-run`, `mtty-api`, `mtty-screen` (`mttyd/*.mjs`). Each opens a WebSocket to mttyd. `mtty-help` is offline: it prints the guides in `mttyd/help/<topic>.md`. mttyd passes the first three to the app (`ApiCommand.kt`), because the app runs the services and the other Linux systems.
- **Home screen**: `ServicesWidget.kt` and `ScriptsWidget.kt` (the files of `~/.shortcuts`). There is no start at boot (Play Protect).

## Main flows

### App start

1. `App.kt` starts `LinkService`. With no distro installed, `Setup.kt` shows the install screen.
2. `Userland.startMttyd()` hashes `assets/mttyd.tar` with the files of the overlay `~/.config/mtty/mttyd`. When the hash changed, it stops the old mttyd and waits until the port is free.
3. It unpacks the tar to `/opt/mtty/mttyd`, copies the overlay on top and runs `node server.js` under fastroot. The log goes to `files/logs/mttyd.log` (`docs/LOGS.md`).
4. Before the first start on a new Android build (and after a start that failed), `Userland.selfTest` runs `/bin/true` under fastroot. When it fails (an Android update can change SELinux or seccomp), the main screen names the cause (`startProblem`) and mttyd does not start.
   It waits up to 15 s for the port and the token file. Then `Mttyd.kt` connects. A dropped link connects again after 2 s. The app pings the link every 15 s, and mttyd pings each client every 30 s: a side that answers no ping is cut off.
   When the mttyd process ends by itself, `App` starts it again at once (`mttydDied`). After 10 s with no link it tries again; after 30 s it stops a mttyd that holds the port but does not answer, then starts a new one. Before mttyd starts, the app sets `/` to 0755 and `/etc/localtime` to the zone of the phone; a `TIMEZONE_CHANGED` broadcast sets the zone again (`App`).
5. mttyd installs `mtty-svc` and `mtty-module`, sets the tmux options, opens the port, sets the npm prefix and git defaults, and installs missing agent tools (`ensureTools`).
6. mttyd opens again the sessions of `~/.config/mtty/open-sessions.json` when no session runs (`opensessions.js`). Android ends the PTY host and tmux when it ends the whole app; each chat then resumes its conversation in its folder. mttyd writes the file when the session list changes, and once a minute.
   Per-session state that must live on after a restart of mttyd is in `session-state.json` (`createDurableMaps`): the sent `cid`s, the last prompt, the limit waits, the first message and the models picked in the app. All state files are written through a temporary file and a rename (`atomic.js`), so a kill never leaves a cut file.
7. When mttyd ends by a SIGKILL that the app did not send, and the child process limit of Android 12 or later is on, `Userland.phantomKill` records it and posts a notice. `onResume` then opens Settings, Permissions, Child process limit (`ChildLimit.kt`).

### A new session

The app sends `new` (cwd, harness, mode, model, effort). `newSession()` starts a PTY host session (a tmux session when the file `ptyhost-off` exists) with the command from `harnessCommand()`.
For Claude Code it writes a settings file with a `statusLine` command that writes `$MTTY_STATUS` (`<session>.<harness>.json`). That is how mttyd learns the transcript path, the model and the usage.

### A message

The app shows the bubble at once and sends `send` with a `cid` (`Mttyd.sendMessage`). If the window is idle, mttyd pastes the text (bracketed paste), then sends Enter.
- **Order:** the sends of one session go one after the other (`createSendChain`). A retry of a `cid` that is still on its way waits for it.
- **The line of a message:** mttyd notes the words of each message with its `cid` (`createCidMatcher`). The first user line of the transcript with those words carries the `cid`, and the app replaces the bubble of that `cid`.
- **The answer:** mttyd answers `sent` (the message is in the window or a queue) or `send-failed` with the cause. The app also fails a message when the link is down or no answer comes in 20 s. A failed bubble is red with the cause, and a tap sends the same `cid` again: mttyd types a `cid` only once. The transcript line replaces the bubble.
- **The queue and the bubbles:** a queue item keeps the `cid` of its message, so the app ties a bubble to its queue item by id, never by text. A queued message of another window (no bubble here) gets its own bubble until it leaves the queue.
- **Claude Code, busy:** the text goes in at once and Claude Code queues it. mttyd lists it in `queue` (`claude: true`) until the screen shows no queued message. A tap takes it back (`claudeUnqueue`): Up moves the queued messages into the input box, Ctrl+U clears it, and the others go in again.
- **Other harnesses:** the mttyd queue (`drainQueue`) holds the text and sends it when the turn ends. A message stays in the queue file (marked `sending`) until its write is done, so a kill of mttyd does not lose it. The queue is also in `~/.config/mtty/queue.json` (`queueFileData`, `queuesFromFile`): when mttyd starts again (the app died), each chat sends its first restored message when it is idle, and a restored queue of a closed chat goes. The queue of Claude Code is not in the file: Claude Code holds it.

### The chat

`reader()` follows the transcript of the window in front. Every 200 ms, and at once on a `follow`, it sends new items as `chat`. All links that show one session share one reader (`chatfeed.js`, `chatFeedJoin`): two windows on one chat read its transcript once. A link that joins a running reader gets a replay: one reset message with all chat items since the last chat reset (only the newest live text), then the newest `usage` and `working`. One message, so the app draws the chat once: a message for each item made the rows go away and come back one by one after a switch. When more than 2000 items came after the reset, the reader reads the whole chat again for every link. The reader reads every 2 s when no link is visible. Its key for a window is the session name, the window, the start time and a spawn count (a new session and a kill add 1), so a new session never goes on with the chat of a closed one of the same name. A session that the list does not hold gets no read. The app keeps the last chat of each session (`chatCache` in `Mttyd.kt`) for a fast switch, and drops it when the session closes.
- Claude Code: the JSONL in `~/.claude*/projects/<slug>/`. Codex: the rollout JSONL. OpenCode: its 2.x database. pi: the session JSONL (in the terminal the extension `pi-bridge.ts` sends live deltas over a unix socket; chat only runs `pi --mode rpc` through `pi-rpc-bridge.mjs`, `docs/PI-RPC.md`). Hermes: `~/.hermes/state.db`. An Antigravity terminal: its transcript in the brain folder of agy (`agyTranscript`). Chat only reads the same stores (see Chat only). The parsers are in `parsers.js`.
- Item kinds: `user`, `notice`, `text`, `thinking`, `tool`, `result`, `image`, `error`.
- A transcript holds a text block only when it ends, so mttyd also reads the screen at most every 600 ms for the live reply (`liveClaude`).
- The working row of a chat is a spinner only: no word, time or token count (the running tool calls breathe). Waits that the user must see: a failed API request that goes again shows beside the spinner with its count, cause and wait (`working.detail`). A terminal gives it on the screen (`retryLine`), chat only gives it as an `api_retry` event (`retryCause`). An agent that reports no retries is only silent: a chat-only turn with no line for 20 s (`STALL_MS`), no running tool call (an ACP bridge names its running calls with `tool_started` and `tool_ended` lines, because its calls go only to the transcript) and no open question says "No answer from the service for N s" (`headlessWorking`). With no line at all since the last message of the user (`sentAt`: the agent did not take it, a dead or frozen process), the time counts from that message and the line says to close the chat and resume it from History. A terminal window shows the retry text of the agent on its own screen. The app also watches the network of the phone (`SyncNetwork.online`: a network that Android validated) and shows "No internet" in the chat.
- Busy comes from the OSC 7501 state of a host session. Without it, a spinner in the last 2.5 s counts (`steadyBusy`).
- Show Steps (`subagent`, `subagentsOf`) reads Claude Code's `subagents/`, OpenCode's child chat, Oh My Pi's `<chat>/<agent>.jsonl`, Hermes' `state.db`, agy's `brain/`, and the Codex rollout of the child thread that `spawn_agent` names (`codexSubagent`). It finds them by the conversation id of the session.
- The subagents button (under the usage ring, `SubagentsScreen` on a tap) comes from the item marks (`subagent` on a tool, `running` on a background result). The app reads the tool names only when mttyd sends no `caps` (an old mttyd).

In the app, `Mttyd.kt` turns the items into `ChatItem`s. A live reply grows at a steady pace (`smoothReveal`: `Motion.REVEAL_CPS`, faster when it is more than `Motion.REVEAL_LAG` behind), because mttyd sends the live text at most every 200 ms and a fast agent adds whole sentences in one step; new characters fade in (`fadeIn`). The final reply keeps the row key of the live bubble and finishes the reveal. A checklist (`TodoWrite`) shows as a card that stays open (`GlassPlanCard`); an ACP `plan` update is one TodoWrite call for each turn, updated in place. `GlassChat.kt` draws them; `Chat.kt` has Markdown, images and usage bars. In compact mode, 2 or more tool cards in a row show as one card; a thinking card ends the run. The steps of a subagent group the same way (`toolRuns`). The pictures of a message show in their own row under its bubble, with no bubble around them. From the tap on Send the message holds the attached images (`ChatItem.User.images`); the transcript puts the image items of a message before its line, the image of a message on its way goes in before its bubble (`withImage`), and the chat folds an image run into the message that follows it (`bubbleImages`). A picture with no words has no line: its image items replace the bubble. A transcript line that took the row key of a send-time bubble keeps that key after a reload (`userKeys`): a new key made the list fade the old row out during a scroll, and the row stayed as a ghost. The first read of a big Claude Code transcript starts 3 MB before its end and goes back further until it has 400 items (`transcript.js`, at most 48 MB): pictures make a transcript big with few messages.

### The terminal

The app sends `attach` with the size. For a host session, mttyd gives the view its own host connection: a snapshot, then live bytes. For a tmux session, it spawns `tmux attach` in a node-pty.
Output and keys travel as binary frames. `Term.kt` feeds the bytes to `TermCore`. `tmux()` sends each call for a host session to `hostTmux()`. The C host `tools/ptyhost/host.c` owns the PTYs and screens: see `docs/PTYHOST.md`.

### A usage limit

`limitOf()` marks a Claude Code window at 100 % or with the limit line. The Glass card offers the other accounts. `account` runs `switchAccount()`: `--resume` of the same chat under the other config folder.

### Usage screen

`GlassUsage.kt` shows the limits of the chat (`usageBars` in `Chat.kt`). A 5-hour or 7-day limit has a pace mark and a forecast: at the rate of the window so far, the time it runs out, when that comes before the reset (`runsOutAt`). Under the limits, the history of all chats (`usage-history`, 60 days, `usagehistory.js`): new tokens by day (last 14) and by week, the cache share, the replies by hour of the day, and the top 5 by agent, model and folder.

### Voice

Dictation has two engines behind `SpeechInput` (`Voice.kt`): `Dictation` (the speech service of the phone) and `OfflineDictation`. The offline one records 16 kHz mono audio with `AudioRecord` and sends 100 ms parts to mttyd (`voice-audio`); `mttyd/voice.js` feeds them to a streaming sherpa-onnx model and answers the words so far (`voice-text`). Read Aloud (`Speaker`, one for the app in `App.speaker`) sends `voice-say`; mttyd speaks one sentence at a time with the VITS or Piper voice of Settings, Voice, and the app plays the parts with `AudioTrack`.
Nothing ships in the APK: Settings, Voice runs `voice-install`, which puts the sherpa-onnx Node package (1.13.8, the last line with the espeak-ng frontend for Piper) and the small English model (42 MB, Hugging Face) into `~/.local/share/mtty/voice`. A voice for Read Aloud is a folder the user picks, so a voice the user trained plugs in with no code change.

### mtty-api

The CLI sends `{t:'api', cmd, text}`. mttyd gives it to the app links with a request number. The main link runs `ApiCommand.run` and answers once, then mttyd sends `api-res` to the CLI.
After 18 s with no answer (5 min for `dialog`) the CLI gets an error. A bubble link stays silent.
`mtty-api mcp` runs the same calls as an MCP server on stdio (`mttyd/mcp-phone.mjs`, 10 tools). mttyd also serves them over HTTP on its own port (`POST /mcp`, `phoneMcpHttp`): the agent gives the token in `X-Mtty-Token` and its chat in `X-Mtty-Session`. Claude Code (`tools-mcp-claude.json`, the chat as `${MTTY_SESSION}`), chat-only OpenCode (type `remote`) and the ACP agents that take HTTP servers (`mcpCapabilities.http`, `withHttpPhone`) use HTTP. So a chat needs no node process for the phone; Android allows 32 child processes in all. Chat-only Codex keeps the stdio server. The CLI also sends `from` (the agent name of the MCP `initialize`) and `session` ($MTTY_SESSION); the app makes a label of the agent and the chat title (`Mttyd.asker`). A question shows "<label> asks", and each location read posts "<label> read your location".
mttyd writes `~/.config/mtty/tools-mcp.json` (the phone server, and the browser of mtty-browser once installed) and gives it to Claude Code (`--mcp-config`, both modes), the ACP agents (`MTTY_AGY_MCP`), chat-only Codex (`-c mcp_servers.*`, `codexMcpArgs`) and chat-only OpenCode (`OPENCODE_CONFIG_CONTENT`, `opencodeMcpEnv`). pi and Oh My Pi have no MCP.

### Scheduled chats

mttyd keeps `schedules.json` and runs a due schedule every 30 s (`schedules.js`). The app sets one alarm to the next run of the list (`ScheduleAlarm.kt`): exact with the permission "Alarms and reminders" (Settings, Scheduled chats has the button), else inexact. The alarm starts `LinkService`, that starts mttyd; when the link opens the app sends `schedule-wake`, and mttyd runs what is due. There is no boot receiver (Play Protect flagged one), so after a phone restart the alarm comes back only when the app opens.

### Services and backup

`Services.kt` reads `~/.config/mtty/services.toml` and starts each entry (`docs/SERVICES.md`). Syncthing and Tailscale are app features (`Sync.kt`, `Userland.kt`). mtty sync is one too: `MttySync.kt` runs the daemon of github.com/spizganed/mtty-sync in the Linux system and `MttySyncScreen.kt` shows it (`docs/SYNC.md`).
`Backup.kt` writes one `.mttybak` file with each Linux system, the fonts and the settings: AES-256-GCM with a passphrase, or plain (`MTTYPLN1`) when the user turns the passphrase off. `BackupScreen.kt` draws the page; `BackupJob` runs the backup or restore in the app scope, so it goes on when the user leaves the page. A restore into the other app moves the link2symlink files to its folder (`Backup.moveLink`). Android backup is off (`allowBackup="false"`): the app data holds the agent logins, and Android would copy them to the cloud account.
toybox `tar` keeps no xattrs, so the export lists the fastroot owners in each system and the restore puts them back (`Owners.kt`).

### Files and Changes

- Files (`Files.kt`, `GlassStorage.kt`): mttyd lists a folder (`ls`, with size and mtime) and reads a file (`cat`, up to 1 MB). The app sorts, filters and hides dot files itself. Breadcrumbs, the recent files (a preference, the last 10) and a git mark per row (from `git-status` of the folder) need no extra message. `FilesOps.kt` writes to the app storage of the Linux system: new file, import, export, delete.
- The file viewer (`FileViewer.kt`) draws one lazy row for each line, so a 1 MB file scrolls smoothly. Find, the JSON pretty view and the word marks are pure functions in `DiffText.kt` (unit tests in `DiffTextTest.kt`). Word marks have three limits (the values follow Happy, MIT): no marks in a changed block of more than 60 lines, none for two lines that share less than 34 % of start and end, none when the marks cover more than 90 % of both lines; the diff page stops the marks after 300 ms. The Markdown view uses multiplatform-markdown-renderer (Apache-2.0) for full GFM; chat bubbles keep the own renderer of `Chat.kt`, which makes file names tappable. Code colors come from `Highlight.kt`: Highlights (SnipMeDev, Apache-2.0) for 17 languages, our own scan for JSON, YAML and TOML. The viewer scans the whole file once and cuts the spans into lines (`lineSpans`), so a block comment keeps its colour. The diff lines and the code blocks of a chat use the same colours. A tap on a line number picks a line range to copy or to put into the chat box (`LocalAskAgent`). The editor sends `save` with the mtime of the loaded file; mttyd refuses the save when an agent wrote the file since.
- Changes (`Changes.kt`, `GitClient.kt`, mttyd `git.js`): `git-status` lists the files, `git-diff` sends the parsed hunks of one file (1 MB cap; `full` gives the whole file as context), `git-apply` stages, unstages or reverts a file or one hunk. A hunk goes through `git apply` with the `@@` line the app saw, so a hunk that changed since is refused. The screen opens from the chat bar (the button shows when the repo of the chat has changes; the app asks again when a turn ends), from Files, and from the Edit and Write cards of a chat (`LocalOpenChanges`; a bubble opens the app with `EXTRA_CHANGES`).
- Why: git and the files live in the Linux system, so mttyd does the work and the app only draws. The diff of an Edit card comes from the two texts in the tool call (`DiffText.lineDiff`), so it shows even after more edits; the Changes screen shows the state on disk now.

### Updates and releases

- The version is in `VERSION` (x.y.z). Two channels, Stable and Nightly (`docs/RELEASES.md`): `app/build.gradle.kts` names a nightly build "x.y.z-nightly.YYYYMMDD" (`-PmttyNightly`) and gives every build a version code that always rises: (x * 10000 + y * 100 + z) * 10000 + n, n = 9999 for stable, else the days since 2026-01-01.
- `scripts/release.sh` builds the release APK and makes the GitHub release `v<x.y.z>` in `spizganed/mtty`, with the APK and the section of that version in `CHANGELOG.md` as the notes. It makes a draft unless it gets `--publish`. `scripts/nightly.sh` makes the pre-release `v<x.y.z>-nightly.<YYYYMMDD>` and keeps the newest 5. Both build on the phone with the release key, so no key goes to CI.
- `AppUpdate.kt` reads the release list of GitHub. Stable counts the releases `v<x.y.z>`; Nightly also counts the pre-releases of nightlies, and takes the highest version code (`AppUpdate.versionCode`). Only a code higher than the installed one is offered: Android refuses a downgrade. At app start (release build only, at most every 6 h, switch in About) it offers a newer release once in a dialog. About, Check Now asks at any time. A 404 (no public repo yet) counts as no release.
- Download goes to `cache/share` (the FileProvider path of `mtty-api share`), and the Android installer installs it over the app. Same key, so the data stays.

## Claude Code in detail

**Use what the harness already has.** mttyd does not copy Claude Code features.
- History: `chatHistory()` reads the chat files and shows the title that Claude Code stores (`agentName`, `customTitle`, `aiTitle`), in the order of its `/resume`. A new window reads only the head of a big chat file (4 MB).
- Chats of Cursor, Grok and DeepSeek Harness from outside mtty: these agents keep no store that mttyd reads, so mttyd asks each for its sessions (ACP `session/list`) in the background when History opens, at most every 10 minutes (`refreshAcpLists`, kept in `acp-sessions.json`). A session with a bridge transcript shows from the transcript; the others show with the title of the agent (`acpListedChats`). A resume loads them with `session/load`. An ACP agent that names the chat itself (`session_info_update`, Antigravity) gets that title: the bridge writes it as an `aiTitle` line into the transcript.
- Titles of other agents: Codex, pi, Oh My Pi, Cursor, DeepSeek and local models write none. `queueTitles` asks Haiku through a signed-in Claude Code (`claude -p`, no tools, no saved session) for a short title of a chat with a long first message (`titles.js`), one call at a time, and keeps it with the other titles.
- The title of a live chat: the window title when the agent sets one (a Claude Code terminal). Else `liveTitle` reads the agent's own title every 5 s, because each agent names a chat only after its first messages: the Claude Code transcript (`claudeTitle`), the transcript of an ACP bridge (the `session_info_update` title), the OpenCode and Hermes databases. An agent with no own title gets a made title from the first message of a new chat (`firstMessages`, `queueTitles`); a short first message is the title.
- Slash commands: `commands()` takes the names from the first message of `claude -p --output-format stream-json` (`probeClaudeCommands`, cached 12 h in `claude-commands.json`) for each config folder and project.

**Approvals by hook.** mttyd writes a `PermissionRequest` hook into `claude-settings.json`.
- `mttyd/hook.mjs` writes the request to `<status file>.perm.<id>.json` and waits for `.answer`. `pendingPermission()` turns it into the card of the app. `answer()` writes the answer, and Claude Code closes its own dialog.
- The hooks `PostToolUse`, `PostToolUseFailure`, `UserPromptSubmit` and `Stop` release a request that the user answered in the terminal. A dead hook process or a vanished dialog also ends a request.
- `AskUserQuestion` uses the same request: the app shows a form, and `answer` sends `answers`, which the hook returns as `updatedInput`.
- The plan card (`ExitPlanMode`) and the sign-in screens come from `parsePrompt()`.
- The status line JSON gives the prompt cache time (`prompt_cache.expires_at`) to the Usage screen.

**A dialog with no card.** `sessions()` adds `waiting` for a Claude Code window that has no prompt card and no sign-in. The `Notification` hook (`<status file>.notify`) or a dialog footer in the last 3 screen lines (`WAIT_FOOT` in `livestate.js`) sets it.
The Glass chat shows "This Needs the Terminal" over the chat box (`GlassChat`), with "Open the Terminal" and "Save Report". `report` writes screen, hook log and version to `~/.local/share/mtty/reports`.
`docs/CLAUDE-FEATURES.md` lists what is native. The tests use `mttyd/fixtures/claude` (recorded screens and hook payloads).

## Chat only (headless)

No terminal screen, only a chat. Each agent has a bridge, and all bridges write the same stream, so the chat code is shared.

**One store per agent (D1).** Both modes read the chat from the store of the agent: the Claude Code transcript, the Codex rollout, the OpenCode database, `~/.hermes/state.db`, the pi session file (its name is the conversation id). The reader (`check`) keys on the window and reads by the conversation id.
- A switch (`interface`, `switchInterface`) is one function for all agents: stop the window (`respawn-window -k`), start the other mode with `resume` = the conversation id (`chatIds`). The chat stays, and nothing comes twice. Claude Code, Codex, OpenCode, Hermes, pi, Oh My Pi and Antigravity switch both ways.
- The bridges of these agents write only notes to `~/.local/share/mtty/<agent>-chat/<id>.jsonl`: the replies to their own slash commands, and alias lines (the text of a personal skill, and the `/name args` that the chat shows). `readNotes` merges them by time (`mergeByTime`).
- The stream gives the live state: busy, live text, permission requests, usage.
- The ACP agents with no store that mttyd reads (Cursor, DeepSeek) keep the bridge transcript. A resume with no transcript writes the `session/load` replay into it (`replayLines`).
- Antigravity: chat only keeps the bridge transcript too. Its terminal reads the transcript of agy, and the conversation id is the same in both modes. A switch from the terminal replays the conversation into the bridge transcript (`MTTY_AGY_REPLAY`).
- A terminal claims the first chat of its folder that began after the window (`startOf`) and no other window follows; an unknown start claims none. Hermes follows `/new` (`hermesFollow`).

**Claude Code.** `new` with `headless: true` starts `claude -p --input-format stream-json --output-format stream-json --include-partial-messages --permission-prompt-tool stdio` in a window with no screen.
- The shell makes a pipe `<status file>.in` (opened with `<>`, so Claude Code starts with the chat, not at the first message) and redirects stdout to `<status file>.stream`. A new run first keeps the end of the old stream and the old stderr as `.stream.prev` and `.err.prev` (`keepPrev`), so a hang can be traced after a restart of the chat. The marker `<status file>.headless` names such a window. mttyd writes the pipe write-only (`fifo.js`): with no reader the open fails, so a message never goes into a pipe that nothing reads; a new FIFO of a restarted window opens again (inode check); a reader that went away says the agent is gone. The write does not block mttyd and keeps the writes of one run in order. A message with pictures is larger than the pipe buffer (64 KiB), and Claude Code reads its input only after its start: the write continues while the agent reads and fails only after 30 s with no progress. A message is busy only after a good write, and a scheduled or first message waits until the window made its new pipe (`readySoon`, `pipeFresh`).
- `headlessFor()` keeps the state of each run for all clients (`headless.js`): busy, the model and the `can_use_tool` requests.
- mttyd writes the pipe (`headlessWrite`): user messages (images as content blocks), `interrupt`, `set_model`, `set_permission_mode` and the answers to `can_use_tool`. `pendingPermission()` gives the same card as the hook path.
- The chat is the transcript file, which mttyd follows. The stream adds the text that grows now: live text grows one item, and the assistant line replaces it.
- Live plan limits (`planusage.js`, `planPoll`): while a client is connected, mttyd reads the OAuth token of each signed-in account (user allowed it) and calls `/api/oauth/usage` every 30 s (slower after a 401 or a 429) and on `usage-refresh`. The answer goes to `limits.json` and bumps `planVersion`; each reader sends its usage again, and the newest sample wins by its own time. A status line dates from its last request (`statusSampleAt`), not the file time. The token is never logged, stored or sent. A 401 makes the data stale.
- The usage pill shows the model, the context of the last request and the plan limits (`rate_limit_event`). `limits.json` keeps the last limits of each account, `context-windows.json` the context window of each model. Model windows (Fable) come from a `claude -p` `get_usage` (`probeClaudeUsage`, 5 min).
- `local-commands.js` answers the slash commands that `claude -p` refuses.

**Codex.** `codex-bridge.mjs` runs `codex app-server` (JSON-RPC on stdio) and turns the events into the `claude -p` stream. app-server writes the same rollout as the terminal. `slash` control requests carry `/model`, `/compact` and `/review`.

**OpenCode.** `opencode-bridge.mjs` starts `opencode serve` on a free port (basic auth, random password), follows `GET /api/event` (SSE) and sends `POST /api/session/<id>/prompt`.
- Events become the `claude -p` stream. `opencode serve` writes the same database as the terminal. A reply that still grows comes from the stream (`opencodeItems` with `done`).
- `form.created` becomes the `AskUserQuestion` card (reply: `.../form/<id>/reply`). `permission.asked` becomes a `can_use_tool` card (`once`, `always`, `reject`). Stop is `POST .../interrupt`.
- The model is set with `POST .../model` (`provider/model`, a variant for the effort). `/new`, `/model`, `/compact`, `/status` and `/help` run in the bridge.
- The bridge reads the account keys (`~/.config/mtty/opencode.env`) at start.

**ACP agents.** `acp-bridge.mjs` runs `agy acp`, `hermes acp`, `cursor-agent acp`, `grok agent stdio` or `dsh --profile acp` (`ACP_CHAT`). A permission request becomes a `can_use_tool` card. Client terminals (`terminal/*`, offered in `initialize`): the bridge runs the command in the folder of the chat and keeps the newest output up to `outputByteLimit`. It sends the output live as `tool_progress` to the tool card of the call (named by the terminal content, else the open command call with the same command: Grok names none), and mttyd turns it into a running result item. Grok uses them; Antigravity and Cursor run their own commands. MCP servers: each `session/new` and `session/load` gets the servers of `MTTY_AGY_MCP` (the browser of `mtty-browser` once installed, `browser-mcp.json`, the same file as `--mcp-config` of Claude Code), as stdio servers with the full path of the command (`acpMcpServers`). More folders: `/add-dir <path>` (agents with `sessionCapabilities.additionalDirectories`: Antigravity, Grok) adds the folder to `additionalDirectories` of `session/new`, `session/load` and `session/resume`. ACP sets them only there, so a chat with a turn loads its session again; a new chat starts a new session. The list lives in the bridge: it is empty after a restart. An error of an ACP request shows its `data` too (`acpErrorText`): Hermes answers a bare "Internal error" and gives the cause (a lost turn, with the `/discard` command that frees the session) only in `data.details`. A tool call that only enters or leaves plan mode (Grok) gets no card (`isPlanToggle`): the mode pill shows the mode. Sign-in: when `session/new` or `session/load` fails as not signed in (code -32000, or an auth message), the bridge tries the `authMethods` of `initialize` in order (not `terminal` or `env_var` ones) with `authenticate`. The agent runs with `BROWSER` and `xdg-open` set to a script that saves the link; the chat shows the link as live text, and the session starts when a method succeeds. Else the chat shows the Sign In button of the app (`AgentSignIn`). Hermes: the bridge gets `MTTY_AGY_NOTES_ONLY=1`; a terminal resumes with `hermes chat -r`, and a new terminal gets `-m` and `--provider`.

**Slash hints.** The init message of each bridge carries the skills that the agent lists (`skills/list`, `GET /api/skill`, `GET /api/command`) and the personal skills of Claude Code (`mttyd/skills.mjs`), which these agents do not load. `streamParser` keeps them in `state.commands`, and `commands()` adds them. A `/name args` of a personal skill goes to the agent as the skill text. The chat keeps the `/name args`.

**Agent notes.** At each session start `notes.js` builds notes from facts (distro, engine, tools, modules). Each agent gets them in the file it reads. The notes are a short index; the details are guides that the agent reads on demand (`mtty-help`, `mttyd/help/`). Why: a fresh agent does not know mtty, but every fact in the prompt costs tokens in each turn and buries the important ones.

**The feature table.** `mttyd/agents.js` lists what each agent can do (terminal, chat, switch, attach, stop, model, effort, subagents, history, resume, slash). `server.js` dispatches on it (`adapterOf`), and the app gets the `caps` booleans.

## Instances and outside chats

Each agent window is its own instance. Nothing of one window reaches another.
- **State.** Per-session state lives in `sessionStores` maps. `forgetSession` clears them at a kill and at a new session of that name; `freshStatus` clears the status files and the pi maps of the window. The reader state (`tail`, `hmId`, `statusMtime`, `sentUsage`) belongs to one link. Usage and limits are keyed by the account (`seenLimits`, `limits.json`).
- **Env.** mttyd drops the per-window variables (`STRIP_ENV`) from its own env. The Bash tool of Claude Code loses `MTTY_STATUS`, `MTTY_PI_SOCK` and `CLAUDE_CODE_ENTRYPOINT` (a SessionStart hook writes `unset` to `$CLAUDE_ENV_FILE`). `pi-bridge.ts` removes them from pi's env. `MTTY_SESSION` stays (scripts reach their own session).
  No full allow-list: fastroot needs `FR_*` and the Android variables from the app.
- **Outside chats.** `external.js` finds a chat that another process runs: the Claude Code process files (`<config>/sessions/<pid>.json`, checked against `/proc/<pid>/stat`) and ids on command lines. A process under a window root with no agent between is mtty's own. Such a chat is "active"; its window follows the store read only and refuses a second writer until the process ends (`docs/PROTOCOL.md`, `external`).
- **Resume.** A resume with no model and effort gets them from the agent's own store (`stores.js`).

## The app UI

**Glass** is the only look (`docs/APPLE-HIG.md`).
- `GlassShell` is the home: five pages in a pager (Chats, History, Storage, Tools, Settings) under a floating tab bar. A chat opens as a push (`GlassMotion.push`).
- All chats share one `GlassChat`: a switch to another chat slides only the list (`GlassChatRows`). Compose content capture is off (`App`).
- The open tab and chat live in `MainActivity`: they stay under a shared screen.
- `MeowTheme` wraps every screen in `GlassTheme` (Glass palette, type, shapes). `ScreenFrame`: a large title, no back arrow. Pages use `GlassKit.kt`.
- Errors: `Crashes.kt` writes a report for each uncaught exception to `files/crashes/`; `CrashDialog` shows the newest one once at the next start. `Event.Failed` shows over the chat box of an open chat (`SessionEvents`), else on the main screen (`errorScreens` counts the open chats). `Mttyd.send` fails an action with no link, except state requests (kept for the link) and view signals (`QUIET`). Links and Android Settings pages open through `Links.kt` (`openLink`, `openSystemPage`); `MeowTheme` provides it as `LocalUriHandler`, so a missing app gives a message, not a crash.
- A shell and the terminal of a chat open the terminal screen (`Screen.Main`: `SessionColumnContent`, `SessionPane`), with the top bar `GlassTerminalBar`. Chat and terminal share one top bar of one row (`GlassSessionTop`): a switch changes only the content and the bottom. At its start, the sessions button opens `SessionsDrawer`: a floating glass panel with the open sessions (a tap shows one; the close button of a row closes its session on the second tap), a New Chat button, and rows for New Shell and the home pages (All Chats, History, Storage, Tools, Settings). The actions come from `SessionNav` (`LocalSessionNav`, given by `MainActivity`); a bubble has no sessions button. At its end: in a bubble the cat button (open the app), then the usage ring, then the More button (`GlassMoreButton`), a menu with Changes (with the count of changed files) and Open the Terminal in a chat, and Show Chat, Continue in Chat or Open in the Terminal in the terminal bar. A swipe on the title pill goes to the next or the previous session. The pill shows the folder (`folderName`), and under it the agent mark and the title of the chat ("New chat" until the chat has one: `chatSubtitle`). The model and the effort sit in a glass pill over the message box, with the shells pill on its right: a tap opens a short sheet with only the Model and Effort rows, all closed (`GlassModels` `focus` "model"). The running subagents show as a glass button with the subagent icon under the usage ring (a count badge when more than one runs); a tap opens `SubagentsScreen`. A reply that starts with `[react: X]` puts X on the user message it answers, or on the system line it answers (a background task that ended) (`splitReaction`); image lines of a reply show in their own row between the text bubbles (`replyParts`).
  It shows a terminal only; with no session, Show chat or chat only, Glass shows. A chat-only chat opens it after mttyd moves it (`terminalFor`).
- A bubble shows `GlassChat`; Open the Terminal in its More menu shows the terminal screen. Bubble and app share `SessionScreen.kt`.
- Each bubble activity counts on its link (`App.bubbleLink`). A bubble opens no other bubbles. Its Glass chat attaches the terminal only when it shows.
- Always-on ADB (`AdbSetup.kt`, Settings page `Adb`; Tools opens it after the first agentADB install): the app finds the pairing and connect ports of Wireless debugging by mDNS (`NsdManager`), asks for the pairing code in a notification reply (the Settings screen with the code stays open, `Notify.ACTION_ADB_CODE`), then runs `adb pair`, `adb connect`, `adb tcpip 5555` and `adb connect localhost:5555` in the Linux system. Port 5555 needs no Wi-Fi and lasts until a restart; then `adb-ready` of agentADB reconnects when Wireless debugging is on.
- The buttons come from the session `caps` (`canOpenTerminal`, `canSwitchToChat`): the terminal item of a chat-only window, and the way back to chat only from a terminal.
- Two ways, one setting (Settings, Appearance, "Chat View of Terminals (Old Way)", `LaunchPrefs.terminalView`, off by default):
  - Off: New chat and a resume start chat only (`startsChatOnly`). A terminal window shows only its terminal (`terminalShown`): its row, drawer row and bubble open the terminal, "Continue in Chat" in the More menu of the terminal bar switches the session to chat only, and Back goes to the Chats list. Robust; a switch restarts the agent.
  - On: a new chat of an agent whose terminal mttyd reads (caps `terminalChat`: Claude Code, Codex, OpenCode, pi, Hermes, Antigravity) starts in a terminal window, and the app shows its chat view (the readers of The chat). "Show Chat" and "Open the Terminal" (More menu) change the view at once; "Continue in chat only" is in the session menu. Cursor, Grok and DeepSeek have no terminal reader: they start chat only in both ways.
  - mttyd reads terminal windows in both ways; the setting lives only in the app.

## Why it is built this way

- **No root, no kernel module.** fastroot runs a normal Linux system as an app. The app has no Termux code.
- **fastroot is the only engine.** proot stops at each system call with ptrace, which is slow on many files. fastroot patches the call sites instead (15 to 90 times faster on file work).
  Every system of the app is glibc, which fastroot needs. Extra binds go in `FR_BINDS`. If mttyd dies at start, the app shows the error and `files/logs/mttyd.log`.
- **mttyd inside the Linux system.** The agents and their files are there, so one small server reads them in place and the app only draws. A second client (`pt`) uses the same protocol.
- **A PTY host for every session.** It lives on when the app closes or mttyd restarts (`docs/PTYHOST.md`).
- **Chat only is the default.** A chat with no terminal screen is faster and clearer on a phone, and approvals, questions, Stop and usage come from the protocol of the agent. Cost: on a Claude plan, Anthropic counts `claude -p` faster against the 5-hour limit than the terminal program. The Settings switch says so. A chat-only run sets `CLAUDE_CODE_ENTRYPOINT=mtty`, so it names the client.
- **Transcript plus screen.** The transcript gives the chat items; the screen gives the spinner, prompts and login cards.
- **The harness is not changed.** mttyd types into the real CLI. A new Claude Code or Codex needs only a parser fix (`docs/HARNESSES.md`).
- **The mttyd overlay.** To test a change with no APK build, edit `~/.config/mtty/mttyd`, then stop node. The app restarts it within 10 s.
- **Two apps side by side.** The Dev app (`com.spizganed.mtty.dev`) is for tests. The release app (`com.spizganed.mtty`) is for real work and runs Syncthing. Each has its own Linux system and port.

### Agent sign-in

Every agent signs in through one sheet (`SignInSheet.kt`), the same for every agent: Codex, Grok, Cursor, Antigravity, Hermes, Oh My Pi, pi, each Claude Code account, and each OpenCode service. mttyd runs the login command (`loginCommand` in `server.js`: `AGENT_LOGIN`, `claude auth login` with the `CLAUDE_CONFIG_DIR` of the account, or `opencode auth login|logout <service>`) in the hidden tmux session `_login` (110 x 70, so a long list shows whole).
- The window sets `BROWSER` to `~/.config/mtty/save-login-url.sh`: a CLI that opens a browser saves its link to `~/.config/mtty/login-url`, and mttyd prefers that link. It is whole (Claude Code cuts the link on its screen short), and it often has a localhost callback: the browser on the phone reaches that port, so the sign-in ends with no code to paste.
- `loginScreenState` (`parsers.js`) reads the screen: a list (the box of Oh My Pi, the radio rows of Hermes, the clack prompts of OpenCode, the arrow rows of pi), a text or key prompt, a link (also inside a box, and joined when a screen app breaks it into lines) with a device code, a request for a code from the page (`input`), and the end, the line `[exit <code>]` or a "logged in" message.
- Line prompts (`typedPrompt`: the wizard of Hermes asks with plain `input()` lines). The last line ends in ":". Keys in brackets (`[K]eep / [R]eplace / [C]lear`, `[Y/n]`) or numbered rows over `Choice [1/2/3]:` are a list with `keys`: a pick types the key and Enter. Any other prompt is a text: `secret` for a key or token, `optional` when it shows a default in brackets (an empty Send keeps it). A list, a key or a default prompt beats a link above it ("Get a key at https://...", "Base URL [https://...]:"); a plain answer keeps the link (the code of a page).
- The end of Hermes: "Default model set to: M (via P)" becomes the done text "Hermes uses M through P", which the Done step shows (the sheet then stays 3.5 s). An exit 0 after "Cancelled.", "No change." or "API key cleared." is an error, not a sign-in. A Hermes radio list whose rows reach the end of the 70-row window scrolls (a model list of OpenRouter): `wholeList` walks it, and each move waits up to 1.5 s for the slow redraw.
- A list that scrolls (the box of Oh My Pi, a pi list with a row count, a Hermes list that fills the window) shows only some rows: mttyd walks it once with Down, reads every row, and goes back up to the row it started on (`wholeList`). Only one walk runs at a time; other reads answer `wait`.
- Screen apps: Hermes runs `hermes model` (its wizard picks the provider and runs its login). pi and Oh My Pi run their screen, and mttyd types `/login` once the prompt is there (`LOGIN_TYPE`), then presses Enter again while no list opened (a completion popup can take the first Enter); back at the prompt after a link means done. Antigravity runs agy, and mttyd presses Enter on the folder trust question and on "Google OAuth"; its normal prompt means signed in.
- The app asks for the step each second (`agent-login-state`) and shows it in the sign-in sheet (`AgentSignInSheet`, `signInStepOf`): a list (a tap sends `agent-login-choose`, arrow keys and Enter), a field for a key or answer (`agent-login-text`), the device code in large letters (a tap copies it), one button "Open Sign-In Page" (it copies the code first), a wait line, Done (the sheet closes by itself after 1 s, or 3.5 s when it names what the agent uses now) or an error with Try Again. The sheet is as tall as its content, in its own dialog window, so it shows over any page and moves up with the keyboard.
- Where it shows: the page of each agent in Settings (an Account group with Sign In, or Add an API Key), the Claude Code accounts page (each account), the OpenCode accounts page (each service, sign in and sign out, with Get a Key), and the chat: a failed turn "<agent> is not signed in. Tap Sign In." (`acp-bridge.mjs`, `codex-bridge.mjs`, `signInError` in `pi-rpc-bridge.mjs`) gets a Sign In button that opens the sheet. The `login` of a session (the Claude Code login screen of a terminal window, or an ACP agent that signs in over ACP) opens the sheet by itself (`ChatSignInSheet`).
- An agent with no sign-in (`AGENT_KEYS` in `server.js`: DeepSeek Harness) gets the key step: the key goes to mttyd (`agent-key`), which writes it to the env file of the agent (`~/.dsh/.env`, mode 600).
- A window whose name starts with `_` is never a session (`sessionsNow`), and a new session name has no leading `_`.

Why: the user stays in the app, with no terminal. The CLIs differ, so mttyd reads only what they print or pass to a browser, and drives their own screens instead of a copy of each login.
