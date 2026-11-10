# Liquid Glass: what Apple says

Source: the pages of Apple on developer.apple.com, read on 2026-11-09: "Adopting Liquid Glass", "Applying Liquid Glass to custom views" (SwiftUI), and the Human Interface Guidelines (HIG) pages Materials, Color, Accessibility, Motion, Toolbars, Tab bars and Sheets.
Part A holds only what those pages say. Part B is our own plan and is marked as such. Do not read Part B as Apple advice.
Plan of the user (2026-11-09): Liquid Glass is a second style of the app. Built 2026-11-10 as the switch Settings, Appearance, Style (Chats, chat, New chat sheet, History, Files). Settings and other screens stay Classic.

## Part A: the Apple specification

### The idea

- Liquid Glass is a material. It combines the optical properties of glass with a sense of fluidity. It blurs the content behind it, reflects color and light of the surroundings, and reacts to touch and pointer in real time.
- It forms a distinct functional layer for controls and navigation (tab bars, sidebars, toolbars). This layer floats above the content layer. Content scrolls and peeks through from beneath it.
- The goals are hierarchy, harmony and consistency. The material brings attention to the content under it.

### The 6 rules that matter most

1. **Content layer has no glass.** Do not use Liquid Glass in the content layer. Use standard materials for app backgrounds and content. One exception: controls in the content layer, such as sliders and toggles, can take the effect.
2. **Use it sparingly on custom controls.** Limit it to the most important functional elements. Too many glass controls distract from the content.
3. **Two variants.** `regular` blurs and adjusts the luminosity of the background, so text stays legible. Most system parts use it. `clear` is highly translucent. Use clear only over visually rich backgrounds, such as photos and video.
4. **Dimming for clear glass.** If the content under clear glass is bright, consider a dark dimming layer of 35 % opacity. If the content is dark enough, no dimming layer is needed.
5. **Color is rare.** Glass has no color of its own: it takes the color of the content behind it. Color is for emphasis, such as a primary action or a status. Put the color on the background of the control, not on its symbol or text. Do not color the background of many controls.
6. **No custom backgrounds on bars.** Remove custom backgrounds, effects and overlays from tab bars, toolbars and split views. They interfere with the glass and with the scroll edge effect.

### Parts of the interface

- **Controls.** The knob of a slider or toggle turns into glass while the person touches it. Buttons morph into menus and popovers. The shape of the hardware sets the curvature: controls are rounder. Controls have an extra-large size option for more room for labels. Use standard spacing. Do not crowd glass elements or put them on top of each other.
- **Concentric shapes.** Nested elements use rounded shapes that are concentric with their container (controls in bars, sheets, popovers, windows). A custom component in a bar needs a corner radius that is concentric with the bar.
- **Scroll edge effect.** A scroll view can blur and fade the content that scrolls under a bar. This keeps controls legible. System bars have it by default. A custom bar needs the effect added.
- **Navigation.** Tab bars and sidebars float in the glass layer. A clear separation between navigation and content is more important than before. A tab bar can shrink when the person scrolls down and grow when the person scrolls up (an option). A tab bar can turn into a sidebar on wide screens.
- **Background extension.** A mirrored and blurred copy of the adjacent content makes the content look like it runs under a sidebar or inspector. This gives an edge-to-edge look without real content under the panel.
- **Menus and toolbars.** Menu items for common actions have icons. The top actions of a context menu match the swipe actions of the same item. Group toolbar items that do similar work. Prefer icons to text for common actions, and never mix text and icons in items that share one background. Every icon has an accessibility label. Hide a whole toolbar item, never only its view.
- **Sheets.** A sheet has a larger corner radius. A half sheet is inset from the screen edge, so content peeks through. When it grows to full height it becomes more opaque, to keep the focus on the task. Keep content away from the rounder corners. Do not add a custom visual effect view to the background of a sheet or popover. An action sheet starts at the element that opened it, not at the bottom edge.
- **Lists, tables, forms.** Larger row height and padding. Larger corner radius for sections. Section headers use title-style capitals, not all capitals.
- **Search.** On iOS the search field slides up when the keyboard opens. A search tab sits at the trailing end of the tab bar.
- **App icon.** Layers (foreground, middle, background). The system adds reflection, refraction, shadow, blur and highlights. Variants: default (light), dark, clear and tinted. The system applies the mask.

### Standard materials (the content layer)

- iOS has 4 standard materials: ultra-thin, thin, regular (the default) and thick. Thicker is more opaque and gives better contrast for fine text. Thinner is more translucent and keeps the context visible.
- Choose a material by its meaning, not by the color it gives. System settings can change the look.
- Use vibrant colors on top of a material. Labels have 4 levels of vibrancy: label (default), secondaryLabel, tertiaryLabel, quaternaryLabel. Do not use quaternary on thin and ultra-thin materials: the contrast is too low. Fills have 3 levels: fill, secondaryFill, tertiaryFill. A separator has 1 level.

### Color, accessibility and motion

- Glass in small elements (toolbars, tab bars) adapts between a light and a dark look to the content below. Its symbols and text are monochrome by default: darker over light content, lighter over dark content. In large elements (sidebars) glass is more opaque, for legibility over complex backgrounds.
- Over colorful backgrounds prefer a monochrome toolbar and tab bar, or an accent color that differs enough from the content. Do not use a similar color for tab or toolbar labels and for the content behind them. The resting state of scrollable content (the top of a screen) must stay legible.
- Every color needs a light, a dark and an increased contrast variant. Prefer system colors: they adapt.
- Meet the minimum contrast standards (WCAG or APCA). If the default does not, give a higher contrast scheme when Increase Contrast is on.
- People can choose a preferred look for glass in the device settings, and turn on Reduce Transparency and Reduce Motion. These settings remove or change effects. Test custom elements, colors and animations with them. With Reduce Motion, reduce automatic and repeated animations: zoom, scale, peripheral motion.
- Motion: glass reacts to direct touch with more emphasis and to a trackpad with less.

### How Apple builds it (SwiftUI, for reference)

- `glassEffect(_:in:)`: default is the `regular` variant in a `Capsule`. Other shapes (`rect(cornerRadius:)`, `Circle`) fit larger parts. `.tint(color)` suggests prominence. `.interactive()` makes a part react to touch.
- `GlassEffectContainer(spacing:)`: put many glass views in one container. It gives the best rendering speed. It also lets shapes blend and morph into each other. A larger spacing makes shapes merge sooner. A spacing larger than the inner layout spacing makes them blend at rest.
- Apply `glassEffect` after the other modifiers that change the look of the view.
- Standard button styles give the look with no custom effect. Performance: profile on every platform.
- `UIDesignRequiresCompatibility` keeps the old look when an app builds with the new SDK.

## Part B: our plan (not Apple advice)

**Facts about our code (checked on 2026-11-09).** `docs/DESIGN.md` and the theme tokens (`Space`, `Corners`, `Motion`, `TextSize`, colors) hold the style of the app. A second style means a second set of tokens, not new screens.

**What maps to Android.**
- Blur of the content behind a surface: `RenderEffect` or `Modifier.blur` need Android 12 (API 31) or newer. Blur of what is behind a window needs a window blur flag. Real refraction has no standard Android API: we draw an approximation (blur, a light edge, a soft highlight, a thin border). Test the cost on the Nothing Phone 3a.
- A flat fallback (solid surface with the same shape) for older Android and for Reduce Transparency. Android has no system "Reduce Transparency" switch: the app needs its own setting. Android Remove animations maps to Reduce Motion.
- Only the functional layer gets glass: the top bar, the drawer, the key row, the chat input, the pills and sheets. Chat bubbles, cards of the content and the terminal stay in the content layer.

**Rules we take from Part A.** Rules 1, 2, 5 and 6 above. Concentric corners (one radius token from the container radius minus the padding). Scroll edge effect under the top bar and the chat input. A half-sheet that gets opaque at full height. Title-style section headers. An icon plus an accessibility label for every toolbar action.

**Test first (the user wants this before more work).**
1. Style switch in Settings, Appearance: "Classic" (default) and "Glass". A token set for each. Nothing else changes.
2. Glass for 2 screens: New chat and the drawer. Compare on the Dev app on the hidden display: legibility (`pp texts`, a screenshot in light and dark), speed (frame time while a chat streams), and battery heat after 10 minutes.
3. Decide with the result. If blur costs too much, keep the flat fallback as the Glass style (translucent surfaces and the concentric shapes only).

**Decided (2026-11-10).** The system font (no SF Pro, no Inter). Blur with the Haze library 1.7.1 (version 2.x has another API). Accent orange only on the one prominent button and on "Waiting for you"; glass symbols and labels use the label color. Black ground in Dark Mode. The blur works (seen on the tab bar, the title and the composer in the Dev app).

**Speed (measured 2026-11-10, Dev app, `dumpsys gfxinfo`, hidden display, a chat of 70 list items).** Scrolling the chat: blur on has a median frame of 16 ms and GPU 10 ms; blur off has 12 ms and GPU 7 ms. So the blur costs about 3 ms of GPU for each frame. Streaming a long reply: the same either way (90th percentile 23 ms), so Markdown and layout cost more than the blur. Both are inside the 16.6 ms of a 60 Hz screen. Not measured: a 120 Hz screen (budget 8.3 ms) and heat. Settings, Appearance has the switch "Glass blur" (flat fill when off).

**Ideas for the Classic style too.** The scroll edge effect under the bars, concentric corners, title-style headers, a color rule (accent on the background of the one primary action only), and a half sheet that gets opaque at full height.
