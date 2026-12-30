package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.daemon.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the chats widget says for a list of chats. */
class WidgetNewsTest {
    private val s = Session("a", "/", "claude", "", busy = false, mode = null, prompt = null, login = null)
    private val ask = s.copy(name = "ask", prompt = Prompt("Allow\n Bash?", "ls", listOf("Yes", "No"), 0))
    private val busy = s.copy(name = "busy", busy = true)
    private val done = s.copy(name = "done", replyAt = 5)

    @Test fun whatNeedsYouComesFirst() {
        val n = widgetNews(listOf(done, busy, ask), setOf("done"))
        assertEquals(listOf("ask", "busy", "done"), n.chats.map { it.session.name })
        assertEquals(listOf(ChatStatus.NeedsYou to 1, ChatStatus.Done to 1, ChatStatus.Working to 1), n.counts)
        assertEquals("ask" to "Allow Bash?", n.top?.let { it.session.name to it.asks })
        assertEquals("1 waiting for you, 1 done, 1 working", n.words)
    }

    @Test fun aResultComesBeforeWork() {
        assertEquals("done", widgetNews(listOf(busy, done), setOf("done")).top?.session?.name)
        assertEquals(ChatStatus.Failed, widgetNews(listOf(busy, done.copy(failed = true)), setOf("done")).counts.first().first)
    }

    @Test fun withoutNewsItCountsTheOpenChats() {
        val n = widgetNews(listOf(done, s, s.copy(name = "sh", window = SHELL)), emptySet())
        assertEquals("2 open", n.words)
        assertNull(n.top)
        assertEquals(listOf(null, null), n.chats.map { it.asks })
    }
}
