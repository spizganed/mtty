package com.spizganed.meowtty

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashesTest {
    @Test fun reportHasTheCauseAfterTheHeader() {
        val r = Crashes.report("main", IllegalStateException("boom"), "com.x", "1.0 debug", "16 (SDK 36)", 0)
        assertTrue(r.startsWith("MeowTTY crash report\n"))
        assertTrue(r.contains("Thread: main\n"))
        // The dialog takes the first line after the blank line as the cause.
        assertEquals("java.lang.IllegalStateException: boom", r.substringAfter("\n\n").lineSequence().first())
    }

    @Test fun reportIsCut() {
        val e = RuntimeException("x".repeat(100_000))
        assertTrue(Crashes.report("t", e, "a", "v", "o", 0).length <= 48_000)
    }
}
