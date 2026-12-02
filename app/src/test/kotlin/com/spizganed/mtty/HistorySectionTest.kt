package com.spizganed.mtty
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class HistorySectionTest {
    private val zone = ZoneId.of("Europe/Warsaw")
    private fun at(y: Int, m: Int, d: Int, h: Int = 12, min: Int = 0) = ZonedDateTime.of(y, m, d, h, min, 0, 0, zone).toInstant().toEpochMilli()
    private val now = at(2026, 11, 29, 9, 0)

    @Test fun sections() {
        assertEquals("Today", historySection(at(2026, 11, 29, 0, 5), now, zone))
        assertEquals("Yesterday", historySection(at(2026, 11, 28, 23, 59), now, zone))
        assertEquals("Previous 7 Days", historySection(at(2026, 11, 23), now, zone))
        assertEquals("Previous 30 Days", historySection(at(2026, 11, 1), now, zone))
        assertEquals("October 2026", historySection(at(2026, 10, 15), now, zone))
    }

    @Test fun times() {
        assertEquals("08:30", historyTime(at(2026, 11, 29, 8, 30), now, zone))
        assertEquals("21:10", historyTime(at(2026, 11, 28, 21, 10), now, zone))
        assertEquals("Fri", historyTime(at(2026, 11, 27), now, zone))
        assertEquals("1 Nov", historyTime(at(2026, 11, 1), now, zone))
        assertEquals("3 Dec 2025", historyTime(at(2025, 12, 3), now, zone))
    }

    @Test fun projectTabs() {
        val list = listOf(
            HistoryEntry("1", "claude", "/r/projects/a", "t", 10, project = "a"),
            HistoryEntry("2", "claude", "/tmp", "t", 30),
            HistoryEntry("3", "claude", "/r/projects/b/x", "t", 20, project = "b"),
        )
        // Newest project first, an open chat counts as now, This Phone last.
        assertEquals(listOf("b", "a", PHONE_GROUP), chatGroups(list, emptyList()))
        assertEquals(listOf("a", "b", PHONE_GROUP), chatGroups(list, listOf("a")))
        assertEquals(listOf(PHONE_GROUP, "b", "a"), chatGroups(list, emptyList(), phoneLast = false))
        // The project folder itself shows no folder in its own tab; a folder under it does.
        assertEquals(null, folderDetail("/r/projects/a", "a", "a"))
        assertEquals("x", folderDetail("/r/projects/b/x", "b", "b"))
        assertEquals("a", folderDetail("/r/projects/a", "a", null))
        assertEquals("tmp", folderDetail("/tmp", null, PHONE_GROUP))
        // A project section has no day headers: yesterday says so.
        assertEquals("Yesterday", groupTime(at(2026, 11, 28, 21, 10), now, zone))
        assertEquals("08:30", groupTime(at(2026, 11, 29, 8, 30), now, zone))
    }
}

class ChatsQoLTest {
    @Test fun agentQuery() {
        org.junit.Assert.assertEquals(ChatQuery("codex", "login bug"), chatQuery("codex: login bug"))
        org.junit.Assert.assertEquals(ChatQuery("Claude", ""), chatQuery("Claude:"))
        org.junit.Assert.assertEquals(ChatQuery(null, "todo: fix"), chatQuery("todo: fix"))
        org.junit.Assert.assertTrue(chatQuery("claude: x").agentOk("claude_b"))
        org.junit.Assert.assertFalse(chatQuery("codex: x").agentOk("opencode"))
    }

    @Test fun projectsByLastChat() {
        val a = Project("a", "/p/a", null, 0)
        val g = Project("g", "/p/g/g", null, 0, dir = "/p/g", repos = listOf(Project("s", "/p/g/s", null, 0)))
        val c = Project("c", "/p/c", null, 0)
        val sorted = sortByLastChat(listOf(a, g, c), mapOf("/p/c" to 5L, "/p/g/s" to 9L))
        org.junit.Assert.assertEquals(listOf("g", "c", "a"), sorted.map { it.name })
    }

    @Test fun presetsKeepNewestThree() {
        val p1 = Preset("claude", "/a", null, null, null)
        val p2 = Preset("codex", "/a", null, null, null)
        var list = emptyList<Preset>()
        listOf(p1, p2, Preset("pi", "/b", null, null, null), Preset("pi", "/c", null, null, null), p1).forEach { list = pushPreset(list, it) }
        org.junit.Assert.assertEquals(3, list.size)
        org.junit.Assert.assertEquals(p1, list.first())
    }
}
