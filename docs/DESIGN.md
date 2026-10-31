# MeowTTY design

Rules for every screen. Read the `ui-ux` skill too. Values are for Material 3 on Android.

## Now

- One dark color scheme: `Colors` in `MainActivity.kt`. Screens read it through `MaterialTheme.colorScheme`.
- Palette: near-black surfaces (`#111312`, `#232627`), warm white text (`#E8E4DE`), orange accent (`#C88814`), error red (`#FF6B6B`). The cat art in `art/` gives these colors.
- No light scheme. No typography, shape or spacing tokens. Screens write `13.sp`, `12.sp` and `.dp` values by hand (about 200 `sp` and 460 `dp` literals, most in `Screens.kt`, `MainActivity.kt` and `Chat.kt`).
- A few raw `Color(0x...)` values remain in `MainActivity.kt`, `Chat.kt`, `Highlight.kt` and `Brands.kt`. About 20 `Color.Black` and `Color.White` values set backgrounds directly.

## Rules

- A screen uses `MaterialTheme.colorScheme`, `MaterialTheme.typography` and `MaterialTheme.shapes`. It writes no literal color.
- Spacing comes from one scale: 4, 8, 12, 16, 24, 32 dp.
- Type comes from the theme styles. Body is 14 sp. Secondary text is 12 sp. Nothing is under 12 sp.
- Touch targets are 48 dp or more. Run `pp audit` after a UI change.
- Every animation has a role (press, toggle, screen enter, screen exit, list item, dialog). Each role is defined once.
- Every screen has default, pressed, disabled, loading, empty and error states.

## Plan

Do the steps in order. Each step changes no screen look until the last one.

1. Add `Theme.kt`: move `Colors` there, and add `Typography`, `Shapes` and a `Spacing` object. Set them in `MaterialTheme(...)` in `MainActivity` and `BubbleActivity`.
2. Replace the `sp` and `dp` literals in screens with the tokens, one file at a time. Check each file with `pp compare` against a shot taken before.
3. Add three schemes: OLED (the current look), Dark (grey surfaces) and Light, and a setting with System, OLED, Dark and Light. Test it with `pp states`.
4. Add dynamic color (Android 12 and up) as an option.
5. Add an accent setting. Keep the cat orange as the default.

## Open decision

Pick the look before step 5: dense and terminal-like, or softer and friendlier. The code gives no answer. Write the choice here.
