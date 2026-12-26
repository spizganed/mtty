package com.spizganed.mtty

import com.spizganed.mtty.platform.tidySpeech
import com.spizganed.mtty.platform.turnWaitMs
import com.spizganed.mtty.ui.kit.helperNote
import com.spizganed.mtty.ui.kit.withoutVoiceNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceTurnsTest {
    /** Real sentences of a voice chat: what the user cut off to think, and what was done. */
    @Test fun anUnfinishedSentenceWaitsLonger() {
        val open = listOf("And probably instead of having a", "I want this to basically have like its own settings page to the model that like", "Check the build and.", "So, um")
        val done = listOf("Well, it's too sensitive about stopping my speech. It sends the message way too fast.", "I'm just checking the voice mode.", "Can you fix that?", "Yes.")
        val unsure = listOf("Because i didn't try it yet", "Two buttons right well there is like the voice mode button right")
        assertEquals(setOf(3_500L), open.map(::turnWaitMs).toSet())
        assertEquals(setOf(1_000L), done.map(::turnWaitMs).toSet())
        assertEquals(setOf(2_200L), unsure.map(::turnWaitMs).toSet())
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
