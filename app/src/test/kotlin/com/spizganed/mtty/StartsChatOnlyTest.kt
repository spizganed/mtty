package com.spizganed.mtty

import org.junit.Assert.assertEquals
import org.junit.Test

class StartsChatOnlyTest {
    private val chatAndTerminal = Caps(setOf("chat", "terminal", "terminalChat"))
    private val chatOnlyAgent = Caps(setOf("chat"))
    private val terminalOnly = Caps(setOf("terminal"))

    @Test fun agentWithBothFollowsTheSetting() {
        assertEquals(true, startsChatOnly("codex", true, chatAndTerminal))
        assertEquals(false, startsChatOnly("codex", false, chatAndTerminal))
    }

    @Test fun agentWithNoTerminalAlwaysStartsChatOnly() = assertEquals(true, startsChatOnly("deepseek", false, chatOnlyAgent))

    @Test fun agentWithNoTerminalReaderAlwaysStartsChatOnly() = assertEquals(true, startsChatOnly("grok", false, Caps(setOf("chat", "terminal"))))

    @Test fun agentWithNoChatNeverDoes() = assertEquals(false, startsChatOnly("pi", true, terminalOnly))

    @Test fun noCapsKeepsTheOldNames() {
        assertEquals(true, startsChatOnly("claude-b", true, null))
        assertEquals(false, startsChatOnly("claude-b", false, null))
        assertEquals(true, startsChatOnly("deepseek", false, null))
        assertEquals(false, startsChatOnly("pi", true, null))
    }
}
