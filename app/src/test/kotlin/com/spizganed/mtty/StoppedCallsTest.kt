package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A call whose process died does not run for ever. */
class StoppedCallsTest {
    private val now = 1_000_000L
    private val bash = ChatItem.Tool("b", "Bash", mapOf("command" to "make"), ts = 1)
    private val helper = ChatItem.Tool("h", "Agent", emptyMap(), result = "Async agent launched", ts = 1, subagent = true, running = true)
    private fun one(items: List<ChatItem>, idle: Boolean, helpers: Int = 0) = stoppedCalls(items, idle, helpers, now).filterIsInstance<ChatItem.Tool>().first()

    @Test fun aCallOfAnIdleChatStopped() {
        assertTrue(toolRunning(one(listOf(bash), idle = false)))
        val t = one(listOf(bash), idle = true)
        assertFalse(toolRunning(t))
        assertTrue(t.error)
        // A call that just came: the state of the chat is on its way.
        assertTrue(toolRunning(one(listOf(bash.copy(ts = now - 100)), idle = true)))
    }

    @Test fun aLaterMessageOfTheUserEndsIt() {
        assertFalse(toolRunning(one(listOf(bash, ChatItem.User("u", "go on")), idle = false)))
        assertTrue(toolRunning(one(listOf(bash, ChatItem.User("${PENDING}1", "queued")), idle = false)))
    }

    @Test fun theLiveOutputStays() {
        assertEquals("line 1\n$STOPPED_RESULT", one(listOf(bash.copy(result = "line 1", running = true)), idle = true).result)
    }

    @Test fun aHelperWorksWhileTheChatCountsIt() {
        assertTrue(one(listOf(helper), idle = true, helpers = 1).running)
        assertEquals(STOPPED_RESULT, one(listOf(helper), idle = true).result)
        assertEquals(helper, one(listOf(helper, ChatItem.Notice("n", "done", tool = "h")), idle = true))
    }

    @Test fun aFinishedCallStays() {
        val done = bash.copy(result = "ok")
        assertEquals(done, one(listOf(done, ChatItem.User("u", "next")), idle = true))
    }
}
