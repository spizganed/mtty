package com.spizganed.mtty

import org.junit.Assert.assertEquals
import org.junit.Test

/** The terminal button and "Continue in chat only" follow the caps of the session, not the agent name. */
class SwitchButtonsTest {
    private fun s(window: String, headless: Boolean, caps: Caps?) = Session("a", "/", window, "", false, mode = null, prompt = null, login = null, headless = headless, caps = caps)

    @Test fun chatOnlyOpensTheTerminalWhenTerminalCapPresent() {
        assertEquals(true, canOpenTerminal(s("codex", true, Caps(setOf("chat", "terminal")))))
        assertEquals(false, canOpenTerminal(s("antigravity", true, Caps(setOf("chat")))))
        assertEquals(true, canOpenTerminal(s("antigravity", false, Caps(setOf("chat", "terminal")))))
    }

    @Test fun anOldMttydKeepsTheOldRule() {
        assertEquals(false, canOpenTerminal(s("deepseek", true, null)))
        assertEquals(true, canOpenTerminal(s("codex", true, null)))
    }
}
