# Architecture

meowtty-term is the terminal core of MeowTTY: bytes in, a screen of cells out, and keys back to bytes.
It is an Android library (Gradle module `:term`, package `com.spizganed.meowtty.term`) with no import of app code.

## The parts

```
program bytes ─▶ GhosttyTerminal (libghostty-vt, JNI) ──▶ Row[] + History ──▶ TermView (draws)
                                              │                                │
                                              └─ TerminalHost (replies, OSC 52, └─ Client (size, links,
                                                 title, bell) to the app           clipboard, keyboard)
keys, touch ─▶ TermView ─▶ Keys (encode from the modes of the core) ─▶ bytes to the program
```

- `TermCore.kt`: what `TermView`, `Keys` and the app need from a core (screen rows, history, cursor, modes, `feed`, `resize`), and
  `TerminalHost`, which carries what goes back to the app (replies, OSC 52, title, bell).
- `GhosttyTerminal.kt`: the one core, on libghostty-vt. `GhosttyNative.kt` calls the JNI shim (`tools/libghostty/shim.c` in the
  MeowTTY repo), which holds one libghostty terminal for each handle. Rows are read when the view asks (`nReadRows`: 24 bytes for
  each cell, see `tools/libghostty/README.md`), not after each feed. Without the native library, `GhosttyTerminal.available` is false
  and the JVM tests that need it skip.
  Was: our own Kotlin core (`Parser.kt`, `Terminal.kt`) beside it, picked by a switch. Is: removed on 2026-11-09; libghostty ran for
  days with no break.
- `Row.kt`: one row of cells. A cell is a code point and a `Style`. A wide character uses 2 cells. Combining marks go
  into `extra`.
- `Style.kt`: the style of a cell, packed into one `Long` (foreground, background, attribute flags).
- `History.kt`: the scroll history, a ring of rows. A full ring gives back the oldest row for reuse.
- `Width.kt`, `WidthTable.kt`: the column width of a code point. `WidthTable.kt` comes from `tools/gen-width.py` in
  the MeowTTY repo (Unicode `EastAsianWidth`).
- `Glyphs.kt`, `BoxTable.kt`: box drawing, block elements and Powerline separators drawn as shapes. `BoxTable.kt` comes
  from `tools/gen-box.py`.
- `Keys.kt`: keys, text and mouse events to bytes, from the modes of the core.
- `Find.kt`: search in the history and on the screen, case-insensitive, one row at a time (a hit does not cross a row end).
  `TermView.find`, `findStep` and `findClear` show the hits as a wash of the accent on the selection layer and scroll to the hit.
- `OneLine.kt`: "Copy as one line". It joins lines that a program wrapped. A line that starts with `!` or `$ ` keeps
  its line break.
- `TermView.kt`: the Android view. It draws the core and turns touch, keys and the soft keyboard into input.
  The app side goes through `TermView.Client`.

## Main flow

1. The app (`Term.kt` in MeowTTY) makes a `GhosttyTerminal(columns, rows, history, host)` and a `TermView`.
2. Bytes from meowttyd go to `feed()`. libghostty changes the rows.
3. The view draws on the next frame. With synchronized output (mode 2026) on, it waits for the end mark or a time out.
4. A key goes from `TermView` to `Keys`, then to `Client`, which sends the bytes to meowttyd.

## Why it is built this way

- **libghostty-vt as the core.** Was: the Termux terminal library, then our own Kotlin core. Is: libghostty-vt (MIT) behind `TermCore`;
  the view, the keys and the width tables stay ours, from the specs only.
- **A cell is a code point and a `Long`.** No object for each cell, so a 60000-line flood draws at about 3 ms a frame.
- **Shapes for box drawing.** Phone fonts leave gaps between cells and lack some symbols. A shape fills the cell.
- **Generated tables.** The width and box tables come from the Unicode data, so a new Unicode version is one script run.
- **No app code.** The module has no link to meowttyd, so its tests run on the JVM (`sh gradlew :term:testDebugUnitTest`).

## The tests and the shim

Was: two cores (our Kotlin `Terminal` and libghostty) behind `TermCore`. Is: one core, `GhosttyTerminal`. The `TermCore` interface stays.
`CoreTest` runs on `GhosttyTerminal`. The JVM tests load the host build of the shim (`tools/libghostty/build.sh host`,
a property `meowtty.vt.host`) and skip when it is missing. `StressTest` feeds random input and random resizes.
The shim feeds a write in pieces of about 48 rows of scroll, so that its anchor row stays in the history and the scroll count stays exact.
Known difference: libghostty keeps only the URI of an OSC 8 link, so two links with the same URI and a different `id=` share a link id.
