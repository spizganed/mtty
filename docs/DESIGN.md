# mtty design

What to build toward, and what never to do. Values live in code: `UiTokens`, `UiMotion`, `Hue` (`packages/kit/`, `Ui.kt`), `Corners`, `Space`, `AppTheme` (`Theme.kt` there). To see every part: mtty dev, Settings, About, Kit. How each screen works: `docs/ARCHITECTURE.md`, "The app UI". A rule that changes is changed here in the same commit.

## Principles
1. Say what happened, not what ran.
2. One main action on a screen. The rest is quiet.
3. Good defaults decide, settings adjust.
4. Status is always true.
5. Nothing flips: text, numbers, icons and sizes change with motion.
6. Detail is one tap away, never gone.
7. Many agents, one app: every agent looks and answers the same.

## The look
- **The message box is the reference.** What holds content is `Modifier.glass`: its fill, its 1 dp line, a corner of `Corners` (`box` for groups, cards, dialogs and menus, `row` for one row that stands alone, `small` inside a row, `pill` for buttons and bars). A state changes the tint or the line, never the shape.
- **Color means something, and the icon carries it.** `accent`: runs, act now, the main action, what you can tap, the outline of your own messages. `green`: done, start, accept. `error`: failed, stop, cancel, delete. Gray (`secondary`): off, and every icon that only names its row, menu item or list head. Words stay in `label` or `secondary`. `Hue` tells kinds apart (modes, tasks, terminal keys) and is never a state. The mark of an agent keeps its own color in lists of chats.
- **Your own messages** sit in a bubble with no fill, a 1 dp line in `accent`, and words in `label`.
- **Buttons and pills have no fill:** a line (`pillLine`, `uiButtonSurface`) and an icon in the color of what they do (`ButtonKind`, `buttonInk`). A label never stands alone: `buttonIcon` finds the icon by its first word, a small place gets the icon only. What sits in a message box (its icons, Stop too, and the model), in voice mode and at the foot of the side menu has no line. The effort is a word. The usage ring shows what the user put first.
- **A state is one mark in one place:** the spinner turns into the check or the X. No word beside it that says the same, only what the user must know or do. A step has it at its end, with its clock. The kind of a step is a quiet word at its start, with no pill and no icon, and "Running" or "Ran" is no kind.
- **Motion** comes from `UiMotion`: springs follow the finger, fades change what you read. `UiSwapText`, `UiCountText` and `UiReveal` do the usual cases.
- **A quick look or pick** is a `UiDialog` at what opened it, a list of actions is a `UiDropdownMenu` under its button, a question is a `UiAlert`, and what does not fit is a page (`UiCover`).
- **A page** is `UiFrame` with `UiGroup` and rows of `UiKit.kt`. Touch targets are 48 dp or more.

## Never
`scripts/ui-lint.sh` stops the ones marked (lint).

Look
- A color, size, corner or duration of its own in a screen (lint: corners, fills, lines, font sizes).
- A Material part where the kit has one (lint), or a Material icon where `UiIcons` has one.
- A bottom sheet (lint).
- An outline inside an outline. A dialog, an alert or a card is the box: its groups are bare rows with lines between them, and what stands out in it has a fill (`trayColor`). A text field has a line only with the focus or an error.
- Blur, or anything that shines through a floating control. A gradient, except the fade at the edge of what scrolls. A tint or rim on a button.
- A filled pill or button, also a tinted one. The hourglass.
- Color as the only sign: a mark or a word goes with it.
- An X in place of the menu button, or a More button in the top bar of a chat: the title opens the menu.
- Permission modes anywhere but at the shield of the message box, or a mode, a name or a rule that the agent does not have itself.
- Examples, presets or recent chips in a new chat.
- A look option that works, cut.

Text
- Text under a control: no subtitle, footer or note that explains, also not for security (lint: over 60 characters). One short line may stand where a tap loses data, costs money or opens the phone to others.
- An explanation outside the info button (`info =`, three sentences at most) (lint: length).
- A path, program name or log line outside details. A log while things go well (only the page of a server shows one).
- An exclamation mark. `...` in place of `…`. A space before `%`.
- A path or a model that the user has to type: `Picker.kt` has lists.
- A sentence for a screen, dictated by a plan or a task.

State
- A spinner without proof of life. A guessed fact.
- A state worded in a screen: `ChatStatus` words it. "Running" for a step that waits for an approval: it says "Needs you".
- An alert for a chat that is on screen, or that stays when it is no longer true. "Done" while a subagent works or a message waits.
- A dialog for a log (`UiLogScreen` is a page), or a failure with no way to try again.

Behavior
- A setting that only looks changed: it applies at once, and goes back when mttyd refuses it. Only effort waits for Apply, because the agent reads the chat again.
- A key typed into an alert, shown in a list, or shown or copied before the screen lock. A key card that says who asks as a fact: it is a claim. A pasted key that blocks Send.
- Our own sign-in form for an agent whose CLI has one: open a terminal.
- A live view that opens by itself or takes touches. A program that plays sound without asking, except the one of the agent.

Motion and speed
- Rows that rise in history, on a switch of the chat or on scroll-back. Only what arrives live rises, once.
- A jump of one frame, more than 25% of a change in one frame, or a pause over 50 ms (`pp motion`, release build).
- Movement with Motion Off, or bounce, slides and rising text with Less.
- A mark that moves while the app is not in front. More than 30 fps for one, except the wave, the spinner and `ShimmerText`.
- Work on the main thread when a screen opens.

Browser (`web/`)
- A token of its own: `web/gen.mjs` makes them from Kotlin.
- An animated width, or a mask or filter on a row. Animate `transform` and `opacity`; only folds may do more.

## Words
Say what the user gets, then stop. A button is one or two words, with a verb. An error says what happened, what is safe, and the one thing to do. Title Case (`uiTitle`) for page titles, buttons, menu items and dialog titles, sentence case for the rest. US spelling.

One name for one thing:

| Say | For | Never |
|---|---|---|
| chat | a conversation with an agent | session, conversation, window |
| agent | Claude Code, Codex and the like | harness |
| subagent | an agent that works for an agent | helper, delegate |
| step | one action of an agent | tool call, tool |
| message box | where you type | composer, input box |
| voice mode | the spoken chat | voice chat |
| folder | a place on disk | workspace |
| project | a git repo | folder, when both are there |
| Ubuntu | the Linux system | distro, Linux system (only for an older Debian, Fedora or Arch) |
| KDE Plasma | the Linux desktop | desktop, as a title |
| server | a program that mtty keeps running | service |
| provider | a company behind an AI API | service |
| image | a photo or picture | picture |
| password | the secret of a backup | passphrase |
| sign in, sign out | an account | log in, connect |
| open, close | a chat, terminal or dialog | wake, sleep, resume |
| stop | a turn, subagent, server or microphone | end |
| end | voice mode | stop |
| quit | the app | close |
| remove | off a list, or an agent uninstalled | delete |
| delete | data gone for good | clear, remove |
| clear | a field or a choice emptied | delete |
| search | chats, logs, a terminal | find |
| Show All, Show Less | a cut list | Show Fewer |
