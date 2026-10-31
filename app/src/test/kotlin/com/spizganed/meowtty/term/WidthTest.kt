package com.spizganed.meowtty.term

import org.junit.Assert.assertEquals
import org.junit.Test

class WidthTest {
    private fun w(s: String) = Width.of(s.codePointAt(0))

    @Test fun ascii() {
        assertEquals(1, w("a"))
        assertEquals(1, w(" "))
        assertEquals(0, Width.of(0x07))
        assertEquals(0, Width.of(0x7F))
    }

    @Test fun latinAndBoxDrawing() {
        assertEquals(1, w("é"))
        assertEquals(1, w("─"))
        assertEquals(1, w("█"))
        assertEquals(1, Width.of(0x00AD)) // The soft hyphen shows.
    }

    @Test fun combiningAndFormat() {
        assertEquals(0, Width.of(0x0301)) // Combining acute accent.
        assertEquals(0, Width.of(0x200D)) // ZWJ.
        assertEquals(0, Width.of(0xFE0F)) // Variation selector 16.
        assertEquals(0, Width.of(0x1160)) // Hangul Jungseong filler.
        assertEquals(0, Width.of(0xE0100)) // Variation selector 17 (plane 14).
    }

    @Test fun wide() {
        assertEquals(2, w("日"))
        assertEquals(2, w("한"))
        assertEquals(2, w("Ａ")) // Fullwidth A.
        assertEquals(2, w("🐱"))
        assertEquals(2, w("🙂"))
        assertEquals(2, Width.of(0x20000)) // CJK extension B.
        assertEquals(2, Width.of(0x3FFFD)) // Unassigned, but wide by default.
    }

    @Test fun narrowSymbols() {
        assertEquals(1, w("☺")) // Text presentation by default.
        assertEquals(1, Width.of(0x1F1E6)) // A regional indicator: 1 alone.
    }
}
