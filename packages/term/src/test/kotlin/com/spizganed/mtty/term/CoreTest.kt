package com.spizganed.mtty.term

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tests of a terminal core. Each core has a subclass that makes it with [newCore]. */
abstract class CoreTest {
    abstract fun newCore(columns: Int, rows: Int, history: Int, host: TerminalHost): TermCore

    private class Host : TerminalHost {
        val written = StringBuilder()
        var title: String? = null
        var clip: String? = null
        var bells = 0
        override fun write(text: String) { written.append(text) }
        override fun title(title: String?) { this.title = title }
        override fun clipboard(text: String) { clip = text }
        override fun bell() { bells++ }
    }

    private val host = Host()

    protected fun term(cols: Int = 10, rows: Int = 4, history: Int = 100) = newCore(cols, rows, history, host)

    protected fun TermCore.put(s: String): TermCore { feed(s.toByteArray()); return this }

    private fun TermCore.lines(): List<String> = screenText().split("\n")

    private fun TermCore.cursor() = cursorY to cursorX

    // ---- Text and wrap ----

    @Test fun printsAndMovesCursor() {
        val t = term().put("abc")
        assertEquals("abc", t.lines()[0])
        assertEquals(0 to 3, t.cursor())
    }

    @Test fun crLf() {
        val t = term().put("ab\r\ncd")
        assertEquals(listOf("ab", "cd", "", ""), t.lines())
    }

    @Test fun autowrapIsPending() {
        val t = term(5, 3).put("abcde")
        assertEquals(0 to 4, t.cursor()) // The cursor stays on the last column.
        t.put("f")
        assertEquals(listOf("abcde", "f", ""), t.lines())
        assertTrue(t.row(0).wrapped)
    }

    @Test fun noAutowrapOverwritesLastColumn() {
        val t = term(5, 2).put("\u001b[?7labcdefg")
        assertEquals("abcdg", t.lines()[0])
    }

    @Test fun crClearsPendingWrap() {
        val t = term(5, 2).put("abcde\rX")
        assertEquals(listOf("Xbcde", ""), t.lines())
    }

    @Test fun scrollIntoHistory() {
        val t = term(5, 2).put("1\r\n2\r\n3\r\n4")
        assertEquals(listOf("3", "4"), t.lines())
        assertEquals(2, t.historySize)
        assertEquals("1", t.row(-2).toString().trim())
        assertEquals("2", t.row(-1).toString().trim())
    }

    @Test fun historyCapacity() {
        val t = term(5, 2, history = 3)
        for (i in 1..10) t.put("$i\r\n")
        assertEquals(3, t.historySize)
        assertEquals("7", t.row(-3).toString().trim())
    }

    // ---- Wide chars and graphemes ----

    @Test fun wideChars() {
        val t = term(6, 2).put("日本")
        assertEquals("日本", t.lines()[0])
        assertEquals(0 to 4, t.cursor())
        assertEquals(Row.WIDE_TAIL, t.row(0).cp[1])
    }

    @Test fun wideCharWrapsWhenNoRoom() {
        val t = term(5, 2).put("abcd日")
        assertEquals(listOf("abcd", "日"), t.lines())
        assertTrue(t.row(0).wrapped)
    }

    @Test fun overwriteHalfOfWideChar() {
        val t = term(6, 1).put("日本\u001b[2Gx")
        assertEquals(" x本", t.lines()[0])
    }

    @Test fun combiningMarkJoinsCell() {
        val t = term(6, 1).put("éx")
        assertEquals("éx", t.lines()[0])
        assertEquals(0 to 2, t.cursor())
    }

    @Test fun emojiWithVariationSelector() {
        val t = term(6, 1).put("🐱️a")
        assertEquals("🐱️a", t.lines()[0])
        assertEquals(0 to 3, t.cursor())
    }

    // ---- Cursor ----

    @Test fun cursorPosition() {
        val t = term().put("\u001b[3;5H")
        assertEquals(2 to 4, t.cursor())
        t.put("\u001b[H")
        assertEquals(0 to 0, t.cursor())
        t.put("\u001b[99;99H")
        assertEquals(3 to 9, t.cursor())
    }

    @Test fun relativeMoves() {
        val t = term().put("\u001b[3;5H\u001b[A\u001b[2D\u001b[B\u001b[3C")
        assertEquals(2 to 5, t.cursor())
    }

    @Test fun saveRestoreCursor() {
        val t = term().put("\u001b[2;3H\u001b[1m\u001b7\u001b[H\u001b[0m\u001b8x")
        assertEquals(1 to 3, t.cursor())
        assertTrue(t.row(1).style[2] and Style.BOLD != 0L)
    }

    @Test fun tabs() {
        val t = term(20, 1).put("a\tb\tc")
        assertEquals("a       b       c", t.lines()[0])
        t.put("\r\u001b[3g\u001b[5G\u001bH\r\tx")
        assertEquals(0 to 5, t.cursor())
    }

    @Test fun backspace() {
        val t = term().put("abc\b\bX")
        assertEquals("aXc", t.lines()[0])
    }

    // ---- Erase ----

    @Test fun eraseLine() {
        val t = term().put("abcdef\u001b[3G\u001b[K")
        assertEquals("ab", t.lines()[0])
        t.put("\r\u001b[1Kz") // 1K erases up to the cursor, inclusive: "b" stays.
        assertEquals("zb", t.lines()[0])
    }

    @Test fun eraseDisplay() {
        val t = term(5, 3).put("aaaaa\r\nbbbbb\r\nccccc\u001b[2;3H\u001b[J")
        assertEquals(listOf("aaaaa", "bb", ""), t.lines())
        t.put("\u001b[1J")
        assertEquals(listOf("", "", ""), t.lines())
    }

    @Test fun eraseUsesBackground() {
        val t = term(5, 1).put("\u001b[41m\u001b[2K")
        assertEquals(Color.indexed(1), Style.bg(t.row(0).style[0]))
        assertEquals(0L, t.row(0).style[0] and Style.BOLD)
    }

    @Test fun eraseChars() {
        val t = term().put("abcdef\u001b[2G\u001b[2X")
        assertEquals("a  def", t.lines()[0])
    }

    @Test fun selectiveEraseKeepsProtected() {
        val t = term().put("\u001b[1\"qab\u001b[0\"qcd\r\u001b[?K")
        assertEquals("ab", t.lines()[0])
    }

    @Test fun clearHistory() {
        val t = term(5, 2).put("1\r\n2\r\n3\u001b[3J")
        assertEquals(0, t.historySize)
    }

    // ---- Insert and delete ----

    @Test fun insertAndDeleteChars() {
        val t = term().put("abcdef\u001b[2G\u001b[2@")
        assertEquals("a  bcdef", t.lines()[0])
        t.put("\u001b[3P")
        assertEquals("acdef", t.lines()[0])
    }

    @Test fun insertMode() {
        val t = term().put("abc\u001b[1G\u001b[4hX\u001b[4lY")
        assertEquals("XYbc", t.lines()[0].substring(0, 4))
        assertEquals("XYbc", t.lines()[0])
    }

    @Test fun insertModeMovesWideChar() {
        val t = term(8, 1).put("🐱\r\u001b[4h日")
        assertEquals("日🐱", t.lines()[0])
    }

    @Test fun insertAndDeleteLines() {
        val t = term(5, 4).put("1\r\n2\r\n3\r\n4\u001b[2H\u001b[L")
        assertEquals(listOf("1", "", "2", "3"), t.lines())
        t.put("\u001b[2M")
        assertEquals(listOf("1", "3", "", ""), t.lines())
        assertEquals(0, t.historySize)
    }

    // ---- Scroll regions ----

    @Test fun scrollRegion() {
        val t = term(5, 4).put("1\r\n2\r\n3\r\n4\u001b[2;3r\u001b[3H\nX")
        assertEquals(listOf("1", "3", "X", "4"), t.lines())
        assertEquals(0, t.historySize) // A region below row 0 keeps nothing.
    }

    @Test fun reverseIndexAtTop() {
        val t = term(5, 3).put("1\r\n2\r\n3\u001b[H\u001bM")
        assertEquals(listOf("", "1", "2"), t.lines())
    }

    @Test fun scrollUpAndDown() {
        val t = term(5, 3).put("1\r\n2\r\n3\u001b[S")
        assertEquals(listOf("2", "3", ""), t.lines())
        t.put("\u001b[2T")
        assertEquals(listOf("", "", "2"), t.lines())
    }

    @Test fun leftRightMargins() {
        val t = term(6, 2).put("abcdef\u001b[?69h\u001b[2;4s\u001b[1;2H\u001b[@")
        assertEquals("a bcef", t.lines()[0])
    }

    @Test fun originMode() {
        val t = term(5, 5).put("\u001b[2;4r\u001b[?6h\u001b[HX\u001b[9;1HY")
        assertEquals(listOf("", "X", "", "Y", ""), t.lines())
    }

    // ---- SGR ----

    @Test fun sgrBasics() {
        val t = term().put("\u001b[1;3;4;31;42mx\u001b[0my")
        val s = t.row(0).style[0]
        assertTrue(s and Style.BOLD != 0L)
        assertTrue(s and Style.ITALIC != 0L)
        assertEquals(Style.UNDERLINE_SINGLE, Style.underline(s))
        assertEquals(Color.indexed(1), Style.fg(s))
        assertEquals(Color.indexed(2), Style.bg(s))
        assertEquals(0L, t.row(0).style[1])
    }

    @Test fun sgrExtendedColors() {
        val t = term().put("\u001b[38;5;196;48;2;1;2;3mx\u001b[38:2::10:20:30;48:5:17my\u001b[38:2:7:8:9mz")
        assertEquals(Color.indexed(196), Style.fg(t.row(0).style[0]))
        assertEquals(Color.rgb(1, 2, 3), Style.bg(t.row(0).style[0]))
        assertEquals(Color.rgb(10, 20, 30), Style.fg(t.row(0).style[1]))
        assertEquals(Color.indexed(17), Style.bg(t.row(0).style[1]))
        assertEquals(Color.rgb(7, 8, 9), Style.fg(t.row(0).style[2]))
    }

    @Test fun sgrUnderlineStyles() {
        val t = term().put("\u001b[4:3mx\u001b[4:0my\u001b[21mz")
        assertEquals(Style.UNDERLINE_CURLY, Style.underline(t.row(0).style[0]))
        assertEquals(0, Style.underline(t.row(0).style[1]))
        assertEquals(Style.UNDERLINE_DOUBLE, Style.underline(t.row(0).style[2]))
    }

    @Test fun sgrBrightAndDefaults() {
        val t = term().put("\u001b[91;104mx\u001b[39;49my")
        assertEquals(Color.indexed(9), Style.fg(t.row(0).style[0]))
        assertEquals(Color.indexed(12), Style.bg(t.row(0).style[0]))
        assertEquals(0L, t.row(0).style[1])
    }

    // ---- Modes and screens ----

    @Test fun alternateScreen() {
        val t = term(5, 2).put("main\u001b[?1049h")
        assertTrue(t.isAlt)
        assertEquals(listOf("", ""), t.lines())
        t.put("alt\u001b[?1049l")
        assertFalse(t.isAlt)
        assertEquals(listOf("main", ""), t.lines())
        assertEquals(0 to 4, t.cursor())
    }

    @Test fun alternateScreenHasNoHistory() {
        val t = term(5, 2).put("\u001b[?1049h1\r\n2\r\n3\r\n")
        assertEquals(0, t.historySize)
    }

    @Test fun lineDrawing() {
        val t = term().put("\u001b(0lqk\u001b(Bq")
        assertEquals("┌─┐q", t.lines()[0])
        t.put("\r\n\u000Eq\u000Fq")
        assertEquals("qq", t.lines()[1]) // G1 is ASCII here.
    }

    @Test fun repeat() {
        val t = term().put("a\u001b[3b")
        assertEquals("aaaa", t.lines()[0])
    }

    @Test fun modesForTheApp() {
        val t = term().put("\u001b[?1h\u001b[?2004h\u001b[?1002h\u001b[?1006h\u001b[?25l")
        assertTrue(t.cursorKeysApp)
        assertTrue(t.bracketedPaste)
        assertEquals(1002, t.mouseMode)
        assertTrue(t.mouseSgr)
        assertFalse(t.cursorVisible)
    }

    @Test fun cursorShape() {
        val t = term().put("\u001b[6 q")
        assertEquals(2, t.cursorShape)
        assertFalse(t.cursorBlink)
    }

    @Test fun fullReset() {
        val t = term().put("\u001b[1mab\u001b[?1hX\u001bc")
        assertEquals(listOf("", "", "", ""), t.lines())
        assertFalse(t.cursorKeysApp)
    }

    // ---- Replies ----

    @Test fun deviceAttributes() {
        term().put("\u001b[c\u001b[>c")
        assertEquals("\u001b[?62;22c\u001b[>1;10;0c", host.written.toString())
    }

    @Test fun cursorReport() {
        term().put("\u001b[2;3H\u001b[6n")
        assertEquals("\u001b[2;3R", host.written.toString())
    }

    @Test fun modeReport() {
        term().put("\u001b[?2004h\u001b[?2004\$p\u001b[?9999\$p")
        assertEquals("\u001b[?2004;1\$y\u001b[?9999;0\$y", host.written.toString())
    }

    @Test fun sizeReport() {
        term(80, 24).put("\u001b[18t")
        assertEquals("\u001b[8;24;80t", host.written.toString())
    }

    @Test fun decrqssSgr() {
        term().put("\u001b[1;31m\u001bP\$qm\u001b\\")
        assertEquals("\u001bP1\$r0;1;31m\u001b\\", host.written.toString())
    }

    // ---- OSC ----

    @Test fun oscTitle() {
        val t = term().put("\u001b]2;hello\u0007")
        assertEquals("hello", t.title)
        assertEquals("hello", host.title)
        t.put("\u001b[22t\u001b]0;other\u001b\\\u001b[23t")
        assertEquals("hello", t.title)
    }

    @Test fun oscColors() {
        val t = term().put("\u001b]4;1;#ff8000\u0007\u001b]4;1;?\u0007")
        assertEquals(0xFFFF8000.toInt(), t.palette.colors[1])
        assertEquals("\u001b]4;1;rgb:ffff/8080/0000\u0007", host.written.toString())
        t.put("\u001b]104;1\u0007")
        assertEquals(Palette.DEFAULTS[1], t.palette.colors[1])
    }

    @Test fun oscForegroundQuery() {
        term().put("\u001b]10;?\u001b\\")
        assertEquals("\u001b]10;rgb:e3e3/e1e1/dcdc\u001b\\", host.written.toString())
    }

    @Test fun oscClipboard() {
        term().put("\u001b]52;c;aGVsbG8gd29ybGQ=\u0007")
        assertEquals("hello world", host.clip)
    }


    @Test fun osc8Hyperlinks() {
        val t = term(20, 2).put("a\u001b]8;;https://x.dev/1\u0007link\u001b]8;;\u0007b\u001b]8;id=7;https://x.dev/1\u001b\\c")
        assertEquals(0, t.row(0).linkAt(0))
        val id = t.row(0).linkAt(1)
        assertEquals("https://x.dev/1", t.hyperlink(id))
        assertEquals(id, t.row(0).linkAt(4))
        assertEquals(0, t.row(0).linkAt(5))
    }

    @Test fun eraseRemovesLink() {
        val t = term(10, 1).put("\u001b]8;;https://x\u0007ab\u001b]8;;\u0007\r\u001b[K")
        assertEquals(0, t.row(0).linkAt(0))
    }

    @Test fun underlineColor() {
        val t = term().put("\u001b[4;58;5;196mx\u001b[58:2::1:2:3my\u001b[59mz\u001b[58;5;1m\u001b[0mw")
        assertEquals(Color.indexed(196), t.row(0).underlineColorAt(0))
        assertEquals(Color.rgb(1, 2, 3), t.row(0).underlineColorAt(1))
        assertEquals(0, t.row(0).underlineColorAt(2))
        assertEquals(0, t.row(0).underlineColorAt(3)) // SGR 0 resets it.
    }

    @Test fun shellMarks() {
        val t = term(20, 4).put("\u001b]133;A\u0007$ \u001b]133;B\u0007ls\r\n\u001b]133;C\u0007out\r\n\u001b]133;D;2\u0007")
        assertEquals(Row.MARK_PROMPT or Row.MARK_INPUT, t.row(0).marks)
        assertEquals(Row.MARK_OUTPUT, t.row(1).marks)
        assertEquals(Row.MARK_END, t.row(2).marks)
        assertEquals(2, t.row(2).exitCode)
    }

    @Test fun marksSurviveReflow() {
        val t = term(10, 4).put("\u001b]133;A\u0007abcdefghijkl\r\nx")
        t.resize(20, 4)
        assertEquals(Row.MARK_PROMPT, t.row(0).marks)
        assertEquals("abcdefghijkl", t.lines()[0])
    }

    // ---- Resize and reflow ----

    @Test fun reflowNarrower() {
        val t = term(10, 3).put("abcdefgh\r\nxy")
        t.resize(4, 3)
        assertEquals(listOf("abcd", "efgh", "xy"), t.lines())
        assertEquals(2 to 2, t.cursor())
        t.resize(3, 3)
        assertEquals(listOf("def", "gh", "xy"), t.lines())
        assertEquals("abc", t.row(-1).toString())
    }

    @Test fun reflowWiderJoinsWrappedRows() {
        val t = term(4, 4).put("abcdefgh\r\nxy")
        assertEquals(listOf("abcd", "efgh", "xy", ""), t.lines())
        t.resize(10, 4)
        assertEquals(listOf("abcdefgh", "xy", "", ""), t.lines())
        assertEquals(1 to 2, t.cursor())
    }

    @Test fun reflowPullsHistoryBack() {
        val t = term(5, 2).put("1\r\n2\r\n3\r\n4")
        t.resize(5, 4)
        assertEquals(listOf("1", "2", "3", "4"), t.lines())
        assertEquals(0, t.historySize)
        assertEquals(3 to 1, t.cursor())
    }

    @Test fun shrinkRowsKeepsCursor() {
        val t = term(5, 4).put("1\r\n2\r\n3")
        t.resize(5, 2)
        assertEquals(listOf("2", "3"), t.lines())
        assertEquals(1 to 1, t.cursor())
    }

    @Test fun shrinkRowsDropsEmptyRowsBelowCursor() {
        val t = term(5, 4).put("1")
        t.resize(5, 2)
        assertEquals(listOf("1", ""), t.lines())
        assertEquals(0, t.historySize)
    }

    @Test fun reflowWideChars() {
        val t = term(6, 2).put("ab日本")
        t.resize(5, 2)
        assertEquals(listOf("ab日", "本"), t.lines())
    }

    @Test fun reflowInAltScreenKeepsMain() {
        val t = term(10, 3).put("abcdefgh\u001b[?1049hX")
        t.resize(4, 3)
        t.put("\u001b[?1049l")
        assertEquals(listOf("abcd", "efgh", ""), t.lines())
    }

    // ---- Text ----

    @Test fun textJoinsWrappedRows() {
        val t = term(4, 3).put("abcdefgh\r\nxy  ")
        assertEquals("abcdefgh\nxy", t.text(0, 0, 2, 3))
    }

    @Test fun pasteBracketed() {
        val t = term().put("\u001b[?2004h")
        t.paste("a\nb\u001bc")
        assertEquals("\u001b[200~a\rbc\u001b[201~", host.written.toString())
    }

    @Test fun bell() {
        term().put("\u0007")
        assertEquals(1, host.bells)
    }

    // ---- Find ----

    private fun TermCore.find(query: String) = find(query) { it(); true }!!

    @Test fun findsInHistoryAndScreenIgnoringCase() {
        val t = term(cols = 10, rows = 2).put("Meow one\r\nnothing\r\nmeow two\r\nlast")
        val hits = t.find("MEOW")
        assertEquals(2, hits.size)
        assertEquals(0 to 3, hits[0].start to hits[0].end)
        // The first hit is in the history: its line is older than the second one.
        assertTrue(hits[0].line < hits[1].line)
        assertEquals(t.scrolledRows + 0, hits[1].line) // "meow two" is the top row of the screen
        assertTrue(t.find("").isEmpty())
        assertTrue(t.find("purr").isEmpty())
    }

    @Test fun findGoesInPartsWhileOutputComes() {
        val t = term(cols = 10, rows = 3, history = 400).put((1..300).joinToString("\r\n") { "cat $it" })
        val first = t.scrolledRows - t.historySize
        var parts = 0
        // New output between two parts moves every row up. No old row is lost or found twice, and the new rows are not of this search.
        val hits = t.find("cat") { it(); parts++; t.put("\r\ncat new"); true }!!
        assertEquals(3, parts)
        assertEquals((first until first + 300).toList(), hits.map { it.line })
        // The rows that left the history meanwhile are not read.
        t.put((1..390).joinToString("") { "\r\ncat $it" })
        assertTrue(t.find("cat") { it(); t.put("\r\n".repeat(200)); true }!!.size < 403)
        // False ends it.
        assertEquals(null, t.find("cat") { it(); false })
    }

    @Test fun findCountsAWideCharacterAsTwoCells() {
        val t = term(cols = 10, rows = 2).put("猫x猫")
        val hits = t.find("x猫")
        assertEquals(1, hits.size)
        assertEquals(2 to 4, hits[0].start to hits[0].end)
    }
}
