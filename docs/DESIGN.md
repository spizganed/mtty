# mtty design

Rules of the look and feel. Changing a token, dialog, navigation rule or shared part updates this file in the same commit. Values live in code: `UiTokens`, `UiMotion` (`ui/kit/Ui.kt`), `Corners`, `Space`, `AppTheme` (`ui/kit/Theme.kt`). Screens use them and write no color, size or duration of their own.

## Principles
1. Say what happened, not what ran.
2. One main action on a screen. The rest is quiet.
3. Good defaults decide, settings adjust. A look option is a feature: never cut one that works.
4. Status is always true. No spinner without proof of life.
5. Nothing flips. Text, numbers, icons and sizes change with motion.
6. Detail is one tap away, never gone.
7. Many agents, one app: every agent looks and answers the same.

## Color
`uiPaletteOf()` gives the palette of the theme with the user's accent.

| Role | Use | OLED |
|---|---|---|
| `content` | screen ground, and every box with Outlines on | `#000000` (`#0A0A0A` Soft black) |
| `group`, `sheet`, `menu` | every box | Outlines: `content`. Filled: `#121212` (`#171717` Soft black) |
| `control` | small control in a box, the chat on screen | `#222225` (`#272729` Soft black) |
| `edge` | the 1 dp line of every box | `#2A2A2D` |
| `label`, `secondary` | text | `#DEDEDE`, `#A8A8A8` |
| `accent`, `accentText` | act now, you, links | `#F0B454` |
| `bubble` | your message | accent at 18% on ground |
| `green`, `error` | done/on, stop/failed | `#6FCF8A`, `#FF8A80` |
| `blue` | a chat that works | `#7DB4F5` |

- OLED has the switch Outlines (`AppTheme.outlines`, on by default): boxes are a line on the clear ground; off, they have a dark grey fill too. It changes colors only (`Palette.outlined`), never a shape. Dark and Light always have the fill.
- Bar buttons have no border and no fill except on touch.
- Buttons use flat, solid colors by role (`ButtonKind`, `buttonColors`): light grey for main action (Open, Save, Allow), accent for agent actions (Send, New Chat), red for Stop/Delete, green for starting a server, grey for the rest. No tint, no rim. Dark surfaces use deep fills with white ink, never bright slabs. Two big buttons stand side by side. A small destructive button in a list is grey with red ink.
- `Hue` (`ui/kit/Ui.kt`: Blue, Teal, Green, Amber, Red, Pink, Violet) tells things apart: permission modes (`modeHue`), effort parts, task kinds, terminal keys. The icons of Settings, and menus stay grey (user, 2026-12-28), only a destructive row is red. It is never a state: state uses `green`, `blue`, `accent` and `error`.
- What says no, closes or ends something is red everywhere: a label that starts with Cancel, Stop, Skip, Discard or No gets red words by itself (`saysNo`), Close Chat, Remove and Delete say `destructive`. In an alert the red Cancel stays on grey, only the act itself is filled red. Close on an info dialog stays plain.
- The mark of an agent has its own color in every list of chats, also in History. There the times of today have `accentText`, older ones `secondary` (user, 2026-12-29).
- Color is never the only sign: pair it with a mark or word.
- The server list and server page have round action buttons (`CircleButton`, a circle in the color of its `ButtonKind`).
- Dialogs are solid over a dark scrim. The message box and floating controls are solid (`Modifier.glass`): nothing shines through.

## Shape and size
- The message box is the reference (user, 2026-12-28): everything that holds content is `Modifier.glass`, with its fill, its 1 dp line and a corner of `Corners`. A state changes the `tint` or the `line`, never the shape.
- `Corners.box` (24): groups, cards, code, tables, dialogs, menus, your message.
- `Corners.row` (16): one row that stands alone (a step, a chat), a field, a key, a picture, a bar button.
- `Corners.small` (10): tags, badges and what lies inside a row. `Corners.pill`: buttons, search, bars, terminals. `CircleShape` is only for round-by-nature elements (dot, knob, spinner).
- `scripts/ui-lint.sh` fails on any other corner, fill or line of a box.
- Bar buttons are 44 dp rounded squares. Use `UiIcons` (rounded single-weight strokes); never use a Material icon when `UiIcons` has one.
- Minimum row height and touch target: 48 dp.
- Type sizes: 16 sp `body` (controls/rows), 17 sp bar title, 22 sp top page title, chat text 15 sp × Chat text scale.

## Navigation
- The app opens on a new chat (`UiChat` with no session, `UiNewChat.kt`) and continues into the chat after Send. No example, preset or recent chips. New Chat inherits the current chat's folder; a closed chat reopens in place.
- `UiFrame` wraps every page: top pages get `UiMenuIconButton` (two lines, never X, status-colored dot for `menuNews`), subpages get Back.
- Side menu (`SideMenu.kt`): shares one motion value with the page (menu slides over, page scales down and dims). Single `ChatList` on `content`: each chat and terminal is a box of its own; no close buttons; the one header is "History" with its icon over the closed chats. Terminals are pills, two in a row (one with a large font). Accent only for a chat that needs you; the chat on screen has a `control` fill. Hold menu offers only actions a tap does not do. Search and New Chat stand at the bottom, over the tools; with the keyboard up the search stands on it and the tools hide. Foot (`MenuTools`) has one row of tools (two optional, off by default), up to 6 labeled buttons per row (icon-only if more), Usage as a live ring, and More for the rest + Edit Tools.
- Pickers (`ui/kit/Picker.kt`): nobody types a path or a model.
- Bottom bar (`UiBottomBar`, off by default), a pill-shaped box: chat always first, then up to 5 tools per set (`NavLayout`). 1:1 swipe (`PageSlide`) yields to horizontal scrollers first; `UiNav` owns the active page; dialogs and full screens hide it (`CoversBottomBar`). The terminal stays beneath other pages without resizing.
- No bottom sheets (user, 2026-12-28). A list of actions or modes is a menu under its button (`UiDropdownMenu`: chat title, permission shield). A quick look or a pick is a dialog as wide as the message box (`UiDialog`: usage, model, folder, tasks, servers, subagents, limit). In a chat it stands at what opened it (`DialogAt`): under the title bar, or on the message box. Only a screen with neither has it in the middle. A question is a `UiAlert`. What does not fit a dialog nicely is a page of its own (`UiCover` over a screen: Choose Folder, Select Text, Clone from GitHub).
- Permission modes are only at the shield of the message box, in a new chat too.
- Chat top bar (`UiSessionTop`): no agent mark beside the title. A tap on the title opens a menu under it with every action of the chat (Pin, Rename, Servers, Terminal Here, Summarize, account, Close Chat in red). A chevron after the title says that it opens. No More button. Model and effort stay at the message box, permissions at the shield in the color of the mode.
- Side menu: a swipe to the right opens it (Settings, Navigation: Open With a Swipe From: Anywhere, the default, Left Half or Left Edge; Swipe Feel: Light, the default, Normal or Firm). With the bottom bar on, a swipe to the left goes to the next page.
- Terminal: a tap on the title opens its menu (`TerminalMenu`). The tab strip (`TabPill`) shows only from 2+ terminals. `KeysTray` is one grid of equal columns, 2 rows at most; a key has the color of its kind; a double tap locks Ctrl, Alt or Shift. End pill shows only while scrolled up.
- Voice mode replaces the message box, not the chat: a box on `p.content`, plain live text above the card (no bubble), `VoiceWave` (static with Reduce Motion), and three 48 dp icon-only buttons (Mute, Volume, End). `UiVolume` never touches phone volume.
- Programs playing sound ask muted (`SoundBar`); only the agent's own program plays immediately.
- Effort in the model dialog waits for Apply (changing it makes the agent re-read the chat).
- `RunningPill` (>10 s jobs/monitors/schedules) sits under the title bar at the start, with an icon and color for the kind of task (`TaskMark`: shell, monitor, timer). `SideDock` holds subagents and the hidden-screen viewer (`ScreenButton`): each in a status ring; drag it to either side and any height, and the place is kept. The viewer is watch-only, never auto-opens, blocks touches, draws nothing when closed. Chat tabs with titles (`ChatStrip`, off by default) sit under the title bar.

## Settings
- First page is one flat list in 5 groups (no grouping-only subpages); Linux & Terminal is the one nested list (Terminal, KDE Plasma, Always-on ADB, agentADB, Android builds). Update mtty (the app) and Update Ubuntu (the apt packages) are two pages. Add a detail line only when the title does not tell.
- New pages register as `SettingsEntry`; single switches use `inside` (search-only). Keep old names in search keywords. Never cut a look option.
- Agent tools (`AgentTools.kt`): switches take effect immediately and roll back if mttyd refuses.
- Keys (`KeysPage.kt`): one list of keys in mtty (search from 8+), then Linux keys (names only). No how-it-works text. Adding picks a service/shape or imports via `KeyImportPage.kt` (search, Select All, never show values on the list); each entry opens its own page (`EntryPage`, `FormPage` with `KeyForm`), never a dialog. Menu exports plain Bitwarden JSON after an alert and the screen lock. Secrets show/copy only after screen lock inside `SecureWindow`. Secret inputs use `SecretField`.
- Servers lists only user-run services; Tailscale lives in Tunnels; Hermes gateway is one switch on its own page.
- Show no log or log button while things go well. One exception: a server page shows the last lines of its log. A failed step replaces its button with "Failed. Tap for log" (`UiFailedRow`/`UiFailedButton`) plus retry, opening full-screen `UiLogScreen` (never a dialog). Check & Logs is the single home for app logs.
- Downloadable features use `UiDownloadHead` and keep their settings visible but greyed out (`UiEnabled`) until installed.
- Look (`LookPage`) previews with real `UiChatRows`, never a custom drawing.

## Motion
- `UiMotion` defines every spec: springs for finger-driven motion, fades for reading changes.
- Dynamic text uses `UiSwapText`, numbers `UiCountText`, appearing parts `UiReveal`.
- `UiMotion.settle` opens, `collapse` closes; both start at full speed for first-frame response.
- A menu (`UiDropdownMenu`, `menuPlace`) lines up with its button, keeps the page margin and grows out of the button. In the message box it stands on the box.
- A dialog fades in and grows a little (`UiDialog`), a page over a screen slides in (`UiCover`). A dialog has at most a title, never a subtitle.
- `GlideCursor` (shared with `packages/term`) and `FluidText` handle cursor and message-box text; both go plain in Motion Less/Off.
- Live chat content uses `UiMotion.rise` / `riseEase` and `RisingText` (does not re-rise if earlier text edits). Collapsible parts use `foldTap` with no touch ripple.
- Chat motion scales by `AppTheme.chatSpeed` (`LocalMotionSpeed`); screens, dialogs and menus do not.
- Motion levels: Full, Less (`Motion.reduced()`: no screen slides, rising text or bounce; keeps short fades and working marks), Off (`Motion.off()`, also when system animations are off: nothing moves).
- `pp motion` release-build target: no 1-frame jump, max 25% of change per frame, no pause >50 ms.

## The chat
- Only live-arriving rows rise, once (`ChatMotionMemory`): never on history, tab switch, reload or scroll-back. Rows do not glide or fade out. Final replies keep the live row.
- Replies are full-width plain text or bubbles (Replies setting); your message is always a bubble. With Collapse Thinking off, thinking looks like a reply in dim text: no bubble with plain replies.
- `TableBlock` fills width, never squeezes columns, scrolls sideways with a sticky first column and faded cut edge.
- Steps (`StepStrip`, `UiToolStep`): full-width `glass(Corners.row)`; the line takes the color of failed or needs-you. Color is state-only (accent while running or needs-you, red on failure). No leading icon; `ToolState` mark (hourglass, check, X) goes at the end. Only commands, patterns, output and diffs are monospace. Never guess missing facts.
- Spacing: 4 dp between adjacent steps, 8 dp otherwise (`closeRows`).
- Animated tool marks (hourglass, check, X) and `WorkingMark` are fixed brand marks, with no user choice.
- Waiting steps (`waits`) state it in words; `HourglassMark` stands still in Motion Off.
- Step images (`StepPictures`) sit below the strip, never inside it. The image viewer is always black with white buttons on `UiTokens.viewerDisc`; tap toggles chrome.
- Service start/stop/restart steps (`serviceStep`) stand alone, never inside a folded run (`UiToolRun`).

## Chats and their state
- `ChatStatus` (Needs you, Working, Failed, Done, At the limit, Idle) is the single source of truth across side menu, new chat, chat bar, bubbles and alerts. Never word a state in a screen. A list of open chats always says the state in one colored word (`listWords`): Needs you (accent), Working (blue), Done (green), Failed (red), Ready (grey). What you did not see yet is bold with a dot.
- Open chats (`OpenChatRow`: title, status word with folder, `StatusMark` at the end) and past chats (`PastChatRow`: dim, one line, time at the end) never look alike. A search adds a line to a past chat: its folder, or the text that matched. The status ring (`ChatFace`) is for the chat tabs (`ChatStrip`), which carry a title and no state word.
- One chat list; tapping any chat opens it. "Close Chat" stops the agent and keeps the chat in the list.
- Bubbles mirror the status ring; an unfolded bubble gets a thick solid accent ring (`Notify.unfolded`).
- Alerts fire only when the chat is not visible and clear when no longer true or the end is seen (`Notify.seen`). A turn with running subagents or a queued message is not done.
- `KeyCard` (over message box) states the requester as a claim ("Says it is from …"), shows the command or requested fields; alerts only open the card (never type a key in an alert). Settings, Keys shows all open cards.
- `PastedKeyBar` never blocks Send or anything else: a false alarm on normal text is worse than a missed key.
- A step held by an approval says "Needs you", never "Running".

## Subagents
- UI word is "subagent" for both native subagents and `mtty-delegate`.
- `HandOverCard` and `HelperCard` match `StepStrip` and stay outside runs; a gone run is non-tappable.
- Show only the agent mark (no name text beside it; TalkBack reads the name) plus known model and effort.
- Subagent page uses `ChatEdges`, `ScrollToNewest`, Back (no side menu), and Copy/Select Text (no Quote).
- `@` in the message box lists installed agents usable as subagents.

## Browser (PC)
- `web/` mirrors the app; colors, corners, icons, springs and words are generated from Kotlin (`web/gen.mjs`). Write no custom tokens there.
- >=900 px keeps the drawer beside the chat; chat max width is 800 px (1200 px Wide). Phone-only actions say so; Look choices stay in the browser.
- Animate only `transform` and `opacity` (except folds); never animate frame width; no masks or filters on rows; open long chats with the last 40 rows.

## Words
- Say what the user gets, then stop. A button is one or two words (a verb). No path, program name or log line outside details. No exclamation marks.
- **No text under a control by default.** A person sees at a glance what a button, a switch or a row does. No subtitle, no footer, no note, no paragraph that explains a page, also not for security or privacy: how a thing works belongs into `mttyd/help/`, the docs or one tap away.
- One short line (60 characters at most) may stand only where a tap loses data, costs money or opens the phone to others, and only when the control itself cannot say it. At most one on a page. A dialog that asks before the loss is better than a line that is always there.
- A setting that nobody can understand from its name has an info button (`info =` on `UiToggleRow` or `UiRow`): no text under the control, three sentences at most, in a wide `UiAlert` (also the update notes).
- A plan or a task never dictates sentences for a screen. `scripts/ui-lint.sh` stops long notes and footers.
- An error says what happened, what is safe, and the one thing to do.
- Title Case (`uiTitle`) for page titles, buttons, menu items and dialog titles. Sentence case for body text, subtitles, footers, placeholders, status lines and `contentDescription`.
- No space before `%` (`50%`). Real ellipsis `…`, never `...`. US spelling (`color`, `License`).
- One name for one thing on every screen:

| Term | Use it for | Never say |
|---|---|---|
| chat | A conversation with an agent, open or closed | session, conversation, window (for a chat) |
| subagent | A native subagent or another agent handed work (`mtty-delegate`) | helper, delegate (in UI) |
| step | One action an agent takes in a chat | tool call, tool (for a chat step) |
| agent | An AI coding program (Claude Code, Codex, OpenCode, etc.) | harness |
| folder | A directory on disk or in the chat picker | workspace; never mix with "project" on the same screen |
| project | A git repo or codebase (e.g. New Project, project icon) | folder (when contrasting with a git repo) |
| Ubuntu | The installed Linux system | Linux system (only for an older Debian, Fedora or Arch, and in technical text), distro |
| KDE Plasma | The Linux desktop on the phone | Desktop, Linux desktop (as a title) |
| server | A background program managed by mtty (`services.toml`, local servers) | service (for mtty-managed servers) |
| provider | An AI API or auth provider (OpenCode, own providers) | service (for AI providers) |
| message box | The text input bar at the bottom of a chat | composer, input box |
| voice mode | Hands-free spoken chat | voice chat |
| sign in / sign out | Authenticating an account or device | log in, login (verb), connect (for accounts) |
| close / open | End or reopen a chat, terminal, dialog or search | sleep, wake, resume (for chats), history |
| stop | Halt a running turn, subagent, server, desktop or mic | end (for turns/servers) |
| quit | Exit the mtty app | close app |
| end | End voice mode | stop voice mode |
| remove | Take off a list or uninstall an agent, server, account, schedule or system | delete (for uninstall/unlist) |
| delete | Permanently destroy user data or files (logs, models, files) | clear (for deleting files) |
| clear | Empty a field, selection or default | delete (for fields/defaults) |
| image | Photos and images in chat and viewer | picture |
| password | Backup encryption secret | passphrase |
| search | Filtering chats, logs, models, terminal or files | find (in bars/placeholders) |
| Show All / Show Less | Expanding or collapsing a truncated list | Show Fewer |

## Never
- A moving mark that runs on while the app is not resumed. The wave, the hourglass and `ShimmerText` run at 60 fps, any other mark at 30.
- Work on the main thread when a screen opens.
- Our own form for the sign-in of an agent that has one in its CLI: open a terminal.
