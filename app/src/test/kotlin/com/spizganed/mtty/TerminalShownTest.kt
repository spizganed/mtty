package com.spizganed.mtty

import org.junit.Assert.assertEquals
import org.junit.Test

/** A terminal window shows only its terminal, except in the old way (the chat view of terminals). */
class TerminalShownTest {
    private fun s(headless: Boolean) = Session("a", "/", "codex", "", false, mode = null, prompt = null, login = null, headless = headless, caps = null)

    @Test fun theDefaultShowsTheTerminalOfATerminalWindow() {
        assertEquals(true, terminalShown(false, s(false), true, terminalView = false))
        assertEquals(false, terminalShown(true, s(true), true, terminalView = false))
    }

    @Test fun theOldWayShowsTheChatViewUntilTheUserAsks() {
        assertEquals(false, terminalShown(false, s(false), true, terminalView = true))
        assertEquals(true, terminalShown(true, s(false), true, terminalView = true))
        assertEquals(false, terminalShown(true, s(true), true, terminalView = true))
    }

    @Test fun noChatShowsTheTerminal() = assertEquals(true, terminalShown(false, s(false), false, terminalView = true))
}
