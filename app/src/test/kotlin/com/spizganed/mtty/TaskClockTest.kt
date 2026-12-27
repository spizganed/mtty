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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        // Monitor with timeout_ms, Bash sleep, ScheduleWakeup, and one-shot agy schedule with ts + next:
        assertEquals("10s/1m", taskClock(ChatItem.Tool("6", "Monitor", mapOf("timeout_ms" to "60000"), ts = now - 10_000), now, zone))
        assertEquals("10/30s", taskClock(ChatItem.Tool("7", "Bash", mapOf("command" to "cd /tmp && sleep 30"), ts = now - 10_000), now, zone))
        assertEquals("1:30", taskClock(ChatItem.Tool("12", "Bash", mapOf("command" to "sleep 60; make"), ts = now - 90_000), now, zone))
        assertEquals("10s/3m", taskClock(ChatItem.Tool("10", "Bash", mapOf("command" to "cargo test", "timeout" to "180000"), ts = now - 10_000), now, zone))
        assertEquals("10s/2m", taskClock(ChatItem.Tool("8", "ScheduleWakeup", mapOf("delaySeconds" to "120"), ts = now - 10_000), now, zone))
        assertEquals("10s/1m", taskClock(ChatItem.Tool("9", "CronCreate", mapOf("next" to (now + 50_000).toString(), "recurring" to "false"), ts = now - 10_000), now, zone))
        assertEquals("20s/2m", taskClock(ChatItem.Tool("11", "CronCreate", mapOf("cron" to "*/5 * * * *", "recurring" to "false"), ts = now - 20_000), now, zone))
    }

    @Test fun sleepAndMonitorDetection() {
        assertEquals(30_000L, sleepDurationMs("sleep 30"))
        assertEquals(120_000L, sleepDurationMs("cd /app && sleep 2m"))
        assertEquals(5_400_000L, sleepDurationMs("sleep 1.5h && echo done"))
        assertEquals(45_000L, sleepDurationMs("python3 -c \"import time; time.sleep(45)\""))
        assertEquals(120_000L, sleepDurationMs("timeout 2m make test"))
        assertNull(sleepDurationMs("echo \"sleep 10\""))
        assertNull(sleepDurationMs("server & sleep 2; run_long_job"))
        assertNull(sleepDurationMs("until curl -s localhost; do sleep 5; done"))
        assertNull(sleepDurationMs("npm test"))
        assertNull(sleepDurationMs("sleep 5; sh scripts/lint.sh"))
        assertEquals(5_000L, sleepDurationMs("sleep 5"))

        assertTrue(isMonitorTool(ChatItem.Tool("1", "Monitor", emptyMap())))
        assertTrue(isMonitorTool(ChatItem.Tool("2", "ScheduleWakeup", emptyMap())))
        assertTrue(isMonitorTool(ChatItem.Tool("3", "Bash", mapOf("command" to "sleep 15"))))
        assertTrue(isMonitorTool(ChatItem.Tool("5", "Bash", mapOf("command" to "python3 -c 'import time; time.sleep(20)'"))))
        assertFalse(isMonitorTool(ChatItem.Tool("4", "Bash", mapOf("command" to "cargo test"))))
    }

    @Test fun backgroundTasksIncludesForegroundMonitorsAndWakeups() {
        val now = from.toInstant().toEpochMilli()
        val busySession = Session("a", "/", "claude", "", busy = true, mode = null, prompt = null, login = null)
        val idleSession = busySession.copy(busy = false)
        val sleepTool = ChatItem.Tool("1", "Bash", mapOf("command" to "sleep 30"), ts = now - 5_000)
        val doneSleep = ChatItem.Tool("2", "Bash", mapOf("command" to "sleep 5"), result = "", ts = now - 10_000)
        val wakeup = ChatItem.Tool("3", "ScheduleWakeup", mapOf("delaySeconds" to "60"), result = "ok", ts = now - 5_000)
        val fastBuild = ChatItem.Tool("4", "Bash", mapOf("command" to "cargo build"), ts = now - 4_000)
        val slowBuild = ChatItem.Tool("5", "Bash", mapOf("command" to "cargo test"), ts = now - 12_000)
        val active = backgroundTasks(listOf(sleepTool, doneSleep, wakeup, fastBuild, slowBuild), busySession, now)
        // A message that waits for the turn does not hide the call that runs.
        assertEquals(listOf(slowBuild), backgroundTasks(listOf(slowBuild, ChatItem.User(PENDING + "1", "hi")), busySession, now))
        assertEquals(listOf("1", "3", "5"), active.map { it.id })
        assertEquals(now - 4_000 + LONG_TOOL_MS, nextLongToolAt(listOf(fastBuild), busySession, now))
        assertEquals(now - 5_000 + 60_000, nextLongToolAt(listOf(wakeup), idleSession, now))
        assertEquals(now - 4_000 + LONG_TOOL_MS, nextLongToolAt(listOf(wakeup, fastBuild), busySession, now))
        assertNull(nextLongToolAt(listOf(wakeup, ChatItem.Reply("r1", "woke up", ts = now)), idleSession, now))

        // Once the user speaks or the agent replies after ScheduleWakeup, it is no longer waiting.
        val afterReply = backgroundTasks(listOf(wakeup, ChatItem.Reply("r1", "woke up", ts = now)), idleSession, now)
        assertEquals(emptyList<String>(), afterReply.map { it.id })

        // An interrupted/stale running foreground tool from an earlier turn must not be pinned in backgroundTasks or nextLongToolAt.
        val staleLong = ChatItem.Tool("6", "Bash", mapOf("command" to "cargo test"), ts = now - 20_000)
        val staleFast = ChatItem.Tool("7", "Bash", mapOf("command" to "cargo build"), ts = now - 3_000)
        val userTurn = ChatItem.User("u1", "next question", ts = now)
        val replyTurn = ChatItem.Reply("r2", "answer", ts = now)
        assertEquals(emptyList<String>(), backgroundTasks(listOf(staleLong, userTurn), busySession, now).map { it.id })
        assertEquals(emptyList<String>(), backgroundTasks(listOf(staleLong, replyTurn), busySession, now).map { it.id })
        assertNull(nextLongToolAt(listOf(staleFast, userTurn), busySession, now))
        assertNull(nextLongToolAt(listOf(staleFast, replyTurn), busySession, now))
        // A running tool after the latest turn still counts.
        val currentLong = ChatItem.Tool("8", "Bash", mapOf("command" to "cargo test"), ts = now - 15_000)
        val currentFast = ChatItem.Tool("9", "Bash", mapOf("command" to "cargo build"), ts = now - 2_000)
        assertEquals(listOf("8"), backgroundTasks(listOf(staleLong, userTurn, currentLong), busySession, now).map { it.id })
        assertEquals(now - 2_000 + LONG_TOOL_MS, nextLongToolAt(listOf(staleFast, userTurn, currentFast), busySession, now))
    }

    @Test fun toolRunsFoldsInterleavedThinking() {
        val t1 = ChatItem.Thinking("th1", "Let me check the file")
        val c1 = ChatItem.Tool("c1", "Read", mapOf("file_path" to "a.kt"), result = "ok")
        val t2 = ChatItem.Thinking("th2", "Now let me edit it")
        val c2 = ChatItem.Tool("c2", "Edit", mapOf("file_path" to "a.kt"), result = "ok")
        val reply = ChatItem.Reply("r1", "Done")
        val loneThink = ChatItem.Thinking("th3", "Standalone thought")

        val items = listOf(t1, c1, t2, c2, reply, loneThink)
        val runs = toolRuns(items, compact = true)
        assertEquals(setOf(t1.key), runs.keys)
        assertEquals(listOf(t1, c1, t2, c2), runs[t1.key])
        assertEquals(listOf(t1, reply, loneThink), withoutRunMembers(items, runs))

        // Standalone thinking blocks (even consecutive ones) with no tool stay untouched.
        val onlyThinking = listOf(t1, t2)
        assertTrue(toolRuns(onlyThinking, compact = true).isEmpty())

        // Compact off disables folding.
        assertTrue(toolRuns(items, compact = false).isEmpty())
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
