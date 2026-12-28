package com.spizganed.mtty.keys

import com.spizganed.mtty.platform.Logs
import com.spizganed.mtty.resolveInRoot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64

/**
 * One question for the user, for a card. [secret]: the agent asks for a key to type; else it wants to use the key [name] of the vault
 * ([sign]: for a signature). [from] and [why] are the words of the program: nobody proves them.
 */
class KeyAsk internal constructor(val req: Int, val secret: Boolean, val sign: Boolean, val name: String, val why: String, val from: String, val session: String, internal val work: () -> JSONObject) {
    /** Its card was on screen: it needs no alert. */
    @Volatile var seen = false
}

/**
 * Answers the `key-ask` messages of mttyd. A key with "Ask each time" and a new key wait in [asks] for the user.
 * [answer] sends a `key-answer`. A secret never goes into it: an agent gets the path of a file, SSH gets a signature.
 */
class KeyDesk(
    val vault: KeyVault, private val files: KeyFiles, private val root: () -> File?, private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO, private val answer: (JSONObject) -> Unit,
) {
    val asks = MutableStateFlow<List<KeyAsk>>(emptyList())

    /** A `key-ask` came. */
    fun take(m: JSONObject) { scope.launch(io) { reply(m.optInt("req", -1)) { start(m) } } }

    /** The answer of [work]. Null: it comes later, from a card. */
    private fun reply(req: Int, work: () -> JSONObject?) {
        val o = try { work() ?: return } catch (e: Exception) {
            // The text of another error can hold a part of a key: only its kind goes to the log.
            if (e !is KeyError) Logs.w("Keys", "a request failed: ${e.javaClass.simpleName}")
            JSONObject().put("ok", false).put("error", (e as? KeyError)?.message ?: "The key could not be used.")
        }
        answer(o.put("t", "key-answer").put("req", req))
    }

    private fun ok() = JSONObject().put("ok", true)

    private fun start(m: JSONObject): JSONObject? {
        val name = m.optString("name")
        fun card(key: StoredKey?, work: () -> JSONObject) = wait(KeyAsk(
            m.optInt("req", -1), key == null, key?.ssh == true, key?.name ?: keyName(name) ?: "key", plainWords(m.optString("why"), WHY_MAX), plainWords(m.optString("from"), FROM_MAX), m.optString("session"), work,
        ))
        return when (m.optString("what")) {
            "list" -> ok().put("keys", JSONArray(vault.keys.value.map { JSONObject().put("name", it.name).put("kind", it.kind).put("fingerprint", it.fingerprint).put("ask", it.ask) }))
            "use" -> {
                val key = vault.find(name) ?: throw KeyError("There is no key with this name. Ask for it, or list the names.")
                if (key.ssh) throw KeyError("An SSH key gives signatures only. Run ssh or git: they find it by themselves.")
                val work = { file(vault.secret(key.name)) }
                if (key.ask) card(key, work) else work()
            }
            "ask" -> card(null) { throw KeyError(NO) }
            "ssh-list" -> ok().put("blobs", JSONArray(vault.keys.value.filter { it.ssh }.map { JSONObject().put("blob", blob(it)).put("comment", it.name) }))
            "ssh-sign" -> {
                val key = vault.keys.value.firstOrNull { it.ssh && blob(it) == m.optString("blob") } ?: throw KeyError("mtty does not have this key.")
                val data = m.optString("data")
                if (data.length > DATA_MAX) throw KeyError("The request is too long.")
                val bytes = Base64.getDecoder().decode(data)
                val flags = m.optInt("flags")
                val work = { ok().put("signature", Base64.getEncoder().encodeToString(SshKeys.parse(vault.secret(key.name)).sign(bytes, flags))) }
                if (key.ask) card(key, work) else work()
            }
            else -> throw KeyError("mtty does not know this request.")
        }
    }

    /** The public key in base64, from its line. */
    private fun blob(k: StoredKey) = k.public.split(' ').getOrElse(1) { "" }

    private fun wait(a: KeyAsk): JSONObject? {
        synchronized(asks) {
            if (asks.value.size >= MOST) throw KeyError("Too many questions wait for the user.")
            asks.value += a
        }
        scope.launch(io) { delay(WAIT_MS); end(a) { throw KeyError("No answer") } }
        return null
    }

    /** Answers [a] once: the first of a tap and the timeout wins. */
    private fun end(a: KeyAsk, work: () -> JSONObject) {
        synchronized(asks) { if (a !in asks.value) return; asks.value -= a }
        reply(a.req, work)
    }

    /** The user allows the use of a kept key. */
    fun allow(a: KeyAsk) { if (!a.secret) scope.launch(io) { end(a, a.work) } }

    fun refuse(a: KeyAsk) { scope.launch(io) { end(a) { throw KeyError(NO) } } }

    /** The user typed the key that [a] asks for. */
    fun give(a: KeyAsk, secret: String, keep: Boolean) {
        scope.launch(io) { end(a) { if (keep) vault.add(a.name, ssh = false, secret); file(secret) } }
    }

    private fun file(secret: String) = ok().put("path", path(secret))

    /** A key file for an hour. It goes also when no other file is written after it. */
    private fun path(secret: String): String = files.write(secret).also { scope.launch(io) { delay(KeyFiles.LIFE_MS); files.sweep() } }

    fun sweep() = files.sweep()

    /** The link went down: mttyd forgot its questions, and a new one counts from 1 again. */
    fun drop() { synchronized(asks) { asks.value = emptyList() } }

    /** Puts each of [keys] into a file, or with [keep] into the vault. Gives the words that take the place of each secret in a message. Call it off the main thread. */
    fun takeOut(keys: List<PastedKey>, keep: Boolean): List<Pair<String, String>> = keys.map { k ->
        val name = if (keep) vault.add(k.name, k.ssh, k.secret) else k.name
        k.secret to if (keep && k.ssh) "[SSH key $name: in mtty, ssh and git find it]" else "[key $name: ${path(k.secret)}]"
    }

    /** Copies the SSH key at [path] of Linux into the vault. The caller takes [path] from the last scan. */
    fun copyIn(path: String, comment: String) {
        val file = root()?.let { resolveInRoot(it, if (path.startsWith("~/")) "root/${path.drop(2)}" else path) }?.takeIf { it.isFile && it.length() <= FILE_MAX } ?: throw KeyError("The file is not there any more.")
        val text = try { file.readText() } catch (_: java.io.IOException) { throw KeyError("The file could not be read.") }
        vault.add(comment.ifBlank { path.substringAfterLast('/') }, ssh = true, text)
    }

    companion object {
        const val WAIT_MS = 300_000L
        private const val MOST = 8
        private const val NO = "The user said no."
        private const val WHY_MAX = 300
        private const val FROM_MAX = 80
        private const val DATA_MAX = 400_000
        private const val FILE_MAX = 64L * 1024
    }
}
