package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LogGrowthTest {
    @Test fun onlyNewLinesAreFed() {
        assertEquals(listOf("c"), grownBy(listOf("a", "b"), listOf("a", "b", "c")))
        assertEquals(listOf("d"), grownBy(listOf("a", "b", "c"), listOf("b", "c", "d"))) // the oldest line left
        assertEquals(emptyList<String>(), grownBy(listOf("a"), listOf("a")))
    }

    @Test fun anotherTextStartsAgain() {
        assertNull(grownBy(emptyList(), listOf("a")))
        assertNull(grownBy(listOf("a", "50 %"), listOf("a", "60 %")))
    }
}
