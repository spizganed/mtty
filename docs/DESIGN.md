# mtty design

The rules of the look and feel. A change of a token, a sheet, the navigation or a shared part updates this file in the same commit. The values live in the code: `UiTokens`, `UiMotion` (`ui/kit/Ui.kt`), `Corners`, `Space`, `AppTheme` (`ui/kit/Theme.kt`). A screen uses them and writes no color, size or duration of its own.

## Principles
1. Say what happened, not what ran.
2. One main action on a screen. The rest is quiet.
3. Good defaults decide, settings adjust. A look option is a feature: never cut one that works.
4. Status is always true. No spinner without proof of life.
5. Nothing flips. Text, numbers, icons and sizes change with motion.
6. Detail is one tap away, never gone.
7. Many agents, one app: every agent looks and answers the same.

## Color
`uiPaletteOf()` gives the palette of the theme with the accent of the user.

| Role | Use | OLED |
|---|---|---|
| `content` | the ground of every screen | `#000000` (`#0A0A0A` with Soft black) |
| `group` | card, list block, message box | `#121212` |
| `control` | small control on a card | `#1B1B1D` |
| `sheet` | sheet, alert, drawer: the ground with a line round it | `#000000` (`#0A0A0A` with Soft black) |
| `menu` | popup menu, a pill that floats | `#000000` (`#0A0A0A` with Soft black), with the `edge` line |
| `edge` | the 1 dp line of a card, a sheet, a menu | `#2A2A2D` |
| `label`, `secondary` | text | `#DEDEDE`, `#A8A8A8` |
| `accent`, `accentText` | act now, you, links | `#F0B454` |
| `bubble` | your message | the accent at 18 % on the ground |
| `green`, `error` | done and on, stop and failed | `#6FCF8A`, `#FF8A80` |

- Fills make depth. A line goes only round a card, a sheet, a menu and code. A bar button has no line and no ground: a ground shows only on a touch.
- A button is one flat, solid colour that says what it does (`ButtonKind`, `buttonColors`): a light grey for the main action (Open, Save, Allow), the accent for what goes to the agent (Send, New Chat), red for Stop and Delete, green for what starts and runs on (a server), grey for the rest. No tint, no rim. On a dark ground the colours are deep with white words, never bright slabs. Its ink reads on it in each theme. Two big buttons stand side by side. A small destructive button in a list is grey with red words.
- Color is never the only sign: a mark or a word goes with it.
- A sheet is solid over a dark scrim. The message box and small floating parts are solid too (`Modifier.glass`): nothing shines through.

## Shape and size
- Every radius comes from `Corners` or `UiTokens`. There is one style, with no choice. `Corners.pill` is the fully round end. `CircleShape` is only for things that are round by nature: a dot, a knob, a spinner.
- A bar button is an icon in a 44 dp rounded square. The main icons are our own (`UiIcons`): round lines of one weight, as the cat. An icon that is in `UiIcons` never comes from the Material set. A row is at least 48 dp. A touch target is 48 dp.
- Controls and rows read at 16 sp (`body`), a bar title at 17, a top page title at 22. The chat text has its own size (15 sp times Chat text).

## Navigation
- The app opens on a new chat. It is the chat screen itself (`UiChat`) with no session: the same bar, list and message box. `newChat` (`UiNewChat.kt`) gives only what a start needs: a greeting and up to three chats that need you in the place of the messages, and the folder and branch pills. After Send the same screen goes on as the chat. No example, preset or recent chips: the side menu has the chats.
- `UiFrame` is the frame of a page: a top page has the menu button, any other page a back button, with the title next to it.
- The menu button (`UiMenuIconButton`) is two lines in the top start corner of every bar. It opens the side menu, and it always looks the same: no X. A dot shows the most urgent news of the other chats (`menuNews`), in its status colour.
- The side menu (`SideMenu.kt`) is one surface with the page: both follow one value, from the finger, the button, Back or a pick. The menu slides over the page, and the page sinks back (7 % smaller, half as bright, round corners), as in the Claude app. It is the one list of chats (`ChatList`): on top the search as a button, which unfolds over the name, and New Chat (a pen on a sheet, no word); then the pinned and open chats as slim cards, a short line (`ChatsDivider`), and the earlier ones in one box (`boxRow`) with one "Show all". No headers. A hold on a chat gives Pin, New Chat Here and what else it can do; what a tap does already is not in it. The foot (`MenuTools`) has one row of tools, or two (off by default), up to six in each, and More at the end: the other tools and Edit Tools. Each has its name under its icon, up to six buttons in a row; with more, the icons stand alone. Usage is not an icon but its live ring: the first limit of the last chat, with the number. Usage opens the usage of all accounts (`UsageAllPage`), Terminal the open terminal.
- The folder and agent pickers (`ui/kit/Picker.kt`) serve New Chat and the editor of scheduled chats. Nobody types a path or a model.
- New Chat stays with the work: it takes the folder of the chat on screen, and New Chat Here in the menu of a chat takes the folder of that chat. The home shows the chats of the picked folder.
- A closed chat that opens again opens over the place on screen. The place never changes first.
- The bottom bar (`UiBottomBar`) is off by default. Its pages stand beside each other in its order: the chat (the one on screen or the new chat) is always first, then up to five tools, also Terminal and Usage. A swipe across moves them 1:1 with the finger, a tap slides there, and the mark in the bar moves with the same value (`PageSlide`). Who owns the page in view: `UiNav` and the screen, never the slide. Only the one or two pages in view compose, and each keeps its state. A tap on the lit one is Back.
- The bar has one set of tools or more (`NavLayout`). A swipe on the bar goes to the next set; dots show from two sets on. The pages that slide are those of the set in view. A page of no set stands after the last one.
- A swipe belongs first to what scrolls across under the finger (a code block, a wide table, a slider), while it has room; then to the pages. With the bar on, the side menu opens from the left edge (`UiTokens.menuEdge`, behind the Back gesture of Android) and with its button. A page inside a page (a setting), a sheet and marked text in the terminal do not slide.
- The bar is on every page, also inside Settings and on a terminal. The keyboard covers it: the message box and the terminal stand on the higher of the two. Sheets and full screens hide it (`CoversBottomBar`). The terminal lies under the other pages and only moves, so it never changes its size in a slide, and it stays attached to its own session while a chat shows.
- Settings, Navigation (`NavigationSettings`) has the bar, its sets, the rows of the side menu and the ways to change chats. One editor (`ToolEditor`) serves the bar and the menu: it looks as they do, a drag moves a tool, a tap takes it out, the pills under it add one.
- The end of the bar of a chat: the usage button, then More (three dots). More is a small menu that grows out of its corner, with no title (the bar over it has it): Pin, Rename, Servers, Terminal Here, Summarize into New Chat, Close Chat. A green dot on it says that a server of the chat runs. The dock is under More (`SideDock`).
- The top of a chat (`UiSessionTop`): menu, title with the project icon and folder (no agent mark), then usage and More.
- The end of the bar of a terminal: smaller text, larger text, New terminal. The strip of tabs (`TabPill`, each with an x) shows only from two terminals on; with one, Show Chat is in the title menu.
- The keys under a terminal take two rows at most (`KeysTray`): the first line stays, the other keys are a strip over it that scrolls sideways. A key in the strip acts when the finger lifts. The End pill floats over the terminal only while it is scrolled up.
- Open chats change in more ways, each with a switch (Settings, Navigation): hold the menu button and slide to a chat (`QuickList`), swipe the title, and a row of faces over the message box (`ChatStrip`, off by default).
- Voice mode takes the place of the message box, not of the chat. The card (`p.sheet` + `p.edge`) and the ground behind it (`p.content`) are true black in OLED. Live words stand as plain text above the card (no bubble), grow from 1 to 3 rows then scroll with a soft top fade, using the motion and cursor of the message box (`FluidText`, `GlideCursor`) and lifting off into the chat when sent. At the top of the card: the active microphone menu (switches live) and a Voice settings button. One full-width two-way bar visualizer (`VoiceWave`) shows Doosha above a living horizon in the text colour and the user below it in the accent, live at once: the horizon shifts to give room to whoever talks, centres during talk-over, flows into a travelling crest while thinking or a calm pulse while loading, and dashes out the user side when muted (static silhouette with Reduce Motion). The button is in a new chat too: it starts the chat, then the voice. Under it one row, as the foot of the message box: one word for the state, and three 48 dp icon buttons with no words in the corner: Mute, Volume, End (red, returns to the message box). Volume opens `UiVolume` (shared with Settings): a thin line with a round thumb, 0 to 100, light haptic snap near each 5, mark at 50 (normal loudness), tappable number field, never touches phone volume. Settings, Voice includes a Try it group to play Doosha or test the microphone locally.
- A program that plays sound asks with a bar (`SoundBar`), muted. Only the program of the agent itself plays at once.
- One screen where possible: the chat stays, and a quick look (usage, model, servers, subagents, folder) is a sheet over it (`UiSheet`). Only a long page (Settings, the file viewer) is a screen of its own.
- The usage sheet has the limits only. Usage Stats is a page behind a row of it (`UsageStatsPage`): the price at API rates, the days by agent, some facts, the hours, and where it went.
- The message box: the field, then + (`UiAttachButton`), the permission mode as an icon (`UiIcons.Ask`, `Guard`, `Free`: a shield; `Pen`, `Plan`), the model pill, the mic, the voice mode button (while the field is empty), Send. The effort in the pill is a ring with one part for each level of that model (`EffortRing`), a word, or nothing. The effort in the model sheet waits for Apply: a change makes the agent read the whole chat again.
- What runs now shows as a pill under the title bar at the start (`TopPill`): long commands (`RunningPill`). The subagents, and an app test on a hidden screen (a phone, `ScreenButton`), are in one small capsule under More and in line with it (`SideDock`), of the glass of the message box, each with a dot for its status, or a number for more than one. A tap shows that screen live and full size. It is only to watch: it never opens by itself, no touch reaches it, and closed it draws nothing.
- What runs for more than 10 s, a monitor or a scheduled job shows in `RunningPill`, under the title bar at the start, across from the subagents button: a ring (it fills when the end is known), the name, the time. The space over the message box is for the faces of the open chats and the usage limit.

## Settings
- The first page is one flat list in five groups, with no page that only groups others: Look, Navigation, Agents, Agent tools, Voice, Alerts, Scheduled Chats; mtty Remote, Servers, Tunnels, Hermes Gateway; Files, Cleanup, Backup, Keys; Permissions & Access, Safety, Linux & Terminal; Updates, Check & Logs, About. Donate (Ko-fi) is a small button at the top right. A row has a detail line only when its title does not tell. Linux & Terminal is the one list inside: Terminal, KDE Plasma, the Linux system, Always-on ADB, agentADB, Android builds, Linux sound.
- Agent tools (`AgentTools.kt`): a switch for each group that mttyd names, then the extras and agentADB, then What agents are told: the prompt as a full page. A switch changes at once and falls back when mttyd says no.
- Keys (`KeysPage.kt`): one list of keys in mtty (search from 8 on), then what lies in Linux (names only), then in plain words what this protects against and what not. Adding picks a service or shape, or imports from a password manager into a picker page (`KeyImportPage.kt`, search, Select All, never a value on the list); each entry opens its own page (`EntryPage`, `FormPage` with `KeyForm`): no sheet. The Keys page menu exports a plain Bitwarden JSON after the screen lock, with a warning under the row. A secret shows and copies only after the screen lock, in a window that no screenshot takes (`SecureWindow`). Each field for a secret is a `SecretField`.
- A new page is a `SettingsEntry` on the first page, and a single switch is one that only the search lists (`inside`). An old name stays in its search words. Never cut a look option.
- Servers has only what the user runs. Tailscale is on Tunnels, one part for each tunnel program. The Hermes gateway is one switch on its own page.
- A page shows no log and no log button while things go well. A job that runs says in one line what it does now. A step that fails puts "Failed. Tap for log" in the place of its button (`UiFailedRow`, in a list `UiFailedButton`), with a button to run it again. The log opens full screen in the look of the file viewer (`UiLogScreen`), never in a dialog. Check & Logs is the one place for the logs of the app.
- Cleaning runs by itself. Cleanup is the page to do it by hand.
- Something to download (KDE Plasma, voice) has its mark, its name and one download button with the size on top (`UiDownloadHead`). Its settings stay in view, greyed out, until it is there (`UiEnabled`).
- Look (`LookPage`): a real chat with made-up messages stays on top (in landscape at the side), and the settings scroll under it. The preview is the list of the chat itself (`UiChatRows`), never a drawing of it. Order: detail level, colors, text, chat, motion. The ways around the app are on Navigation. What an agent may use and add to a chat (tool groups, reactions, icons) is on Agent tools.

## Motion
- `UiMotion` has a spec for each role. A spring moves what a finger moves, a fade changes what is read.
- A text that changes on screen is a `UiSwapText`, a number a `UiCountText`, a part that comes and goes a `UiReveal`. A button cross-fades its own label.
- One spring (`UiMotion.settle`) opens, one short curve (`collapse`) closes. Both start at full speed: a tap has an answer in the first frame.
- A sheet, its dim part and the finger share one value (`SheetMove`). It follows the finger, from the grabber or from the top of its list, and a tap opens or closes it on the spring of the side menu, at full speed from the first frame (about 120 ms). It stands on its bottom edge: a part of it that opens moves its own height, and only the top edge of the sheet follows. No second animation of the size.
- A sheet has a title at most, no line under it that tells what the sheet is.
- A text cursor glides to its place, stretches a little on the way, and fades in place of a blink (`GlideCursor` in `packages/term`): the message box and the terminal use the same one. In the message box new letters rise in, deleted ones fade, a sent message lifts off (`FluidText`). In a terminal only the cursor moves. With Motion Less or Off both are plain.
- What comes into the chat rises: it moves up a little, fades in, and is at full speed from the first frame (`UiMotion.riseEase`). A new row moves as a whole (`UiMotion.rise`), from where the text of a sent message lifts off. New letters of a text that grows on screen rise by themselves (`RisingText`): a reply and open thinking. It only draws, and asks for frames only while letters move. A text whose earlier words change does not rise again.
- A part that only folds (a step, thinking, changes) shows nothing on a touch (`foldTap`): a scroll that starts there moves nothing.
- The chat runs its motion at `AppTheme.chatSpeed` (`LocalMotionSpeed`): times are divided by it, a stiffness takes its square. Screens, sheets and menus keep their speed.
- Motion (Settings, Look) is Full, Less or Off. `Motion.reduced()` is true in Less and Off: no slides of whole screens, no rising text, no bounce. `Motion.off()` is true in Off and with the system animations off: nothing moves. Less keeps short fades and the working marks.
- `pp motion` measures a change frame by frame. Goal on a release build: no change in one frame, the biggest frame at most 25 % of the change, no pause over 50 ms.

## The chat
- All new rows share one rise: your message, a reply, thinking, a step, a system line. Only a row that arrives live rises, once (`ChatMotionMemory`): history, a tab switch, a reload and a scroll back never do. Rows do not glide or fade out: they ghosted over each other. The final reply keeps the row and the letters of the live one.
- The line under a message you just sent swaps its words (Sending, Sent, the time). In history it is a plain text. The reaction of the agent springs in.
- A reply is plain text at full width, or a bubble (Replies). Your message is always a bubble.
- Under each message: Copy and a menu (`MessageActions`). Select Text opens a sheet with the plain text. The reaction of the agent leads the line under your message.
- A table fills the width. No column is squeezed: one that does not fit scrolls sideways at full column width, its first column stays, the cut edge fades (`TableBlock`).
- A step is a strip over the full width of the chat (`StepStrip`, `UiToolStep`): the `group` ground, `Corners.medium`, no line. First its kind in a small quiet tag (`StepTag`: "Read", "Edited", "Ran", "Searched"; the tool name with Step names, Tool names), then what it worked on, which gets all the room that is left, then the facts (changed lines, hits, exit code, time), and the state mark last.
- Color on a step is only its state: the tag is in the accent while it runs or needs you, in red when it failed. A hairline goes only round a step that failed or needs you.
- A file shows its name first, then its last two folders in quiet ink. A command shows its start with no leading `cd`; a script of more lines shows its description. Only commands, patterns, output and changed lines are monospace.
- Under a closed step is what helps with no tap (`stepNews`): one line that went and one that came of an edit, the last 2 lines of the output of a command, the line that says why a step failed (it wraps to 2 lines). A command that still writes keeps the room of 2 lines. A fact that the agent did not send is left out, never guessed.
- A step stands 4 dp under the step before it, any other row 8 dp (`closeRows`).
- An open step has under its strip, in the same card, one block (what ran, what came back) and one line of facts (`ToolDetails`).
- A folded run (`UiToolRun`) is one strip of two lines: "8 steps · 6 s", then what happened ("3 read · Timer.kt +12 −3 · 42 tests passed", `runFacts`). While a step works, that step is the first line. Open, it is one card with plain rows.
- The animated tool marks (hourglass, check, X) and the wave (`WorkingMark`) are part of the brand, with no choice of another one. They stay.
- Thinking is a full block, or one strip like a step with Collapse thinking (`UiThinkingStep`).
- How much to show (Simple, Detailed) sets the tool steps and the thinking. Each can be changed alone after it.
- A step, a run of steps and the plan start with their words, with no icon before them. The one mark is the state at the end (`ToolState`): the hourglass while it runs, then the check or the X.
- A step that only waits (`waits`: a sleep, `wait`, a loop that sleeps, a monitor, a wait for a task or a subagent) says so in its words. The hourglass (`HourglassMark`) runs its sand down, then turns over by 180 degrees; the Waiting line under the chat has it too. With Motion Off it stands still.
- The images that a step or a run read are under its strip, as the images of a message (`StepPictures`), never in it: one large, more as a row of thumbnails.
- The image viewer is black in every theme. Its buttons are white on a dark disc (`UiTokens.viewerDisc`), so they show on any image. One tap hides them, one tap brings them back.
- A step that starts, stops or restarts a server or the tunnel is a row of its own, never part of a run (`serviceStep`).

## Chats and their state
- One status for each open chat (`ChatStatus`): Needs you, Working, Failed, Done (not seen), At the limit, Idle. The side menu, a new chat, the bar of the chat, a bubble and an alert all take it from there. Never word a state in a screen.
- The row that shows the rest of a list is as quiet as the chats over it: a small arrow and words, no box.
- An open chat is a card (`OpenChatCard`) with a round face and a status ring. A past chat is one line of the box (`PastChatRow`): its agent mark has its own colour, and the time of a chat of today is in the accent. They never look alike.
- There is one list of chats, and a tap on any of them opens it. "Close Chat" ends its agent, and the chat stays in the list. Say "close" and "open", never "sleep", "wake", "history" or "resume": the process does not wait in memory.
- A bubble is a main way to use the app: its icon carries the same status ring, its words are the state now. The bubble that is unfolded has a thick solid ring in the accent (`Notify.unfolded`).
- An alert comes when no window in front shows the chat. It goes when it is not true any more, and with each `mtty-api notify` of a chat once the end of that chat was on screen (`Notify.seen`). A turn that leaves subagents at work, or a queued message next, is not done.
- An agent that asks for a key, or wants to use one with "Ask each time", shows a card over the message box as an approval does (`KeyCard`). It says who asks as a claim ("Says it is from …"), shows the command when an agent runs with a key, and shows the fields to fill when an agent asks for a new one. The alert only opens the card: nobody types a key into an alert. Settings, Keys shows all open cards, also those of no chat.
- A pasted key gets one quiet bar over the message box (`PastedKeyBar`): Leave, or Keep Out of Chat. It blocks nothing, also not Send. A false alarm on normal text is worse than a missed key.
- A step that an approval holds back says "Needs you", never "Running".

## Subagents
- The word on screen is "subagent", for a native subagent and for another agent (`mtty-delegate`).
- Work handed over looks as any step (`HandOverCard`): the same strip, with the mark of the subagent, the task, under it the model, effort and time, and the hourglass, check or X of a step at its end. It stays outside a run of steps. A tap opens the work.
- A subagent that ends or waits is the same strip (`HelperCard`, from `HelperEndCard`). With its work gone, a tap does nothing.
- A mark says the agent; no line writes its name beside it. TalkBack reads the name. A row and the page show the mark, the model and the effort, and only what is known.
- The page of a subagent has the edges, the button to the newest message and the insets of the chat (`ChatEdges`, `ScrollToNewest`), and a Back button, no side menu. Its messages have Copy and Select Text, no Quote. A subagent whose run is gone has a card that does not open.
- `@` in the message box lists the installed agents that can run as subagents.

## The page for the browser of a PC
- It is the app in a browser (`web/`): the same colors, corners, icons, springs and words, made from the Kotlin files (`web/gen.mjs`). Write no color, size or curve of its own there.
- From 900 px the drawer stays beside the chat. Below that it is the panel of the app. A chat is at most 800 px wide (1200 px with Chat width, Wide).
- Enter sends, Shift+Enter is a new line, Ctrl+K searches the chats, Alt+N is New Chat. In the terminal Ctrl+C copies while text is selected. Files come by drop, paste or +.
- What needs the phone (sign-in, keys, installs, a new server) says so.
- Usage, Servers and Look are pages beside the drawer. The choices of Look stay in the browser.
- Motion moves only `transform` and `opacity`, except for a fold. Never animate a width of the frame, and put no mask or filter on the rows. A long chat opens with its last 40 rows.

## Words
- Say what the user gets, then stop. A button is one or two words (a verb). No path, program name or log line outside details. No exclamation marks.
- Cut titles, subtitles, footers and descriptions that repeat what the control or screen already says. Keep text only to prevent a mistake or warn of data loss, cost, privacy or a permission.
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
| Linux system | The installed OS environment (Ubuntu) | distro |
| KDE Plasma | The Linux desktop on the phone | Desktop, Linux desktop (as a title) |
| server | A background program managed by mtty (`services.toml`, local servers) | service (for mtty-managed servers) |
| provider | An AI API or auth provider (OpenCode, own providers) | service (for AI providers) |
| message box | The text input bar at the bottom of a chat | composer, input box |
| voice mode | Hands-free spoken chat | voice chat |
| sign in / sign out | Authenticating an account or device | log in, login (verb), connect (for accounts) |
| close / open | End or reopen a chat, terminal, sheet or search | sleep, wake, resume (for chats), history |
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
