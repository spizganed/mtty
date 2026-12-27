package com.spizganed.mtty

import com.spizganed.mtty.term.GlideCursor
import com.spizganed.mtty.ui.kit.TextEdit
import com.spizganed.mtty.ui.kit.textEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FluidTextTest {
    @Test fun findsTheEdit() {
        assertEquals(TextEdit(3 until 3, 3 until 4), textEdit("hel", "hell"))
        assertEquals(TextEdit(1 until 2, 1 until 1), textEdit("abc", "ac"))
        assertEquals(TextEdit(0 until 5, 0 until 0), textEdit("hello", ""))
        assertEquals(TextEdit(1 until 3, 1 until 2), textEdit("wrng", "wog"))
        // The same letter again: one of them is new.
        assertEquals(1, textEdit("aa", "aaa").added.count())
    }

    @Test fun theCursorArrivesAndNeverPasses() {
        val c = GlideCursor()
        assertFalse(c.step(100f, 0f, 0.008f))
        assertEquals(100f, c.left)
        var frames = 0
        var stretched = false
        while (c.step(160f, 40f, 0.008f)) { frames++; assertTrue(c.left <= 160.01f && c.left + c.stretch <= 160.01f); if (c.stretch > 3f) stretched = true; check(frames < 100) }
        assertEquals(160f, c.left); assertEquals(0f, c.stretch); assertEquals(40f, c.top)
        assertTrue("$frames frames", stretched && frames in 10..45)
    }
}
