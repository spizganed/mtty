package com.spizganed.mtty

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
