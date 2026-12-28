package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*

import org.junit.Assert.assertEquals
import org.junit.Test

/** A menu lines up with its button and with the margin of the page. The window is 400 x 800, the menu 200 x 300. */
class MenuPlaceTest {
    private fun at(left: Int, top: Int, right: Int, bottom: Int, end: Boolean = false) = menuPlace(left, top, right, bottom, 400, 800, 200, 300, 16, 4, end)

    @Test fun theMoreButtonOfABarOpensAtTheMargin() = assertEquals(MenuPlace(184, 58, 178f / 200, 0f), at(340, 10, 384, 54))
    @Test fun aButtonAtTheScreenEdgeKeepsTheMargin() = assertEquals(184, at(356, 10, 400, 54).x)
    @Test fun aButtonAtTheStartLinesUpWithTheMenu() = assertEquals(MenuPlace(30, 58, 22f / 200, 0f), at(30, 10, 74, 54))
    @Test fun aRowOpensAtItsStart() = assertEquals(MenuPlace(16, 154, 0f, 0f), at(16, 100, 384, 150))
    @Test fun aValueRowOpensAtItsEnd() = assertEquals(MenuPlace(184, 154, 1f, 0f), at(16, 100, 384, 150, end = true))
    @Test fun withNoRoomBelowItOpensOver() = assertEquals(MenuPlace(30, 396, 22f / 200, 1f), at(30, 700, 74, 744))
}
