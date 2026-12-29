package com.spizganed.mtty.term

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A [TermCore] on libghostty-vt: the library parses the bytes and keeps the screen. This class copies the rows
 * that the view reads into [Row] objects for [TermView] and [Keys].
 * Rows are read when the view asks, not after each feed, so many feeds cost one read.
 */
class GhosttyTerminal(
    columns: Int,
    rows: Int,
    private val historyRows: Int = 2000,
    private val host: TerminalHost = object : TerminalHost {},
) : TermCore {
    init {
        check(GhosttyNative.available) { "libmtty-vt.so did not load" }
    }

    private var titleChanged = false

    private val callbacks = object : GhosttyNative.Callbacks {
        override fun write(data: ByteArray) = host.write(String(data, Charsets.UTF_8))
        override fun bell() = host.bell()
        override fun titleChanged() { titleChanged = true }
        override fun clipboard(data: ByteArray) = host.clipboard(String(data, Charsets.UTF_8))
    }

    // The library loads when `available` is first read. Without this check the first terminal fails with UnsatisfiedLinkError.
    private var handle = GhosttyNative.nCreate(columns, rows, maxOf(historyRows, 0).toLong(), callbacks).also {
        check(it != 0L) { "libghostty-vt did not start" }
        GhosttyNative.nSetDefaults(it, Palette.DEFAULTS)
    }

    override var columns = columns
        private set
    override var rows = rows
        private set
    override var cellWidth = 0
        set(v) { field = v; GhosttyNative.nSetCell(handle, v, cellHeight) }
    override var cellHeight = 0
        set(v) { field = v; GhosttyNative.nSetCell(handle, cellWidth, v) }
    private val colorsOf = Palette()
    override val palette: Palette get() = run { syncColors(); colorsOf }

    private val info = IntArray(12)
    private val colors = IntArray(Palette.SIZE)
    private var infoDirty = true
    private var scrolled = 0L // read for each history row of a frame
    private var rowsDirty = true
    private var paletteDirty = true
    private var lastSyncScrolled = 0L
    private var lastSyncAlt = false
    private var screen = Array(rows) { Row(columns) }
    private var buffer = ByteBuffer.allocateDirect(dirtyBufferSize(columns, rows)).order(ByteOrder.nativeOrder())
    /** The buffer for one history row: one for all reads, made again after a resize. */
    private var rowBuffer = ByteBuffer.allocateDirect(bufferSize(columns, 1)).order(ByteOrder.nativeOrder())
    private val oldRows = object : LinkedHashMap<Long, Row>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Row>) = size > OLD_ROWS
    }

    private fun bufferSize(columns: Int, rows: Int) = rows * (4 + columns * CELL) + 4 + EXTRA_ROOM
    private fun dirtyBufferSize(columns: Int, rows: Int) = 4 + rows * (8 + columns * CELL) + 4 + EXTRA_ROOM

    /** Refreshes cursor and mode metadata only (no row copy). */
    private fun syncInfo() {
        if (!infoDirty) return
        infoDirty = false
        GhosttyNative.nInfo(handle, info)
        scrolled = (info[10].toLong() and 0xFFFFFFFFL) or (info[11].toLong() shl 32)
    }

    private val extraSb = StringBuilder()

    /** Refreshes the screen rows and colors when something changed since the last read. */
    private fun syncRows() {
        if (!rowsDirty) return
        rowsDirty = false
        syncInfo()
        syncColors()
        val alt = info[5] != 0
        val forceFull = alt != lastSyncAlt
        var scrollDelta = 0
        if (!alt && !lastSyncAlt && scrolled > lastSyncScrolled) {
            val delta = (scrolled - lastSyncScrolled).toInt()
            if (delta in 1 until rows) {
                rotateScreen(delta)
                scrollDelta = delta
            } else if (delta >= rows) {
                scrollDelta = rows
            }
        }
        lastSyncScrolled = scrolled
        lastSyncAlt = alt
        val count = GhosttyNative.nReadDirtyRows(handle, buffer, scrollDelta, forceFull)
        if (count > 0) {
            val rowBytes = 8 + columns * CELL
            val e = extrasAt(4 + count * rowBytes, buffer)
            for (i in 0 until count) {
                val base = 4 + i * rowBytes
                val y = buffer.getInt(base)
                loadAt(screen[y], base + 4, buffer, e)
            }
        }
    }

    private fun rotateScreen(delta: Int) {
        if (delta == 1) {
            val first = screen[0]
            System.arraycopy(screen, 1, screen, 0, rows - 1)
            screen[rows - 1] = first
            return
        }
        reverseScreen(0, delta - 1)
        reverseScreen(delta, rows - 1)
        reverseScreen(0, rows - 1)
    }

    private fun reverseScreen(from: Int, to: Int) {
        var l = from
        var r = to
        while (l < r) {
            val t = screen[l]
            screen[l] = screen[r]
            screen[r] = t
            l++
            r--
        }
    }

    private fun syncColors() {
        if (!paletteDirty) return
        syncInfo()
        paletteDirty = false
        if ((info[9] and 2048) == 0) return
        if (!GhosttyNative.nPalette(handle, colors)) return
        var changed = false
        for (i in 0 until Palette.SIZE) {
            val want = if (colors[i] == -1) Palette.DEFAULTS[i] else colors[i]
            if (colorsOf.colors[i] != want) { colorsOf.colors[i] = want; changed = true }
        }
        if (changed) host.colorsChanged()
    }

    /** The extra code points of cells (combining marks) starting at [offset] in [buf]. */
    private fun extrasAt(offset: Int, buf: ByteBuffer): Array<String>? {
        var at = offset
        val extraCount = buf.getInt(at); at += 4
        if (extraCount <= 0) return null
        val sb = extraSb
        return Array(extraCount) {
            val n = buf.getInt(at); at += 4
            sb.setLength(0)
            repeat(n) { sb.appendCodePoint(buf.getInt(at)); at += 4 }
            sb.toString()
        }
    }

    /** Copies one row starting at [base] (flags + cells) in [buf] into [row]. Cells that did not change keep their data, and the row keeps its version. */
    private fun loadAt(row: Row, base: Int, buf: ByteBuffer, extras: Array<String>?) {
        val flags = buf.getInt(base)
        val wrapped = flags and 1 != 0
        val marks = (flags ushr 4) and 15
        val exit = (flags ushr 16).let { if (it == 0) null else it - 1 }
        var dirty = false
        if (row.wrapped != wrapped) { row.wrapped = wrapped; dirty = true }
        if (row.marks != marks || row.exitCode != exit) { row.marks = marks; row.exitCode = exit; dirty = true }
        val rcp = row.cp
        val rstyle = row.style
        var rextra = row.extra
        var rlink = row.link
        var rul = row.underlineColor
        for (x in 0 until columns) {
            val p = base + 4 + x * CELL
            val cp = buf.getInt(p)
            val ei = buf.getInt(p + 4)
            val extra = if (ei > 0 && extras != null) extras[ei - 1] else null
            val style = buf.getLong(p + 8)
            val code = if (cp == -1) Row.WIDE_TAIL else cp
            val link = buf.getInt(p + 16)
            val ul = buf.getInt(p + 20)
            if (rcp[x] == code && rstyle[x] == style &&
                (rextra?.get(x) == extra) &&
                ((rlink?.get(x) ?: 0) == link) &&
                ((rul?.get(x) ?: 0) == ul)
            ) continue
            row.set(x, code, style)
            if (link != 0 || ul != 0) {
                row.setMeta(x, link, ul)
                rlink = row.link
                rul = row.underlineColor
            }
            if (extra != null) {
                row.setExtra(x, extra)
                rextra = row.extra
            }
        }
        if (dirty) row.touch()
    }

    override val isAlt get() = run { syncInfo(); info[5] != 0 }
    override val cursorX get() = run { syncInfo(); info[0] }
    override val cursorY get() = run { syncInfo(); info[1] }
    override val cursorVisible get() = run { syncInfo(); info[2] != 0 }
    override val cursorShape get() = run { syncInfo(); info[3] }
    override val cursorBlink get() = run { syncInfo(); info[4] != 0 }
    override val mouseMode get() = run { syncInfo(); info[7] }
    /** Only the flags the key encoder does (see [Keys.KITTY_SUPPORTED]): libghostty keeps all 5, and a program that asks for more must not get what we cannot send. */
    override val keyboardFlags get() = run { syncInfo(); info[8] and Keys.KITTY_SUPPORTED }
    private fun mode(bit: Int) = run { syncInfo(); info[9] and bit != 0 }
    override val cursorKeysApp get() = mode(1)
    override val keypadApp get() = mode(2)
    override val bracketedPaste get() = mode(4)
    override val reverseVideo get() = mode(8)
    override val focusEvents get() = mode(16)
    override val syncOutput get() = mode(32)
    override val mouseSgr get() = mode(64)
    override val newlineMode get() = mode(1024)

    override val title: String? get() = GhosttyNative.nTitle(handle)
    override val workingDirectory: String? get() = GhosttyNative.nPwd(handle)
    override val scrolledRows get() = run { syncInfo(); scrolled }
    /** The library prunes whole pages, so it can keep more rows than asked: the view sees only [historyRows]. */
    override val historySize get() = run { syncInfo(); minOf(info[6], maxOf(historyRows, 0)) }

    override fun row(i: Int): Row {
        if (i >= 0) {
            syncRows()
            return screen[i]
        }
        syncInfo()
        // A history row. A line (scrolledRows plus the row) names it for good, so the cache holds it while the text stays.
        val line = scrolledRows + i
        return oldRows.getOrPut(line) {
            val row = Row(columns)
            val y = info[6] + i
            val one = rowBuffer
            if (y >= 0 && GhosttyNative.nReadRows(handle, GhosttyNative.TAG_HISTORY, y, 1, one) >= 0) {
                loadAt(row, 0, one, extrasAt(4 + columns * CELL, one))
            }
            row
        }
    }

    override fun codePoints(first: Int, count: Int): IntArray {
        syncInfo()
        val out = IntArray(count * columns)
        GhosttyNative.nReadCodePoints(handle, GhosttyNative.TAG_ALL, info[6] + first, count, out)
        return out
    }

    override fun hyperlink(id: Int): String? = if (id == 0) null else GhosttyNative.nLink(handle, id)

    override fun feed(data: ByteArray, offset: Int, length: Int) {
        GhosttyNative.nFeed(handle, data, offset, length)
        infoDirty = true
        rowsDirty = true
        paletteDirty = true
        if (titleChanged) { titleChanged = false; host.title(title) }
    }

    override fun resize(newColumns: Int, newRows: Int) {
        if (newColumns == columns && newRows == rows) return
        GhosttyNative.nResize(handle, newColumns, newRows)
        columns = newColumns
        rows = newRows
        screen = Array(rows) { Row(columns) }
        val needBuf = dirtyBufferSize(columns, rows)
        if (needBuf > buffer.capacity() || buffer.capacity() > needBuf * 4) {
            buffer = ByteBuffer.allocateDirect(needBuf).order(ByteOrder.nativeOrder())
        }
        val needRow = bufferSize(columns, 1)
        if (needRow > rowBuffer.capacity() || rowBuffer.capacity() > needRow * 4) {
            rowBuffer = ByteBuffer.allocateDirect(needRow).order(ByteOrder.nativeOrder())
        }
        oldRows.clear()  // a reflow changes the history rows
        lastSyncScrolled = GhosttyNative.nScrolled(handle)
        infoDirty = true
        rowsDirty = true
        paletteDirty = true
    }

    override fun text(startRow: Int, startCol: Int, endRow: Int, endCol: Int) = textBetween(startRow, startCol, endRow, endCol)

    override fun screenText(): String = (0 until rows).joinToString("\n") { row(it).toString().trimEnd() }

    override fun paste(text: String) = host.write(pasteText(text, bracketedPaste))

    /** Frees the native terminal. Do not use this object after that. */
    fun close() {
        if (handle != 0L) { GhosttyNative.nFree(handle); handle = 0 }
    }

    companion object {
        private const val CELL = 24
        private const val EXTRA_ROOM = 16 * 1024
        private const val OLD_ROWS = 256

        /** True when the native library loads on this machine. */
        val available get() = GhosttyNative.available
    }
}
