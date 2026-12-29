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
 * One question for the user, for a card. [form]: the agent asks for a key to type, with these fields; else (null) it wants to use the keys
 * [name] of the vault: for [command], or for a signature ([sign]). [from], [why] and the labels are the words of the program: nobody proves them.
 */
class KeyAsk internal constructor(
    val req: Int, val name: String, val why: String, val from: String, val session: String,
    val form: KeyDraft? = null, val sign: Boolean = false, val command: String? = null, val staysInMtty: Boolean? = null, internal val work: () -> JSONObject,
) {
    /** Its card was on screen: it needs no alert. */
    @Volatile var seen = false
}

/**
 * Answers the `key-ask` messages of mttyd. A key with "Ask each time" and a new key wait in [asks] for the user.
 * [answer] sends a `key-answer`. A secret never goes into it, but for [providers]: SSH gets a signature, and `mtty-key run` and the credential helper of git get
 * the path of a file that they delete as they read it. mttyd never tells an agent that path.
 */
class KeyDesk(
    val vault: KeyVault, private val files: KeyFiles, private val root: () -> File?, private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO, private val answer: (JSONObject) -> Unit,
) {
    val asks = MutableStateFlow<List<KeyAsk>>(emptyList())

    init { vault.onProviders = { take(JSONObject().put("what", "providers")) } }

    /** A `key-ask` came. The app itself asks `providers` too: at each connect and after a change. */
    fun take(m: JSONObject) {
        scope.launch(io) {
            // One after the other: mttyd must end with the newest keys.
            if (m.optString("what") == "providers") synchronized(this@KeyDesk) { reply(m.optInt("req", -1)) { providers(m.optString("saved"), m.optString("removed")) } }
            else reply(m.optInt("req", -1)) { start(m) }
        }
    }

    /**
     * The keys of the own providers for mttyd, which keeps them in memory: the one answer with secrets, and no agent gets it. "Ask each time"
     * and the switch of the agents do not count here. First each line of opencode.env goes into the vault: a new key of the form of a provider
     * ([saved]: its id), one of an older mtty, or one of a restore. mttyd takes a line out of the file only when it gets the same value here, so
     * a line that the disk does not give back stays, and works. [removed]: the id of a provider that is gone.
     */
    private fun providers(saved: String, removed: String): JSONObject {
        if (removed.isNotEmpty()) vault.removeProvider(providerVariable(removed))
        val inFile = HashSet<String>()
        fun conf(name: String) = root()?.let { resolveInRoot(it, "root/.config/mtty/$name") }?.takeIf { it.isFile && it.length() <= FILE_MAX }?.readText()
        val lines = conf("opencode.env")?.lineSequence()?.mapNotNull(PROVIDER_LINE::matchEntire)?.groupBy({ it.groupValues[1] }, { it.groupValues[2].ifEmpty { it.groupValues[3] } }).orEmpty()
        val list = if (lines.isEmpty()) null else try { conf("providers.json")?.let(::JSONObject) } catch (_: org.json.JSONException) { null }
        for ((variable, values) in lines) {
            val value = values.distinct().singleOrNull()?.toByteArray()
            val done = value != null && try {
                val id = list?.keys()?.asSequence()?.firstOrNull { providerVariable(it) == variable }
                val o = id?.let { list?.optJSONObject(it) }
                val host = hostOf(o?.optString("baseUrl").orEmpty())
                vault.putProvider(
                    variable, keyName(o?.optString("name").orEmpty()) ?: id ?: variable,
                    (KeyKinds.all.firstOrNull { host != null && host in it.hosts } ?: KeyKinds.other).id, value, keepOld = id == null || id != saved,
                )
                value.contentEquals(vault.savedProvider(variable))
            } catch (e: Exception) { Logs.w("Keys", "a provider key stays in its file: ${e.javaClass.simpleName}"); false }
            if (!done) inFile += variable
        }
        return ok().put("providers", JSONObject(vault.providers() - inFile))
    }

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
        vault.sweep()
        fun ask(name: String, why: String = m.optString("why"), form: KeyDraft? = null, sign: Boolean = false, command: String? = null, staysInMtty: Boolean? = null, work: () -> JSONObject) =
            wait(KeyAsk(m.optInt("req", -1), name, plainWords(why, WHY_MAX), plainWords(m.optString("from"), FROM_MAX), m.optString("session"), form, sign, command, staysInMtty, work))
        return when (m.optString("what")) {
            "list" -> ok().put("keys", JSONArray(vault.keys.value.map { k ->
                JSONObject().put("name", k.name).put("service", k.service).put("ask", k.ask).put("ssh", k.ssh).put("fields", JSONArray(k.fields.filter { !it.ssh }.map {
                    JSONObject().put("label", it.label).put("var", it.variable).put("secret", it.secret).put("file", it.file != null)
                }))
            }))
            "run" -> {
                val names = words(m.opt("names")).distinct().ifEmpty { throw KeyError("Name a key first.") }
                val keys = names.map { n -> named(n) ?: throw KeyError("There is no key with the name ${plainWords(n, FROM_MAX)}. List the names, or ask for it.") }.distinctBy { it.name }
                keys.firstOrNull { k -> k.fields.all { it.ssh } }?.let { throw KeyError("${it.name} is an SSH key: it gives signatures only. Run ssh or git, they find it by themselves.") }
                val direct = m.optBoolean("direct", false)
                val stays = !direct && staysInMtty(keys)
                val work = { ok().put("path", runFile(keys, direct)) }
                if (keys.any { it.ask }) ask(keys.joinToString { it.name }, command = commandWords(m.optString("command")), staysInMtty = stays, work = work) else work()
            }
            "git" -> {
                val host = m.optString("host").lowercase()
                val (key, login) = gitLogin(host) ?: throw KeyError("There is no key for this host.")
                val work = { ok().put("path", path(JSONObject().put("user", login.first).put("password", login.second))) }
                if (key.ask) ask(key.name, why = "git signs in to $host.", work = work) else work()
            }
            "ask" -> {
                val name = keyName(m.optString("name")) ?: "key"
                ask(name, form = formOf(name, words(m.opt("fields")))) { throw KeyError(NO) }
            }
            "ssh-list" -> ok().put("blobs", JSONArray(vault.keys.value.filter { it.ssh }.map { JSONObject().put("blob", blob(it)).put("comment", it.name) }))
            "ssh-sign" -> {
                val key = vault.keys.value.firstOrNull { it.ssh && blob(it) == m.optString("blob") } ?: throw KeyError("mtty does not have this key.")
                val data = m.optString("data")
                if (data.length > DATA_MAX) throw KeyError("The request is too long.")
                val bytes = Base64.getDecoder().decode(data)
                val flags = m.optInt("flags")
                val work = { ok().put("signature", Base64.getEncoder().encodeToString(vault.sshKey(key).sign(bytes, flags))) }
                if (key.ask) ask(key.name, sign = true, work = work) else work()
            }
            else -> throw KeyError("mtty does not know this request.")
        }
    }

    /** The key that a program means with [name]: its exact name, else the only one with it in another case, else the only one of this service or variable. */
    private fun named(name: String): StoredKey? = vault.find(name) ?: vault.keys.value.let { all ->
        all.filter { it.name.equals(name, ignoreCase = true) }
            .ifEmpty { all.filter { k -> k.service.equals(name, ignoreCase = true) || k.fields.any { !it.ssh && it.variable.equals(name, ignoreCase = true) } } }
            .singleOrNull()
    }

    /** A list of texts, or one text. */
    private fun words(o: Any?): List<String> = when (o) { is JSONArray -> List(o.length()) { o.optString(it) }; is String -> listOf(o); else -> emptyList() }.filter { it.isNotBlank() }

    /** A web request can carry [value] of the field [f] with no line end in it: it stays in the app. */
    private fun webOnly(f: KeyField, value: ByteArray, hosts: List<String>) = f.secret && f.file == null && hosts.isNotEmpty() && value.isNotEmpty() && value.none { it in 0..31 }

    /** No secret of [keys] goes to the command ([runFile]). */
    private fun staysInMtty(keys: List<StoredKey>): Boolean = try {
        keys.all { k -> vault.open(k.name).let { c -> val hosts = hostsFor(k, c); k.fields.indices.all { i -> k.fields[i].let { it.ssh || !it.secret || webOnly(it, c.values[i], hosts) } } } } &&
            keys.any { k -> k.fields.any { !it.ssh && it.secret } }
    } catch (_: KeyError) { false }

    /**
     * What `mtty-key run` reads: `{keys: [{name, fields: [...]}], proxy?: {url, ca}}`.
     * Secret text fields with known hosts get a placeholder and a per-run [KeyProxy] unless [direct] is true.
     */
    private fun runFile(keys: List<StoredKey>, direct: Boolean): String {
        val secrets = ArrayList<KeyProxy.Secret>()
        val jsonKeys = JSONArray(keys.map { k ->
            val c = vault.open(k.name)
            val hosts = if (direct) emptyList() else hostsFor(k, c)
            JSONObject().put("name", k.name).put("fields", JSONArray(k.fields.indices.filter { !k.fields[it].ssh }.map { i ->
                val f = k.fields[i]
                JSONObject().put("var", f.variable).put("secret", f.secret).apply {
                    if (f.file != null) {
                        put("file", f.file).put("data", Base64.getEncoder().encodeToString(c.values[i]))
                    } else {
                        val value = String(c.values[i])
                        if (webOnly(f, c.values[i], hosts)) {
                            val placeholder = KeyProxy.newPlaceholder()
                            secrets.add(KeyProxy.Secret(k.name, placeholder, value, hosts))
                            put("value", placeholder).put("placeholder", true)
                        } else {
                            put("value", value)
                        }
                    }
                }
            }))
        })
        val out = JSONObject().put("keys", jsonKeys)
        val proxy = if (secrets.isNotEmpty()) KeyProxy(secrets) else null
        if (proxy != null) out.put("proxy", JSONObject().put("url", proxy.url).put("ca", proxy.caPem))
        return try {
            path(out)
        } catch (e: Exception) {
            proxy?.close()
            throw e
        }
    }

    /** The form that an agent asks for: the labels it names, the fields of a service it names, or one field. */
    private fun formOf(name: String, labels: List<String>): KeyDraft {
        val kind = labels.singleOrNull()?.let(KeyKinds::named) ?: if (labels.isEmpty()) KeyKinds.by(listOf(variableOf(name))) ?: KeyKinds.named(name) else null
        if (kind != null && kind.id != KeyKinds.OTHER) return KeyDraft(name, kind.id, KeyReader.form(kind).fields)
        val used = ArrayList<String>()
        val fields = labels.take(ASK_FIELDS).map { l -> KeyField(plainWords(l, LABEL_MAX).ifEmpty { "Key" }, variableOf(l, used).also(used::add)) }.ifEmpty { listOf(KeyField("Key", variableOf(name))) }
        return KeyDraft(name, (KeyKinds.by(fields.map { it.variable }) ?: KeyKinds.other).id, fields.map { it to ByteArray(0) })
    }

    /** The entry for git at [host] with its user and password. Only the kinds that are a login for git; an address in the entry names its one host. */
    private fun gitLogin(host: String): Pair<StoredKey, Pair<String, String>>? = vault.keys.value.filter { it.service in GIT }.sortedBy { it.name.lowercase() }.firstNotNullOfOrNull { k ->
        val usual = GIT.getValue(k.service)
        // An entry with a fixed host is opened only for it.
        if (k.fields.none { f -> ADDRESS.any { f.variable.endsWith(it) } } && usual?.first != host) return@firstNotNullOfOrNull null
        val c = try { vault.open(k.name) } catch (_: KeyError) { return@firstNotNullOfOrNull null }
        fun value(which: (KeyField) -> Boolean) = k.fields.indexOfFirst { it.file == null && which(it) }.takeIf { it >= 0 }?.let { String(c.values[it]) }
        val own = value { f -> !f.secret && ADDRESS.any { f.variable.endsWith(it) } }?.let(::hostOf)
        if ((own ?: usual?.first) != host) return@firstNotNullOfOrNull null
        val password = value { it.secret } ?: return@firstNotNullOfOrNull null
        val user = value { !it.secret && it.variable.endsWith("USER") } ?: usual?.second ?: return@firstNotNullOfOrNull null
        if ((user + password).any { it < ' ' }) null else k to (user to password)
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
    fun allow(a: KeyAsk) { if (a.form == null) scope.launch(io) { end(a, a.work) } }

    fun refuse(a: KeyAsk) { scope.launch(io) { end(a) { throw KeyError(NO) } } }

    /** The user typed the key that [a] asks for: [d] is its form with the values. The agent gets only the name. */
    fun give(a: KeyAsk, d: KeyDraft, keep: Boolean) {
        scope.launch(io) { end(a) { ok().put("name", put(d, keep)) } }
    }

    /** As [give], for the page of a PC: a key that is no good throws, and the question stays. */
    internal fun giveNow(a: KeyAsk, d: KeyDraft, keep: Boolean) { val name = put(d, keep); end(a) { ok().put("name", name) } }

    /** Keeps [d], or with no [keep] holds it in memory for an hour. */
    private fun put(d: KeyDraft, keep: Boolean) = vault.put(d, onlyNow = !keep).also { if (!keep) later(KeyVault.ONLY_NOW_MS) { vault.sweep() } }

    private fun path(o: JSONObject): String = files.write(o.toString()).also { later(KeyFiles.LIFE_MS) { files.sweep() } }

    private fun later(ms: Long, work: () -> Unit) { scope.launch(io) { delay(ms + 1); work() } }

    fun sweep() = files.sweep()

    /** The link went down: mttyd forgot its questions, and a new one counts from 1 again. */
    fun drop() { synchronized(asks) { asks.value = emptyList() } }

    /** Keeps each of [keys], or with no [keep] holds it for an hour. Gives the words that take the place of each secret in a message. Call it off the main thread. */
    fun takeOut(keys: List<PastedKey>, keep: Boolean): List<Pair<String, String>> = keys.map { k ->
        k.secret to "[key ${vault.add(k.name, k.ssh, k.secret, onlyNow = !keep)}]"
    }.also { if (!keep) later(KeyVault.ONLY_NOW_MS) { vault.sweep() } }

    /** What the file at [path] of Linux has. The caller takes [path] and [names] from the last scan. */
    fun readLinux(path: String, names: List<String>): List<KeyDraft> {
        val file = root()?.let { resolveInRoot(it, if (path.startsWith("~/")) "root/${path.drop(2)}" else path) }?.takeIf { it.isFile } ?: throw KeyError("The file is not there any more.")
        if (file.length() > FILE_MAX) throw KeyError("The file is too big.")
        val data = try { file.readBytes() } catch (_: java.io.IOException) { throw KeyError("The file could not be read.") }
        return KeyReader.file(data, path.substringAfterLast('/'), names)
    }

    companion object {
        const val WAIT_MS = 300_000L
        private const val MOST = 8
        private const val NO = "The user said no."
        private const val WHY_MAX = 300
        private const val FROM_MAX = 80
        private const val DATA_MAX = 400_000
        private const val FILE_MAX = 1024L * 1024
        private const val LABEL_MAX = 40
        private const val ASK_FIELDS = 12
        private const val COMMAND_MAX = 500
        /** A line as mtty writes it. Any other form stays in the file. */
        private val PROVIDER_LINE = Regex("""(MTTY_KEY_[A-Z0-9_]+)=(?:'([!-&(-~]{1,300})'|([A-Za-z0-9_.:/+=@%-]{1,300}))""")
        /** As apEnvName of mttyd. */
        internal fun providerVariable(id: String) = "MTTY_KEY_" + id.uppercase(java.util.Locale.ROOT).replace('-', '_')
        private val ADDRESS = listOf("URL", "HOST", "ADDRESS")
        /** The kinds that git can sign in with: the host and the user when the entry names none. */
        private val GIT = mapOf("github" to ("github.com" to "x-access-token"), "gitlab" to ("gitlab.com" to "oauth2"), "login" to null)

        /** The host of [address], with its port when it names one. */
        internal fun hostOf(address: String) = address.trim().substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@').lowercase().ifEmpty { null }

        /** [text] for the card, with nothing hidden: a new line and a sign with no shape are shown as one, and a cut end says so. */
        internal fun commandWords(text: String) = text.take(COMMAND_MAX).trim().replace(Regex("""\s*\n\s*"""), " ⏎ ").replace(Regex("""\s+"""), " ").replace(Regex("""\p{C}"""), "\uFFFD").let {
            if (text.length >= COMMAND_MAX) it.trimEnd('…') + "… (cut)" else it
        }
    }
}
