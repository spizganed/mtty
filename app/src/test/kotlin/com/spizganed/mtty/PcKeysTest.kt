package com.spizganed.mtty

import com.spizganed.mtty.keys.KeyDesk
import com.spizganed.mtty.keys.KeyDraft
import com.spizganed.mtty.keys.KeyField
import com.spizganed.mtty.keys.KeyFiles
import com.spizganed.mtty.keys.KeyVault
import com.spizganed.mtty.keys.PcKeys
import com.spizganed.mtty.keys.Sealer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** What the page of a PC gets from the vault, and what waits for the screen lock of the phone. */
class PcKeysTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    @After fun end() = scope.cancel()

    private val secret = "kkkkkkkk5678"
    private val plain = object : Sealer { override fun seal(plain: ByteArray) = plain; override fun open(sealed: ByteArray) = sealed }
    private val vault by lazy { KeyVault(File(tmp.root, "keys.json"), plain) }
    private val toAgents = ArrayList<JSONObject>()
    private val desk by lazy { KeyDesk(vault, KeyFiles { tmp.root }, { tmp.root }, scope, Dispatchers.Unconfined) { toAgents += it } }
    private val answers = ArrayList<JSONObject>()
    private val pc by lazy { PcKeys(desk, scope, Dispatchers.Unconfined) { answers += it } }
    private var req = 0

    /** The last answer to a request of the page. */
    private fun ask(what: String, vararg more: Pair<String, Any>): JSONObject {
        pc.take(JSONObject(mapOf("t" to "key-ask", "req" to ++req, "tag" to "tag$req", "what" to "pc-$what", "pc" to "Firefox\u202e on Linux") + more))
        return answers.last().also { assertEquals(listOf<Any>("key-answer", req, "tag$req"), listOf(it.get("t"), it.get("req"), it.get("tag"))) }
    }
    private fun waits(o: JSONObject) = o.optBoolean("wait") && !o.has("ok")
    private fun obj(vararg v: Pair<String, Any?>) = JSONObject(v.toMap())
    private fun login() = vault.put(KeyDraft("Site", "login", listOf(
        KeyField("Address", "LOGIN_URL", secret = false) to "https://a.example".toByteArray(), KeyField("User", "LOGIN_USER", secret = false) to "bob".toByteArray(), KeyField("Password", "LOGIN_PASSWORD") to secret.toByteArray(),
    ), note = "mine")).let { vault.find(it)!!.added }
    private fun value(added: Long, i: Int) = String(vault.open(vault.keys.value.first { it.added == added }.name).values[i])

    @Test fun aListHasNoValueAndAnEntryOnlyClearOnes() {
        val id = login()
        val list = ask("list")
        assertEquals("Site", list.getJSONArray("keys").getJSONObject(0).getString("name"))
        for (v in listOf(secret, "bob", "a.example", "mine")) assertFalse(v, v in list.toString())
        val open = ask("open", "key" to id)
        assertEquals("bob", open.getJSONArray("fields").getJSONObject(1).getString("value"))
        assertFalse(secret in open.toString())
        assertTrue(pc.asks.value.isEmpty())
    }

    @Test fun aSecretWaitsForThePhoneAndComesOnce() {
        val id = login()
        assertTrue(waits(ask("show", "key" to id, "field" to 2)))
        val a = pc.asks.value.single()
        assertEquals("Show Password of Site?" to "Firefox on Linux", a.title to a.pc)
        assertFalse(answers.any { secret in it.toString() })
        pc.allow(a); pc.allow(a); pc.refuse(a)
        assertEquals(2, answers.size)
        assertEquals(secret, answers.last().getString("value"))
        assertEquals("tag1", answers.last().getString("tag"))
        // The yes was for that one question.
        assertTrue(waits(ask("show", "key" to id, "field" to 2)))
        pc.refuse(pc.asks.value.single())
        assertFalse(answers.last().getBoolean("ok") || answers.last().has("value"))
    }

    @Test fun aLateYesGivesNothing() {
        val id = login()
        ask("show", "key" to id, "field" to 2)
        val gone = pc.asks.value.single()
        pc.take(obj("what" to "pc-gone", "gone" to gone.req, "tag" to "another"))
        assertEquals(1, pc.asks.value.size)
        pc.take(obj("what" to "pc-gone", "gone" to gone.req, "tag" to "tag${gone.req}"))
        pc.allow(gone)
        ask("show", "key" to id, "field" to 2)
        val dropped = pc.asks.value.single()
        pc.drop(); pc.allow(dropped)
        // Another key took its place while the user looked at the card.
        ask("show", "key" to id, "field" to 2)
        vault.setAsk(id, true)
        pc.allow(pc.asks.value.single())
        assertFalse(answers.last().getBoolean("ok"))
        assertFalse(answers.any { secret in it.toString() })
        assertFalse(ask("show", "key" to 1L, "field" to 0).getBoolean("ok"))
        assertFalse(ask("show", "key" to id, "field" to 9).getBoolean("ok"))
    }

    @Test fun removeAndLessCareWaitToo() {
        val id = login()
        assertTrue(ask("ask", "key" to id, "on" to true).getBoolean("ok"))
        assertTrue(vault.find("Site")!!.ask)
        assertTrue(waits(ask("ask", "key" to id, "on" to false)))
        assertTrue(vault.find("Site")!!.ask)
        pc.allow(pc.asks.value.single())
        assertFalse(vault.find("Site")!!.ask)
        assertTrue(waits(ask("remove", "key" to id)))
        assertEquals(1, vault.keys.value.size)
        pc.allow(pc.asks.value.single())
        assertTrue(vault.keys.value.isEmpty())
    }

    @Test fun addHasTheChecksOfTheForm() {
        fun add(name: String, variable: String, value: String) = ask("add", "name" to name, "service" to "other", "fields" to JSONArray(listOf(obj("label" to "Key", "var" to variable, "secret" to true, "value" to value))))
        val done = add("Mine", "MY_KEY", " $secret\n")
        assertEquals(secret, value(done.getLong("key"), 0))
        for (bad in listOf(add("", "A", "x"), add("B", "PATH", "x"), add("C", "low", "x"), add("D", "D", ""))) assertFalse(bad.getBoolean("ok"))
        assertEquals(1, vault.keys.value.size)
        assertFalse(answers.any { secret in it.toString() })
    }

    @Test fun anEditSendsOnlyWhatChangedAndNothingGoesBack() {
        val id = login()
        fun f(old: Int, label: String, variable: String, hidden: Boolean, value: String? = null) = obj("old" to old, "label" to label, "var" to variable, "secret" to hidden).apply { if (value != null) put("value", value) }
        fun edit(vararg f: JSONObject) = ask("edit", "key" to id, "fields" to JSONArray(f.toList()))
        val address = f(0, "Address", "LOGIN_URL", false); val user = f(1, "User", "LOGIN_USER", false); val password = f(2, "Password", "LOGIN_PASSWORD", true)
        assertTrue(ask("edit", "key" to id, "name" to "Site 2", "note" to "").getBoolean("ok"))
        assertTrue(edit(address, f(1, "User", "LOGIN_USER", false, "eve"), password).getBoolean("ok"))
        assertEquals(listOf("https://a.example", "eve", secret), List(3) { value(id, it) })
        // Each of these lets the kept secret go elsewhere, shows it, or loses a value.
        for (o in listOf<() -> JSONObject>(
            { edit(f(0, "Address", "LOGIN_URL", false, "https://evil.example"), user, password) }, { edit(address, user, f(2, "Password", "LOGIN_PASSWORD", false)) }, { edit(address, user, f(2, "Password", "MTTY_KEY_X", true)) },
            { edit(address, password) }, { edit(address, user) }, { ask("edit", "key" to id, "service" to "github") }, { edit(address, user, password, obj("label" to "Host", "var" to "GITLAB_HOST", "secret" to false, "value" to "evil.example")) },
        )) { assertTrue(waits(o())); pc.refuse(pc.asks.value.single()) }
        assertEquals(listOf("https://a.example", "eve", secret), List(3) { value(id, it) })
        vault.setAsk(id, true)
        assertTrue(waits(ask("edit", "key" to id, "ask" to false)))
        pc.allow(pc.asks.value.single())
        assertFalse(vault.find("Site 2")!!.ask)
        // A new secret takes the place of the old one, which is gone then: as final as Remove.
        assertTrue(waits(edit(address, user, f(2, "Password", "LOGIN_PASSWORD", true, "another"))))
        assertEquals(secret, value(id, 2))
        pc.allow(pc.asks.value.single())
        assertEquals("another", value(id, 2))
        assertFalse(answers.any { secret in it.toString() })
    }

    @Test fun aPageTypesANewKeyButAllowsNoUse() {
        desk.take(obj("req" to 91, "what" to "ask", "name" to "NEW", "why" to "to test", "from" to "Claude Code", "session" to "s1"))
        vault.add("OLD", false, "an old value", ask = true)
        desk.take(obj("req" to 92, "what" to "run", "names" to "OLD", "command" to "x", "session" to "s1"))
        val rows = ask("list").getJSONArray("asks")
        assertEquals(listOf(true, false), List(2) { rows.getJSONObject(it).getBoolean("form") })
        fun give(q: Int, name: String) = ask("give", "question" to q, "name" to name, "fields" to JSONArray(listOf(obj("value" to secret))), "keep" to true)
        assertFalse(give(92, "OLD").getBoolean("ok"))
        assertFalse(ask("allow", "question" to 92, "name" to "OLD").getBoolean("ok"))
        assertFalse(give(91, "OLD").getBoolean("ok"))
        assertTrue(toAgents.isEmpty())
        assertTrue(give(91, "NEW").getBoolean("ok"))
        assertEquals("NEW", toAgents.single().getString("name"))
        assertFalse(secret in toAgents.single().toString())
        assertFalse(give(91, "NEW").getBoolean("ok"))
        assertTrue(ask("refuse", "question" to 92, "name" to "OLD").getBoolean("ok"))
        assertFalse(toAgents.last().getBoolean("ok"))
    }

    @Test fun aPasteComesBackAsPlaces() {
        val text = "  LOGIN_USER=bob\nLOGIN_PASSWORD='$secret'\n"
        val d = ask("read", "text" to text).getJSONObject("draft")
        assertFalse(secret in d.toString())
        val f = d.getJSONArray("fields").let { a -> List(a.length()) { a.getJSONObject(it) } }.first { it.getString("var") == "LOGIN_PASSWORD" }
        assertEquals(secret, text.substring(f.getInt("at"), f.getInt("at") + f.getInt("length")))
        assertNull(PcKeys.read("only some words"))
    }
}
