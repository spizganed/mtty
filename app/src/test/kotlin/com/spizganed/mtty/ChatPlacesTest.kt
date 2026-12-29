package com.spizganed.mtty

import com.spizganed.mtty.ui.kit.ChatPlaces
import com.spizganed.mtty.ui.kit.ChatPlaces.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ChatPlacesTest {
    private val disk = HashMap<String, String>()
    private var writes = 0
    private fun places() = ChatPlaces(disk::get) { k, v -> writes++; if (v == null) disk.remove(k) else disk[k] = v }

    @Test fun thePlaceLivesThroughARestart() {
        places()["a"] = Place(false, "msg 7 x", 120, by = this)
        val p = places()["a"]!!
        assertEquals(Place(false, "msg 7 x", 120), p) // a window of the old process scrolled it: no window of this one
        assertNull(places()["b"])
    }

    @Test fun theEndIsNotKept() {
        val a = places()
        a["a"] = Place(false, "k", 5)
        a["a"] = Place(true)
        assertEquals(true, a["a"]!!.end)
        assertNull(places()["a"])
    }

    @Test fun aReplyThatStreamsIsNotKept() {
        val a = places()
        a["a"] = Place(false, "live", 5)
        assertEquals("live", a["a"]!!.id)
        assertNull(places()["a"])
    }

    @Test fun theSamePlaceOfTheOtherWindowIsNoNews() {
        val a = places()
        val app = Any()
        a["a"] = Place(false, "k", 5, by = app, key = "row")
        a["a"] = Place(false, "k", 5, by = Any())
        assertSame(app, a["a"]!!.by)
        assertEquals(1, writes)
    }

    @Test fun aBrokenEntryIsNoPlace() {
        for (s in listOf("", "x", "12", "12 ", "a b")) assertNull(s, ChatPlaces.parse(s))
        assertEquals(Place(false, "a b", 12), ChatPlaces.parse("12 a b"))
    }
}
