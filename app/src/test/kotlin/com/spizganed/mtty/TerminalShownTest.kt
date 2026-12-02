package com.spizganed.mtty

import org.junit.Assert.assertEquals
import org.junit.Test

/** A terminal window shows only its terminal; a chat-only window shows the chat when available. */
class TerminalShownTest {
    private fun s(headless: Boolean) = Session("a", "/", "codex", "", false, mode = null, prompt = null, login = null, headless = headless, caps = null)

    @Test fun terminalWindowShowsTerminal() {
        assertEquals(true, terminalShown(s(false), true))
        assertEquals(false, terminalShown(s(true), true))
    }

    @Test fun noChatShowsTheTerminal() = assertEquals(true, terminalShown(s(true), false))
}
