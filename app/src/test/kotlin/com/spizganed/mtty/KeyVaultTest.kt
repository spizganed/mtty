package com.spizganed.mtty

import com.spizganed.mtty.backup.Backup
import com.spizganed.mtty.keys.KeyAsk
import com.spizganed.mtty.keys.KeyDesk
import com.spizganed.mtty.keys.KeyDraft
import com.spizganed.mtty.keys.KeyError
import com.spizganed.mtty.keys.KeyField
import com.spizganed.mtty.keys.KeyFiles
import com.spizganed.mtty.keys.KeyVault
import com.spizganed.mtty.keys.PastedKey
import com.spizganed.mtty.keys.Sealer
import com.spizganed.mtty.keys.SshKeys
import com.spizganed.mtty.keys.plainWords
import com.spizganed.mtty.keys.safeFileName
import com.spizganed.mtty.keys.variableProblem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        var opens = 0
        override fun open(sealed: ByteArray): ByteArray = aes(Cipher.DECRYPT_MODE, GCMParameterSpec(128, sealed, 0, 12)).doFinal(sealed, 12, sealed.size - 12).also { opens++ }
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
        v.put(KeyDraft("Mail", "login", listOf(KeyField("User", "LOGIN_USER", secret = false) to "bob-the-builder".toByteArray(), KeyField("Password", "LOGIN_PASSWORD") to "pass word".toByteArray()), note = "a private note"))
        listOf("bob-the-builder", "pass word", "a private note").forEach(::assertNowhere) // clear on the page, not on the disk
        assertNowhere(secret)
        assertNowhere(ssh.lines()[2])
        assertFalse(v.keys.value.toString().contains(secret))
        val again = KeyVault(file, phone)
        assertEquals(v.keys.value, again.keys.value)
        assertEquals(secret, again.secret("TOKEN"))
        assertEquals("a private note", again.open("Mail").note)
        assertEquals("", again.find("TOKEN")!!.fingerprint)
        assertTrue(again.find("phone")!!.run { public.startsWith("ssh-ed25519 ") && fingerprint.startsWith("SHA256:") })
        // Another phone sees the names and says why there is no key.
        val e = assertThrows(KeyError::class.java) { KeyVault(file, Phone()).open("TOKEN") }
        assertFalse(secret in e.message!!)
    }

    private fun KeyVault.secret(name: String) = String(open(name).values.single())

    @Test fun namesStayApart() {
        val v = KeyVault(file, phone)
        fun id(name: String) = v.find(name)!!.added
        fun draft(name: String) = KeyDraft(name, "other", listOf(KeyField("Key", "KEY") to "one".toByteArray()))
        v.add("A", false, "one"); assertEquals("A-2", v.add(" A\n", false, "two")); assertEquals("A", v.add("B", false, "one"))
        assertThrows(KeyError::class.java) { v.replace(id("A"), draft("A-2")) }
        v.replace(id("A"), draft("[key] C\u202e")); v.setAsk(id("key C"), true)
        assertEquals(listOf("key C" to true, "A-2" to false), v.keys.value.map { it.name to it.ask })
        assertEquals("one", v.secret("key C"))
        v.remove(id("key C"))
        assertThrows(KeyError::class.java) { v.open("key C") }
        assertThrows(KeyError::class.java) { v.replace(1, draft("x")) }
    }

    @Test fun anOldFileLoads() {
        fun sealed(s: String) = Base64.getEncoder().encodeToString(phone.seal(s.toByteArray()))
        val ssh = SshKeys.create("old")
        val line = SshKeys.parse(ssh).run { fingerprint to publicLine() }
        file.writeText("""{"keys":[{"name":"GITHUB_TOKEN","kind":"api","added":5,"fingerprint":"","public":"","ask":true,"secret":"${sealed(secret)}"},
            {"name":"my phone","kind":"ssh","added":6,"fingerprint":"${line.first}","public":"${line.second}","ask":false,"secret":"${sealed(ssh)}"},
            {"name":"path","kind":"api","added":7,"secret":"${sealed("x")}"}]}""")
        val v = KeyVault(file, phone)
        assertEquals(listOf("github" to "GITHUB_TOKEN", "ssh" to "ssh", "other" to "KEY_PATH"), v.keys.value.map { it.service to it.fields.single().variable })
        assertTrue(v.keys.value[0].ask && v.keys.value[1].ssh)
        // Written again in the new form, they still open.
        v.add("new", false, "y")
        val again = KeyVault(file, phone)
        assertEquals(listOf(secret, ssh, "x", "y"), again.keys.value.map { again.secret(it.name) })
        assertEquals(line.first, again.sshKey(again.keys.value[1]).fingerprint)
    }

    @Test fun aFormIsChecked() {
        val v = KeyVault(file, phone)
        fun no(vararg f: Pair<KeyField, ByteArray>) = assertThrows(KeyError::class.java) { v.put(KeyDraft("A", "other", f.toList())) }
        val one = "1".toByteArray()
        no(); no(KeyField("a", "A") to ByteArray(0)); no(KeyField("a", "A") to one, KeyField("b", "A") to one)
        for (bad in listOf("", "a", "A B", "1A", "A=B", "A\nB", "A;id", "PATH", "LD_PRELOAD", "BASH_ENV", "GIT_CONFIG_COUNT")) no(KeyField("a", bad) to one)
        no(KeyField("a", "A") to byteArrayOf(65, 0)); no(KeyField("a", "A", file = "x") to ByteArray(KeyVault.VALUE_MAX + 1))
        no(*Array(KeyVault.FIELDS_MAX + 1) { KeyField("a", "A$it") to one })
        assertTrue(v.keys.value.isEmpty())
        v.put(KeyDraft("A", "other", listOf(KeyField("F", "F", file = "../../etc/pass\nwd") to byteArrayOf(0, 1, 2), KeyField("empty", "E") to ByteArray(0))))
        assertEquals("pass_wd", v.keys.value.single().fields.single().file)
        for ((name, safe) in listOf(".." to "file", "" to "file", "a/.." to "file", "-rf" to "_rf", ".npmrc" to ".npmrc", "a\u202eb" to "a_b", "my key.jks" to "my key.jks")) assertEquals(safe, safeFileName(name))
    }

    @Test fun onlyNowIsNeverOnTheDisk() {
        val v = KeyVault(file, phone)
        v.add("lasting", false, "a value")
        val before = file.readText()
        assertEquals("T", v.add("T", false, secret, onlyNow = true))
        assertEquals(before, file.readText())
        assertEquals(secret, v.secret("T"))
        assertEquals(listOf("lasting"), KeyVault(file, phone).keys.value.map { it.name })
        assertEquals(1, KeyVault(File(tmp.root, "o.json"), Phone()).also { it.import(v.export("long password".toCharArray())!!, "long password".toCharArray()) }.keys.value.size)
        v.sweep(); assertEquals(2, v.keys.value.size)
        v.sweep(System.currentTimeMillis() + KeyVault.ONLY_NOW_MS + 1); assertEquals(listOf("lasting"), v.keys.value.map { it.name })
        // Kept later: it stays under its name.
        v.add("T", false, secret, onlyNow = true); assertEquals("T", v.add("other name", false, secret))
        assertNull(v.find("T")!!.until); assertEquals(secret, KeyVault(file, phone).secret("T"))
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
        val store = ByteArray(5000) { it.toByte() }
        val app = KeyDraft("App", "signing", listOf(KeyField("Keystore file", "KEYSTORE_FILE", file = "a.jks") to store, KeyField("Alias", "KEY_ALIAS", secret = false) to "up".toByteArray()), "my note")
        v.put(app)
        assertNull(v.export(null)) // a backup with no password has no keys
        val data = v.export("long password".toCharArray())!!
        assertFalse(secret in data.toString(Charsets.ISO_8859_1))
        val other = KeyVault(File(tmp.root, "other.json"), Phone())
        other.add("A", false, "another secret")
        assertThrows(KeyError::class.java) { other.import(data, "wrong password".toCharArray()) }
        assertEquals(1, other.keys.value.size)
        repeat(2) { other.import(data, "long password".toCharArray()) } // the second one adds nothing
        assertEquals(listOf("A", "A-2", "S", "App"), other.keys.value.map { it.name })
        assertEquals("another secret", other.secret("A"))
        assertEquals(secret, other.secret("A-2"))
        assertTrue(other.find("A-2")!!.ask)
        assertEquals(v.secret("S"), other.secret("S"))
        assertArrayEquals(store, other.open("App").values[0]); assertEquals("my note", other.open("App").note)
        assertEquals(v.find("App")!!.fields, other.find("App")!!.fields)
        // As a restore calls it: the file goes in each case, and a bad one is a line of text.
        val third = KeyVault(File(tmp.root, "third.json"), Phone())
        val inBackup = File(tmp.root, "in-backup")
        fun take(b: ByteArray, password: String?) = Backup.takeKeys(third, inBackup.apply { writeBytes(b) }, password?.toCharArray()).also { assertFalse(inBackup.exists()) }
        assertNull(take(data, null)); assertTrue(third.keys.value.isEmpty())
        assertTrue(take(data.copyOf(60), "long password")!!.startsWith("The keys are not back."))
        assertNull(take(data, "long password")); assertEquals(3, third.keys.value.size)
    }

    // The files -------------------------------------------------------------------------------------------------

    private val linux by lazy { tmp.newFolder("linux") }
    private val files = KeyFiles { linux }

    @Test fun aKeyFileIsPrivateAndGoesAfterTenSeconds() {
        val a = File(linux, files.write(secret))
        assertEquals(secret, a.readText())
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(a.toPath())))
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(a.parentFile!!.toPath())))
        Files.setLastModifiedTime(a.toPath(), FileTime.fromMillis(System.currentTimeMillis() - KeyFiles.LIFE_MS - 1))
        val b = File(linux, files.write("two"))
        assertFalse(a.exists())
        files.sweep(); assertTrue(b.exists())
        files.sweep(System.currentTimeMillis() + KeyFiles.LIFE_MS); assertFalse(b.exists())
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

    private fun JSONObject.toMap(): Map<String, Any?> = keys().asSequence().associateWith { get(it) }

    /** Reads the private file of an answer, as mtty-key does. */
    private fun handed(o: JSONObject) = File(linux, o.getString("path")).run { JSONObject(readText()).also { delete() } }

    @Test fun agentsGetNamesAndSignaturesAndCommandsGetValues() {
        vault.add("TOKEN", false, secret); vault.add("phone", true, SshKeys.create("p"))
        val store = byteArrayOf(0, 1, 2, -1)
        vault.put(KeyDraft("App", "signing", listOf(KeyField("Keystore file", "KEYSTORE_FILE", file = "a.jks") to store, KeyField("Alias", "KEY_ALIAS", secret = false) to "it's \"up\"\n\$HOME".toByteArray())))
        val list = ask("list")!!.getJSONArray("keys")
        assertEquals(setOf("name", "service", "fields", "ask", "ssh"), list.getJSONObject(0).keys().asSequence().toSet())
        assertTrue(list.getJSONObject(1).getBoolean("ssh") && list.getJSONObject(1).getJSONArray("fields").length() == 0)
        assertEquals("""{"label":"Alias","var":"KEY_ALIAS","secret":false,"file":false}""".let(::JSONObject).toMap(), list.getJSONObject(2).getJSONArray("fields").getJSONObject(1).toMap())
        val keys = handed(ask("run", "names" to JSONArray(listOf("TOKEN", "App", "TOKEN")), "command" to "x")!!).getJSONArray("keys")
        assertEquals(2, keys.length())
        assertEquals(mapOf("var" to "TOKEN", "value" to secret, "secret" to true), keys.getJSONObject(0).getJSONArray("fields").getJSONObject(0).toMap())
        val app = keys.getJSONObject(1).getJSONArray("fields")
        assertEquals(mapOf("var" to "KEYSTORE_FILE", "file" to "a.jks", "data" to Base64.getEncoder().encodeToString(store), "secret" to true), app.getJSONObject(0).toMap())
        assertEquals("it's \"up\"\n\$HOME", app.getJSONObject(1).getString("value"))
        for (names in listOf(listOf("phone"), listOf("TOKEN", "nothing"), emptyList())) assertFalse(ask("run", "names" to JSONArray(names))!!.getBoolean("ok"))
        val blob = ask("ssh-list")!!.getJSONArray("blobs").getJSONObject(0)
        assertEquals("phone", blob.getString("comment"))
        val data = "hello".toByteArray()
        val signed = ask("ssh-sign", "blob" to blob.getString("blob"), "data" to Base64.getEncoder().encodeToString(data), "flags" to 0)!!
        assertArrayEquals(SshKeys.parse(vault.secret("phone")).sign(data, 0), Base64.getDecoder().decode(signed.getString("signature")))
        for (bad in listOf(ask("ssh-sign", "blob" to "AAAA", "data" to ""), ask("ssh-sign", "blob" to blob.getString("blob"), "data" to "%%%"), ask("other"), ask("use", "name" to "TOKEN"))) assertFalse(bad!!.getBoolean("ok"))
        assertTrue(answers.none { secret in it.toString() || "PRIVATE" in it.toString() })
    }

    @Test fun runFindsAKeyByAnotherNameOnlyWhenOneFits() {
        fun put(name: String) = vault.put(KeyDraft(name, "github", listOf(KeyField("Token", "GITHUB_TOKEN") to name.toByteArray())))
        put("GitHub - Token")
        fun run(vararg n: String) = ask("run", "names" to JSONArray(n.toList()), "direct" to true)!!
        fun found(vararg n: String) = handed(run(*n)).getJSONArray("keys").let { a -> List(a.length()) { a.getJSONObject(it).getString("name") } }
        for (n in listOf("github - token", "github", "GITHUB_TOKEN")) assertEquals(listOf("GitHub - Token"), found(n))
        assertEquals(listOf("GitHub - Token"), found("github", "GitHub - Token"))
        put("Work")
        for (n in listOf("github", "GITHUB_TOKEN")) assertFalse(run(n).getBoolean("ok"))
        assertEquals(listOf("Work"), found("work"))
        put("WORK")
        assertEquals(listOf("Work"), found("Work"))
        assertFalse(run("work").getBoolean("ok"))
    }

    @Test fun gitGetsALoginForItsHostOnly() {
        fun put(name: String, service: String, vararg v: Triple<String, Boolean, String>) = vault.put(KeyDraft(name, service, v.map { (n, s, t) -> KeyField(n, n, s) to t.toByteArray() }))
        put("Hub", "github", Triple("GITHUB_TOKEN", true, "hub-token"))
        put("Own", "gitlab", Triple("GITLAB_TOKEN", true, "own-token"), Triple("GITLAB_HOST", false, "https://Git.Home.lan:8443/"))
        put("Site", "login", Triple("LOGIN_URL", false, "https://code.example.com/team"), Triple("LOGIN_USER", false, "bob"), Triple("LOGIN_PASSWORD", true, "pw"))
        put("DB", "database", Triple("DB_HOST", false, "db.example.com"), Triple("DB_USER", false, "bob"), Triple("DB_PASSWORD", true, "pw2"))
        fun login(host: String) = ask("git", "host" to host)!!.let { if (it.getBoolean("ok")) handed(it).toMap() else null }
        assertEquals(mapOf("user" to "x-access-token", "password" to "hub-token"), login("github.com"))
        assertEquals(mapOf("user" to "oauth2", "password" to "own-token"), login("git.home.lan:8443"))
        assertEquals(mapOf("user" to "bob", "password" to "pw"), login("code.example.com"))
        // Its own server only, no kind that is no login for git, and no host that only looks like one.
        for (host in listOf("gitlab.com", "db.example.com", "git.home.lan", "github.com.evil.org", "evil.org", "")) assertNull(host, login(host))
        vault.setAsk(vault.find("Hub")!!.added, true)
        assertNull(ask("git", "host" to "github.com"))
        assertTrue("github.com" in desk.asks.value.single().why)
    }

    @Test fun askEachTimeShowsTheCommandAndWaitsForAYes() {
        vault.add("TOKEN", false, secret, ask = true)
        fun run(command: String = "x") = ask("run", "names" to JSONArray(listOf("TOKEN")), "command" to command)
        assertNull(run("curl\u202e https://a\n  rm -rf x"))
        val a = desk.asks.value.single()
        assertNull(a.form)
        assertEquals("curl\uFFFD https://a ⏎ rm -rf x", a.command)
        assertTrue(KeyDesk.commandWords("y".repeat(500)).endsWith("(cut)"))
        assertEquals("gitlab.example.com", KeyDesk.hostOf("https://gitlab.example.com?foo=bar"))
        assertEquals("gitlab.example.com", KeyDesk.hostOf("https://gitlab.example.com#frag"))
        assertEquals("gitlab.example.com:8443", KeyDesk.hostOf("https://user@gitlab.example.com:8443?a=b@c"))
        assertNull(File(linux, KeyFiles.FOLDER).list())
        desk.allow(a); desk.allow(a); desk.refuse(a) // the first tap counts
        assertEquals(1, answers.size)
        assertTrue(File(linux, answers.last().getString("path")).isFile)
        assertNull(run())
        desk.refuse(desk.asks.value.single())
        assertFalse(answers.last().getBoolean("ok"))
        // The link went: no late answer reaches a new mttyd.
        assertNull(run())
        val old = desk.asks.value.single()
        desk.drop(); desk.allow(old)
        assertEquals(2, answers.size)
    }

    private fun filled(a: KeyAsk, vararg v: String) = KeyDraft(a.form!!.name, a.form!!.service, a.form!!.fields.zip(v.toList()) { (f, _), t -> f to t.toByteArray() })

    @Test fun anAgentAsksForAKey() {
        assertNull(ask("ask", "name" to "MY]\nTOKEN", "why" to "to\u202e push\n" + "x".repeat(900)))
        val a = desk.asks.value.single()
        assertEquals("MY TOKEN", a.name)
        assertTrue(a.why.startsWith("to push x") && a.why.length <= 301)
        desk.allow(a); assertEquals(0, answers.size) // a yes gives no key
        desk.give(a, filled(a, secret), keep = false)
        // The answer has the name alone: no path, no value.
        assertEquals(mapOf("t" to "key-answer", "req" to a.req, "ok" to true, "name" to "MY TOKEN"), answers.last().toMap())
        assertFalse(file.exists()); assertEquals(secret, vault.secret("MY TOKEN"))
        ask("ask", "name" to "T"); desk.asks.value.single().let { desk.give(it, filled(it, "another value"), keep = true) }
        assertEquals("another value", KeyVault(file, phone).secret("T"))
        repeat(8) { assertNull(ask("ask", "name" to "x$it")) }
        assertFalse(ask("ask", "name" to "x9")!!.getBoolean("ok"))
        assertEquals("a b", plainWords(" a\u0007b ", 9))
    }

    @Test fun theLabelsOfAnAgentStayLabels() {
        fun form(vararg labels: String) = ask("ask", "name" to "X", "fields" to JSONArray(labels.toList())).let { desk.asks.value.last().form!! }
        val f = form("../../etc/passwd", "PATH", "a'; rm -rf ~ #", "Пароль", "Пароль", "User\u202e\nname " + "x".repeat(200), "LD_PRELOAD").fields.map { it.first }
        assertEquals(listOf("ETC_PASSWD", "KEY_PATH", "A_RM_RF", "KEY", "KEY_2"), f.take(5).map { it.variable })
        assertTrue(f.all { variableProblem(it.variable) == null && it.label.length <= 41 && it.label.none { c -> c < ' ' || c == '\u202e' } && it.file == null })
        assertEquals(12, form(*Array(40) { "l$it" }).fields.size)
        assertEquals("aws", form("AWS").service)
        assertEquals("aws", form("AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY").service)
    }

    @Test fun aPastedKeyLeavesTheMessage() {
        val ssh = SshKeys.create("p").trim()
        val draft = "use $secret and\n$ssh"
        fun out(keep: Boolean) = desk.takeOut(listOf(PastedKey("TOKEN", secret), PastedKey("SSH_KEY", ssh, ssh = true)), keep).fold(draft) { t, (s, w) -> t.replace(s, w) }
        assertEquals("use [key TOKEN] and\n[key SSH_KEY]", out(false))
        assertFalse(file.exists())
        assertEquals("use [key TOKEN] and\n[key SSH_KEY]", out(true))
        assertEquals(listOf("TOKEN", "SSH_KEY"), KeyVault(file, phone).keys.value.map { it.name })
    }

    @Test fun manyKeysComeInAtOnce() {
        val v = KeyVault(file, phone)
        v.add("A", false, secret)
        fun d(name: String, value: String, ssh: Boolean = false) = KeyDraft(name, if (ssh) "ssh" else "other", listOf((if (ssh) KeyField("Private key", KeyField.SSH) else KeyField("Key", "KEY")) to value.toByteArray()))
        val ssh = SshKeys.create("s")
        // One that is here, one twice, a bad SSH key, and a name that is taken.
        assertEquals(3 to 1, v.putAll(listOf(d("Copy", secret), d("B", "two"), d("B2", "two"), d("Bad", "no key", ssh = true), d("A", "three"), d("S", ssh, ssh = true), d("S2", ssh, ssh = true))))
        assertEquals(listOf("A", "B", "A-2", "S"), KeyVault(file, phone).keys.value.map { it.name })
        assertEquals(4, v.keys.value.map { it.added }.toSet().size)
    }

    @Test fun aFileOfLinuxIsRead() {
        File(linux, "root/.ssh").mkdirs()
        File(linux, "root/.ssh/id_ed25519").writeText(SshKeys.create("me@phone"))
        val d = desk.readLinux("~/.ssh/id_ed25519", listOf("me@phone", "ssh-ed25519")).single()
        assertEquals("me@phone" to "ssh", d.name to d.service)
        assertThrows(KeyError::class.java) { desk.readLinux("/root/../x", emptyList()) }
        assertThrows(KeyError::class.java) { desk.readLinux("~/.ssh", emptyList()) }
        File(linux, "root/big").writeBytes(ByteArray(1024 * 1024 + 1))
        assertThrows(KeyError::class.java) { desk.readLinux("/root/big", emptyList()) }
    }

    @Test fun backupImportSkipsDoublesWith300KeysAndRestartReadsAll() {
        val v = KeyVault(file, phone)
        val drafts = (0 until 300).map { i ->
            KeyDraft("K$i", "other", listOf(KeyField("Key", "KEY") to "secret-value-$i".toByteArray()))
        }
        assertEquals(0 to 0, v.putAll(drafts))
        // Restart after save reads all 300 keys.
        val restarted = KeyVault(file, phone)
        assertEquals(300, restarted.keys.value.size)
        assertEquals("secret-value-0", restarted.secret("K0"))
        assertEquals("secret-value-299", restarted.secret("K299"))

        val pw = "backup-pass-300".toCharArray()
        val data = restarted.export(pw)!!
        val otherFile = File(tmp.root, "other-300.json")
        val otherPhone = Phone()
        val other = KeyVault(otherFile, otherPhone)
        other.import(data, pw)
        assertEquals(300, other.keys.value.size)

        val t0 = System.nanoTime()
        other.import(data, pw)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(300, other.keys.value.size)
        assertTrue("re-import of 300 doubles took ${ms}ms", ms < 5_000)
        assertEquals(300, KeyVault(otherFile, otherPhone).keys.value.size)
    }

    @Test fun aKeyThatIsHereTakesAskAndTheNoteOfTheForm() {
        val v = KeyVault(file, phone)
        fun put(ask: Boolean, note: String) = v.put(KeyDraft("TOKEN", "other", listOf(KeyField("Key", "KEY") to "one".toByteArray()), note, ask))
        put(false, "")
        assertEquals("TOKEN", put(true, "for CI"))
        val again = KeyVault(file, phone)
        assertTrue(again.keys.value.single().ask)
        assertEquals("for CI", again.open("TOKEN").note); assertEquals("one", again.secret("TOKEN"))
        put(false, "other") // it never takes a question or a note away
        assertTrue(v.keys.value.single().ask); assertEquals("for CI", v.open("TOKEN").note)
    }

    @Test fun aSecondBrokenFileKeepsTheFirst() {
        for (text in listOf("first {", "second {")) { file.writeText(text); assertEquals(0, KeyVault(file, phone).keys.value.size) }
        assertEquals("first {" to "second {", File(tmp.root, "keys.json.broken").readText() to File(tmp.root, "keys.json.broken-2").readText())
    }

    /** The key store of the phone is slow: a new key opens each other one once, and never itself. */
    @Test fun aNewKeyOpensEachOtherKeyOnce() {
        val v = KeyVault(file, phone)
        repeat(5) { v.add("KEY$it", false, "made-up-value-$it") }
        phone.opens = 0
        v.add("ONE_MORE", false, "made-up-value-x")
        assertEquals(5, phone.opens)
    }
}
