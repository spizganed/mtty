# MeowTTY design

Rules for every screen. Read the `ui-ux` skill too. Values are for Material 3 on Android.

## Now

- `Theme.kt` holds the schemes and `MeowTheme`. Settings, Appearance picks System, OLED, Dark or Light, and any accent colour. System is OLED in dark mode and Light in light mode.
- OLED: black ground, near-black surfaces (`#111312`, `#232627`), warm white text (`#E8E4DE`). Dark: grey ground `#17191A`. Light: warm white ground `#F6F4F1`, white surfaces. The default accent is the cat orange `#C88814`.
- The accent moves toward white or black until it has 3:1 contrast on the ground. `onPrimary` is black or white, the one that reads better.
- `LocalAppColors` holds the colours with no Material name: state (ok, warn), diff lines, code tones, and the terminal ground (always dark: the terminal text is white).
- The splash theme XML has one style for each theme (`Theme.MeowTTY.*`); the app sets the one for the next start with `setSplashScreenTheme`.
- `SettingsCard` (Screens.kt) groups related settings on the surface colour.
- `ChatText` (Theme.kt): Normal or Compact (Settings, Appearance). Compact scales only the text of the chat rows by 0.87; dp sizes and touch targets stay.
- `TextSize` (Theme.kt) names every text size: caption 12, small 13, body 14, reading 15 (chat), title 16, heading 17, brand 20, code 24. A screen writes `fontSize = TextSize.small`, never an sp value. Line heights still use sp values.
- `Space` (Theme.kt) names the spacing scale: xxs 2, xs 4, sm 8, md 12, lg 16, xl 24, xxl 32. Padding, gaps and spacers use it.
- `Corners` (Theme.kt) names the shapes: small 8, medium 12, large 16, extraLarge 24, pill. A screen writes `Corners.large`, never `RoundedCornerShape(16.dp)`.
- `Outline.picked` (Theme.kt, 2 dp): a picked choice (`Chip`, option rows of the model sheet) keeps the fill of the others and gets an accent outline. No fill change, no disc behind a brand mark: brand colours stay visible on any accent.
- 554 `.dp` literals remain in app code (2026-11-10). Most are sizes (icons, touch targets, widths). Some are spacing off the scale (6, 10, 14, 18, 20): each one is a design choice to make, one screen at a time.
- Raw colours remain only in `Theme.kt`, `Brands.kt` (brand marks) and the image viewer of `Chat.kt` (black on purpose).

## Rules

- A screen uses `MaterialTheme.colorScheme`, `MaterialTheme.typography` and `MaterialTheme.shapes`. It writes no literal color.
- Spacing comes from the `Space` scale (2 to 32 dp).
- Type comes from the theme styles. Body is 14 sp. Secondary text is 12 sp. Nothing is under 12 sp.
- Touch targets are 48 dp or more. Run `pp audit` after a UI change.
- Every animation has a role (press, toggle, screen enter, screen exit, list item, dialog). Each role is defined once.
- Every screen has default, pressed, disabled, loading, empty and error states.

## Plan

Done (2026-10-31): colour, `TextSize`, `Space` and `Corners`; the spacing and shape swap; OLED, Dark and Light with a System choice; any accent colour from a hex field, presets or sliders.

Open:
1. Add dynamic colour (Android 12 and up) as an option.
2. A Material `Typography` and `Shapes` in `MaterialTheme(...)`.

## Open decision

Pick the look: dense and terminal-like, or softer and friendlier. The code gives no answer. Write the choice here.

## Glass: our values

The Apple pages (`docs/APPLE-HIG.md`) give no spacing, radius, size or animation numbers. These are ours, in `GlassTokens` and `GlassMotion`:

- Spacing: margin 16 dp, gap 12 dp, row 56 dp or more, hit region 44 dp (Apple). Group radius 20 dp, field radius 12 dp.
- Bars: the small-title bar 52 dp; the tab bar 80 dp with its padding. The large title (34 sp, Apple) scrolls under the bar.
- Switch 51 x 31 dp, knob 4 dp smaller, 6 dp wider while touched. Alert width up to 300 dp. Activity indicator: 8 spokes, 800 ms a turn.
- Colors: OLED ground 000000, groups 131315; Dark ground 1C1C1E, groups 2C2C2E (iOS elevated dark); Light ground F2F2F7, groups FFFFFF.
  Labels and separators are the iOS label colors. Switch on: system green (30D158 dark, 34C759 light). Accent FF9F0A (dark), C77700 (light).
  Color rule (user, 2026-11-12): orange is "you" and "act now": your bubbles, Send, the main button of a page, "Waiting for you", the cursor and the selection, the selected tab and chip, the check of the choice in use, and what works now (spinner, running tool). Green is done and on: switches, a finished tool, a finished subagent. Red is stop, close and error: Stop, the hold-to-close X, a failed tool, Delete. The rest (agent marks, icons, menus) is white or grey. Text accent (inline code, file names, links in replies): the accent on dark, 9A5C00 on light (4.5:1).
- Motion: a push is a spring with damping 1 and stiffness 300, the old screen moves 30 % aside and dims to 60 %. Press: damping 0.6, stiffness 700. Settle: damping 0.75, stiffness 380. Collapse (a close): a 180 ms tween that speeds up, no overshoot.
  Reduce Motion (system animations off): a cross fade, no slide.
- Text: title-style capitals for titles, section headers, buttons and menu items (Apple); sentence case for detail lines and footers. Names (files, models, chats) keep their spelling.
