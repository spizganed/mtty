package com.spizganed.mtty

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

    /** User bug (2026-11-24): queued, then Stop. The transcript line came before the empty queue: the message showed twice. */
    @Test fun aQueuedMessageShowsOnceWhenItsLineComesBeforeTheEmptyQueue() {
        val link = Mttyd("ws://127.0.0.1:1")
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
}
