package com.spizganed.meowtty

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of the Classic chat that moved to the Glass chat: every prompt choice, the background shells. */
class GlassPortsTest {
    @Test fun everyPromptChoiceStaysInReach() {
        val (buttons, rest) = promptLayout(listOf("Yes", "Yes, and allow ls", "Yes, and allow all", "No"))
        assertEquals(listOf(0, 1, 3), buttons.map { it.first })
        assertEquals(listOf(2), rest.map { it.first })
        val (few, none) = promptLayout(listOf("Yes", "No"))
        assertEquals(2, few.size)
        assertTrue(none.isEmpty())
    }

    @Test fun aTypedOptionTakesText() {
        assertTrue(isTypedOption("Type something."))
        assertEquals(false, isTypedOption("Yes"))
    }

    @Test fun onlyTheShellsThatRunShow() {
        fun bash(id: String) = ChatItem.Tool(id, "Bash", mapOf("command" to "sleep 9", "run_in_background" to "true"))
        val items = listOf(bash("a"), ChatItem.Tool("x", "Read", emptyMap()), bash("b"), bash("c"))
        assertTrue(backgroundShells(items, 0, emptyList()).isEmpty())
        assertEquals(listOf("b", "c"), backgroundShells(items, 2, emptyList()).map { it.id })
        assertEquals(listOf("a"), backgroundShells(items, 1, listOf("a")).map { it.id })
        assertEquals("sleep 9", shellName(bash("a")))
    }
}
