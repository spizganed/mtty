package com.spizganed.meowtty

import org.junit.Assert.assertEquals
import org.junit.Test

/** The terminal button and "Continue in chat only" follow the caps of the session, not the agent name. */
class SwitchButtonsTest {
    private fun s(window: String, headless: Boolean, caps: Caps?) = Session("a", "/", window, "", false, mode = null, prompt = null, login = null, headless = headless, caps = caps)

    @Test fun chatOnlyOpensTheTerminalOnlyWhenTheAgentCanSwitch() {
        assertEquals(true, canOpenTerminal(s("codex", true, Caps(setOf("chat", "terminal", "switch")))))
        assertEquals(false, canOpenTerminal(s("antigravity", true, Caps(setOf("chat", "terminal")))))
        assertEquals(true, canOpenTerminal(s("antigravity", false, Caps(setOf("chat", "terminal")))))
    }

    @Test fun anOldMeowttydKeepsTheOldRule() {
        assertEquals(false, canOpenTerminal(s("deepseek", true, null)))
        assertEquals(true, canOpenTerminal(s("codex", true, null)))
        assertEquals(false, canSwitchToChat(s("codex", false, null)))
    }

    @Test fun aTerminalGoesOnInChatOnlyWhenTheAgentCanSwitch() {
        assertEquals(true, canSwitchToChat(s("opencode", false, Caps(setOf("chat", "terminal", "switch")))))
        assertEquals(false, canSwitchToChat(s("opencode", true, Caps(setOf("chat", "terminal", "switch")))))
        assertEquals(false, canSwitchToChat(s("pi", false, Caps(setOf("terminal")))))
    }
}
