package com.spizganed.mtty

import com.spizganed.mtty.daemon.ChatItem
import com.spizganed.mtty.ui.kit.ChatStatus
import com.spizganed.mtty.ui.kit.SubagentEntry
import com.spizganed.mtty.ui.kit.helperAnswer
import com.spizganed.mtty.ui.kit.helperStatus
import com.spizganed.mtty.ui.kit.subagentTitle
import com.spizganed.mtty.ui.kit.toolRuns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HelpersTest {
    private fun tool(id: String, helper: Boolean = false) = ChatItem.Tool(id = id, name = if (helper) "Task" else "Bash", input = emptyMap(), result = "ok", subagent = helper)

    @Test fun `a hand-over stands outside the runs of tool calls`() {
        val runs = toolRuns(listOf(tool("a"), tool("b"), tool("h", true), tool("c"), tool("d")), true)
        assertEquals(listOf(listOf("a", "b"), listOf("c", "d")), runs.values.map { r -> r.map { it.id } })
        assertTrue(toolRuns(listOf(tool("h", true), tool("i", true)), true).isEmpty())
    }

    @Test fun `the answer line skips the marker and markdown`() {
        assertEquals("All good", helperAnswer("[mtty-delegate:ab12:codex]\n\n## **All good**\nmore"))
        assertNull(helperAnswer("[mtty-delegate:ab12:codex]\n"))
        assertNull(helperAnswer(null))
    }

    @Test fun `a hand-over with no role shows its task`() {
        fun title(c: String) = subagentTitle(ChatItem.Tool(id = "h", name = "Bash", input = mapOf("command" to c), result = null, subagent = true))
        assertEquals("Check the tests", title("mtty-delegate codex \"Check the tests\""))
        assertEquals("Check the tests", title("mtty-delegate codex --effort low \"Check the tests\""))
    }

    @Test fun `the ring follows the helper`() {
        assertEquals(ChatStatus.Working, helperStatus(SubagentEntry(tool("h", true), working = true)))
        assertEquals(ChatStatus.Failed, helperStatus(SubagentEntry(tool("h", true), working = false, error = true)))
        assertEquals(ChatStatus.Done, helperStatus(SubagentEntry(tool("h", true), working = false)))
    }
}
