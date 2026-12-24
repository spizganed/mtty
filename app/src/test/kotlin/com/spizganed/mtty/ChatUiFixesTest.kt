package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.daemon.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatUiFixesTest {
    private fun bash(id: String, result: String, error: Boolean = true) = ChatItem.Tool(id, "Bash", mapOf("command" to "ls"), result, error)

    @Test fun twoCommandsThatDidNotStartAskForARestart() {
        val broken = bash("a", "Unable to execute ls")
        assertTrue(shellBroken(listOf(broken, ChatItem.Reply("r", "x"), bash("b", "spawn sh ENOENT"))))
        assertFalse(shellBroken(listOf(broken)))
        assertFalse(shellBroken(listOf(broken, bash("b", "no such file", error = true))))
        assertFalse(shellBroken(listOf(broken, bash("b", "ENOENT", error = false))))
    }

    @Test fun aFormTakesOwnWords() {
        val q = listOf("A?", "B?")
        assertNull(formAnswers(q, mapOf("A?" to setOf("x")), emptyMap()))
        assertNull(formAnswers(q, mapOf("A?" to setOf("x")), mapOf("B?" to " ")))
        assertEquals(mapOf("A?" to "x, mine", "B?" to "other"), formAnswers(q, mapOf("A?" to setOf("x")), mapOf("A?" to "mine", "B?" to " other ")))
    }

    @Test fun manySegmentsTakeTwoLines() {
        assertEquals(6, segmentsPerRow(6, 340f, 1f))
        assertEquals(4, segmentsPerRow(8, 340f, 1f))
        assertEquals(3, segmentsPerRow(3, 100f, 2f))
    }

    @Test fun aPinMovesFromTheNameToTheChatId() {
        val s = Session("home", "/root", "claude", "", false, mode = null, prompt = null, login = null, chat = "id1")
        assertEquals(setOf("id1", "other"), adoptPins(setOf("home", "other"), listOf(s)))
        assertEquals(setOf("other"), adoptPins(setOf("other"), listOf(s)))
    }

    @Test fun aClosedChatLeavesNoDeadBackStep() {
        val nav = UiNav(0, null)
        nav.chat = "a"
        nav.newChat = false
        nav.closed("a")
        assertFalse(nav.back(emptySet()))
    }

    @Test fun aTakenBackTextDoesNotHideALineOfAReset() {
        val merge = ChatMerger(emptyList(), takenBack = "continue")
        merge.merge(ChatEntry.User(ChatItem.User("u", "continue"), null), reset = true)
        assertEquals(listOf("u"), merge.items.map { it.id })
    }
}
