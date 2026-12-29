package com.spizganed.mtty

import com.spizganed.mtty.ui.desktop.cursorPixels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CursorPixelsTest {
    @Test fun aWrongSizeIsAnError() {
        assertEquals(64 * 48, cursorPixels(64, 48))
        assertEquals(0, cursorPixels(0, 0))
        // 65535 x 65535 x 4 is a negative Int, 32768 x 32768 x 4 is 0.
        for ((w, h) in listOf(65535 to 65535, 32768 to 32768, 1 to 65535)) assertThrows(java.io.IOException::class.java) { cursorPixels(w, h) }
    }
}
