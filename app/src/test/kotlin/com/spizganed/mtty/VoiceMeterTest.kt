package com.spizganed.mtty

import com.spizganed.mtty.platform.VoiceBands
import com.spizganed.mtty.platform.VoiceMeter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class VoiceMeterTest {
    private fun tone(hz: Double, loud: Int) = ShortArray(16_000) { if (it < 4_000) 0 else (sin(2 * PI * hz * it / 16_000) * loud).toInt().toShort() }
    private fun bands(pcm: ShortArray): List<FloatArray> = buildList { VoiceBands(16_000).feed(pcm, pcm.size) { _, b -> add(b) } }

    @Test fun eachToneHasItsBand() {
        val low = bands(tone(170.0, 6_000))
        assertTrue(low.size in 85..95)
        assertTrue(low.take(20).all { b -> b.all { it == 0f } })
        val b = low[30]
        assertTrue("${b.toList()}", b[0] > 0.8f)
        // A quiet voice fills the range too.
        assertTrue(bands(tone(950.0, 700))[30][2] > 0.8f)
    }

    @Test fun meterWaitsForTheSound() {
        val m = VoiceMeter(); val out = FloatArray(1)
        m.put(100, floatArrayOf(0.4f)); m.put(110, floatArrayOf(0.9f)); m.put(120, floatArrayOf(0.2f)); m.put(300, floatArrayOf(1f))
        m.read(50, out); assertEquals(0f, out[0])
        m.read(125, out); assertEquals(0.9f, out[0])
        m.read(130, out); assertEquals(0.2f, out[0])
        m.read(250, out); assertEquals(0f, out[0])
        m.clear(); m.read(400, out); assertEquals(0f, out[0])
    }

    private fun loud(vararg parts: Pair<Int, Int>) = parts.flatMap { (ms, amp) -> List(ms * 16) { i -> (sin(2 * PI * 420 * i / 16_000) * amp).toInt().toShort() } }.toShortArray()
    private fun size(pcm: ShortArray) = buildList { VoiceBands(16_000, com.spizganed.mtty.platform.SpeechLevel()).feed(pcm, pcm.size) { _, b -> add(b.average().toFloat()) } }

    @Test fun theUserIsAsLargeAsLoud() {
        // Speech, a hole as the noise filter makes it, a breath, soft speech, loud speech.
        val s = size(loud(500 to 1800, 300 to 0, 200 to 90, 400 to 450, 400 to 3600))
        fun at(ms: Int) = s[ms * 90 / 1000]
        assertTrue("breath ${at(950)}", at(950) < 0.15f)
        assertEquals(0f, at(700))
        assertTrue("soft ${at(1200)} normal ${at(400)} loud ${at(1700)}", at(1200) in 0.12f..0.6f && at(400) > at(1200) && at(1700) > at(1200) + 0.2f)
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
