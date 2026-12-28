package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The merge of one chat message in one list ([ChatMerger]): the same rows and keys as one merge for each item. */
class ChatMergeTest {
    private fun user(id: String, text: String, cid: String? = null) = JSONObject().put("kind", "user").put("id", id).put("text", text).apply { if (cid != null) put("cid", cid) }
    private fun text(id: String, text: String) = JSONObject().put("kind", "text").put("id", id).put("text", text)
    private fun think(id: String) = JSONObject().put("kind", "thinking").put("id", id).put("text", "hm")
    private fun tool(id: String, name: String = "Bash") = JSONObject().put("kind", "tool").put("id", id).put("name", name)
    private fun result(tool: String, text: String) = JSONObject().put("kind", "result").put("tool", tool).put("text", text)
    private fun image(id: String) = JSONObject().put("kind", "image").put("id", id).put("src", "/s/$id.png")

    private fun ChatMerger.all(vararg items: JSONObject, reset: Boolean = false) = apply { chatEntries(JSONArray(items.toList())).forEach { merge(it, reset) } }
    private fun pending(cid: String, text: String = "go", send: Send = Send.Sent, images: List<String> = emptyList()) =
        ChatItem.User("$PENDING$cid", text, 1, cid = cid, send = send, images = images)

    @Test fun aTurnStreamsAndEnds() {
        val m = ChatMerger(listOf(pending("c1", "hi"))).all(
            user("u1", "hi", "c1"), think("live-think"), text("live", "Hel"), text("live", "Hello"),
        )
        val liveKey = m.items.first { it.id == "live" }.key
        m.all(think("th1"), tool("t1"), result("t1", "ok"), text("r1", "Hello."))
        // The final reply takes the place of the live bubble: the tool call that came after the live text stays below it.
        assertEquals(listOf("u1", "th1", "r1", "t1"), m.items.map { it.id })
        // The pending bubble gave its key to the line, the live bubble to the final reply.
        assertEquals("${PENDING}c1", m.items[0].key)
        assertEquals(liveKey, m.items[2].key)
        assertEquals("ok", (m.items[3] as ChatItem.Tool).result)
    }

    @Test fun rowsGoInBeforeThePendingBubbles() {
        val m = ChatMerger(listOf(ChatItem.User("u0", "a"), pending("c1", "later"), pending("c2", "x", Send.Failed)))
        m.all(tool("t1"), text("r1", "done"), user("u1", "other"))
        // "other" matches no bubble by words; the oldest not queued takes it.
        assertEquals(listOf("u0", "t1", "r1", "u1", "${PENDING}c2"), m.items.map { it.id })
        assertEquals("${PENDING}c1", m.items[3].key)
    }

    @Test fun aLineOfTwoMessagesTakesBothBubbles() {
        val line = user("u1", "a\nb", "c1").put("cids", org.json.JSONArray(listOf("c1", "c2")))
        for (reset in listOf(false, true)) {
            val m = ChatMerger(listOf(pending("c1", "a"), pending("c2", "b"), pending("c3", "c"))).all(line, reset = reset)
            assertEquals(listOf("u1", "${PENDING}c3"), m.items.map { it.id })
        }
    }

    @Test fun aBubbleWithNoLineSettles() {
        val m = ChatMerger(listOf(ChatItem.Reply("r0", "old", 1), pending("c1", "a").copy(ts = 5), pending("c2", "b").copy(ts = 20)))
        m.settle()
        assertEquals(listOf("r0", "${PENDING}c1", "${PENDING}c2"), m.items.map { it.id }) // no reply after them
        m.all(text("r1", "new").put("ts", 10))
        m.settle()
        assertEquals(listOf("r0", "settled-c1", "r1", "${PENDING}c2"), m.items.map { it.id })
        m.all(user("u1", "a", "c1")) // its line comes late
        assertEquals(listOf("r0", "u1", "r1", "${PENDING}c2"), m.items.map { it.id })
        assertEquals("${PENDING}c1", m.items[1].key)
    }

    @Test fun aResetDoesNotGuessABubble() {
        val m = ChatMerger(listOf(pending("q1", "usage update"))).all(user("u1", "older"), tool("t1"), user("u2", "go"), reset = true)
        assertEquals(listOf("u1", "t1", "u2", "${PENDING}q1"), m.items.map { it.id })
    }

    @Test fun anItemSentAgainReplacesItself() {
        val m = ChatMerger(emptyList()).all(user("u1", "a"), tool("t1"), text("r1", "x"), tool("t1", "Agent"), text("r1", "y"), user("u1", "a"))
        assertEquals(listOf("u1", "t1", "r1"), m.items.map { it.id })
        assertEquals("Agent", (m.items[1] as ChatItem.Tool).name)
        assertEquals("y", (m.items[2] as ChatItem.Reply).text)
    }

    @Test fun aResultForNoToolChangesNothing() {
        val m = ChatMerger(emptyList()).all(tool("t1"), result("t9", "lost"))
        assertNull((m.items.single() as ChatItem.Tool).result)
    }

    @Test fun aStaleLiveReplyGoesAndANewOneStarts() {
        val m = ChatMerger(emptyList()).all(text("live", "a"), tool("t1"), text("live", "b"))
        assertEquals(listOf("t1", "live"), m.items.map { it.id })
        assertEquals("b", (m.items[1] as ChatItem.Reply).text)
    }

    @Test fun aPictureGoesBeforeItsBubbleOrReplacesAnEmptyOne() {
        val withWords = ChatMerger(listOf(pending("c1", "look", images = listOf("a")))).all(image("i1"), image("i1"))
        assertEquals(listOf("i1", "${PENDING}c1"), withWords.items.map { it.id })
        val noWords = ChatMerger(listOf(pending("c1", "", images = listOf("a")))).all(image("i1"))
        assertEquals(listOf("i1"), noWords.items.map { it.id })
    }

    @Test fun aNoticeWithAKnownIdIsNotAdded() {
        val m = ChatMerger(emptyList()).all(tool("x"), JSONObject().put("kind", "notice").put("id", "x").put("text", "n"))
        assertEquals(1, m.items.size)
    }

    @Test fun aTakenBackPromptIsNotShown() {
        val m = ChatMerger(emptyList(), takenBack = " say hi ").all(user("u1", "say hi"), user("u2", "say hi"))
        assertEquals(listOf("u2"), m.items.map { it.id })
        assertNull(m.takenBack)
    }

    @Test fun aReloadKeepsTheKeysOfTheRowsBefore() {
        val keys = HashMap<String, String>()
        ChatMerger(listOf(pending("c1", "hi")), keys).all(user("u1", "hi"), text("live", "x"), text("r1", "x."))
        val reload = ChatMerger(emptyList(), keys).all(user("u1", "hi"), text("r1", "x."), reset = true)
        assertEquals(listOf("${PENDING}c1", keys["r1"]), reload.items.map { it.key })
    }

    /** A reset of thousands of items: one list, every row once, keys unique, the pending bubble last. */
    @Test fun aBigResetKeepsOrderAndUniqueKeys() {
        val n = 5000
        val items = (0 until n).flatMap { i -> listOf(user("u$i", "q$i"), tool("t$i"), result("t$i", "ok"), text("r$i", "a$i")) }
        val m = ChatMerger(listOf(pending("c", "not yet"))).all(*items.toTypedArray(), reset = true)
        val out = m.items
        // A result goes into its tool card: 3 rows for each turn, then the bubble.
        assertEquals((0 until n).flatMap { listOf("u$it", "t$it", "r$it") } + "${PENDING}c", out.map { it.id })
        assertEquals(out.size, out.map { it.key }.toSet().size)
        assertTrue(out.filterIsInstance<ChatItem.Tool>().all { it.result == "ok" })
    }
}
