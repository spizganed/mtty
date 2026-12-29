package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.daemon.*

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** New Chat from Here, Rewind Files and the step limit: the parts with no screen. */
class RewindTest {
    @Test fun aNewChatTakesTheMessagesUpToTheTappedOne() {
        val items = listOf(ChatItem.User("u1", "one"), ChatItem.Reply("r1", "first"), ChatItem.User("u2", "two"), ChatItem.Reply("r2", "second"))
        assertEquals(listOf("u1", "r1"), chatUpTo(items, "r1")?.map { it.id })
        assertNull(chatUpTo(items, "gone"))
    }

    @Test fun theQuestionNamesEachKindOfChange() {
        val l = RewindLook("s", "c", "t", back = RewindPart(1, listOf("a")), change = RewindPart(10, (1..10).map { "f$it" }), gone = RewindPart(1, listOf("n")))
        val parts = rewindParts(l)
        assertEquals(listOf("10 files change", "1 file comes back", "1 file goes away"), parts.map { it.first })
        assertEquals(9, parts[0].second.size)
        assertEquals("and 2 more", parts[0].second.last())
        assertEquals("1 file changes", rewindParts(RewindLook("s", "c", "t", change = RewindPart(1, listOf("a")))).single().first)
    }

    @Test fun theAnswersOfMttydLandInTheirChat() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.wanted.value = "s"
        link.handle(JSONObject("""{"t":"checkpoints","session":"s","items":{"u1":"c1"},"steps":{"t1":[{"path":"a","added":2,"removed":1}]}}"""))
        assertEquals("s" to mapOf("t1" to listOf(TurnFile("a", 2, 1, false))), link.rewind.steps.value)
        assertEquals("s" to mapOf("u1" to "c1"), link.rewind.marks.value)
        link.handle(JSONObject("""{"t":"checkpoints","session":"other","items":{}}"""))
        assertEquals("s", link.rewind.marks.value?.first)
        link.rewind.look.value = RewindLook("s", "c1")
        link.handle(JSONObject("""{"t":"rewind-look","session":"s","id":"c0","error":"old"}"""))
        assertNull(link.rewind.look.value?.error)
        link.handle(JSONObject("""{"t":"rewind-look","session":"s","id":"c1","now":"t","back":{"count":0,"names":[]},"change":{"count":1,"names":["a"]},"gone":{"count":0,"names":[]}}"""))
        assertEquals(1, link.rewind.look.value?.count)
    }

    @Test fun aChatGoesBackAlsoWhenTheFilesCannot() {
        val changed = RewindLook("s", "c", "t", change = RewindPart(1, listOf("a")))
        assertEquals(listOf(true, true, true), RewindWhat.entries.map { canRewind(changed, it) })
        assertEquals(listOf(false, true, true), RewindWhat.entries.map { canRewind(RewindLook("s", "c", "t"), it) })
        assertEquals(listOf(false, true, false), RewindWhat.entries.map { canRewind(RewindLook("s", "c"), it) })
        assertEquals(listOf(false, true, false), RewindWhat.entries.map { canRewind(RewindLook("s", "c", error = "gone"), it) })
    }

    @Test fun aMessageWithNoCheckpointOffersOnlyTheChat() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.rewind.ask("s", "u1")
        val l = link.rewind.look.value!!
        assertEquals(listOf("", "u1", RewindWhat.Chat), listOf(l.id, l.item, l.what.value))
    }

    @Test fun aRefusedUndoKeepsTheChangesOnScreen() {
        val link = Mttyd("ws://127.0.0.1:1")
        val key = "c1" to "a.kt"
        link.handle(JSONObject("""{"t":"turn-hunks","session":"s","id":"c1","path":"a.kt","hunks":[{"before":"a\n","after":"b\n","state":"in"}]}"""))
        link.handle(JSONObject("""{"t":"turn-hunks","session":"s","id":"c1","path":"a.kt","error":"no"}"""))
        assertEquals(TurnHunks(listOf(TurnHunk("a\n", "b\n", "in")), "no"), link.rewind.hunks.value[key])
    }

    @Test fun aPausedChatNeedsYou() {
        val s = Session("a", "/", "claude", "", busy = false, mode = null, prompt = null, login = null, paused = 100)
        assertEquals(ChatStatus.NeedsYou, chatStatus(s, false))
        assertEquals("Paused", statusWords(s, ChatStatus.NeedsYou))
    }
}
