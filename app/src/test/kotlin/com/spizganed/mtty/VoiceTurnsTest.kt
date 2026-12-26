package com.spizganed.mtty

import com.spizganed.mtty.platform.TurnCutter
import com.spizganed.mtty.platform.tidySpeech
import com.spizganed.mtty.ui.kit.helperNote
import com.spizganed.mtty.ui.kit.withoutVoiceNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceTurnsTest {
    private fun TurnCutter.run(chance: Float, frames: Int, guarded: Boolean = false, ended: Boolean = false) = (1..frames).map { feed(chance, guarded, ended) }.filter { it != TurnCutter.Event.None }

    @Test fun aTurnStartsWithSpeechAndEndsWithAPause() {
        val c = TurnCutter()
        assertEquals(emptyList<TurnCutter.Event>(), c.run(0.9f, 2) + c.run(0f, 5)) // a click
        assertEquals(listOf(TurnCutter.Event.Start), c.run(0.9f, 20))
        // A stop to think in the middle of a sentence goes on; the same pause after a whole sentence ends the turn.
        assertEquals(emptyList<TurnCutter.Event>(), c.run(0f, TurnCutter.PAUSE_ENDED + 2))
        c.run(0.9f, 5)
        assertEquals(listOf(TurnCutter.Event.End), c.run(0f, TurnCutter.PAUSE_ENDED, ended = true))
        assertEquals(listOf(TurnCutter.Event.Start, TurnCutter.Event.End), c.run(0.9f, 5) + c.run(0f, TurnCutter.PAUSE_OPEN))
    }

    @Test fun anEchoDoesNotInterruptTheVoice() {
        val c = TurnCutter()
        assertEquals(emptyList<TurnCutter.Event>(), c.run(0.7f, 50, guarded = true) + c.run(0.95f, 5, guarded = true) + c.run(0f, 1, guarded = true))
        assertEquals(listOf(TurnCutter.Event.Start), c.run(0.95f, 8, guarded = true))
    }

    @Test fun aRepeatOfTheModelShowsOnce() {
        assertEquals("Ask not what your country is.", tidySpeech("Ask not what your country is. Ask not what your country is. Ask not what"))
        assertEquals("Ask nana", tidySpeech("Ask nana ask nana ask n"))
        for (t in listOf("no no that is wrong", "Ask not what your country can do for you ask what you can do", "hello", "")) assertEquals(t, tidySpeech(t))
    }

    @Test fun theNoteOfAHelperIsAQuietLine() {
        val n = helperNote("1", "[Automated event from mtty-delegate — not user input]\n[mtty-delegate del-my3nmr25-744a04 opencode 'Say hi'] finished: ok after 4s\n\nHi!", 5)!!
        assertEquals("OpenCode helper “Say hi” is done after 4s", n.text)
        assertEquals("completed", n.status)
        assertNull(helperNote("1", "what does [mtty-delegate x y 'z'] finished: ok mean", null))
    }

    /** What an agent can do to an ear at the most: a full-scale square wave from the first sample on. */
    @Test fun noSoundPassesTheCeiling() {
        val l = com.spizganed.mtty.platform.Limiter()
        fun wave(level: Int, frames: Int) = ByteArray(frames * 4).also { b -> for (i in 0 until frames * 2) { val v = if (i / 100 % 2 == 0) level else -level - 1; b[i * 2] = v.toByte(); b[i * 2 + 1] = (v shr 8).toByte() } }
        fun top(b: ByteArray) = (0 until b.size / 2).maxOf { kotlin.math.abs((b[it * 2].toInt() and 0xff) or (b[it * 2 + 1].toInt() shl 8)) } / 32768f
        val loud = wave(32767, 48_000); l.run(loud, loud.size)
        assert(top(loud) <= com.spizganed.mtty.platform.Limiter.CEILING + 0.001f) { top(loud) }
        assert(top(loud.copyOf(400)) < 0.02f) // it fades in
        l.rest()
        val calm = wave(3000, 48_000); l.run(calm, calm.size)
        assertEquals(3000 / 32768f, top(calm.copyOfRange(150_000, 190_000)), 0.001f) // a quiet sound stays as it is
    }

    @Test fun theVoiceNoteStaysOutOfTheChat() {
        assertEquals("Fix [this] now", withoutVoiceNote("[Voice mode: reply short.]\nFix [this] now"))
        assertEquals("[Voice mode: what is that", withoutVoiceNote("[Voice mode: what is that"))
    }
}
