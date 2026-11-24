package com.spizganed.mtty

import org.junit.Assert.assertEquals
import org.junit.Test

/** The second line of the top bar of a chat ([chatSubtitle]). The user found the folder name twice in a new chat. */
class ChatSubtitleTest {
    @Test fun aNewChatSaysNewChatNotTheFolder() {
        assertEquals("New chat", chatSubtitle(null, false))
        assertEquals("New chat", chatSubtitle(" ", false))
    }

    @Test fun aTitleShows() = assertEquals("Fix the pill", chatSubtitle("Fix the pill", false))

    @Test fun aQuestionComesFirst() = assertEquals("Waiting for you · New chat", chatSubtitle(null, true))
}
