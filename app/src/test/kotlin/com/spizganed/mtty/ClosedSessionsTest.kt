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

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClosedSessionsTest {
    @Test fun aClosedSessionStaysClosedWhileTheListLeavesItOut() {
        val c = ClosedSessions()
        c.add("a")
        c.listed(listOf("b"))
        assertTrue("a" in c)
    }

    @Test fun aListThatNamesItAgainDropsIt() {
        // A new session with the same name, or a close that failed: its screen must wait for the list again.
        val c = ClosedSessions()
        c.add("a")
        c.listed(listOf("a", "b"))
        assertFalse("a" in c)
    }

    @Test fun aSessionThatTheAppDidNotCloseIsNotClosed() {
        assertFalse("x" in ClosedSessions())
    }
}
