package com.spizganed.mtty.keys

import com.spizganed.mtty.backup.Backup
import com.spizganed.mtty.backup.PhoneBackup
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

/** What mtty shows of a key. The secret is only in [KeyVault.secret]. [ask]: each use needs a yes. [fingerprint] and [public] are blank for an API key. */
data class StoredKey(val name: String, val ssh: Boolean, val added: Long, val fingerprint: String, val public: String, val ask: Boolean) {
    val kind get() = if (ssh) "ssh" else "api"
}

/** Encrypts the secrets of the vault. */
interface Sealer {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/** With a key that never leaves the Android key store. */
object PhoneSealer : Sealer {
    private const val ALIAS = "keys"
    private const val IV = 12
    private fun aes(mode: Int, iv: GCMParameterSpec?) = Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, PhoneBackup.storeKey(ALIAS), iv) }
    override fun seal(plain: ByteArray): ByteArray = aes(Cipher.ENCRYPT_MODE, null).let { it.iv + it.doFinal(plain) }
    override fun open(sealed: ByteArray): ByteArray = aes(Cipher.DECRYPT_MODE, GCMParameterSpec(128, sealed, 0, IV)).doFinal(sealed, IV, sealed.size - IV)
}

/** The keys that the user keeps in mtty: [file] has their names in clear and their secrets encrypted by [sealer]. */
class KeyVault(private val file: File, private val sealer: Sealer) {
    companion object { const val FILE = "keys.json" }

    private class Entry(val key: StoredKey, val sealed: ByteArray)

    private var entries = load()
    val keys = MutableStateFlow(entries.map { it.key })

    private fun load(): List<Entry> {
        if (!file.isFile) return emptyList()
        return try {
            val a = JSONObject(file.readText()).getJSONArray("keys")
            List(a.length()) { i -> a.getJSONObject(i).let { Entry(read(it), Base64.getDecoder().decode(it.getString("secret"))) } }
        } catch (_: Exception) {
            // The next save must not write over a file that cannot be read.
            file.renameTo(File(file.path + ".broken"))
            emptyList()
        }
    }

    private fun read(o: JSONObject) = StoredKey(o.getString("name"), o.getString("kind") == "ssh", o.optLong("added"), o.optString("fingerprint"), o.optString("public"), o.optBoolean("ask"))
    private fun json(k: StoredKey, secret: ByteArray) = JSONObject().put("name", k.name).put("kind", k.kind).put("added", k.added)
        .put("fingerprint", k.fingerprint).put("public", k.public).put("ask", k.ask).put("secret", Base64.getEncoder().encodeToString(secret))

    /** Writes [next] in one step, then takes it over. */
    private fun save(next: List<Entry>) {
        val part = File(file.path + ".part")
        part.writeText(JSONObject().put("keys", JSONArray(next.map { json(it.key, it.sealed) })).toString())
        java.nio.file.Files.move(part.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        entries = next
        keys.value = next.map { it.key }
    }

    /** A free name for [wanted]: "TOKEN", then "TOKEN-2". */
    private fun free(wanted: String, among: List<Entry> = entries) = generateSequence(1) { it + 1 }.map { if (it == 1) wanted else "$wanted-$it" }.first { n -> among.none { it.key.name == n } }

    /** Keeps [secret], and gives the name it got: a taken name gets a number, and a key that is here already keeps its name. An SSH key is read and proven first. */
    @Synchronized fun add(name: String, ssh: Boolean, secret: String, ask: Boolean = false): String {
        val clean = keyName(name) ?: throw KeyError("Type a name first.")
        if (secret.isBlank()) throw KeyError("Type the key first.")
        val key = if (ssh) SshKeys.parse(secret, check = true) else null
        entries.firstOrNull { it.key.ssh == ssh && if (key != null) it.key.fingerprint == key.fingerprint else open(it) == secret }?.let { return it.key.name }
        // The page knows a key by its time: no two have the same one.
        val added = maxOf(System.currentTimeMillis(), (entries.maxOfOrNull { it.key.added } ?: 0) + 1)
        val stored = StoredKey(free(clean), ssh, added, key?.fingerprint.orEmpty(), key?.publicLine(clean).orEmpty(), ask)
        save(entries + Entry(stored, seal(secret)))
        return stored.name
    }

    private fun seal(secret: String) = try { sealer.seal(secret.toByteArray()) } catch (_: Exception) { throw KeyError("The key store of this phone did not take the key.") }

    fun find(name: String) = keys.value.firstOrNull { it.name == name }

    @Synchronized fun secret(name: String): String {
        val e = entries.firstOrNull { it.key.name == name } ?: throw KeyError("There is no key with this name.")
        return open(e) ?: throw KeyError("This phone cannot open the key any more. Add it again.")
    }

    private fun open(e: Entry): String? = try { String(sealer.open(e.sealed)) } catch (_: Exception) { null }

    @Synchronized fun remove(name: String) = save(entries.filter { it.key.name != name })

    @Synchronized fun setAsk(name: String, on: Boolean) = change(name) { it.copy(ask = on) }

    @Synchronized fun rename(name: String, to: String) {
        val clean = keyName(to) ?: throw KeyError("Type a name first.")
        if (clean == name) return
        if (find(clean) != null) throw KeyError("Another key has this name.")
        change(name) { it.copy(name = clean) }
    }

    private fun change(name: String, how: (StoredKey) -> StoredKey) = save(entries.map { if (it.key.name == name) Entry(how(it.key), it.sealed) else it })

    /** All keys, encrypted under [password], for a backup. Null: there is none, or the backup has no password. A key that this phone cannot open is left out. */
    @Synchronized fun export(password: CharArray?): ByteArray? {
        if (password == null) return null
        val all = entries.mapNotNull { e -> open(e)?.let { json(e.key, it.toByteArray()) } }
        if (all.isEmpty()) return null
        return ByteArrayOutputStream().also { out -> Backup.Encrypt(out, password).use { it.write(JSONArray(all).toString().toByteArray()) } }.toByteArray()
    }

    /** Adds the keys of [export]. One that is here already is skipped. One with a taken name and another secret gets a number: nothing is written over. */
    @Synchronized fun import(data: ByteArray, password: CharArray) {
        val next = entries.toMutableList()
        try {
            val a = JSONArray(String(Backup.Decrypt(data.inputStream(), password).readBytes()))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val key = read(o)
                val secret = String(Base64.getDecoder().decode(o.getString("secret")))
                if (next.any { it.key.ssh == key.ssh && open(it) == secret }) continue
                next += Entry(key.copy(name = free(keyName(key.name) ?: "key", next)), seal(secret))
            }
        } catch (e: KeyError) { throw e } catch (_: Exception) { throw KeyError("The keys in the backup could not be read.") }
        if (next.size != entries.size) save(next)
    }
}

private val NOT_IN_NAME = Regex("""[\p{C}\[\]`]+""")
private const val NAME_MAX = 64

/** [text] as the name of a key: one line with no sign that ends the "[key name: path]" of a message. Null: nothing is left. */
internal fun keyName(text: String): String? = text.replace(NOT_IN_NAME, " ").trim().replace(Regex("""\s+"""), " ").take(NAME_MAX).trim().ifEmpty { null }

/** Words of a program for a card: with no control signs and no signs that turn the reading direction, cut to [max]. */
internal fun plainWords(text: String, max: Int): String = text.replace(Regex("""[\p{C}\s]+"""), " ").trim().let { if (it.length > max) it.take(max).trimEnd() + "…" else it }
