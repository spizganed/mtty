package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import java.io.File
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SchedulePickTest {
    private val old = Schedule("s1", "Fix the build", "/root/projects/a", "claude_b", "Fix the build", "daily", "08:00", null, true, 0, null)

    private fun back(s: Schedule) = Schedule.list(JSONArray().put(s.json())).single()

    @Test fun modelEffortAndSourceGoRound() {
        val s = old.copy(model = "opus", effort = "high", source = "claude")
        assertEquals(s, back(s))
    }

    @Test fun anOldScheduleHasNone() {
        val s = back(old)
        assertNull(s.model); assertNull(s.effort); assertNull(s.source)
        assertEquals(false, old.json().has("effort"))
    }

    @Test fun thePickerShowsTheAgentAndTheAccount() {
        val c = choiceOf(old)
        assertEquals("claude" to "claude_b", c.harness to c.account)
        assertEquals("claude_b", c.real(emptyMap()))
        val o = choiceOf(old.copy(harness = "openrouter", model = "x"))
        assertEquals("claude" to "openrouter", o.harness to o.real(emptyMap()))
    }

    @Test fun aNameFromThePromptFollowsThePrompt() {
        assertEquals("", old.unnamed().name)
        assertEquals("New words", old.unnamed().copy(prompt = " New words ").named().name)
        assertEquals("Mine", old.copy(name = "Mine").unnamed().named().name)
    }

    @Test fun sdcardIsThePhoneStorage() {
        val root = File("/r"); val phone = File("/p")
        assertEquals(File("/p/DCIM"), hostFile(root, phone, "/sdcard/DCIM"))
        assertEquals(phone, hostFile(root, phone, "/sdcard"))
        assertEquals(File("/r/sdcardx"), hostFile(root, phone, "/sdcardx"))
    }
}
