package com.spizganed.mtty
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.ui.kit.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavLayoutTest {
    private fun old(tiles: String?, desktop: Boolean = false, bar: Boolean = false) = NavLayout.of(null, null, null, tiles, desktop, bar)

    @Test fun aFreshInstallHasTheThreeToolsAndSettings() {
        val now = old(null)
        assertEquals(listOf(listOf("terminal", "usage", "servers", "settings")), now.sets)
        assertEquals(listOf(listOf("terminal", "usage", "servers", "settings")), now.shownRows)
        assertFalse(now.second)
    }

    @Test fun theOldPinsCarryOver() {
        // The bar had the first four in the order of the tools, not in the order of the pins.
        assertEquals(listOf(listOf("terminal", "usage", "scheduled", "desktop", "settings")), old("tunnel,desktop,usage,terminal,scheduled").sets)
        assertEquals(listOf("terminal", "usage", "servers", "desktop", "settings"), old(null, desktop = true).rows[0])
        // Every tool was pinned: none is lost, the menu has two rows.
        val all = old(TOOL_IDS.joinToString(","))
        assertTrue(all.second)
        assertEquals(TOOL_IDS, all.rows.flatten())
        // With the bar on, the menu had the other tools.
        assertEquals(listOf("scheduled", "desktop", "pc", "tunnel"), old(null, bar = true).rows[0])
        assertEquals(listOf("settings"), old("").sets[0])
    }

    @Test fun setsAndRowsReadBackAsSaved() {
        val sets = listOf(listOf("tunnel", "usage"), emptyList(), listOf("pc"))
        val now = NavLayout.of(sets.navText(), listOf(listOf("pc"), listOf("usage")).navText(), true, "terminal", true, true)
        assertEquals(sets, now.sets)
        assertEquals(listOf(listOf("pc"), listOf("usage")), now.shownRows)
        // A tool that is gone, one twice, and more than fit.
        assertEquals(listOf(listOf("usage", "pc")), NavLayout.of("usage,gone,usage,pc", null, null, null, false, true).sets)
        assertEquals(SET_MAX, NavLayout.of(TOOL_IDS.joinToString(","), null, null, null, false, true).sets[0].size)
    }

    @Test fun aPinTakesTheFirstRowWithRoom() {
        val full = TOOL_IDS.take(ROW_MAX)
        assertEquals(listOf(full, listOf("settings")), listOf(full, emptyList()).pinned("settings", true))
        assertEquals(listOf(full, emptyList()), listOf(full, emptyList<String>()).pinned("usage", true))
        assertEquals(listOf(listOf("pc"), emptyList()), listOf(listOf("usage", "pc"), emptyList()).pinned("usage", false))
        assertEquals(listOf("b", "c", "a"), listOf("a", "b", "c").moved(0, 2))
    }

    @Test fun theNeighbourIsTheNextInTheSet() {
        val pages = barPages(listOf("usage", "terminal"))
        assertEquals("usage", pageBeside(pages, PAGE_CHAT, 1))
        assertNull(pageBeside(pages, PAGE_CHAT, -1))
        assertNull(pageBeside(pages, "terminal", 1))
        // A page of no set stands after the last one.
        assertEquals("terminal", pageBeside(pages, "tunnel", -1))
        assertNull(pageBeside(pages, "tunnel", 1))
        assertEquals(-1, sideOf(pages, "terminal", PAGE_CHAT))
        assertEquals(1, sideOf(pages, "usage", "tunnel"))
    }

    @Test fun theMarkMovesWithThePages() {
        val ids = listOf("chat", "usage", "servers")
        assertEquals(1f to 1f, barMark(ids, "usage", null, 0f))
        assertEquals(1f to 1f, barMark(ids, "chat", "servers", 0.5f))
        assertEquals(1f to 0.75f, barMark(ids, "usage", "tunnel", 0.25f))
        assertEquals(0f, barMark(ids, "tunnel", null, 0f).second)
    }

    @Test fun theFingerMovesThePagesAndTheyRestOnOne() {
        val slide = PageSlide(kotlinx.coroutines.CoroutineScope(kotlin.coroutines.EmptyCoroutineContext), "usage")
        slide.pages = listOf("chat", "usage", "servers")
        slide.drag(-0.25f)
        assertEquals("servers", slide.to)
        assertEquals(0.75f, slide.place("servers"))
        assertEquals(-0.25f, slide.place("usage"))
        assertEquals("usage", slide.rest(0f))
        assertEquals("servers", slide.rest(-3f))
        // Back over the start: the page on the other side comes.
        slide.drag(0.875f)
        assertEquals("chat", slide.to)
        assertEquals(0.625f, slide.at)
        assertEquals("chat", slide.rest(0f))
        assertEquals("usage", slide.rest(-3f))
        // At the end of the set nothing moves.
        val end = PageSlide(kotlinx.coroutines.CoroutineScope(kotlin.coroutines.EmptyCoroutineContext), "servers")
        end.pages = slide.pages
        end.drag(-0.5f)
        assertNull(end.to)
        assertEquals(0f, end.at)
    }

    @Test fun theChatPageKeepsItsChatUnderAnotherPage() {
        val nav = UiNav(0, null)
        nav.newChat = false; nav.chat = "a"
        nav.closed("other") // ends the step
        nav.chat = null; nav.newChat = false; nav.tab = uiTabIndex("usage")
        assertTrue(nav.place.page)
        assertEquals("a", nav.chatPage)
        nav.closed("a")
        assertNull(nav.chatPage)
    }

    @Test fun theTerminalPageKeepsItsTerminal() {
        fun s(name: String, window: String, headless: Boolean) = Session(name, "/root", window, "", false, mode = null, prompt = null, login = null, headless = headless)
        val open = listOf(s("one", "shell", false), s("chat", "claude", true), s("two", "shell", false))
        assertEquals("one", frontTerminal(open, "chat", "one"))
        assertEquals("one", frontTerminal(open, "one", "two"))
        assertEquals("two", frontTerminal(open, "chat", "gone"))
        assertNull(frontTerminal(open.take(2).drop(1), "chat", "one"))
    }
}
