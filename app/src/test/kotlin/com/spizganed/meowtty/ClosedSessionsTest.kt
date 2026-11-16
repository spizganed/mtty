package com.spizganed.meowtty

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
