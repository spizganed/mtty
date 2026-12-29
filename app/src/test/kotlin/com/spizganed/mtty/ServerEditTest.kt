package com.spizganed.mtty

import com.spizganed.mtty.ui.settings.ServicesToml
import com.spizganed.mtty.ui.settings.SvcEntry
import com.spizganed.mtty.ui.settings.editServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** The form of a server from mtty Remote: the app checks each field, and only what changed goes into the file. */
class ServerEditTest {
    private val site = SvcEntry("blog", "Blog", "python3 -m http.server 8001", "/root/blog", 8001, false, true, emptyMap())
    private val bot = SvcEntry("bot", "Bot", "python3 bot.py", "/root", null, true, false, mapOf("A" to "1"))
    private fun edit(old: SvcEntry?, vararg fields: Pair<String, Any>) =
        editServer(old, JSONObject(fields.toMap()), setOf("blog", "bot", "tailscale"), mapOf(8001 to "Blog")) { it in setOf("/root", "/root/blog", "/root/new") }
    private fun errors(old: SvcEntry?, vararg fields: Pair<String, Any>) = edit(old, *fields).second

    @Test fun aNewWebsiteGetsItsCommandNameAndId() {
        val (s, wrong) = edit(null, "website" to true, "port" to "8002", "cwd" to "/root//blog/", "label" to "", "restart" to true, "command" to "rm -rf /")
        assertEquals(emptyMap<String, String>(), wrong)
        assertEquals(SvcEntry("blog-2", "blog", "python3 -m http.server 8002 --bind 127.0.0.1", "/root/blog", 8002, false, true, emptyMap()), s)
        assertEquals("tailscale-2", edit(null, "command" to "x", "label" to "Tailscale").first.id)
    }

    @Test fun eachWrongFieldHasItsError() {
        assertEquals(mapOf("command" to "Enter a command."), errors(null, "command" to "  "))
        assertEquals(mapOf("port" to "Enter a port.", "cwd" to "Pick the folder of the website."), errors(null, "website" to true, "cwd" to "/root/."))
        assertEquals(setOf("port", "cwd"), errors(null, "website" to true).keys)
        for (p in listOf("80", "65536", "x", "-1", "99999999999")) assertEquals(p, mapOf("port" to "Port must be 1024–65535."), errors(bot, "port" to p))
        assertEquals(mapOf("port" to "Used by Blog."), errors(bot, "port" to "8001"))
        for (dir in listOf("root", "/root/../etc", "/no", "~")) assertEquals(dir, mapOf("cwd" to "Cannot open this folder."), errors(bot, "cwd" to dir))
        assertEquals(mapOf("env" to "Not NAME=value: A;B=1"), errors(bot, "env" to "OK=1\nA;B=1"))
        assertEquals(setOf("command", "label", "env", "autostart"), errors(bot, "command" to "a\u0000b", "label" to 5, "env" to JSONObject.NULL, "autostart" to "yes").keys)
        assertEquals(setOf("command"), errors(bot, "command" to "x".repeat(30_000)).keys)
    }

    @Test fun anEditChangesOnlyItsFields() {
        val text = "# mine\n[service.bot]\nlabel = \"Bot\" # name\ncommand = \"python3 bot.py\"\nport = 80\nenv = { A-B = \"1\" }\nown = 1\n\n[service.blog]\ncommand = \"x\"\n"
        val old = ServicesToml.parse(text).first()
        val (on, wrong) = editServer(old, JSONObject().put("autostart", true), emptySet(), emptyMap()) { false }
        assertEquals(emptyMap<String, String>(), wrong)
        assertEquals(text.replace("own = 1\n", "own = 1\nautostart = true\n"), ServicesToml.put(text, on))
        assertEquals(old.copy(label = "bot", env = mapOf("B" to "2=3")), editServer(old, JSONObject().put("label", "").put("env", "B=2=3"), emptySet(), emptyMap()) { false }.first)
    }

    @Test fun theCommandOfAWebsiteStaysUntilItsPortOrReachChanges() {
        assertEquals(site.command, edit(site, "website" to true, "label" to "B").first.command)
        assertEquals("python3 -m http.server 8001 --bind 127.0.0.1", edit(site, "website" to true, "reach" to false).first.command)
        assertEquals("python3 -m http.server 8003 --bind 0.0.0.0", edit(site, "website" to true, "port" to "8003").first.command)
        assertEquals("node a.js", edit(site, "website" to false, "command" to "node a.js").first.command)
    }

    /** A line end in a value must not start a section of its own. */
    @Test fun aValueStaysOnItsLine() {
        for (end in listOf("\n", "\r", "\r\n")) {
            val s = edit(bot, "command" to "a$end[service.evil]${end}command = \"x\"", "label" to "a$end[service.evil]").first
            assertEquals(s, ServicesToml.parse(ServicesToml.add("", s)).single())
        }
    }
}
