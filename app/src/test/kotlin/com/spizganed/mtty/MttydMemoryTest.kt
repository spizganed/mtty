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

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** The caches of a link stay bounded: the picture budget, and the row keys of a session that ended. */
class MttydMemoryTest {
    @Test fun theBudgetDropsTheOldestPictureOverTheCount() {
        val b = PicBudget(maxCount = 3, maxBytes = 1000)
        assertEquals(emptyList<String>(), b.put("a", 10))
        b.put("b", 10); b.put("c", 10)
        b.touch("a") // used again: "b" is now the oldest
        assertEquals(listOf("b"), b.put("d", 10))
        assertEquals(3, b.count)
    }

    @Test fun theBudgetDropsPicturesOverTheBytesButNeverTheNewOne() {
        val b = PicBudget(maxCount = 10, maxBytes = 100)
        b.put("a", 40); b.put("b", 40)
        assertEquals(listOf("a", "b"), b.put("big", 90))
        assertEquals(90, b.bytes)
        // One picture over the whole budget stays: the screen shows it.
        assertEquals(listOf("big"), b.put("huge", 500))
        assertEquals(1, b.count)
        b.remove("huge"); assertEquals(0, b.bytes)
    }

    @Test fun theBudgetCountsAPictureThatCameAgainOnce() {
        val b = PicBudget(maxCount = 2, maxBytes = 100)
        b.put("a", 30); b.put("a", 50)
        assertEquals(50, b.bytes)
        b.clear(); assertEquals(0, b.count)
    }

    @Test fun aPictureFitsItsBoxAndNeverGrows() {
        assertEquals(1000f, fitWidth(2000, 1000, 1000f))
        assertEquals(500f, fitWidth(1000, 2000, 1000f))
        assertEquals(100f, fitWidth(100, 50, 1000f))
    }

    private fun userLine(id: String) = JSONObject().put("t", "chat").put("session", "s")
        .put("items", JSONArray(listOf(JSONObject().put("id", id).put("kind", "user").put("text", "say banana"))))

    /** A session that ended drops its row keys: a new session of that name starts with none. */
    @Test fun anEndedSessionDropsItsRowKeys() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.wanted.value = "s"
        link.chat.value = listOf(ChatItem.User("${PENDING}c3", "say banana", 1, cid = "c3", send = Send.Sent))
        link.handle(userLine("u3"))
        assertEquals("${PENDING}c3", link.chat.value.single().key)
        link.handle(JSONObject().put("t", "detached").put("session", "s"))
        link.chat.value = emptyList()
        link.handle(userLine("u3").put("reset", true))
        assertEquals(listOf("u3"), link.chat.value.map { it.key })
    }

    /** The row keys of one session do not reach another one. */
    @Test fun rowKeysAreKeptForEachSession() {
        val link = Mttyd("ws://127.0.0.1:1")
        link.wanted.value = "s"
        link.chat.value = listOf(ChatItem.User("${PENDING}c3", "say banana", 1, cid = "c3", send = Send.Sent))
        link.handle(userLine("u3"))
        link.wanted.value = "t"
        link.chat.value = emptyList()
        link.handle(userLine("u3").put("session", "t").put("reset", true))
        assertEquals(listOf("u3"), link.chat.value.map { it.key })
        link.wanted.value = "s"
        link.chat.value = emptyList()
        link.handle(userLine("u3").put("reset", true))
        assertEquals(listOf("${PENDING}c3"), link.chat.value.map { it.key })
    }

    @Test fun aPictureOnScreenStaysOverTheBudget() {
        val b = PicBudget(maxCount = 10, maxBytes = 100)
        val screen = (1..12).map { "p$it" }.toSet()
        screen.forEach { assertEquals(emptyList<String>(), b.put(it, 20, screen)) }
        assertEquals(12, b.count)
        // One leaves the screen: it is the first to go.
        assertEquals(listOf("p3"), b.put("p12", 20, screen - "p3"))
    }
}
