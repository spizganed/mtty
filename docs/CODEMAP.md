# Code map

Where things are in the big files. `ARCHITECTURE.md` says how the parts connect and why. Find a symbol with `rg -n "fun Name"` (app) or `rg -n "function name"` (mttyd). Update this file when a file is added, removed or split.

## Where to change what

- **A chat row** (message, tool capsule, table, image): `GlassChat.kt`, `GlassChatRows`, `GlassChatItem`, `GlassToolCapsule`; Markdown and images in `Chat.kt` (`Markdown`, `ImageViewer`).
- **Prompt card, waiting card, background shells, voice**: `GlassChat.kt`, `PermissionCard` (`promptLayout`), `GlassShells` (`backgroundShells`), the mic in the composer; the voice settings page is in `Screens.kt`.
- **Usage screen**: `GlassUsage.kt` (also `usageIcon`); `Chat.kt` has `usageBars` (with the pace of a limit) and `UsageScreen` (the window of the terminal bar). Order: `UsageOrder`.
- **Usage that mttyd sends**: `server.js`, `reader` (Claude status line), `codexUsage`, `piUsage`; pure parts in `usage.js`.
- **Key tray**: `MainActivity.kt`, `KeysRow`, `KeysTray`. **Terminal bar**: `GlassTerminal.kt`, `GlassTerminalBar`.
- **The terminal of one session**: `Session.kt`, `SessionPane`; `SessionScreen.kt`, `SessionColumnContent`. The slide between two terminal tabs: `TermSwitchSlide`; `MainActivity.kt` starts it in `onTab`.
- **New chat screen**: `GlassNewChat.kt` (`AgentChoice`); rules (effort, model source) with tests in `NewSessionRules.kt`.
- **Settings pages**: `Screens.kt`, `SettingsPage` (the list), `SettingsScreen`, one `...Settings` function for each page.
- **Chat options sheet** (head with usage tiles, open chats, account, mode, chat actions) and **model sheet** (model and effort; the glass model pill over the message box opens it): `GlassChat.kt`, `ChatSheetHead` and `GlassModels`. **Login card, launch prefs**: `Picker.kt`. **Smaller attached pictures**: `AttachImage.kt`. **Background shells sheet**: `GlassShells`, `shellParts` in `GlassChat.kt`.
- **A new message between mttyd and the app**: `server.js`, the `handlers` object in `serve` (app to mttyd), the `send({ t: ... })` calls (mttyd to app) and the `when` in `Mttyd.kt`. Document it in `PROTOCOL.md`, `PROTOCOL-SETTINGS.md` or `PROTOCOL-CHAT.md`.
- **Motion and timing**: `MainActivity.kt`, `object Motion`. Colors, sizes and type: `Theme.kt`.

## App (`app/src/main/kotlin/com/spizganed/mtty/`)

- `Screens.kt`: the screens above Main (`Screen` enum, `ScreenFrame`, `SettingsScreen`, `AboutScreen`).
- `Chat.kt`: shared chat parts (Markdown, images, file links, usage bars). `MainActivity.kt`: `Main` (holds all screens; `Screen.Main` is the terminal screen), `Motion`, keys.
- `Mttyd.kt`: the WebSocket client, the shared protocol data classes and the state flows. `attach(name)` drops the chat and usage of the session before; `settling` ignores late messages of that session until mttyd answers.
- Feature clients (each owns its flows, sends and decode; `Mttyd.handle` offers a message to each): `StorageClient.kt`, `HuggingFaceClient.kt`, `OpenCodeAuthClient.kt`, `AgentSetupClient.kt`, `AccountSetupClient.kt`, `LocalAiClient.kt`, `FilesClient.kt`.
- `Userland.kt`: install, start and stop of the Linux system. `Setup.kt`, `Distros.kt`, `TarExtract.kt`, `Pgp.kt`, `Owners.kt`: first setup, distro page, unpack and check. `ChildLimit.kt`: the phantom process killer (detect, record a kill, the fix page).
- `Desktop.kt`, `DesktopFb.kt`, `DesktopGl.kt`, `DesktopAudio.kt`: the desktop (`docs/DESKTOP.md`).
- `Services.kt`, `ServicesScreen.kt`, `ServicesWidget.kt`: `services.toml`. `Sync.kt`, `Backup.kt`, `BackupScreen.kt`, `SmallBackup.kt`, `Storage.kt`: Syncthing client, backup and its page, storage page. `LinkService.kt` checks every 30 min if the nightly small backup is due.
- `SessionScreen.kt`: parts of a session screen that the app and the bubble share. `Session.kt`, `Term.kt`, `TermSlider.kt`, `XBuffer.kt`: the app side of the terminal core. `App.kt`, `LinkService.kt`, `BubbleActivity.kt`, `NotifyReceiver.kt`: process owner, foreground service, bubble, alert buttons.
- `ApiCommand.kt`, `RunCommand.kt`, `ScriptsWidget.kt`: `mtty-api`, `mtty-run`, widget. `Voice.kt`: dictation (`Dictation`, `OfflineDictation`) and Read Aloud (`Speaker`). `ScheduleAlarm.kt`: the alarm that starts the app for a scheduled chat.
- `Theme.kt`, `Appearance.kt`, `Fonts.kt`, `Brands.kt`, `Highlight.kt`: tokens, appearance, fonts, brand marks, code colors.
- Settings pages in their own files: `Agents.kt` (install and remove agents), `SignInSheet.kt` (the sign-in sheet of every agent: the steps of the mttyd login window, the API key of an agent with no sign-in, and the login of a chat), `Accounts.kt` (GitHub and GitLab), `ClaudeAccounts.kt` (Claude Code accounts), `OpenCodeAuth.kt` (OpenCode accounts), `Keys.kt` (the keys row), `Guides.kt`.
- `Files.kt`, `FilesOps.kt`, `GlassStorage.kt`: the Files screen (breadcrumbs, sort, filter, recent files, git marks) and its file operations. `FileViewer.kt`: the file viewer and the small editor. `Changes.kt`, `GitClient.kt`: the Changes screen (git status, diffs, hunk actions). `DiffText.kt`: word marks, line diff, find, JSON pretty (pure, unit tested). `LogTerminal.kt`: a read-only terminal for the output of a job. `TermFind.kt`: search in the terminal.
- `Subagent.kt`: the subagent mark of a tool call. `Crashes.kt`: crash reports and the dialog at the next start. `Links.kt`: `openLink` and `openSystemPage`. `Logs.kt`: the app log and Share Logs. `SyncNetwork.kt`: sync on Wi-Fi only. `Handoff.kt`: the first message of a chat moved to another agent. `Schedules.kt`: Settings, Scheduled chats. `LowMemory.kt`: a notice when Android ended the app for low memory. `Perf.kt`: redraw counts (Dev build). `AppUpdate.kt`: the updater (GitHub releases). `AdbSetup.kt`: always-on ADB. `MttySync.kt`, `MttySyncScreen.kt`: mtty sync (`docs/SYNC.md`). `Migration.kt`: renames the folders of the earlier app name once.
- Glass, the only style (`MeowTheme` wraps every screen in `GlassTheme`): `Glass.kt` (tokens, `glass()`, `GlassTabBar`, `GlassShell`, `GlassFailedRun`), `GlassChat.kt` (`GlassChatRows`: the list of one chat), `GlassSheet.kt`, `GlassNewChat.kt`, `GlassHistory.kt` (History and its search), `GlassTools.kt`, `GlassUsage.kt`, `GlassTerminal.kt` (`GlassSessionTop`, `GlassTerminalBar`; the title opens `SessionMenu` in `MainActivity.kt`), `GlassKit.kt` (page kit), `GlassStorage.kt`.

## mttyd (`mttyd/`)

- `server.js` is one file, in this order: set-up (`harnessCommand`, `ensure...`); tmux and screen; chat-only sessions (`headlessFor`, `headlessWrite`); sessions and the queue (`newSession`, `switchInterface`, `send`, `drainQueue`); chat from transcripts (`chatHistory`, `chatItems`, `piItems`); accounts and models; Local AI and installs; `reader` (one for each session that a link shows, shared by `chatFeedJoin` through `chatfeed.js`, with a function for each kind of window); commands and answers (`commands`, `answer`, `setMode`, `rememberLimits`); projects; `paneScreen`; `serve` (WebSocket server, `handlers`, the two tick timers of a connection). Agent adapters: `ADAPTERS`, `adapterOf`.
- Pure modules, each with a `*.test.js`: `subagent-stats.js` (the numbers of a Claude Code subagent), `livestate.js` (live state of a window, `liveStep`), `harness.js`, `usage.js`, `parsers.js`, `tools.js` (tool names per agent), `attachments.js`, `huggingface.js`, `storage.js`, `transcript.js` (`createTail`: the first read of a big chat goes back until it has 400 items), `stores.js` (the last model and effort of a chat in the store of its agent), `search.js` (the History search in the text of a chat), `titles.js` (made chat titles), `usagehistory.js` (tokens by day and agent), `schedules.js` (scheduled chats), `openpath.js` (the file that a reply names), `git.js` (the git work of the Changes screen), `grepfiles.js` (text search in the files of a folder), `fifo.js` (the input pipe of a chat-only run: no write without a reader, a new FIFO opens again, an async write in order that waits for a slow reader), `voice.js` (offline speech with sherpa-onnx: install, dictation, Read Aloud). `chatsize.js` (the size of a saved chat before a resume), `external.js` (chats that another process runs), `notes.js` (the agent notes), `planusage.js` (the Claude plan usage poll). `chatfeed.js` (one chat reader for all links of a session, the replay for a link that joins). `sessionstate.js`: per-session Maps; `forget(session)` clears them.
- `protocol.test.js` keeps `server.js`, `Mttyd.kt` and the protocol docs from drifting (known gaps are listed in it).
- Bridges: `headless.js` (stream of a chat-only Claude process), `codex-bridge.mjs`, `opencode-bridge.mjs`, `acp-bridge.mjs` (with `agy-subagents.js`: the subagents of an agy chat), `pi-bridge.ts` (the extension of a pi terminal), `pi-rpc-bridge.mjs` (chat-only pi and Oh My Pi).
- `local-commands.js`, `skills.mjs`, `permission.js`, `hook.mjs`: slash commands, skill hints, permission hook. `system-update.js`, `workspaces.js`, `screen.js`.
- `ptyhost-client.mjs`: the mttyd side of the PTY host (`docs/PTYHOST.md`).
- CLI tools: `mtty-svc.mjs`, `mtty-run.mjs`, `mtty-screen.mjs`, `mtty-api.mjs` (with `mcp-phone.mjs`: the phone as an MCP server), `mtty-browser.mjs`, `mtty-help.mjs` (offline guides in `help/`), `mtty-as-user.sh`. Also `modules/` (module install scripts), `desktop/fb.py`, `shell/`.
- Tests: `node --test` in `mttyd/`.

## Other parts

`term/` (own repo, `:term`): `term/docs/ARCHITECTURE.md`. `tools/fastroot/` (own repo): `tools/fastroot/docs/ARCHITECTURE.md`. `setup/`: scripts (`pack-mttyd.sh` copies mttyd into the app).
