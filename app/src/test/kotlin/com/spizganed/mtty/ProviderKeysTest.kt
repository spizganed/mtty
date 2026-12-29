package com.spizganed.mtty

import com.spizganed.mtty.backup.Backup
import com.spizganed.mtty.keys.KeyDesk
import com.spizganed.mtty.keys.KeyDraft
import com.spizganed.mtty.keys.KeyFiles
import com.spizganed.mtty.keys.KeyVault
import com.spizganed.mtty.keys.Sealer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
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

/** The keys of own providers: from opencode.env into the vault, to mttyd, and into a backup. No step may lose one. */
class ProviderKeysTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The key store of the phone, which can fail. */
    private class Store : Sealer {
        var locked = false
        private fun turn(b: ByteArray) = if (locked) throw IllegalStateException() else ByteArray(b.size) { (b[it].toInt() xor 0x55).toByte() }
        override fun seal(plain: ByteArray) = turn(plain)
        override fun open(sealed: ByteArray) = turn(sealed)
    }

    private val store = Store()
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    @After fun end() = scope.cancel()

    private val file by lazy { File(tmp.root, "keys.json") }
    private val linux by lazy { tmp.newFolder("linux") }
    private val env by lazy { File(linux, "root/.config/mtty/opencode.env").apply { parentFile!!.mkdirs() } }
    private val answers = ArrayList<JSONObject>()
    private val a = "sk-first-value-1234"
    private val b = "sk-second-value-5678"

    /** The app after a start: only what is on the disk is left. */
    private fun app() = KeyDesk(KeyVault(file, store), KeyFiles { linux }, { linux }, scope, Dispatchers.Unconfined) { answers += it }
    /** What mttyd gets. */
    private fun KeyDesk.hand(saved: String = "", removed: String = ""): Map<String, String> {
        take(JSONObject().put("what", "providers").put("saved", saved).put("removed", removed))
        return answers.last().getJSONObject("providers").let { o -> o.keys().asSequence().associateWith(o::getString) }
    }
    private fun KeyDesk.names() = vault.keys.value.map { it.name }
    private fun KeyDesk.value(name: String) = String(vault.open(name).values.single())
    private fun providers() = File(env.parentFile, "providers.json").writeText("""{"groq":{"name":"My Groq","baseUrl":"https://api.groq.com/openai/v1"},"my-server":{"name":"Server","baseUrl":"http://10.0.0.2/v1"}}""")

    @Test fun aLineGoesIntoTheVaultOnceAlsoAfterACrash() {
        providers()
        val text = "# mine\nOPENCODE_API_KEY='go'\nMTTY_KEY_GROQ='$a'\nexport MTTY_KEY_X='y'\nMTTY_KEY_MY_SERVER=$b\n"
        env.writeText(text)
        val all = mapOf("MTTY_KEY_GROQ" to a, "MTTY_KEY_MY_SERVER" to b)
        // The app ended before mttyd took the lines out: the next start finds them again.
        repeat(3) {
            val desk = app()
            assertEquals(all, desk.hand())
            assertEquals(listOf("My Groq", "Server"), desk.names())
            assertEquals(listOf("groq", "other"), desk.vault.keys.value.map { it.service })
            assertEquals(text, env.readText()) // only mttyd writes it
        }
        // Ended between the two keys.
        file.delete()
        app().vault.putProvider("MTTY_KEY_GROQ", "My Groq", "groq", a.toByteArray(), keepOld = true)
        assertEquals(all, app().hand()); assertEquals(2, app().names().size)
        env.delete()
        assertEquals(all, app().hand())
        assertFalse(a in file.readText())
    }

    @Test fun aLockedOrBrokenVaultLeavesTheLine() {
        providers()
        env.writeText("MTTY_KEY_GROQ='$a'\n")
        store.locked = true
        assertEquals(emptyMap<String, String>(), app().hand()) // mttyd takes out only what it gets
        store.locked = false
        file.mkdirs(); File(file, "x").writeText("x") // nothing can be written there
        assertEquals(emptyMap<String, String>(), app().hand())
        file.deleteRecursively()
        assertEquals(mapOf("MTTY_KEY_GROQ" to a), app().hand())
        // Two values for one name: nobody knows which one counts.
        env.writeText("MTTY_KEY_GROQ='$b'\nMTTY_KEY_GROQ='$a'\n")
        assertEquals(emptyMap<String, String>(), app().hand())
    }

    @Test fun aNewValueTakesThePlaceAndOnlyARestoreKeepsTheOldOne() {
        providers()
        env.writeText("MTTY_KEY_GROQ='$a'\n")
        val desk = app()
        desk.hand()
        val k = desk.vault.keys.value.single()
        desk.vault.replace(k.added, KeyDraft("Mine", k.service, listOf(k.fields[0] to a.toByteArray()), "note", ask = true))
        env.writeText("MTTY_KEY_GROQ='$b'\n")
        assertEquals(b, desk.hand(saved = "groq")["MTTY_KEY_GROQ"])
        assertEquals(listOf("Mine"), desk.names()); assertEquals("note", desk.vault.open("Mine").note)
        env.writeText("MTTY_KEY_GROQ='$a'\n")
        assertEquals(a, desk.hand()["MTTY_KEY_GROQ"])
        assertEquals(listOf("Mine", "Mine-2"), app().names()); assertEquals(b, app().value("Mine-2"))
    }

    @Test fun aChangeInSettingsGoesToMttydAtOnce() {
        val desk = app()
        desk.vault.putProvider("MTTY_KEY_GROQ", "Groq", "groq", a.toByteArray(), keepOld = true)
        val k = desk.vault.keys.value.single()
        val before = answers.size
        desk.vault.add("OTHER", false, "another key")
        assertEquals(before, answers.size)
        desk.vault.replace(k.added, KeyDraft(k.name, k.service, listOf(k.fields[0] to b.toByteArray()))) // the list of names stays the same
        assertEquals(b, answers.last().getJSONObject("providers").getString("MTTY_KEY_GROQ"))
        desk.vault.remove(k.added)
        assertEquals(0, answers.last().getJSONObject("providers").length())
        desk.vault.putProvider("MTTY_KEY_MY_SERVER", "Server", "other", a.toByteArray(), keepOld = true)
        assertEquals(emptyMap<String, String>(), desk.hand(removed = "my-server"))
        assertEquals(listOf("OTHER"), app().names())
        // No agent gets them this way.
        desk.take(JSONObject().put("req", 5).put("what", "list"))
        assertFalse(a in answers.last().toString())
    }

    @Test fun aBackupHasThemWithAPasswordOrWhenTheUserWantsIt() {
        val vault = app().vault
        vault.add("TOKEN", false, b)
        // The same value as an entry of its own: the provider keeps its key all the same.
        vault.add("SAME", false, a)
        vault.putProvider("MTTY_KEY_GROQ", "Groq", "groq", a.toByteArray(), keepOld = true)
        assertNull(Backup.keysOf(vault, null, plain = false))
        val plain = Backup.keysOf(vault, null, plain = true)!!
        // Plain text with base64 in it: only the provider, and no other key.
        val rows = org.json.JSONArray(String(plain)); assertEquals(1, rows.length())
        val secret = String(java.util.Base64.getDecoder().decode(rows.getJSONObject(0).getString("secret")), Charsets.ISO_8859_1)
        assertTrue(a in secret); assertFalse(b in secret)
        val locked = Backup.keysOf(vault, "long password".toCharArray(), plain = false)!!
        assertFalse(a in String(locked, Charsets.ISO_8859_1))

        fun restored(data: ByteArray, password: String?): KeyVault {
            val v = KeyVault(File(tmp.newFolder(), "keys.json"), store)
            val inBackup = File(tmp.root, "in-backup").apply { writeBytes(data) }
            assertNull(Backup.takeKeys(v, inBackup, password?.toCharArray())); assertFalse(inBackup.exists())
            return v
        }
        assertEquals(listOf("Groq"), restored(plain, null).keys.value.map { it.name })
        assertEquals(mapOf("MTTY_KEY_GROQ" to a), restored(plain, null).providers())
        restored(locked, "long password").let { assertEquals(3, it.keys.value.size); assertEquals(mapOf("MTTY_KEY_GROQ" to a), it.providers()) }
        // Nothing to put in.
        val none = KeyVault(File(tmp.newFolder(), "keys.json"), store)
        assertNull(Backup.keysOf(none, null, plain = true))
        // A key that is here stays the one in use.
        none.putProvider("MTTY_KEY_GROQ", "Groq", "groq", b.toByteArray(), keepOld = true)
        none.import(plain, null)
        assertEquals(mapOf("MTTY_KEY_GROQ" to b), none.providers()); assertEquals(2, none.keys.value.size)
    }
}
