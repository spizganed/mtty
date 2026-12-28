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
import org.junit.Test

/** The chat state of the app for the messages of mttyd, in the orders that a real link gives. */
class MttydChatTest {
    private fun queue(vararg entries: Pair<String, String>) = JSONObject().put("t", "queue").put("session", "s")
        .put("list", JSONArray(entries.map { (id, cid) -> JSONObject().put("id", id).put("text", "say banana").put("cid", cid) }))
    private fun userLine(id: String) = JSONObject().put("t", "chat")
        .put("items", JSONArray(listOf(JSONObject().put("id", id).put("kind", "user").put("text", "say banana"))))

    @Test fun theAgentToolsOfMttydBecomeTheState() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.handle(JSONObject("""{"t":"agent-tools","groups":[{"id":"alerts","on":true},{"id":"location","on":false}],"prompt":"Hi","promptChars":2}"""))
        assertEquals(AgentToolsState(listOf(AgentToolGroup("alerts", true), AgentToolGroup("location", false)), "Hi", 2), link.agentTools.state.value)
    }

    /** User bug (2026-11-24): queued, then Stop. The transcript line came before the empty queue: the message showed twice. */
    @Test fun aQueuedMessageShowsOnceWhenItsLineComesBeforeTheEmptyQueue() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.wanted.value = "s"
        link.chat.value = listOf(ChatItem.User("${PENDING}c2", "say banana", 1, cid = "c2", send = Send.Sent))
        link.handle(queue("q1" to "c2"))
        link.handle(userLine("u-real"))
        link.handle(queue("q1" to "c2")) // a queue message that left mttyd before the line
        assertEquals(1, link.chat.value.count { it is ChatItem.User && it.text == "say banana" })
        link.handle(queue())
        assertEquals(listOf("u-real"), link.chat.value.filterIsInstance<ChatItem.User>().map { it.id })
    }

    private fun chat(vararg items: JSONObject) = JSONObject().put("t", "chat").put("items", JSONArray(items.toList()))
    private fun image(id: String, src: String) = JSONObject().put("id", id).put("kind", "image").put("src", src)

    /** User ask (2026-11-24): a picture sits in the bubble from the tap on Send. Its image item comes before the line, as in a transcript. */
    @Test fun aSentPictureStaysBeforeItsLine() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.chat.value = listOf(ChatItem.User("${PENDING}c1", "look", 1, cid = "c1", send = Send.Sent, images = listOf("/tmp/mtty-attach/a.png")))
        link.handle(chat(image("u1.img0", "/sent/a.png")))
        link.handle(chat(JSONObject().put("id", "u1").put("kind", "user").put("text", "look")))
        assertEquals(listOf("u1.img0", "u1"), link.chat.value.map { it.id })
    }

    /** A picture with no words gets no transcript line: its image item takes the place of the bubble. */
    @Test fun aPictureWithNoWordsReplacesItsBubble() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.chat.value = listOf(ChatItem.User("${PENDING}c1", "", 1, cid = "c1", send = Send.Sent, images = listOf("/tmp/mtty-attach/a.png")))
        link.handle(chat(image("u1.img0", "/sent/a.png")))
        assertEquals(listOf("u1.img0"), link.chat.value.map { it.id })
    }

    /** User bug (2026-11-26): after a tab switch the reload gave a sent line a new row key; the old row stayed as a ghost bubble. */
    @Test fun aSentLineKeepsItsRowKeyAfterAReload() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.chat.value = listOf(ChatItem.User("${PENDING}c3", "say banana", 1, cid = "c3", send = Send.Sent))
        link.handle(userLine("u3"))
        val key = link.chat.value.single().key
        link.chat.value = emptyList() // another chat in front
        link.handle(userLine("u3").put("reset", true))
        assertEquals(listOf(key), link.chat.value.map { it.key })
    }

    /** User report (2026-12-22): pictures of one chat showed in another, and sent messages with pictures doubled. */
    @Test fun aPictureBelongsToItsChat() {
        assertEquals(false, picKey("shot.png", "a") == picKey("shot.png", "b"))
        assertEquals(picKey("/x/shot.png", "a"), picKey("/x/shot.png", "b"))
        assertEquals("look", words("[Image #1] look"))
        val link = Mttyd("ws://127.0.0.1:1")
        link.chat.value = listOf(ChatItem.User("${PENDING}c1", "text", 1, cid = "c1"), ChatItem.User("${PENDING}c2", "look", 1, cid = "c2", images = listOf("/tmp/a.png")))
        link.handle(chat(image("u2.img0", "/sent/a.png")))
        assertEquals(listOf("${PENDING}c1", "u2.img0", "${PENDING}c2"), link.chat.value.map { it.id })
    }

    /** A reply shows its pictures as they were when it came. */
    @Test fun aReplyKeepsItsPinnedPictures() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.handle(chat(JSONObject().put("id", "r1").put("kind", "text").put("text", "![x](shot.png)").put("pics", JSONObject().put("shot.png", "/pins/1.png"))))
        assertEquals(listOf("/pins/1.png"), imageSources(link.chat.value))
    }

    /** User bug (2026-12-22): the first message of a new chat showed in the chat before it. */
    @Test fun aQueueStaysInItsSession() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.attach("s")
        link.handle(queue("q1" to "c9"))
        assertEquals(1, link.chat.value.size)
        link.attach("old")
        link.handle(queue("q1" to "c9")) // still on the way after the switch
        link.handle(chat(JSONObject().put("id", "x1").put("kind", "text").put("text", "old tab")).put("session", "old"))
        assertEquals(listOf("x1"), link.chat.value.map { it.id })
    }

    /** A message that did not go stays in its chat when the user looks at another one and comes back. */
    @Test fun anUnsentMessageStaysInItsChat() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.attach("a")
        link.sendMessage("fix it", emptyList(), "fix it")
        val cid = (link.chat.value.single() as ChatItem.User).cid
        link.attach("b")
        assertEquals(emptyList<ChatItem>(), link.chat.value)
        link.handle(JSONObject().put("t", "send-failed").put("session", "a").put("cid", cid).put("error", "no link"))
        link.attach("a")
        val back = link.chat.value.single() as ChatItem.User
        assertEquals(cid to Send.Failed, back.cid to back.send)
    }

    /** A queued message that could not go in is red after a reload, and a tap leaves no copy of it in the chat. */
    @Test fun aFailedQueuedMessageGoesBackToTheBox() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.attach("s")
        val item = JSONObject().put("id", "q1").put("text", "fix it").put("cid", "c1").put("failed", "gone")
        link.handle(JSONObject().put("t", "queue").put("session", "s").put("list", JSONArray(listOf(item))))
        val bubble = link.chat.value.single() as ChatItem.User
        assertEquals(Send.Failed to "gone", bubble.send to bubble.error)
        // The bubble goes only when mttyd took the message out: the agent can have it by then.
        link.retry(bubble)
        link.handle(JSONObject().put("t", "unqueued").put("session", "s").put("id", "q1").put("ok", false))
        assertEquals(1, link.chat.value.size)
        link.retry(bubble)
        link.handle(JSONObject().put("t", "unqueued").put("session", "s").put("id", "q1").put("ok", true))
        assertEquals(emptyList<ChatItem>(), link.chat.value)
    }

    /** The session list can open the new chat before `created` comes: the first message shows there once, never later. */
    @Test fun aFirstMessageShowsWhenTheListOpensTheChatFirst() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.firstMessage = Mttyd.FirstMessage("hello", emptyList())
        link.attach("new")
        link.handle(JSONObject().put("t", "created").put("session", "new"))
        assertEquals(listOf("${PENDING}first"), link.chat.value.map { it.id })
        assertEquals(null, link.firstMessage)
    }

    /** A chat message names its session: one of the tab before, still on the way after a switch, is dropped. */
    @Test fun aChatMessageOfAnotherSessionIsDropped() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.wanted.value = "b"
        link.handle(chat(JSONObject().put("id", "x1").put("kind", "text").put("text", "old tab")).put("session", "a"))
        link.handle(chat(JSONObject().put("id", "y1").put("kind", "text").put("text", "this tab")).put("session", "b"))
        assertEquals(listOf("y1"), link.chat.value.map { it.id })
    }

    /** Two bubbles with the same words: the line takes the bubble of its cid, not the first one. */
    @Test fun aLineWithACidReplacesTheBubbleOfThatCid() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.wanted.value = "s"
        link.chat.value = listOf(
            ChatItem.User("${PENDING}c1", "go", 1, cid = "c1", send = Send.Sent),
            ChatItem.User("${PENDING}c2", "go", 2, cid = "c2", send = Send.Sent),
        )
        link.handle(chat(JSONObject().put("id", "u2").put("kind", "user").put("text", "go").put("cid", "c2")).put("session", "s"))
        assertEquals(listOf("${PENDING}c1", "u2"), link.chat.value.map { it.id })
    }

    /** A queued message stays at the end while the running turn adds thinking, tools and replies. */
    @Test fun aQueuedBubbleStaysAtTheEndWhileTheTurnRuns() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.wanted.value = "s"
        link.chat.value = listOf(
            ChatItem.User("u1", "first", 1),
            ChatItem.User("${PENDING}q1", "follow up", 2, cid = "q1", send = Send.Sent),
        )
        link.handle(queue("q1" to "q1"))
        link.handle(chat(
            JSONObject().put("id", "live-think").put("kind", "thinking").put("text", "working"),
            JSONObject().put("id", "t1").put("kind", "tool").put("name", "Edit"),
            JSONObject().put("id", "r1").put("kind", "text").put("text", "done"),
        ).put("session", "s"))
        assertEquals(listOf("u1", "t1", "r1", "${PENDING}q1"), link.chat.value.map { it.id })
    }

    /** A chat reset keeps unmatched pending/queued bubbles at the end, never above older messages. */
    @Test fun aResetKeepsQueuedBubblesAtTheEndAndDoesNotStealThem() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.wanted.value = "s"
        link.chat.value = listOf(
            ChatItem.User("${PENDING}q1", "usage update", 2, cid = "q1", send = Send.Sent),
        )
        link.handle(chat(
            JSONObject().put("id", "u1").put("kind", "user").put("text", "older prompt"),
            JSONObject().put("id", "t1").put("kind", "tool").put("name", "Edit"),
            JSONObject().put("id", "u2").put("kind", "user").put("text", "go"),
        ).put("reset", true).put("session", "s"))
        assertEquals(listOf("u1", "t1", "u2", "${PENDING}q1"), link.chat.value.map { it.id })
    }

    private fun sessionMsg(name: String, chatId: String?) = JSONObject().put("t", "sessions").put("harness", JSONArray()).put(
        "list",
        JSONArray().put(
            JSONObject().put("name", name).put("path", "/p").put("window", "0").put("title", "T").put("busy", false)
                .apply { if (chatId != null) put("chat", chatId) },
        ),
    )

    /** An uncut reset on the same chat keeps an older settled bubble (e.g. first message had no transcript line). */
    @Test fun anUncutResetKeepsAnOlderSettledBubble() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.wanted.value = "s"
        link.handle(sessionMsg("s", "c1"))
        link.chat.value = listOf(ChatItem.User("${SETTLED}s1", "first msg", 100, send = Send.Sent))
        link.handle(chat(
            JSONObject().put("id", "r1").put("kind", "text").put("text", "reply").put("ts", 200),
        ).put("reset", true).put("session", "s"))
        assertEquals(listOf("${SETTLED}s1", "r1"), link.chat.value.map { it.id })
    }

    /** A reset drops settled bubbles when the session's chat id changed since the last reset. */
    @Test fun aResetDropsSettledBubbleWhenChatIdChanges() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.wanted.value = "s"
        link.handle(sessionMsg("s", "c1"))
        link.handle(chat(JSONObject().put("id", "u1").put("kind", "user").put("text", "hi").put("ts", 50)).put("reset", true).put("session", "s"))
        link.chat.value = link.chat.value + ChatItem.User("${SETTLED}s1", "old chat bubble", 100)
        link.handle(sessionMsg("s", "c2"))
        link.handle(chat(JSONObject().put("id", "u2").put("kind", "user").put("text", "new chat").put("ts", 200)).put("reset", true).put("session", "s"))
        assertEquals(listOf("u2"), link.chat.value.map { it.id })
    }

    /** A cut reset (400 items) drops a settled bubble older than the first item and keeps a newer one. */
    @Test fun aCutResetDropsOlderSettledBubbleAndKeepsNewerOne() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.wanted.value = "s"
        val items = Array(CHAT_RESET_ITEMS) { i ->
            JSONObject().put("id", "u$i").put("kind", "user").put("text", "m$i").put("ts", 200L + i)
        }
        link.chat.value = listOf(ChatItem.User("${SETTLED}s1", "old bubble", 100))
        link.handle(chat(*items).put("reset", true).put("session", "s"))
        assertEquals(CHAT_RESET_ITEMS, link.chat.value.size)
        assertEquals("u0", link.chat.value.first().id)

        link.chat.value = listOf(ChatItem.User("${SETTLED}s2", "recent bubble", 300))
        link.handle(chat(*items).put("reset", true).put("session", "s"))
        assertEquals(CHAT_RESET_ITEMS + 1, link.chat.value.size)
        assertEquals("${PENDING}s2", link.chat.value.last().id)
    }

    /** A picture with no size has no shape: a 0 in the box of a row ended the app. */
    @Test fun aPictureOfSizeZeroHasNoSize() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.keepSizes(JSONObject().put("session", "s").put("sizes", JSONObject().put("/a.png", JSONArray(listOf(0, 40))).put("/b.png", JSONArray(listOf(30, 40)))))
        assertEquals(null, link.picSize(picKey("/a.png", "s")))
        assertEquals(androidx.compose.ui.unit.IntSize(30, 40), link.picSize(picKey("/b.png", "s")))
    }
}
