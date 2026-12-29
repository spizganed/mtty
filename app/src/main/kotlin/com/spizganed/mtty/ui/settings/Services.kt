package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.content.Context
import android.os.Build
import android.os.FileObserver
import android.os.PowerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One background service from services.toml. [error] says why the entry cannot run. */
data class SvcEntry(
    val id: String,
    val label: String,
    val command: String,
    val cwd: String,
    val port: Int?,
    val autostart: Boolean,
    val restart: Boolean,
    val env: Map<String, String>,
    val error: String? = null,
    /** A feature of the app (Tailscale): the app defines it, its own page drives it, the Services screen hides it. */
    val feature: Boolean = false,
)

enum class SvcState { Stopped, Starting, Running, Failed }

/** What a server runs, for its badge. A guess from its words and port: it changes nothing. */
internal enum class SvcKind { Web, Script, Database, Game, Other }

private val DATABASE_WORDS = Regex("""\b(postgres(ql)?|mysqld?|mariadb|redis(-server)?|mongod(b)?|influxd|memcached|sqlite)\b""")
private val GAME_WORDS = Regex("""\b(minecraft|terraria|valheim|factorio|spigot|bedrock_server|game)\b""")
private val WEB_WORDS = Regex("""\b(http\.server|http-server|nginx|apache2?|httpd|caddy|vite|next|flask|uvicorn|gunicorn|serve|web|site|website|php|hugo|jekyll)\b""")

internal fun svcKind(s: SvcEntry): SvcKind {
    val words = "${s.id} ${s.label} ${s.command}".lowercase()
    return when {
        DATABASE_WORDS.containsMatchIn(words) -> SvcKind.Database
        GAME_WORDS.containsMatchIn(words) -> SvcKind.Game
        WEB_WORDS.containsMatchIn(words) -> SvcKind.Web
        s.port == null -> SvcKind.Script
        else -> SvcKind.Other
    }
}

private val SITE = Regex("""python3 -m http\.server (\d+)( --bind (127\.0\.0\.1|0\.0\.0\.0))?""")

/** The command of a website from a folder. [reach]: other devices on the network can open it. */
internal fun siteCommand(port: Int, reach: Boolean) = "python3 -m http.server $port --bind ${if (reach) "0.0.0.0" else "127.0.0.1"}"

/** Null when [command] is not the website command for [port]; else whether other devices reach it (no --bind: they do). */
internal fun siteReach(command: String, port: Int?): Boolean? {
    val m = SITE.matchEntire(command.trim()) ?: return null
    return if (m.groupValues[1].toIntOrNull() != port) null else m.groupValues[3] != "127.0.0.1"
}

/** The name a new server gets when the user types none: its folder, else its program. */
internal fun defaultServerName(cwd: String, command: String): String =
    cwd.trimEnd('/').takeIf { it !in setOf("", "/root", "/sdcard") }?.substringAfterLast('/')
        ?: command.trim().substringBefore(' ').substringAfterLast('/').ifEmpty { "My server" }

private fun portFree(port: Int) = runCatching {
    java.net.ServerSocket().use { it.reuseAddress = true; it.bind(java.net.InetSocketAddress("127.0.0.1", port)) }
}.isSuccess

/** The port a new web server gets: no entry of the file has it and nothing listens on it. */
internal fun freePort(used: Set<Int>, isFree: (Int) -> Boolean = ::portFree): Int = (8000..65535).firstOrNull { it !in used && isFree(it) } ?: 8000

/** The command of the form of a website. The line in the file stays as it is until the port or the switch changes. */
internal fun siteRun(old: SvcEntry, port: Int?, reach: Boolean): String {
    val was = siteReach(old.command, old.port)
    return if (was != null && port == old.port && reach == was) old.command else siteCommand(port ?: 0, reach)
}

/** True when the command listens on every network, as far as its words say. */
internal fun listensToAll(s: SvcEntry) = siteReach(s.command, s.port) == true || "0.0.0.0" in s.command || s.env.values.any { "0.0.0.0" in it }

/** What is wrong with the [port] of a form, or null. [used]: the ports of the other servers and their names. */
internal fun portError(port: String, website: Boolean, used: Map<Int, String>): String? {
    val n = port.toIntOrNull()
    return when {
        port.isEmpty() -> if (website) "Enter a port." else null
        n == null || n !in 1024..65535 -> "Port must be 1024–65535."
        n in used -> "Used by ${used[n]}."
        else -> null
    }
}

/** A website hands out every file of its folder: a new one never takes a whole home folder or system. */
internal fun siteFolderError(cwd: String) = if (cwd.trimEnd('/') in setOf("", "/root")) "Pick the folder of the website." else null

/** The environment as a form shows it: one NAME=value per line. */
internal fun envText(env: Map<String, String>) = env.entries.joinToString("\n") { "${it.key}=${it.value}" }

internal fun envError(text: String): String? =
    text.lines().firstOrNull { it.isNotBlank() && !ServicesToml.ENV_NAME.matches(it.substringBefore('=', "").trim()) }?.let { "Not NAME=value: ${it.take(30)}" }

internal fun parseEnv(text: String): Map<String, String> = text.lines().mapNotNull { line ->
    val i = line.indexOf('=')
    if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
}.toMap()

/** The id of a new service from its name: only what a section name of services.toml can hold, with room for a "-2" (40 characters at most). */
internal fun slug(name: String): String = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(36).trimEnd('-').ifEmpty { "service" }

/** The id of a new service: never one of [taken]. */
internal fun newId(name: String, taken: Set<String>): String {
    val base = slug(name)
    return if (base !in taken) base else generateSequence(2) { it + 1 }.map { "$base-$it" }.first { it !in taken }
}

private const val MAX_TEXT = 20_000

/**
 * The form of a server from outside the app (mtty Remote): [m] has only the fields that change, as text (`port` and `env` too).
 * [old] null: a new server. Gives the entry and what is wrong, by field: with an error nothing may be saved.
 */
internal fun editServer(
    old: SvcEntry?, m: JSONObject, taken: Set<String>, used: Map<Int, String>, isFolder: (String) -> Boolean,
): Pair<SvcEntry, Map<String, String>> {
    val was = old ?: SvcEntry("", "", "", "/root", null, false, false, emptyMap())
    val errors = LinkedHashMap<String, String>()
    fun asked(key: String) = old == null || m.has(key)
    fun text(key: String, now: String): String {
        if (!m.has(key)) return now
        val v = m.get(key) as? String
        if (v != null && v.length <= MAX_TEXT && v.none { it.isISOControl() && it !in "\n\r\t" }) return v
        errors[key] = "Not a plain text."
        return now
    }
    fun flag(key: String, now: Boolean): Boolean {
        if (!m.has(key)) return now
        return m.get(key) as? Boolean ?: now.also { errors[key] = "Not on or off." }
    }
    fun check(key: String, error: String?) { if (error != null) errors.putIfAbsent(key, error) }

    val website = flag("website", false)
    val portText = text("port", was.port?.toString() ?: "")
    if (asked("port") || website && portText.isEmpty()) check("port", portError(portText, website, used))
    val port = portText.toIntOrNull()

    val command = if (website) siteRun(was, port, flag("reach", siteReach(was.command, was.port) == true))
        else if (asked("command")) text("command", was.command).trim() else was.command
    if (!website && asked("command") && command.isBlank()) check("command", "Enter a command.")

    var cwd = was.cwd
    if (asked("cwd")) {
        val path = text("cwd", if (website) "" else was.cwd)
        cwd = if (path.startsWith("/")) path.split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/", "/") else path.ifBlank { if (website) "" else "/root" }
        if (website && old == null) check("cwd", siteFolderError(cwd))
        if (!cwd.startsWith("/") || !isFolder(cwd)) check("cwd", "Cannot open this folder.")
    }

    val env = if (m.has("env")) text("env", "").let { check("env", envError(it)); parseEnv(it) } else was.env
    val label = if (asked("label")) text("label", was.label).replace(Regex("[\n\r\t]"), " ").ifBlank { if (old == null) defaultServerName(cwd, if (website) "" else command) else old.id } else was.label
    val s = was.copy(
        id = old?.id ?: newId(label, taken), label = label, command = command, cwd = cwd, port = port,
        autostart = flag("autostart", was.autostart), restart = flag("restart", was.restart), env = env,
    )
    return s to errors
}

/**
 * Reads and edits `~/.config/mtty/services.toml`. A change touches only its own lines: comments and keys that
 * the app does not know stay as they are. Agents edit the same file.
 */
object ServicesToml {
    private val SECTION = Regex("""^\[service\.([A-Za-z0-9_-]{1,40})]\s*(?:#.*)?$""")
    private val KEY = Regex("""^([A-Za-z0-9_-]+)\s*=\s*(.*)$""")
    internal val ENV_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val OTHER_SECTION = Regex("""^\s*\[[^\]]+]\s*$""")

    /** The service entries of [text], in file order. A bad entry gets an error and does not stop the others. */
    fun parse(text: String): List<SvcEntry> {
        val out = mutableListOf<SvcEntry>()
        var id: String? = null
        var fields = mutableMapOf<String, String>()
        fun close() {
            id?.let { out += build(it, fields) }
            id = null
            fields = mutableMapOf()
        }
        for (line in text.lines()) {
            val section = SECTION.matchEntire(line)
            if (section != null) { close(); id = section.groupValues[1]; continue }
            if (OTHER_SECTION.matches(line)) { close(); continue }
            if (id == null) continue
            val m = KEY.matchEntire(line) ?: continue
            fields[m.groupValues[1]] = noComment(m.groupValues[2]).trim()
        }
        close()
        val seen = mutableSetOf<String>()
        return out.map { if (!seen.add(it.id)) it.copy(error = "Duplicate name") else it }
    }

    private fun build(id: String, f: Map<String, String>): SvcEntry {
        val command = string(f["command"]) ?: ""
        val cwd = string(f["cwd"]) ?: "/root"
        val port = f["port"]?.toIntOrNull()?.takeIf { it in 1..65535 }
        val badPort = f["port"] != null && port == null
        val env = env(f["env"])
        val error = when {
            command.isBlank() -> "No command"
            badPort -> "Port must be 1–65535"
            env == null -> "Invalid environment line"
            else -> null
        }
        return SvcEntry(
            id = id,
            label = string(f["label"]) ?: id,
            command = command,
            cwd = cwd,
            port = port,
            autostart = f["autostart"]?.let { it == "true" } ?: false,
            restart = string(f["restart"])?.lowercase() in setOf("true", "always", "on-failure"),
            env = env ?: emptyMap(),
            error = error,
        )
    }

    /** [raw] without the comment at its end: a "#" that is not in a quoted string. */
    private fun noComment(raw: String): String {
        var quote: Char? = null
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                quote == null -> if (c == '#') return raw.take(i) else if (c == '"' || c == '\'') quote = c
                c == '\\' && quote == '"' -> i++
                c == quote -> quote = null
            }
            i++
        }
        return raw
    }

    /** A quoted string, or a bare word. */
    private fun string(raw: String?): String? {
        if (raw == null) return null
        val s = raw.trim()
        // A literal string of TOML: no escapes.
        if (s.startsWith("'")) return s.drop(1).removeSuffix("'")
        if (!s.startsWith("\"")) return s.ifBlank { null }
        val body = s.removePrefix("\"").let { if (it.endsWith("\"")) it.dropLast(1) else it }
        return unescape(body)
    }

    /** One pass: a pair like `\\n` is read once, never twice. */
    private fun unescape(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (val next = raw[++i]) {
                    '\\' -> sb.append('\\')
                    '"' -> sb.append('"')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    else -> { sb.append('\\'); sb.append(next) }
                }
            } else {
                sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    /** An inline table: { A = "1", B = "2" }. Null when the line is not one. */
    private fun env(raw: String?): Map<String, String>? {
        if (raw == null) return emptyMap()
        val s = raw.trim()
        if (!s.startsWith("{")) return null
        if (!s.endsWith("}")) return null
        val inner = s.removePrefix("{").dropLast(1).trim()
        if (inner.isEmpty()) return emptyMap()
        val out = mutableMapOf<String, String>()
        for (part in splitTop(inner)) {
            val eq = part.indexOf('=')
            if (eq <= 0) return null
            val key = part.substring(0, eq).trim()
            // The key goes into a shell line as NAME=value: only a plain variable name is safe.
            if (!ENV_NAME.matches(key)) return null
            val value = string(part.substring(eq + 1)) ?: return null
            out[key] = value
        }
        return out
    }

    private fun splitTop(s: String): List<String> {
        val out = mutableListOf<String>()
        var depth = 0
        var quote: Char? = null
        var escaped = false
        var start = 0
        for (i in s.indices) {
            val c = s[i]
            when {
                escaped -> escaped = false
                quote == '"' && c == '\\' -> escaped = true
                quote != null -> if (c == quote) quote = null
                c == '"' || c == '\'' -> quote = c
                c == '{' -> depth++
                c == '}' -> depth--
                c == ',' && depth == 0 -> { out += s.substring(start, i); start = i + 1 }
            }
        }
        out += s.substring(start)
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\""

    /** The line of one key of [service]. */
    fun line(key: String, s: SvcEntry): String = when (key) {
        "label" -> "label = ${quote(s.label)}"
        "command" -> "command = ${quote(s.command)}"
        "cwd" -> "cwd = ${quote(s.cwd)}"
        "port" -> "port = ${s.port}"
        "autostart" -> "autostart = ${s.autostart}"
        "restart" -> "restart = ${s.restart}"
        "env" -> "env = { " + s.env.entries.joinToString(", ") { "${it.key} = ${quote(it.value)}" } + " }"
        else -> ""
    }

    private fun section(s: SvcEntry): String = buildString {
        appendLine("[service.${s.id}]")
        for (key in listOf("label", "command", "cwd", "port", "autostart", "restart", "env")) {
            if (key == "port" && s.port == null) continue
            if (key == "env" && s.env.isEmpty()) continue
            appendLine(line(key, s))
        }
    }

    /** [text] with one field of [id] changed, added (a value) or taken out (null). Comments and unknown keys stay. */
    fun set(text: String, id: String, key: String, value: String?): String {
        val lines = text.lines().toMutableList()
        val head = lines.indexOfFirst { SECTION.matchEntire(it)?.groupValues?.get(1) == id }
        if (head < 0) return text
        var end = lines.size
        for (i in head + 1 until lines.size) if (SECTION.matches(lines[i]) || OTHER_SECTION.matches(lines[i])) { end = i; break }
        // The blank lines under the entry stay under it.
        while (end > head + 1 && lines[end - 1].isBlank()) end--
        val at = (head + 1 until end).firstOrNull { KEY.matchEntire(lines[it])?.groupValues?.get(1) == key }
        when {
            at == null && value != null -> lines.add(end, "$key = $value")
            at == null -> {}
            value == null -> lines.removeAt(at)
            else -> lines[at] = "$key = $value"
        }
        return lines.joinToString("\n")
    }

    /** The value of the env key: { A = "1", B = "2" }. */
    fun envLine(env: Map<String, String>) = "{ " + env.entries.joinToString(", ") { "${it.key} = ${quote(it.value)}" } + " }"

    /**
     * [text] with the entry [s]: a new one at the end, else only the keys that differ from the entry in the file. A line that the
     * parser cannot read (a bad env or port) stays until the user gives a new value.
     */
    fun put(text: String, s: SvcEntry): String {
        val old = parse(text).firstOrNull { it.id == s.id } ?: return add(text, s)
        var t = text
        if (s.label != old.label) t = set(t, s.id, "label", quote(s.label))
        if (s.command != old.command) t = set(t, s.id, "command", quote(s.command))
        if (s.cwd != old.cwd) t = set(t, s.id, "cwd", quote(s.cwd))
        if (s.port != old.port) t = set(t, s.id, "port", s.port?.toString())
        if (s.autostart != old.autostart) t = set(t, s.id, "autostart", s.autostart.toString())
        if (s.restart != old.restart) t = set(t, s.id, "restart", s.restart.toString())
        if (s.env != old.env) t = set(t, s.id, "env", if (s.env.isEmpty()) null else envLine(s.env))
        return t
    }

    /**
     * The resident pages of the processes [roots] and all below them. [stats]: the line of `/proc/<pid>/stat` of each process.
     * The name in it is in brackets and can hold spaces: the fields count from the last ")".
     */
    fun treePages(roots: List<Int>, stats: Map<Int, String>): Long {
        val fields = stats.mapValues { it.value.substringAfterLast(')').trim().split(' ') }
        val children = fields.keys.groupBy { fields[it]!!.getOrNull(1)?.toIntOrNull() }
        val seen = HashSet<Int>()
        val todo = ArrayDeque(roots)
        var pages = 0L
        while (todo.isNotEmpty()) {
            val pid = todo.removeLast()
            if (!seen.add(pid)) continue
            pages += fields[pid]?.getOrNull(21)?.toLongOrNull() ?: 0L
            todo.addAll(children[pid].orEmpty())
        }
        return pages
    }

    /** [text] with the entry [s] added at the end. */
    fun add(text: String, s: SvcEntry): String {
        val base = text.trimEnd()
        return (if (base.isEmpty()) "" else base + "\n\n") + section(s)
    }

    /** [text] without the entry [id]. */
    fun remove(text: String, id: String): String {
        val lines = text.lines().toMutableList()
        val head = lines.indexOfFirst { SECTION.matchEntire(it)?.groupValues?.get(1) == id }
        if (head < 0) return text
        var end = lines.size
        for (i in head + 1 until lines.size) if (SECTION.matches(lines[i]) || OTHER_SECTION.matches(lines[i])) { end = i; break }
        // The blank lines just above the entry go with it.
        var from = head
        while (from > 0 && lines[from - 1].isBlank()) from--
        repeat(end - from) { lines.removeAt(from) }
        return lines.joinToString("\n").trimEnd() + "\n"
    }
}

/**
 * Writes [text] to a temp file next to [f], then renames it over [f]: a full disk or a killed app leaves the old file whole.
 * A link stays a link: the file that it names gets the text.
 */
internal fun replaceFile(f: File, text: String) {
    val real = f.canonicalFile
    val tmp = File.createTempFile(real.name, ".tmp", real.parentFile)
    try {
        tmp.writeText(text)
        if (!tmp.renameTo(real)) throw java.io.IOException("The rename to $real failed.")
    } finally {
        tmp.delete()
    }
}

/**
 * The services of services.toml and their processes. The app starts each one in the Linux system with sidepod, the
 * same way it starts Tailscale. The file is the list: a change there reloads this screen at once.
 */
class Services(private val context: Context, private val userland: Userland) {
    val list = MutableStateFlow<List<SvcEntry>>(emptyList())
    val states = MutableStateFlow<Map<String, SvcState>>(emptyMap())
    /** Why a service failed or waits to start again, in words for the row. Empty for a service that runs. */
    val reasons = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Crashes in a row of each service that lived less than QUICK_MS: the restart waits longer each time. */
    private val quickFails = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private val procs = java.util.concurrent.ConcurrentHashMap<String, Process>()
    private val stopped = java.util.concurrent.ConcurrentHashMap.newKeySet<String>() // stopped by the user: no restart
    private var mtime = -1L
    private var lock: PowerManager.WakeLock? = null

    fun dir(): File = File(userland.installed.value?.let { userland.root(it) } ?: context.filesDir, "root/.config/mtty")
    fun file(): File = File(dir(), "services.toml")
    private fun logFile(id: String) = File(dir(), "logs/$id.log").apply { parentFile?.mkdirs() }

    /** The chat that started each service with `mtty-svc`. A start by hand or by the app has no entry. */
    val startedBy = MutableStateFlow<Map<String, String>>(emptyMap())

    fun state(id: String) = states.value[id] ?: SvcState.Stopped

    /** Reads the file and starts the services that ask for it. The features of the app join the list. */
    @Synchronized
    fun reload() {
        // A file that cannot be read keeps the list as it is: an empty list would stop every service.
        val raw = read() ?: return
        val text = moveFeatures(raw)
        if (text != raw) write(text)
        val parsed = ServicesToml.parse(text).filter { it.id !in FEATURES } + features()
        list.value = parsed
        // An entry that left the file stops, unless its process is already gone.
        for ((id, p) in procs.toList()) {
            if (parsed.none { it.id == id }) stop(id) // stopNow takes it out of procs: it needs the process
            else if (!p.isAlive) procs.remove(id)
        }
        // A start or a crash wait in progress keeps its state: a new read of the file must not reset it.
        states.update { old ->
            parsed.associate { it.id to (procs[it.id]?.let { p -> if (p.isAlive) SvcState.Running else SvcState.Stopped }
                ?: old[it.id]?.takeIf { st -> st == SvcState.Starting || st == SvcState.Failed } ?: SvcState.Stopped) }
        }
        for (s in parsed) if (s.autostart && s.error == null && s.id !in stopped && procs[s.id]?.isAlive != true) start(s.id)
        loaded = true
        notifyState()
    }

    /** True after the first read of the file. A start before it (a widget tap in a new process) reads the file first. */
    @Volatile var loaded = false
        private set

    /** Watches services.toml with FileObserver (0 CPU wakeups while idle), with a safe polling fallback. */
    suspend fun watch() = withContext(Dispatchers.IO) {
        fun check() {
            val m = runCatching { file().lastModified() }.getOrDefault(0L)
            if (m != mtime && !userland.halted) { mtime = m; reload() }
        }
        check()
        while (true) {
            val d = dir()
            if (!d.isDirectory) {
                kotlinx.coroutines.delay(2000)
                check()
                continue
            }
            val signals = Channel<Unit>(Channel.CONFLATED)
            val mask = FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or FileObserver.CREATE or FileObserver.DELETE or FileObserver.MODIFY or FileObserver.DELETE_SELF or FileObserver.MOVE_SELF
            var dirGone = false
            val onEvent: (Int, String?) -> Unit = { event, path ->
                if ((event and (FileObserver.DELETE_SELF or FileObserver.MOVE_SELF)) != 0) {
                    dirGone = true
                    signals.trySend(Unit)
                } else if (path == null || path == "services.toml") {
                    signals.trySend(Unit)
                }
            }
            val observer: FileObserver? = runCatching {
                if (Build.VERSION.SDK_INT >= 29) {
                    object : FileObserver(d, mask) {
                        override fun onEvent(event: Int, path: String?) = onEvent(event, path)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    object : FileObserver(d.path, mask) {
                        override fun onEvent(event: Int, path: String?) = onEvent(event, path)
                    }
                }
            }.getOrNull()
            if (observer == null) {
                kotlinx.coroutines.delay(2000)
                check()
                continue
            }
            try {
                observer.startWatching()
                // Catch any write that raced between check() and startWatching().
                check()
                while (!dirGone) {
                    signals.receive()
                    kotlinx.coroutines.delay(150) // coalesce rapid write + rename
                    // Drain any extra signals queued during debounce.
                    while (signals.tryReceive().isSuccess) {}
                    if (dir() != d || !d.isDirectory) break
                    check()
                }
            } finally {
                runCatching { observer.stopWatching() }
            }
        }
    }

    /** Shared single-thread scheduler for 200 ms batched service log flushes. */
    private val logFlusher = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "mtty-svc-log").apply { isDaemon = true }
    }

    /**
     * One queue for each service: start, stop and restart of one service run one after the other, never at the same
     * time. So a quick off and on cannot start a second copy while the first one still runs.
     */
    private val lanes = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ExecutorService>()
    private fun lane(id: String) = lanes.getOrPut(id) { java.util.concurrent.Executors.newSingleThreadExecutor() }

    /** Processes that a stop ended on purpose: their end is no crash, and starts no restart. */
    private val ended = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Process, Boolean>())

    /** Starts the service. A start by the user (or the app) clears the crash count; a restart after a crash does not. */
    fun start(id: String) { startedBy.update { it - id }; lane(id).execute { startNow(id, afterCrash = false) } }

    fun stop(id: String) {
        stopped += id
        lane(id).execute { stopNow(id) }
    }

    fun restart(id: String) {
        lane(id).execute {
            stopNow(id)
            startNow(id, afterCrash = false)
        }
    }

    /**
     * Stops every service at the same time and waits until each is gone: the app exits or switches the Linux system next.
     * The wait is the longest stop of one service, not the sum.
     */
    fun stopAll() {
        val ids = (procs.keys + list.value.map { it.id }).toSet()
        stopped += ids
        ids.map { id -> Thread { runCatching { stopNow(id) } }.apply { isDaemon = true; start() } }.forEach { it.join() }
    }

    private fun startNow(id: String, afterCrash: Boolean) {
        if (userland.halted) return
        if (!loaded) reload()
        val s = list.value.firstOrNull { it.id == id } ?: return
        if (s.error != null) return
        if (procs[id]?.isAlive == true) return
        // A copy that this app process does not know (a start before an app restart, or a stop that failed) goes first.
        if (userland.serviceRunning(id)) {
            userland.killService(id)
            if (!userland.awaitServiceGone(id, GONE_MS)) {
                setState(id, SvcState.Failed); setReason(id, "Old process won't stop; restart app."); notifyState(); return
            }
        }
        stopped.remove(id)
        if (!afterCrash) quickFails.remove(id)
        setReason(id, null)
        val startedAt = System.currentTimeMillis()
        setState(id, SvcState.Starting)
        val p = runCatching { userland.serviceProcess(s) }.getOrElse {
            Logs.e("Services", "$id did not start", it)
            append(id, "— did not start: ${it.message ?: it} —")
            null
        }
        if (p == null) { setState(id, SvcState.Failed); notifyState(); return }
        procs[id] = p
        setState(id, SvcState.Running)
        keepAwake()
        notifyState()
        Thread {
            val tail = ArrayDeque<String>()
            val pendingFile = ArrayList<String>()
            val flushLock = Any()
            val flushScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
            fun flushLogs() {
                val batch: List<String>
                synchronized(flushLock) {
                    if (pendingFile.isEmpty()) return
                    batch = ArrayList(pendingFile)
                    pendingFile.clear()
                }
                appendBatch(id, batch)
            }
            runCatching {
                p.inputStream.bufferedReader().forEachLine { line ->
                    val l = line.substringAfterLast('\r')
                    val flushNow: Boolean
                    synchronized(flushLock) {
                        tail.addLast(l)
                        if (tail.size > 200) tail.removeFirst()
                        pendingFile.add(l)
                        flushNow = pendingFile.size >= 64
                    }
                    if (flushNow) {
                        flushLogs()
                    } else if (flushScheduled.compareAndSet(false, true)) {
                        runCatching {
                            logFlusher.schedule({
                                flushScheduled.set(false)
                                flushLogs()
                            }, 200L, java.util.concurrent.TimeUnit.MILLISECONDS)
                        }.onFailure { flushScheduled.set(false) }
                    }
                }
            }
            val code = runCatching { p.waitFor() }.getOrDefault(-1)
            val remaining: List<String>
            val lastLine: String?
            synchronized(flushLock) {
                remaining = pendingFile + "— stopped (exit $code) —"
                pendingFile.clear()
                lastLine = tail.lastOrNull { it.isNotBlank() }?.substringAfter(": line 1: ")?.trim()
            }
            // A removed service has no log any more.
            if (list.value.any { it.id == id }) appendBatch(id, remaining)
            // A newer process of this service runs already: this end changes nothing.
            if (procs[id] !== p && procs[id] != null) return@Thread
            procs.remove(id)
            if (ended.remove(p)) { notifyState(); return@Thread }
            val wantsRestart = list.value.firstOrNull { it.id == id }?.restart == true && id !in stopped
            val quick = System.currentTimeMillis() - startedAt < QUICK_MS
            val fails = if (quick) (quickFails[id] ?: 0) + 1 else 0
            quickFails[id] = fails
            when {
                id in stopped || code == 0 -> setState(id, SvcState.Stopped)
                // 126 and 127: the shell cannot run the command. Starting it again does not help.
                code == 126 || code == 127 -> {
                    setState(id, SvcState.Failed)
                    setReason(id, lastLine ?: "Command not installed")
                }
                !wantsRestart -> {
                    setState(id, SvcState.Failed)
                    setReason(id, "Exit $code" + (lastLine?.let { ": $it" } ?: ""))
                }
                fails >= MAX_QUICK_FAILS -> {
                    setState(id, SvcState.Failed)
                    setReason(id, "Crashed $fails times; stayed off.")
                }
                else -> {
                    // Wait 2, 4, 8 or 16 s after quick crashes. The state stays Starting: the switch does not jump.
                    val wait = if (fails == 0) RESTART_MS else RESTART_MS shl (fails - 1)
                    setState(id, SvcState.Starting)
                    setReason(id, "Exit $code; restarting in ${wait / 1000}s.")
                    notifyState()
                    Thread.sleep(wait)
                    if (id !in stopped) lane(id).execute { startNow(id, afterCrash = true) }
                    return@Thread
                }
            }
            notifyState()
        }.start()
    }

    /** Ends every process of the service and waits until they are gone (at most GONE_MS). */
    private fun stopNow(id: String) {
        setReason(id, null)
        val p = procs[id]
        if (p != null) ended += p
        Logs.tryLog("Services", "kill of $id") { userland.killService(id) }
        Logs.tryLog("Services", "destroy of the process of $id") { p?.destroyForcibly() }
        val gone = userland.awaitServiceGone(id, GONE_MS)
        if (p != null && procs[id] === p) procs.remove(id)
        if (gone) setState(id, SvcState.Stopped)
        else { setState(id, SvcState.Failed); setReason(id, "Won't stop; restart app.") }
        notifyState()
    }




    private val prefs get() = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)

    /**
     * The features of the app that run as services: Tailscale, once installed. Their own pages start,
     * stop and set them up; "start with the app" is a choice of the app ("ts"), not a line of services.toml.
     */
    private fun features(): List<SvcEntry> = buildList {
        if (userland.tailscaleInstalled()) add(SvcEntry(
            id = "tailscale", label = "Tailscale", command = userland.tailscaledCommand, cwd = "/root", port = null,
            autostart = prefs.getBoolean("ts", false), restart = true, env = emptyMap(), feature = true,
        ))
    }

    /**
     * Older versions kept Tailscale in services.toml, and a user can have an own entry that runs it. Such an entry leaves the file: its autostart becomes the choice of the app, and its process ends, so the
     * feature starts the only copy. Returns the new text of the file.
     */
    private fun moveFeatures(text: String): String {
        var t = text
        for (e in ServicesToml.parse(text)) {
            val key = when {
                e.id == "tailscale" || "tailscaled" in e.command -> "ts"
                else -> continue
            }
            if (e.autostart) prefs.edit().putBoolean(key, true).apply()
            t = ServicesToml.remove(t, e.id)
            if (e.id !in FEATURES) { stopped += e.id; userland.killService(e.id) }
        }
        return t
    }

    /** Updates the features in the list after an install or a change of "start with the app". Starts nothing. */
    fun refreshFeatures() {
        list.value = list.value.filter { !it.feature } + features()
    }

    private fun no(error: String) = JSONObject().put("ok", false).put("error", error)

    /** The servers that have a page of their own in the app (Tailscale, Hermes): the Servers screen hides them, and nobody edits them there. */
    private fun ownPages(list: List<SvcEntry>): Set<String> = FEATURES + setOfNotNull(hermesOf(list)?.id)

    /** All that the Servers page of mtty Remote shows of [s]. The rows of `list` stay short: agents read them. */
    private fun details(row: JSONObject, s: SvcEntry, own: Boolean): JSONObject {
        val reason = s.error ?: reasons.value[s.id]
        return row.put("own", own).put("kind", svcKind(s).name).put("command", s.command).put("cwd", s.cwd).put("autostart", s.autostart).put("restart", s.restart)
            .put("env", envText(s.env)).put("reach", siteReach(s.command, s.port) ?: JSONObject.NULL).put("all", listensToAll(s)).put("reason", reason ?: JSONObject.NULL)
            .put("up", since.value[s.id]?.let { uptime(System.currentTimeMillis() - it) } ?: JSONObject.NULL).put("startedBy", startedBy.value[s.id] ?: JSONObject.NULL)
            .put("fix", if (s.error != null || state(s.id) == SvcState.Failed) fixRequest(s, reason) else JSONObject.NULL)
    }

    /** The host file of a folder of the Linux system. */
    private fun folder(path: String): File? {
        val rootfs = userland.installed.value?.let { userland.root(it) } ?: return null
        return if (path.startsWith("/")) hostFile(rootfs, android.os.Environment.getExternalStorageDirectory(), path)?.takeIf { it.isDirectory } else null
    }

    /** Saves a form from outside the app, see [editServer]. The ids and ports count as they are in the file now. */
    @Synchronized
    private fun edit(id: String?, m: JSONObject): JSONObject {
        val entries = ServicesToml.parse(read() ?: return no("Could not read services.toml.")) + features()
        val old = id?.let { entries.firstOrNull { e -> e.id == it && it !in ownPages(entries) } ?: return no("No service $it") }
        val used = entries.filter { it.id != id }.mapNotNull { e -> e.port?.let { it to e.label } }.toMap()
        val (s, errors) = editServer(old, m, entries.map { it.id }.toSet() + FEATURES + HERMES_ID, used) { folder(it) != null }
        if (errors.isNotEmpty()) return no(errors.values.first()).put("errors", JSONObject(errors as Map<*, *>))
        return if (save(s)) JSONObject().put("ok", true).put("id", s.id) else no("Could not save. Check free space.")
    }

    /**
     * The CLI: list, status, start, stop, restart or logs. The answer is the JSON that `mtty-svc --json` prints. The Servers page of
     * mtty Remote also asks details, save, remove, port (a free one for a website) and dirs (the folders in the folder [id]).
     */
    fun handle(cmd: String, id: String?, lines: Int, chat: String? = null, entry: JSONObject? = null): JSONObject {
        fun one(s: SvcEntry) = JSONObject()
            .put("id", s.id).put("label", s.label).put("state", state(s.id).name.lowercase())
            .put("port", s.port ?: JSONObject.NULL).put("error", s.error ?: JSONObject.NULL)
        val known = id != null && list.value.any { it.id == id }
        return when (cmd) {
            "list" -> JSONObject().put("ok", true).put("services", JSONArray(list.value.map { one(it) }))
            "details" -> {
                val all = list.value
                val own = ownPages(all)
                JSONObject().put("ok", true).put("services", JSONArray(all.map { details(one(it), it, it.id in own) }))
            }
            "save" -> if (entry == null) no("No fields to save") else edit(id, entry)
            "remove" -> when {
                !known || id in ownPages(list.value) -> no("No service $id")
                remove(id!!) -> JSONObject().put("ok", true)
                else -> no("Could not save. Check free space.")
            }
            "port" -> JSONObject().put("ok", true).put("port", freePort(list.value.mapNotNull { it.port }.toSet()))
            "dirs" -> {
                val names = id?.let { path -> folder(path)?.list()?.filter { folder("${path.trimEnd('/')}/$it") != null } }
                if (names == null) no("Cannot open this folder.")
                else JSONObject().put("ok", true).put("dirs", JSONArray(names.sortedWith(compareBy<String> { it.startsWith(".") }.thenBy { it.lowercase() })))
            }
            "status" -> if (!known) JSONObject().put("ok", false).put("error", "No service $id")
            else JSONObject().put("ok", true).put("service", one(list.value.first { it.id == id }))
            "start", "stop", "restart" -> {
                if (!known) JSONObject().put("ok", false).put("error", "No service $id")
                else {
                    // The answer comes when the queue of the service has done the command: the state is the real one.
                    if (cmd == "stop") stopped += id!!
                    else if (chat != null) startedBy.update { it + (id!! to chat) }
                    val job = lane(id!!).submit {
                        when (cmd) { "start" -> startNow(id, afterCrash = false); "stop" -> stopNow(id); else -> { stopNow(id); startNow(id, afterCrash = false) } }
                    }
                    runCatching { job.get(2 * GONE_MS + 5_000, java.util.concurrent.TimeUnit.MILLISECONDS) }
                    JSONObject().put("ok", true).put("state", state(id).name.lowercase())
                }
            }
            // Only a known id: the id makes a file name, so "../x" must not reach logNow.
            "logs" -> if (!known) JSONObject().put("ok", false).put("error", "No service $id")
            else JSONObject().put("ok", true).put("lines", JSONArray(logNow(id!!, lines)))
            else -> JSONObject().put("ok", false).put("error", "Unknown command: $cmd")
        }
    }

    private fun logNow(id: String, n: Int): List<String> =
        runCatching { logFile(id).readLines().takeLast(n) }.getOrDefault(emptyList())

    /** The last [n] lines of the log file. */
    suspend fun readLog(id: String, n: Int = 200): List<String> = withContext(Dispatchers.IO) {
        val f = logFile(id)
        if (!f.exists()) return@withContext emptyList()
        runCatching { f.readLines().takeLast(n) }.getOrDefault(emptyList())
    }

    // The file stays small: the app keeps the last part only.
    private fun append(id: String, line: String) = appendBatch(id, listOf(line))

    private fun appendBatch(id: String, lines: List<String>) {
        if (lines.isEmpty()) return
        val f = logFile(id)
        Logs.tryLog("Services", "log write of $id") {
            if (f.length() >= 512 * 1024) {
                val old = File(f.path + ".1")
                old.delete()
                f.renameTo(old)
            }
            java.io.BufferedWriter(java.io.FileWriter(f, true)).use { w ->
                for (l in lines) { w.write(l); w.newLine() }
            }
        }
    }

    /** False when services.toml did not take the entry: the form stays open. One change at a time: two at once would lose one. */
    @Synchronized
    fun save(s: SvcEntry): Boolean {
        if (s.feature) {
            prefs.edit().putBoolean("ts", s.autostart).apply()
            refreshFeatures()
            return true
        }
        val text = read() ?: return false
        val ok = write(ServicesToml.put(text, s))
        reload()
        return ok
    }

    @Synchronized
    fun add(s: SvcEntry) {
        val text = read() ?: return
        write(ServicesToml.add(text, s))
        reload()
    }

    @Synchronized
    fun rename(id: String, label: String) {
        val text = read() ?: return
        write(ServicesToml.set(text, id, "label", ServicesToml.quote(label)))
        reload()
    }

    /** False when services.toml still has the entry. */
    @Synchronized
    fun remove(id: String): Boolean {
        stop(id)
        val text = read() ?: return false
        if (!write(ServicesToml.remove(text, id))) return false
        // A new service with this name starts by itself again.
        stopped.remove(id)
        logFile(id).delete()
        File(logFile(id).path + ".1").delete()
        lanes.remove(id)?.shutdown()
        reload()
        return true
    }

    /**
     * The text of services.toml: empty when the file does not exist, null when it cannot be read. A change must not write
     * over a file that it could not read, or the other entries are lost.
     */
    private fun read(): String? {
        val f = file()
        if (!f.exists()) return ""
        return Logs.tryLog("Services", "read of ${f.path}") { f.readText() }
    }

    /** False, and a note on screen, when the file did not save. The old file stays whole then. */
    private fun write(text: String): Boolean {
        val ok = Logs.tryLog("Services", "write of services.toml") {
            val f = file()
            f.parentFile?.mkdirs()
            replaceFile(f, if (text.endsWith("\n")) text else "$text\n")
            mtime = f.lastModified()
        } != null
        if (!ok) android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(context, "Could not save. Check free space.", android.widget.Toast.LENGTH_LONG).show()
        }
        return ok
    }

    /** The memory of the running services [ids] and their child programs, in bytes. Shared pages count once for each program. */
    fun memoryBytes(ids: Set<String>): Long {
        val roots = procs.filterKeys { it in ids }.values.filter { it.isAlive }.mapNotNull { p ->
            runCatching { p.javaClass.getDeclaredField("pid").apply { isAccessible = true }.getInt(p) }.getOrNull()
        }
        if (roots.isEmpty()) return 0
        // Android shows an app only its own processes in /proc.
        val stats = File("/proc").list().orEmpty().mapNotNull { n ->
            val pid = n.toIntOrNull() ?: return@mapNotNull null
            runCatching { File("/proc/$n/stat").readText() }.getOrNull()?.let { pid to it }
        }.toMap()
        return ServicesToml.treePages(roots, stats) * android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)
    }

    /** When each running service started to run, for its uptime on the screen. */
    val since = MutableStateFlow<Map<String, Long>>(emptyMap())

    private fun setState(id: String, s: SvcState) {
        val was = states.value[id]
        states.update { it + (id to s) }
        if (s == SvcState.Failed && was != SvcState.Failed) failed += id
        else if (s != SvcState.Failed) { failed -= id; if (was == SvcState.Failed) Notify.serviceFine(context, id) }
        if (s == SvcState.Running && was != SvcState.Running) since.update { it + (id to System.currentTimeMillis()) }
        else if (s != SvcState.Running) since.update { it - id }
    }

    private fun setReason(id: String, text: String?) {
        reasons.update { if (text == null) it - id else it + (id to text) }
    }

    private companion object {
        /** A run shorter than this counts as a quick crash. */
        const val QUICK_MS = 10_000L
        const val RESTART_MS = 2_000L
        const val MAX_QUICK_FAILS = 5
        /** The ids of the features of the app: services.toml cannot hold an entry with one of them. */
        val FEATURES = setOf("tailscale")

        /** How long a stop waits for the processes of a service to end. */
        const val GONE_MS = 5_000L
    }

    @Synchronized
    private fun keepAwake() {
        val running = procs.values.any { it.isAlive }
        if (running && lock == null) {
            lock = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mtty:services").apply {
                setReferenceCounted(false); acquire()
            }
        } else if (!running && lock != null) {
            lock?.release(); lock = null
        }
    }

    /** Services that failed and have no alert yet: [notifyState] runs after the reason is known. */
    private val failed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun notifyState() {
        for (id in failed.toList()) if (failed.remove(id)) list.value.firstOrNull { it.id == id }?.let { Notify.serviceFailed(context, it, reasons.value[id]) }
        keepAwake()
    }
}
