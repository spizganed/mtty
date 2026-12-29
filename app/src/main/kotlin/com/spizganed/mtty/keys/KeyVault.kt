package com.spizganed.mtty.keys

import com.spizganed.mtty.backup.Backup
import com.spizganed.mtty.backup.PhoneBackup
import com.spizganed.mtty.platform.Logs
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

/**
 * What mtty shows of an entry with no unlock: no value, also not a clear one. [service]: a [KeyKind]. [ask]: each use needs a yes.
 * [added]: its time, no two have the same. [fingerprint] and [public] are of an SSH key, else blank. [until]: it is only in memory and goes then.
 */
data class StoredKey(val name: String, val service: String, val added: Long, val fingerprint: String, val public: String, val ask: Boolean, val fields: List<KeyField>, val until: Long? = null) {
    val ssh get() = fields.any { it.ssh }
    /** The variable of the own provider that this key is for (OpenCode, pi, Oh My Pi), or null. The first entry of a provider counts. */
    val provider: String? get() = fields.singleOrNull()?.variable?.takeIf { until == null && PROVIDER.matches(it) }
}
private val PROVIDER = Regex("MTTY_KEY_[A-Z0-9_]+")

/** The values of an entry, one for each of its fields, and its [note]. */
class KeyContents(val note: String, val values: List<ByteArray>)

/** An entry as a form gives it. */
class KeyDraft(val name: String, val service: String, val fields: List<Pair<KeyField, ByteArray>>, val note: String = "", val ask: Boolean = false)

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

/** The keys that the user keeps in mtty: [file] has their names and the names of their fields in clear, and all values encrypted by [sealer]. */
class KeyVault(private val file: File, private val sealer: Sealer) {
    companion object {
        const val FILE = "keys.json"
        /** The most bytes in one field, and the most fields. */
        const val VALUE_MAX = 256 * 1024
        const val FIELDS_MAX = 64
        /** How long an "Only now" entry stays. */
        const val ONLY_NOW_MS = 3600_000L
    }

    /** [bare]: [sealed] is the one value itself, as an earlier version wrote it, not [pack]. */
    private class Entry(val key: StoredKey, val sealed: ByteArray, val bare: Boolean)

    /** The keys of the own providers changed, also only the value of one. */
    var onProviders: () -> Unit = {}

    private var entries = load()
    val keys = MutableStateFlow(entries.map { it.key })

    private fun load(): List<Entry> {
        if (!file.isFile) return emptyList()
        return try {
            val a = JSONObject(file.readText()).getJSONArray("keys")
            List(a.length()) { read(a.getJSONObject(it)) }
        } catch (e: Exception) {
            // The next save must not write over a file that cannot be read, and the next broken one not over this one.
            val kept = generateSequence(1) { it + 1 }.map { File(file.path + ".broken" + if (it == 1) "" else "-$it") }.first { !it.exists() }
            file.renameTo(kept)
            Logs.w("Keys", "the key list cannot be read, it is now ${kept.name}", e)
            emptyList()
        }
    }

    private fun read(o: JSONObject): Entry {
        val list = o.optJSONArray("fields")
        val name = o.getString("name")
        // An entry of an earlier version: a name, a kind and one value.
        val fields = if (list != null) List(list.length()) { i -> list.getJSONObject(i).let { KeyField(it.getString("label"), it.getString("var"), it.optBoolean("secret", true), if (it.has("file")) it.getString("file") else null) } }
            else listOf(if (o.getString("kind") == "ssh") KeyKinds.of(KeyKinds.SSH).fields[0] else KeyField("Key", variableOf(name)))
        val service = o.optString("service").ifEmpty { (KeyKinds.by(fields.map { it.variable }) ?: KeyKinds.other).id }
        return Entry(StoredKey(name, service, o.optLong("added"), o.optString("fingerprint"), o.optString("public"), o.optBoolean("ask"), fields), Base64.getDecoder().decode(o.getString("secret")), list == null || o.optBoolean("bare"))
    }

    private fun json(e: Entry, secret: ByteArray) = e.key.let { k ->
        JSONObject().put("name", k.name).put("service", k.service).put("added", k.added).put("fingerprint", k.fingerprint).put("public", k.public).put("ask", k.ask)
            .put("fields", JSONArray(k.fields.map { JSONObject().put("label", it.label).put("var", it.variable).put("secret", it.secret).apply { if (it.file != null) put("file", it.file) } }))
            .put("bare", e.bare).put("secret", Base64.getEncoder().encodeToString(secret))
    }

    /** Writes [next] in one step, then takes it over. */
    private fun save(next: List<Entry>) {
        val keep = next.filter { it.key.until == null }
        if (keep != entries.filter { it.key.until == null }) {
            val part = File(file.path + ".part")
            java.io.FileOutputStream(part).use { out ->
                out.write(JSONObject().put("keys", JSONArray(keep.map { json(it, it.sealed) })).toString().toByteArray())
                out.fd.sync() // else a power loss after the rename leaves an empty file, and all keys are gone
            }
            java.nio.file.Files.move(part.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }
        val providers = next.filter { it.key.provider != null } != entries.filter { it.key.provider != null }
        entries = next
        keys.value = next.map { it.key }
        if (providers) onProviders()
    }

    /** The note and the values as one block of bytes: each part with its length before it. */
    private fun pack(c: KeyContents): ByteArray = SshKeys.wire(c.note.toByteArray(), *c.values.toTypedArray())
    private fun unpack(plain: ByteArray, bare: Boolean, count: Int): KeyContents {
        if (bare) return KeyContents("", listOf(plain))
        val r = SshKeys.Wire(plain)
        return KeyContents(r.text(), List(count) { r.string() })
    }

    /** A free name for [wanted]: "TOKEN", then "TOKEN-2". */
    private fun free(wanted: String, among: List<Entry> = entries) = generateSequence(1) { it + 1 }.map { if (it == 1) wanted else "$wanted-$it" }.first { n -> among.none { it.key.name == n } }

    /** Keeps one [secret] with no form. The names say what it is. */
    fun add(name: String, ssh: Boolean, secret: String, ask: Boolean = false, onlyNow: Boolean = false): String {
        val field = if (ssh) KeyKinds.of(KeyKinds.SSH).fields[0] else KeyField("Key", variableOf(name))
        return put(KeyDraft(name, (KeyKinds.by(listOf(field.variable)) ?: KeyKinds.other).id, listOf(field to secret.toByteArray()), ask = ask), onlyNow)
    }

    /**
     * Keeps [d], and gives the name it got: a taken name gets a number, and an entry that is here already keeps its name. An SSH key is
     * read and proven first. Fields with no value are left out. [onlyNow]: it stays in memory, for [ONLY_NOW_MS].
     */
    @Synchronized fun put(d: KeyDraft, onlyNow: Boolean = false): String {
        // The page knows a key by its time: no two have the same one.
        val added = maxOf(System.currentTimeMillis(), (entries.maxOfOrNull { it.key.added } ?: 0) + 1)
        val e = entry(d, added, (System.currentTimeMillis() + ONLY_NOW_MS).takeIf { onlyNow }) { free(it) }
        val values = d.fields.map { it.second }.filter { it.isNotEmpty() }
        entries.firstOrNull { same(it, e.key, values) }?.let { old ->
            // "Keep" for one that was only for now, and what the form adds: "Ask each time", and a note where there was none.
            val had = open(old)?.takeIf { it.note.isEmpty() && d.note.isNotBlank() }
            val key = old.key.copy(until = old.key.until.takeIf { onlyNow }, ask = old.key.ask || d.ask)
            if (had != null || key != old.key) save(entries.map { if (it !== old) it else if (had == null) Entry(key, it.sealed, it.bare) else Entry(key, seal(pack(KeyContents(d.note.trim(), had.values))), bare = false) })
            return old.key.name
        }
        save(entries + e)
        return e.key.name
    }

    /** What makes two entries [same], in one word: with many keys each is opened once, the key store of the phone is slow. */
    private fun sign(k: StoredKey, values: List<ByteArray>): String =
        if (k.ssh && k.fields.size == 1) "ssh ${k.fingerprint}"
        else k.provider.orEmpty() + (if (k.fields.size > 1) k.fields.joinToString(" ") { it.variable } else "") + "\n" + Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(SshKeys.wire(*values.toTypedArray())))

    /** The words of what the vault keeps. */
    private fun signs() = entries.filter { it.key.until == null }.mapNotNullTo(HashSet()) { e -> open(e)?.let { sign(e.key, it.values) } }

    /** Keeps all of [list] with one write, as [put] does each. Gives how many were here already, and how many are no good. */
    @Synchronized fun putAll(list: List<KeyDraft>): Pair<Int, Int> {
        val seen = signs()
        val next = entries.toMutableList()
        var added = maxOf(System.currentTimeMillis(), (entries.maxOfOrNull { it.key.added } ?: 0) + 1)
        var here = 0
        var bad = 0
        for (d in list) try {
            val e = entry(d, added, null) { free(it, next) }
            if (seen.add(sign(e.key, d.fields.map { it.second }.filter { it.isNotEmpty() }))) { next += e; added++ } else here++
        } catch (_: KeyError) { bad++ }
        if (next.size != entries.size) save(next)
        return here to bad
    }

    /** The entry [added] with the new values of [d]. */
    @Synchronized fun replace(added: Long, d: KeyDraft) {
        val old = entries.firstOrNull { it.key.added == added } ?: throw KeyError(GONE)
        val e = entry(d, added, old.key.until) { n -> if (entries.any { it.key.name == n && it !== old }) throw KeyError("Another key has this name.") else n }
        save(entries.map { if (it === old) e else it })
    }

    private fun entry(d: KeyDraft, added: Long, until: Long?, name: (String) -> String): Entry {
        val clean = keyName(d.name) ?: throw KeyError("Type a name first.")
        val fields = d.fields.filter { it.second.isNotEmpty() }
        if (fields.isEmpty()) throw KeyError("Type the key first.")
        if (fields.size > FIELDS_MAX) throw KeyError("A key has at most $FIELDS_MAX fields.")
        val names = HashSet<String>()
        val kept = fields.map { (f, v) ->
            if (!f.ssh) variableProblem(f.variable)?.let { throw KeyError(it) }
            if (!names.add(f.variable)) throw KeyError("Two fields have the variable name ${f.variable}.")
            if (v.size > VALUE_MAX) throw KeyError("A value has at most ${VALUE_MAX / 1024} KB.")
            // A NUL cannot be in a variable.
            if (f.file == null && 0.toByte() in v) throw KeyError("This value is no text. Add it as a file.")
            f.copy(label = plainWords(f.label, LABEL_MAX).ifEmpty { f.variable }, file = f.file?.let(::safeFileName))
        }
        val ssh = kept.indexOfFirst { it.ssh }.takeIf { it >= 0 }?.let { SshKeys.parse(String(fields[it].second), check = true) }
        val key = StoredKey(name(clean), d.service, added, ssh?.fingerprint.orEmpty(), ssh?.publicLine(clean).orEmpty(), d.ask, kept, until)
        return Entry(key, seal(pack(KeyContents(d.note.trim(), fields.map { it.second }))), bare = false)
    }

    /** The same key under another name: one SSH key, or the same values in the same variables. */
    private fun same(a: Entry, b: StoredKey, values: List<ByteArray>): Boolean {
        if (a.key.ssh != b.ssh || a.key.fields.size != b.fields.size || a.key.provider != b.provider) return false
        if (a.key.ssh && a.key.fields.size == 1) return a.key.fingerprint == b.fingerprint
        // One token is the same token also when its variable has another name.
        if (a.key.fields.size > 1 && a.key.fields.map { it.variable } != b.fields.map { it.variable }) return false
        val x = open(a) ?: return false
        return x.values.indices.all { x.values[it].contentEquals(values[it]) }
    }

    /**
     * Keeps [value] as the key of the own provider [variable]. Its entry keeps the name and the note that the user gave it. [keepOld]: another
     * value that it had stays as an entry behind it. One that does not open now always stays.
     */
    @Synchronized fun putProvider(variable: String, name: String, service: String, value: ByteArray, keepOld: Boolean) {
        val old = entries.firstOrNull { it.key.provider == variable }
        val had = old?.let { open(it) }
        if (had != null && had.values.single().contentEquals(value)) return
        val fresh = maxOf(System.currentTimeMillis(), (entries.maxOfOrNull { it.key.added } ?: 0) + 1)
        if (old == null) return save(entries + entry(KeyDraft(name, service, listOf(KeyField("Key", variable) to value)), fresh, null) { free(it) })
        val e = entry(KeyDraft(old.key.name, old.key.service, listOf(old.key.fields.single() to value), had?.note.orEmpty(), old.key.ask), old.key.added, null) { it }
        val behind = if (keepOld || had == null) listOf(Entry(old.key.copy(name = free(old.key.name), added = fresh), old.sealed, old.bare)) else emptyList()
        save(entries.map { if (it === old) e else it } + behind)
    }

    /** What the file itself holds for the own provider [variable], read again from the disk. Null: nothing that opens. */
    @Synchronized fun savedProvider(variable: String): ByteArray? = try {
        val a = JSONObject(file.readText()).getJSONArray("keys")
        List(a.length()) { read(a.getJSONObject(it)) }.firstOrNull { it.key.provider == variable }?.let { open(it) }?.values?.single()
    } catch (_: Exception) { null }

    /** The key of each own provider. One that does not open is left out. */
    @Synchronized fun providers(): Map<String, String> = entries.filter { it.key.provider != null }.distinctBy { it.key.provider }
        .mapNotNull { e -> open(e)?.let { e.key.provider!! to String(it.values.single()) } }.toMap()

    /** The user removed the own provider [variable]. */
    @Synchronized fun removeProvider(variable: String) { if (entries.any { it.key.provider == variable }) save(entries.filter { it.key.provider != variable }) }

    private fun seal(plain: ByteArray) = try { sealer.seal(plain) } catch (_: Exception) { throw KeyError("The key store of this phone did not take the key.") }

    fun find(name: String) = keys.value.firstOrNull { it.name == name }

    /** The values of an entry, in the order of its fields. */
    @Synchronized fun open(name: String): KeyContents =
        open(entries.firstOrNull { it.key.name == name } ?: throw KeyError(GONE)) ?: throw KeyError("This phone cannot open the key any more. Add it again.")

    private fun open(e: Entry): KeyContents? = try { unpack(sealer.open(e.sealed), e.bare, e.key.fields.size) } catch (_: Exception) { null }

    /** The private key of an SSH entry. */
    fun sshKey(k: StoredKey): SshKey = SshKeys.parse(String(open(k.name).values[k.fields.indexOfFirst { it.ssh }]))

    /** Drops the "Only now" entries whose time is over. */
    @Synchronized fun sweep(now: Long = System.currentTimeMillis()) { if (entries.any { (it.key.until ?: now + 1) <= now }) save(entries.filter { (it.key.until ?: now + 1) > now }) }

    @Synchronized fun remove(added: Long) = save(entries.filter { it.key.added != added })

    @Synchronized fun setAsk(added: Long, on: Boolean) = save(entries.map { if (it.key.added == added) Entry(it.key.copy(ask = on), it.sealed, it.bare) else it })

    /** All keys, encrypted under [password], for a backup. Null: there is none, or the backup has no password. A key that this phone cannot open is left out. */
    @Synchronized fun export(password: CharArray?): ByteArray? {
        if (password == null) return null
        val all = opened { it.until == null } ?: return null
        return ByteArrayOutputStream().also { out -> Backup.Encrypt(out, password).use { it.write(all) } }.toByteArray()
    }

    /** Only the keys of the own providers, as plain text: for a backup with no password, when the user wants it. Null: there is none. */
    @Synchronized fun exportProviders(): ByteArray? = opened { it.provider != null }

    private fun opened(which: (StoredKey) -> Boolean): ByteArray? =
        entries.filter { which(it.key) }.mapNotNull { e -> try { json(e, sealer.open(e.sealed)) } catch (_: Exception) { null } }.ifEmpty { null }?.let { JSONArray(it).toString().toByteArray() }

    /** Adds the keys of [export], or with no [password] those of [exportProviders]. One that is here already is skipped. One with a taken name and another secret gets a number: nothing is written over. */
    @Synchronized fun import(data: ByteArray, password: CharArray?) {
        val next = entries.toMutableList()
        val seen = signs()
        val times = entries.mapTo(HashSet()) { it.key.added }
        try {
            val a = JSONArray(String(if (password == null) data else Backup.Decrypt(data.inputStream(), password).readBytes()))
            for (i in 0 until a.length()) {
                val r = read(a.getJSONObject(i))
                if (!seen.add(sign(r.key, unpack(r.sealed, r.bare, r.key.fields.size).values))) continue
                val added = generateSequence(r.key.added) { it + 1 }.first(times::add)
                next += Entry(r.key.copy(name = free(keyName(r.key.name) ?: "key", next), added = added), seal(r.sealed), r.bare)
            }
        } catch (e: KeyError) { throw e } catch (_: Exception) { throw KeyError("The keys in the backup could not be read.") }
        if (next.size != entries.size) save(next)
    }
}

private const val GONE = "There is no key with this name."
private const val LABEL_MAX = 40
private val NOT_IN_NAME = Regex("""[\p{C}\[\]`]+""")
private const val NAME_MAX = 64

/** [text] as the name of a key: one line with no sign that ends the "[key name: path]" of a message. Null: nothing is left. */
internal fun keyName(text: String): String? = text.replace(NOT_IN_NAME, " ").trim().replace(Regex("""\s+"""), " ").take(NAME_MAX).trim().ifEmpty { null }

/** Words of a program for a card: with no control signs and no signs that turn the reading direction, cut to [max]. */
internal fun plainWords(text: String, max: Int): String = text.replace(Regex("""[\p{C}\s]+"""), " ").trim().let { if (it.length > max) it.take(max).trimEnd() + "…" else it }
