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
import org.junit.Assert.assertNull
import org.junit.Test

class TaskClockTest {
    private val zone = ZoneId.of("Europe/Warsaw")
    private val from = ZonedDateTime.of(2026, 11, 29, 10, 3, 20, 0, zone) // a Sunday

    @Test fun elapsed() {
        assertEquals("42 s", taskElapsed(42_000))
        assertEquals("12:05", taskElapsed(725_000))
        assertEquals("1 h 05 min", taskElapsed(3_900_000))
    }

    @Test fun cron() {
        assertEquals(ZonedDateTime.of(2026, 11, 29, 10, 5, 0, 0, zone), cronNext("*/5 * * * *", from))
        assertEquals(ZonedDateTime.of(2026, 11, 29, 10, 7, 0, 0, zone), cronNext("7 * * * *", from))
        assertEquals(ZonedDateTime.of(2026, 11, 29, 11, 2, 0, 0, zone), cronNext("2 * * * *", from))
        assertEquals(ZonedDateTime.of(2026, 11, 30, 9, 0, 0, 0, zone), cronNext("0 9 * * 1-5", from))
        assertEquals(ZonedDateTime.of(2026, 12, 1, 0, 0, 0, 0, zone), cronNext("0 0 1 * *", from))
        assertNull(cronNext("bad", from))
        assertNull(cronNext("61 * * * *", from))
    }

    @Test fun clockOfTasks() {
        val now = from.toInstant().toEpochMilli()
        val shell = ChatItem.Tool("1", "Bash", mapOf("command" to "npm test", "run_in_background" to "true"), ts = now - 90_000)
        assertEquals("1:30", taskClock(shell, now, zone))
        val job = ChatItem.Tool("2", "CronCreate", mapOf("cron" to "*/5 * * * *"))
        assertEquals("in 2 min", taskClock(job, now, zone))
        assertEquals("at 22:00", taskClock(ChatItem.Tool("3", "CronCreate", mapOf("cron" to "0 22 * * *")), now, zone))
        // An agent that names the time of the run (Antigravity `schedule`): no cron needed.
        assertEquals("in 3 min", taskClock(ChatItem.Tool("5", "CronCreate", mapOf("next" to (now + 180_000).toString())), now, zone))
        assertNull(taskClock(ChatItem.Tool("4", "Monitor", emptyMap()), now, zone))
    }
}

class FolderInitialsTest {
    @Test fun initials() {
        assertEquals("QB", folderInitials("QuickBuds"))
        assertEquals("mt", folderInitials("mtty"))
        assertEquals("ms", folderInitials("mtty-sync"))
        assertEquals("?", folderInitials(""))
    }
}
