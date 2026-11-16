# Apple Human Interface Guidelines: the rules for a phone app

This is a reference for the Glass style. It is for developers who write UI.
Source: the Human Interface Guidelines (HIG) pages of Apple on developer.apple.com: Layout, Typography, Color, Dark Mode, Accessibility, Motion, Materials, SF Symbols, Gestures, Buttons, Toolbars, Tab bars, Sheets, Alerts, Action sheets, Menus, Context menus, Lists and tables, Text fields, Toggles, Segmented controls, Scroll views, Search fields, Progress indicators.
This file keeps the rules that apply to iPhone (iOS). It leaves out macOS, tvOS, visionOS and watchOS. Numbers are the numbers of Apple. For glass and materials read `docs/LIQUID-GLASS.md`.
The user decided: the page of Apple is the final rule for the Glass style. A part of this file marked "Our note" is not Apple.

## Layout

- Put the most important content near the top and the leading side. Align items. Indent to show a child. Group related items with space, a container shape or a separator.
- Use progressive disclosure: show less at first (menus, nested views, scrollable sections).
- Separate controls from content with Liquid Glass and a scroll edge effect. Do not put a solid or semi-opaque color behind controls. Extend full-screen background content under bars (also sidebars).
- Respect safe areas and margins. A safe area is the part of the window that a bar, a status bar or hardware (the Dynamic Island) does not cover.
- Decide the layout by size class (compact or regular, for width and for height), not by device type or orientation. Keep the same functions at every size. A wide layout can turn a tab bar into a sidebar.
- Support Dynamic Type: a layout must grow with the text size. Adjacent items can stack. Rows grow in height. Fewer columns at large sizes.
- Test the smallest and the largest layout, other text sizes and other languages (also right-to-left).

## Typography

- System font: SF Pro. The serif family New York is optional. Use few typefaces.
- iOS default text size 17 pt, minimum 11 pt. Avoid the light weights (Ultralight, Thin, Light). Prefer Regular, Medium, Semibold, Bold.
- Text styles at the default size (Large). Format: size / leading, in points.

| Style | Weight | Size / leading | Emphasized |
| --- | --- | --- | --- |
| Large Title | Regular | 34 / 41 | Bold |
| Title 1 | Regular | 28 / 34 | Bold |
| Title 2 | Regular | 22 / 28 | Bold |
| Title 3 | Regular | 20 / 25 | Semibold |
| Headline | Semibold | 17 / 22 | Semibold |
| Body | Regular | 17 / 22 | Semibold |
| Callout | Regular | 16 / 21 | Semibold |
| Subhead | Regular | 15 / 20 | Semibold |
| Footnote | Regular | 13 / 18 | Semibold |
| Caption 1 | Regular | 12 / 16 | Semibold |
| Caption 2 | Regular | 11 / 13 | Semibold |

- The sizes change with the Dynamic Type setting (xSmall to xxxLarge, and larger accessibility sizes). Example: Body is 14 pt at xSmall, 15 pt at Small.
- Show hierarchy with weight, size and color. At larger text sizes keep the hierarchy. Do not enlarge everything: the content that matters grows first.
- Keep truncation low at large sizes. Do not truncate text in a scroll area unless a second view shows the rest.
- Icons that carry meaning grow with the text. SF Symbols do this by themselves.

## Color and Dark Mode

- Use system colors: they adapt to light, dark and Increase Contrast. Every custom color needs a light, a dark and an increased contrast variant.
- Contrast (accessibility page): text up to 17 pt needs 4.5:1 (all weights). Text of 18 pt needs 3:1. Bold text needs 3:1. Aim for 7:1 for small custom text. No pair of colors below 4.5:1.
- Use color to show meaning, not as decoration. Do not use color as the only way to show something.
- Dark Mode: dimmer backgrounds, brighter foreground. iOS has two sets of backgrounds (base and elevated) to show depth when one dark layer sits above another. Prefer the system background colors. Soften a white background in Dark Mode.
- Avoid an app-specific appearance setting: follow the system. In rare cases an app can be dark only.
- Use the system label colors for text. Use system views for text fields and text views.
- Our note: the user decided (2026-11-10) that both styles keep the theme picker: OLED black, Dark, Light and System. System follows the phone, as Apple says.

## Accessibility, touch and gestures

- A hit region is at least 44 x 44 pt on iOS (smallest allowed 28 x 28 pt). Add about 12 pt of padding around an element with a bezel and about 24 pt around an element without one.
- Every control has an accessibility label, also an icon. Support VoiceOver, Voice Control, Dynamic Type, Increase Contrast and Reduce Motion.
- Reduce Motion: reduce automatic and repeated animation (zoom, scale, motion at the edge). Avoid fast flashing.
- Give more than one way to do a task. Do not rely on a custom gesture alone. Use standard gestures (tap, swipe, drag, touch and hold, double tap, pinch, rotate) in the usual way. Do not conflict with system gestures (edge swipes).
- Respond at once. Show when a gesture is not available. A custom button always has a press state.

## Motion

- Add motion with a purpose. It must support the experience and not overshadow it.
- Feedback motion follows the gesture. Keep it short and exact. Avoid motion for actions that happen very often.

## Components

**Buttons.** A button starts an action at once. Use a prominent style for the most likely action in a view. Use style, not size, to mark the preferred choice. The primary role goes to the likely choice, never to a destructive one. Text starts with a verb ("Add to Cart"). Use a familiar icon for a familiar action. A button can show an activity indicator while an action takes time. Do not use a similar color for a label and the content layer behind it.

**Tab bars.** A tab bar moves between top-level sections. It does not hold actions. Keep it visible when people move between sections. Use as many tabs as needed, but few. Do not disable or hide a tab, even when its content is empty. Give every tab a label (and a symbol). A badge shows critical information only. On iPhone the bar floats at the bottom, and it can shrink while scrolling. A search tab sits at the trailing end.

**Toolbars.** A toolbar holds commands, navigation and search for the content in the view. Choose items with care. Put the extras in a More menu. Reduce backgrounds and tinted controls. Prefer symbols without borders. The prominent style is for the key action (Done, Submit). Group items by function and use. Keep text buttons apart from icon buttons. Use the standard Back and Close buttons. A title says what the view is, not the app name. iOS: only the most important items in the main area; a large title helps orientation.

**Sheets.** A sheet is for a task with a small scope that belongs to the current context. One sheet at a time from the main interface. Use another pattern for long or complex flows. A nonmodal view fits extra items that affect the main task. Buttons: Cancel (or Close) leaves with no save; Done ends after the task; Back goes a step up. Never show all three. Cancel sits at the leading edge of the top toolbar. A resizable sheet has a grabber, a medium detent on iPhone and a large detent, and a swipe down dismisses it.

**Alerts.** An alert gives critical information that people need now. Do not use it only to inform, for common undoable actions, or at app start. A title, optional text, and up to 3 buttons. The title says what happened and why, not just "Error". Button titles are 1 or 2 words, start with a verb, use "Cancel" to cancel. Avoid "OK" except in a purely informational alert. Mark a destructive action with the destructive style, and add Cancel. Avoid an alert that scrolls.

**Action sheets.** Use an action sheet, not an alert, for choices about an action the person started. Short titles. A message only if needed. Make destructive choices prominent. Include Cancel when data can be lost. Avoid a sheet that scrolls.

**Menus and context menus.** A menu is a compact list of commands. Labels use title-style capitals, no articles, an ellipsis when more input follows. Put frequent items first and group related items. Show unavailable items dimmed in a menu, but hide them in a context menu. One level of submenu. Use icons sparingly, the same way inside one group. A checkmark shows an attribute that is on. A context menu is hidden by default, so every item must also exist in the main interface. Aim for few items. Warn before an item that destroys data. A context menu can show a preview.

**Lists and tables.** Prefer text. Keep text short. Give feedback when a row is selected. Let people edit when it makes sense. Use an info button only to show more about a row. Do not add an index to a table that has controls at the trailing end of the rows.

**Text fields.** A text field takes a small piece of text. Show a hint (placeholder) of its purpose. Use a secure field for private data. Match the size to the expected text. Space several fields evenly. Validate when it helps. Show the matching keyboard type. iOS: a Clear button at the trailing end.

**Toggles.** A toggle chooses between two opposite states. Say clearly what it affects. The two states look clearly different. iOS: use the switch only in a list row. Outside a list, use a button that acts as a toggle. Change the default switch color only if needed.

**Segmented controls.** A linear set of equal-width segments with one choice. Use it for closely related choices or subviews. Keep the segment count low. Use only text or only images in one control. Labels are nouns.

**Scroll views.** Support the default scroll gestures. Make it clear that content scrolls. No scroll view in a scroll view of the same direction. Scroll by itself only as much as needed. Use one scroll edge effect for each view, and only when a scroll view is behind floating elements. Prefer the automatic style.

**Search.** A search field has a search icon, a clear button and a placeholder. Start searching as the person types when possible. iOS entry points: a search tab, a field or button in a toolbar (bottom if there is room, top when the bottom must stay free), or an inline field above the list. Scope bars and tokens narrow a search.

**Progress indicators.** Prefer determinate (a known duration). Keep it moving. Switch from indeterminate to determinate when you can. Keep it in a consistent place. Let people stop a long task, and say when stopping has a cost. Pull to refresh reloads a list.

**SF Symbols.** Symbols match the weight and size of the nearby text. 4 rendering modes: monochrome, hierarchical, palette, multicolor. 9 weights and 3 scales. Variants: outline (toolbars, lists), fill (tab bars, swipe actions, selection), enclosed (small sizes). Use system colors on symbols.

## Our note: facts that the pages did not give

The pages above do not list spacing values for margins, row heights, corner radii or the glass blur strength. They also give no animation durations or spring values. Do not invent them from memory in the Glass style: take system values from a real iOS device, or choose our own and mark them as ours in `docs/DESIGN.md`.
