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

/** The two lines of the top bar of a chat: the title on top ([chatTitle]), the folder under it ([chatSubtitle]). */
class ChatSubtitleTest {
    @Test fun aChatWithNoTitleSaysNewChat() {
        assertEquals("New chat", chatTitle(null))
        assertEquals("New chat", chatTitle(" "))
        assertEquals("Fix the pill", chatTitle("Fix the pill"))
    }

    @Test fun theSecondLineIsTheFolder() {
        assertEquals("mtty", chatSubtitle("mtty", false))
        assertEquals("", chatSubtitle(" ", false))
    }

    @Test fun aQuestionComesFirst() = assertEquals("Waiting for you · mtty", chatSubtitle("mtty", true))
}
