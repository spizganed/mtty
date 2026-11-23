package com.spizganed.mtty

import org.junit.Assert.assertEquals
import org.junit.Test

class StartsChatOnlyTest {
    @Test fun agentWithAChatStartsChatOnly() {
        assertEquals(true, startsChatOnly("codex", Caps(setOf("chat", "terminal"))))
        assertEquals(true, startsChatOnly("deepseek", Caps(setOf("chat"))))
    }

    @Test fun agentWithNoChatNeverDoes() = assertEquals(false, startsChatOnly("pi", Caps(setOf("terminal"))))

    @Test fun noCapsKeepsTheNames() {
        assertEquals(true, startsChatOnly("claude-b", null))
        assertEquals(true, startsChatOnly("deepseek", null))
        assertEquals(false, startsChatOnly("pi", null))
    }
}
