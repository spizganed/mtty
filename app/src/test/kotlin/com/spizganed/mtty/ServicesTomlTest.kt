package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ServicesTomlTest {
    @Test fun singleQuotesAreAString() {
        val e = ServicesToml.parse("[service.a]\ncommand = 'node \"a\".mjs # not a comment' # site\nenv = { A = 'x, y', B = \"it's\" }\n").single()
        assertEquals("node \"a\".mjs # not a comment", e.command)
        assertEquals(mapOf("A" to "x, y", "B" to "it's"), e.env)
    }

    @Test fun replaceFileKeepsALinkAndLeavesNoTempFile() {
        val dir = java.nio.file.Files.createTempDirectory("svc").toFile()
        try {
            val real = java.io.File(dir, "real.toml").apply { writeText("old") }
            val link = java.io.File(dir, "services.toml")
            java.nio.file.Files.createSymbolicLink(link.toPath(), real.toPath())
            replaceFile(link, "new")
            assertEquals("new", real.readText())
            assertEquals(true, java.nio.file.Files.isSymbolicLink(link.toPath()))
            assertEquals(2, dir.list()!!.size)
        } finally {
            dir.deleteRecursively()
        }
    }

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

    @Test fun aChangeKeepsALineThatDoesNotParse() {
        val text = "[service.a]\ncommand = \"x\"\nport = 99999\nenv = { MY-KEY = \"1\", B = \"2\" }\nrestart = \"always\"\n"
        val e = ServicesToml.parse(text).single()
        assertEquals(text, ServicesToml.put(text, e))
        assertEquals(text.trimEnd() + "\nautostart = true\n", ServicesToml.put(text, e.copy(autostart = true)))
        assertEquals(mapOf("B" to "2"), ServicesToml.parse(ServicesToml.put(text, e.copy(env = mapOf("B" to "2")))).single().env)
    }

    @Test fun aNewIdIsAlwaysASectionName() {
        assertEquals("caf", slug("Café"))
        assertEquals("service", slug("Кафе"))
        assertEquals("my-web-server", slug(" My  web_server! "))
        val id = slug("a".repeat(60)) + "-2"
        assertEquals(id, ServicesToml.parse("[service.$id]\ncommand = \"x\"\n").single().id)
    }

    @Test fun quoteRoundTrips() {
        val raw = "a\\n\"q\"\\"
        val e = ServicesToml.parse("[service.a]\ncommand = ${ServicesToml.quote(raw)}\n").single()
        assertEquals(raw, e.command)
    }

    /** The example of `mtty-help services` has comments after its values. */
    @Test fun aCommentAfterAValueIsNoPartOfIt() {
        val s = ServicesToml.parse("[service.a] # mine\ncommand = \"echo '#1' \\\"#2\\\"\" # say\nport = 8080   # optional\nautostart = true # yes\nenv = { A = \"#x\" } # env").single()
        assertEquals("echo '#1' \"#2\"", s.command)
        assertEquals(8080, s.port)
        assertEquals(true, s.autostart)
        assertEquals(mapOf("A" to "#x"), s.env)
        assertEquals(null, s.error)
    }
}

class ServicesMemoryTest {
    /** A line of /proc/<pid>/stat with [ppid] as the 4th field and [rss] as the 24th. */
    private fun stat(pid: Int, ppid: Int, rss: Int) = "$pid (a ) b) S $ppid " + "0 ".repeat(19) + "$rss 0"

    @org.junit.Test fun countsTheTreeOfEachRoot() {
        val stats = mapOf(10 to stat(10, 1, 5), 11 to stat(11, 10, 7), 12 to stat(12, 11, 2), 20 to stat(20, 1, 100))
        org.junit.Assert.assertEquals(14L, com.spizganed.mtty.ui.settings.ServicesToml.treePages(listOf(10), stats))
    }

    @Test fun theServerFormGuessesTheKindThePortAndTheName() {
        fun kind(command: String, port: Int? = null) = svcKind(SvcEntry("a", "A", command, "/root", port, false, false, emptyMap()))
        assertEquals(SvcKind.Web, kind("node serve.mjs", 8080))
        assertEquals(SvcKind.Database, kind("redis-server --port 6379", 6379))
        assertEquals(SvcKind.Game, kind("java -jar minecraft.jar", 25565))
        assertEquals(SvcKind.Script, kind("python3 bot.py"))
        assertEquals(SvcKind.Other, kind("sshd -D", 2222))
        assertEquals(false, siteReach(siteCommand(8001, false), 8001))
        assertEquals(true, siteReach("python3 -m http.server 8080", 8080))
        assertEquals(null, siteReach("python3 -m http.server 8080", 9000))
        assertEquals(null, siteReach("python3 -m http.server 8080 --directory x", 8080))
        assertEquals(8002, freePort(setOf(8000)) { it != 8001 })
        assertEquals("blog", defaultServerName("/root/projects/blog/", ""))
        assertEquals("node", defaultServerName("/root", "/usr/bin/node a.js"))
    }
}
