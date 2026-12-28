package com.spizganed.mtty.keys

import org.json.JSONException
import org.json.JSONObject

/** Reads what a person pastes or picks: a token, an `.env`, a service account, a private key, a keystore, the login files of a few tools. Pure. */
object KeyReader {
    /** The entry in a pasted [text]. Null: it has no known shape, so it is only a value. */
    fun paste(text: String): KeyDraft? {
        val t = text.trim()
        serviceAccount(t, null)?.let { return it }
        if (SshKeys.block(t) == t) return privateKey(t, null)
        config(t, null)?.let { return it }
        env(t, strict = true)?.takeIf { all -> all.all { (n, v) -> ENV_VAR.matches(n) && !v.startsWith("=") } && all.any { (n, _) -> ENV_NAME.matches(n) } }?.let { return ofEnv(it, null) }
        return keysIn(t).singleOrNull()?.second?.takeIf { it.secret == t }?.let(::ofToken)
    }

    /** The entries in a file: at least one, a file that nobody knows is one too. [names]: only these variables of an `.env` or a shell profile. */
    fun file(data: ByteArray, name: String, names: Collection<String> = emptyList()): List<KeyDraft> {
        val end = name.substringAfterLast('.', "").lowercase()
        val text = String(data).takeIf { it.toByteArray().contentEquals(data) && '\u0000' !in it }
        if (text == null || end in setOf("jks", "keystore", "p12", "pfx")) return listOf(ofFile(if (end == "p12" || end == "pfx") "certificate" else if (end == "jks" || end == "keystore") "signing" else "file", data, name))
        if (end == "p8") return listOf(ofFile("apple", data, name, mapOf("APPLE_KEY_ID" to Regex("AuthKey_([A-Z0-9]+)").find(name)?.groupValues?.get(1).orEmpty())))
        serviceAccount(text, name)?.let { return listOf(it) }
        if ("BEGIN CERTIFICATE" in text) return listOf(ofFile("certificate", data, name))
        SshKeys.block(text)?.let { return listOf(privateKey(it, name)) }
        config(text, name)?.let { return listOf(it) }
        when (name) {
            ".git-credentials" -> gitCredentials(text)
            ".netrc", "_netrc" -> netrc(text)
            else -> awsProfiles(text)
        }.ifEmpty { null }?.let { return it }
        val variables = env(text, strict = names.isEmpty())?.filter { names.isEmpty() || it.first in names }
        if (!variables.isNullOrEmpty()) return listOf(ofEnv(variables, name))
        return keysIn(text).map { ofToken(it.second) }.distinctBy { String(it.fields[0].second) }.ifEmpty { listOf(ofFile("file", data, name)) }
    }

    /** An empty form of [kind], or one with [values] by variable. */
    fun form(kind: KeyKind, values: Map<String, String> = emptyMap(), name: String = kind.title) =
        KeyDraft(name.takeIf { kind.id != KeyKinds.OTHER || it != kind.title }.orEmpty(), kind.id, kind.fields.map { it to values[it.variable].orEmpty().toByteArray() })

    private fun ofFile(kind: String, data: ByteArray, name: String, more: Map<String, String> = emptyMap()) = form(KeyKinds.of(kind), more, name.substringBeforeLast('.').ifEmpty { name }).let { d ->
        KeyDraft(d.name, d.service, d.fields.map { (f, v) -> if (f.file != null) f.copy(file = safeFileName(name)) to data else f to v })
    }

    private fun ofToken(k: PastedKey) = KeyKinds.by(listOf(k.name)).let { kind ->
        if (kind != null) form(kind, mapOf(k.name to k.secret)) else KeyDraft(k.name, KeyKinds.OTHER, listOf(KeyField("Key", k.name) to k.secret.toByteArray()))
    }

    private fun serviceAccount(text: String, name: String?): KeyDraft? {
        if (!text.trimStart().startsWith("{") || "\"private_key\"" !in text) return null
        val o = try { JSONObject(text) } catch (_: JSONException) { return null }
        val who = o.optString("project_id").ifEmpty { o.optString("client_email") }.ifEmpty { return null }
        return ofFile("google-service", text.toByteArray(), name ?: "service-account.json").let { KeyDraft(who, it.service, it.fields) }
    }

    /** An SSH key when mtty can sign with it. Else (a passphrase, no public part) it stays a file. */
    private fun privateKey(block: String, name: String?): KeyDraft {
        val key = try { SshKeys.parse(block) } catch (_: KeyError) { return ofFile("certificate", (block + "\n").toByteArray(), name ?: "key.pem") }
        return form(KeyKinds.of(KeyKinds.SSH), mapOf(KeyField.SSH to block), key.comment.ifBlank { name ?: "SSH key" })
    }

    private fun config(text: String, name: String?): KeyDraft? = when {
        "[Interface]" in text && Regex("""(?m)^\s*PrivateKey\s*=""").containsMatchIn(text) -> ofFile("wireguard", text.toByteArray(), name ?: "wg0.conf")
        Regex("""(?m)^kind:\s*Config\s*$""").containsMatchIn(text) && "clusters:" in text -> ofFile("kubernetes", text.toByteArray(), name ?: "kubeconfig")
        else -> null
    }

    // .env -----------------------------------------------------------------------------------------------------

    private val ASSIGN = Regex("""\s*(?:export\s+)?([A-Za-z_][A-Za-z0-9_.]*)\s*=(.*)""")
    private val ENV_VAR = Regex("[A-Z][A-Z0-9_]+")
    private val ENV_NAME = Regex("[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+|[A-Z]*(?:KEY|TOKEN|SECRET|PASSWORD)")
    /** Not secret by its name: shown on the page. */
    private val CLEAR = Regex("""(?:.*_)?(?:USER|USERNAME|LOGIN|HOST|HOSTNAME|PORT|REGION|BUCKET|ENDPOINT|URL|URI|ALIAS|EMAIL|ID|NAME|DATABASE|DB|ENV|MODE|DEBUG|VERSION)""")

    /** The variables of an `.env`. [strict]: null when a line is something else; else such a line is skipped, as in a shell profile. */
    internal fun env(text: String, strict: Boolean): List<Pair<String, String>>? {
        val out = ArrayList<Pair<String, String>>()
        val lines = text.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i++]
            if (line.isBlank() || line.trimStart().startsWith("#")) continue
            val m = ASSIGN.matchEntire(line) ?: if (strict) return null else continue
            var rest = m.groupValues[2].trimStart()
            val quote = rest.firstOrNull()?.takeIf { it == '"' || it == '\'' }
            val value = if (quote == null) rest.substringBefore(" #").trim() else {
                // A quoted value can have more lines.
                val from = i
                while (close(rest, quote) < 0 && i < lines.size) rest += "\n" + lines[i++]
                val end = close(rest, quote)
                if (end < 0) { i = from; m.groupValues[2].trim() } else rest.substring(1, end).let { if (quote == '"') unescape(it) else it }
            }
            // What a command makes at run time is no value.
            if (value.isNotEmpty() && !(quote != '\'' && ("$(" in value || value.startsWith("`")))) out += m.groupValues[1] to value
        }
        return out.takeIf { it.isNotEmpty() || !strict }
    }

    /** The place of the closing [quote] of [s], which starts with it, or -1. */
    private fun close(s: String, quote: Char): Int {
        var i = 1
        while (i < s.length) { if (s[i] == '\\' && quote == '"') i++ else if (s[i] == quote) return i; i++ }
        return -1
    }

    private fun unescape(s: String) = Regex("""\\(.)""", RegexOption.DOT_MATCHES_ALL).replace(s) { m -> when (val c = m.groupValues[1]) { "n" -> "\n"; "r" -> "\r"; "t" -> "\t"; "\\", "\"", "$", "`" -> c; else -> m.value } }

    private fun ofEnv(all: List<Pair<String, String>>, name: String?): KeyDraft {
        val used = HashSet<String>()
        // The last line of a name wins, as in a shell.
        val values = LinkedHashMap<String, String>().apply { all.forEach { (n, v) -> put(n, v) } }.map { (n, v) -> Triple(n, variableOf(n, used).also(used::add), v) }
        // A path in a variable is not the file itself.
        KeyKinds.by(used)?.takeIf { k -> k.fields.none { it.file != null } }?.let { return form(it, values.associate { v -> v.second to v.third }) }
        return KeyDraft(if (values.size == 1) values[0].first else name.orEmpty(), KeyKinds.OTHER, values.map { (n, variable, v) ->
            KeyField(n, variable, secret = !CLEAR.matches(variable) || "://" in v && '@' in v) to v.toByteArray()
        })
    }

    // The login files of other tools ----------------------------------------------------------------------------

    private fun login(host: String, user: String, password: String): KeyDraft = when (host) {
        "github.com" -> form(KeyKinds.of("github"), mapOf("GITHUB_TOKEN" to password))
        "gitlab.com" -> form(KeyKinds.of("gitlab"), mapOf("GITLAB_TOKEN" to password))
        else -> form(KeyKinds.of("login"), mapOf("LOGIN_URL" to "https://$host", "LOGIN_USER" to user, "LOGIN_PASSWORD" to password), host)
    }

    private val CREDENTIAL = Regex("""https?://([^:@/\s]*):([^@/\s]*)@([^/\s]+)/?.*""")
    private fun gitCredentials(text: String) = text.lines().mapNotNull { CREDENTIAL.matchEntire(it.trim()) }.mapNotNull { m ->
        // "+" is a plus here, not a space.
        try { m.groupValues.map { java.net.URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.let { login(it[3].lowercase(), it[1], it[2]) } } catch (_: IllegalArgumentException) { null }
    }

    private fun netrc(text: String): List<KeyDraft> {
        val words = text.lines().filter { !it.trimStart().startsWith("#") }.joinToString(" ").split(Regex("""\s+"""))
        val out = ArrayList<KeyDraft>()
        var host = ""; var user = ""
        for (i in 0 until words.size - 1) when (words[i]) {
            "machine" -> { host = words[i + 1].lowercase(); user = "" }
            "login" -> user = words[i + 1]
            "password" -> if (host.isNotEmpty()) out += login(host, user, words[i + 1])
        }
        return out
    }

    private fun awsProfiles(text: String): List<KeyDraft> {
        if ("aws_secret_access_key" !in text) return emptyList()
        var profile = "default"
        val found = LinkedHashMap<String, HashMap<String, String>>()
        text.lines().map { it.trim() }.forEach { l ->
            if (l.startsWith("[")) profile = l.trim('[', ']').trim()
            else if ('=' in l) found.getOrPut(profile) { HashMap() }[l.substringBefore('=').trim().uppercase()] = l.substringAfter('=').trim()
        }
        return found.filter { "AWS_SECRET_ACCESS_KEY" in it.value }.map { (p, v) -> form(KeyKinds.of("aws"), v + listOfNotNull(v["REGION"]?.let { "AWS_REGION" to it }), if (p == "default") "AWS" else "AWS $p") }
    }
}
