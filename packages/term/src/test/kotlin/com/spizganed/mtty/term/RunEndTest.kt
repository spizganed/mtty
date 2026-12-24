package com.spizganed.mtty.term

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The split of a row into runs: each run ends past its start, so the drawing of a row always ends. */
class RunEndTest {
    @Test fun everyCodePointMovesOn() {
        for (cp in 0..0xFF) {
            val row = Row(4)
            for (x in 0 until 4) row.set(x, cp, 0)
            val links = BooleanArray(4)
            for (x in 0 until 4) assertTrue("U+$cp at $x", runEnd(row, x, 4, links) in x + 1..4)
        }
    }

    @Test fun asciiIsOneRunAndAWideCharTakesItsTail() {
        val row = Row(6)
        "ab".forEachIndexed { i, c -> row.set(i, c.code, 0) }
        row.set(2, 0x4E2D, 0)
        row.set(3, Row.WIDE_TAIL, 0)
        row.set(4, 'c'.code, 0)
        val links = BooleanArray(6)
        assertEquals(2, runEnd(row, 0, 6, links))
        assertEquals(4, runEnd(row, 2, 6, links))
        assertEquals(5, runEnd(row, 4, 6, links))
    }
}
