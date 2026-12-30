package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class HistorySectionTest {
    private val zone = ZoneId.of("Europe/Warsaw")
    private fun at(y: Int, m: Int, d: Int, h: Int = 12, min: Int = 0) = ZonedDateTime.of(y, m, d, h, min, 0, 0, zone).toInstant().toEpochMilli()
    private val now = at(2026, 11, 29, 9, 0)

    @Test fun times() {
        assertEquals("08:30", historyTime(at(2026, 11, 29, 8, 30), now, zone))
        assertEquals("00:00", historyTime(at(2026, 11, 29, 0, 0), now, zone))
        assertEquals("28/11", historyTime(at(2026, 11, 28, 23, 59), now, zone))
        assertEquals("28/11", historyTime(at(2026, 11, 28, 8, 59), now, zone))
        assertEquals("01/11", historyTime(at(2026, 11, 1), now, zone))
        assertEquals("03/12/25", historyTime(at(2025, 12, 3), now, zone))
    }

    @Test fun openClocks() {
        assertEquals("00:00", openClock(-5_000L))
        assertEquals("00:00", openClock(0L))
        assertEquals("00:42", openClock(42_900L))
        assertEquals("12:05", openClock(725_000L))
        assertEquals("1:02:05", openClock(3_725_000L))
        assertEquals("2d 04:10", openClock((2 * 86_400L + 4 * 3600L + 10 * 60L) * 1000L))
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

    @Test fun projectFilters() {
        val a = Project("alpha", "/root/projects/alpha", null, 0)
        val g = Project("group", "/root/projects/group/main", null, 0, dir = "/root/projects/group", repos = listOf(Project("nested-sub", "/root/projects/group/sub", null, 0)))
        org.junit.Assert.assertEquals(listOf("alpha", "group"), filterProjects(listOf(a, g), "  ").map { it.name })
        org.junit.Assert.assertEquals(listOf("alpha"), filterProjects(listOf(a, g), "ALP").map { it.name })
        org.junit.Assert.assertEquals(listOf("group"), filterProjects(listOf(a, g), "nested").map { it.name })
        org.junit.Assert.assertEquals(emptyList<String>(), filterProjects(listOf(a, g), "nope").map { it.name })
        val found = listOf("/root/code/foo", "/root/work/bar")
        org.junit.Assert.assertEquals(listOf("/root/work/bar"), filterFoundRepos(found, "BAR"))
        org.junit.Assert.assertEquals(found, filterFoundRepos(found, ""))
    }
}
