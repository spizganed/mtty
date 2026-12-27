package com.spizganed.mtty

import com.spizganed.mtty.platform.SpeechLevel
import com.spizganed.mtty.platform.VoiceLoudness
import com.spizganed.mtty.platform.VoiceMeter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class VoiceMeterTest {
    private fun loud(amp: Int, user: SpeechLevel?) = buildList { VoiceLoudness(16_000, user).feed(ShortArray(8_000) { (sin(2 * PI * 420 * it / 16_000) * amp).toInt().toShort() }, 8_000) { _, l -> add(l) } }

    @Test fun louderIsLarger() {
        assertTrue(loud(1800, SpeechLevel()).size in 42..48)
        val (breath, soft, normal, shout) = listOf(120, 600, 1400, 5000).map { loud(it, SpeechLevel())[20] }
        assertTrue("$breath $soft $normal $shout", breath < 0.18f && soft in 0.3f..0.55f && normal in 0.7f..0.9f && shout > 0.9f)
        // A quiet microphone that it knows gives the same picture.
        val quiet = SpeechLevel().also { l -> repeat(6) { List(60) { 0.006f }.forEach(l::frame); l.lineEnd(true) } }
        assertEquals(normal, loud(280, quiet)[20], 0.03f)
    }

    @Test fun aGapBetweenWordsFallsSoftly() {
        val pcm = ShortArray(16_000) { if (it < 8_000) (sin(2 * PI * 420 * it / 16_000) * 1400).toInt().toShort() else 0 }
        val l = buildList { VoiceLoudness(16_000, SpeechLevel()).feed(pcm, pcm.size) { _, x -> add(x) } }
        assertTrue(l[49] in 0.3f..0.7f) // 0.05 s after the word
        assertTrue(l.last() < 0.05f)
    }

    @Test fun meterWaitsForTheSound() {
        val m = VoiceMeter()
        m.put(100, 0.4f); m.put(110, 0.9f); m.put(120, 0.2f); m.put(300, 1f)
        assertEquals(listOf(0f, 0.9f, 0.2f, 0f), listOf(50L, 125L, 130L, 250L).map(m::read))
        m.clear(); assertEquals(0f, m.read(400))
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
