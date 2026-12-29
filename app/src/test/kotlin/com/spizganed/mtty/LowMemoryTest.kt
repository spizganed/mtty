package com.spizganed.mtty

import com.spizganed.mtty.platform.LowMemory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LowMemoryTest {
    @Test fun lowIsUnder8PercentOrWhatAndroidSays() {
        assertFalse(LowMemory.isLow(0, 0, android = false))
        assertTrue(LowMemory.isLow(500, 1000, android = true))
        assertTrue(LowMemory.isLow(79, 1000, android = false))
        assertFalse(LowMemory.isLow(80, 1000, android = false))
    }
}
