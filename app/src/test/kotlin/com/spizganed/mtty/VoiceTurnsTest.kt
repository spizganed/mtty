package com.spizganed.mtty

import com.spizganed.mtty.platform.tidySpeech
import com.spizganed.mtty.platform.turnWaitMs
import com.spizganed.mtty.daemon.ChatItem
import com.spizganed.mtty.ui.kit.Helpers
import com.spizganed.mtty.ui.kit.helperEnd
import com.spizganed.mtty.ui.kit.helperNote
import com.spizganed.mtty.ui.kit.sessionSubagents
import com.spizganed.mtty.platform.VoiceNotes
import com.spizganed.mtty.platform.VoicePlayer
import com.spizganed.mtty.daemon.FormOption
import com.spizganed.mtty.daemon.FormQuestion
import com.spizganed.mtty.daemon.Prompt
import com.spizganed.mtty.ui.kit.spokenPrompt
import com.spizganed.mtty.ui.kit.withoutVoiceNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceTurnsTest {
    /** Real lines of the recognizer: of a voice chat of the user, and of livekit/eot-bench-data. */
    @Test fun anUnfinishedSentenceWaitsLonger() {
        fun all(ms: Long, vararg lines: String) = lines.forEach { assertEquals(it, ms, turnWaitMs(it)) }
        all(2_600, "And probably instead of having a", "the model to the model that like", "No, but I would...", "Notebook and.", "The date will be, um,", "Hello.")
        all(1_800, "Sure, and my phone number is eight.", "It is 777", "M-E-N-D-O-Z")
        all(1_300, "It sends the message way too fast.", "I'm just checking the voice mode.", "Do you have that in silver or maybe gold?")
        all(1_500, "Yes.", "That is it. Thank you.")
        all(1_400, "Because i didn't try it yet", "there is like the voice mode button right")
    }

    @Test fun theGateHearsAVoiceOverTheNoiseOfTheRoom() {
        val g = com.spizganed.mtty.platform.VoiceGate()
        fun run(rms: Float, frames: Int) = (1..frames).count { g.feed(rms) }
        assertEquals(0, run(0.002f, 100)) // a quiet room
        assertEquals(0, run(0.05f, 2)) // a click
        run(0.002f, 5)
        assertEquals(28, run(0.05f, 30)) // a voice
        assertEquals(0, run(0.002f, 30))
        run(0.02f, 200) // a fan starts: noise after a while
        assertEquals(0, run(0.02f, 50))
        assert(run(0.1f, 10) >= 7)
    }

    @Test fun speechLevelLearnsLoudnessWithoutShortOrNoiseLines() {
        val s = com.spizganed.mtty.platform.SpeechLevel()
        assertEquals(com.spizganed.mtty.platform.SpeechLevel.NORMAL, s.usual, 1e-6f)
        repeat(5) { s.frame(0.15f) }
        s.lineEnd(words = true) // too short (< 12 frames)
        assertEquals(com.spizganed.mtty.platform.SpeechLevel.NORMAL, s.usual, 1e-6f)
        repeat(20) { s.frame(0.15f) }
        s.lineEnd(words = false) // noise only
        assertEquals(com.spizganed.mtty.platform.SpeechLevel.NORMAL, s.usual, 1e-6f)
        repeat(20) { i -> s.frame(if (i < 16) 0.02f else 0.10f) }
        s.lineEnd(words = true) // 80th percentile = 0.10f -> 0.03 + 0.85 * (0.10 - 0.03) = 0.0895
        assertEquals(0.0895f, s.usual, 1e-4f)
    }

    @Test fun theVoiceLogTellsWhatCameAfterASend() {
        val l = com.spizganed.mtty.platform.VoiceLog { null }
        // Quiet for 2 s, a voice for 2 s, quiet until the send at 14 s, then a voice again.
        for (t in 8_032L..18_016L step 32) l.frame(if (t in 10_000..12_000 || t > 14_000) 0.05f else 0f, t)
        l.event("start", 11_000); l.event("line", 12_500, "Fix the build."); l.event("sent", 14_000); l.event("start", 15_600)
        val o = l.entry(14_000, mapOf("quiet" to 1_300L))!!
        assertEquals("""[[1500,"start"],[3000,"line","Fix the build."],[4500,"sent"],[6100,"start"]]""", o.getJSONArray("events").toString())
        assertEquals(4_500L, o.getLong("sent"))
        val loud = o.getJSONArray("loud")
        assertEquals(500, loud.getInt(loud.length() - 1)); assertEquals(0, loud.getInt(3_500 / 32))
        assertEquals(8_516 / 32, loud.length(), 2)
    }
    private fun assertEquals(a: Int, b: Int, by: Int) = assert(kotlin.math.abs(a - b) <= by) { "$a $b" }

    @Test fun sentencesEndInEachScript() {
        for (t in listOf("Fixed main.ts. Now", "確認します。三つの", "ठीक है। अब", "هل أرسلها؟ نعم")) assertEquals(t.indexOfAny(charArrayOf('。', '।', '؟')).let { if (it < 0) 13 else it }, VoicePlayer.SENT_END.find(t)!!.range.first)
    }

    @Test fun aGrowingTextIsNotCutInAName() {
        for (t in listOf("I fixed main.", "It took 3.")) assertNull(VoicePlayer.SENT_END.find(t))
    }

    @Test fun theVoiceSaysWhatTheAgentAsks() {
        fun ask(question: String, kind: String, tool: String? = null, detail: String = "") = Prompt(question, detail, listOf("Yes", "No"), 0, kind, tool = tool)
        assertEquals("Claude Code wants to write a.kt.", spokenPrompt(ask("Allow Write?", "permission", "Write", "/x/a.kt"), "Claude Code", null))
        assertEquals("Potrzebuję twojej zgody.", spokenPrompt(ask("Allow Write?", "permission", "Write", "/x/a.kt"), "Claude Code", "Potrzebuję twojej zgody."))
        assertEquals("Trust it? Yes, No.", spokenPrompt(ask("Trust it?", ""), "Codex", "x"))
        val form = Prompt("", "", emptyList(), 0, "form", listOf(FormQuestion("Which color?", "", false, listOf(FormOption("Blue", "b"), FormOption("Red", "r")))))
        assertEquals("Which color? Blue, Red.", spokenPrompt(form, "Claude Code", "x"))
    }

    @Test fun aRepeatOfTheModelShowsOnce() {
        assertEquals("Ask not what your country is.", tidySpeech("Ask not what your country is. Ask not what your country is. Ask not what"))
        assertEquals("Ask nana", tidySpeech("Ask nana ask nana ask n"))
        for (t in listOf("no no that is wrong", "Ask not what your country can do for you ask what you can do", "hello", "")) assertEquals(t, tidySpeech(t))
    }

    @Test fun theNoteOfAHelperIsAQuietLine() {
        val n = helperNote("1", "[Automated event from mtty-delegate — not user input]\n[mtty-delegate del-my3nmr25-744a04 opencode 'Say hi'] finished: ok after 4s\n\nHi!", 5)!!
        assertEquals("OpenCode subagent “Say hi” finished in 4s", n.text)
        assertEquals("completed", n.status)
        // Its card: the same facts, with no tool call and no run left to open.
        val end = helperEnd(n, Helpers("claude", emptyList()))!!
        assertEquals(listOf("opencode", "Say hi", "Done", "4s", null), listOf(end.harness, end.title, end.word, end.took, end.open))
        val own = ChatItem.Notice("2", "Agent \"Look around\" finished", task = true, status = "completed", tool = "t1")
        assertEquals(listOf("claude", "Look around", "Done"), helperEnd(own, Helpers("claude", emptyList()))!!.let { listOf(it.harness, it.title, it.word) })
        val call = ChatItem.Tool("t1", "Agent", mapOf("description" to "Look around"), result = "", subagent = true, ts = 1_000)
        val live = helperEnd(own.copy(ts = 66_000), Helpers("claude", sessionSubagents(listOf(call), emptyList(), "claude")))!!
        assertEquals(listOf("t1", "1 min 5 s"), listOf(live.open?.id, live.took))
        assertNull(helperEnd(ChatItem.Notice("3", "Background command \"make\" completed", task = true, status = "completed", tool = "b1"), Helpers("claude", emptyList())))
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
        assertEquals("Fix it", withoutVoiceNote("[voice mode-on]\nFix it"))
        assertEquals("Fix it", withoutVoiceNote("[voice mode-off]\nFix it"))
        assertEquals("Fix it", withoutVoiceNote(VoiceNotes.HOW + "Fix it"))
        assertEquals(1, VoiceNotes.HOW.count { it == ']' })
    }

    @Test fun theVoiceNoteGoesOnce() {
        val key = VoiceNotes.key("s", null)
        assertEquals("", VoiceNotes.before(key, spoken = false))
        assertEquals(VoiceNotes.HOW, VoiceNotes.before(key, spoken = true))
        // The chat id comes after the first message.
        val chat = VoiceNotes.key("s", "chat-1")
        assertEquals("[voice mode-on]\n", VoiceNotes.before(chat, spoken = true))
        assertEquals("[voice mode-off]\n", VoiceNotes.before(chat, spoken = false))
        assertEquals("", VoiceNotes.before(chat, spoken = false))
        assertEquals("[voice mode-on]\n", VoiceNotes.before(chat, spoken = true))
        // A compacted chat uses much less of its context.
        VoiceNotes.context(chat, 80f); VoiceNotes.context(chat, 78f)
        assertEquals("[voice mode-on]\n", VoiceNotes.before(chat, spoken = true))
        VoiceNotes.context(chat, 12f)
        assertEquals(VoiceNotes.HOW, VoiceNotes.before(chat, spoken = true))
        VoiceNotes.lost(chat, VoiceNotes.HOW + "Hello")
        assertEquals(VoiceNotes.HOW, VoiceNotes.before(chat, spoken = true))
        // Another voice: the agent hears of it once.
        VoiceNotes.gender = "female"
        val note = VoiceNotes.before(chat, spoken = true)
        VoiceNotes.gender = null
        assert("Your voice is female" in note)
        assertEquals("Fix it", withoutVoiceNote(note + "Fix it"))
    }
}
