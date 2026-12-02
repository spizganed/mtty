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

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandoffTest {
    @Test fun keepsUserAndReplies_dropsTools() {
        val p = handoffPrompt("Claude Code", listOf(ChatItem.User("1", "fix the build"), ChatItem.Reply("2", "Done: aapt2 path.")))
        assertTrue(p.contains("User: fix the build"))
        assertTrue(p.contains("Claude Code: Done: aapt2 path."))
        assertTrue(p.contains("Here is that chat"))
    }

    @Test fun overBudget_keepsTheNewest() {
        val items = (1..50).map { ChatItem.User("$it", "message $it ${"x".repeat(100)}") }
        val p = handoffPrompt("Codex", items, budget = 1000)
        assertTrue(p.contains("message 50"))
        assertFalse(p.contains("message 1 "))
        assertTrue(p.contains("older ones are left out"))
    }
}
