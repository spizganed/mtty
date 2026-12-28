package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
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

    @Test fun arrowsFollowTheCursorKeyModeAndTheLatchedKeys() {
        assertEquals("\u001b[A", Combo.encode(t, "up"))
        assertEquals("\u001b[1;5D", Combo.encode(t, "left", com.spizganed.mtty.term.Keys.CTRL))
        t.feed("\u001b[?1h".toByteArray())
        assertEquals("\u001bOA", Combo.encode(t, "up"))
    }

    @Test fun aSavedRawArrowBecomesACombo() {
        assertEquals(KeyDef("↑", combo = "up"), KeyDef("↑", "\\e[A").arrowAsCombo())
        assertEquals(KeyDef("Esc", "\\e"), KeyDef("Esc", "\\e").arrowAsCombo())
    }

    @Test fun anOldSavedRowGetsTheSymbols() {
        assertEquals(listOf("Esc", "~", "/", "-", "_", "&&"), withSymbols(listOf(KeyDef("Esc", "\\e"), KeyDef("~", "~"))).map { it.label })
        assertEquals(DEFAULT_KEYS, withSymbols(DEFAULT_KEYS))
    }

    @Test fun theEditorOffersEveryDefaultKeyOnce() {
        val offered = KEY_GROUPS.flatMap { it.second }
        assertEquals(emptyList<KeyDef>(), DEFAULT_KEYS - offered.toSet())
        assertEquals(offered.distinct(), offered)
        assertEquals("\\", String(keyBytes(offered.first { it.label == "\\" }.send)))
    }

    @Test fun aKeyKnowsItsKindAndIfItRepeats() {
        fun kinds(vararg k: KeyDef) = k.map { it.kind() }
        assertEquals(List(4) { KeyKind.Control }, kinds(KeyDef("Esc", "\\e"), KeyDef("^C", "^C"), KeyDef("x", combo = "ctrl+shift+t"), KeyDef("Esc", combo = "esc")))
        assertEquals(List(3) { KeyKind.Plain }, kinds(KeyDef("^", "^"), KeyDef("Tab", "\\t"), KeyDef("up", "^Up and away")))
        assertEquals(listOf(KeyKind.Modifier, KeyKind.Navigation), kinds(KeyDef("Alt", latch = "alt"), KeyDef("↑", combo = "up")))
        assertEquals(listOf(true, true, false), listOf(KeyDef("⌫", combo = "backspace"), KeyDef("w", combo = "ctrl+left"), KeyDef("c", combo = "ctrl+c")).map { it.repeats() })
    }

    @Test fun aMovedKeyKeepsTheOthersInOrder() {
        val k = "abcd".map { KeyDef("$it", "$it") }
        assertEquals("bcda", k.moved(0, 9).joinToString("") { it.label })
        assertEquals("adbc", k.moved(3, 1).joinToString("") { it.label })
    }

    @Test fun labels() {
        assertEquals("^⇧T", Combo.shortLabel("ctrl+shift+t"))
        assertEquals("Ctrl+Shift+T", Combo.pretty("ctrl+shift+t"))
        assertEquals("^F5", Combo.shortLabel("ctrl+f5"))
    }
}
