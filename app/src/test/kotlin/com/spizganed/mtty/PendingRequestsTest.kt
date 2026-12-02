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

    /** The polls of the usage and schedules pages wait for the link, so "No link" shows only for an action of the user. */
    @Test fun keepsThePollsAndNotTheActions() {
        val p = PendingRequests()
        for (t in listOf("usage-all", "usage-refresh", "usage-history", "schedules")) assertTrue(t, p.keep(t, null, t))
        for (t in listOf("send", "model", "mode", "effort", "account")) assertFalse(t, p.keep(t, null, t))
    }
}
