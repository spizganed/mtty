package com.spizganed.meowtty.term

import java.util.Base64

/** What the terminal sends back to the app. All functions have empty defaults. */
interface TerminalHost {
    /** Bytes for the program: replies to queries. */
    fun write(text: String) {}
    fun title(title: String?) {}
    fun bell() {}

    /** OSC 52: the program puts text on the clipboard. */
    fun clipboard(text: String) {}

    /** OSC 4, 10, 11, 12, 104 or 110 to 112 changed the palette. */
    fun colorsChanged() {}
}

/**
 * The terminal state: the screens, the history, the cursor and the modes. Feed it the output of the program.
 * The main reference is the xterm documentation: https://invisible-island.net/xterm/ctlseqs/ctlseqs.html
 * Call all functions on one thread.
 */
class Terminal(
    columns: Int,
    rows: Int,
    historyRows: Int = 2000,
    private val host: TerminalHost = object : TerminalHost {},
) : ParserHandler {
    private val parser = Parser(this)

    var columns = columns
        private set
    var rows = rows
        private set

    private var main = Array(rows) { Row(columns) }
    private var alt = Array(rows) { Row(columns) }

    /** The rows of the visible screen. */
    var screen = main
        private set
    val history = History(historyRows)

    /** True while the alternate screen shows. It has no history. */
    var isAlt = false
        private set

    /** The cursor column and row (0-based). */
    var cursorX = 0
        private set
    var cursorY = 0
        private set

    /** True after a char went into the last column: the next char wraps to the next row first. */
    private var pendingWrap = false

    /** The style of new text (SGR). */
    var pen = 0L
        private set

    /** The scroll region: rows top until bottom, columns left until right. */
    private var top = 0
    private var bottom = rows
    private var left = 0
    private var right = columns

    private var tabs = BooleanArray(columns)

    // The G0 and G1 char sets: true for DEC special graphics (line drawing). gl: G1 is in use (after SO).
    private var g0Graphics = false
    private var g1Graphics = false
    private var gl1 = false

    private class Saved(
        var x: Int = 0, var y: Int = 0, var pen: Long = 0, var pendingWrap: Boolean = false, var origin: Boolean = false,
        var g0Graphics: Boolean = false, var g1Graphics: Boolean = false, var gl1: Boolean = false,
    )
    private val savedMain = Saved()
    private val savedAlt = Saved()

    // Modes.
    var autowrap = true; private set
    var originMode = false; private set
    var insertMode = false; private set
    /** LNM: Enter sends CR LF, and LF also does CR. */
    var newlineMode = false; private set
    var cursorKeysApp = false; private set
    var keypadApp = false; private set
    var bracketedPaste = false; private set
    var cursorVisible = true; private set
    var reverseVideo = false; private set
    var focusEvents = false; private set
    var syncOutput = false; private set
    private var leftRightMode = false

    /** 0 off, 1000 press and release, 1002 also motion with a button down, 1003 all motion. */
    var mouseMode = 0; private set
    var mouseSgr = false; private set

    /** DECSCUSR: 0 block, 1 underline, 2 bar. */
    var cursorShape = 0; private set
    var cursorBlink = true; private set

    var title: String? = null
        private set
    private val titleStack = ArrayList<String?>()

    /** OSC 7: the working directory URL the shell reported. */
    var workingDirectory: String? = null
        private set

    val palette = Palette()

    /** The cell size in pixels, for the size reports. */
    var cellWidth = 0
    var cellHeight = 0

    /** Counts the rows that went into the history, so that a selection can move with the text. */
    var scrolledRows = 0L
        private set

    private var lastPrinted = -1

    /** The OSC 8 hyperlink of new text (an id, 0 for none) and the SGR 58 underline color. */
    private var penLink = 0
    private var penUnderline = 0

    // The hyperlink table: id - 1 is the index. The same URL and id parameter get the same id.
    private val links = ArrayList<String>()
    private val linkIds = HashMap<String, Int>()

    /** The URL of a hyperlink id from [Row.linkAt], or null. */
    fun hyperlink(id: Int): String? = links.getOrNull(id - 1)
    private var protectedPen = false

    init { resetTabs() }

    fun feed(data: ByteArray, offset: Int = 0, length: Int = data.size - offset) = parser.feed(data, offset, length)

    /** A row by its number: 0 until rows is the screen, -1 down to -history.size the history. */
    fun row(i: Int): Row = if (i >= 0) screen[i] else history[history.size + i]

    // ---- Print ----

    override fun print(cp: Int) {
        var c = cp
        if ((if (gl1) g1Graphics else g0Graphics) && c in 0x5F..0x7E) c = DEC_GRAPHICS[c - 0x5F].code
        val w = Width.of(c)
        if (w == 0) {
            addCombining(c)
            return
        }
        lastPrinted = c
        val rightEdge = if (cursorX < right) right else columns
        if (pendingWrap && autowrap) wrapLine()
        if (w == 2 && cursorX == rightEdge - 1) {
            // No room for a wide char in the last column.
            if (!autowrap) return
            clearCell(screen[cursorY], cursorX)
            wrapLine()
        }
        val row = screen[cursorY]
        if (insertMode) shiftRight(row, cursorX, rightEdge, w)
        clearWide(row, cursorX)
        if (w == 2) clearWide(row, cursorX + 1)
        val s = if (protectedPen) pen or Style.PROTECTED else pen
        row.set(cursorX, c, s)
        if (penLink != 0 || penUnderline != 0) row.setMeta(cursorX, penLink, penUnderline)
        if (w == 2) {
            row.set(cursorX + 1, Row.WIDE_TAIL, s)
            if (penLink != 0 || penUnderline != 0) row.setMeta(cursorX + 1, penLink, penUnderline)
        }
        if (cursorX + w >= rightEdge) {
            cursorX = rightEdge - 1
            pendingWrap = autowrap
        } else {
            cursorX += w
        }
    }

    /** A zero-width code point joins the char before the cursor. */
    private fun addCombining(cp: Int) {
        var x = if (pendingWrap) cursorX else cursorX - 1
        if (x < 0) return
        val row = screen[cursorY]
        if (row.cp[x] == Row.WIDE_TAIL && x > 0) x--
        if (row.cp[x] == 0) return
        row.addExtra(x, cp)
    }

    private fun wrapLine() {
        screen[cursorY].wrapped = true
        cursorX = left
        pendingWrap = false
        linefeed()
    }

    /** If the cell is half of a wide char, clears both halves. Call it before the cell changes. */
    private fun clearWide(row: Row, x: Int) {
        if (x >= row.columns) return
        if (row.cp[x] == Row.WIDE_TAIL) {
            if (x > 0) clearCell(row, x - 1)
            clearCell(row, x)
        }
        if (x + 1 < row.columns && row.cp[x + 1] == Row.WIDE_TAIL) {
            clearCell(row, x)
            clearCell(row, x + 1)
        }
    }

    private fun clearCell(row: Row, x: Int) = row.set(x, 0, Style.blank(pen))

    // ---- C0 controls ----

    override fun execute(code: Int) {
        when (code) {
            0x07 -> host.bell()
            0x08 -> { // BS
                pendingWrap = false
                if (cursorX > left || (cursorX < left && cursorX > 0)) cursorX--
            }
            0x09 -> tab(1)
            0x0A, 0x0B, 0x0C -> { linefeed(); if (newlineMode) carriageReturn() }
            0x0D -> carriageReturn()
            0x0E -> gl1 = true // SO
            0x0F -> gl1 = false // SI
        }
    }

    private fun carriageReturn() {
        cursorX = if (originMode || cursorX >= left) left else 0
        pendingWrap = false
    }

    /** Index: down one row, or scroll at the bottom margin. */
    private fun linefeed() {
        pendingWrap = false
        if (cursorY == bottom - 1) scrollUp(1) else if (cursorY < rows - 1) cursorY++
    }

    private fun reverseIndex() {
        pendingWrap = false
        if (cursorY == top) scrollDown(1) else if (cursorY > 0) cursorY--
    }

    private fun tab(n: Int) {
        pendingWrap = false
        val end = if (cursorX < right) right - 1 else columns - 1
        repeat(n) {
            while (cursorX < end) {
                cursorX++
                if (tabs[cursorX]) break
            }
        }
    }

    private fun backTab(n: Int) {
        pendingWrap = false
        val start = if (cursorX >= left) left else 0
        repeat(n) {
            while (cursorX > start) {
                cursorX--
                if (tabs[cursorX]) break
            }
        }
    }

    private fun resetTabs() {
        tabs = BooleanArray(columns) { it != 0 && it % 8 == 0 }
    }

    // ---- Scrolling ----

    /** Scrolls the region up n rows. Rows that leave the top of a full-width region at row 0 go to the history. */
    private fun scrollUp(n0: Int, allowHistory: Boolean = true) {
        val n = minOf(n0, bottom - top)
        if (n <= 0) return
        val blank = Style.blank(pen)
        if (left == 0 && right == columns) {
            val toHistory = allowHistory && !isAlt && top == 0
            repeat(n) {
                val gone = screen[top]
                System.arraycopy(screen, top + 1, screen, top, bottom - top - 1)
                val fresh = if (toHistory) {
                    scrolledRows++
                    history.push(gone)?.also { it.resize(columns) } ?: Row(columns)
                } else {
                    gone
                }
                fresh.reset(blank)
                screen[bottom - 1] = fresh
            }
            for (y in top until bottom) screen[y].touch()
        } else {
            for (y in top until bottom) {
                val dst = screen[y]
                if (y + n < bottom) {
                    val src = screen[y + n]
                    for (x in left until right) dst.copyCell(x, src, x)
                } else {
                    dst.clear(left, right, blank)
                }
            }
        }
    }

    private fun scrollDown(n0: Int) {
        val n = minOf(n0, bottom - top)
        if (n <= 0) return
        val blank = Style.blank(pen)
        if (left == 0 && right == columns) {
            repeat(n) {
                val gone = screen[bottom - 1]
                System.arraycopy(screen, top, screen, top + 1, bottom - top - 1)
                gone.reset(blank)
                screen[top] = gone
            }
            for (y in top until bottom) screen[y].touch()
        } else {
            for (y in bottom - 1 downTo top) {
                val dst = screen[y]
                if (y - n >= top) {
                    val src = screen[y - n]
                    for (x in left until right) dst.copyCell(x, src, x)
                } else {
                    dst.clear(left, right, blank)
                }
            }
        }
    }

    // ---- Escape sequences ----

    override fun esc(intermediates: Int, final: Int) {
        when (intermediates) {
            0 -> when (final.toChar()) {
                '7' -> saveCursor()
                '8' -> restoreCursor()
                'D' -> linefeed() // IND
                'E' -> { linefeed(); carriageReturn() } // NEL
                'M' -> reverseIndex() // RI
                'H' -> tabs[minOf(cursorX, columns - 1)] = true // HTS
                'c' -> fullReset() // RIS
                '=' -> keypadApp = true // DECKPAM
                '>' -> keypadApp = false // DECKPNM
                '6' -> backIndex() // DECBI
                '9' -> forwardIndex() // DECFI
            }
            '('.code -> g0Graphics = final == '0'.code
            ')'.code -> g1Graphics = final == '0'.code
            '#'.code -> if (final == '8'.code) screenAlignment() // DECALN
        }
    }

    private fun backIndex() {
        if (cursorX > left) { cursorX--; pendingWrap = false } else if (cursorX == left) insertColumns(1, atLeft = true)
    }

    private fun forwardIndex() {
        if (cursorX < right - 1) { cursorX++; pendingWrap = false } else if (cursorX == right - 1) deleteColumns(1, atLeft = true)
    }

    private fun screenAlignment() {
        top = 0; bottom = rows; left = 0; right = columns
        for (r in screen) {
            for (x in 0 until columns) r.set(x, 'E'.code, 0)
            r.wrapped = false
        }
        cursorX = 0; cursorY = 0; pendingWrap = false
    }

    override fun csi(params: Params, intermediates: Int, final: Int) {
        val f = final.toChar()
        when (intermediates) {
            0 -> csiPlain(params, f)
            Q -> csiPrivate(params, f)
            LT -> if (f == 'u') popKeyboard(params.arg(0, 1)) // Kitty keyboard: pop flags.
            EQ -> if (f == 'u') setKeyboard(params.arg(0, 0), params.arg(1, 1)) // Kitty keyboard: set flags.
            GT -> when (f) {
                'c' -> if (params.arg(0, 0) == 0) host.write("\u001b[>1;10;0c") // DA2
                'q' -> host.write("\u001bP>|MeowTTY\u001b\\") // XTVERSION
                'u' -> pushKeyboard(params.arg(0, 0)) // Kitty keyboard: push flags.
            }
            DOLLAR -> when (f) {
                'p' -> reportAnsiMode(params.arg(0, 0)) // DECRQM, ANSI modes.
                'x' -> fillRect(params) // DECFRA
                'z' -> eraseRect(params, selective = false) // DECERA
                '{' -> eraseRect(params, selective = true) // DECSERA
                'v' -> copyRect(params) // DECCRA
                'r' -> changeRectAttributes(params, reverse = false) // DECCARA
                't' -> changeRectAttributes(params, reverse = true) // DECRARA
            }
            Q_DOLLAR -> if (f == 'p') reportDecMode(params.arg(0, 0)) // DECRQM, DEC modes.
            SPACE -> if (f == 'q') { // DECSCUSR
                val n = params.arg(0, 0)
                cursorShape = when (n) { 3, 4 -> 1; 5, 6 -> 2; else -> 0 }
                cursorBlink = n == 0 || n % 2 == 1
            }
            BANG -> if (f == 'p') softReset() // DECSTR
            QUOTE -> if (f == 'q') protectedPen = params.arg(0, 0) == 1 // DECSCA
            APOSTROPHE -> when (f) {
                '}' -> insertColumns(params.arg(0, 1), atLeft = false) // DECIC
                '~' -> deleteColumns(params.arg(0, 1), atLeft = false) // DECDC
            }
            STAR -> if (f == 'x') rectangularAttributes = params.arg(0, 0) == 2 // DECSACE
        }
    }

    private fun csiPlain(p: Params, f: Char) {
        when (f) {
            '@' -> insertChars(p.arg(0, 1)) // ICH
            'A' -> cursorUp(p.arg(0, 1)) // CUU
            'B' -> cursorDown(p.arg(0, 1)) // CUD
            'C', 'a' -> cursorForward(p.arg(0, 1)) // CUF, HPR
            'D' -> cursorBack(p.arg(0, 1)) // CUB
            'E' -> { cursorDown(p.arg(0, 1)); carriageReturn() } // CNL
            'F' -> { cursorUp(p.arg(0, 1)); carriageReturn() } // CPL
            'G', '`' -> setPosition(cursorY - (if (originMode) top else 0), p.arg(0, 1) - 1) // CHA, HPA
            'H', 'f' -> setPosition(p.arg(0, 1) - 1, p.arg(1, 1) - 1) // CUP, HVP
            'I' -> tab(p.arg(0, 1)) // CHT
            'J' -> eraseDisplay(p.arg(0, 0), selective = false) // ED
            'K' -> eraseLine(p.arg(0, 0), selective = false) // EL
            'L' -> insertLines(p.arg(0, 1)) // IL
            'M' -> deleteLines(p.arg(0, 1)) // DL
            'P' -> deleteChars(p.arg(0, 1)) // DCH
            'S' -> scrollUp(p.arg(0, 1)) // SU
            'T' -> if (p.size <= 1) scrollDown(p.arg(0, 1)) // SD. With more parameters: mouse highlight, ignored.
            'X' -> eraseChars(p.arg(0, 1)) // ECH
            'Z' -> backTab(p.arg(0, 1)) // CBT
            'b' -> if (lastPrinted >= 0) repeat(minOf(p.arg(0, 1), 65535)) { print(lastPrinted) } // REP
            'c' -> if (p.arg(0, 0) == 0) host.write("\u001b[?62;22c") // DA1: VT220 with ANSI color.
            'd' -> setPosition(p.arg(0, 1) - 1, cursorX - (if (originMode) left else 0)) // VPA
            'e' -> cursorDown(p.arg(0, 1)) // VPR
            'g' -> when (p.arg(0, 0)) { // TBC
                0 -> tabs[minOf(cursorX, columns - 1)] = false
                3 -> tabs.fill(false)
            }
            'h' -> for (i in 0 until maxOf(p.size, 1)) setAnsiMode(p[i], true) // SM
            'l' -> for (i in 0 until maxOf(p.size, 1)) setAnsiMode(p[i], false) // RM
            'm' -> sgr(p)
            'n' -> when (p.arg(0, 0)) { // DSR
                5 -> host.write("\u001b[0n")
                6 -> host.write("\u001b[${cursorY + 1 - (if (originMode) top else 0)};${cursorX + 1 - (if (originMode) left else 0)}R")
            }
            'r' -> { // DECSTBM
                val t = p.arg(0, 1) - 1
                val b = minOf(p.arg(1, rows), rows)
                if (t < b - 1) {
                    top = t; bottom = b
                    setPosition(0, 0)
                }
            }
            's' -> if (leftRightMode) { // DECSLRM, or save the cursor (SCOSC).
                val l = p.arg(0, 1) - 1
                val r = minOf(p.arg(1, columns), columns)
                if (l < r - 1) {
                    left = l; right = r
                    setPosition(0, 0)
                }
            } else saveCursor()
            't' -> windowOp(p)
            'u' -> restoreCursor() // SCORC
        }
    }

    private fun csiPrivate(p: Params, f: Char) {
        when (f) {
            'h' -> for (i in 0 until p.size) setDecMode(p[i], true)
            'l' -> for (i in 0 until p.size) setDecMode(p[i], false)
            'J' -> eraseDisplay(p.arg(0, 0), selective = true) // DECSED
            'K' -> eraseLine(p.arg(0, 0), selective = true) // DECSEL
            'u' -> host.write("\u001b[?${keyboardFlags}u") // Kitty keyboard: query flags.
            'n' -> if (p.arg(0, 0) == 6) { // DECXCPR
                host.write("\u001b[?${cursorY + 1 - (if (originMode) top else 0)};${cursorX + 1 - (if (originMode) left else 0)};1R")
            }
        }
    }

    // ---- Cursor ----

    private fun cursorUp(n: Int) {
        val limit = if (cursorY >= top) top else 0
        cursorY = maxOf(cursorY - n, limit)
        pendingWrap = false
    }

    private fun cursorDown(n: Int) {
        val limit = if (cursorY < bottom) bottom - 1 else rows - 1
        cursorY = minOf(cursorY + n, limit)
        pendingWrap = false
    }

    private fun cursorForward(n: Int) {
        val limit = if (cursorX < right) right - 1 else columns - 1
        cursorX = minOf(cursorX + n, limit)
        pendingWrap = false
    }

    private fun cursorBack(n: Int) {
        val limit = if (cursorX >= left) left else 0
        cursorX = maxOf(cursorX - n, limit)
        pendingWrap = false
    }

    /** Moves to the row and column (0-based). In origin mode they count from the margins and stay inside them. */
    private fun setPosition(row: Int, col: Int) {
        if (originMode) {
            cursorY = (top + row).coerceIn(top, bottom - 1)
            cursorX = (left + col).coerceIn(left, right - 1)
        } else {
            cursorY = row.coerceIn(0, rows - 1)
            cursorX = col.coerceIn(0, columns - 1)
        }
        pendingWrap = false
    }

    private fun saveCursor() {
        val s = if (isAlt) savedAlt else savedMain
        s.x = cursorX; s.y = cursorY; s.pen = pen; s.pendingWrap = pendingWrap; s.origin = originMode
        s.g0Graphics = g0Graphics; s.g1Graphics = g1Graphics; s.gl1 = gl1
    }

    private fun restoreCursor() {
        val s = if (isAlt) savedAlt else savedMain
        cursorX = minOf(s.x, columns - 1); cursorY = minOf(s.y, rows - 1)
        pen = s.pen; pendingWrap = s.pendingWrap; originMode = s.origin
        g0Graphics = s.g0Graphics; g1Graphics = s.g1Graphics; gl1 = s.gl1
    }

    // ---- Erase, insert, delete ----

    /** Clears cells from x until end of the row. Selective: keep protected cells (DECSCA). */
    private fun erase(row: Row, from: Int, until: Int, selective: Boolean) {
        if (from >= until) return
        val blank = Style.blank(pen)
        if (!selective) {
            // A wide char cut in half is cleared whole.
            if (from > 0 && row.cp[from] == Row.WIDE_TAIL) clearCell(row, from - 1)
            if (until < row.columns && row.cp[until] == Row.WIDE_TAIL) clearCell(row, until)
            row.clear(from, until, blank)
        } else {
            for (x in from until until) if (row.style[x] and Style.PROTECTED == 0L) row.set(x, 0, blank)
        }
        if (until >= row.columns) row.wrapped = false
    }

    private fun eraseDisplay(mode: Int, selective: Boolean) {
        pendingWrap = false
        when (mode) {
            0 -> {
                erase(screen[cursorY], cursorX, columns, selective)
                for (y in cursorY + 1 until rows) erase(screen[y], 0, columns, selective)
            }
            1 -> {
                for (y in 0 until cursorY) erase(screen[y], 0, columns, selective)
                erase(screen[cursorY], 0, cursorX + 1, selective)
            }
            2 -> for (y in 0 until rows) erase(screen[y], 0, columns, selective)
            3 -> if (!selective) history.clear()
        }
    }

    private fun eraseLine(mode: Int, selective: Boolean) {
        pendingWrap = false
        val row = screen[cursorY]
        when (mode) {
            0 -> erase(row, cursorX, columns, selective)
            1 -> erase(row, 0, cursorX + 1, selective)
            2 -> erase(row, 0, columns, selective)
        }
    }

    private fun eraseChars(n: Int) {
        pendingWrap = false
        erase(screen[cursorY], cursorX, minOf(cursorX + n, columns), false)
    }

    private fun insideMargins() = cursorY in top until bottom && cursorX in left until right

    private fun insertLines(n: Int) {
        if (!insideMargins()) return
        val saved = top
        top = cursorY
        scrollDown(n)
        top = saved
        cursorX = left
        pendingWrap = false
    }

    private fun deleteLines(n: Int) {
        if (!insideMargins()) return
        val savedTop = top
        top = cursorY
        scrollUp(n, allowHistory = false) // Deleted lines never go to the history.
        top = savedTop
        cursorX = left
        pendingWrap = false
    }

    /** Moves the cells from x to the right edge n columns right. Cells past the edge are lost. */
    private fun shiftRight(row: Row, x: Int, edge: Int, n: Int) {
        // A wide char split at x: clear both halves. A wide char that starts at x moves whole.
        if (row.cp[x] == Row.WIDE_TAIL) {
            if (x > 0) clearCell(row, x - 1)
            clearCell(row, x)
        }
        if (edge < row.columns) clearWide(row, edge)
        for (i in edge - 1 downTo x + n) row.copyCell(i, row, i - n)
        row.clear(x, minOf(x + n, edge), Style.blank(pen))
        // A wide char moved into the last column of the region lost its second half.
        val last = edge - 1
        if (last >= x + n && row.cp[last] > 0 && Width.of(row.cp[last]) == 2) clearCell(row, last)
    }

    private fun insertChars(n: Int) {
        if (cursorX < left || cursorX >= right) return
        pendingWrap = false
        shiftRight(screen[cursorY], cursorX, right, minOf(n, right - cursorX))
    }

    private fun deleteChars(n0: Int) {
        if (cursorX < left || cursorX >= right) return
        pendingWrap = false
        val row = screen[cursorY]
        val n = minOf(n0, right - cursorX)
        clearWide(row, cursorX)
        if (cursorX + n < right) clearWide(row, cursorX + n)
        for (i in cursorX until right - n) row.copyCell(i, row, i + n)
        row.clear(right - n, right, Style.blank(pen))
    }

    /** DECIC and DECBI: insert blank columns at the cursor (or the left margin) in the scroll region. */
    private fun insertColumns(n0: Int, atLeft: Boolean) {
        if (!insideMargins()) return
        val x = if (atLeft) left else cursorX
        val n = minOf(n0, right - x)
        for (y in top until bottom) shiftRight(screen[y], x, right, n)
    }

    /** DECDC and DECFI: delete columns at the cursor (or the left margin) in the scroll region. */
    private fun deleteColumns(n0: Int, atLeft: Boolean) {
        if (!insideMargins()) return
        val x = if (atLeft) left else cursorX
        val n = minOf(n0, right - x)
        val blank = Style.blank(pen)
        for (y in top until bottom) {
            val row = screen[y]
            for (i in x until right - n) row.copyCell(i, row, i + n)
            row.clear(right - n, right, blank)
        }
    }

    // ---- Rectangular area functions (VT420) ----

    /** DECSACE: true if DECCARA and DECRARA change a rectangle, false for a stream of text. */
    private var rectangularAttributes = false

    /** The rectangle of parameters i to i + 3 (top, left, bottom, right; 1-based, inclusive), as 0-based ends. */
    private fun rect(p: Params, i: Int): IntArray? {
        val dy = if (originMode) top else 0
        val dx = if (originMode) left else 0
        val t = p.arg(i, 1) - 1 + dy
        val l = p.arg(i + 1, 1) - 1 + dx
        val b = minOf(p.arg(i + 2, rows) + dy, if (originMode) bottom else rows)
        val r = minOf(p.arg(i + 3, columns) + dx, if (originMode) right else columns)
        if (t >= b || l >= r) return null
        return intArrayOf(t, l, b, r)
    }

    private fun fillRect(p: Params) {
        val ch = p.arg(0, 0)
        if (ch !in 32..126 && ch !in 160..255) return
        val (t, l, b, r) = rect(p, 1) ?: return
        val s = pen
        for (y in t until b) for (x in l until r) screen[y].set(x, ch, s)
    }

    private fun eraseRect(p: Params, selective: Boolean) {
        val (t, l, b, r) = rect(p, 0) ?: return
        for (y in t until b) erase(screen[y], l, r, selective)
    }

    private fun copyRect(p: Params) {
        val (t, l, b, r) = rect(p, 0) ?: return
        val dy = if (originMode) top else 0
        val dx = if (originMode) left else 0
        val dt = p.arg(5, 1) - 1 + dy
        val dl = p.arg(6, 1) - 1 + dx
        val h = minOf(b - t, rows - dt)
        val w = minOf(r - l, columns - dl)
        if (h <= 0 || w <= 0) return
        // Copy through a buffer, so that overlapping areas work.
        val tmp = Array(h) { Row(w) }
        for (y in 0 until h) for (x in 0 until w) tmp[y].copyCell(x, screen[t + y], l + x)
        for (y in 0 until h) for (x in 0 until w) screen[dt + y].copyCell(dl + x, tmp[y], x)
    }

    private fun changeRectAttributes(p: Params, reverse: Boolean) {
        val (t, l, b, r) = rect(p, 0) ?: return
        var set = 0L
        var clear = 0L
        var underlineSet = false
        var underlineClear = false
        for (i in 4 until maxOf(p.size, 5)) {
            when (p.arg(i, 0)) {
                0 -> { clear = clear or Style.BOLD or Style.BLINK or Style.INVERSE; underlineClear = true }
                1 -> set = set or Style.BOLD
                4 -> underlineSet = true
                5 -> set = set or Style.BLINK
                7 -> set = set or Style.INVERSE
                22 -> clear = clear or Style.BOLD
                24 -> underlineClear = true
                25 -> clear = clear or Style.BLINK
                27 -> clear = clear or Style.INVERSE
            }
        }
        fun change(row: Row, x: Int) {
            var s = row.style[x]
            if (reverse) {
                // DECRARA reverses only the attributes it names; 0 means all of them.
                s = s xor (set or (if (p.arg(4, 0) == 0) Style.BOLD or Style.BLINK or Style.INVERSE else 0L))
                if (underlineSet || p.arg(4, 0) == 0) {
                    s = Style.withUnderline(s, if (Style.underline(s) == 0) Style.UNDERLINE_SINGLE else 0)
                }
            } else {
                s = (s and clear.inv()) or set
                if (underlineClear) s = Style.withUnderline(s, 0)
                if (underlineSet) s = Style.withUnderline(s, Style.UNDERLINE_SINGLE)
            }
            row.style[x] = s
            row.touch()
        }
        if (rectangularAttributes) {
            for (y in t until b) for (x in l until r) change(screen[y], x)
        } else {
            // A stream: from (t, l) to (b - 1, r - 1), full rows between.
            for (y in t until b) {
                val from = if (y == t) l else 0
                val until = if (y == b - 1) r else columns
                for (x in from until until) change(screen[y], x)
            }
        }
    }

    // ---- SGR ----

    private fun sgr(p: Params) {
        if (p.size == 0) {
            pen = 0
            penUnderline = 0
            return
        }
        var i = 0
        while (i < p.size) {
            val code = maxOf(p[i], 0)
            when (code) {
                0 -> { pen = 0; penUnderline = 0 }
                1 -> pen = pen or Style.BOLD
                2 -> pen = pen or Style.DIM
                3 -> pen = pen or Style.ITALIC
                4 -> {
                    // 4:n gives the underline style (Kitty): 0 none, 1 single, 2 double, 3 curly, 4 dotted, 5 dashed.
                    val kind = if (p.isSub(i + 1)) p[++i].coerceIn(0, 5) else Style.UNDERLINE_SINGLE
                    pen = Style.withUnderline(pen, kind)
                }
                5, 6 -> pen = pen or Style.BLINK
                7 -> pen = pen or Style.INVERSE
                8 -> pen = pen or Style.INVISIBLE
                9 -> pen = pen or Style.STRIKE
                21 -> pen = Style.withUnderline(pen, Style.UNDERLINE_DOUBLE)
                22 -> pen = pen and (Style.BOLD or Style.DIM).inv()
                23 -> pen = pen and Style.ITALIC.inv()
                24 -> pen = Style.withUnderline(pen, 0)
                25 -> pen = pen and Style.BLINK.inv()
                27 -> pen = pen and Style.INVERSE.inv()
                28 -> pen = pen and Style.INVISIBLE.inv()
                29 -> pen = pen and Style.STRIKE.inv()
                in 30..37 -> pen = Style.withFg(pen, Color.indexed(code - 30))
                38 -> { val (c, used) = extendedColor(p, i); i += used; if (c >= 0) pen = Style.withFg(pen, c) }
                39 -> pen = Style.withFg(pen, Color.DEFAULT)
                in 40..47 -> pen = Style.withBg(pen, Color.indexed(code - 40))
                48 -> { val (c, used) = extendedColor(p, i); i += used; if (c >= 0) pen = Style.withBg(pen, c) }
                49 -> pen = Style.withBg(pen, Color.DEFAULT)
                53 -> pen = pen or Style.OVERLINE
                55 -> pen = pen and Style.OVERLINE.inv()
                58 -> { val (c, used) = extendedColor(p, i); i += used; if (c >= 0) penUnderline = c }
                59 -> penUnderline = 0
                in 90..97 -> pen = Style.withFg(pen, Color.indexed(code - 90 + 8))
                in 100..107 -> pen = Style.withBg(pen, Color.indexed(code - 100 + 8))
            }
            // Skip sub-parameters that no code used.
            i++
            while (i < p.size && p.isSub(i)) i++
        }
    }

    /**
     * Reads the color after 38, 48 or 58 at index i: "5;n" or "2;r;g;b" with ';', or "5:n", "2:r:g:b" or
     * "2:cs:r:g:b" with ':'. Returns the color (or -1) and the number of parameters it used after i.
     */
    private fun extendedColor(p: Params, i: Int): Pair<Int, Int> {
        val sub = p.isSub(i + 1)
        when (p[i + 1]) {
            5 -> {
                val n = p[i + 2]
                return (if (n in 0..255) Color.indexed(n) else -1) to (if (sub) 1 else 2)
            }
            2 -> {
                if (sub) {
                    // Count the sub-parameters: 2:r:g:b or 2:cs:r:g:b.
                    var k = i + 2
                    while (k < p.size && p.isSub(k)) k++
                    val count = k - (i + 2)
                    val first = if (count >= 4) i + 3 else i + 2
                    val r = p[first]; val g = p[first + 1]; val b = p[first + 2]
                    val ok = count >= 3 && r in 0..255 && g in 0..255 && b in 0..255
                    return (if (ok) Color.rgb(r, g, b) else -1) to 1
                }
                val r = p[i + 2]; val g = p[i + 3]; val b = p[i + 4]
                val ok = r in 0..255 && g in 0..255 && b in 0..255
                return (if (ok) Color.rgb(r, g, b) else -1) to 4
            }
        }
        return -1 to (if (sub) 0 else 1)
    }

    // ---- Modes ----

    private fun setAnsiMode(mode: Int, on: Boolean) {
        when (mode) {
            4 -> insertMode = on // IRM
            20 -> newlineMode = on // LNM
        }
    }

    private fun setDecMode(mode: Int, on: Boolean) {
        when (mode) {
            1 -> cursorKeysApp = on // DECCKM
            5 -> reverseVideo = on // DECSCNM
            6 -> { originMode = on; setPosition(0, 0) } // DECOM
            7 -> { autowrap = on; if (!on) pendingWrap = false } // DECAWM
            12 -> cursorBlink = on
            25 -> cursorVisible = on // DECTCEM
            47 -> switchScreen(on, clear = false)
            66 -> keypadApp = on // DECNKM
            69 -> { // DECLRMM
                leftRightMode = on
                if (!on) { left = 0; right = columns }
            }
            1000, 1002, 1003 -> mouseMode = if (on) mode else 0
            1004 -> focusEvents = on
            1006 -> mouseSgr = on
            1047 -> {
                if (on) switchScreen(true, clear = false)
                else if (isAlt) { for (r in alt) r.reset(0); switchScreen(false, clear = false) }
            }
            1048 -> if (on) saveCursor() else restoreCursor()
            1049 -> if (on) {
                if (!isAlt) { saveCursor(); switchScreen(true, clear = true) }
            } else if (isAlt) {
                switchScreen(false, clear = false)
                restoreCursor()
            }
            2004 -> bracketedPaste = on
            2026 -> syncOutput = on
        }
    }

    // ---- Kitty keyboard protocol (https://sw.kovidgoyal.net/kitty/keyboard-protocol/) ----

    // One stack of flags for each screen.
    private val keyboardMain = ArrayDeque<Int>()
    private val keyboardAlt = ArrayDeque<Int>()
    private val keyboardStack get() = if (isAlt) keyboardAlt else keyboardMain

    /** The progressive enhancement flags in use. Only the flags in [Keys.KITTY_SUPPORTED] can be set. */
    val keyboardFlags: Int get() = keyboardStack.lastOrNull() ?: 0

    private fun pushKeyboard(flags: Int) {
        val stack = keyboardStack
        if (stack.size >= 16) stack.removeFirst()
        stack.addLast(flags and Keys.KITTY_SUPPORTED)
    }

    private fun popKeyboard(n: Int) {
        val stack = keyboardStack
        repeat(minOf(n, stack.size)) { stack.removeLast() }
    }

    /** mode 1: set the flags, 2: add these flags, 3: remove these flags. */
    private fun setKeyboard(flags0: Int, mode: Int) {
        val flags = flags0 and Keys.KITTY_SUPPORTED
        val stack = keyboardStack
        val new = when (mode) {
            2 -> keyboardFlags or flags
            3 -> keyboardFlags and flags.inv()
            else -> flags
        }
        if (stack.isEmpty()) stack.addLast(new) else stack[stack.size - 1] = new
    }

    private fun switchScreen(toAlt: Boolean, clear: Boolean) {
        if (toAlt == isAlt) return
        isAlt = toAlt
        screen = if (toAlt) alt else main
        if (toAlt && clear) for (r in alt) r.reset(Style.blank(pen))
        for (r in screen) r.touch()
    }

    /** The DECRQM reply value of a DEC mode: 1 set, 2 reset, 0 not known. */
    private fun reportDecMode(mode: Int) {
        val v: Boolean? = when (mode) {
            1 -> cursorKeysApp; 5 -> reverseVideo; 6 -> originMode; 7 -> autowrap; 12 -> cursorBlink
            25 -> cursorVisible; 47, 1047, 1049 -> isAlt; 66 -> keypadApp; 69 -> leftRightMode
            1000, 1002, 1003 -> mouseMode == mode; 1004 -> focusEvents; 1006 -> mouseSgr
            2004 -> bracketedPaste; 2026 -> syncOutput
            else -> null
        }
        host.write("\u001b[?$mode;${if (v == null) 0 else if (v) 1 else 2}\$y")
    }

    private fun reportAnsiMode(mode: Int) {
        val v: Boolean? = when (mode) { 4 -> insertMode; 20 -> newlineMode; else -> null }
        host.write("\u001b[$mode;${if (v == null) 0 else if (v) 1 else 2}\$y")
    }

    private fun windowOp(p: Params) {
        when (p.arg(0, 0)) {
            14 -> host.write("\u001b[4;${rows * cellHeight};${columns * cellWidth}t")
            16 -> host.write("\u001b[6;$cellHeight;${cellWidth}t")
            18 -> host.write("\u001b[8;$rows;${columns}t")
            22 -> { titleStack.add(title); if (titleStack.size > 10) titleStack.removeAt(0) }
            23 -> if (titleStack.isNotEmpty()) setTitle(titleStack.removeAt(titleStack.size - 1))
        }
    }

    private fun setTitle(t: String?) {
        if (t == title) return
        title = t
        host.title(t)
    }

    // ---- Resets ----

    private fun softReset() {
        cursorVisible = true; insertMode = false; originMode = false; autowrap = true
        keypadApp = false; cursorKeysApp = false
        top = 0; bottom = rows; left = 0; right = columns; leftRightMode = false
        pen = 0; protectedPen = false
        g0Graphics = false; g1Graphics = false; gl1 = false
        for (s in arrayOf(savedMain, savedAlt)) { s.x = 0; s.y = 0; s.pen = 0; s.pendingWrap = false; s.origin = false }
        pendingWrap = false
    }

    private fun fullReset() {
        if (isAlt) switchScreen(false, clear = false)
        softReset()
        for (r in main) r.reset(0)
        for (r in alt) r.reset(0)
        cursorX = 0; cursorY = 0
        newlineMode = false; bracketedPaste = false; reverseVideo = false
        mouseMode = 0; mouseSgr = false; focusEvents = false; syncOutput = false
        cursorShape = 0; cursorBlink = true
        resetTabs()
        palette.reset()
        host.colorsChanged()
        setTitle(null)
        lastPrinted = -1
        penLink = 0
        penUnderline = 0
        keyboardMain.clear()
        keyboardAlt.clear()
    }

    // ---- OSC ----

    override fun osc(data: String, bel: Boolean) {
        val end = if (bel) "\u0007" else "\u001b\\"
        val semi = data.indexOf(';')
        val num = (if (semi < 0) data else data.substring(0, semi)).toIntOrNull() ?: return
        val arg = if (semi < 0) "" else data.substring(semi + 1)
        when (num) {
            0, 2 -> setTitle(arg)
            4 -> {
                val parts = arg.split(';')
                var i = 0
                while (i + 1 < parts.size) {
                    val index = parts[i].toIntOrNull()
                    if (index != null && index in 0..255) {
                        if (parts[i + 1] == "?") host.write("\u001b]4;$index;${rgbText(palette.colors[index])}$end")
                        else parseColor(parts[i + 1])?.let { palette.colors[index] = it; host.colorsChanged() }
                    }
                    i += 2
                }
            }
            7 -> workingDirectory = arg
            8 -> {
                // OSC 8;params;uri: the text after it links to the URI, until an empty URI. The id parameter
                // joins parts of one link (for example a link that a program draws in two places).
                val uri = arg.substringAfter(';', "")
                penLink = if (uri.isEmpty() || uri.length > 2048) 0 else {
                    val idParam = arg.substringBefore(';').split(':').firstOrNull { it.startsWith("id=") } ?: ""
                    val key = "$idParam\u0000$uri"
                    linkIds.getOrPut(key) { links.add(uri); links.size }
                }
            }
            133 -> shellMark(arg)
            10, 11, 12 -> {
                // One OSC can set the next ones too: OSC 10;fg;bg sets 10 and 11.
                for ((k, spec) in arg.split(';').withIndex()) {
                    val which = num + k
                    if (which > 12) break
                    val index = Palette.FOREGROUND + (which - 10)
                    if (spec == "?") host.write("\u001b]$which;${rgbText(palette.colors[index])}$end")
                    else parseColor(spec)?.let { palette.colors[index] = it; host.colorsChanged() }
                }
            }
            52 -> {
                // OSC 52;targets;base64. Reading the clipboard ("?") is not allowed, for security.
                val payload = arg.substringAfter(';', "")
                if (payload != "?") runCatching { String(Base64.getMimeDecoder().decode(payload), Charsets.UTF_8) }.getOrNull()?.let(host::clipboard)
            }
            104 -> {
                if (arg.isEmpty()) palette.reset()
                else for (s in arg.split(';')) s.toIntOrNull()?.takeIf { it in 0..255 }?.let(palette::reset)
                host.colorsChanged()
            }
            110, 111, 112 -> { palette.reset(Palette.FOREGROUND + num - 110); host.colorsChanged() }
        }
    }

    /**
     * OSC 133 (shell integration, as FinalTerm and most terminals use it): A a prompt starts, B the input
     * starts, C the output starts, D;code the command ended. The mark goes on the cursor row.
     */
    private fun shellMark(arg: String) {
        val row = screen[cursorY]
        when (arg.firstOrNull()) {
            'A' -> row.marks = row.marks or Row.MARK_PROMPT
            'B' -> row.marks = row.marks or Row.MARK_INPUT
            'C' -> row.marks = row.marks or Row.MARK_OUTPUT
            'D' -> {
                row.marks = row.marks or Row.MARK_END
                row.exitCode = arg.split(';').getOrNull(1)?.toIntOrNull()
            }
        }
    }

    // ---- DCS ----

    override fun dcs(params: Params, intermediates: Int, final: Int, data: String) {
        when {
            intermediates == DOLLAR && final == 'q'.code -> { // DECRQSS
                val value = when (data) {
                    "m" -> sgrText() + "m"
                    "r" -> "${top + 1};${bottom}r"
                    "s" -> "${left + 1};${right}s"
                    " q" -> "${(when (cursorShape) { 0 -> 2; 1 -> 4; else -> 6 }) - (if (cursorBlink) 1 else 0)} q"
                    "\"q" -> "${if (protectedPen) 1 else 0}\"q"
                    else -> null
                }
                host.write(if (value == null) "\u001bP0\$r\u001b\\" else "\u001bP1\$r$value\u001b\\")
            }
            intermediates == PLUS && final == 'q'.code -> { // XTGETTCAP
                for (hex in data.split(';')) {
                    val name = runCatching { hex.chunked(2).map { it.toInt(16).toChar() }.joinToString("") }.getOrNull()
                    val value = when (name) {
                        "TN", "name" -> "xterm-256color"
                        "Co", "colors" -> "256"
                        "RGB" -> "8/8/8"
                        else -> null
                    }
                    if (value == null) host.write("\u001bP0+r$hex\u001b\\")
                    else host.write("\u001bP1+r$hex=${value.toByteArray().joinToString("") { "%02X".format(it) }}\u001b\\")
                }
            }
        }
    }

    /** The SGR parameters of the pen, for DECRQSS. */
    private fun sgrText(): String {
        val out = mutableListOf("0")
        val s = pen
        if (s and Style.BOLD != 0L) out += "1"
        if (s and Style.DIM != 0L) out += "2"
        if (s and Style.ITALIC != 0L) out += "3"
        when (Style.underline(s)) { 0 -> {}; 1 -> out += "4"; else -> out += "4:${Style.underline(s)}" }
        if (s and Style.BLINK != 0L) out += "5"
        if (s and Style.INVERSE != 0L) out += "7"
        if (s and Style.INVISIBLE != 0L) out += "8"
        if (s and Style.STRIKE != 0L) out += "9"
        fun color(c: Int, base: Int, ext: Int) = when {
            Color.isDefault(c) -> null
            Color.isRgb(c) -> "$ext:2::${(c shr 16) and 255}:${(c shr 8) and 255}:${c and 255}"
            Color.index(c) < 8 -> "${base + Color.index(c)}"
            else -> "$ext:5:${Color.index(c)}"
        }
        color(Style.fg(s), 30, 38)?.let { out += it }
        color(Style.bg(s), 40, 48)?.let { out += it }
        return out.joinToString(";")
    }

    // ---- Resize ----

    /** Changes the size. The main screen reflows: wrapped lines join and wrap again at the new width. */
    fun resize(newColumns: Int, newRows: Int) {
        require(newColumns >= 2 && newRows >= 1) { "size $newColumns x $newRows" }
        if (newColumns == columns && newRows == rows) return

        // The main screen. In the alternate screen, the main cursor is the saved one.
        val cx = if (isAlt) savedMain.x else cursorX
        val cy = if (isAlt) savedMain.y else cursorY
        val wrapPending = if (isAlt) savedMain.pendingWrap else pendingWrap
        val (nx, ny) = reflow(newColumns, newRows, cx, cy, wrapPending)

        // The alternate screen: cut or extend, no reflow.
        val newAlt = Array(newRows) { y -> (if (y < alt.size) alt[y] else Row(newColumns)).also { it.resize(newColumns) } }
        alt = newAlt

        columns = newColumns
        rows = newRows
        top = 0; bottom = rows; left = 0; right = columns
        val oldTabs = tabs
        resetTabs()
        oldTabs.copyInto(tabs, 0, 0, minOf(oldTabs.size, tabs.size))

        if (isAlt) {
            screen = alt
            savedMain.x = nx; savedMain.y = ny; savedMain.pendingWrap = false
            cursorX = cursorX.coerceIn(0, columns - 1)
            cursorY = cursorY.coerceIn(0, rows - 1)
            pendingWrap = false
        } else {
            screen = main
            cursorX = nx; cursorY = ny
            pendingWrap = wrapPending && nx == columns - 1
        }
        savedAlt.x = minOf(savedAlt.x, columns - 1); savedAlt.y = minOf(savedAlt.y, rows - 1)
        for (r in screen) r.touch()
    }

    /** Rewraps the history and the main screen. Returns the new cursor column and row. */
    private fun reflow(newColumns: Int, newRows: Int, cx0: Int, cy: Int, wrapPending: Boolean): Pair<Int, Int> {
        val all = ArrayList<Row>(history.size + main.size)
        for (i in 0 until history.size) all += history[i]
        all.addAll(main)
        val cursorRow = history.size + cy
        var cx = cx0
        if (cx > 0 && main[cy].cp[cx] == Row.WIDE_TAIL) cx--

        // Drop the empty rows below the cursor.
        var last = all.size - 1
        while (last > cursorRow && all[last].usedColumns() == 0 && !all[last - 1].wrapped) last--

        val out = ArrayList<Row>(last + 1)
        var newX = 0
        var newY = 0
        var i = 0
        while (i <= last) {
            // One logical line: rows i to j, where each row but the last wrapped.
            var j = i
            while (j < last && all[j].wrapped) j++
            var cur = Row(newColumns)
            var col = 0
            for (k in i..j) {
                cur.marks = cur.marks or all[k].marks
                all[k].exitCode?.let { cur.exitCode = it }
                val r = all[k]
                val used = if (k < j) r.columns else r.usedColumns()
                val n = if (k == cursorRow) maxOf(used, minOf(cx + 1, r.columns)) else used
                for (x in 0 until n) {
                    val c = r.cp[x]
                    if (c == Row.WIDE_TAIL) continue
                    val w = if (c <= 0) 1 else maxOf(Width.of(c), 1)
                    if (col + w > newColumns) {
                        cur.wrapped = true
                        out += cur
                        cur = Row(newColumns)
                        col = 0
                    }
                    cur.copyCell(col, r, x)
                    if (w == 2 && col + 1 < newColumns) cur.copyCell(col + 1, r, x + 1)
                    if (k == cursorRow && x == cx) { newX = col; newY = out.size }
                    col += w
                }
            }
            out += cur
            i = j + 1
        }
        // A pending wrap: the cursor goes after the char if the row has room, else the wrap stays pending.
        if (wrapPending && newX < newColumns - 1) newX++

        // The screen is the last newRows rows, but it must hold the cursor.
        val start = maxOf(0, minOf(out.size - newRows, newY))
        history.replace(out.subList(0, start))
        val screenRows = Array(newRows) { y -> if (start + y < out.size) out[start + y] else Row(newColumns) }
        main = screenRows
        return newX.coerceIn(0, newColumns - 1) to (newY - start).coerceIn(0, newRows - 1)
    }

    // ---- Text ----

    /**
     * The text from (startRow, startCol) to (endRow, endCol), both included. Rows count as in [row].
     * A wrapped row joins the next one with no newline. Trailing spaces of each line are cut.
     */
    fun text(startRow: Int, startCol: Int, endRow: Int, endCol: Int): String {
        val sb = StringBuilder()
        for (y in startRow..endRow) {
            val r = row(y)
            val from = if (y == startRow) startCol else 0
            val until = if (y == endRow) minOf(endCol + 1, r.columns) else r.columns
            val lineStart = sb.length
            r.text(from, until, sb)
            if (!r.wrapped || y == endRow) {
                var e = sb.length
                while (e > lineStart && sb[e - 1] == ' ') e--
                sb.setLength(e)
                if (y != endRow) sb.append('\n')
            }
        }
        return sb.toString()
    }

    /** The visible screen as text, one line per row, trailing spaces cut. For tests and debugging. */
    fun screenText(): String = (0 until rows).joinToString("\n") { screen[it].toString().trimEnd() }

    /** Sends pasted text to the program. Removes ESC and C1 controls; LF and CR LF become CR. */
    fun paste(text: String) {
        val clean = text.replace(Regex("[\u001b\u0080-\u009f]"), "").replace(Regex("\r?\n"), "\r")
        host.write(if (bracketedPaste) "\u001b[200~$clean\u001b[201~" else clean)
    }

    companion object {
        private val Q = Parser.pack('?')
        private val GT = Parser.pack('>')
        private val LT = Parser.pack('<')
        private val EQ = Parser.pack('=')
        private val DOLLAR = Parser.pack('$')
        private val Q_DOLLAR = Parser.pack('?', '$')
        private val SPACE = Parser.pack(' ')
        private val BANG = Parser.pack('!')
        private val QUOTE = Parser.pack('"')
        private val APOSTROPHE = Parser.pack('\'')
        private val STAR = Parser.pack('*')
        private val PLUS = Parser.pack('+')

        /**
         * The DEC special graphics set for 0x5F to 0x7E (https://vt100.net/docs/vt100-ug/table3-9.html):
         * blank, diamond, checker board, the HT, FF, CR and LF symbols, degree, plus-minus, the NL and VT symbols,
         * 4 corners, crossing lines, scan lines 1, 3, 5, 7 and 9, 4 tees, vertical line, less or equal,
         * greater or equal, pi, not equal, pound, centered dot.
         */
        private const val DEC_GRAPHICS = " ◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·"

        /** Parses an X11 color: #rgb to #rrrrggggbbbb (the high bits), or rgb:r/g/b with 1 to 4 hex digits (scaled). */
        fun parseColor(spec: String): Int? {
            fun scale(h: String): Int? {
                if (h.isEmpty() || h.length > 4) return null
                val v = h.toIntOrNull(16) ?: return null
                return v * 255 / ((1 shl (4 * h.length)) - 1)
            }
            val parts: List<String> = when {
                spec.startsWith("rgb:") -> spec.substring(4).split('/').takeIf { it.size == 3 } ?: return null
                spec.startsWith("#") -> {
                    val h = spec.substring(1)
                    if (h.isEmpty() || h.length % 3 != 0 || h.length > 12) return null
                    val n = h.length / 3
                    // #rgb means the high bits: #f00 is ff0000, not scaled.
                    return listOf(h.substring(0, n), h.substring(n, 2 * n), h.substring(2 * n)).map {
                        val v = it.toIntOrNull(16) ?: return null
                        if (n == 1) v shl 4 else v ushr (4 * (n - 2))
                    }.let { (r, g, b) -> 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b }
                }
                else -> return null
            }
            val (r, g, b) = parts.map { scale(it) ?: return null }
            return 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
        }

        /** The X11 rgb:rrrr/gggg/bbbb form of an ARGB color, as xterm replies. */
        fun rgbText(argb: Int): String {
            fun c(v: Int) = "%04x".format(v * 257)
            return "rgb:${c((argb shr 16) and 255)}/${c((argb shr 8) and 255)}/${c(argb and 255)}"
        }
    }
}
