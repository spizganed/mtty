package com.spizganed.mtty.keys

import com.spizganed.mtty.platform.Logs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/** What the page of the PC [pc] wants with [key], for a card on the phone: [title] says it. [pc] is the name of its pairing. */
class PcAsk internal constructor(val req: Int, internal val tag: String, val pc: String, val key: StoredKey, val title: String, internal val work: () -> JSONObject) {
    /** Its card was on screen: it needs no alert. */
    @Volatile var seen = false
}

/**
 * Answers the `key-ask` messages of mttyd that come from the page of a paired PC (`pc-…`). Names and clear values go out at once. A secret value,
 * Remove, the end of "Ask each time" and a change that lets a kept secret go elsewhere wait in [asks] until the user allows them behind the screen lock.
 * One yes is one answer: it names the question ([PcAsk.req] and the random [PcAsk.tag]), and mttyd gives it to the link that asked.
 */
class PcKeys(private val desk: KeyDesk, private val scope: CoroutineScope, private val io: CoroutineDispatcher = inOrder, private val answer: (JSONObject) -> Unit) {
    val asks = MutableStateFlow<List<PcAsk>>(emptyList())
    private val vault get() = desk.vault

    fun take(m: JSONObject) {
        scope.launch(io) {
            if (m.optString("what") == "pc-gone") synchronized(asks) { asks.value = asks.value.filterNot { it.req == m.optInt("gone") && it.tag == m.optString("tag") } }
            else reply(m.optInt("req", -1), m.optString("tag")) { start(m) }
        }
    }

    /** The answer of [work]. Null: it comes later, from a card. */
    private fun reply(req: Int, tag: String, work: () -> JSONObject?) {
        val o = try { work() ?: return } catch (e: Exception) {
            // The text of another error can hold a part of a key: only its kind goes to the log.
            if (e !is KeyError) Logs.w("Keys", "a request of a PC failed: ${e.javaClass.simpleName}")
            JSONObject().put("ok", false).put("error", (e as? KeyError)?.message ?: if (e is java.io.IOException) "The key could not be saved. Is the phone full?" else "The key could not be used.")
        }
        answer(o.put("t", "key-answer").put("req", req).put("tag", tag))
    }

    private fun ok() = JSONObject().put("ok", true)
    private fun saved(added: Long?) = ok().put("key", added ?: 0L)

    private fun start(m: JSONObject): JSONObject? {
        vault.sweep()
        return when (m.optString("what")) {
            "pc-list" -> ok().put("keys", JSONArray(vault.keys.value.map { row(it) })).put("asks", JSONArray(desk.asks.value.map { row(it) }))
            "pc-kinds" -> ok().put("kinds", JSONArray(KeyKinds.all.map { k -> JSONObject().put("id", k.id).put("title", k.title).put("icon", k.icon).put("words", k.words).put("fields", JSONArray(k.fields.map { row(it) })) }))
            "pc-open" -> {
                val k = key(m)
                val c = vault.open(k.name)
                ok().put("note", c.note).put("public", k.public).put("fingerprint", k.fingerprint).put("fields", JSONArray(k.fields.mapIndexed { i, f ->
                    row(f).apply { if (f.file != null) put("file", f.file).put("size", c.values[i].size) else if (!f.secret) put("value", String(c.values[i])) }
                }))
            }
            "pc-read" -> ok().put("draft", read(m.optString("text")) ?: JSONObject.NULL)
            "pc-add" -> saved(vault.find(vault.put(draft(m, null, null)))?.added)
            "pc-edit" -> {
                val k = key(m)
                val work = { vault.replace(k.added, draft(m, k, vault.open(k.name))); saved(k.added) }
                val old = vault.open(k.name)
                if (loosens(k, old, draft(m, k, old), kept(m, k))) wait(m, k, "Change ${k.name}?", work) else work()
            }
            "pc-show" -> {
                val k = key(m)
                val i = m.optInt("field", -1)
                val f = k.fields.getOrNull(i) ?: throw KeyError("This key has no such field.")
                if (f.file != null) throw KeyError("A file stays on the phone.")
                wait(m, k, "Show ${f.label} of ${k.name}?") { ok().put("value", String(vault.open(k.name).values[i])) }
            }
            "pc-remove" -> { val k = key(m); wait(m, k, "Remove ${k.name}?") { vault.remove(k.added); ok() } }
            "pc-ask" -> {
                val k = key(m)
                if (m.optBoolean("on")) { vault.setAsk(k.added, true); ok() }
                else if (!k.ask) ok()
                else wait(m, k, "Use ${k.name} without asking?") { vault.setAsk(k.added, false); ok() }
            }
            "pc-give" -> {
                val a = question(m).takeIf { it.form != null } ?: throw KeyError("Confirm this on the phone.")
                val form = a.form!!
                val given = m.optJSONArray("fields") ?: JSONArray()
                val fields = form.fields.mapIndexed { i, (f, _) -> given.optJSONObject(i)?.let { o -> (if (f.file != null) f.copy(file = o.optString("file")) else f) to (value(o) ?: ByteArray(0)) } ?: (f to ByteArray(0)) }
                desk.giveNow(a, KeyDraft(form.name, form.service, fields, form.note, form.ask), m.optBoolean("keep"))
                ok()
            }
            "pc-refuse" -> { desk.refuse(question(m)); ok() }
            else -> throw KeyError("mtty does not know this request.")
        }
    }

    // What a list says: never a value.
    private fun row(k: StoredKey) = JSONObject().put("key", k.added).put("name", k.name).put("service", k.service).put("ask", k.ask).put("ssh", k.ssh).put("now", k.until != null).put("fields", JSONArray(k.fields.map { row(it) }))
    private fun row(f: KeyField) = JSONObject().put("label", f.label).put("var", f.variable).put("secret", f.secret).apply { if (f.file != null) put("file", "") }
    private fun row(a: KeyAsk) = JSONObject().put("question", a.req).put("name", a.name).put("why", a.why).put("from", a.from).put("session", a.session).put("sign", a.sign).put("form", a.form != null)
        .put("command", a.command.orEmpty()).put("fields", JSONArray(a.form?.fields.orEmpty().map { row(it.first) }))
        .put("service", a.form?.service ?: if (a.sign) KeyKinds.SSH else (vault.find(a.name) ?: vault.find(a.name.substringBefore(", ")))?.service ?: KeyKinds.OTHER)
        .apply { a.staysInMtty?.let { put("stays", it) } }

    private fun key(m: JSONObject) = vault.keys.value.firstOrNull { it.added == m.optLong("key", -1) } ?: throw KeyError("This key is gone.")
    /** The number alone is not enough: a new mttyd counts from 1 again. */
    private fun question(m: JSONObject) = desk.asks.value.firstOrNull { it.req == m.optInt("question", -1) && it.name == m.optString("name") } ?: throw KeyError("This question is over.")

    /** A new value of a field, or null. */
    private fun value(f: JSONObject): ByteArray? = when {
        f.has("data") -> try { Base64.getDecoder().decode(f.getString("data")) } catch (_: IllegalArgumentException) { throw KeyError("The file could not be read.") }
        f.has("value") -> f.optString("value").trim().toByteArray()
        else -> null
    }

    private fun fields(m: JSONObject): List<JSONObject>? = m.optJSONArray("fields")?.let { a ->
        if (a.length() > KeyVault.FIELDS_MAX) throw KeyError("A key has at most ${KeyVault.FIELDS_MAX} fields.")
        List(a.length()) { a.optJSONObject(it) ?: JSONObject() }
    }

    /** The place in [k] of the field that [f] was, or null for a new one. */
    private fun was(f: JSONObject, k: StoredKey?) = f.optInt("old", -1).takeIf { k != null && it in k.fields.indices }

    /** For each field of the change [m]: the field of [k] whose value it keeps, or null. */
    private fun kept(m: JSONObject, k: StoredKey): List<Int?> = fields(m)?.map { f -> was(f, k).takeIf { !f.has("data") && !f.has("value") } } ?: k.fields.indices.toList()

    /** The entry that the form of the page gives. With [k] and [c] it is a change of that one: what [m] does not name stays. */
    private fun draft(m: JSONObject, k: StoredKey?, c: KeyContents?): KeyDraft {
        val name = if (m.has("name") || k == null) m.optString("name") else k.name
        val fields = fields(m)?.map { f ->
            val old = was(f, k)
            val file = if (f.has("file") && !f.isNull("file")) f.optString("file") else null
            val field = KeyField(f.optString("label").trim(), f.optString("var"), f.optBoolean("secret", true), file)
            field to (value(f) ?: when {
                field.ssh && f.optBoolean("create") -> SshKeys.create(name.trim()).toByteArray()
                // A text that becomes a file starts empty, as in the form of the app.
                old != null && (k!!.fields[old].file != null) == (file != null) -> c!!.values[old]
                else -> ByteArray(0)
            })
        } ?: k?.fields?.zip(c!!.values).orEmpty()
        return KeyDraft(name, if (m.has("service") || k == null) KeyKinds.of(m.optString("service")).id else k.service, fields, if (m.has("note") || c == null) m.optString("note") else c.note, if (m.has("ask") || k == null) m.optBoolean("ask") else k.ask)
    }

    /** Puts a question on the phone. [work] runs once, after a yes, and only while [k] is still as it was. */
    private fun wait(m: JSONObject, k: StoredKey, title: String, work: () -> JSONObject): JSONObject? {
        val a = PcAsk(m.optInt("req", -1), m.optString("tag"), plainWords(m.optString("pc"), PC_MAX).ifEmpty { "PC" }, k, title) {
            if (vault.keys.value.none { it == k }) throw KeyError("The key changed. Try again.")
            work()
        }
        synchronized(asks) {
            if (asks.value.size >= MOST) throw KeyError("Too many questions wait on the phone.")
            asks.value += a
        }
        answer(JSONObject().put("t", "key-answer").put("req", a.req).put("tag", a.tag).put("wait", true))
        scope.launch(io) { delay(WAIT_MS); end(a) { throw KeyError("No answer on the phone.") } }
        return null
    }

    /** Answers [a] once: the first of a tap and the timeout wins. */
    private fun end(a: PcAsk, work: () -> JSONObject) {
        synchronized(asks) { if (a !in asks.value) return; asks.value -= a }
        reply(a.req, a.tag, work)
    }

    /** The user allows [a]. Call it only behind the screen lock. */
    fun allow(a: PcAsk) { scope.launch(io) { end(a, a.work) } }
    fun refuse(a: PcAsk) { scope.launch(io) { end(a) { throw KeyError("The phone said no.") } } }

    /** The link went down: mttyd forgot its questions. */
    fun drop() { synchronized(asks) { asks.value = emptyList() } }

    companion object {
        const val WAIT_MS = 120_000L
        private const val MOST = 8
        private const val PC_MAX = 40
        /** One after the other: the end of a question never overtakes it. */
        @OptIn(ExperimentalCoroutinesApi::class) private val inOrder = Dispatchers.IO.limitedParallelism(1)
        private val ADDRESS = listOf("URL", "HOST", "ADDRESS", "ENDPOINT")

        /**
         * True when the change of [k] to [d] makes a kept secret less safe or loses a value: no question before a use any more, a secret that shows in clear, a field that
         * goes, or another service, address or variable, which say where mtty sends the secret. [kept]: for each field of [d] the old one whose value it keeps.
         */
        internal fun loosens(k: StoredKey, c: KeyContents, d: KeyDraft, kept: List<Int?>): Boolean {
            fun aim(service: String, fields: List<Pair<KeyField, ByteArray>>) = service to fields.filter { (f, v) -> !f.secret && f.file == null && v.isNotEmpty() && ADDRESS.any { f.variable.endsWith(it) } }.map { (f, v) -> f.variable to String(v) }
            val secrets = kept.withIndex().filter { (_, old) -> old != null && k.fields[old].secret }
            return k.ask && !d.ask ||
                // A secret or a file that gets another value is gone for good, like one that is removed.
                k.fields.indices.any { i -> (k.fields[i].secret || k.fields[i].file != null) && c.values[i].isNotEmpty() && i !in kept } ||
                k.fields.indices.any { i -> d.fields.indices.none { at -> d.fields[at].let { (f, v) -> v.isNotEmpty() && (kept[at] == i || f.variable == k.fields[i].variable) } } } ||
                secrets.any { (i, old) -> d.fields[i].let { (f, v) -> v.isEmpty() || !f.secret || f.variable != k.fields[old!!].variable } } ||
                secrets.isNotEmpty() && aim(k.service, k.fields.zip(c.values)) != aim(d.service, d.fields)
        }

        /**
         * What a paste on the page is, as [KeyReader.paste] reads it, or null. The page has the text: it gets only where each value stands in it ([String] offsets).
         */
        internal fun read(text: String): JSONObject? {
            val d = KeyReader.paste(text) ?: return null
            return JSONObject().put("name", d.name).put("service", d.service).put("fields", JSONArray(d.fields.map { (f, v) ->
                val s = String(v)
                val at = text.indexOf(s).takeIf { it >= 0 } ?: return null
                JSONObject().put("label", f.label).put("var", f.variable).put("secret", f.secret).put("at", at).put("length", s.length).apply { if (f.file != null) put("file", f.file) }
            }))
        }
    }
}
