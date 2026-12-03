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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of the Classic chat that moved to the Glass chat: every prompt choice, the background shells. */
class GlassPortsTest {
    @Test fun everyPromptChoiceStaysInReach() {
        val (buttons, rest) = promptLayout(listOf("Yes", "Yes, and allow ls", "Yes, and allow all", "No"))
        assertEquals(listOf(0, 1, 3), buttons.map { it.first })
        assertEquals(listOf(2), rest.map { it.first })
        val (few, none) = promptLayout(listOf("Yes", "No"))
        assertEquals(2, few.size)
        assertTrue(none.isEmpty())
    }

    @Test fun aTypedOptionTakesText() {
        assertTrue(isTypedOption("Type something."))
        assertEquals(false, isTypedOption("Yes"))
    }

    @Test fun onlyTheTasksThatRunShow() {
        fun bash(id: String) = ChatItem.Tool(id, "Bash", mapOf("command" to "sleep 9", "run_in_background" to "true"))
        fun s(shells: Int, headless: Boolean = false, ids: List<String> = emptyList(), crons: List<String> = emptyList()) =
            Session("a", "/", "claude", "", false, mode = null, prompt = null, login = null, shells = shells, headless = headless, shellTools = ids, cronTools = crons)
        val monitor = ChatItem.Tool("m", "Monitor", mapOf("command" to "tail -F x", "description" to "watch log"), result = "Monitor started (task b1)")
        val cron = ChatItem.Tool("c", "CronCreate", mapOf("cron" to "4,19 * * * *", "prompt" to "check"), result = "Scheduled recurring job 3290dce6 (4,19 * * * *). Next run: 6pm.")
        val items = listOf(bash("a"), ChatItem.Tool("x", "Read", emptyMap()), bash("b"), bash("c0"), monitor, cron)
        assertTrue(backgroundTasks(items, null).isEmpty())
        assertEquals(listOf("a", "m", "c"), backgroundTasks(items, s(2, true, listOf("a", "m"), listOf("c"))).map { it.id }) // chat only: mttyd names them
        assertTrue(backgroundTasks(items, s(0, true)).isEmpty()) // mttyd names no running task
        assertEquals("sleep 9", shellName(bash("a")))
        assertEquals("watch log", taskTitle(monitor))
        assertEquals("4,19 * * * *", taskTitle(cron))
        assertEquals("3290dce6" to true, cronJob(cron.result))
    }
}
