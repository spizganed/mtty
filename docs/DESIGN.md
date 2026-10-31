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
- No shape or spacing tokens yet. Screens write `.dp` values by hand (about 460, most in `Screens.kt`, `MainActivity.kt` and `Chat.kt`).
- Raw colours remain only in `Theme.kt`, `Brands.kt` (brand marks) and the image viewer of `Chat.kt` (black on purpose).

## Rules

- A screen uses `MaterialTheme.colorScheme`, `MaterialTheme.typography` and `MaterialTheme.shapes`. It writes no literal color.
- Spacing comes from one scale: 4, 8, 12, 16, 24, 32 dp.
- Type comes from the theme styles. Body is 14 sp. Secondary text is 12 sp. Nothing is under 12 sp.
- Touch targets are 48 dp or more. Run `pp audit` after a UI change.
- Every animation has a role (press, toggle, screen enter, screen exit, list item, dialog). Each role is defined once.
- Every screen has default, pressed, disabled, loading, empty and error states.

## Plan

Do the steps in order. Each step changes no screen look until the last one.

1. Done for colour (2026-10-31). Still to add to `Theme.kt`: `Typography`, `Shapes` and a `Spacing` object. Set them in `MaterialTheme(...)` in `MainActivity` and `BubbleActivity`.
2. Replace the `sp` and `dp` literals in screens with the tokens, one file at a time. Check each file with `pp compare` against a shot taken before.
3. Done (2026-10-31): OLED, Dark and Light, with a System choice.
4. Add dynamic color (Android 12 and up) as an option.
5. Done (2026-10-31): any accent from a hex field, presets or hue, saturation and brightness sliders.

## Open decision

Pick the look before step 5: dense and terminal-like, or softer and friendlier. The code gives no answer. Write the choice here.
