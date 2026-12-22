package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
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

class DraftTest {
    @Test fun aDraftReadsBackAsItWas() {
        val d = Draft("two\nlines \"quoted\"", listOf("/root/a b.png", "/root/c.txt"))
        assertEquals(d, Draft.from(d.json()))
        assertEquals(Draft(), Draft.from(Draft().json()))
    }
}
