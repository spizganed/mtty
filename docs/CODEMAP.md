# Code map

This file says where things are in the big files. `ARCHITECTURE.md` says how the parts connect and why.
Names below are symbols: find one with `rg -n "fun Name"` (app) or `rg -n "function name"` (meowttyd).
Line numbers are not listed, because they go stale.

## Where to change what

- **A chat row** (message, tool card, diff, table, image): `Chat.kt`, `ChatList` and the `Reply`, `UserBubble`, `ToolCard`, `Diff`, `Markdown` functions.
- **The usage ring and the usage screen**: `Chat.kt`, `usageBars`, `UsageRing`, `UsageScreen` (Classic: `GlassUsage` in a full-screen window). Order is in `UsageOrder`.
- **What meowttyd sends as usage**: `server.js`, `reader` (Claude status line), `codexUsage` and `piUsage`; the pure parts are in `usage.js` (`headlessContext`, `headlessCache`).
- **The top bar, the drawer, the key tray, the composer**: `MainActivity.kt`, `TopBar`, `SessionDrawer`, `KeysTray`, `Composer`.
- **Switch between chat and terminal, the scroll place of a chat**: `Session.kt`, `SessionPane`.
- **The slide between two terminal tabs (Glass)**: `Session.kt`, `TermSwitch` (the picture of the old screen) and `TermSwitchSlide`; `MainActivity.kt` starts it in `onTab`.
- **New session screen** (folders, branch, agent, model): `Screens.kt`, `NewSessionScreen`, `FolderRow`, `ModelRow`. Its parts: `WorkspaceSection` (`NewSessionWorkspace.kt`), `AgentSection` and the `AgentChoice` holder (`NewSessionAgent.kt`); the rules (effort, model source) are in `NewSessionRules.kt`, with tests.
- **Settings pages**: `Screens.kt`, `SettingsPage` (the list), `SettingsScreen`, and one `...Settings` function for each page.
- **Model sheet, permission mode, slash hints, prompt and login cards**: `Picker.kt`.
- **A new message between meowttyd and the app**: `server.js`, the `handlers` object in `serve` (app to meowttyd), `send({ t: ... })` calls (meowttyd to app), and the `when` in `Meowttyd.kt` (the app side). Document it in `PROTOCOL.md` (Settings, storage and Local AI messages: `PROTOCOL-SETTINGS.md`; chat items, attachments, capabilities and subagents: `PROTOCOL-CHAT.md`).
- **Motion and timing**: `MainActivity.kt`, `object Motion`. Colors, sizes and type: `Theme.kt`.

## App (`app/src/main/kotlin/com/spizganed/meowtty/`)

Largest files first.

- `Screens.kt`: all the screens above Main. `Screen` (enum of screens), `ScreenFrame` and `ScreenBar` (the frame with a back arrow),
  `SettingsScreen` with `SettingsPage`, `AboutScreen`, `NewSessionScreen`. Also the helpers `fadeEdges` and `scrollFaded`.
- `Chat.kt`: the chat view. `ChatView` (entry), `ChatScroll` (the scroll place, one for each session), `ChatList`, the message and tool rows,
  `Markdown` (blocks, tables, inline), `ImageViewer`, and the usage rings and sheet at the end of the file.
- `MainActivity.kt`: `MainActivity`, `Main` (the screen that holds all others), `Motion`, `TopBar`, `StateRing`, `SessionDrawer`,
  `KeysRow`/`KeysTray`, `Composer`, the attachment preview, `RepoSheet`.
- `Userland.kt`: install, start and stop of the Linux system (distro image, proot or fastroot, meowttyd start, the Syncthing port).
- `Desktop.kt`: the desktop screen (landscape) and its input. `DesktopFb.kt` (VNC or mapped-screen link), `DesktopGl.kt`, `DesktopAudio.kt`.
- `Meowttyd.kt`: the WebSocket client. The shared data classes of the protocol (`Session`, `Usage`, `ChatItem`, `Model`, ...; each feature client holds its own) and class `Meowttyd`
  with its state flows (`chat`, `usage`, `current`, `wanted`, ...). `attach(name)` drops the chat and the usage of the session before, and `settling` ignores late messages of that session until meowttyd answers.
- `Picker.kt`: `ModelSheet`, `ModelPill`, `ModeButton`, `LaunchPrefs` (last choices), `HiddenModels`, `SlashHints`, `PromptCard`, `WaitingCard`, `LoginCard`.
- `Services.kt`, `ServicesScreen.kt`, `ServicesWidget.kt`: background programs from `services.toml`.
- `AgentSetupClient.kt` (agents, system update), `AccountSetupClient.kt` (git and Claude accounts), `LocalAiClient.kt` (Local AI models, stats, pi providers), `FilesClient.kt` (file browser): feature clients like the three below. Each owns its flows, its sends and the decode of its messages; `Meowttyd.handle` offers a message to each.
- `OpenCodeAuthClient.kt`: the OpenCode sign-in step and accounts list (third feature client). The screen is `OpenCodeAuth.kt`.
- `HuggingFaceClient.kt`: the Hugging Face search flows and messages (second feature client). The screen is `HuggingFaceSearch` in `Screens.kt`.
- `StorageClient.kt`: the storage screen's flows, messages and decode (the first feature client taken out of `Meowttyd.kt`). `Storage.kt` is the screen.
- `Subagent.kt`: `SubagentScreen`, the subagent tab with its stats line. `TermFind.kt`: `TermFindBar`, search in the scrollback. `LogTerminal.kt` (`LogTerm`): a read-only terminal window for the output of an install or an update.
- `Keys.kt`, `Shortcuts.kt`: the extra keys of the terminal and the drawer shortcuts.
- `Files.kt`, `FilesOps.kt`: the file browser and its actions.
- `Setup.kt`, `Distros.kt`, `TarExtract.kt`, `Pgp.kt`, `Owners.kt`: first setup, Linux systems page, package search, image unpack and check.
- `Sync.kt`, `Backup.kt`, `Storage.kt`: Syncthing REST client, backup and restore, the storage page.
- `SmallBackup.kt`: the plain small backup (script runs in the Linux system, the app copies the file to the backup folder). `LinkService.kt` checks every 30 min if the nightly run is due. `LowMemory.kt`: the low-memory exit notice.
- `SessionScreen.kt`: the parts of a session screen that the app and the bubble share (`SessionWindow`, `SessionHost`, the link effects, `SessionColumnContent`, `SessionSheets`).
- `App.kt`, `LinkService.kt`, `BubbleActivity.kt`, `NotifyReceiver.kt`: process owner, foreground service, bubble window, alert buttons.
- `Session.kt`: `SessionPane`, the chat or terminal for one session. `Term.kt`, `TermSlider.kt`, `XBuffer.kt`: the app side of the terminal core.
- `Theme.kt`, `Appearance.kt`, `Fonts.kt`, `Brands.kt`, `Highlight.kt`: tokens, appearance settings, fonts, brand marks, code colors.
- `Accounts.kt`, `ClaudeAccounts.kt`, `OpenCodeAuth.kt`, `Agents.kt`, `History.kt`, `Guides.kt`: accounts and sign-in, agents page, chat history, guides.
- `ApiCommand.kt`, `RunCommand.kt`, `ScriptsWidget.kt`, `Voice.kt`: `meowtty-api`, `meowtty-run`, the Scripts widget, voice input.

- `Glass.kt`: the Glass style (tokens, `glass()` modifier, `GlassTabBar`, `GlassShell` = the home: five pages under the tab bar). Own layout; shares the data, the image viewer and the chat text scale.
- `GlassChat.kt`: the chat screen of the Glass style (plain agent text, user bubbles, image rows, tool capsules, permission card, composer with image thumbnails).
- `GlassSheet.kt`: `GlassSheet` (grabber, 2 detents, more opaque when large; the model sheet uses it).
- `GlassNewChat.kt`: New chat as a full screen (a push in `GlassShell`): agent, Claude account, folder, branch, model, effort, permission mode.
- `GlassHistory.kt`, `GlassTools.kt`, `GlassUsage.kt`: the History and Tools tabs and the usage screen and the usage button (a slice that fills like a clock) of the Glass style. Storage and Settings are the shared screens in `GlassTheme`.
- `GlassTerminal.kt`: `GlassSessionTop` (title, buttons, session tabs; shared by the chat and the terminal) and `GlassTerminalBar`, the top of the terminal screen in Glass. The title of every session screen opens `SessionMenu` (`MainActivity.kt`): Close.
- `GlassKit.kt`: the Glass page kit (`GlassPage`, `GlassGroup`, `GlassRow`, `GlassToggleRow`, `GlassActionRow`, `GlassButton`). `GlassStorage.kt`: Storage in Glass. Shared screens branch on `LocalGlassStyle`.

## meowttyd (`meowttyd/`)

- `server.js`: everything that runs in the Linux system. It is one file, in this order (search the function names):
  1. Files and set-up: `listDir`, `readTextFile`, `ensure...` (git, npm, shell, tools), `harnessCommand`.
  2. tmux and screen: `tmux`, `tmuxInput`, `screen`, `screenState`, `loginState`.
  3. Chat-only (headless) sessions: `headlessFor`, `headlessSync`, `headlessWrite`.
  4. Sessions: `sessions`, `newSession`, `selectWindow`, `switchInterface`, `send`, the queue (`drainQueue`).
  5. Chat from transcripts: `chatHistory`, `chatItems`, `piItems`, `newestTranscript`, `newestCodexSession`.
  6. Accounts and models: `claudeAccountAdd`, `claudeModels`, `goModels`, `codexOptions`, `opencodeCommand`, `modelList`, `switchModel`.
  7. Local AI and installs: `hfSearch`, `localStats`, `installLocal`, `installPi`.
  8. `reader` (one for each connection): a dispatcher and one function for each kind of window (`readClaude`, `readHeadless`, `readCodex`, `readOpenCode`, `readPi`, `readHermes`; all are inside `reader`); it sends `chat`, `usage` and `working` messages.
  9. Commands and answers: `commands`, `answer`, `setMode`, `watchSessions`, `rememberLimits`, `accountLimits`.
  10. Projects: `projects`, `watchProjects`, `gitState`. (Storage moved to `storage.js`.)
  11. `paneScreen`, `paneCommands`, then `serve` (WebSocket server, the `handlers` object, the two tick timers of a connection).
- `livestate.js`: the rules for the live state of a window (busy hold, screen state, dialog rules, `liveStep`: the spinner rule of `reader`). Pure, with a clock parameter. Tests: `livestate.test.js`.
- `harness.js`: what each agent can do (Claude Code, pi, chat-only, chat source). Tests: `harness.test.js`.
- `sessionstate.js`: the Maps of per-session state. `forget(session)` clears them all when a session has ended.
- `protocol.test.js`: keeps `server.js`, `Meowttyd.kt` and `docs/PROTOCOL.md` from drifting (the known gaps are listed in it).
- `usage.js`: the usage message of each agent as pure functions (status line, chat-only, Codex, pi). `transcript.js`: `createTail`, the chat file follower of `reader`. Tests beside them.
- `attachments.js`: the sent images (a kept copy and a record of each message) and `withSentImages`, the layer that adds them to the chat of every agent. Tests: `attachments.test.js`.
- `huggingface.js`: Hugging Face search, links and model entries. The network call is a parameter. Tests: `huggingface.test.js`.
- `system-update.js`: the script of the system update. `adapters` (command, models, slash hints for each agent) are in `server.js`, `ADAPTERS` and `adapterOf`.
- `storage.js`: the storage page (folder sizes, build caches, delete). Tests: `storage.test.js`.
- `parsers.js`: pure parsers (status line, Codex and Pi usage, transcript lines). Tests in `parsers.test.js`.
- `tools.js`: the tool-name table of each agent (OpenCode, Hermes, pi, Codex, ACP). Parsers and bridges import it; an unknown tool keeps its real name. Tests: `tools.test.js`.
- `headless.js`: the stream of a chat-only Claude process. `codex-bridge.mjs`, `opencode-bridge.mjs`, `acp-bridge.mjs` (Antigravity, Hermes, Cursor, DeepSeek Harness), `pi-bridge.ts`: the bridges for the other agents.
- `local-commands.js`, `skills.mjs`, `permission.js`, `hook.mjs`: slash commands, skills as hints, permission hook.
- `workspaces.js`, `screen.js`: the workspace list and the screen as data.
- `meowtty-svc.mjs`, `meowtty-run.mjs`, `meowtty-screen.mjs`, `meowtty-api.mjs`: the command line tools.
- `modules/` (install scripts for modules), `desktop/fb.py` (mapped-screen server), `shell/` (shell integration).

## Other parts

- `term/`: terminal core (own repo, Gradle module `:term`). See `term/docs/ARCHITECTURE.md`.
- `tools/fastroot/`: the proot replacement (own repo). See `tools/fastroot/docs/ARCHITECTURE.md`.
- `setup/`: scripts (`pack-meowttyd.sh` copies meowttyd into the app). `docs/`: this documentation.
- Tests of meowttyd: `node --test` in `meowttyd/`.

## Keep this file true

Update this file in the same commit when a file is added, removed or split, or when a big file gets a new section.

