# Code map

Where things are in the big files. `ARCHITECTURE.md` says how the parts connect and why. Find a symbol with `rg -n "fun Name"` (app) or `rg -n "func .*name"` (mttyd). Update this file when a file is added, removed or split.

## Where to change what

- **A chat row** (message, step, table, image): `UiChatRows.kt` (`UiChatRows`, `UiChatItem`), `UiToolCards.kt` (`UiToolStep`, `UiToolRun`); Markdown and images in `Chat.kt` (`Markdown`, `ImageViewer`). Pop-in and reveal state that lives past a scroll or a screen change: `ChatMotionMemory.kt`.
- **Prompt card, waiting card, background shells, dictation**: `UiDialogs.kt` (`PermissionCard`, `promptLayout`), `UiToolCards.kt` (`UiShells`, `backgroundTasks`; their timers in `TaskClock.kt`), `UiComposer.kt` (the mic).
- **Usage**: `UiUsage.kt` (also `usageIcon`; a dialog over a chat); `Chat.kt` has `usageBars` (with the pace of a limit) and `UsageScreen` (the page of the terminal bar and the drawer tile). Order: `UsageOrder`. Clock percent: `UsageClockPct`. Hidden parts, rings or bars: `UsageLook`. Cold-cache warning: `ColdCacheDialog`, `coldCacheTokens` (`UiUsage.kt`).
- **Usage that mttyd sends**: `stream.go` (the usage and working row of a chat-only chat), `planlimits.go` (the OAuth usage poll), `limits.go` (limit cards), `chat_extra.go` (`usage-all`, `ceCodexUsage`), `history.go` (`usage-history`).
- **Key tray**: `MainActivity.kt`, `KeysRow`, `KeysTray`, `KeyCap` (two rows; the default keys, `KeyKind` and the key editor `KeysScreen` are in `Keys.kt`). **End pill**: `daemon/Session.kt`, `ToEnd`. **Terminal tabs**: `UiTerminal.kt`, `TabPill`. **Session top bar** (chat and terminal): `UiTerminal.kt`, `UiSessionTop`, `activeOrder`; the menu of a terminal title is `TerminalMenu`, the terminal bar `UiTerminalBar`. **The side menu**: `SideMenu.kt` (`SideMenu`, `SideMenuHost`, `MenuPanel`, `MenuTools`, `MenuArea`, `MenuTouch`, `ChatStrip`). Chat items are in `UiChatRows.kt`.
- **The terminal of one session**: `Session.kt`, `SessionPane`; `SessionScreen.kt`, `SessionColumnContent`. The slide between two terminal tabs: `TermSwitchSlide`; `MainActivity.kt` starts it in `onTab`.
- **New chat screen**: `UiNewChat.kt` (`newChat`, the parts that `UiChat` shows with no session; `AgentChoice`, the greeting pools (`homeGreeting`, `GREET_*`), `HomePill`, the folder dialog with branch, repos and new projects); rules (effort, model source) with tests in `NewSessionRules.kt`.
- **Settings pages**: `Screens.kt`, `SettingsPage` (the list), `SettingsScreen`, one `...Settings` function for each page.
- **Title menu of a chat** (pin, rename, servers, terminal, summarize, account, close): `UiChat.kt`. **Model dialog** (model, effort; the model pill of the message box opens it): `UiDialogs.kt` (`UiModels`). **Permission shield**: `UiComposer.kt` (`modeHue`, `modeIcon`), the modes of each agent: `mttyd-go/modes.go`. **Dock and running pill**: `SideDock` in `UiChat.kt`, `RunningPill` in `UiToolCards.kt`. **Login card, launch prefs**: `Picker.kt`. **Smaller attached pictures**: `AttachImage.kt`. **Background tasks dialog**: `UiToolCards.kt` (`UiShells`, `shellParts`), `UiChatRows.kt` (`UiTaskNotice`). **Quick reactions and reply images**: `splitReaction`, `replyParts` in `Chat.kt`.
- **A new message between mttyd and the app**: a `case` in a `handle...` function of `mttyd-go` (`Dispatch` in `hub.go` lists them; app to mttyd; `queueOf` names the queue, `pcMay` in `web.go` what a PC may send), the `SendJSON(Msg{"t": ...})` and `Broadcast` calls (mttyd to app) and the `when` in `Mttyd.kt`. Document it in `PROTOCOL.md`, `PROTOCOL-SETTINGS.md` or `PROTOCOL-CHAT.md`.
- **Motion and timing**: `Motion.kt` and `UiMotion` (`Ui.kt`). Colors, sizes and type: `Theme.kt`, `Ui.kt`. All in `packages/kit/`.

## App (`app/src/main/kotlin/com/spizganed/mtty/`)

Root package (`com.spizganed.mtty`) holds the Android entrypoints; the rest lives in 9 subpackages (`ui/kit`, `ui/viewer`, `ui/desktop`, `ui/settings`, `daemon`, `userland`, `backup`, `keys`, `platform`).

- **Root entrypoints**:
  - `App.kt`, `LinkService.kt`, `BubbleActivity.kt`, `NotifyReceiver.kt`: process owner, foreground service, bubble, alert buttons. `LinkService.kt` checks every 30 min if the nightly small backup or `PhoneBackup.tick` has work.
  - `MainActivity.kt`: `Main` (holds all screens; `Screen.Main` is the terminal screen), keys.
  - `MttyDocumentsProvider.kt`: the files of the app in the system Files app, and `openSystemFiles`.
  - `ShareActivity.kt`: the target of Share in other apps.
  - `OpenChat.kt`: the tap on a chat notification (opens its bubble or the app).
  - `XBuffer.kt`: sends the screen buffer to the native X server.
  - `ScheduleAlarm.kt`: the alarm that starts the app for a scheduled chat.
  - `ScriptsWidget.kt`, `ServicesWidget.kt`: home screen widgets (`~/.shortcuts`, `services.toml`).
  - `AppUpdate.kt`: the updater (GitHub releases).
- **`ui/kit/`** (the screens and parts that know mtty; the parts that do not are in `packages/kit/`, with the same package name):
  - Chat split (`UiChat` family): `UiChat.kt` (chat shell, top pills, task clock), `UiChatRows.kt` (`UiChatRows`, `UiChatItem`, `UiTaskNotice`, reaction and image rows), `UiComposer.kt` (`UiComposer`, attachments, the mic), `UiToolCards.kt` (`UiToolStep`, `UiToolRun`, `UiPlanCard`, `UiShells`, `backgroundTasks`, `shellParts`), `UiDialogs.kt` (`LimitDialog`, `PermissionCard`, `UiModels`).
  - `Chat.kt`: shared chat parts (Markdown, images, file links, usage bars). `ChatMerge.kt`: decode of chat items (`chatEntries`) and merge into the list (`ChatMerger`).
  - `ChatLook.kt`: the options of Settings, Look that only the chats have; the rest is `AppTheme` in the kit.
  - `Shell.kt` (`MeowTheme`, `GLASS_TABS`, `UiShell`, `UiBottomBar`, `UiFailedRun`), `AgentParts.kt` (effort ring and words, `AgentStrip`, `ProjectIcon`), `UiNav.kt` (home places and back stack), `MessageActions.kt` (Copy and the menu under a message, the Select Text dialog), `RamWarning.kt` (the biggest server while RAM is short), `ChatFileActions.kt` (`@` files, share a file, Run Again), `Rewind.kt` (the question before a rewind, `chatUpTo`). UI scale and effort style: `AppTheme` in `Theme.kt` (the scale is a `LocalDensity` factor in `MeowTheme`; `windowHeightDp` gives the scaled window height). Models page: `ModelsGroup` in `Screens.kt`.
  - `UiChats.kt` (`ChatList`: the chats of the side menu, `ContinueIn`), `Pins.kt` (pinned chats, `ChatNames`: names given by the user), `UiNewChat.kt` (`FolderRow`, `AgentChoice`, `HomePill`, `sortByLastChat`), `NewSessionRules.kt`, `UiHistory.kt` (search of the closed chats, their times, `MoreRow`), `ChatStatus.kt` (`ChatStatus`, `StatusMark`, `OpenChatRow`, `PastChatRow`, `TerminalPill`), `ToolWords.kt` (tool calls and asks in plain words), `UiUsage.kt`, `UsageStats.kt` (usage charts and breakdowns), `UiTerminal.kt` (`UiSessionTop`, `UiTerminalBar`; the title opens `SessionMenu` in `MainActivity.kt`).
  - `SessionScreen.kt` (shared app/bubble session screen; `KeepDraft`: the unsent text and files of each message box, in the prefs file `drafts`), `Term.kt` (also `TermPrefs`), `TermSlider.kt`, `TermFind.kt`, `UiLogScreen.kt` (read-only log output screen), `Keys.kt` (the keys row).
  - `Brands.kt` (brand marks in `assets/brands.json`, `projectBitmap` for bubbles), `Unread.kt` (in-memory unread replies), `Picker.kt`, `AttachImage.kt`, `SignInDialog.kt`, `HelperEndCard.kt`, `Subagent.kt` (`HelperCard`, `SubagentsDialog`, `SubagentScreen`), `TaskClock.kt`, `VoicePanel.kt` (voice mode in place of the message box), `ScreenView.kt` (the live hidden screen), `SideMenu.kt` (the side menu and its tools), `KeyCards.kt` (the cards that ask about a key), `KeyForm.kt` (the fields of a key), `SoundBar.kt` (the ask of a muted program). The app icon comes from `art/icon.py`.
- **`ui/viewer/`**:
  - `FileViewer.kt`: the file viewer (pinch zoom, fast scroll thumb, find, line ranges) and the small editor.
  - `DiffText.kt`: word marks, line diff, find, JSON pretty (pure, unit tested). `Highlight.kt`: code colors (`lineSpans`). `ViewerClient.kt`: `cat` and `save` answers.
- **`ui/desktop/`**:
  - `Desktop.kt`, `DesktopFb.kt`, `DesktopGl.kt`: the desktop (`docs/DESKTOP.md`).
- **`ui/settings/`**:
  - `Screens.kt`: screens above Main (`Screen` enum, `ScreenFrame`, `SettingsScreen`, `AboutScreen`, settings pages).
  - `Agents.kt` (install and remove agents), `ClaudeAccounts.kt` (Claude Code accounts), `AgentAccounts.kt` (accounts of the other agents), `OpenCodeAuth.kt` (OpenCode accounts), `Appearance.kt` (Look), `NavigationSettings.kt` (Navigation), `VoiceSettings.kt` (Voice), `SpeechLanguagePage.kt` (the language of speech to text, its packs), `TerminalSettings.kt` (Terminal), `UbuntuPage.kt` (Update Ubuntu), `Guides.kt` (`AskAgentRows`), `Skills.kt` (Skills row, list and page of an agent), `McpSettings.kt` (MCP and agent settings pages), `AgentTools.kt` (Agent tools), `KeysPage.kt` and `KeyImportPage.kt` (Keys, import and export), `Schedules.kt` (Settings, Scheduled chats), `UsageAll.kt` (`UsageAllPage`), `AdbSetup.kt` (always-on ADB), `PpSettings.kt` (the limits of agentADB).
  - `Services.kt`, `ServicesScreen.kt` (also holds `TunnelsPage` and `HermesPage`), `LocalServers.kt` (Servers button and dialog of the chat).
  - `McpHub.kt` (MCP & Skills of all agents), `BrowserSettings.kt` (mtty Remote), `QrScanner.kt` (the camera that reads the QR code of its page), `PhoneBackupPage.kt` (the main backup page), `BackupScreen.kt` (the older page, and `BackupJob` for both), `LogsScreen.kt` (Settings, Check & logs, Logs viewer and Share logs), `Setup.kt` (first setup: the Ubuntu install, `KeepAliveItems`), `FirstStartGuide.kt` (the 4-page setup guide, `FirstStartGuideAuto`), `SelfCheck.kt` ("Check mtty"), `OwnProviders.kt` (own OpenAI-compatible providers; `ProviderClient.kt`, `agents_providers_extra.go`).
  - `FormGuard.kt` (Back asks before it drops typed text).
  - `Storage.kt` (Cleanup, `StorageSpace`: free space, tick boxes and a `Clean` button, Auto Clean, off by default).
- **`daemon/`**:
  - `Mttyd.kt`: the WebSocket client, shared protocol data classes and state flows.
  - Feature clients (`Mttyd.handle` offers messages to each): `StorageClient.kt`, `OpenCodeAuthClient.kt`, `AgentSetupClient.kt`, `AccountSetupClient.kt`, `RewindClient.kt` (file checkpoints, what turns and commands changed, chat settings), `KeysClient.kt`, `AgentToolsClient.kt`.
  - `Session.kt`, `ModelName.kt`, `Handoff.kt` (first message of a chat moved to another agent), `ApiCommand.kt` (`mtty-api`), `RunCommand.kt` (`mtty-run`).
  - `UnixSocket.kt` (the socket of mttyd for OkHttp), `WebClient.kt` (paired PCs), `SelfCheckClient.kt`, `ProviderClient.kt`.
- **`userland/`**:
  - `Userland.kt`: facade, install state, command runner and `/proc` binds (`fakeProc`).
  - `DistroInstaller.kt`: download, verify, unpack and set up Ubuntu; the file mode fix.
  - `DaemonProcess.kt`: `mttyd` start, stop, `selfTest` and `phantomKill`.
  - `DesktopHost.kt`: desktop install, X/Xvfb start and stop.
  - `TailscaleHost.kt`: Tailscale install, daemon and `status`.
  - `Distros.kt` (older systems on the Update Ubuntu page), `TarExtract.kt`, `HardLinks.kt` (hard links in the store of sidepod, for a restore), `Pgp.kt`, `Migration.kt` (renames earlier app folders once).
- **`backup/`**:
  - `PhoneBackup.kt` (the main backup): settings, the place of the file, the run, the nightly `tick`, the copies to a PC and Google Drive, the restore of every form, the packages after it.
  - `BackupRules.kt` (what stays out and why, sign-ins by name, changed files of `/etc`), `BackupArchive.kt` (`TarWriter`, `AesZipOutput`, `AesZipInput`, `Manifest`, `BackupWalk`, the check of the finished file). Both run without Android: `PhoneBackupTest`.
  - The older backup: `Backup.kt`, `CloudBackup.kt`, `SmallBackup.kt`.
- **`keys/`** (the keys of the user; `ARCHITECTURE.md`, Keys):
  - `KeyVault.kt` (the encrypted store), `KeyDesk.kt` (answers the key questions of mttyd), `KeyKinds.kt`, `KeyReader.kt` (a paste or a file to an entry), `KeyImport.kt` and `Kdbx.kt` (password manager files), `KeyProxy.kt` (puts the real key into a web request), `KeyFiles.kt` (hands a value to `mtty-key run`), `PastedKeys.kt`, `SshKeys.kt`.
- **`platform/`**:
  - `ChildLimit.kt` (phantom process killer), `Crashes.kt`, `Links.kt` (`openLink`, `openSystemPage`), `LocalName.kt` (mDNS/LLMNR name for mtty Remote on the LAN), `Logs.kt` (writes and rotates `files/logs/*.log`), `LowMemory.kt`, `TinyAsr.kt` (speech to text; `packages/tinyasr/` builds its library), `Phonon.kt` (the voice; `packages/phonon/` builds its library), `Microphones.kt` (lists phone, wired, USB and Bluetooth mics), `NetworkState.kt` (online or not), `SerialQueue.kt`, `Owners.kt` (sidepod file owners), `Perf.kt` (redraw counts in Dev build), `PipeAudio.kt` (plays the PulseAudio pipe of the desktop and of `LinuxSound.kt`, through `Limiter`), `LinuxSound.kt` (sound of the Linux system), `Voice.kt` (`Dictation`), `VoiceMode.kt`, `VoiceMeter.kt` (voice loudness meter), `VoicePrefs.kt` (what Settings, Voice sets), `VoiceLog.kt` (the log of spoken turns), `Ears.kt` (`turnWaitMs`, `VoiceGate`), `Recognizer.kt` (`Heard`, `SharedModel`, `SpeechEdges`), `Stt.kt`, `SpeechModel.kt`, `ScreenSurfaces.kt` (gives a view of the chat to a hidden screen).

## mttyd (`mttyd-go/`, Go)

One package (`main`), one static binary. The tests are the `_test.go` files: `CGO_ENABLED=0 go test -C mttyd-go ./...`.

Core:

- `hub.go`: `main`, the `Hub`, the links (`Client`), `Dispatch`, `queueOf`, the socket and the loopback port.
- `sessions.go`: session messages, `send`, `new` and the command of each harness, Claude Code accounts, the guard folders, `harness.json`.
- `pty.go`: the sessions that run: start, input, output, attach, resize, kill, OSC 7501 state.
- `ptyhost.go`: the client of the PTY host and the host process.
- `reopen.go`: the file of open sessions, and their start after a kill of the app.
- `web.go`: the listener for the browser of a PC, pairing, `pcMay`. `webtls.go`: its https certificate.
- `providerkeys.go`: the keys of own providers from the app to the agents.
- `keys.go`: `mtty-key` and the questions about keys to the app. `keyrun.go`: `mtty-key run`. `keymask.go`: hides values in its output. `keyscan.go`: the keys that lie in Linux.
- `http_endpoints.go`: `/upload`, `/mcp`, the sweep of old attachments. `mcptools.go`: the tools of the MCP server `mtty`, their switches, `mcp.json` of pi and Oh My Pi. `notes.go`: what agents are told.
- `startup.go`: the start work: agent start scripts, the `mtty-*` command links, git and npm defaults, missing system tools.

Chat:

- `chat.go`: the transcript reader of each chat (`ChatManager`), transcript lines to chat items, Stop, the Stop-hook watcher.
- `stream.go`: the state of the `stream-json` output: live text, busy, usage, the working row, the step limit, live chat titles, checkpoint marks.
- `chat_extra.go`: permission answers and cards, chat prefs, pictures, uploads, the glitch report, chat size, peek, subagent steps, `usage-all`.
- `agents_extra.go`: pins, kept permission modes, mode, model and effort of a running chat, account switch, `capture`.
- `queue.go`: the messages that wait for the end of a turn (`queue.json`), take-back, the queue marks of Claude Code.
- `titles.go`: chat titles by Haiku (`session-titles.json`). `slashprobe.go`: the slash command lists and `claude-commands.json`.
- `local_commands.go`: slash commands that `claude -p` refuses.
- `screens.go`: the live view of a hidden screen of agentADB.
- `shells.go`: background shells and scheduled jobs of a chat, missed alerts, shell commands of a terminal.
- `helperasks.go`: says no for a helper that waits too long for an answer.
- `limits.go`: usage limit cards, the wait and the resend, the move to another agent.
- `planlimits.go`: the OAuth usage poll of each Claude account.
- `resume.go`: the last model and effort of a chat from its store, and the rewind of a chat.
- `sessionstate.go`: `session-state.json`. `sentcids.go`: each `cid` goes in once. `usercids.go`: ties a transcript line to the `cid` of its message.
- `prices.go`: what tokens cost at the public API prices.
- `pictures.go`: the kept copies of the pictures of chats.
- `external.go`: chats that run outside mtty, and the take over.
- `turnchanges.go`: what a turn changed, from the checkpoints, and the undo of single changes.
- `stepchanges.go`: what each command changed: the looks at the files of a project, and who made a change.
- `checkpoints.go`: file checkpoints and the rewind, `writeAtomicFile`.
- `bridges.go`: `mttyd acp-bridge` (`acpPresets`) and `mttyd pi-bridge`.
- `acp_terminals.go`: the commands that an ACP agent runs through the bridge (`terminal/*`, Grok).
- `acp_agy.go`: the tools of Antigravity, and its subagents, background tasks and timers that outlive a turn.
- `agybrain.go`: Antigravity brain transcript reader for subagent steps and terminal chat previews.
- `helperfacts.go`: reads model id and effort from Claude Code and OpenCode subagent transcripts.
- `acp_opencode.go`: the subagents of OpenCode over ACP: their transcripts and their end.
- `acp_lists.go`: the chats of Cursor, Grok and DeepSeek from outside mtty (`session/list`, `acp-sessions.json`).

Agents, history, settings:

- `agents_providers_extra.go`: the agent list and `apCapsFor`, install, sign-in, keys, Antigravity usage, own providers.
- `models.go`: the model lists.
- `notes.go`: the agent notes and the pi config folders.
- `historydelete.go`: deletes a closed chat.
- `history.go`: the chat list, search, usage history, the OpenCode and Hermes databases.
- `delegates.go`: the helper messages, the MCP delegate calls, and the marks that make a hand-over a card (`markDelegate`, `delegatePage`).
- `settings.go`: processes, system update, self-check, skills, MCP servers, agent settings, installed agents, the `api` relay, sound.
- `files_storage.go`: list, read, save and open files, project icons, workspaces, the `/tmp` clean.
- `schedules_storage_extra.go`: scheduled chats, storage scan and cleans, tool info, the `svc` and `run` relays.
- `projects_git.go`: projects, repos, branches.
- `leftovers.go`: cleans the folders beside `/tmp` and unused checkpoints, and finds what `empty` and `temp` of Cleanup delete.
- `accounts.go`: several accounts of the agents beside Claude Code.
- `mcphub.go`: MCP & Skills: the config files of all agents (JSON, TOML, YAML edits that keep the rest), the skill folders and links.
- `skipstep.go`: finds and ends the process of a command step.
- `procs.go`: the process rules (build daemons, low memory) and the fake `/proc` files.
- `fastnode.go`: the faster node of the Linux system.

Commands:

- `cli.go`: `runCLI`, `mtty-api`, `mtty-screen`, `mtty-help`.
- `cli_extra.go`: `mtty-run`, `mtty-browser`, `mtty-api mcp` (stdio to the MCP server of mttyd), `mtty-svc`, `systemctl` and `journalctl`, the `mtty-delegate` engine.
- `svc.go`: `services.toml` entries and systemd unit files.

Files that stay in `mttyd/`: `mtty-as-user.sh`, `modules/` (module install scripts), `desktop/` (`fb.py`, `fbauth.py`), `shell/` (shell hooks), `help/`, `fixtures/` (recorded agent output and fake agents for the tests), `prebuilt/` (`mtty-ptyhost`). Tests of the Node parts: `node --test mttyd/desktop-audio.test.js mttyd/desktop/fbauth.test.js mttyd/shell.test.js`.

## Other parts

`packages/kit/` (Gradle module `:kit`): the look of mtty as parts for any app, with no import of app code. `KitTheme` takes the splash styles and the link handler, `LocalMenuButton` the menu button; `MeowTheme` in `Shell.kt` gives it those of mtty.
- `src/debug/.../Gallery.kt`: each part live, with its states (mtty dev: Settings, About, Kit). A new part gets its place there.
- `Theme.kt` (`AppTheme`, `Corners`, `Space`, `Haptic`), `Ui.kt` (`UiTokens`, `UiMotion`, `Hue`, `glass`, buttons, fields, menus), `UiKit.kt` (pages, groups, rows, alerts, pills), `UiDialog.kt` (`UiDialog`, `UiCover`), `UiIcons.kt` (our own icons).
- `Motion.kt`, `FluidText.kt` (smooth text), `WorkingMark.kt` (marks, `ShimmerText`), `FrameRate.kt` (refresh rate, `Hint`).

`packages/glide/` (Gradle module `:glide`): the gliding cursor, shared by the terminal and the text fields of the kit.

`packages/term/` (Gradle module `:term`): `packages/term/docs/ARCHITECTURE.md`. `packages/sidepod/`: `packages/sidepod/docs/ARCHITECTURE.md`. `packages/agentADB/`: `pp` (phone driver, `bin/pp`) and `pt` (mttyd test client, `mtty/`). `packages/xvfb/`: source of the native X server; `tools/fetch-xvfb.sh` downloads its built release. `setup/`: scripts (`pack-mttyd.sh` builds mttyd and copies it into the app).

## The page for the browser of a PC (`web/`)

SolidJS, TypeScript, Vite. `npm run dev` talks to the mttyd of mtty dev; `npm run build` checks the types and writes `web/dist`, and `setup/pack-mttyd.sh` packs that.

- `gen.mjs`: writes `src/gen.css` and `src/gen.ts` (not in git) from the Kotlin files: colors, sizes, corners, springs as `linear()` curves, `UiIcons`, agent marks, greetings, permission modes. It stops the build when a value is not where it was.
- `src/state.ts`: pairing, the WebSocket link, all state from mttyd, the merge of chat items (`ChatMerge.kt` is the model), sending, uploads. The other end is `mttyd-go/web.go`.
- `src/words.ts`: the words of steps, approvals, states and agents, the run times (`useNow`: one clock for the page) and the list of subagents (`ToolWords.kt`, `ChatStatus.kt`, `ModelName.kt`, `Handoff.kt`). A change there changes here too.
- `src/ui.tsx`: icons, buttons, popups, folds, `Swap`, `Wave`. `src/md.tsx`: Markdown as elements (never HTML text), diffs. `src/paint.ts`: code colors. `npm test` (`web/test.mjs`): the logic of the page.
- Styles: `src/style.css`, and a file beside the part (`chat.css`, `composer.css`, `drawer.css`, `servers.css`, `usage.css`).
- `src/chat.tsx` (bar, rows, steps, approval, form), `src/composer.tsx` (message box, model and mode), `src/home.tsx`, `src/drawer.tsx`, `src/grip.tsx` (the edges that change a width), `src/rows.tsx` (the rows of a settings group), `src/voice/` (voice mode and dictation in the browser: `index.tsx` the session and its panel, `sound.ts` microphone, player and engines, `turns.ts` the rules of a turn as in `Ears.kt` and `VoiceMode.kt`, `models.ts` the downloads, `phonon.ts` the voices of Phonon (npm `phonon-tts`; `web/vite.config.js` keeps one of its four engine files), their list is `app/src/main/assets/speech/voices.json`, `rows.tsx` its settings, `bands.ts` and `hills.ts` the parts of the sound and the line as in `VoiceMeter.kt` and `VoicePanel.kt`, `prefs.ts` what the user picked, a worker and two worklets; `tinyasr*.wasm` is from the `web/` folder of the TinyASR commit in `packages/tinyasr/build.sh`, `text.js` (the text rules) from `web/` of the Doosha repo), `src/page.tsx` with `src/usage.tsx` (its styles: `src/usage.css`), `src/servers.tsx` and `src/look.tsx` (the pages Usage, Servers and Look; `look.tsx` also puts the look on the page), `src/prefs.ts` (the choices of Look, shared with the phone), `src/keys.tsx` (Keys, and the card of an agent that needs one), `src/chatusage.tsx` (the usage of a chat), `src/wide.css` and `src/pc.css` (what only a wide window or a mouse gets), `src/side.tsx` (the panel beside a chat on a wide window: subagents, a terminal; Review docks there too), `src/term.tsx` (the terminal, xterm.js, loaded with the first one), `src/main.tsx` (frame, pairing, dialogs), `src/style.css`.
