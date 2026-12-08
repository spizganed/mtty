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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ServicesTomlTest {
    @Test fun portOutOfRangeIsAnError() {
        val e = ServicesToml.parse("[service.a]\ncommand = \"x\"\nport = 70000\n").single()
        assertNotNull(e.error)
        assertNull(e.port)
    }

    @Test fun envNameMustBeAVariableName() {
        val bad = ServicesToml.parse("[service.a]\ncommand = \"x\"\nenv = { \"A;B\" = \"1\" }\n").single()
        assertNotNull(bad.error)
        val good = ServicesToml.parse("[service.a]\ncommand = \"x\"\nenv = { A_1 = \"1\" }\n").single()
        assertNull(good.error)
        assertEquals(mapOf("A_1" to "1"), good.env)
    }

    @Test fun escapesAreReadOnce() {
        val e = ServicesToml.parse("[service.a]\ncommand = \"a\\\\n b\\\\\"\n").single()
        assertEquals("a\\n b\\", e.command)
        assertNull(e.error)
    }

    @Test fun envValueEndingInBackslashKeepsNextKey() {
        val e = ServicesToml.parse("[service.a]\ncommand = \"x\"\nenv = { A = \"foo\\\\\", B = \"bar\" }\n").single()
        assertNull(e.error)
        assertEquals(mapOf("A" to "foo\\", "B" to "bar"), e.env)
    }

    @Test fun restartAcceptsTrueAlwaysAndOnFailure() {
        for (v in listOf("true", "\"true\"", "\"always\"", "\"on-failure\"", "\"On-Failure\"")) {
            assertEquals(v, true, ServicesToml.parse("[service.a]\ncommand = \"x\"\nrestart = $v\n").single().restart)
        }
        assertEquals(false, ServicesToml.parse("[service.a]\ncommand = \"x\"\nrestart = \"no\"\n").single().restart)
    }

    @Test fun quoteRoundTrips() {
        val raw = "a\\n\"q\"\\"
        val e = ServicesToml.parse("[service.a]\ncommand = ${ServicesToml.quote(raw)}\n").single()
        assertEquals(raw, e.command)
    }
}
