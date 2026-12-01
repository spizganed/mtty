# mtty design

Theme tokens and rules for UI code. Read the `ui-ux` skill too. Glass is the only style. The Glass values are at the end.

## Base tokens

- `Theme.kt` holds the base schemes and `MeowTheme`; `MeowTheme` wraps every screen in `GlassTheme` (`Glass.kt`), which puts the Glass palette, type and shapes into `MaterialTheme`. Settings, Appearance picks System, OLED, Dark or Light. System is OLED in dark mode and Light in light mode.
- The base scheme picks the Glass palette (`glassPaletteOf` reads its ground) and colours the window and the splash. Its accent is the cat orange `#C88814`; there is no accent choice.
- `LocalAppColors` holds the colours with no Material name: state (ok, warn), diff lines, code tones, and the terminal ground (always dark: the terminal text is white).
- `ChatText` (Theme.kt): Normal or Compact (Settings, Appearance). Compact scales only the text of the chat rows by 0.87; dp sizes and touch targets stay. `ChatStyle`: the chat font, Normal or Monospace.
- `TextSize`, `Space` (2 to 32 dp) and `Corners` (Theme.kt) name every text size, spacing and shape. A screen writes `TextSize.small` and `Corners.large`, never an sp value or `RoundedCornerShape(16.dp)`. Line heights still use sp.
- `.dp` literals remain for sizes (icons, touch targets, widths). Spacing off the scale (6, 10, 14, 18, 20) is a design choice to make one screen at a time.
- Raw colours remain only in `Theme.kt`, `Glass.kt` (`GlassTokens`), `Brands.kt` (brand marks) and the image viewer of `Chat.kt` (black on purpose).

## Rules

- A screen uses `glassPaletteOf()` or `MaterialTheme.colorScheme` (the Glass palette), and writes no literal color. Spacing comes from `GlassTokens` or `Space`.
- Body is 14 sp, secondary text 12 sp. Nothing is under 12 sp.
- Touch targets are 48 dp or more. Run `pp audit` after a UI change.
- Every animation has a role (press, toggle, screen enter, screen exit, list item, dialog). Each role is defined once.
- Every screen has default, pressed, disabled, loading, empty and error states.

## Glass: our values

The Apple pages give no numbers for spacing, radius, size or animation. These are ours (`GlassTokens`, `GlassMotion`):

- Spacing: margin 16 dp, gap 12 dp, row 56 dp or more, hit region 44 dp (Apple). Group radius 26 dp, field radius 16 dp, sheet radius 36 dp. Chats and sessions are separate cards, 6 dp apart (`GlassGroupRow`, `GlassGroup(separate = true)`).
- Bars: the bar is 52 dp, with the back arrow (or the menu button on a top page) at its start and the page buttons at its end. The menu button is part of each bar (`GlassMenuIconButton`), so it moves with the bar. Every bar places it at `MENU_TOP` under the status bar. The title stays in the bar, centred on the screen, with the subtitle under it (`GlassFrame`). No large title. No tab bar: the menu drawer is the navigation.
- Switch 51 x 31 dp, knob 4 dp smaller, 6 dp wider while touched. Alert width up to 300 dp. Activity indicator: the working mark (`WorkingMark.kt`, `GlassSpinner` draws it): 10 embers (7 under 24 dp) on a sphere that tumbles in 3D, each with a comet trail of its last 290 ms; perspective sets the size, depth the alpha, the front embers catch a light rim. One clock of 9.6 s holds whole spins, sways and breaths. The draw phase reads it; a draw allocates nothing. Reduce Motion: one still pose. A state in progress ("Thinking") is a `ShimmerText`: a light band moves over the label.
- Colors: OLED ground 000000, groups 131315; Dark ground 1C1C1E, groups 2C2C2E (iOS elevated dark); Light ground F2F2F7, groups FFFFFF.
  Labels and separators are the iOS label colors. Switch on: system green (30D158 dark, 34C759 light). Accent FF9F0A (dark), C77700 (light).
  Color rule (user, 2026-11-12): orange is "you" and "act now": your bubbles, Send, the main button of a page, "Waiting for you", the cursor and the selection, the selected tab and chip, the check of the choice in use, and what works now (spinner, running tool). Green is done and on: switches, a finished tool, a finished subagent. Red is stop, close and error: Stop, the hold-to-close X, a failed tool, Delete. The rest (agent marks, icons, menus) is white or grey. Text accent (inline code, file names, links in replies): the accent on dark, 9A5C00 on light (4.5:1).
- Motion: a push is a spring with damping 1 and stiffness 300, the old screen moves 30 % aside and dims to 60 %. Press: damping 0.6, stiffness 700. Settle: damping 0.75, stiffness 380. Collapse (a close): a 180 ms tween that speeds up, no overshoot.
  Reduce Motion (system animations off): a cross fade, no slide.
- Glass edge: `glassEdgeBrush`, a gradient over the height (a bright top rim, a faint foot). `glass()` and `GlassDropdownMenu` use it.
- Main buttons: tinted glass (`glassTint`: `glass()` with the accent at `GlassTokens.TINT`), the label in `accentText`. `GlassButton(prominent = true)`, Start Chat and the main button of a card use it. No solid orange capsule.
- Replies of the agent sit in glass bubbles (20 dp corners, label colour at 0.10, up to 94 % width), matching your messages and the thinking text. Copy and Read Aloud sit under a finished reply.
- The message box: one glass card. At rest one line (+, field, mic, send); a focus or a draft grows it, and a row under the field holds +, the model pill (model, effort, the permission mode in the accent, Bypass in red), the mic and send. Only the insets of the field change, so it keeps the focus.
- The menu drawer: a dark see-through panel (`DRAWER_FILL_BLUR`) with the glass edge, over a blurred picture of the screens: when it opens, one snapshot is made 1/8 of its size and box-blurred on the CPU (`blurSnapshot`), then fades in with the slide (`OverlayHost.backdrop`). No blur runs on the GPU per frame (a live render effect cost 11 ms a frame).
- Chat lists (Chats, History) use flat rows, no card per row. A project section header and a folder row show the icon of the project (`ProjectIcon`, a rounded square) when it has one.
- New Chat opens on a home screen (after the Claude app): the agent mark, a greeting for the hour, Quick Start chips, and at the bottom a message box with pills for the folder, the agent and the model (each opens a short picker) and Start. All Options opens the full form.
- Small coloured controls and your chat bubble: a flat tint, no solid fill (`GlassTokens.FILL`). Send and the first answer of a question are the accent at `FILL` with the icon or text in `accentText`; Stop is red at `FILL` with a red icon; your bubble is the accent at `FILL` with label text; a held desktop key is the same. Reply and thinking bubbles are the label colour at 0.10.
- Compact rows (`GlassRow(compact = true)`, `GlassTokens.compactRow` 48 dp): one line of subhead title, one line of caption detail, a 20 dp mark (`compactMark`). The sessions of the menu drawer use them. The marks at the end of a row keep 8 dp apart.
- Keys row (`KeysTray`, `Key`): grey caps (`capColor`) with a glass edge (`GlassTokens.hairline`), `Corners.medium`. A latched key (Ctrl, Alt, Shift on) is the accent at `FILL` with `accentText`.
- Blur (`glass()`, Haze): radius 32 dp on a copy at half size (`GlassTokens.BLUR_SCALE`), no noise. Noise on a smaller copy turns into square blocks when the GPU scales it up; a third of the size showed blocks in the blur too. 120 Hz allows 8.3 ms of GPU time a frame. Measure with `dumpsys gfxinfo <pkg> framestats` after a change to blur or to the number of glass parts. While the phone is hot (thermal status MODERATE or worse, `rememberPhoneHot`) the blur is off and the flat fill shows.
- Chat and terminal switch with "Switch to Terminal" and "Switch to Chat". Both views show the same top bar (`GlassSessionTop`).
- Tool calls (`GlassToolCapsule`, `GlassToolRun`) and background tasks (`GlassShells`): a round badge with the tool icon (`toolIcon`, `GlassTokens.toolBadge`), the name and first argument, then the state (`ToolState`: spinner while it runs, green check when done, red mark on an error) and a chevron that turns. Open, every argument and the result sit in an inset box (`ToolInset`: the content colour at `GlassTokens.INSET`, `Corners.medium`). Each background task is its own card. A Read of a picture (`pictureOf`) starts open and shows the picture; closed, it shows a 28 dp thumbnail (`ToolThumb`, `GlassTokens.toolThumb`), and a closed run of steps shows up to 3. A tap on a thumbnail opens the image viewer.
- Press: a row or a menu item shows a wash of the label colour at once on a touch (`GlassPressIndication`, `GlassTokens.PRESS_ALPHA`), holds it at least 120 ms, and fades it out in `Motion.SMALL`. `GlassTheme` makes it the `LocalIndication`, so every `clickable` gets it. Buttons, pills and cards also sink while pressed (`pressScale`, first in the modifier chain, `GlassMotion.press` spring): round buttons to 0.9 (`PRESS_BUTTON`), pills to 0.96 (`PRESS_PILL`), cards to 0.98 (`PRESS_CARD`). Reduce Motion: no sink.
- Buttons under a row (`RowAction`, `GlassButton(small = true)`): 32 dp high (`GlassTokens.smallButton`), footnote semibold text, a 16 dp icon; the touch area stays 48 dp. Show only the actions that can do something now (no Update on the newest version).
- Labels: short verbs and nouns ("Terminal", "Sign In", "Search Files"). No "the" in a button or menu item.
- Popup menus: `GlassDropdownMenu` (group radius, glass tint over the group fill at `GlassTokens.POPUP_ALPHA`, glass edge; a popup is its own window, so it has no blur), with `GlassMenuItem` rows: subhead text, a 20 dp icon, the hit height, 8 dp under the button that opens it. No plain Material `DropdownMenu`. Alerts (`GlassAlert`) use the same see-through fill and edge. A choice of a few items is an alert, not a full screen page.
- Gestures: a swipe to the right opens the menu drawer (`drawerSwipe`). A new gesture reads its events after the children and needs a clear direction and distance, so it never fires by accident.
- Timers: tabular digits (`fontFeatureSettings = "tnum"`), the secondary colour, at the end of the row.
- Icons: Material rounded, grey (red on a destructive item). Each menu item (`GlassMenuItem`), each row that opens a page or acts (`GlassRow` with a chevron, `GlassActionRow`) and each row button (`GlassButton`) has one at the start. A row that only shows a value or a state has none. All rows of one group have an icon, or none has.
- Text: title-style capitals for titles, section headers, buttons and menu items (Apple); sentence case for detail lines and footers. Names (files, models, chats) keep their spelling.

## One family

Every row, pill and button of the app comes from `GlassKit.kt` and `Glass.kt`. A screen does not draw its own. `scripts/ui-lint.sh` (run by `scripts/docs-lint.sh`) fails on `ModalBottomSheet(`, the Material `TextButton(`, the Material `OutlinedTextField` import and a literal `fontSize = ` outside the shared files.

- Rows: `GlassRow` (title, detail, value, chevron, `leading` and `trailing` slots, `compact` for the drawer, `mono` for a command), `GlassActionRow`, `GlassToggleRow`, `GlassChoiceRow`, `GlassExpandRow`, `GlassInfoRow` (a status pill, facts, small buttons, a More menu), `GlassGroupRow` (a flat chat row). All share `GlassTokens.rowHeight`, `rowPad`, `margin`, `rowIcon` (24 dp) and `rowChevron` (22 dp). Title is `body`, detail is `footnote` in the secondary colour. A private row is built on one of these with slots.
- Groups: a list that people scan (files, git changes, processes) uses `GlassGroup(flat = true)`: flat rows on the ground, as Chats and History. Settings and forms use the filled group.
- Pills: `GlassPill` shows a status or fact and does not react (`caption1`, 14 dp icon in `PillTone`). `GlassPickPill` is a tap target (`footnote`, `smallButton` high, `pillIcon` 16 dp, 48 dp touch area): the folder, agent and model pills, a branch, an attachment, a suggestion. `GlassChip` is a choice chip or a chat tab; it names a thing, so its label keeps its spelling.
- Buttons: `GlassButton` (grey, `prominent` for the one main action, `destructive`, `small` under a row, `copy = false` for a label that is a name or an agent's own words), `GlassIconButton` (round), `GlassAlertButton` (in an alert), `GlassMenuButton` with `GlassMenuItem` rows (a popup menu), `RowMoreButton` (the More button at the end of a row).
- A tap target that acts is one of these, not a `Text` with `clickable`. Left on purpose: the keys of the keys row and the Desktop pad, the diff line and its fold bar, the tool call capsules, the image viewer buttons, the chart bars, the code box of the sign-in sheet, the file path bar, the slash command chips (two lines), the form options of an agent question (two lines, a tint when picked), the background tasks pill (it sits on a glass layer).
- Text: title-style capitals for titles, section headers, buttons and menu items; sentence case for detail lines, footers and status pills. `glassTitle` does this inside `GlassRow`, `GlassButton`, `GlassActionRow`, `GlassAlertButton` and `GlassGroup`; `GlassMenuItem` does not, so write its label in title case. Names (files, models, chats, agent options) pass `copy = false`.
