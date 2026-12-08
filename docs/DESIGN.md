# mtty Design Contract

> **SELF-UPDATING CONTRACT:** Any commit that changes UI tokens, sheets, navigation, or shared components **MUST** update this file in the same commit. Keep this file under 80 lines.

This file wins over `docs/LIQUID-GLASS.md` and `docs/APPLE-HIG.md` where they differ.

---

## 1. Color & Surface Tokens (OLED First)
*   **Ground:** `#000000` (pure OLED black).
*   **Cards / List Containers:** `#131315` or `#16161A` with `1dp` border `#242428`.
*   **Modal Bottom Sheets & Dialogs:** Solid elevated dark `#141416`, `1dp` `#242428` border, and `0.65` black backdrop scrim. **Never** use translucent glass on modal sheets or forms.
*   **Floating Chrome (Blur Allowed):** Reserve Haze glass blur strictly for small floating chrome (top-bar pills, bottom composer, floating subagents dialog).
*   **Brand & Semantic Accents:**
    *   **Amber (`#FF9F0A`):** User bubbles, primary CTAs, active/selected states, "act now".
    *   **Green:** Completed / granted / connected.
    *   **Red:** Destructive actions, errors, failed/cancelled agents, stop buttons.

---

## 2. Navigation & Layout Hierarchy
*   **Default Launch Screen:** Welcome (`GlassNewChat`)—never the legacy Chats list.
*   **Top Bar Consistency:**
    *   Top-level, Welcome, and Settings screens always use the 3-line Menu button (`GlassMenuIconButton`) on the left, not back arrows.
    *   All floating top-bar pills share identical height (`44dp`) and vertical alignment.
    *   Chat message lists must apply `top contentPadding = topBarHeight + 12dp`.
    *   **No Terminal button in Chat:** Terminal lives exclusively in the Drawer shortcut grid.
*   **Drawer (`SessionsDrawer`):**
    *   Top: mtty cat icon + Search + Close.
    *   Shortcuts: Compact **4-column icon-above-label grid** (defaults: `Terminal`, `Usage`, `Servers`, and `Desktop` or `Storage`). Configurable via Customize.
    *   Body: Recent Chats + filter; pinned Settings row at bottom.
*   **Settings Deduplication:** No standalone `Tools` screen. Merge `Permissions` + `Setup Guide` into one screen (`Permissions & Setup`) that can re-launch the First-Start Setup Guide.

---

## 3. Components & Density
*   **Icon-First Pills:** Render `[Harness Icon] [Model Family Icon] ModelName` + compact effort tag (`min`/`low`/`med`/`high`/`xhigh`/`ultra`) or optional signal bars (configurable in Appearance alongside UI Scale).
*   **Buttons:** Use flat tinted `GlassButton` (`glassButtonSurface`) across Settings—no circular `+` action buttons.
*   **Subtitles:** Cap helper text on Settings, Agents, Models, and Tunnel rows to `maxLines = 1` with ellipsis. Remove copy that repeats the row title.
*   **Models Screen:** All providers (`Claude Code`, `OpenCode`, `Codex`, `Antigravity`, `Oh My Pi`, `pi`) use the same collapsed provider row. OpenRouter-backed providers (`pi`, `Oh My Pi`) default to a **Curated** tab (**Top labs** and **Hide legacy** switches) with an **All** tab.
*   **Thinking rows:** a full grey bubble; with Collapse thinking on (Appearance, off by default) a capsule like a tool call (`GlassThinkingCapsule`, `GlassTokens.capsuleMin`): label, first line (last 2 lines while live), line count; a tap opens it.
*   **Subagents:** Show the Chat top-bar button only when the chat spawned ≥ 1 subagent; show numeric badge only while ≥ 1 are active.
*   **Usage:** Keep the clock-face button (optional `%` inside the clock outline), **Edit** jiggle-to-reorder mode, Prompt Cache warmth + Cold-Cache Resume Warning, and wrap all rate/hint text inside `16dp` horizontal padding.

---

## 4. Performance & Never-Do Rules
*   **Never** render `WorkingMark` or `ShimmerText` inside a `LazyColumn` `hazeSource`—keep active working indicators in an overlay outside `hazeSource` and cap `WorkingMark` to 30 fps (paused when not `RESUMED`).
*   **Never** block the main thread on screen entry (no blank dark-gray navigation flashes).
*   **Never** wrap agent sign-in/API keys in custom UI forms when the agent has a CLI/TUI login—open a temporary raw terminal instead.