package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.daemon.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The one status of an open chat, and the order of the lists. */
class ChatStatusTest {
    private val s = Session("a", "/", "claude", "", busy = false, mode = null, prompt = null, login = null)
    private val ask = Prompt("Allow Bash?", "ls", listOf("Yes", "No"), 0)

    @Test fun whatNeedsYouWinsOverWork() {
        assertEquals(ChatStatus.NeedsYou, chatStatus(s.copy(busy = true, prompt = ask), unread = true))
        assertEquals("Sign in", s.copy(login = Login("u", false, null, null)).let { statusWords(it, chatStatus(it, false)) })
    }

    @Test fun helpersKeepAChatWorking() {
        val h = s.copy(helpers = 2)
        assertEquals(ChatStatus.Working, chatStatus(h, unread = true))
        assertEquals("2 helpers work", statusWords(h, ChatStatus.Working))
    }

    @Test fun aReplyIsNewsUntilItIsSeen() {
        assertEquals(ChatStatus.Done, chatStatus(s, unread = true))
        assertEquals(ChatStatus.Failed, chatStatus(s.copy(failed = true), unread = true))
        assertEquals(ChatStatus.Idle, chatStatus(s.copy(failed = true), unread = false))
        assertNull(statusWords(s, ChatStatus.Idle))
    }

    @Test fun theListsPutWhatNeedsYouFirst() {
        val l = listOf(s.copy(name = "idle"), s.copy(name = "new"), s.copy(name = "busy", busy = true), s.copy(name = "ask", prompt = ask))
        assertEquals(listOf("ask", "busy", "new", "idle"), activeOrder(l, setOf("new")).map { it.name })
    }

    @Test fun theHomeShowsTheSleepingChatsOfItsFolder() {
        fun e(id: String, cwd: String, at: Long) = HistoryEntry(id, "claude", cwd, id, at)
        val h = listOf(e("old", "/root/projects/a", 1), e("sub", "/root/projects/a/x", 3), e("open", "/root/projects/a", 4), e("near", "/root/projects/ab", 5), e("home", "/root", 6))
        val open = listOf(s.copy(chat = "open"))
        assertEquals(listOf("sub", "old"), folderChats(open, h, "/root/projects/a").map { it.id })
        assertEquals(listOf("home"), folderChats(open, h, "/root").map { it.id })
    }
}
