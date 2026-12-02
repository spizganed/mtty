package com.spizganed.mtty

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

    /** User bug (2026-11-26): a bubble asked for the git status before its link was up; the Changes button came late. */
    @Test fun keepsOneGitStatusForEachFolder() {
        val p = PendingRequests()
        p.keep("git-status", "/a", "a1")
        p.keep("git-status", "/b", "b")
        p.keep("git-status", "/a", "a2")
        assertEquals(listOf("b", "a2"), p.drain())
    }

    /** The polls of the usage and schedules pages wait for the link, so "No link" shows only for an action of the user. */
    @Test fun keepsThePollsAndNotTheActions() {
        val p = PendingRequests()
        for (t in listOf("usage-all", "usage-refresh", "usage-history", "schedules")) assertTrue(t, p.keep(t, null, t))
        for (t in listOf("send", "model", "mode", "effort", "account")) assertFalse(t, p.keep(t, null, t))
    }
}
