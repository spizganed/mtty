package com.spizganed.mtty
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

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
