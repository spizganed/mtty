package com.spizganed.mtty

import com.spizganed.mtty.platform.VoiceBands
import com.spizganed.mtty.platform.VoiceMeter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class VoiceMeterTest {
    private fun tone(rate: Int, amp: Int, vararg hz: Int) = ShortArray(rate / 2) { i -> hz.sumOf { sin(2 * PI * it * i / rate) * amp }.toInt().toShort() }
    private fun bands(rate: Int, pcm: ShortArray, gain: Float = 1f): FloatArray { var last = FloatArray(0); VoiceBands(rate).feed(pcm, pcm.size, gain) { _, b -> last = b.copyOf() }; return last }
    private fun FloatArray.top() = indices.maxBy { this[it] }

    @Test fun eachSoundHasItsBands() {
        for (rate in listOf(16_000, 24_000)) {
            val low = bands(rate, tone(rate, 2_000, 250)); val mid = bands(rate, tone(rate, 1_000, 1_200)); val high = bands(rate, tone(rate, 700, 5_000))
            assertTrue("$rate: ${low.top()} ${mid.top()} ${high.top()}", low.top() in 1..4 && mid.top() in 9..13 && high.top() in 20..23)
            assertTrue(listOf(low, mid, high).all { it.max() > 0.6f && it.count { x -> x > 0.3f } <= 6 })
            assertEquals(0f, bands(rate, ShortArray(rate)).max())
        }
        var n = 0
        VoiceBands(16_000).feed(ShortArray(16_000), 16_000) { _, _ -> n++ }
        assertEquals(60, n)
    }

    @Test fun aQuietMicrophoneShowsTheSame() {
        val usual = bands(16_000, tone(16_000, 1_400, 420)); val quiet = bands(16_000, tone(16_000, 280, 420), gain = 5f)
        usual.zip(quiet).forEach { (a, b) -> assertEquals(a, b, 0.03f) }
    }

    @Test fun meterWaitsForTheSound() {
        val m = VoiceMeter()
        val out = FloatArray(VoiceBands.BANDS)
        fun put(at: Long, x: Float) = m.put(at, FloatArray(VoiceBands.BANDS) { x })
        fun read(at: Long): Float { m.read(at, out); return out[5] }
        put(100, 0.4f); put(110, 0.9f); put(120, 0.2f); put(300, 1f)
        assertEquals(listOf(0f, 0.9f, 0.2f, 0f), listOf(50L, 115L, 130L, 250L).map(::read))
        m.clear(); assertEquals(0f, read(400))
    }

    @Test fun talkingOverTheVoice() {
        val t = com.spizganed.mtty.platform.TalkOver()
        val easy = com.spizganed.mtty.platform.Interrupt.EASY; val hard = com.spizganed.mtty.platform.Interrupt.HARD
        fun run(kind: com.spizganed.mtty.platform.Interrupt, vararg l: Float) = l.map { t.feed(it, kind) }
        // Headphones: soft words with gaps go through as one piece, a click does not.
        assertTrue(run(easy, 0f, 0.03f, 0f, 0f, 0.005f).none { it })
        val words = run(easy, 0.016f, 0.02f, 0.03f, 0.028f, 0f, 0f, 0.004f, 0f, 0.03f, 0.02f)
        assertEquals(listOf(false, false) + List(8) { true }, words)
        // The loudspeaker: its own echo never opens it, a user over a small echo does.
        t.reset()
        assertTrue(run(hard, *FloatArray(120) { if (it % 7 < 4) 0.045f else 0.02f }).none { it })
        t.reset()
        assertTrue(run(hard, *FloatArray(60) { 0.008f }).none { it })
        assertTrue(run(hard, *FloatArray(8) { 0.05f }).last())
    }

    @Test fun itLearnsTheMicrophone() {
        val easy = com.spizganed.mtty.platform.Interrupt.EASY
        // The same person at a quiet, a normal and a hot microphone.
        for (gain in listOf(0.2f, 1f, 4f)) {
            val level = com.spizganed.mtty.platform.SpeechLevel()
            val speech = List(60) { floatArrayOf(0.03f, 0.036f, 0.02f, 0.004f, 0.028f)[it % 5] * gain }
            repeat(4) { speech.forEach(level::frame); level.lineEnd(true) }
            // A cough with no words teaches nothing.
            val usual = level.usual; repeat(30) { level.frame(0.2f) }; level.lineEnd(false); assertEquals(usual, level.usual)
            val t = com.spizganed.mtty.platform.TalkOver(level)
            assertTrue("$gain breath", List(20) { t.feed(0.007f * gain, easy) }.none { it })
            assertTrue("$gain soft speech", List(4) { t.feed(0.018f * gain, easy) }.last())
            val g = com.spizganed.mtty.platform.VoiceGate(level)
            // The room before the first word: the gate learns its noise there.
            assertTrue("$gain room", List(20) { g.feed(0.0004f * gain) }.none { it })
            assertTrue("$gain gate", List(4) { g.feed(0.012f * gain) }.last())
        }
    }
}
