package com.spizganed.mtty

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
