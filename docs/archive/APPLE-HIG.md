# Apple Human Interface Guidelines: the rules the Glass style follows

Rules from the Apple HIG pages (developer.apple.com, iPhone only) that the Glass style follows. The user decided: the page of Apple is the rule for the Glass style, except where `docs/DESIGN.md` differs (for example, modal sheets on Android are solid, not glass). `docs/DESIGN.md` wins. For glass and materials read `docs/archive/LIQUID-GLASS.md`. The type sizes are tokens in `Ui.kt`. A part marked "Our note" is not Apple.

## Layout

- Put the most important content near the top and the leading side. Group related items with space, a container shape or a separator.
- Show less at first (progressive disclosure: menus, nested views).
- Separate controls from content with Liquid Glass and a scroll edge effect. Put no solid or semi-opaque color behind controls. Extend full-screen background content under bars.
- Respect safe areas and margins.
- Decide the layout by size class, not by device or orientation. A wide layout can turn a tab bar into a sidebar.
- The layout grows with the text size: items stack, rows grow, fewer columns. Test the smallest and largest layout, other text sizes and other languages (also right-to-left).

## Typography

- Default text 17 pt, minimum 11 pt. Avoid light weights: use Regular, Medium, Semibold, Bold.
- Show hierarchy with weight, size and color. At large sizes keep the hierarchy: the content that matters grows first. Do not truncate text in a scroll area unless a second view shows the rest.
- Icons that carry meaning grow with the text.

## Color and Dark Mode

- Every custom color needs a light, a dark and an increased contrast variant.
- Contrast: text up to 17 pt needs 4.5:1; 18 pt and bold text need 3:1. Aim for 7:1 for small custom text.
- Use color for meaning, never as the only signal.
- Dark Mode: dimmer backgrounds, brighter foreground; a base and an elevated background show depth. Soften a white background.
- Our note: Glass keeps the theme picker (OLED, Dark, Light, System). System follows the phone.

## Accessibility, touch and gestures

- A hit region is at least 44 x 44 pt (smallest 28 x 28 pt). Add about 12 pt of padding around an element with a bezel and about 24 pt around one without.
- Every control, also an icon, has an accessibility label.
- Reduce Motion: reduce automatic and repeated animation (zoom, scale, edge motion). Avoid fast flashing.
- Give more than one way to do a task. Use standard gestures in the usual way. Do not conflict with the edge swipes of the system.
- Respond at once. A custom button always has a press state. Show when a gesture is not available.

## Motion

Motion has a purpose and does not overshadow the content. Feedback motion follows the gesture, short and exact. No motion for actions that happen very often.

## Components

- **Buttons.** A button starts an action at once. The prominent style marks the most likely action; the primary role never goes to a destructive one. Mark the preferred choice by style, not size. Text starts with a verb. A button can show an activity indicator while it works.
- **Tab bars.** For top-level sections, never actions. Keep it visible between sections. Few tabs, each with a label and a symbol. Never disable or hide a tab. A badge shows critical information only. On iPhone the bar floats at the bottom and can shrink while scrolling.
- **Toolbars.** Commands, navigation and search for the content. Put extras in a More menu. Reduce backgrounds and tinted controls; prefer borderless symbols. The prominent style is for the key action (Done, Submit). Keep text buttons apart from icon buttons. Use the standard Back and Close. A title says what the view is, not the app name.
- **Sheets.** For a task with a small scope in the current context. One sheet at a time. Use another pattern for long flows. Cancel (or Close) leaves with no save; Done ends the task; Back goes a step up; never show all three. Cancel sits at the leading edge of the top toolbar. A resizable sheet has a grabber, a medium and a large detent, and a swipe down dismisses it.
- **Alerts.** Only for critical information that people need now: not for common undoable actions, not at app start. A title that says what happened and why (not "Error"), optional text, up to 3 buttons. Button titles are 1 or 2 words and start with a verb; avoid "OK" except in a purely informational alert. Mark a destructive action with the destructive style and add Cancel. Avoid an alert that scrolls.
- **Action sheets.** For choices about an action the person started. Short titles. Make destructive choices prominent. Include Cancel when data can be lost.
- **Menus and context menus.** Labels use title-style capitals, no articles, an ellipsis when more input follows. Frequent items first, related items grouped. A menu shows unavailable items dimmed; a context menu hides them. One level of submenu. A checkmark shows an attribute that is on. Every item of a context menu also exists in the main interface. Warn before an item that destroys data.
- **Lists and tables.** Prefer short text. Give feedback when a row is selected. Use an info button only to show more about a row.
- **Text fields.** Show a placeholder of the purpose. Use a secure field for private data. Show the matching keyboard type. A Clear button at the trailing end.
- **Toggles.** Two opposite states that look clearly different. Use the switch only in a list row; outside a list, use a button that acts as a toggle.
- **Segmented controls.** Equal-width segments, one choice, few segments. Only text or only images in one control. Labels are nouns.
- **Scroll views.** Make it clear that content scrolls. No scroll view in a scroll view of the same direction. One scroll edge effect for each view, only when a scroll view is behind floating elements.
- **Search.** A search icon, a clear button and a placeholder. Search as the person types when possible. Entry points: a search tab, a toolbar field or button, or an inline field above the list.
- **Progress.** Prefer determinate. Keep it moving, in a consistent place. Let people stop a long task, and say when stopping has a cost. Pull to refresh reloads a list.

## Our note: values the pages did not give

The pages give no margins, row heights, corner radii, blur strength, durations or spring values. Do not invent them from memory: take system values from a real iOS device, or choose our own and mark them as ours in `docs/DESIGN.md`.
