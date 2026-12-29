package com.spizganed.mtty

import com.spizganed.mtty.platform.SpeechEdges
import com.spizganed.mtty.platform.SpeechEdges.Edge
import com.spizganed.mtty.platform.SpeechLine
import com.spizganed.mtty.platform.hintLine
import com.spizganed.mtty.platform.quietCut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParakeetTest {
    @Test fun aLineStartsPausesAndEnds() {
        val e = SpeechEdges()
        fun run(voice: Float, frames: Int) = (1..frames).mapNotNull { e.feed(voice) }
        assertEquals(emptyList<Edge>(), run(0.9f, 2)) // a click
        assertEquals(emptyList<Edge>(), run(0.1f, 50))
        assertEquals(listOf(Edge.START), run(0.9f, 30))
        assertEquals(emptyList<Edge>(), run(0.1f, 5)) // the gap between two words
        assertEquals(emptyList<Edge>(), run(0.55f, 30)) // soft speech keeps it open
        assertEquals(listOf(Edge.PAUSE), run(0.1f, 10)); assertEquals(true, e.pausing)
        run(0.9f, 5); assertEquals(false, e.pausing)
        assertEquals(listOf(Edge.PAUSE, Edge.END), run(0.1f, 30))
        assertEquals(false, e.open)
    }

    @Test fun aLongerEndThresholdKeepsNormalPausesOpen() {
        val e = SpeechEdges(end = 18)
        fun run(voice: Float, frames: Int) = (1..frames).mapNotNull { e.feed(voice) }
        assertEquals(listOf(Edge.START), run(0.9f, 10))
        assertEquals(listOf(Edge.PAUSE), run(0.1f, 14)) // 448 ms: still open for end=18
        assertEquals(true, e.open)
        assertEquals(listOf(Edge.END), run(0.1f, 4)) // 576 ms: now ends
        assertEquals(false, e.open)
    }

    @Test fun aLongLineIsCutInItsQuietestGap() {
        val pcm = FloatArray(16_000 * 10) { if (it in 96_000..100_800) 0.001f else if (it in 60_000..62_000) 0f else 0.2f }
        assertEquals(98_400f, quietCut(pcm, 16_000, 150_000).toFloat(), 1_000f)
    }

    @Test fun aHintUsesTheFewestPieces() {
        val pieces = setOf("\u2581", "\u2581C", "l", "a", "u", "d", "e", "la", "ude", "\u2581Co", "\u2581code", "C", "o")
        assertEquals("\u2581C la ude \u2581code", hintLine("Claude code", pieces))
        assertNull(hintLine("Zed", pieces))
    }

    @Test fun anHourWithNoPauseStaysSmall() {
        val line = SpeechLine()
        var at = 0
        repeat(16_000 * 3600 / 512) {
            line.add(FloatArray(512) { (at + it).toFloat() }); at += 512
            if (line.n > 16_000 * 14) {
                val next = line.pcm[200_000]
                line.drop(200_000, "word")
                assertEquals(next, line.pcm[0])
            }
        }
        assertEquals((at - 1).toFloat(), line.pcm[line.n - 1])
        assertEquals(256_000, line.pcm.size)
        line.words = "end"
        assertEquals(at / 200_000, line.text().split(' ').size)
    }
}
