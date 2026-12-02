package com.spizganed.mtty
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatTableTest {
    @Test fun headerRowsAndAlignment() {
        val t = table(listOf("| | VLC | fps |", "|---|---|---:|", "| No compositor | 52 | 36 |", "| KWin | 57 | 47 |")) as Block.Table
        assertEquals(listOf("", "VLC", "fps"), t.header)
        assertEquals(listOf(listOf("No compositor", "52", "36"), listOf("KWin", "57", "47")), t.rows)
        assertEquals(listOf(false, false, true), t.end)
    }

    @Test fun noSeparatorMeansNoHeader() {
        val t = table(listOf("| a | b |", "| c | d |")) as Block.Table
        assertEquals(null, t.header)
        assertEquals(2, t.rows.size)
    }

    @Test fun escapedPipeStaysInTheCell() {
        val t = table(listOf("| x | a \\| b |")) as Block.Table
        assertEquals(listOf("x", "a | b"), t.rows[0])
    }

    @Test fun widestColumnsShrinkToFit() {
        val w = intArrayOf(300, 60, 500)
        fitColumns(w, 600, 100)
        assertEquals(600, w.sum())
        assertEquals(60, w[1])
        assertEquals(w[0], w[2])
    }

    @Test fun floorKeepsColumnsReadable() {
        val w = intArrayOf(300, 300, 300)
        fitColumns(w, 200, 100)
        assertEquals(listOf(100, 100, 100), w.toList())
    }
}
