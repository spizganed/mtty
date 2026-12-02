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

class ChatReplyPartsTest {
    @Test fun reactionAlone() = assertEquals("👍" to "", splitReaction("[react: 👍]"))

    // 2026-11-27: Opus sent the reaction and a sentence in one reply; the chat showed "[react: 👍]" as text.
    @Test fun reactionWithText() = assertEquals("👍" to "Noted.", splitReaction("[react: 👍]\n\nNoted."))

    @Test fun reactionInsideTextIsText() = assertEquals(null to "Type [react: x] here", splitReaction("Type [react: x] here"))

    // 2026-11-27: an image of the agent showed inside the text bubble.
    @Test fun imagesLeaveTheText() = assertEquals(
        listOf(ReplyPart.Text("Look:"), ReplyPart.Pictures(listOf("a.png", "b.png")), ReplyPart.Text("It is at x.")),
        replyParts("Look:\n\n![one](a.png)\n\n![two](b.png)\n\nIt is at x."),
    )

    @Test fun imageInCodeBlockStays() {
        val md = "```\n![one](a.png)\n```"
        assertEquals(listOf(ReplyPart.Text(md)), replyParts(md))
    }
}
