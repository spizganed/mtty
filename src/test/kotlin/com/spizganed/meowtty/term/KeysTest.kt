package com.spizganed.meowtty.term

import com.spizganed.meowtty.term.Keys.ALT
import com.spizganed.meowtty.term.Keys.Button
import com.spizganed.meowtty.term.Keys.CTRL
import com.spizganed.meowtty.term.Keys.MouseAction
import com.spizganed.meowtty.term.Keys.SHIFT
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class KeysTest {
    private val written = StringBuilder()
    private lateinit var t: GhosttyTerminal

    @Before fun core() {
        assumeTrue("libmeowtty-vt-host.so is missing", GhosttyTerminal.available)
        t = GhosttyTerminal(80, 24, 10, object : TerminalHost {
            override fun write(text: String) { written.append(text) }
        })
    }

    private fun put(s: String) = t.feed(s.toByteArray())

    @Test fun cursorKeys() {
        assertEquals("\u001b[A", Keys.key(t, Key.UP))
        assertEquals("\u001b[1;5D", Keys.key(t, Key.LEFT, CTRL))
        put("\u001b[?1h")
        assertEquals("\u001bOA", Keys.key(t, Key.UP))
        assertEquals("\u001b[1;2A", Keys.key(t, Key.UP, SHIFT))
    }

    @Test fun editingAndFunctionKeys() {
        assertEquals("\u001b[3~", Keys.key(t, Key.DELETE))
        assertEquals("\u001b[5;3~", Keys.key(t, Key.PAGE_UP, ALT))
        assertEquals("\u001bOP", Keys.key(t, Key.F1))
        assertEquals("\u001b[1;5R", Keys.key(t, Key.F3, CTRL))
        assertEquals("\u001b[24~", Keys.key(t, Key.F12))
    }

    @Test fun enterTabBackspace() {
        assertEquals("\r", Keys.key(t, Key.ENTER))
        assertEquals("\u001b\r", Keys.key(t, Key.ENTER, ALT))
        assertEquals("\u001b[Z", Keys.key(t, Key.TAB, SHIFT))
        assertEquals("\u007f", Keys.key(t, Key.BACKSPACE))
        assertEquals("\b", Keys.key(t, Key.BACKSPACE, CTRL))
        put("\u001b[20h")
        assertEquals("\r\n", Keys.key(t, Key.ENTER))
    }

    @Test fun keypad() {
        assertEquals("5", Keys.key(t, Key.KP_5))
        put("\u001b=")
        assertEquals("\u001bOu", Keys.key(t, Key.KP_5))
        assertEquals("\u001bOM", Keys.key(t, Key.KP_ENTER))
    }

    @Test fun releaseSendsNothingInLegacyMode() = assertEquals(null, Keys.key(t, Key.UP, 0, KeyAction.RELEASE))

    @Test fun textWithCtrlAndAlt() {
        assertEquals("a", Keys.text(t, 'a'.code))
        assertEquals("\u0003", Keys.text(t, 'c'.code, CTRL))
        assertEquals("\u0003", Keys.text(t, 'C'.code, CTRL))
        assertEquals("\u0000", Keys.text(t, ' '.code, CTRL))
        assertEquals("\u001b", Keys.text(t, '['.code, CTRL))
        assertEquals("\u001bx", Keys.text(t, 'x'.code, ALT))
        assertEquals("\u001b\u0001", Keys.text(t, 'a'.code, CTRL or ALT))
        assertEquals("日", Keys.text(t, '日'.code))
    }

    @Test fun kittyFlagStack() {
        put("\u001b[>1u\u001b[?u")
        assertEquals("\u001b[?1u", written.toString())
        put("\u001b[>31u")
        assertEquals(Keys.KITTY_SUPPORTED, t.keyboardFlags) // Only the flags we do.
        put("\u001b[<u")
        assertEquals(1, t.keyboardFlags)
        put("\u001b[=8;2u")
        assertEquals(9, t.keyboardFlags)
        put("\u001b[<5u")
        assertEquals(0, t.keyboardFlags)
    }

    @Test fun kittyStackIsPerScreen() {
        put("\u001b[>1u\u001b[?1049h")
        assertEquals(0, t.keyboardFlags)
        put("\u001b[?1049l")
        assertEquals(1, t.keyboardFlags)
    }

    @Test fun kittyDisambiguate() {
        put("\u001b[>1u")
        assertEquals("\u001b[27u", Keys.key(t, Key.ESCAPE))
        assertEquals("a", Keys.text(t, 'a'.code))
        assertEquals("A", Keys.text(t, 'A'.code))
        assertEquals("\u001b[99;5u", Keys.text(t, 'c'.code, CTRL))
        assertEquals("\u001b[105;3u", Keys.text(t, 'i'.code, ALT))
        assertEquals("\r", Keys.key(t, Key.ENTER))
        assertEquals("\u001b[13;5u", Keys.key(t, Key.ENTER, CTRL))
        assertEquals("\u001b[A", Keys.key(t, Key.UP))
        assertEquals("\u001b[1;5A", Keys.key(t, Key.UP, CTRL))
        assertEquals("\u001b[13~", Keys.key(t, Key.F3))
        assertEquals("\u001b[57404u", Keys.key(t, Key.KP_5))
    }

    @Test fun kittyEventTypes() {
        put("\u001b[>3u")
        assertEquals("\u001b[1;1:3A", Keys.key(t, Key.UP, 0, KeyAction.RELEASE))
        assertEquals("\u001b[1;1:2A", Keys.key(t, Key.UP, 0, KeyAction.REPEAT))
        assertEquals("\u001b[99;5:3u", Keys.text(t, 'c'.code, CTRL, KeyAction.RELEASE))
        assertEquals(null, Keys.text(t, 'c'.code, 0, KeyAction.RELEASE)) // Plain text: no release.
    }

    @Test fun kittyAllKeysAsEscapes() {
        put("\u001b[>8u")
        assertEquals("\u001b[97u", Keys.text(t, 'a'.code))
        assertEquals("\u001b[97;2u", Keys.text(t, 'A'.code))
        assertEquals("\u001b[13u", Keys.key(t, Key.ENTER))
        assertEquals("\u001b[127u", Keys.key(t, Key.BACKSPACE))
    }

    @Test fun mouseNeedsAMode() = assertEquals(null, Keys.mouse(t, Button.LEFT, MouseAction.PRESS, 0, 0))

    @Test fun mouseX10() {
        put("\u001b[?1000h")
        assertEquals("\u001b[M !!", Keys.mouse(t, Button.LEFT, MouseAction.PRESS, 0, 0))
        assertEquals("\u001b[M#!!", Keys.mouse(t, Button.LEFT, MouseAction.RELEASE, 0, 0))
        assertEquals(null, Keys.mouse(t, Button.LEFT, MouseAction.MOTION, 1, 0))
        assertEquals(null, Keys.mouse(t, Button.LEFT, MouseAction.PRESS, 100, 0))
    }

    @Test fun mouseSgr() {
        put("\u001b[?1002h\u001b[?1006h")
        assertEquals("\u001b[<0;3;2M", Keys.mouse(t, Button.LEFT, MouseAction.PRESS, 2, 1))
        assertEquals("\u001b[<0;3;2m", Keys.mouse(t, Button.LEFT, MouseAction.RELEASE, 2, 1))
        assertEquals("\u001b[<32;4;2M", Keys.mouse(t, Button.LEFT, MouseAction.MOTION, 3, 1))
        assertEquals(null, Keys.mouse(t, null, MouseAction.MOTION, 3, 1))
        assertEquals("\u001b[<64;1;1M", Keys.mouse(t, Button.WHEEL_UP, MouseAction.PRESS, 0, 0))
        assertEquals("\u001b[<16;1;1M", Keys.mouse(t, Button.LEFT, MouseAction.PRESS, 0, 0, CTRL))
        assertEquals("\u001b[<2;300;1M", Keys.mouse(t, Button.RIGHT, MouseAction.PRESS, 299, 0))
    }

    @Test fun mouseAnyMotion() {
        put("\u001b[?1003h\u001b[?1006h")
        assertEquals("\u001b[<35;1;1M", Keys.mouse(t, null, MouseAction.MOTION, 0, 0))
    }

    @Test fun focus() {
        assertEquals(null, Keys.focus(t, true))
        put("\u001b[?1004h")
        assertEquals("\u001b[I", Keys.focus(t, true))
        assertEquals("\u001b[O", Keys.focus(t, false))
    }
}
