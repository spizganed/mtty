package com.spizganed.mtty

import com.spizganed.mtty.ui.kit.effortChoice
import com.spizganed.mtty.ui.settings.dateText
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class ChoiceTextTest {
    @Test fun effortChoicesHaveCapitals() =
        assertEquals(listOf("Default", "Low", "Medium", "High", "XHigh", "Max"), listOf("default", "low", "medium", "high", "xhigh", "max").map(::effortChoice))

    @Test fun dateHasTheYearOnlyWhenItIsAnother() {
        val today = LocalDate.of(2026, 12, 30)
        assertEquals("Wed 30 Dec", dateText(today, today))
        assertEquals("Fri 1 Jan 2027", dateText(LocalDate.of(2027, 1, 1), today))
    }
}
