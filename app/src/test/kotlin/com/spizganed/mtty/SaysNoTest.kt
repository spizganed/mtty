package com.spizganed.mtty

import com.spizganed.mtty.ui.kit.saysNo
import org.junit.Assert.assertEquals
import org.junit.Test

class SaysNoTest {
    @Test fun redWords() {
        val red = listOf("Cancel", "Stop", "Stop All", "Skip", "No", "No, keep planning", "Discard", "Abort", "Deny")
        val plain = listOf("Close", "Not Now", "No Limits", "Node", "Notes", "Done", "Allow once", "Stopwatch")
        assertEquals(red, (red + plain).filter(::saysNo))
    }
}
