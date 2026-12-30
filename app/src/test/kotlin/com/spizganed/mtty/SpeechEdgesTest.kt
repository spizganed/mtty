package com.spizganed.mtty

import com.spizganed.mtty.platform.SpeechEdges
import com.spizganed.mtty.platform.SpeechEdges.Edge
import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechEdgesTest {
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
}
