package com.spizganed.mtty

import com.spizganed.mtty.ui.settings.shortAddress
import org.junit.Assert.assertEquals
import org.junit.Test

class ShortAddressTest {
    @Test fun theNameWithASlash() {
        assertEquals("mtty/", shortAddress("http://mtty.tail1.ts.net"))
        assertEquals(null, shortAddress(null))
    }
}
