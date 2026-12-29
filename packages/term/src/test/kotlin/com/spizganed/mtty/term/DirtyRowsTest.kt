package com.spizganed.mtty.term

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.Random

/**
 * Correctness tests for dirty-row tracking, scroll-skip caching, fast search, and edge cases
 * (scrollback, resize, alternate screen, selection, cursor, wide chars, combining marks, OSC 133, full reset).
 */
class DirtyRowsTest {
    @Before fun library() = assumeTrue("libmtty-vt-host.so is missing", GhosttyTerminal.available)

    private fun GhosttyTerminal.put(s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        feed(b, 0, b.size)
    }

    private fun versions(t: GhosttyTerminal) = LongArray(t.rows) { t.row(it).version }

    @Test fun partialEditOnlyBumpsDirtyRow() {
        val t = GhosttyTerminal(40, 10, 100)
        try {
            t.put((0 until 10).joinToString("\r\n") { "line $it" })
            val before = versions(t)

            t.put("\u001b[4;1Hedits here")
            val after = versions(t)

            assertNotEquals(before[3], after[3])
            assertEquals("edits here", t.row(3).toString().trimEnd())
            for (y in 0 until 10) {
                if (y != 3) assertEquals("row $y should not change", before[y], after[y])
            }
        } finally {
            t.close()
        }
    }

    @Test fun cursorOnlyMoveLeavesRowsClean() {
        val t = GhosttyTerminal(40, 10, 100)
        try {
            t.put("hello world\r\nsecond line")
            val before = versions(t)

            t.put("\u001b[1;5H")
            assertEquals(4, t.cursorX)
            assertEquals(0, t.cursorY)
            val after = versions(t)
            for (y in 0 until 10) assertEquals(before[y], after[y])
        } finally {
            t.close()
        }
    }

    @Test fun syncInfoBetweenFeedsPreservesDirtyRows() {
        val t = GhosttyTerminal(40, 10, 100)
        try {
            t.put((0 until 10).joinToString("\r\n") { "row $it" })
            versions(t)

            // Feed row 1, then query cursorX (which calls syncInfo without syncRows), then feed row 6.
            t.put("\u001b[2;1HUPDATED_1")
            assertEquals(1, t.cursorY)
            t.put("\u001b[7;1HUPDATED_6")

            assertEquals("UPDATED_1", t.row(1).toString().trimEnd())
            assertEquals("UPDATED_6", t.row(6).toString().trimEnd())
            assertEquals("row 0", t.row(0).toString().trimEnd())
        } finally {
            t.close()
        }
    }

    @Test fun scrollAndInPlaceEditInSameFeed() {
        val t = GhosttyTerminal(30, 6, 100)
        try {
            t.put((0 until 6).joinToString("\r\n") { "L$it" })
            val v0 = versions(t)
            val row2Ref = t.row(2)

            // Scroll 1 line AND edit row 1 (which used to be row 2 before the scroll) in one feed!
            t.put("\r\nL6\u001b[2;1HMODIFIED")
            assertEquals("L1", t.row(0).toString().trimEnd())
            assertEquals("MODIFIED", t.row(1).toString().trimEnd())
            assertEquals("L3", t.row(2).toString().trimEnd())
            assertEquals("L6", t.row(5).toString().trimEnd())
            // Row 0 (was row 1) should keep its version; row 1 (was row 2, then modified) must bump.
            assertEquals(v0[1], t.row(0).version)
            assertTrue(row2Ref === t.row(1))
            assertNotEquals(v0[2], t.row(1).version)
            // Scrollback has L0.
            assertEquals("L0", t.row(-1).toString().trimEnd())
        } finally {
            t.close()
        }
    }

    @Test fun scrollChangesWrapFlagOnPreviousBottomRow() {
        val t = GhosttyTerminal(5, 4, 100)
        try {
            t.put("aaaaa\r\nbbbbb\r\nccccc\r\nddddd")
            assertFalse(t.row(3).wrapped)
            // Writing 'e' at col 5 wraps row 3 and scrolls by 1.
            t.put("e")
            assertTrue("row 2 (former bottom row) must now be wrapped", t.row(2).wrapped)
            assertEquals("ddddd", t.row(2).toString().trimEnd())
            assertEquals("e", t.row(3).toString().trimEnd())
            assertEquals("ddddde", t.text(2, 0, 3, 0))
        } finally {
            t.close()
        }
    }

    @Test fun altScreenEnterEditAndReturn() {
        val t = GhosttyTerminal(30, 6, 100)
        try {
            t.put("main 0\r\nmain 1\r\nmain 2")
            versions(t)

            t.put("\u001b[?1049h\u001b[1;1Halt screen text")
            assertTrue(t.isAlt)
            assertEquals("alt screen text", t.row(0).toString().trimEnd())
            assertEquals("", t.row(1).toString().trimEnd())

            t.put("\u001b[?1049l")
            assertFalse(t.isAlt)
            assertEquals("main 0", t.row(0).toString().trimEnd())
            assertEquals("main 1", t.row(1).toString().trimEnd())
            assertEquals("main 2", t.row(2).toString().trimEnd())
        } finally {
            t.close()
        }
    }

    @Test fun resizeAndAltScreenResize() {
        val t = GhosttyTerminal(20, 6, 100)
        try {
            t.put("0123456789abcdefghij\r\nsecond")
            versions(t)

            t.resize(10, 4)
            assertEquals(10, t.columns)
            assertEquals(4, t.rows)
            // Reflowed across rows / scrollback
            assertTrue(t.screenText().contains("second"))

            t.put("\u001b[?1049h\u001b[HALT_CONTENT")
            assertEquals("ALT_CONTENT".take(10), t.row(0).toString().trimEnd())
            t.resize(20, 6)
            t.put("\u001b[?1049l")
            assertFalse(t.isAlt)
            assertTrue(t.screenText().contains("second"))
        } finally {
            t.close()
        }
    }

    @Test fun wideCharsAndCombiningMarkUpdates() {
        val t = GhosttyTerminal(20, 4, 100)
        try {
            t.put("漢e\u0301A")
            assertEquals('漢'.code, t.row(0).cp[0])
            assertEquals(Row.WIDE_TAIL, t.row(0).cp[1])
            assertEquals('e'.code, t.row(0).cp[2])
            assertEquals("\u0301", t.row(0).extraAt(2))

            // Change only the combining mark on the same base codepoint 'e'.
            t.put("\u001b[1;3He\u0302")
            assertEquals('e'.code, t.row(0).cp[2])
            assertEquals("\u0302", t.row(0).extraAt(2))

            // Overwrite with plain 'e' (removes combining mark).
            t.put("\u001b[1;3He")
            assertEquals('e'.code, t.row(0).cp[2])
            assertEquals(null, t.row(0).extraAt(2))

            // Overwrite tail of wide char with narrow char.
            t.put("\u001b[1;2HX")
            assertEquals('X'.code, t.row(0).cp[1])
        } finally {
            t.close()
        }
    }

    @Test fun osc133MarksOnCleanRow() {
        val t = GhosttyTerminal(30, 5, 100)
        try {
            t.put("$ ls")
            versions(t)
            // Send only an OSC 133 mark without writing any characters.
            t.put("\u001b]133;D;42\u0007")
            assertTrue((t.row(0).marks and Row.MARK_END) != 0)
            assertEquals(42, t.row(0).exitCode)
        } finally {
            t.close()
        }
    }

    @Test fun fullResetClearsScreenAndState() {
        val t = GhosttyTerminal(30, 6, 100)
        try {
            t.put("\u001b[1;31mstyled text\r\n漢字\u001b[?25l\u001b[?1049hALT")
            versions(t)

            // RIS (ESC c)
            t.put("\u001bc")
            assertFalse(t.isAlt)
            assertTrue(t.cursorVisible)
            assertEquals(0, t.cursorX)
            assertEquals(0, t.cursorY)
            for (y in 0 until t.rows) {
                val r = t.row(y)
                assertEquals("", r.toString().trimEnd())
                for (x in 0 until t.columns) {
                    assertEquals(0, r.cp[x])
                    assertEquals(0L, r.style[x])
                }
            }
        } finally {
            t.close()
        }
    }

    @Test fun searchAsciiAndUnicodeAndWideAcrossScrollback() {
        val t = GhosttyTerminal(30, 4, 100)
        try {
            t.put("Alpha beta ALPHA\r\n")
            t.put("漢字テスト target\r\n")
            t.put("café CAFÉ\r\n")
            t.put("line 3\r\n")
            t.put("line 4 alpha\r\n")
            t.put("line 5")

            val asciiHits = t.find("alpha") { it(); true }!!
            assertEquals(3, asciiHits.size)
            assertEquals(0, asciiHits[0].start)
            assertEquals(4, asciiHits[0].end)
            assertEquals(11, asciiHits[1].start)
            assertEquals(15, asciiHits[1].end)
            assertEquals(7, asciiHits[2].start)
            assertEquals(11, asciiHits[2].end)

            val wideHits = t.find("漢字") { it(); true }!!
            assertEquals(1, wideHits.size)
            assertEquals(0, wideHits[0].start)
            assertEquals(3, wideHits[0].end) // covers both wide chars including wide tail

            val unicodeHits = t.find("café") { it(); true }!!
            assertEquals(2, unicodeHits.size)
            assertEquals(0, unicodeHits[0].start)
            assertEquals(3, unicodeHits[0].end)
            assertEquals(5, unicodeHits[1].start)
            assertEquals(8, unicodeHits[1].end)
        } finally {
            t.close()
        }
    }

    @Test fun incrementalSyncMatchesFreshSnapshot() {
        val inc = GhosttyTerminal(40, 12, 200)
        val batch = GhosttyTerminal(40, 12, 200)
        try {
            val rng = Random(42)
            val ops = arrayOf(
                "hello world ",
                "\r\n",
                "\u001b[1;32mGREEN\u001b[0m",
                "\u001b[38;2;120;200;40mRGB\u001b[0m",
                "\u001b[4:3m\u001b[58;5;196mUL\u001b[0m",
                "漢字e\u0301",
                "\u001b[3;5Hedit",
                "\u001b[1;1H",
                "\u001b[K",
                "\u001b]8;;https://example.com\u0007link\u001b]8;;\u0007",
                "\u001b]133;A\u0007",
                "\u001b]133;D;7\u0007",
            )
            for (step in 0 until 250) {
                when (rng.nextInt(30)) {
                    0 -> {
                        val c = 20 + rng.nextInt(40)
                        val r = 6 + rng.nextInt(12)
                        inc.resize(c, r)
                        batch.resize(c, r)
                    }
                    1 -> {
                        val seq = "\u001b[?1049h"
                        inc.put(seq); batch.put(seq)
                    }
                    2 -> {
                        val seq = "\u001b[?1049l"
                        inc.put(seq); batch.put(seq)
                    }
                    3 -> {
                        val seq = "\u001bc"
                        inc.put(seq); batch.put(seq)
                    }
                    else -> {
                        val seq = ops[rng.nextInt(ops.size)]
                        inc.put(seq); batch.put(seq)
                    }
                }
                // Force incremental sync on `inc` every step (sometimes only info, sometimes full screen).
                if ((step and 3) == 0) {
                    inc.cursorX
                } else {
                    for (y in 0 until inc.rows) inc.row(y)
                }
            }
            // Compare full screen state between incremental-synced and batch-synced terminals.
            assertEquals(batch.columns, inc.columns)
            assertEquals(batch.rows, inc.rows)
            assertEquals(batch.isAlt, inc.isAlt)
            assertEquals(batch.cursorX, inc.cursorX)
            assertEquals(batch.cursorY, inc.cursorY)
            assertEquals(batch.cursorVisible, inc.cursorVisible)
            assertEquals(batch.scrolledRows, inc.scrolledRows)
            for (y in 0 until batch.rows) {
                val a = inc.row(y)
                val b = batch.row(y)
                assertEquals("wrapped at row $y", b.wrapped, a.wrapped)
                assertEquals("marks at row $y", b.marks, a.marks)
                assertEquals("exitCode at row $y", b.exitCode, a.exitCode)
                for (x in 0 until batch.columns) {
                    assertEquals("cp at ($x,$y)", b.cp[x], a.cp[x])
                    assertEquals("style at ($x,$y)", b.style[x], a.style[x])
                    assertEquals("extra at ($x,$y)", b.extraAt(x), a.extraAt(x))
                    assertEquals("ul at ($x,$y)", b.underlineColorAt(x), a.underlineColorAt(x))
                    assertEquals("link uri at ($x,$y)", batch.hyperlink(b.linkAt(x)), inc.hyperlink(a.linkAt(x)))
                }
            }
        } finally {
            inc.close()
            batch.close()
        }
    }

    /** libghostty gives the number of a style that nobody uses any more to the next one: the same cells can then mean another color. */
    @Test fun aStyleNumberThatIsUsedAgainShowsTheNewColor() {
        for (n in 1..4) {
            val t = GhosttyTerminal(20, 5, 100)
            val fresh = GhosttyTerminal(20, 5, 100)
            try {
                t.put("\u001b[38;2;1;1;1mworking")
                t.row(0)
                var all = "\u001b[38;2;1;1;1mworking"
                val more = (2..n + 1).joinToString("") { "\r\u001b[0m\u001b[2K\u001b[38;2;$it;1;1mworking" }
                t.put(more); all += more
                fresh.put(all)
                for (x in 0 until 7) assertEquals("redraws $n, cell $x", fresh.row(0).style[x], t.row(0).style[x])
                // The same with a scroll in between
                val scroll = "\r\n".repeat(5) + "\u001b[1;1H\u001b[0m\u001b[2K\u001b[38;2;9;$n;1mworking"
                t.put(scroll); fresh.put(scroll)
                for (y in 0 until 5) for (x in 0 until 20) assertEquals("scroll $n, $y $x", fresh.row(y).style[x], t.row(y).style[x])
            } finally { t.close(); fresh.close() }
        }
    }
}
