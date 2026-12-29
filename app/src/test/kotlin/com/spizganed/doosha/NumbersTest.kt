package com.spizganed.doosha

import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Test

class NumbersTest {
    companion object {
        @JvmStatic @BeforeClass fun units() = java.io.File("src/main/assets/doosha/units.txt").inputStream().use(Numbers::load)
    }

    @Test fun aTimeWithSecondsAndNoMinutes() {
        assertEquals("twelve o'clock and five seconds", Numbers.words("12:00:05"))
        assertEquals("three and five seconds p.m.", Numbers.words("3:00:05 pm"))
        assertEquals("twelve oh four and five seconds", Numbers.words("12:04:05"))
        assertEquals("twelve thirty and five seconds", Numbers.words("12:30:05"))
        assertEquals("twelve thirty and one second", Numbers.words("12:30:01"))
    }

    @Test fun oneCoinWithNoSmallCoin() {
        assertEquals("one koruna", Numbers.words("1.00 Kč"))
        assertEquals("one Hungarian forint", Numbers.words("1.00 HUF"))
        assertEquals("ten korunas", Numbers.words("10.00 Kč"))
        assertEquals("one point five korunas", Numbers.words("1.5 Kč"))
    }
}
