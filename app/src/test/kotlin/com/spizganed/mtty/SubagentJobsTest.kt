package com.spizganed.mtty

import com.spizganed.mtty.daemon.ChatItem
import com.spizganed.mtty.daemon.Session
import com.spizganed.mtty.daemon.SubagentShell
import com.spizganed.mtty.ui.kit.ChatStatus
import com.spizganed.mtty.ui.kit.Helpers
import com.spizganed.mtty.ui.kit.backgroundTasks
import com.spizganed.mtty.ui.kit.chatStatus
import com.spizganed.mtty.ui.kit.helperDetailLine
import com.spizganed.mtty.ui.kit.helperEnd
import com.spizganed.mtty.ui.kit.interimHelperEnd
import com.spizganed.mtty.ui.kit.sessionSubagents
import com.spizganed.mtty.ui.kit.stoppedCalls
import com.spizganed.mtty.ui.kit.subagentShellOwner
import com.spizganed.mtty.ui.kit.taskClock
import com.spizganed.mtty.ui.kit.taskTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Background jobs started by a subagent and helpers waiting for them. */
class SubagentJobsTest {
    private fun session(
        helpers: Int = 0,
        shellTools: List<String> = emptyList(),
        subagentShells: List<SubagentShell> = emptyList(),
        waitingHelpers: List<String> = emptyList(),
        runningHelpers: List<String> = emptyList(),
    ) = Session(
        name = "s1", path = "/repo", window = "claude", title = "chat", busy = false,
        mode = null, prompt = null, login = null, headless = true,
        shells = shellTools.size, shellTools = shellTools, helpers = helpers,
        subagentShells = subagentShells, waitingHelpers = waitingHelpers, runningHelpers = runningHelpers,
    )

    @Test fun subagentJobShowsInBackgroundTasksWithTitleClockAndOwner() {
        val start = 1_798_507_615_289L
        val s = session(
            helpers = 1,
            shellTools = listOf("toolu_X"),
            subagentShells = listOf(SubagentShell("b1", "toolu_X", "bash final.sh", parent = "Run chain", parentTool = "toolu_AGENT", startedAt = start)),
            waitingHelpers = listOf("toolu_AGENT"),
        )
        // toolu_X is in the subagent's transcript, not in chat items.
        val agent = ChatItem.Tool("toolu_AGENT", "Agent", mapOf("description" to "Run chain"), result = "Async agent launched", subagent = true, running = true)
        val tasks = backgroundTasks(listOf(agent), s, now = start + 12_000L)
        assertEquals(1, tasks.size)
        assertEquals("toolu_X", tasks[0].id)
        assertEquals("bash final.sh", taskTitle(tasks[0]))
        assertEquals("Run chain", subagentShellOwner(tasks[0]))
        assertEquals("12 s", taskClock(tasks[0], start + 12_000L))
        assertEquals(ChatStatus.Working, chatStatus(s, unread = false))
    }

    @Test fun waitingHelperStaysWorkingAndSuppressesInterimEndCard() {
        val agent = ChatItem.Tool("toolu_AGENT", "Agent", mapOf("description" to "Run chain"), result = "Async agent launched", subagent = true, running = true, ts = 1000)
        val interim = ChatItem.Notice("n1", "The full chain is running ...", ts = 5000, status = "completed", task = true, tool = "toolu_AGENT")
        val items = listOf(agent, interim)

        val subs = sessionSubagents(items, emptyList(), own = "claude", waitingTools = setOf("toolu_AGENT"))
        assertEquals(1, subs.size)
        assertTrue(subs[0].working)
        assertTrue(subs[0].waiting)
        assertEquals("Waiting for a job", helperDetailLine(subs[0]))

        val helpers = Helpers("claude", subs, items)
        assertTrue(interimHelperEnd(interim, helpers))
        assertNull(helperEnd(interim, helpers))

        // stoppedCalls does not mark the waiting helper as stopped while helpers > 0.
        val settled = stoppedCalls(items, idle = true, helpers = 1, now = 1_000_000L)
        assertTrue((settled[0] as ChatItem.Tool).running)
    }

    @Test fun wokenHelperStaysWorkingAndOnlyFinalNoticeShows() {
        val agent = ChatItem.Tool("toolu_AGENT", "Agent", mapOf("description" to "Run chain"), result = "Async agent launched", subagent = true, running = true, model = "claude-sonnet-5-5", ts = 1000)
        val interim = ChatItem.Notice("n1", "The full chain is running ...", ts = 5000, status = "completed", task = true, tool = "toolu_AGENT")

        // Woken: moved from waitingHelpers to runningHelpers.
        val wokenSubs = sessionSubagents(listOf(agent, interim), emptyList(), own = "claude", runningTools = setOf("toolu_AGENT"))
        assertTrue(wokenSubs[0].working)
        assertFalse(wokenSubs[0].waiting)
        assertEquals("Sonnet 5.5", helperDetailLine(wokenSubs[0]))
        val wokenHelpers = Helpers("claude", wokenSubs, listOf(agent, interim))
        assertTrue(interimHelperEnd(interim, wokenHelpers))

        // Really finished: second notice arrives, neither waiting nor running.
        val finalNotice = ChatItem.Notice("n2", "All done", ts = 9000, status = "completed", task = true, tool = "toolu_AGENT")
        val doneItems = listOf(agent, interim, finalNotice)
        val doneSubs = sessionSubagents(doneItems, emptyList(), own = "claude")
        assertFalse(doneSubs[0].working)
        assertFalse(doneSubs[0].waiting)
        val doneHelpers = Helpers("claude", doneSubs, doneItems)
        assertTrue(interimHelperEnd(interim, doneHelpers))
        assertFalse(interimHelperEnd(finalNotice, doneHelpers))
        assertNotNull(helperEnd(finalNotice, doneHelpers))
    }

    @Test fun twoHelpersAndOrphanJob() {
        val a1 = ChatItem.Tool("t1", "Agent", mapOf("description" to "First"), result = "Async agent launched", subagent = true, running = true)
        val a2 = ChatItem.Tool("t2", "Agent", mapOf("description" to "Second"), result = "Async agent launched", subagent = true, running = true)
        val s = session(
            helpers = 2,
            shellTools = listOf("b1", "b2", "b3"),
            subagentShells = listOf(
                SubagentShell("b1", "b1", "job 1", parent = "First", parentTool = "t1", startedAt = 1000),
                SubagentShell("b2", "b2", "job 2", parent = "Second", parentTool = "t2", startedAt = 2000),
                SubagentShell("b3", "b3", "orphan.sh", parent = null, parentTool = null, startedAt = 3000),
            ),
            waitingHelpers = listOf("t1", "t2"),
        )
        val tasks = backgroundTasks(listOf(a1, a2), s, now = 5000)
        assertEquals(listOf("b1", "b2", "b3"), tasks.map { it.id })
        assertEquals(listOf("First", "Second", "Subagent"), tasks.map(::subagentShellOwner))
    }
}
