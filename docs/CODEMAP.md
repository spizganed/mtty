# Code map

Where things are in the big files. `ARCHITECTURE.md` says how the parts connect and why. Find a symbol with `rg -n "fun Name"` (app) or `rg -n "function name"` (mttyd). Update this file when a file is added, removed or split.

## Where to change what

- **A chat row** (message, tool capsule, table, image): `GlassChatRows.kt` (`GlassChatRows`, `GlassChatItem`), `GlassToolCards.kt` (`GlassToolCapsule`, `GlassToolRun`); Markdown and images in `Chat.kt` (`Markdown`, `ImageViewer`).
- **Prompt card, waiting card, background shells, voice**: `GlassSheets.kt` (`PermissionCard`, `promptLayout`), `GlassToolCards.kt` (`GlassShells`, `backgroundTasks`; their timers in `TaskClock.kt`), `GlassComposer.kt` (the mic); the voice settings page is in `Screens.kt`.
- **Usage screen**: `GlassUsage.kt` (also `usageIcon`); `Chat.kt` has `usageBars` (with the pace of a limit) and `UsageScreen` (the window of the terminal bar). Order: `UsageOrder`.
- **Usage that mttyd sends**: `server.js`, `reader` (Claude status line), `codexUsage`, `piUsage`; pure parts in `usage.js`.
- **Key tray**: `MainActivity.kt`, `KeysRow`, `KeysTray`. **Session top bar** (chat and terminal) and **the menu drawer**: `GlassTerminal.kt`, `GlassSessionTop`, `SessionsDrawer` (`activeOrder`, `drawerRecent`, `DrawerFoot`), `GlassMoreButton`; the terminal bar is `GlassTerminalBar`, the chat items are in `GlassChatRows.kt`.
- **The terminal of one session**: `Session.kt`, `SessionPane`; `SessionScreen.kt`, `SessionColumnContent`. The slide between two terminal tabs: `TermSwitchSlide`; `MainActivity.kt` starts it in `onTab`.
- **New chat screen**: `GlassNewChat.kt` (`AgentChoice`; the home screen with the greeting and the message box, `HomePill`; All Options is the full form); rules (effort, model source) with tests in `NewSessionRules.kt`.
- **Settings pages**: `Screens.kt`, `SettingsPage` (the list), `SettingsScreen`, one `...Settings` function for each page.
- **Chat options sheet** (head with usage tiles, open chats, account, mode, chat actions) and **model sheet** (model and effort; the glass model pill over the message box opens it): `GlassSheets.kt` (`ChatSheetHead`, `GlassModels`). **Login card, launch prefs**: `Picker.kt`. **Smaller attached pictures**: `AttachImage.kt`. **Background tasks sheet**: `GlassToolCards.kt` (`GlassShells`, `shellParts`), `GlassChatRows.kt` (`GlassTaskNotice`). **Quick reactions and reply images**: `splitReaction`, `replyParts` in `Chat.kt`.
- **A new message between mttyd and the app**: `server.js`, the `handlers` object in `serve` (app to mttyd), the `send({ t: ... })` calls (mttyd to app) and the `when` in `Mttyd.kt`. Document it in `PROTOCOL.md`, `PROTOCOL-SETTINGS.md` or `PROTOCOL-CHAT.md`.
- **Motion and timing**: `MainActivity.kt`, `object Motion`. Colors, sizes and type: `Theme.kt`.

## App (`app/src/main/kotlin/com/spizganed/mtty/`)

Root package (`com.spizganed.mtty`) holds the Android entrypoints; the rest lives in 9 subpackages (`ui/glass`, `ui/viewer`, `ui/desktop`, `ui/settings`, `daemon`, `userland`, `backup`, `sync`, `platform`).

- **Root entrypoints**:
  - `App.kt`, `LinkService.kt`, `BubbleActivity.kt`, `NotifyReceiver.kt`: process owner, foreground service, bubble, alert buttons. `LinkService.kt` checks every 30 min if the nightly small backup is due.
  - `MainActivity.kt`: `Main` (holds all screens; `Screen.Main` is the terminal screen), `Motion`, keys.
  - `MttyDocumentsProvider.kt`: the files of the app in the system Files app, and `openSystemFiles`.
  - `ScheduleAlarm.kt`: the alarm that starts the app for a scheduled chat.
  - `ScriptsWidget.kt`, `ServicesWidget.kt`: home screen widgets (`~/.shortcuts`, `services.toml`).
  - `AppUpdate.kt`: the updater (GitHub releases).
- **`ui/glass/`** (Glass is the only style; `MeowTheme` wraps every screen in `GlassTheme`):
  - Chat split (`GlassChat` family): `GlassChat.kt` (chat shell, top pills, task clock), `GlassChatRows.kt` (`GlassChatRows`, `GlassChatItem`, `GlassTaskNotice`, reaction and image rows), `GlassComposer.kt` (`GlassComposer`, attachments, voice controls), `GlassToolCards.kt` (`GlassToolCapsule`, `GlassToolRun`, `GlassPlanCard`, `GlassShells`, `backgroundTasks`, `shellParts`), `GlassSheets.kt` (`LimitCard`, `PermissionCard`, `ChatSheetHead`, `GlassModels`).
  - `Chat.kt`: shared chat parts (Markdown, images, file links, usage bars). `ChatMerge.kt`: decode of chat items (`chatEntries`) and merge into the list (`ChatMerger`).
  - `Glass.kt` (tokens, `glass()`, `GLASS_TABS`, `GlassShell`, `GlassFailedRun`), `GlassNav.kt` (home places and back stack), `GlassSheet.kt`, `GlassKit.kt` (page kit; `GlassInfoRow`, `GlassPill`, `RowAction`, `GlassSkeletonRows`: the shared row of Tools, Storage and Servers).
  - `GlassChats.kt` (`GlassChatList`: the Chats page, `SessionRow`, `ChatPreview`, `ContinueIn`), `Pins.kt` (pinned chats, New Chat presets), `GlassNewChat.kt` (`FolderRow`, `AgentChoice`, `HomePill`, `sortByLastChat`), `NewSessionRules.kt`, `GlassHistory.kt` (earlier chats by day, folder chips, search), `GlassTools.kt` (agents and modules; links to Servers and Scheduled Chats), `GlassUsage.kt`, `GlassTerminal.kt` (`GlassSessionTop`, `GlassTerminalBar`, `SessionsDrawer`; the title opens `SessionMenu` in `MainActivity.kt`).
  - `SessionScreen.kt` (shared app/bubble session screen), `Term.kt`, `TermSlider.kt`, `TermFind.kt`, `LogTerminal.kt` (read-only job output terminal), `Keys.kt` (the keys row).
  - `Theme.kt`, `Fonts.kt`, `Brands.kt` (brand marks in `assets/brands.json`, `projectBitmap` for bubbles), `WorkingMark.kt` (`ShimmerText`), `VoiceMode.kt` (voice mode screen), `Unread.kt` (in-memory unread replies), `Gestures.kt` (`drawerSwipe`), `Picker.kt`, `AttachImage.kt`, `SignInSheet.kt`, `Subagent.kt` (`SubagentsDialog`, `SubagentScreen`), `TaskClock.kt`. The app icon comes from `art/icon.py`.
- **`ui/viewer/`**:
  - `FileViewer.kt`: the file viewer (pinch zoom, fast scroll thumb, find, line ranges) and the small editor.
  - `DiffText.kt`: word marks, line diff, find, JSON pretty (pure, unit tested). `Highlight.kt`: code colors (`lineSpans`). `ViewerClient.kt`: `cat` and `save` answers.
- **`ui/desktop/`**:
  - `Desktop.kt`, `DesktopFb.kt`, `DesktopGl.kt`, `DesktopAudio.kt`: the desktop (`docs/DESKTOP.md`). `XBuffer.kt`: terminal/X buffer.
- **`ui/settings/`**:
  - `Screens.kt`: screens above Main (`Screen` enum, `ScreenFrame`, `SettingsScreen`, `AboutScreen`, voice and settings pages).
  - `Agents.kt` (install and remove agents), `Accounts.kt` (GitHub and GitLab), `ClaudeAccounts.kt` (Claude Code accounts), `OpenCodeAuth.kt` (OpenCode accounts), `Appearance.kt`, `Guides.kt`, `Skills.kt` (Skills row, list and page of an agent), `McpSettings.kt` (MCP and agent settings pages), `Schedules.kt` (Settings, Scheduled chats), `UsageAll.kt` (`UsageAllPage`), `AdbSetup.kt` (always-on ADB).
  - `Services.kt`, `ServicesScreen.kt`, `LocalServers.kt` (Servers button and dialog of the chat).
  - `BackupScreen.kt`, `MttySyncScreen.kt` (`docs/SYNC.md`), `LogsScreen.kt` (logs viewer and Share Logs), `Setup.kt` (first setup).
  - `StoragePage.kt` (entries that open the system Files app, then Space), `Storage.kt` (`StorageSpace`: free space, Clean Up with Clean All, Auto Clean, folders).
- **`daemon/`**:
  - `Mttyd.kt`: the WebSocket client, shared protocol data classes and state flows.
  - Feature clients (`Mttyd.handle` offers messages to each): `StorageClient.kt`, `OpenCodeAuthClient.kt`, `AgentSetupClient.kt`, `AccountSetupClient.kt`, `PiClient.kt`.
  - `Session.kt`, `History.kt`, `ModelName.kt`, `Handoff.kt` (first message of a chat moved to another agent), `ApiCommand.kt` (`mtty-api`), `RunCommand.kt` (`mtty-run`).
- **`userland/`**:
  - `Userland.kt`: facade, install state, command runner and `/proc` binds (`fakeProc`).
  - `DistroInstaller.kt`: download, verify and unpack Linux distros.
  - `DaemonProcess.kt`: `mttyd` start, stop, `selfTest` and `phantomKill`.
  - `DesktopHost.kt`: desktop install, X/Xvfb start and stop.
  - `TailscaleHost.kt`: Tailscale install, daemon and `status`.
  - `Distros.kt`, `TarExtract.kt`, `Pgp.kt`, `Migration.kt` (renames earlier app folders once), `Tunnel.kt`.
- **`backup/`**:
  - `Backup.kt`, `CloudBackup.kt`, `SmallBackup.kt`.
- **`sync/`**:
  - `MttySync.kt`, `SerialQueue.kt`, `SyncNetwork.kt` (sync on Wi-Fi only).
- **`platform/`**:
  - `ChildLimit.kt` (phantom process killer), `Crashes.kt`, `FrameRate.kt`, `Links.kt` (`openLink`, `openSystemPage`), `Logs.kt` (writes and rotates `files/logs/*.log`), `LowMemory.kt`, `Owners.kt` (fastroot file owners), `Perf.kt` (redraw counts in Dev build), `Voice.kt` (`Dictation` and `Speaker`).

## mttyd (`mttyd/`)

- `server.js` is one file, in this order: set-up (`harnessCommand`, `ensure...`); tmux and screen; chat-only sessions (`headlessFor`, `headlessWrite`); sessions and the queue (`newSession`, `send`, `drainQueue`); chat from transcripts (`chatHistory`, `chatItems`, `piItems`); accounts and models; installs; `reader` (one for each chat-only session that a link shows, shared by `chatFeedJoin` through `chatfeed.js`); commands and answers (`commands`, `answer`, `setMode`, `rememberLimits`); projects; `paneScreen`; `serve` (WebSocket server, `handlers`, the two tick timers of a connection). Agent adapters: `ADAPTERS`, `adapterOf`.
- Pure modules, each with a `*.test.js`: `text.js` (small text and shell-word helpers), `notices.js` (queued prompts, task notifications, limit regexes), `agy.js` (Antigravity transcripts and `/usage` JSON), `models.js` (agent model table and label parsers), `codex-store.js` (Codex rollout JSONL reader and usage), `opencode-store.js` (OpenCode SQLite/export chat reader), `subagent-stats.js` (Claude Code subagent stats), `harness.js`, `usage.js`, `tools.js` (tool names per agent), `attachments.js`, `storage.js` (sizes, caches, deletes, projects, safe cleans), `storageinfo.js` (git summary, old paths, version compare), `transcript.js` (`createTail`: reads backwards up to 400 items), `stores.js` (last model and effort of a chat), `search.js` (History text search), `titles.js` (made chat titles), `usagehistory.js` (tokens by day and agent), `schedules.js` (scheduled chats), `openpath.js` (the file a reply names), `fifo.js` (chat-only input FIFO), `voice.js` (offline speech with sherpa-onnx and Doosha), `projecticon.js` (project icon file), `chatsize.js` (saved chat token estimate), `external.js` (outside chats), `notes.js` (agent notes), `planusage.js` (Claude plan usage poll), `tmpclean.js` (`/tmp` clean and leftovers), `procs.js` (process rules and fake `/proc` files), `mtty-systemctl.mjs` (`systemctl` and `journalctl` shim), `run-tests.mjs` (test runner with isolated `TMPDIR`), `chatfeed.js` (shared chat feed and replay), `sessionstate.js` (per-session Maps cleared by `forget(session)`).
- `protocol.test.js` keeps `server.js`, `Mttyd.kt` and the protocol docs from drifting.
- Bridges: `headless.js` (`claude -p` stream parser), `acp-bridge.mjs` (all ACP agents from `ACP_AGENTS` in `agents.js`, with `agy-subagents.js`), `pi-rpc-bridge.mjs` (chat-only pi and Oh My Pi), `delegates.js` (cross-harness delegated subagents over structured protocols in process groups).
- `local-commands.js`, `skills.mjs`, `permission.js`, `hook.mjs`: slash commands, skill hints, permission card builder, hook bridge. `mcp.mjs`: user MCP servers per agent. `agent-config.mjs`: safe CLI settings per agent. `hook.mjs` has a C twin, `tools/mtty-hook/mtty-hook.c` (built to `mttyd/prebuilt/mtty-hook` by `tools/mtty-hook/build.sh`). `system-update.js`, `workspaces.js`, `screen.js`.
- `ptyhost-client.mjs`: the mttyd side of the PTY host (`docs/PTYHOST.md`).
- CLI tools: `mtty-svc.mjs`, `mtty-run.mjs`, `mtty-screen.mjs`, `mtty-api.mjs` (with `mcp-phone.mjs`: the phone and `delegate` as an MCP server), `mtty-delegate.mjs`, `mtty-browser.mjs`, `mtty-help.mjs` (offline guides in `help/`), `mtty-as-user.sh`. Also `modules/` (module install scripts), `desktop/fb.py`, `shell/`.
- Tests: `node mttyd/run-tests.mjs` (or `npm test` in `mttyd/`).

## Other parts

`term/` (own repo, `:term`): `term/docs/ARCHITECTURE.md`. `tools/fastroot/` (own repo): `tools/fastroot/docs/ARCHITECTURE.md`. `tools/mtty-hook/`: the C hook bridge. `setup/`: scripts (`pack-mttyd.sh` copies mttyd into the app).
