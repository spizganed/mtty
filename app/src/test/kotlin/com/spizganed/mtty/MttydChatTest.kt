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
}
