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
import org.junit.Assert.assertNull
import org.junit.Test

/** The background shells sheet: the folder of a leading `cd` and the output file of the Claude Code note. */
class ShellPartsTest {
    @Test fun aLeadingCdBecomesTheFolder() {
        assertEquals("/root/projects/QuickBuds" to "gh run watch 1 --exit-status", shellParts("cd /root/projects/QuickBuds; gh run watch 1 --exit-status"))
        assertEquals("/a b" to "make", shellParts("cd \"/a b\" && make"))
        assertEquals(null to "npm test", shellParts("  npm test "))
    }

    @Test fun theOutputFileComesFromTheNote() {
        val note = "Command running in background with ID: bk1. Output is being written to: /tmp/claude-0/x/tasks/bk1.output. You will be notified when it completes."
        assertEquals("/tmp/claude-0/x/tasks/bk1.output", shellOutputFile(note))
        assertNull(shellOutputFile("build ok"))
        assertNull(shellOutputFile(null))
    }
}
