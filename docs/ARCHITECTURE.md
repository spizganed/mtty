# Architecture

meowtty-term is the terminal core of MeowTTY: bytes in, a screen of cells out, and keys back to bytes.
It is an Android library (Gradle module `:term`, package `com.spizganed.meowtty.term`) with no import of app code.

## The parts

```
program bytes ─▶ Parser ──ParserHandler──▶ Terminal ──▶ Row[] + History ──▶ TermView (draws)
                                              │                                │
                                              └─ TerminalHost (replies, OSC 52, └─ Client (size, links,
                                                 title, bell) to the app           clipboard, keyboard)
keys, touch ─▶ TermView ─▶ Keys (encode from the modes of Terminal) ─▶ bytes to the program
```

- `Parser.kt`: the VT state machine (ESC, CSI, OSC, DCS, UTF-8). It calls `ParserHandler` for each print and each
  sequence. A parameter after `:` is a sub-parameter (ITU T.416).
- `Terminal.kt`: the screen. It implements `ParserHandler`: the cursor, the modes, the main and the alternate screen,
  scroll regions, reflow on a resize. `TerminalHost` carries what goes back to the app.
- `Row.kt`: one row of cells. A cell is a code point and a `Style`. A wide character uses 2 cells. Combining marks go
  into `extra`.
- `Style.kt`: the style of a cell, packed into one `Long` (foreground, background, attribute flags).
- `History.kt`: the scroll history, a ring of rows. A full ring gives back the oldest row for reuse.
- `Width.kt`, `WidthTable.kt`: the column width of a code point. `WidthTable.kt` comes from `tools/gen-width.py` in
  the MeowTTY repo (Unicode `EastAsianWidth`).
- `Glyphs.kt`, `BoxTable.kt`: box drawing, block elements and Powerline separators drawn as shapes. `BoxTable.kt` comes
  from `tools/gen-box.py`.
- `Keys.kt`: keys, text and mouse events to bytes, from the modes of the `Terminal`.
- `OneLine.kt`: "Copy as one line". It joins lines that a program wrapped. A line that starts with `!` or `$ ` keeps
  its line break.
- `TermView.kt`: the Android view. It draws the `Terminal` and turns touch, keys and the soft keyboard into input.
  The app side goes through `TermView.Client`.

## Main flow

1. The app (`Term.kt` in MeowTTY) makes a `Terminal(columns, rows, history, host)` and a `TermView`.
2. Bytes from agentd go to `Terminal.feed()`. The parser calls the handler, and the rows change.
3. The view draws on the next frame. With synchronized output (mode 2026) on, it waits for the end mark or a time out.
4. A key goes from `TermView` to `Keys`, then to `Client`, which sends the bytes to agentd.

## Why it is built this way

- **Our own core.** Was: the Termux terminal library. Is: our own code, from the specs only (xterm ctlseqs, vt100.net,
  Kitty docs, Unicode data). The licenses of MeowTTY and this repo stay free to choose.
- **A cell is a code point and a `Long`.** No object for each cell, so a 60000-line flood draws at about 3 ms a frame.
- **Shapes for box drawing.** Phone fonts leave gaps between cells and lack some symbols. A shape fills the cell.
- **Generated tables.** The width and box tables come from the Unicode data, so a new Unicode version is one script run.
- **No app code.** The module has no link to agentd, so its tests run on the JVM (`sh gradlew :term:testDebugUnitTest`).
