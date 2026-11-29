package com.spizganed.mtty

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class HistorySectionTest {
    private val zone = ZoneId.of("Europe/Warsaw")
    private fun at(y: Int, m: Int, d: Int, h: Int = 12, min: Int = 0) = ZonedDateTime.of(y, m, d, h, min, 0, 0, zone).toInstant().toEpochMilli()
    private val now = at(2026, 11, 29, 9, 0)

    @Test fun sections() {
        assertEquals("Today", historySection(at(2026, 11, 29, 0, 5), now, zone))
        assertEquals("Yesterday", historySection(at(2026, 11, 28, 23, 59), now, zone))
        assertEquals("Previous 7 Days", historySection(at(2026, 11, 23), now, zone))
        assertEquals("Previous 30 Days", historySection(at(2026, 11, 1), now, zone))
        assertEquals("October 2026", historySection(at(2026, 10, 15), now, zone))
    }

    @Test fun times() {
        assertEquals("08:30", historyTime(at(2026, 11, 29, 8, 30), now, zone))
        assertEquals("21:10", historyTime(at(2026, 11, 28, 21, 10), now, zone))
        assertEquals("Fri", historyTime(at(2026, 11, 27), now, zone))
        assertEquals("1 Nov", historyTime(at(2026, 11, 1), now, zone))
        assertEquals("3 Dec 2025", historyTime(at(2025, 12, 3), now, zone))
    }

    @Test fun pickedFolderStaysAsChip() {
        val list = (1..14).map { HistoryEntry("$it", "claude", "/p/$it", "t", it.toLong()) }
        val chips = historyFolders(list, "/p/1")
        assertEquals("/p/14", chips.first())
        assertEquals("/p/1", chips.last())
        assertEquals(HISTORY_FOLDERS + 1, chips.size)
    }
}
