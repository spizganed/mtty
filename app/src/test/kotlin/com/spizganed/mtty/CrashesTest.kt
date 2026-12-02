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
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashesTest {
    @Test fun reportHasTheCauseAfterTheHeader() {
        val r = Crashes.report("main", IllegalStateException("boom"), "com.x", "1.0 debug", "16 (SDK 36)", 0)
        assertTrue(r.startsWith("mtty crash report\n"))
        assertTrue(r.contains("Thread: main\n"))
        // The dialog takes the first line after the blank line as the cause.
        assertEquals("java.lang.IllegalStateException: boom", r.substringAfter("\n\n").lineSequence().first())
    }

    @Test fun reportIsCut() {
        val e = RuntimeException("x".repeat(100_000))
        assertTrue(Crashes.report("t", e, "a", "v", "o", 0).length <= 48_000)
    }
}
