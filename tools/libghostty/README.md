# libghostty-vt for mtty

`build.sh android|host` builds libghostty-vt 1.0.0 (checked against the published SHA256SUMS) and the JNI shim `shim.c` into one library:
`app/src/main/jniLibs/arm64-v8a/libmtty-vt.so` (android) or `libmtty-vt-host.so` in the folder packages/term/build/native (host, for the JVM tests).
It runs on the phone (arm64 Linux) and needs curl, tar, unzip, python3 and strip. The phone CPU traps SVE, so `build.sh` patches two CPU register
reads in the Zig compiler (`zigp`). About 700 MB download and 7 minutes for each target. Run it only when the phone is idle.

## The shim

One handle for each terminal (`nCreate`). The callbacks to Kotlin are `write`, `bell`, `titleChanged` and `clipboard`. The shim answers
size reports, device attributes (VT220 with ANSI color, `1;10;0`), OSC 4/10/11/12 queries, the title stack (`CSI 22 t` and `CSI 23 t`: the
library has none, so the shim finds the sequences in the input), OSC 52, OSC 8 (a link id counts up; the newest 4096 URIs stay) and OSC 133 (a
tracked row for each event: marks and exit codes survive a reflow).

`nReadRows(handle, tag, first, count, buffer)`, tag 0 for the screen and 3 for the history. Layout of each row:
- `i32` flags: bit 0 wrapped, bits 4 to 7 the OSC 133 marks (`Row.MARK_*`), bits 16 to 31 the exit code plus 1 (0 for none);
- then one cell of 24 bytes for each column: `i32` code point (-1 the tail of a wide character, 0 empty), `i32` index of the extra code points, `i64` style
  (the layout of `Style.kt`), `i32` link id (0 none), `i32` underline color (the layout of `Color`).

After all rows: `i32` count of extras, then for each: `i32` count, then the code points as `u32`.
`nInfo` fills the cursor, the screen kind, the scrollback rows, the mouse mode, the keyboard flags and the mode bits. `nPalette` gives the colors that a program
changed. `nSetDefaults` sets the default colors, `nSetCell` the cell size in pixels for size reports.

## Scroll count

The view names a line by a number that only grows (rows scrolled so far plus the row). libghostty has no such counter, so a tracked row at the first screen row shows how far
it moved into the history after each write. A write that scrolls more rows than the history keeps would lose it, so `nFeed` writes in pieces of at most 32 line feeds and 16 rows of bytes.
The scrollback limit is in lines (`GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_LINES`); the library keeps whole pages, so Kotlin caps what the view sees.
