package com.spizganed.meowtty

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingRequestsTest {
    @Test fun keepsOnlyRequestsForState() {
        val p = PendingRequests()
        assertTrue(p.keep("commands", null, "c"))
        assertFalse(p.keep("send", null, "s"))
        assertFalse(p.keep("kill", null, "k"))
        assertEquals(listOf("c"), p.drain())
    }

    @Test fun keepsTheLastOfEachKindAndOneModelsForEachHarness() {
        val p = PendingRequests()
        p.keep("follow", null, "f1")
        p.keep("models", "claude", "mc")
        p.keep("models", "codex", "mx")
        p.keep("follow", null, "f2")
        assertEquals(listOf("mc", "mx", "f2"), p.drain())
        assertEquals(emptyList<String>(), p.drain())
    }
}
