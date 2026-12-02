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

import com.spizganed.mtty.term.GhosttyTerminal
import com.spizganed.mtty.term.TerminalHost
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class ComboTest {
    private lateinit var t: GhosttyTerminal

    @Before fun core() {
        assumeTrue("libmtty-vt-host.so is missing", GhosttyTerminal.available)
        t = GhosttyTerminal(80, 24, 10, object : TerminalHost { override fun write(text: String) {} })
    }

    @Test fun controlAndAlt() {
        assertEquals("\u001a", Combo.encode(t, "ctrl+z"))
        assertEquals("\u001bw", Combo.encode(t, "alt+w"))
        assertEquals("\u001b\u0003", Combo.encode(t, "ctrl+alt+c"))
    }

    @Test fun shiftMakesTheShiftedCharacter() {
        assertEquals("T", Combo.encode(t, "shift+t"))
        assertEquals("!", Combo.encode(t, "shift+1"))
        assertEquals("|", Combo.encode(t, "shift+\\"))
        assertEquals("\u0014", Combo.encode(t, "ctrl+shift+t"))
    }

    @Test fun namedKeys() {
        assertEquals("\u001b[Z", Combo.encode(t, "shift+tab"))
        assertEquals("\u001b[15;5~", Combo.encode(t, "ctrl+f5"))
        assertEquals(" ", Combo.encode(t, "space"))
    }

    @Test fun labels() {
        assertEquals("^⇧T", Combo.shortLabel("ctrl+shift+t"))
        assertEquals("Ctrl+Shift+T", Combo.pretty("ctrl+shift+t"))
        assertEquals("^F5", Combo.shortLabel("ctrl+f5"))
    }
}
