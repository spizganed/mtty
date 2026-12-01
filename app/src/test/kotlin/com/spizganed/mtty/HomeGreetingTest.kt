package com.spizganed.mtty

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeGreetingTest {
    @Test fun eachPartOfTheDayHasItsGreeting() {
        assertEquals("Hello, night owl", homeGreeting(3))
        assertEquals("Good morning", homeGreeting(5))
        assertEquals("Good morning", homeGreeting(11))
        assertEquals("Good afternoon", homeGreeting(12))
        assertEquals("Good evening", homeGreeting(22))
        assertEquals("Hello, night owl", homeGreeting(23))
    }
}
