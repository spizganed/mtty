package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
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

    @Test fun `ticks on one line are no fence, and a block ends with as many ticks`() {
        assertEquals(0, fenceOf("```npm install```"))
        assertEquals(3, fenceOf("```kotlin"))
        assertEquals(4, fenceOf("````md"))
        assertEquals(false, closesFence("```", 4))
        assertEquals(true, closesFence("````", 3))
        assertEquals(false, closesFence("```kotlin", 3))
    }

    @Test fun replyPartsFastPathMatchesFullScan() {
        assertEquals(emptyList<ReplyPart>(), replyParts("   \n\n  "))
        assertEquals(listOf(ReplyPart.Text("Hello\n\nWorld")), replyParts("\nHello\n\nWorld\n"))
        assertEquals(listOf(ReplyPart.Text("a\nb")), replyParts("a\r\nb\r\n"))
    }

    @Test fun incrementalBlocksMatchFullParseAcrossStreamingPrefixes() {
        val full = """
            # Title

            First paragraph line.

            ```kotlin
            fun f() {

                val x = 1
            }
            ```

            - [x] done
            - [ ] todo

            | A | B |
            |---|---|
            | 1 | 2 |

            Final line.
        """.trimIndent()
        val inc = IncrementalBlocks()
        for (len in 1..full.length step 7) {
            val prefix = full.substring(0, len)
            val (sealed, tail) = inc.update(prefix)
            assertEquals("mismatch at prefix len $len", blocks(prefix), sealed.items + tail.items)
        }
        val (sealed, tail) = inc.update(full)
        assertEquals(blocks(full), sealed.items + tail.items)
    }

    @Test fun liveTailAndCloseRowsWithTailMatchFullComputation() {
        val t1 = ChatItem.Tool("t1", "Bash", emptyMap(), result = "ok")
        val t2 = ChatItem.Tool("t2", "Read", emptyMap(), result = "ok")
        val think = ChatItem.Thinking("live-think", "hmm")
        val live = ChatItem.Reply("live", "hi")
        val queued = ChatItem.User("queued:1", "next")

        val normal = listOf(t1, t2, think, live)
        val tail = liveTailAtEnd(normal, 2)
        assertEquals(listOf(think, live), tail)
        val settledClose = closeRows(listOf(t1, t2), foldThinking = true)
        assertEquals(closeRows(normal, foldThinking = true), closeRowsWithTail(settledClose, t2, tail!!, foldThinking = true))

        // Queued message after live item falls back (returns null) so order is never altered.
        assertEquals(null, liveTailAtEnd(listOf(t1, live, queued), 2))
    }
}
