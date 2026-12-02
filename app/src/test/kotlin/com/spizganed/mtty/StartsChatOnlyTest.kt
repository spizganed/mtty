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
import org.junit.Test

class StartsChatOnlyTest {
    @Test fun anAgentWithAChatStartsChatOnly() {
        assertEquals(true, startsChatOnly("codex", Caps(setOf("chat", "terminal"))))
        assertEquals(true, startsChatOnly("deepseek", Caps(setOf("chat"))))
    }

    @Test fun anAgentWithNoChatNeverDoes() = assertEquals(false, startsChatOnly("custom", Caps(setOf("terminal"))))

    @Test fun noCapsKeepsTheNames() {
        assertEquals(true, startsChatOnly("claude-b", null))
        assertEquals(true, startsChatOnly("pi", null))
        assertEquals(false, startsChatOnly("shell", null))
    }
}
