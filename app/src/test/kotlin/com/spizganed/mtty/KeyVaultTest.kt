package com.spizganed.mtty

import com.spizganed.mtty.backup.Backup
import com.spizganed.mtty.keys.KeyDesk
import com.spizganed.mtty.keys.KeyError
import com.spizganed.mtty.keys.KeyFiles
import com.spizganed.mtty.keys.KeyVault
import com.spizganed.mtty.keys.PastedKey
import com.spizganed.mtty.keys.Sealer
import com.spizganed.mtty.keys.SshKeys
import com.spizganed.mtty.keys.plainWords
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/** The vault, the key files and the answers to agents, with a key store in memory. */
class KeyVaultTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The key store of one phone. */
    private class Phone : Sealer {
        private val key = KeyGenerator.getInstance("AES").generateKey()
        private fun aes(mode: Int, iv: GCMParameterSpec?) = Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, key, iv) }
        override fun seal(plain: ByteArray) = aes(Cipher.ENCRYPT_MODE, null).let { it.iv + it.doFinal(plain) }
        override fun open(sealed: ByteArray): ByteArray = aes(Cipher.DECRYPT_MODE, GCMParameterSpec(128, sealed, 0, 12)).doFinal(sealed, 12, sealed.size - 12)
    }

    private val secret = "sk-very-secret-value-1234567890"
    private val phone = Phone()
    private val file by lazy { File(tmp.root, "keys.json") }
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    @After fun end() = scope.cancel()

    /** Everything on the disk, as text: also in base64. */
    private fun assertNowhere(text: String) = tmp.root.walk().filter { it.isFile }.forEach {
        val s = it.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(it.path, text in s || Base64.getEncoder().encodeToString(text.toByteArray()).trimEnd('=').dropLast(2) in s)
    }

    @Test fun theVaultHasNoSecretInClear() {
        val v = KeyVault(file, phone)
        assertEquals("TOKEN", v.add("TOKEN", false, secret))
        val ssh = SshKeys.create("phone")
        v.add("phone", true, ssh)
        assertNowhere(secret)
        assertNowhere(ssh.lines()[2])
        assertFalse(v.keys.value.toString().contains(secret))
        val again = KeyVault(file, phone)
        assertEquals(v.keys.value, again.keys.value)
        assertEquals(secret, again.secret("TOKEN"))
        assertEquals("", again.find("TOKEN")!!.fingerprint)
        assertTrue(again.find("phone")!!.run { public.startsWith("ssh-ed25519 ") && fingerprint.startsWith("SHA256:") })
        // Another phone sees the names and says why there is no key.
        val e = assertThrows(KeyError::class.java) { KeyVault(file, Phone()).secret("TOKEN") }
        assertFalse(secret in e.message!!)
    }

    @Test fun namesStayApart() {
        val v = KeyVault(file, phone)
        v.add("A", false, "one"); assertEquals("A-2", v.add(" A\n", false, "two")); assertEquals("A", v.add("B", false, "one"))
        assertThrows(KeyError::class.java) { v.rename("A", "A-2") }
        v.rename("A", "[key] C\u202e"); v.setAsk("key C", true)
        assertEquals(listOf("key C" to true, "A-2" to false), v.keys.value.map { it.name to it.ask })
        assertEquals("one", v.secret("key C"))
        v.remove("key C")
        assertThrows(KeyError::class.java) { v.secret("key C") }
        assertEquals(2, v.keys.value.map { it.added }.toSet().size + 1)
    }

    @Test fun aBrokenFileIsKept() {
        file.writeText("{\"keys\": [")
        val v = KeyVault(file, phone)
        v.add("A", false, "one")
        assertEquals("{\"keys\": [", File(tmp.root, "keys.json.broken").readText())
    }

    @Test fun aBackupOpensWithItsPasswordOnAnotherPhone() {
        val v = KeyVault(file, phone)
        assertNull(v.export("long password".toCharArray()))
        v.add("A", false, secret, ask = true); v.add("S", true, SshKeys.create("s"))
        assertNull(v.export(null)) // a backup with no password has no keys
        val data = v.export("long password".toCharArray())!!
        assertFalse(secret in data.toString(Charsets.ISO_8859_1))
        val other = KeyVault(File(tmp.root, "other.json"), Phone())
        other.add("A", false, "another secret")
        assertThrows(KeyError::class.java) { other.import(data, "wrong password".toCharArray()) }
        assertEquals(1, other.keys.value.size)
        repeat(2) { other.import(data, "long password".toCharArray()) } // the second one adds nothing
        assertEquals(listOf("A", "A-2", "S"), other.keys.value.map { it.name })
        assertEquals("another secret", other.secret("A"))
        assertEquals(secret, other.secret("A-2"))
        assertTrue(other.find("A-2")!!.ask)
        assertEquals(v.secret("S"), other.secret("S"))
        // As a restore calls it: the file goes in each case, and a bad one is a line of text.
        val third = KeyVault(File(tmp.root, "third.json"), Phone())
        val inBackup = File(tmp.root, "in-backup")
        fun take(b: ByteArray, password: String?) = Backup.takeKeys(third, inBackup.apply { writeBytes(b) }, password?.toCharArray()).also { assertFalse(inBackup.exists()) }
        assertNull(take(data, null)); assertTrue(third.keys.value.isEmpty())
        assertTrue(take(data.copyOf(60), "long password")!!.startsWith("The keys are not back."))
        assertNull(take(data, "long password")); assertEquals(2, third.keys.value.size)
    }

    // The files -------------------------------------------------------------------------------------------------

    private val linux by lazy { tmp.newFolder("linux") }
    private val files = KeyFiles { linux }

    @Test fun aKeyFileIsPrivateAndGoesAfterAnHour() {
        val a = File(linux, files.write(secret))
        assertEquals(secret, a.readText())
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(a.toPath())))
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(a.parentFile!!.toPath())))
        Files.setLastModifiedTime(a.toPath(), FileTime.fromMillis(System.currentTimeMillis() - KeyFiles.LIFE_MS - 1))
        val b = File(linux, files.write("two"))
        assertFalse(a.exists())
        files.sweep(); assertTrue(b.exists())
        files.sweep(System.currentTimeMillis() + KeyFiles.LIFE_MS); assertFalse(b.exists())
        // ssh needs the line end, and an API key must not get one.
        assertTrue(File(linux, files.write(SshKeys.create("x").trim())).readText().endsWith("-----\n"))
        assertThrows(KeyError::class.java) { KeyFiles { null }.write(secret) }
    }

    @Test fun aLinkInLinuxDoesNotLeadOut() {
        val out = tmp.newFolder("out")
        val cache = File(linux, "root/.cache/mtty").apply { mkdirs() }
        Files.createSymbolicLink(File(cache, "keys").toPath(), out.toPath())
        assertTrue(File(linux, files.write(secret)).isFile)
        assertTrue(out.list()!!.isEmpty())
        // A cache that the user moved inside Linux works.
        File(linux, "root/.cache").deleteRecursively(); File(linux, "data").mkdirs()
        Files.createSymbolicLink(File(linux, "root/.cache").toPath(), File("/data").toPath())
        files.write(secret)
        assertEquals(1, File(linux, "data/mtty/keys").list()!!.size)
    }

    // The answers -----------------------------------------------------------------------------------------------

    private val answers = ArrayList<JSONObject>()
    private val vault by lazy { KeyVault(file, phone) }
    private val desk by lazy { KeyDesk(vault, files, { linux }, scope, Dispatchers.Unconfined) { answers += it } }
    private var req = 0
    private fun ask(what: String, vararg more: Pair<String, Any>): JSONObject? {
        val before = answers.size
        desk.take(JSONObject(mapOf("t" to "key-ask", "req" to ++req, "what" to what, "from" to "Claude Code", "session" to "s1") + more))
        return answers.getOrNull(before)?.also { assertEquals("key-answer", it.getString("t")); assertEquals(req, it.getInt("req")) }
    }

    @Test fun agentsGetNamesPathsAndSignatures() {
        vault.add("TOKEN", false, secret); vault.add("phone", true, SshKeys.create("p"))
        val list = ask("list")!!.getJSONArray("keys")
        assertEquals(setOf("name", "kind", "fingerprint", "ask"), list.getJSONObject(0).keys().asSequence().toSet())
        assertEquals(listOf("api", "ssh"), listOf(0, 1).map { list.getJSONObject(it).getString("kind") })
        assertEquals(secret, File(linux, ask("use", "name" to "TOKEN")!!.getString("path")).readText())
        assertFalse(ask("use", "name" to "phone")!!.getBoolean("ok"))
        assertFalse(ask("use", "name" to "nothing")!!.getBoolean("ok"))
        val blob = ask("ssh-list")!!.getJSONArray("blobs").getJSONObject(0)
        assertEquals("phone", blob.getString("comment"))
        val data = "hello".toByteArray()
        val signed = ask("ssh-sign", "blob" to blob.getString("blob"), "data" to Base64.getEncoder().encodeToString(data), "flags" to 0)!!
        assertArrayEquals(SshKeys.parse(vault.secret("phone")).sign(data, 0), Base64.getDecoder().decode(signed.getString("signature")))
        for (bad in listOf(ask("ssh-sign", "blob" to "AAAA", "data" to ""), ask("ssh-sign", "blob" to blob.getString("blob"), "data" to "%%%"), ask("other"))) assertFalse(bad!!.getBoolean("ok"))
        assertTrue(answers.none { secret in it.toString() || "PRIVATE" in it.toString() })
    }

    @Test fun askEachTimeWaitsForAYes() {
        vault.add("TOKEN", false, secret, ask = true)
        assertNull(ask("use", "name" to "TOKEN"))
        val a = desk.asks.value.single()
        assertFalse(a.secret)
        assertNull(File(linux, KeyFiles.FOLDER).list())
        desk.allow(a); desk.allow(a); desk.refuse(a) // the first tap counts
        assertEquals(1, answers.size)
        assertTrue(File(linux, answers.last().getString("path")).isFile)
        assertNull(ask("use", "name" to "TOKEN"))
        desk.refuse(desk.asks.value.single())
        assertFalse(answers.last().getBoolean("ok"))
        // The link went: no late answer reaches a new mttyd.
        assertNull(ask("use", "name" to "TOKEN"))
        val old = desk.asks.value.single()
        desk.drop(); desk.allow(old)
        assertEquals(2, answers.size)
    }

    @Test fun anAgentAsksForAKey() {
        assertNull(ask("ask", "name" to "MY]\nTOKEN", "why" to "to\u202e push\n" + "x".repeat(900)))
        val a = desk.asks.value.single()
        assertEquals("MY TOKEN", a.name)
        assertTrue(a.why.startsWith("to push x") && a.why.length <= 301)
        desk.allow(a); assertEquals(0, answers.size) // a yes gives no key
        desk.give(a, secret, keep = false)
        assertEquals(secret, File(linux, answers.last().getString("path")).readText())
        assertTrue(vault.keys.value.isEmpty())
        ask("ask", "name" to "T"); desk.give(desk.asks.value.single(), secret, keep = true)
        assertEquals(secret, vault.secret("T"))
        repeat(8) { assertNull(ask("ask", "name" to "x$it")) }
        assertFalse(ask("ask", "name" to "x9")!!.getBoolean("ok"))
        assertEquals("a b", plainWords(" a\u0007b ", 9))
    }

    @Test fun aPastedKeyLeavesTheMessage() {
        val ssh = SshKeys.create("p").trim()
        val draft = "use $secret and\n$ssh"
        fun out(keep: Boolean) = desk.takeOut(listOf(PastedKey("TOKEN", secret), PastedKey("SSH_KEY", ssh, ssh = true)), keep).fold(draft) { t, (s, w) -> t.replace(s, w) }
        assertTrue(Regex("""use \[key TOKEN: /root/\.cache/mtty/keys/[0-9a-f]{32}] and\n\[key SSH_KEY: /root/\S+]""").matches(out(false)))
        assertTrue(vault.keys.value.isEmpty())
        assertTrue(out(true).endsWith("\n[SSH key SSH_KEY: in mtty, ssh and git find it]"))
        assertEquals(listOf("TOKEN", "SSH_KEY"), vault.keys.value.map { it.name })
    }

    @Test fun aKeyOfLinuxIsCopied() {
        File(linux, "root/.ssh").mkdirs()
        val f = File(linux, "root/.ssh/id_ed25519").apply { writeText(SshKeys.create("x")) }
        desk.copyIn("/root/.ssh/id_ed25519", "me@phone"); desk.copyIn("~/.ssh/id_ed25519", "")
        assertEquals(listOf("me@phone"), vault.keys.value.map { it.name })
        assertTrue(f.exists())
        assertThrows(KeyError::class.java) { desk.copyIn("/root/../x", "") }
        assertNotEquals("", vault.keys.value.single().fingerprint)
    }
}
