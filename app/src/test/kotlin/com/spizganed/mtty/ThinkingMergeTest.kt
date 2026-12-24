package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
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

class ThinkingMergeTest {
    private val tool = ChatItem.Tool("t1", "Bash", emptyMap())

    private fun mergeThinking(items: List<ChatItem>, think: ChatItem.Thinking, keys: MutableMap<String, String> = HashMap()) =
        ChatMerger(items, keys).apply { think(think) }.items

    @Test fun finalThinking_takesThePlaceAndKeyOfTheLiveOne() {
        var items: List<ChatItem> = listOf(ChatItem.User("u", "hi"))
        items = mergeThinking(items, ChatItem.Thinking("live-think", "I look"))
        val liveKey = items.last().key
        items = mergeThinking(items, ChatItem.Thinking("live-think", "I look at the file"))
        items = items + tool // a tool call comes while the thinking is still live
        items = mergeThinking(items, ChatItem.Thinking("th-1", "I look at the file."))
        assertEquals(listOf("u", "th-1", "t1"), items.map { it.id })
        assertEquals(liveKey, items[1].key)
    }

    @Test fun finalThinkingSentAgain_replacesItself() {
        var items: List<ChatItem> = listOf(ChatItem.Thinking("th-1", "a"), tool)
        items = mergeThinking(items, ChatItem.Thinking("th-1", "a, b"))
        assertEquals(listOf("th-1", "t1"), items.map { it.id })
        assertEquals("a, b", (items[0] as ChatItem.Thinking).text)
    }

    @Test fun finalThinkingWithNoLiveOne_goesToTheEnd() {
        val items = mergeThinking(listOf(tool), ChatItem.Thinking("th-2", "next"))
        assertEquals(listOf("t1", "th-2"), items.map { it.id })
    }

    @Test fun aReloadKeepsTheKeyFromTheLiveRow_noGhostRow() {
        val keys = HashMap<String, String>()
        var items: List<ChatItem> = mergeThinking(listOf(ChatItem.User("u", "hi")), ChatItem.Thinking("live-think", "I look"), keys)
        val liveKey = items.last().key
        items = mergeThinking(items, ChatItem.Thinking("th-1", "I look."), keys)
        // A reset (the chat opens again) sends the same item into an empty list: it keeps the row key, so no row fades out.
        val reloaded = mergeThinking(listOf(ChatItem.User("u", "hi")), ChatItem.Thinking("th-1", "I look."), keys)
        assertEquals(liveKey, reloaded.last().key)
    }

    @Test fun aNewLiveThinkingAfterAUserOrToolMovesToTheEndBeforePending() {
        var items: List<ChatItem> = listOf(
            ChatItem.User("u1", "hi"),
            ChatItem.Thinking("live-think", "old thought", key = "think-old"),
            tool,
            ChatItem.User("u2", "go"),
            ChatItem.User("${PENDING}q1", "queued", cid = "q1", send = Send.Sent),
        )
        items = mergeThinking(items, ChatItem.Thinking("live-think", "new thought"))
        assertEquals(listOf("u1", "t1", "u2", "live-think", "${PENDING}q1"), items.map { it.id })
    }
}
