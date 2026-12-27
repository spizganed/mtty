package com.spizganed.mtty

import com.spizganed.mtty.platform.SpeechEdges
import com.spizganed.mtty.platform.SpeechEdges.Edge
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

    @Test fun aLongLineIsCutInItsQuietestGap() {
        val pcm = FloatArray(16_000 * 10) { if (it in 96_000..100_800) 0.001f else if (it in 60_000..62_000) 0f else 0.2f }
        assertEquals(98_400f, quietCut(pcm, 16_000, 150_000).toFloat(), 1_000f)
    }

    @Test fun aHintUsesTheFewestPieces() {
        val pieces = setOf("\u2581", "\u2581C", "l", "a", "u", "d", "e", "la", "ude", "\u2581Co", "\u2581code", "C", "o")
        assertEquals("\u2581C la ude \u2581code", hintLine("Claude code", pieces))
        assertNull(hintLine("Zed", pieces))
    }
}
