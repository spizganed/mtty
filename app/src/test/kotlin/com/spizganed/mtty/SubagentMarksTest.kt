package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The subagent tabs come from the marks of mttyd; the Claude Code names and texts count only for an old mttyd. */
class SubagentMarksTest {
    private fun tool(name: String, subagent: Boolean = false) = ChatItem.Tool("t1", name, emptyMap(), subagent = subagent)

    @Test fun theMarkOfMttydDecides() {
        assertTrue(subagentCall("delegate_task", field = true, marked = true))
        assertFalse(subagentCall("Task", field = false, marked = true))
        assertTrue(subagentCall("Agent", field = false, marked = false))
        assertFalse(subagentCall("Bash", field = false, marked = false))
    }

    @Test fun aBackgroundSubagentWorksUntilANoticeNamesIt() {
        val t = withSubagentResult(tool("Agent", true), "Async agent launched", running = true, subagent = false, marked = true)
        assertTrue(subagentWorking(t, emptySet()))
        assertFalse(subagentWorking(t, setOf("t1")))
        val done = withSubagentResult(tool("Agent", true), "Done", running = false, subagent = false, marked = true)
        assertFalse(subagentWorking(done, emptySet()))
        assertTrue(subagentWorking(tool("Agent", true), emptySet()))
    }

    @Test fun anOldMttydUsesTheClaudeCodeTexts() {
        val bg = withSubagentResult(tool("Agent", true), "Async agent launched in the background", running = false, subagent = false, marked = false)
        assertTrue(bg.running)
        val resumed = withSubagentResult(tool("SendMessage"), "{\"resumedAgentId\":\"a1\"}", running = false, subagent = false, marked = false)
        assertTrue(resumed.subagent && resumed.running)
        val marked = withSubagentResult(tool("SendMessage"), "{\"resumedAgentId\":\"a1\"}", running = false, subagent = false, marked = true)
        assertFalse(marked.subagent)
        assertEquals("{\"resumedAgentId\":\"a1\"}", marked.result)
    }

    @Test fun subagentModelLineNamesModelAndEffort() {
        assertEquals("Sonnet 5.5 · medium", subagentModelLine("claude-sonnet-5-5", "medium"))
        assertEquals("flash", subagentModelLine("flash", "default"))
        assertEquals("", subagentModelLine(null, null))
    }

    @Test fun sessionSubagentsKeepsFinishedAndOrdersWorkingFirst() {
        val doneTool = ChatItem.Tool("t1", "Agent", mapOf("description" to "done one"), result = "ok", subagent = true)
        val failTool = ChatItem.Tool("t2", "Agent", mapOf("description" to "failed one"), result = "err", error = true, subagent = true)
        val runningTool = ChatItem.Tool("t3", "Agent", mapOf("description" to "running one"), result = null, subagent = true)
        val liveDelegate = DelegateRun("d1", "codex", "delegate live", "gpt-5", "high", done = false, error = null, startedAt = 1, endedAt = null)
        val doneDelegate = DelegateRun("d2", "claude", "delegate done", "sonnet", "medium", done = true, error = null, startedAt = 2, endedAt = 3)
        val all = sessionSubagents(listOf(doneTool, failTool, runningTool), listOf(liveDelegate, doneDelegate))
        assertEquals(listOf("d1", "t3", "d2", "t2", "t1"), all.map { it.tool.id })
        assertEquals(2, all.count { it.working })
        assertTrue(all.first { it.tool.id == "t2" }.error)
        assertFalse(all.first { it.tool.id == "t1" }.working)
        assertFalse(all.first { it.tool.id == "d2" }.working)
    }

    @Test fun runningDelegateCallAndItsRunAreOneEntry() {
        // The result marker (delegateId) comes only when the run ends: a running call has none yet.
        val call = ChatItem.Tool("t1", "Bash", mapOf("command" to "mtty-delegate claude --model sonnet"), subagent = true, harness = "claude", model = "sonnet", ts = 1000)
        val run = DelegateRun("del-1", "claude", "role", "Sonnet 5.5", "medium", done = false, error = null, startedAt = 2000, endedAt = null)
        val all = sessionSubagents(listOf(call), listOf(run))
        assertEquals(1, all.size)
        assertEquals("Sonnet 5.5", all[0].tool.model)
        assertTrue(all[0].working)
    }

    @Test fun anExpiredDelegateHasNoPage() {
        val call = ChatItem.Tool("t", "Bash", mapOf("command" to "mtty-delegate codex \"x\""), result = "ok", subagent = true, harness = "codex", delegateId = "del-old")
        assertEquals(true, sessionSubagents(listOf(call), emptyList()).single().gone)
    }
}
