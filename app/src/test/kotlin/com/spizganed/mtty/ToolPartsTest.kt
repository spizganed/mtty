package com.spizganed.mtty
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.ui.kit.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPartsTest {
    @Test fun aCommandLeadsAndSmallArgumentsAreFacts() {
        val t = ChatItem.Tool("1", "Bash", mapOf("command" to "ls\n", "description" to "List files", "timeout" to "5000", "run_in_background" to "true"), "a\nb\n", ts = 1000, end = 5000)
        val parts = toolParts(t)
        assertEquals(ToolParts("List files", "ls", emptyList(), listOf("timeout" to "5000", "run_in_background" to "true")), parts)
        assertEquals(listOf("took 4 s", "2 lines", "timeout 5000", "run in background"), toolFacts(t, parts).drop(1))
    }

    @Test fun anEditLeavesItsTextToTheDiffAndALongArgumentIsAText() {
        val edit = toolParts(ChatItem.Tool("1", "Edit", mapOf("file_path" to "/a.kt", "old_string" to "x", "new_string" to "y")))
        assertEquals("/a.kt", edit.asked)
        assertTrue(edit.long.isEmpty() && edit.small.isEmpty())
        val mcp = toolParts(ChatItem.Tool("1", "mcp__a__b", mapOf("text" to "x".repeat(60), "id" to "7")))
        assertEquals(listOf("text"), mcp.long.map { it.first })
        assertEquals(listOf("id" to "7"), mcp.small)
    }
}
