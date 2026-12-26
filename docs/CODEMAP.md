# Code map

Where things are in the big files. `ARCHITECTURE.md` says how the parts connect and why. Find a symbol with `rg -n "fun Name"` (app) or `rg -n "fn name"` (mttyd). Update this file when a file is added, removed or split.

## Where to change what

- **A chat row** (message, tool capsule, table, image): `UiChatRows.kt` (`UiChatRows`, `UiChatItem`), `UiToolCards.kt` (`UiToolCapsule`, `UiToolRun`); Markdown and images in `Chat.kt` (`Markdown`, `ImageViewer`). Pop-in and reveal state that lives past a scroll or a screen change: `ChatMotionMemory.kt`.
- **Prompt card, waiting card, background shells, dictation**: `UiSheets.kt` (`PermissionCard`, `promptLayout`), `UiToolCards.kt` (`UiShells`, `backgroundTasks`; their timers in `TaskClock.kt`), `UiComposer.kt` (the mic).
- **Usage**: `UiUsage.kt` (also `usageIcon`; a sheet over a chat); `Chat.kt` has `usageBars` (with the pace of a limit) and `UsageScreen` (the page of the terminal bar and the drawer tile). Order: `UsageOrder`. Clock percent: `UsageClockPct`. Hidden parts, rings or bars: `UsageLook`. Cold-cache warning: `ColdCacheDialog`, `coldCacheTokens` (`UiUsage.kt`).
- **Usage that mttyd sends**: `chat/reader.rs` (the Claude status line, the stream), `history/items.rs` (`codex_usage`); the pure parts are in `chat/usage.rs` (the chat-only row and its usage message).
- **Key tray**: `MainActivity.kt`, `KeysRow`, `KeysTray` (two rows; the default keys are `DEFAULT_KEYS` in `Keys.kt`). **End pill**: `daemon/Session.kt`, `ToEnd`. **Terminal tabs**: `UiTerminal.kt`, `TabPill`. **Session top bar** (chat and terminal) (`UiTerminal.kt`, `UiSessionTop`, `activeOrder`, `UiMoreButton`) and **the side menu**: `SideMenu.kt` (`SideMenu`, `SideMenuHost`, `MenuPanel`, `MenuTools`); the terminal bar is `UiTerminalBar`, the chat items are in `UiChatRows.kt`.
- **The terminal of one session**: `Session.kt`, `SessionPane`; `SessionScreen.kt`, `SessionColumnContent`. The slide between two terminal tabs: `TermSwitchSlide`; `MainActivity.kt` starts it in `onTab`.
- **New chat screen**: `UiNewChat.kt` (`newChat`, the parts that `UiChat` shows with no session; `AgentChoice`, the greeting pools (`homeGreeting`, `GREET_*`), `HomePill`, the folder sheet with branch, repos and new projects); rules (effort, model source) with tests in `NewSessionRules.kt`.
- **Settings pages**: `Screens.kt`, `SettingsPage` (the list), `SettingsScreen`, one `...Settings` function for each page.
- **Chat options sheet** (head with usage tiles, open chats, account, mode, chat actions) and **model sheet** (model and effort; the glass model pill over the message box opens it): `UiSheets.kt` (`ChatSheetHead`, `UiModels`). **Login card, launch prefs**: `Picker.kt`. **Smaller attached pictures**: `AttachImage.kt`. **Background tasks sheet**: `UiToolCards.kt` (`UiShells`, `shellParts`), `UiChatRows.kt` (`UiTaskNotice`). **Quick reactions and reply images**: `splitReaction`, `replyParts` in `Chat.kt`.
- **A new message between mttyd and the app**: `Link::handle` in `mttyd-rs/src/main.rs` (terminal messages) or the `handle` function of a module (`chat/handle.rs`, `agents/mod.rs`, `history/mod.rs`, `settings/mod.rs`, `delegates/mod.rs`; app to mttyd), the `reply(json!({ "t": ... }))` calls (mttyd to app) and the `when` in `Mttyd.kt`. Document it in `PROTOCOL.md`, `PROTOCOL-SETTINGS.md` or `PROTOCOL-CHAT.md`.
- **Motion and timing**: `MainActivity.kt`, `object Motion`. Colors, sizes and type: `Theme.kt`.

## App (`app/src/main/kotlin/com/spizganed/mtty/`)

Root package (`com.spizganed.mtty`) holds the Android entrypoints; the rest lives in 9 subpackages (`ui/kit`, `ui/viewer`, `ui/desktop`, `ui/settings`, `daemon`, `userland`, `backup`, `sync`, `platform`).

- **Root entrypoints**:
  - `App.kt`, `LinkService.kt`, `BubbleActivity.kt`, `NotifyReceiver.kt`: process owner, foreground service, bubble, alert buttons. `LinkService.kt` checks every 30 min if the nightly small backup is due.
  - `MainActivity.kt`: `Main` (holds all screens; `Screen.Main` is the terminal screen), `Motion`, keys.
  - `MttyDocumentsProvider.kt`: the files of the app in the system Files app, and `openSystemFiles`.
  - `ShareActivity.kt`: the target of Share in other apps.
  - `ScheduleAlarm.kt`: the alarm that starts the app for a scheduled chat.
  - `ScriptsWidget.kt`, `ServicesWidget.kt`: home screen widgets (`~/.shortcuts`, `services.toml`).
  - `AppUpdate.kt`: the updater (GitHub releases).
- **`ui/kit/`** (Glass is the only style; `MeowTheme` wraps every screen in `UiTheme`):
  - Chat split (`UiChat` family): `UiChat.kt` (chat shell, top pills, task clock), `UiChatRows.kt` (`UiChatRows`, `UiChatItem`, `UiTaskNotice`, reaction and image rows), `UiComposer.kt` (`UiComposer`, attachments, the mic), `UiToolCards.kt` (`UiToolCapsule`, `UiToolRun`, `UiPlanCard`, `UiShells`, `backgroundTasks`, `shellParts`), `UiSheets.kt` (`LimitSheet`, `PermissionCard`, `ChatSheetHead`, `UiModels`).
  - `Chat.kt`: shared chat parts (Markdown, images, file links, usage bars). `ChatMerge.kt`: decode of chat items (`chatEntries`) and merge into the list (`ChatMerger`).
  - `Ui.kt` (tokens, `GLASS_TABS`, `UiShell`, `UiFailedRun`), `UiNav.kt` (home places and back stack), `UiSheet.kt`, `MessageActions.kt` (Copy and the menu under a message, the Select Text sheet), `Rewind.kt` (the question before a rewind, `chatUpTo`), `UiKit.kt` (page kit; `UiInfoRow`, `UiPill`, `RowAction`, `UiSkeletonRows`: the shared row of Servers and the first-start guide; `ModelAgentPill`, `effortTag`, `EffortBars`: the icon-first model pill of New Chat and the message box). UI scale and effort style: `AppTheme` in `Theme.kt` (the scale is a `LocalDensity` factor in `MeowTheme`; `windowHeightDp` gives the scaled window height). Models page: `ModelsGroup` in `Screens.kt`.
  - `UiChats.kt` (`ChatList`: the chats of the side menu, `ChatPreview`, `ContinueIn`), `UiIcons.kt` (our own icons), `Pins.kt` (pinned chats, `ChatNames`: names given by the user), `UiNewChat.kt` (`FolderRow`, `AgentChoice`, `HomePill`, `sortByLastChat`), `NewSessionRules.kt`, `UiHistory.kt` (sleeping chats by project, search by day), `ChatStatus.kt` (`ChatStatus`, `OpenChatCard`, `PastChatRow`), `ToolWords.kt` (tool calls and asks in plain words), `UiUsage.kt`, `UiTerminal.kt` (`UiSessionTop`, `UiTerminalBar`; the title opens `SessionMenu` in `MainActivity.kt`).
  - `SessionScreen.kt` (shared app/bubble session screen; `KeepDraft`: the unsent text and files of each message box, in the prefs file `drafts`), `Term.kt`, `TermSlider.kt`, `TermFind.kt`, `LogTerminal.kt` (read-only job output terminal), `Keys.kt` (the keys row).
  - `Theme.kt`, `Fonts.kt`, `Brands.kt` (brand marks in `assets/brands.json`, `projectBitmap` for bubbles), `WorkingMark.kt` (`ShimmerText`), `Unread.kt` (in-memory unread replies), `Picker.kt`, `AttachImage.kt`, `SignInSheet.kt`, `Subagent.kt` (`SubagentsDialog`, `SubagentScreen`), `TaskClock.kt`. The app icon comes from `art/icon.py`.
- **`ui/viewer/`**:
  - `FileViewer.kt`: the file viewer (pinch zoom, fast scroll thumb, find, line ranges) and the small editor.
  - `DiffText.kt`: word marks, line diff, find, JSON pretty (pure, unit tested). `Highlight.kt`: code colors (`lineSpans`). `ViewerClient.kt`: `cat` and `save` answers.
- **`ui/desktop/`**:
  - `Desktop.kt`, `DesktopFb.kt`, `DesktopGl.kt`: the desktop (`docs/DESKTOP.md`). `XBuffer.kt`: terminal/X buffer.
- **`ui/settings/`**:
  - `Screens.kt`: screens above Main (`Screen` enum, `ScreenFrame`, `SettingsScreen`, `AboutScreen`, settings pages).
  - `Agents.kt` (install and remove agents), `ClaudeAccounts.kt` (Claude Code accounts), `OpenCodeAuth.kt` (OpenCode accounts), `Appearance.kt` (Look), `Guides.kt` (`AskAgentRows`), `Skills.kt` (Skills row, list and page of an agent), `McpSettings.kt` (MCP and agent settings pages), `Schedules.kt` (Settings, Chats and alerts, Scheduled chats), `UsageAll.kt` (`UsageAllPage`), `AdbSetup.kt` (always-on ADB).
  - `Services.kt`, `ServicesScreen.kt`, `LocalServers.kt` (Servers button and dialog of the chat).
  - `BrowserSettings.kt` (mtty on your PC), `BackupScreen.kt`, `LogsScreen.kt` (logs viewer and Share Logs), `Setup.kt` (first setup: the distro install, `KeepAliveItems`), `FirstStartGuide.kt` (the 4-page setup guide, `FirstStartGuideAuto`), `SelfCheck.kt` ("Check mtty"), `OwnProviders.kt` (own OpenAI-compatible providers; `ProviderClient.kt`, `settings/providers.rs`).
  - `Storage.kt` (Free up space, `StorageSpace`: free space, Clean Up with Clean All, Auto Clean).
- **`daemon/`**:
  - `Mttyd.kt`: the WebSocket client, shared protocol data classes and state flows.
  - Feature clients (`Mttyd.handle` offers messages to each): `StorageClient.kt`, `OpenCodeAuthClient.kt`, `AgentSetupClient.kt`, `AccountSetupClient.kt`, `RewindClient.kt` (file checkpoints, chat settings).
  - `Session.kt`, `ModelName.kt`, `Handoff.kt` (first message of a chat moved to another agent), `ApiCommand.kt` (`mtty-api`), `RunCommand.kt` (`mtty-run`).
- **`userland/`**:
  - `Userland.kt`: facade, install state, command runner and `/proc` binds (`fakeProc`).
  - `DistroInstaller.kt`: download, verify and unpack Linux distros.
  - `DaemonProcess.kt`: `mttyd` start, stop, `selfTest` and `phantomKill`.
  - `DesktopHost.kt`: desktop install, X/Xvfb start and stop.
  - `TailscaleHost.kt`: Tailscale install, daemon and `status`.
  - `Distros.kt`, `TarExtract.kt`, `Pgp.kt`, `Migration.kt` (renames earlier app folders once), `Tunnel.kt`.
- **`backup/`**:
  - `Backup.kt`, `CloudBackup.kt`, `SmallBackup.kt`.
- **`platform/`**:
  - `ChildLimit.kt` (phantom process killer), `Crashes.kt`, `FrameRate.kt`, `Links.kt` (`openLink`, `openSystemPage`), `Logs.kt` (writes and rotates `files/logs/*.log`), `LowMemory.kt`, `NetworkState.kt` (online or not), `SerialQueue.kt`, `Owners.kt` (fastroot file owners), `Perf.kt` (redraw counts in Dev build), `PipeAudio.kt` (plays the PulseAudio pipe of the desktop and of `LinuxSound.kt`, through `Limiter`), `Voice.kt` (`Dictation`), `VoiceMode.kt`, `Ears.kt` (`TurnCutter`, `Moonshine`), `SpeechModel.kt`.

## mttyd (`mttyd-rs/`, Rust)

Tests sit in the file of each module (`#[cfg(test)]`) or in a `tests.rs` beside it. Run them with `cargo test --manifest-path mttyd-rs/Cargo.toml`.

- `src/main.rs`: `Config`, the `Hub` (host connection, clients, the state of each module), `Link` (one WebSocket link: `handle` takes the terminal messages, `module_task` takes all others in order), `watch_sessions` (the `sessions` and `wake` messages), `upgrade` (token, `POST /mcp`), `serve`. `src/ptyhost.rs` is the PTY host client (`ensure_host`, `Conn`), `src/harness.rs` the harness table and window names, `src/screen.rs` the screen and the shell commands of a session (`pane_screen`, `pane_commands`), `src/fastnode.rs` the faster node, `src/util.rs` `write_atomic`.
- `src/web.rs`: the listener for the browser of a PC, pairing, the list of messages that a PC may send (`ASKS`), `PcLink`
- `src/chat/` (chat of the sessions; `mod.rs` has the state `Inner`, `Run`, `lock`):
  - `handle.rs` (`handle`, the glitch report), `send.rs` (`send`, `send_message`, the queue `drain_queue`, `switch_account`, `headless_write`, `answer`), `slash.rs` (the chat box commands, `probe_claude_commands`), `uploads.rs` (`image`, `upload`, `upload_http`), `lifecycle.rs` (`decorate`, `on_follow`, `on_leave`, `forget`, `alerts`, `on_new`).
  - `reader.rs` (the reader of one chat-only window: `limit_of`, `title_for`, `pending_permission`), `feed.rs` (the feed shared by the links of a session: `Log`, `Links`, the replay), `watch.rs` (done alerts, queue drain, limit waits), `sessionstate.rs` (queue file, `SendChain`, `CidMatcher`, `Durable`).
  - `pins.rs` (the pictures of a reply as they were), `headless.rs` (`claude -p` stream parser, `StreamState`), `fifo.rs` (the input pipe), `permission.rs` (the permission card), `local_commands.rs` (slash commands that `claude -p` refuses), `items.rs` (`chat_items`: a transcript line to chat items), `transcript.rs` (the tail reader, `merge_by_time`), `subagent.rs` (Claude Code subagent steps), `notices.rs`, `attachments.rs`, `titles.rs`, `tools.rs` (tool names per agent), `text.rs`, `usage.rs` (the chat-only usage and working row), `kinds.rs`.
- `src/checkpoints.rs` (file checkpoints and the rewind: `before`, `Project::snapshot`, `Project::restore`, `handle`, `sweep`). The step limit is `pause_long_turns` in `chat/watch.rs`, the step count is in `chat/headless.rs` (`track_tools`).
- `src/agents/` (`mod.rs` has `handle`, `new_session`, `start`): `table.rs` (the feature table, `caps_of`), `commands.rs` (the command of each harness, `adapter_of`), `claude.rs` (Claude Code accounts and command, the hook settings), `session.rs` (new sessions, resume, `switch_account`, the open sessions), `opensessions.rs` (the file of open sessions), `install.rs` (agent list, install, remove, sign-in), `keys.rs`, `models.rs` and `modellist.rs` (model lists), `notes.rs` (agent notes), `scripts.rs` (helper scripts in `~/.config/mtty`), `agy.rs` (Antigravity usage and settings).
- `src/history/` (`mod.rs` has `handle`): `chats.rs` (the chat list, `chat_history`, `chat_size`, `project_of`), `stores.rs` (model, effort, title of a chat), `items.rs` (Codex, OpenCode, pi, Hermes, Antigravity items: `pi_items`, `codex_usage`), `natives.rs` (subagent steps of the stores: `subagents_of`), `agysub.rs`, `external.rs` (chats outside mtty), `search.rs`, `titles.rs` (made titles: `queue_titles`), `acplists.rs`, `usage.rs`, `usagehistory.rs` with `scan.rs` (`usage-history`), `planusage.rs` (the OAuth usage poll), `db.rs` (read-only SQLite), `env.rs` (paths), `timeutil.rs`.
- `src/settings/` (`mod.rs` has `handle`, `start`, `mcp_http`): `schedules.rs`, `skills.rs`, `mcpconf.rs` (user MCP servers), `agentcfg.rs` (safe agent settings), `phone.rs` (the phone tools for `POST /mcp`), `relay.rs` (`svc`, `api`, `run` between the CLI links and the app), `storage.rs` (sizes, caches, safe cleans), `tmpclean.rs` (the `/tmp` clean), `procs.rs` (process rules, fake `/proc`), `sysops.rs` (projects, tools info, system update, startup jobs, `install_cli_links`), `sysupdate.rs`, `workspaces.rs`, `files.rs` (`cat`, `save`), `openpath.rs`, `projecticon.rs`, `installed.rs`, `common.rs`.
- `src/delegates/`: `mod.rs` (the message `subagent-stop`, the MCP `delegate` route, the `delegates` rows), `engine.rs` (the store, the command of each harness, the run, `kill_group`).
- `src/acp_bridge/` (`mttyd acp-bridge`): `bridge.rs` (the runtime: the types `B` and `S`, `main`) with `bridge/` (`session.rs` start, model, mode; `turn.rs` send and slash; `updates.rs` `on_update`, `on_tool`; `subagents.rs`; `terminals.rs`; `requests.rs` agent requests, asks and input lines; `transcript.rs` flush), `pure.rs` (tool results, permissions, modes, replay, `with_http_phone`), `presets.rs` (`ACP_AGENTS`, `agent_spawn`), `agy.rs` (Antigravity usage and subagent files), `jsx.rs` (JavaScript-like helpers).
- `src/pi_bridge/` (`mttyd pi-bridge`, chat-only pi and Oh My Pi): `mod.rs` (the pure maps `stream_of`, `ui_questions`, `ui_answer`, `sign_in_error`, and the runtime `main`), `tests.rs` (against `mttyd/fixtures/fake-pi.mjs`).
- `src/cli/` (`mod.rs` has `which` and `run`): `api.rs` with `phone_tools.rs` (`mtty-api`, the stdio MCP server), `svc.rs`, `run.rs`, `screen.rs`, `delegate.rs`, `browser.rs`, `help.rs` (offline guides in `mttyd/help/`), `systemctl.rs` (`systemctl` and `journalctl`), `net.rs` (the small WebSocket client of the commands).
- Files that stay in `mttyd/`: `mtty-as-user.sh`, `modules/` (module install scripts), `desktop/` (`fb.py`, `fbauth.py`), `shell/` (shell hooks), `help/`, `fixtures/` (recorded agent output and fake agents for the tests), `prebuilt/` (`mtty-ptyhost`).
- Tests of the Node parts: `node --test mttyd/desktop-audio.test.js mttyd/desktop/fbauth.test.js`.

## Other parts

`packages/term/` (Gradle module `:term`): `packages/term/docs/ARCHITECTURE.md`. `packages/fastroot/`: `packages/fastroot/docs/ARCHITECTURE.md`. `packages/agentADB/`: `pp` (phone driver, `bin/pp`) and `pt` (mttyd test client, `mtty/`). `packages/xvfb/`: source of the native X server; `tools/fetch-xvfb.sh` downloads its built release. `setup/`: scripts (`pack-mttyd.sh` builds mttyd and copies it into the app).

## The page for the browser of a PC (`web/`)

SolidJS, TypeScript, Vite. `npm run dev` talks to the mttyd of mtty dev; `npm run build` checks the types and writes `web/dist`, and `setup/pack-mttyd.sh` packs that.

- `gen.mjs`: writes `src/gen.css` and `src/gen.ts` (not in git) from the Kotlin files: colors, sizes, corners, springs as `linear()` curves, `UiIcons`, agent marks, greetings, permission modes. It stops the build when a value is not where it was.
- `src/state.ts`: pairing, the WebSocket link, all state from mttyd, the merge of chat items (`ChatMerge.kt` is the model), sending, uploads. The other end is `mttyd-rs/src/web.rs`.
- `src/words.ts`: the words of steps, approvals, states and agents (`ToolWords.kt`, `ChatStatus.kt`, `ModelName.kt`, `Handoff.kt`). A change there changes here too.
- `src/ui.tsx`: icons, buttons, popups, folds, `Swap`, `Wave`. `src/md.tsx`: Markdown as elements (never HTML text), code colors, diffs.
- `src/chat.tsx` (bar, rows, steps, approval, form), `src/composer.tsx` (message box, model and mode), `src/home.tsx`, `src/drawer.tsx`, `src/page.tsx` with `src/usage.tsx`, `src/servers.tsx` and `src/look.tsx` (the pages; `look.tsx` also holds the look of the page), `src/term.tsx` (the terminal, xterm.js, loaded with the first one), `src/main.tsx` (frame, pairing, dialogs), `src/style.css`.
