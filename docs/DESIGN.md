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
- A main button is a tint of the accent with accent text (`uiButtonSurface`), never a solid slab. Stop is the same in red.
- Color is never the only sign: a mark or a word goes with it.
- A sheet is solid over a dark scrim. Blur is only for the message box and small floating parts.

## Shape and size
- Every radius comes from `Corners` or `UiTokens` and follows the Corners choice (Sharp, Rounded, Round). `Corners.pill` is the fully round end, small corners in Sharp. `CircleShape` is only for things that are round by nature: a dot, a knob, a spinner.
- A bar button is an icon in a 44 dp rounded square. The main icons are our own (`UiIcons`): round lines of one weight, as the cat. An icon that is in `UiIcons` never comes from the Material set. A row is at least 48 dp. A touch target is 48 dp.
- Controls and rows read at 16 sp (`body`), a bar title at 17, a top page title at 22. The chat text has its own size (15 sp times Chat text).

## Navigation
- The app opens on a new chat. It is the chat screen itself (`UiChat`) with no session: the same bar, list and message box. `newChat` (`UiNewChat.kt`) gives only what a start needs: a greeting and up to three chats that need you in the place of the messages, and the folder and branch pills. After Send the same screen goes on as the chat. No example, preset or recent chips: the side menu has the chats.
- `UiFrame` is the frame of a page: a top page has the menu button, any other page a back button, with the title next to it.
- The menu button (`UiMenuIconButton`) is two lines in the top start corner of every bar. It opens the side menu, and it always looks the same: no X. A dot shows the most urgent news of the other chats (`menuNews`), in its status colour.
- The side menu (`SideMenu.kt`) is one surface with the page: both follow one value, from the finger, the button, Back or a pick. The menu slides over the page, and the page sinks back (7 % smaller, half as bright, round corners), as in the Claude app. It is the one list of chats (`ChatList`): on top the search as a button, which unfolds over the name, and New Chat (a pen on a sheet, no word); then the pinned and open chats as slim cards, a short line (`ChatsDivider`), and the earlier ones in one box (`boxRow`) with one "Show all". No headers. A hold on a chat gives Pin, New Chat Here and what else it can do; what a tap does already is not in it. The foot (`MenuTools`) is the one place of the tools: the pinned ones, Settings (a gear), and More at the end. Each has its name under its icon, up to six buttons; with more, the icons stand alone. Usage is not an icon but its live ring: the first limit of the last chat, with the number. A tool that the bottom bar shows is not there a second time. There is no Chats page.
- New Chat stays with the work: it takes the folder of the chat on screen, and New Chat Here in the menu of a chat takes the folder of that chat. The home shows the chats of the picked folder.
- A closed chat that opens again opens over the place on screen. The place never changes first.
- The bottom bar (`UiBottomBar`) is off by default (Settings, Look). The keyboard, Settings, sheets and full screens hide it (`CoversBottomBar`).
- The end of the bar of a chat: the usage button, then More (three dots). More is a small menu that grows out of its corner, with no title (the bar over it has it): Pin, Rename, Servers, Terminal Here, Summarize into New Chat, Close Chat. A green dot on it says that a server of the chat runs. A helper has a round button of its own under More, with its mark and its status ring.
- The top of a chat (`UiSessionTop`): menu, title with the project icon and folder (no agent mark), then usage and More.
- The end of the bar of a terminal: smaller text, larger text, New terminal. The strip of tabs (`TabPill`, each with an x) shows only from two terminals on; with one, Show Chat is in the title menu.
- The keys under a terminal take two rows at most (`KeysTray`): the first line stays, the other keys are a strip over it that scrolls sideways. A key in the strip acts when the finger lifts. The End pill floats over the terminal only while it is scrolled up.
- Open chats change in more ways, each with a switch (Settings, Look, Change chats): hold the menu button and slide to a chat (`QuickList`), swipe the title, and a row of faces over the message box (`ChatStrip`, off by default).
- Voice mode takes the place of the message box, not of the chat. The words of the user show as their bubble while they talk. One wave of light (`VoiceWave`): the accent while the user talks, the pink of Doosha while it speaks, a spark on a line while the agent thinks. Each ribbon follows one band of the voice (`VoiceBands`), a syllable runs from the middle to the ends, a hard start throws sparks. From Android 13 on a shader fills the ribbons with folds of light (`LiquidWave`); older phones have the same ribbons, flat. The button is in a new chat too: it starts the chat, then the voice. Under it one row, as the foot of the message box: one word for the state, and small buttons with no words in the corner: Mute, Volume, End (red). Volume opens a slider in the panel (`UiVolume`), the same one as in the settings: 50 is the normal loudness of the voice, and the volume of the phone is never touched. Its settings are a page of their own (Settings, Voice).
- A program that plays sound asks with a bar (`SoundBar`), muted. Only the program of the agent itself plays at once.
- One screen where possible: the chat stays, and a quick look (usage, model, servers, helpers, folder) is a sheet over it (`UiSheet`). Only a long page (Settings, the file viewer) is a screen of its own.
- The usage sheet has the limits only. Usage Stats is a page behind a row of it (`UsageStatsPage`): the price at API rates, the days by agent, some facts, the hours, and where it went.
- The message box: the field, then + (`UiAttachButton`), the permission mode as an icon (`UiIcons.Ask`, `Guard`, `Free`: a shield; `Pen`, `Plan`), the model pill, the mic, the voice mode button (while the field is empty), Send. The effort in the model sheet waits for Apply: a change makes the agent read the whole chat again.
- The icon of a tool call moves while the call runs. The terminal icon of a plain command stays still: the hammer at the end moves already.
- What runs now shows as a pill under the title bar at the start (`TopPill`): long commands (`RunningPill`) and an app test on a hidden screen (`ScreenPill`). A tap on the app test shows that screen live and full size. It is only to watch: it never opens by itself, no touch reaches it, and closed it draws nothing.
- What runs for more than 10 s, a monitor or a scheduled job shows in `RunningPill`, under the title bar at the start, across from the helpers button: a ring (it fills when the end is known), the name, the time. The space over the message box is for the faces of the open chats and the usage limit.

## Settings
- 8 rows on the first page, then group pages. A new setting is a `SettingsEntry`, so the search finds it. Never cut a look option.
- No tab for storage: cleaning runs by itself.

## Motion
- `UiMotion` has a spec for each role. A spring moves what a finger moves, a fade changes what is read.
- A text that changes on screen is a `UiSwapText`, a number a `UiCountText`, a part that comes and goes a `UiReveal`. A button cross-fades its own label.
- One spring (`UiMotion.settle`) opens, one short curve (`collapse`) closes. Both start at full speed: a tap has an answer in the first frame.
- A sheet, its dim part and the finger share one value (`SheetMove`). It follows the finger, from the grabber or from the top of its list, and a tap opens or closes it on the spring of the side menu, at full speed from the first frame (about 120 ms). It stands on its bottom edge: a part of it that opens moves its own height, and only the top edge of the sheet follows. No second animation of the size.
- A sheet has a title at most, no line under it that tells what the sheet is.
- A text cursor glides to its place, stretches a little on the way, and fades in place of a blink (`GlideCursor` in `packages/term`): the message box and the terminal use the same one. In the message box new letters rise in, deleted ones fade, a sent message lifts off (`FluidText`). In a terminal only the cursor moves. With Calm motion both are plain.
- A part that only folds (a step, thinking, changes) shows nothing on a touch (`foldTap`): a scroll that starts there moves nothing.
- `Motion.reduced()` is true with the system animations off or Calm motion on. Then nothing slides or loops.
- `pp motion` measures a change frame by frame. Goal on a release build: no change in one frame, the biggest frame at most 25 % of the change, no pause over 50 ms.

## The chat
- A reply is plain text at full width, or a bubble (Replies). Your message is always a bubble.
- Under each message: Copy and a menu (`MessageActions`). Select Text opens a sheet with the plain text. The reaction of the agent leads the line under your message.
- A table fills the width. One that does not fit scrolls sideways at full column width, its first column stays, the cut edge fades (`TableBlock`).
- An open step is one block (what ran, what came back) and one line of facts (`ToolDetails`). An open run is one card with plain rows.
- The animated tool marks (hammer, check, X) and the thinking marks are part of the brand. They stay.
- Thinking is a full block, or one row with Collapse thinking (`UiThinkingCapsule`).
- How much to show (Simple, Detailed) sets the tool steps, the thinking and the effort. Each can be changed alone after it.
- A step starts with the icon of what it does (`taskIcon`), with no ground behind it. A run of steps shows the icon of its main step (`runIcon`). The icon moves only while the step runs.
- The pictures that a step or a run read are under its capsule, as the pictures of a message (`StepPictures`), never in it: one large, more as a row of thumbnails.
- The image viewer is black in every theme. Its buttons are white on a dark disc (`UiTokens.viewerDisc`), so they show on any picture. One tap hides them, one tap brings them back.
- A step that starts, stops or restarts a service or the tunnel is a row of its own, never part of a run (`serviceStep`).

## Chats and their state
- One status for each open chat (`ChatStatus`): Needs you, Working, Failed, Done (not seen), At the limit, Idle. The side menu, a new chat, the bar of the chat, a bubble and an alert all take it from there. Never word a state in a screen.
- The row that shows the rest of a list is as quiet as the chats over it: a small arrow and words, no box.
- An open chat is a card (`OpenChatCard`) with a round face and a status ring. A past chat is one line of the box (`PastChatRow`): its agent mark has its own colour, and the time of a chat of today is in the accent. They never look alike.
- There is one list of chats, and a tap on any of them opens it. "Close Chat" ends its agent, and the chat stays in the list. Say "close" and "open", never "sleep", "wake", "history" or "resume": the process does not wait in memory.
- A bubble is a main way to use the app: its icon carries the same status ring, its words are the state now.
- An alert comes when no window in front shows the chat. It goes when it is not true any more, and with each `mtty-api notify` of a chat once the end of that chat was on screen (`Notify.seen`). A turn that leaves helpers at work, or a queued message next, is not done.
- The tool call that an approval holds back says "Waits for you", never "Running".

## Helpers
- The word on screen is "helper", for a native subagent and for another agent (`mtty-delegate`).
- Work handed over is a card (`HandOverCard`), never a tool row, and it stays outside a run of tool calls. It shows both marks, a status ring, the task, and the first line of the answer. A tap opens the work.
- `@` in the message box lists the installed agents that can help.

## The page for the browser of a PC
- It is the app in a browser (`web/`): the same colors, corners, icons, springs and words, made from the Kotlin files (`web/gen.mjs`). Write no color, size or curve of its own there.
- From 900 px the drawer stays beside the chat. Below that it is the panel of the app. A chat is at most 800 px wide (1200 px with Chat width, Wide).
- Enter sends, Shift+Enter is a new line, Ctrl+K searches the chats, Alt+N is New Chat. In the terminal Ctrl+C copies while text is selected. Files come by drop, paste or +.
- What needs the phone (sign-in, keys, installs, a new server) says so.
- Usage, Servers and Look are pages beside the drawer. The choices of Look stay in the browser.
- Motion moves only `transform` and `opacity`, except for a fold. Never animate a width of the frame, and put no mask or filter on the rows. A long chat opens with its last 40 rows.

## Words
- Say what the user gets, then stop. A button is a verb. No path, program name or log line outside details.
- An error says what happened, what is safe, and the one thing to do.
- One name for one thing on every screen.

## Never
- `WorkingMark` or `ShimmerText` inside a `LazyColumn` that is a `hazeSource`. A working mark runs at 30 fps at most and stops when the app is not resumed.
- Work on the main thread when a screen opens.
- Our own form for the sign-in of an agent that has one in its CLI: open a terminal.
