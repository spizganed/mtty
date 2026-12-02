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

/** A terminal window shows only its terminal; a chat-only window shows the chat when available. */
class TerminalShownTest {
    private fun s(headless: Boolean) = Session("a", "/", "codex", "", false, mode = null, prompt = null, login = null, headless = headless, caps = null)

    @Test fun terminalWindowShowsTerminal() {
        assertEquals(true, terminalShown(s(false), true))
        assertEquals(false, terminalShown(s(true), true))
    }

    @Test fun noChatShowsTheTerminal() = assertEquals(true, terminalShown(s(true), false))
}
