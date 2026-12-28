package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.ui.text.style.TextAlign
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatTableTest {
    @Test fun headerRowsAndAlignment() {
        val t = table(listOf("| | VLC | fps |", "|---|---|---:|", "| No compositor | 52 | 36 |", "| KWin | 57 | 47 |")) as Block.Table
        assertEquals(listOf("", "VLC", "fps"), t.header)
        assertEquals(listOf(listOf("No compositor", "52", "36"), listOf("KWin", "57", "47")), t.rows)
        assertEquals(listOf(TextAlign.Start, TextAlign.Start, TextAlign.End), t.align)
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

    @Test fun fourColumnsFitWithoutSplittingWordsWhenPossible() {
        val w = intArrayOf(80, 260, 80, 200)
        val words = intArrayOf(80, 100, 60, 90)
        fitColumnsToWords(w, words, 360)
        assertEquals(360, w.sum())
        for (i in w.indices) assert(w[i] >= words[i]) { "col $i (${w[i]}) < word floor (${words[i]})" }

        // Only a column whose own word is too wide shrinks below its word floor.
        val longWord = intArrayOf(40, 280, 60, 60)
        fitColumnsToWords(longWord, intArrayOf(40, 280, 60, 60), 360)
        assertEquals(listOf(40, 200, 60, 60), longWord.toList())
    }

    @Test fun aBreakIsANewLineAndTheMiddleIsCentred() {
        val t = table(listOf("| a |", "|:---:|", "| x<br>y |")) as Block.Table
        assertEquals(listOf(TextAlign.Center), t.align)
        assertEquals("x\ny", t.rows[0][0])
    }

    @Test fun narrowColumnsFillTheWidth() {
        val w = intArrayOf(100, 201)
        fillColumns(w, 1000)
        assertEquals(1000, w.sum())
        val wide = intArrayOf(700, 700)
        fillColumns(wide, 1000)
        assertEquals(1400, wide.sum())
    }

    @Test fun plainTextHasNoMarkdownSigns() {
        val md = "## Title\n\nA **bold** `code` ~~old~~ [link](https://a.b).\n\n- [x] done\n- [ ] open\n1. one\n\n> a\n> b\n\n| h | i |\n|---|---|\n| 1 | 2 |"
        assertEquals("Title\n\nA bold code old link.\n\n☑ done\n☐ open\n1. one\n\na\nb\n\nh | i\n1 | 2", plainText(md))
    }

    @Test fun aQuoteLeavesRoomForTheAnswer() {
        assertEquals("> a\n>\n> b\n\n", quoted("a\n\nb\n"))
    }
}
