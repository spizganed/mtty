# Architecture

mtty-term is the terminal core of mtty: bytes in, a screen of cells out, and keys back to bytes.
It is an Android library (Gradle module `:term`, package `com.spizganed.mtty.term`) with no import of app code.

## The parts

```
program bytes ──▶ GhosttyTerminal (libghostty-vt, JNI) ──▶ Row[] ──▶ TermView (draws)
                     │                                                │
                     └─▶ TerminalHost: replies, OSC 52,               └─▶ Client: size, links,
                         title, bell (to the app)                         clipboard, keyboard
keys, touch ──▶ TermView ──▶ Keys (encode from the modes of the core) ──▶ bytes to the program
```

- `TermCore.kt`: what `TermView`, `Keys` and the app need from a core, and `TerminalHost` (what goes back to the app: replies, OSC 52, title, bell).
- `GhosttyTerminal.kt`: the one core, on libghostty-vt. `GhosttyNative.kt` calls the JNI shim (`tools/libghostty/shim.c` in the mtty repo), which holds one libghostty terminal for each handle. Rows are read when the view asks (`nReadRows`: 24 bytes for each cell, `tools/libghostty/README.md`), not after each feed. Without the native library `GhosttyTerminal.available` is false and the JVM tests that need it skip. It is the only core.
- `Row.kt`, `Style.kt`: a row is cells (a code point and a `Style` packed in one `Long`; a wide character uses 2 cells, combining marks go into `extra`). libghostty keeps the history; `GhosttyTerminal` copies the rows that the view shows.
- `Glyphs.kt`, `BoxTable.kt` (from `tools/gen-box.py` in mtty): box drawing, block elements and Powerline separators drawn as shapes. libghostty measures the column widths.
- `Keys.kt`: keys, text and mouse events to bytes, from the modes of the core.
- `Find.kt`: case-insensitive search in history and screen (a hit does not cross a row end). It reads 128 rows at a time (`TermCore.codePoints`), and the app compares them on another thread. `OneLine.kt`: "Copy as one line" joins lines that a program wrapped; a line starting with `!` or `$ ` keeps its break.
- `Glide.kt`: spring/gliding cursor used by `TermView` and the message box. `blinkFade` is the blink of the terminal: 4 steps, not every frame, because each frame draws the whole view.
- `TermView.kt`: the Android view. It draws the core and turns touch, keys and the soft keyboard into input. The app side goes through `TermView.Client`.

## Main flow

1. The app (`app/src/main/kotlin/com/spizganed/mtty/ui/kit/Term.kt` in mtty) makes a `GhosttyTerminal(columns, rows, history, host)` and a `TermView`.
2. Bytes from mttyd go to `feed()`. libghostty changes the rows.
3. The view draws on the next frame. With synchronized output (mode 2026) on, it waits for the end mark or a time out.
4. A key goes from `TermView` to `Keys`, then to `Client`, which sends the bytes to mttyd.

## Why it is built this way

- **libghostty-vt as the core.** libghostty-vt (MIT) sits behind `TermCore`;
 the view and the keys stay ours, from the specs only. libghostty measures the column widths.
- **A cell is a code point and a `Long`.** No object for each cell, so a 60000-line flood draws at about 3 ms a frame.
- **Shapes for box drawing.** Phone fonts leave gaps between cells and lack some symbols. A shape fills the cell.
- **A generated table.** The box table comes from the Unicode data, so a new Unicode version is one script run.
- **No app code.** The module has no link to mttyd, so its tests run on the JVM (`sh gradlew :term:testDebugUnitTest`).

## The tests and the shim

`CoreTest` runs on `GhosttyTerminal`. The JVM tests load the host build of the shim (`tools/libghostty/build.sh host`,
a property `mtty.vt.host`) and skip when it is missing. `StressTest` feeds random input and random resizes.
The shim feeds a write in pieces of about 48 rows of scroll, so that its anchor row stays in the history and the scroll count stays exact.
Known difference: libghostty keeps only the URI of an OSC 8 link, so two links with the same URI and a different `id=` share a link id.
