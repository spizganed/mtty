# Liquid Glass

What Apple says about Liquid Glass (Part A, from "Adopting Liquid Glass", "Applying Liquid Glass to custom views" and the HIG pages Materials, Color, Accessibility, Motion, Toolbars, Tab bars, Sheets) and how MeowTTY maps it to Android (Part B, our own plan, not Apple advice). Liquid Glass is the Glass style (Settings, Appearance, Style), the default. Every screen has a Glass layout (`docs/ARCHITECTURE.md`).

## Part A: the Apple specification

Liquid Glass is a material: it blurs the content behind it, reflects color and light, and reacts to touch. It forms a functional layer for controls and navigation (tab bars, toolbars) that floats above the content layer.

**The 6 rules that matter most**

1. **No glass in the content layer.** Use standard materials for backgrounds and content. Exception: controls in the content layer, such as sliders and toggles.
2. **Use it sparingly on custom controls**, only on the most important functional elements.
3. **Two variants.** `regular` blurs and adjusts the luminosity, so text stays legible (most parts). `clear` is highly translucent: use it only over visually rich backgrounds (photo, video), with a 35 % dark dimming layer when the content is bright.
4. **Color is rare.** Glass takes the color of the content behind it. Use color for emphasis (a primary action, a status), on the background of the control, not on its symbol or text. Do not color the background of many controls.
5. **No custom backgrounds on bars.** Remove custom backgrounds, effects and overlays from tab bars, toolbars and split views.
6. Keep content away from the glass layer's edges: the layer must not crowd or overlap other glass elements.

**Parts of the interface**

- **Concentric shapes.** Nested elements use rounded shapes concentric with their container. A custom component in a bar needs a corner radius concentric with the bar.
- **Scroll edge effect.** The content that scrolls under a bar blurs and fades. System bars have it; a custom bar needs it added.
- **Navigation.** Tab bars float in the glass layer and can shrink when scrolling down and grow when scrolling up. A clear separation between navigation and content matters.
- **Menus and toolbars.** Menu items for common actions have icons. Group toolbar items that do similar work. Prefer icons to text, and never mix text and icons in items that share one background. Every icon has an accessibility label.
- **Sheets.** A larger corner radius. A half sheet is inset from the screen edge; at full height it becomes more opaque. Keep content away from the rounder corners. No custom visual effect view behind a sheet or popover.
- **Lists, tables, forms.** Larger row height and padding, larger section corner radius. Section headers use title-style capitals, not all capitals.
- **Search.** The search field slides up when the keyboard opens. A search tab sits at the trailing end of the tab bar.

**Standard materials (the content layer).** 4 materials: ultra-thin, thin, regular (default), thick. Thicker is more opaque with better contrast; thinner keeps more context. Choose by meaning. Labels have 4 vibrancy levels (label, secondary, tertiary, quaternary): do not use quaternary on thin and ultra-thin materials.

**Color, accessibility and motion**

- Glass in small elements adapts between light and dark to the content below. Its symbols and text are monochrome by default. Large elements (sidebars) are more opaque.
- Over colorful backgrounds prefer a monochrome toolbar and tab bar, or an accent that differs enough from the content. The resting state of scrollable content must stay legible.
- Every color needs a light, a dark and an increased contrast variant. Meet WCAG or APCA minimum contrast; give a higher contrast scheme when Increase Contrast is on.
- Test custom elements, colors and animations with Reduce Transparency and Reduce Motion on. With Reduce Motion, reduce automatic and repeated animation.

## Part B: our plan

`docs/DESIGN.md` and the theme tokens (`Space`, `Corners`, `Motion`, `TextSize`, colors) hold the style. A second style means a second set of tokens, not new screens.

**Android mapping**
- Blur (`RenderEffect`, `Modifier.blur`) needs Android 12 (API 31). Real refraction has no standard API: we draw an approximation (blur, light edge, soft highlight, thin border).
- A flat fallback (solid surface, same shape) for older Android and for reduced transparency. Android has no system switch for it, so the app has its own setting ("Glass blur" in Settings, Appearance). Android Remove animations maps to Reduce Motion.
- Only the functional layer gets glass: top bar, drawer, key row, chat input, pills and sheets. Chat bubbles, content cards and the terminal stay in the content layer.

**Rules we take from Part A**: rules 1, 2, 4 and 5. Concentric corners (one radius token: container radius minus padding). Scroll edge effect under the top bar and the chat input. A half sheet that gets opaque at full height. Title-style section headers. An icon plus an accessibility label for every toolbar action.

**Decided**: the system font (no SF Pro, no Inter). Blur with the Haze library 1.7.1 (2.x has another API). Accent orange only on the one prominent button and on "Waiting for you"; glass symbols and labels use the label color. Black ground in Dark Mode.

**Speed** (Dev app, `dumpsys gfxinfo`, hidden display, a chat of 70 items): blur costs about 3 ms of GPU per frame when scrolling (median frame 16 ms on, 12 ms off). Streaming a long reply costs the same either way, so Markdown and layout cost more than blur. Both fit the 16.6 ms of 60 Hz. Not measured: 120 Hz (8.3 ms) and heat.

**Ideas for the Classic style too**: scroll edge effect under the bars, concentric corners, title-style headers, accent only on the one primary action, a half sheet that gets opaque at full height.
