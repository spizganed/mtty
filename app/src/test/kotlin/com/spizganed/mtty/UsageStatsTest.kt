package com.spizganed.mtty

import com.spizganed.mtty.ui.kit.dollars
import com.spizganed.mtty.ui.kit.streak
import org.junit.Assert.assertEquals
import org.junit.Test

class UsageStatsTest {
    @Test fun words() {
        assertEquals(listOf("$0.00", "<$0.01", "$4.20", "$1,240"), listOf(0.0, 0.004, 4.2, 1240.4).map(::dollars))
        assertEquals(listOf(2, 2, 0, 3), listOf(listOf(1, 0, 3, 2), listOf(0, 3, 2, 0), listOf(4, 0, 0), listOf(1, 1, 1)).map(::streak))
    }
}
