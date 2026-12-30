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

    @Test fun whatNeedsYouIsTheHeadline() {
        val n = widgetNews(listOf(done, busy, ask), setOf("done"))
        assertEquals(listOf("ask", "busy", "done"), n.chats.map { it.session.name })
        assertEquals(listOf("1", "Needs you", "1 working · 1 done"), listOf(n.count.toString(), n.title, n.sub))
        assertEquals("ask", n.top?.session?.name)
        assertEquals("Needs you" to "Needs you · Allow Bash?", n.top?.let { it.state to it.words })
        assertEquals("Need you", widgetNews(listOf(ask, ask.copy(name = "b")), emptySet()).title)
    }

    @Test fun aResultComesBeforeWork() {
        val n = widgetNews(listOf(busy, done), setOf("done"))
        assertEquals("done", n.top?.session?.name)
        assertEquals(listOf("Done", "1 working"), listOf(n.title, n.sub))
        assertEquals(ChatStatus.Failed, widgetNews(listOf(busy, done.copy(failed = true)), setOf("done")).status)
    }

    @Test fun withoutNewsAllIsQuiet() {
        val n = widgetNews(listOf(done, s, s.copy(name = "sh", window = SHELL)), emptySet())
        assertEquals(listOf("0", "All quiet", "2 chats open"), listOf(n.count.toString(), n.title, n.sub))
        assertNull(n.top)
        // A chat that you saw stays "Done" in the list, a new one is "Ready".
        assertEquals(listOf("Done", "Ready"), n.chats.map { it.words })
        assertEquals("No chats open", widgetNews(emptyList(), emptySet()).sub)
    }
}
