package com.spizganed.meowtty

import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject

/** [mode] is the Claude Code permission mode. [prompt] is the choice on the screen, if any. */
data class Session(
    val name: String,
    val path: String,
    val window: String,
    val title: String,
    val busy: Boolean,
    val ready: Boolean = true,
    val mode: String?,
    val prompt: Prompt?,
    val login: Login?,
    /** The shells that run in the background now, as the footer of Claude Code counts them. */
    val shells: Int = 0,
    /** The suggestion of Claude Code for the next message (dim text in its empty input box), or null. */
    val suggestion: String? = null,
    /** Claude Code waits for something the app has no card for: the app offers the terminal. */
    val waiting: Waiting? = null,
    /** Chat only: Claude Code runs headless, with no terminal screen (`claude -p` with stream-json). */
    val headless: Boolean = false,
)

/** [type] is the Notification type of Claude Code ("permission_prompt", "elicitation_dialog") or "dialog". */
data class Waiting(val type: String, val message: String)

/**
 * One step of the OpenCode sign-in window. [kind]: "choice" (options), "text" (a box, [secret] for a key), "link" (a page and
 * maybe a [code]), "wait", "done", "error" or "none" (no window).
 */
data class OcAuth(
    val kind: String, val title: String? = null, val options: List<String> = emptyList(), val selected: Int = 0, val secret: Boolean = false,
    val url: String? = null, val code: String? = null, val hint: String? = null, val text: String? = null,
)

/** The Claude Code sign-in on the screen: the OAuth [url], and [code] when it waits for the pasted code. */
data class Login(
    val url: String?, val code: Boolean, val title: String? = null, val hint: String? = null, val shown: String? = null, val key: Boolean = false, val back: Boolean = false,
)

/** A choice on the agent screen: a permission, the folder trust, a question. [selected] is the highlighted option. */
data class Prompt(
    val question: String, val detail: String, val options: List<String>, val selected: Int,
    /** "permission": a tool asks to run (agentd holds it in a hook). "form": the questions of Claude Code. Empty: a choice read from the screen. */
    val kind: String = "", val form: List<FormQuestion> = emptyList(),
)
data class FormOption(val label: String, val description: String)
data class FormQuestion(val question: String, val header: String, val multi: Boolean, val options: List<FormOption>)

/** [branch] is null when the folder is not a git repo. */
data class Project(val name: String, val path: String, val branch: String?, val changed: Int, val saved: Boolean = false)

/** The branches of the workspace at [path]: [current] is checked out, [dirty] means uncommitted changes. */
data class BranchInfo(val path: String, val current: String, val list: List<String>, val dirty: Boolean)

/** One row of a folder listing in the Files screen. */
data class FileEntry(val name: String, val dir: Boolean, val size: Long)

/** A folder as agentd lists it. [parent] is null at the root. */
data class DirListing(val path: String, val parent: String?, val entries: List<FileEntry>)

/** A text file for the viewer. [text] is empty for a binary file; [truncated] means agentd cut it at 256 KB. */
data class FileView(val path: String, val size: Long, val binary: Boolean, val truncated: Boolean, val text: String)

data class Repo(val name: String, val private: Boolean, val description: String)

/** One entry of the chat view, from the Claude Code transcript (the Reader in docs/PLAN.md). */
sealed interface ChatItem {
    val id: String

    /** The key of the list row. It stays the same when a bubble gets its final id, so the row does not flash. */
    val key: String get() = id

    data class User(override val id: String, val text: String, val ts: Long? = null, override val key: String = id) : ChatItem
    data class Reply(override val id: String, val text: String, val ts: Long? = null, val speed: Double? = null, override val key: String = id) : ChatItem

    /** The thinking of the model. The id "live-think" is the part that streams now; the transcript item replaces it. */
    data class Thinking(override val id: String, val text: String, val ts: Long? = null) : ChatItem

    /** A turn that failed: the error text of the provider, for example a model that is no longer served. */
    data class Failure(override val id: String, val text: String, val ts: Long? = null) : ChatItem

    /** An image the user sent. [src] is an image source for [Agentd.image]. */
    data class Image(override val id: String, val src: String, val ts: Long? = null) : ChatItem

    /** [result] is null while the tool runs. [input] holds the tool arguments as text. */
    data class Tool(
        override val id: String,
        val name: String,
        val input: Map<String, String>,
        val result: String? = null,
        val error: Boolean = false,
        val images: List<String> = emptyList(),
        val ts: Long? = null,
    ) : ChatItem
}

/** [percent] is 0 to 100. [resetsAt] is in epoch seconds. */
data class Limit(val percent: Float, val resetsAt: Long)

/** A limit with its own window, such as the 30 days of the Codex free plan. */
data class Window(val label: String, val limit: Limit)

data class Context(val percent: Float, val used: Long, val size: Long)

/** The prompt cache of Claude Code: warm until [expiresAt] (s since 1970). [ttl] is "5m" or "1h". [coldTokens] is what a cold cache caches again. */
data class Cache(val ttl: String, val expiresAt: Long, val hitRatio: Double?, val coldTokens: Long?)

/** From the Claude Code status line JSON. A field is null when Claude Code does not report it. */
data class Usage(
    val fiveHour: Limit?,
    val sevenDay: Limit?,
    val context: Context?,
    val model: String?,
    val modelId: String?,
    val effort: String?,
    val cost: Double? = null,
    val tokens: Long? = null,
    val windows: List<Window> = emptyList(),
    val cache: Cache? = null,
) {
    companion object {
        /** A session that has sent no usage yet: the rings show 0. */
        val EMPTY = Usage(null, null, null, null, null, null)
    }
}

/** [group] and [note] are for the Settings list; an unusable model is on a route the harness cannot use. */
data class Model(val id: String, val name: String, val group: String = "", val note: String = "", val usable: Boolean = true, val efforts: List<String> = emptyList())

/** The models of one harness. [ready] is false while the harness has no login, for example no OpenCode Go key. */
/** One optional Local AI model. [state] is "none", "installing", "ready" or "failed"; [line] is the last output line. */
/** The scroll state of a tmux pane. [pos] counts lines up from the bottom; [hist] is the lines above the screen. */
data class Scrollbar(val mode: Boolean = false, val pos: Int = 0, val hist: Int = 0, val rows: Int = 0)

data class LocalAi(val name: String, val size: String, val state: String, val line: String = "", val custom: Boolean = false)

/** One child of a scanned folder, with its size in bytes. */
data class StorageEntry(val name: String, val path: String, val bytes: Long, val dir: Boolean)
/** A folder scan: it grows until [done]. [total] and [free] are the bytes of the phone storage. */
/** [at]: when the oldest size in it was measured (ms since 1970). agentd keeps the sizes until a fresh scan. */
data class StorageDir(val path: String, val parent: String?, val entries: List<StorageEntry>, val done: Boolean, val total: Long, val free: Long, val error: String?, val at: Long = 0)
data class CacheItem(val path: String, val label: String, val project: String?, val bytes: Long)
data class Caches(val items: List<CacheItem>, val done: Boolean, val at: Long = 0)

/** A Hugging Face repo with GGUF files, from a search. */
data class HfModel(val repo: String, val downloads: Long, val likes: Long)
data class HfFile(val name: String, val size: Long)
/** The GGUF files of one repo, smallest first. [ram] is the memory of the phone in bytes. */
data class HfFiles(val repo: String, val files: List<HfFile>, val ram: Long)

/** The pi harness for cloud providers: [installed], a running install ([installing], [line]) and the provider keys. */
data class PiProviders(val installed: Boolean, val installing: Boolean, val line: String, val list: List<PiProvider>)
data class PiProvider(val id: String, val name: String, val hasKey: Boolean)

/** An agent (harness) that a person can install or remove. [busy] is "install" or "remove" while a job runs; [line] is its last output line. */
data class Agent(val id: String, val name: String, val about: String, val installed: Boolean, val busy: String?, val line: String, val error: String?)

/** The state of the "update everything" run. */
/** The update of the Linux system and the agents: [step] of [steps] done, and the last lines of its output. */
data class SystemUpdate(
    val running: Boolean = false, val line: String = "", val error: String? = null,
    val step: Int = 0, val steps: Int = 0, val log: List<String> = emptyList(),
)

/** A git host account (GitHub or GitLab). [user] is the signed-in name, or null. [state]: idle, waiting (for the code at [url]), working, installing. */
data class Account(
    val id: String, val name: String, val host: String, val installed: Boolean, val user: String?,
    val state: String, val code: String?, val url: String?, val error: String?,
)

/** A Claude Code account: [harness] is "claude" for the main one and "claude_<id>" for the others. */
data class ClaudeAccount(val id: String, val harness: String, val name: String, val signedIn: Boolean)

/** One earlier chat that can be resumed. [modified] is epoch milliseconds. */
data class HistoryEntry(val id: String, val harness: String, val cwd: String, val title: String, val modified: Long)

/**
 * What a working Claude Code window says about itself: its spinner word ("Cascading"), the time of the turn at the
 * moment agentd sent it, and the tokens that came down. The app counts the time on from [elapsedMs].
 */
data class Working(val verb: String, val elapsedMs: Long?, val tokens: Long?, val at: Long = System.currentTimeMillis())

/** A message that waits for the running turn to end. agentd sends it when the agent stops. */
data class Queued(val id: String, val text: String)

/** The id prefix of a message shown at send time, before the transcript has it. */
internal const val PENDING = "pending-"

/** The time that a chat, usage or working message of a session switch waits for the answer of agentd to the attach. */
private const val SETTLE_MS = 1500L
private var liveSeq = 0

/** The live stats of one Local AI model. The speeds are averages in tokens a second since the server started. */
data class LocalStats(val running: Boolean, val promptTps: Double = 0.0, val genTps: Double = 0.0, val busy: Boolean = false, val rssMb: Int = 0)

data class Models(val list: List<Model>, val efforts: List<String>, val ready: Boolean, val info: String = "")

/** A slash command for the chat box hints. */
data class Command(val name: String, val description: String)

/** An image from agentd: a transcript image ("tx:…") or an image file that a reply names. */
sealed interface Pic {
    data object Loading : Pic
    data class Ready(val bitmap: ImageBitmap) : Pic
    data class Failed(val error: String) : Pic
}

/** The names of the Claude Code accounts by harness, for the labels of sessions. */
object ClaudeAccountNames {
    @Volatile var byHarness: Map<String, String> = emptyMap()
}

/** The name the app shows for a harness. */
fun harnessLabel(id: String) = when {
    id.startsWith("claude_") -> "Claude Code · ${ClaudeAccountNames.byHarness[id] ?: id.removePrefix("claude_")}"
    else -> harnessLabelOf(id)
}

private fun harnessLabelOf(id: String) = when (id) {
    "claude" -> "Claude Code"
    "opencode" -> "OpenCode"
    "openrouter" -> "Claude Code · OpenRouter"
    "pi" -> "Oh My Pi"
    "local" -> "Oh My Pi · on this phone"
    "codex" -> "Codex"
    "shell" -> "Shell"
    else -> id
}

/** One line under the harness chips: what the harness is and what it needs. */
fun harnessHint(id: String) = when (id) {
    "codex" -> "OpenAI's coding agent. Sign in with ChatGPT or an API key in the chat."
    "claude" -> "Anthropic's coding agent. Claude models need a Claude sign-in; Go and OpenRouter models need a key in Settings."
    "opencode" -> "An open coding agent. Free models need no account. Slow with a model on this phone."
    "pi" -> "A light agent. The best fit for models on this phone; cloud models need a key in Settings."
    "local" -> "Oh My Pi on a model that runs on this phone. No account. Small models struggle with long tasks."
    "shell" -> "A plain terminal in the Linux system."
    else -> ""
}

/** One message from agentd that the UI shows once: a capture, an upload path or an error. */
sealed interface Event {
    data class Uploaded(val path: String) : Event
    data class Failed(val error: String) : Event
    data class Trashed(val name: String, val to: String) : Event
    data class Cloned(val name: String) : Event
    data class Reported(val path: String) : Event

    /** A path that an agent named, resolved by agentd. */
    data class Opened(val path: String, val dir: Boolean) : Event

    /** [kind] is "done" or "waiting". */
    data class Alert(val session: String, val kind: String, val title: String, val text: String) : Event
}

/**
 * The WebSocket link to agentd (docs/PROTOCOL.md). It connects again 2 s after a drop.
 * Every callback runs on the main thread.
 */
class Agentd(private val url: String) {
    val connected = MutableStateFlow(false)
    val sessions = MutableStateFlow<List<Session>>(emptyList())

    /** True after the first session list of this run: before it, an empty list means nothing. */
    val sessionsKnown = MutableStateFlow(false)
    val projects = MutableStateFlow<List<Project>>(emptyList())
    /** The branches of the workspace that New chat asked about. */
    val branchInfo = MutableStateFlow<BranchInfo?>(null)
    /** The folder a chat can use after "branch-use": the workspace itself, or a new worktree. */
    val branchReady = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** The repos that "Find repos" found, not in the list yet. Null: no scan yet. */
    val foundRepos = MutableStateFlow<List<String>?>(null)
    val repos = MutableStateFlow<List<Repo>?>(null)
    val history = MutableStateFlow<List<HistoryEntry>?>(null)
    val accounts = MutableStateFlow<List<Account>>(emptyList())
    /** The Claude Code accounts. The first is the main one. */
    val claudeAccounts = MutableStateFlow<List<ClaudeAccount>>(emptyList())
    val agents = MutableStateFlow<List<Agent>>(emptyList())
    val system = MutableStateFlow(SystemUpdate())
    val dir = MutableStateFlow<DirListing?>(null)
    val file = MutableStateFlow<FileView?>(null)
    val harness = MutableStateFlow(listOf("claude", "opencode", "local", "shell"))
    /** The attached session as agentd last reported it. */
    val current = MutableStateFlow<Session?>(null)
    val events = MutableSharedFlow<Event>(extraBufferCapacity = 64) // Room for many uploads of one pick at once.

    /** The OpenCode sign-in step, and the accounts OpenCode lists (null until asked). */
    val ocAuth = MutableStateFlow<OcAuth?>(null)
    val ocAccounts = MutableStateFlow<List<String>?>(null)
    val chat = MutableStateFlow<List<ChatItem>>(emptyList())
    /** The text of a prompt that a Stop gave back to the chat box. The screen takes it and clears it. */
    val takenBack = MutableStateFlow<String?>(null)
    /** The text of the bubble that moved back to the chat box: a late transcript line of it is not shown. */
    private var takenBackText: String? = null
    /** The spinner of a working window: the flavour text, the time and the tokens. Null when no window works. */
    val working = MutableStateFlow<Working?>(null)
    /** The messages that wait for the running turn to end, in the order they go in. */
    val queue = MutableStateFlow<List<Queued>>(emptyList())
    /** False when the attached window has no transcript, for example the shell harness. */
    val chatAvailable = MutableStateFlow(true)
    val usage = MutableStateFlow<Usage?>(null)
    /** Live plan limits (5 h, 7 d) from agentd, every 30 s. Newer than the status line values. */
    /** The live plan limits of each Claude Code account, by harness ("claude", "claude_<id>"). */
    val limits = MutableStateFlow<Map<String, Pair<Limit?, Limit?>>>(emptyMap())
    val commands = MutableStateFlow<List<Command>>(emptyList())
    /** The scroll state of the shown pane, for the slider at the side of the terminal. */
    val scrollbar = MutableStateFlow(Scrollbar())
    /** The shells installed in the userland, for the shell setting. */
    val shells = MutableStateFlow<List<String>>(emptyList())
    /** Images by source. An entry exists once the UI asks for the image. */
    val images = mutableStateMapOf<String, Pic>()

    /** The Local AI models by id, in the order agentd sends them. */
    val local = MutableStateFlow<Map<String, LocalAi>>(emptyMap())

    /** The storage screen: the scanned folder and the build caches. */
    val storage = MutableStateFlow<StorageDir?>(null)
    val caches = MutableStateFlow<Caches?>(null)

    /** The Hugging Face search: results, the files of one repo, and the last error. */
    val hfResults = MutableStateFlow<List<HfModel>?>(null)
    val hfFiles = MutableStateFlow<HfFiles?>(null)
    val hfError = MutableStateFlow<String?>(null)

    /** The state of the pi harness; null until agentd answers. */
    val pi = MutableStateFlow<PiProviders?>(null)

    /** The live stats by Local AI model id. */
    val localStats = MutableStateFlow<Map<String, LocalStats>>(emptyMap())

    /** Model lists by harness name. */
    val models = MutableStateFlow<Map<String, Models>>(emptyMap())

    /** Terminal bytes of the attached session. */
    var onBytes: (ByteArray) -> Unit = {}

    /** A services command from the CLI: (command, id, lines) as the answer, or null. The app owns the services. */
    var onServices: ((String, String?, Int) -> JSONObject?)? = null

    /**
     * A command of meowtty-run (see [RunCommand]): sends each output line to the first callback.
     * The second callback gets the function that stops the command.
     */
    var onRun: ((JSONObject, (JSONObject) -> Unit, (() -> Unit) -> Unit) -> Unit)? = null
    private val runs = java.util.concurrent.ConcurrentHashMap<Int, () -> Unit>()

    private val main = Handler(Looper.getMainLooper())

    /** Runs a command of meowtty-run in its own thread and streams the output lines back, then {done, code}. */
    private fun run(m: JSONObject) {
        val req = m.optInt("req", -1)
        if (m.optBoolean("cancel")) { runs.remove(req)?.invoke(); return }
        fun out(j: JSONObject) { ws?.send(j.put("t", "run").put("req", req).toString()) }
        // agentd sends the command to every link of the app. Only the main link has a handler; a bubble link stays
        // silent, or its answer would come first and fail the command.
        val handler = onRun ?: return
        handler(m, { j -> if (j.optBoolean("done")) runs.remove(req); out(j) }, { runs[req] = it })
    }

    /** The calls of `meowtty-api` (see [ApiCommand]): the command and its text in, the answer out. Set by the app. */
    var onApi: ((String, String) -> JSONObject)? = null

    /** Answers a call of the CLI (meowtty-api). Runs on its own thread: the clipboard waits for the main thread. */
    private fun api(m: JSONObject) {
        val req = m.optInt("req", -1)
        // Only the main link answers. A bubble link stays silent, as in [run].
        val handler = onApi ?: return
        val answer = runCatching { handler(m.optString("cmd"), m.optString("text")) }.getOrNull()
            ?: JSONObject().put("ok", false).put("error", "The call failed")
        ws?.send(answer.put("t", "api").put("req", req).toString())
    }

    /** Answers a services command of the CLI (meowtty-svc). Runs on its own thread: the command can wait for the service. */
    private fun svc(m: JSONObject) {
        val req = m.optInt("req", -1)
        // Only the main link knows the services. A bubble link stays silent, as in [run].
        val handler = onServices ?: return
        val answer = runCatching { handler(m.optString("cmd"), m.optString("id").ifBlank { null }, m.optInt("lines", 200)) }.getOrNull()
            ?: JSONObject().put("ok", false).put("error", "The services command failed")
        ws?.send(answer.put("t", "svc").put("req", req).toString())
    }
    private val http = OkHttpClient()
    private var ws: WebSocket? = null
    private var token = ""
    private var closed = true

    /** True after [open] and until [close]: the app wants this link up. */
    val linkWanted get() = !closed

    /** Connects, unless the link is open already with this token. */
    fun open(token: String) {
        if (!closed && this.token == token) return
        this.token = token
        closed = false
        connect()
    }

    fun close() {
        closed = true
        ws?.close(1000, null)
        ws = null
    }

    private fun connect() {
        val request = Request.Builder().url("$url/?token=$token").build()
        ws = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = main.post {
                connected.value = true
                send("list")
                send("local-status")
                send("pi-status")
            }.let {}

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val data = bytes.toByteArray()
                main.post { onBytes(data) }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val m = JSONObject(text)
                // Decode images here, off the main thread.
                if (m.optString("t") == "image") {
                    val src = m.getString("src")
                    val pic = if (m.has("data")) decode(m.getString("data")) else Pic.Failed(m.optString("error"))
                    main.post { images[src] = pic }
                } else if (m.optString("t") == "run") {
                    Thread { run(m) }.start()
                } else if (m.optString("t") == "api") {
                    Thread { api(m) }.start()
                } else if (m.optString("t") == "svc") {
                    // A services command waits until the service really started or stopped: off the main thread.
                    Thread { svc(m) }.start()
                } else {
                    main.post { handle(m) }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = dropped(webSocket, reason)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                dropped(webSocket, t.message ?: "connection failed")
        })
    }

    private fun dropped(socket: WebSocket, reason: String) = main.post {
        if (socket !== ws) return@post
        connected.value = false
        if (reason == "bad token") events.tryEmit(Event.Failed("agentd refused the token"))
        if (!closed) main.postDelayed({ if (!closed) connect() }, 2000)
    }.let {}

    /**
     * After [attach], messages of the session before can still be on the way. A chat, usage or working message waits until agentd
     * answers the attach (its queue message names the session), or until [SETTLE_MS] pass, so a lost answer never blanks the chat.
     */
    private var settling: String? = null
    private var settleUntil = 0L

    private fun handle(m: JSONObject) {
        val type = m.optString("t")
        if (settling != null && (type == "chat" || type == "usage" || type == "working")) {
            if (System.currentTimeMillis() < settleUntil) return
            settling = null
        }
        when (type) {
            "opened" -> events.tryEmit(Event.Opened(m.getString("path"), m.getBoolean("dir")))
            "sessions" -> {
                sessionsKnown.value = true
                val list = m.getJSONArray("list")
                sessions.value = (0 until list.length()).map { session(list.getJSONObject(it)) }
                val h = m.getJSONArray("harness")
                harness.value = (0 until h.length()).map { h.getString(it) }
            }
            "status" -> {
                val s = m.optJSONObject("session")?.let(::session)
                current.value = s
                if (s != null) sessions.value = sessions.value.map { if (it.name == s.name) s else it }
            }
            "created" -> {
                send("list")
                attach(m.getString("session"))
            }
            "reported" -> events.tryEmit(Event.Reported(m.getString("path")))
            "interface" -> send("list")
            "killed", "detached" -> send("list")
            "projects" -> {
                val list = m.getJSONArray("list")
                projects.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    val git = o.optJSONObject("git")
                    Project(o.getString("name"), o.getString("path"), git?.getString("branch"), git?.getInt("changed") ?: 0, o.optBoolean("saved"))
                }
            }
            "system" -> system.value = SystemUpdate(
                m.getBoolean("running"), m.optString("line"), m.text("error"), m.optInt("step"), m.optInt("steps"),
                m.optJSONArray("log")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(),
            )
            "agents" -> {
                val list = m.getJSONArray("list")
                agents.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    Agent(o.getString("id"), o.getString("name"), o.getString("about"), o.getBoolean("installed"), o.text("busy"), o.optString("line"), o.text("error"))
                }
            }
            "accounts" -> {
                val list = m.getJSONArray("list")
                accounts.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    Account(
                        o.getString("id"), o.getString("name"), o.getString("host"), o.getBoolean("installed"), o.text("user"),
                        o.getString("state"), o.text("code"), o.text("url"), o.text("error"),
                    )
                }
            }
            "claude-accounts" -> {
                val list = m.getJSONArray("list")
                claudeAccounts.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    ClaudeAccount(o.getString("id"), o.getString("harness"), o.getString("name"), o.getBoolean("signedIn"))
                }
                ClaudeAccountNames.byHarness = claudeAccounts.value.associate { it.harness to it.name }
            }
            "history" -> {
                val list = m.getJSONArray("list")
                history.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    HistoryEntry(o.getString("id"), o.getString("harness"), o.getString("cwd"), o.getString("title"), o.getLong("modified"))
                }
            }
            "dir" -> {
                val list = m.getJSONArray("entries")
                dir.value = DirListing(
                    m.getString("path"), m.text("parent"),
                    (0 until list.length()).map {
                        val o = list.getJSONObject(it)
                        FileEntry(o.getString("name"), o.getBoolean("dir"), o.getLong("size"))
                    },
                )
            }
            "file" -> file.value = FileView(
                m.getString("path"), m.getLong("size"), m.getBoolean("binary"), m.optBoolean("truncated"), m.getString("text"),
            )
            "repos" -> {
                val list = m.getJSONArray("list")
                repos.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    Repo(o.getString("nameWithOwner"), o.getBoolean("isPrivate"), o.optString("description"))
                }
            }
            "chat" -> {
                val list = m.getJSONArray("items")
                // A reset (a new transcript file) keeps the bubbles that the user sent and the transcript has not shown yet.
                var items = if (m.optBoolean("reset")) chat.value.filter { it is ChatItem.User && it.id.startsWith(PENDING) } else chat.value
                for (i in 0 until list.length()) items = merge(items, list.getJSONObject(i))
                chat.value = items
                if (m.has("available")) chatAvailable.value = m.getBoolean("available")
            }
            "taken-back" -> takenBack.value = m.getString("text")
            "queue" -> {
                if (m.optString("session") == settling) settling = null
                val list = m.getJSONArray("list")
                queue.value = (0 until list.length()).map { list.getJSONObject(it).let { o -> Queued(o.getString("id"), o.getString("text")) } }
            }
            "working" -> working.value = m.optJSONObject("working")?.let { s ->
                Working(s.optString("verb"), if (s.has("elapsedMs") && !s.isNull("elapsedMs")) s.getLong("elapsedMs") else null,
                    if (s.has("tokens") && !s.isNull("tokens")) s.getLong("tokens") else null)
            }
            "usage" -> usage.value = m.optJSONObject("usage")?.let { u ->
                Usage(
                    u.optJSONObject("fiveHour")?.let(::limit),
                    u.optJSONObject("sevenDay")?.let(::limit),
                    u.optJSONObject("context")?.takeIf { it.has("used_percentage") && !it.isNull("used_percentage") }?.let {
                        Context(
                            it.getDouble("used_percentage").toFloat(),
                            it.optLong("total_input_tokens"),
                            it.optLong("context_window_size"),
                        )
                    },
                    u.text("model"),
                    u.text("modelId"),
                    u.text("effort"),
                    if (u.has("cost") && !u.isNull("cost")) u.getDouble("cost") else null,
                    if (u.has("tokens") && !u.isNull("tokens")) u.getLong("tokens") else null,
                    u.optJSONArray("windows")?.let { w -> (0 until w.length()).map { i -> w.getJSONObject(i).let { o -> Window(o.getString("label"), limit(o)) } } }.orEmpty(),
                    u.optJSONObject("cache")?.let { c ->
                        Cache(c.optString("ttl"), c.optLong("expiresAt"), c.takeIf { it.has("hitRatio") && !it.isNull("hitRatio") }?.getDouble("hitRatio"),
                            c.takeIf { it.has("coldTokens") && !it.isNull("coldTokens") }?.getLong("coldTokens"))
                    } ?: usage.value?.cache, // A status line with no cache data keeps the last clock: the bar must not vanish.
                )
            }
            "local" -> {
                local.value += m.getString("model") to LocalAi(
                    m.getString("name"), m.getString("size"), m.getString("state"), m.optString("line"), m.optBoolean("custom"),
                )
                if (m.getString("state") == "ready") send("models", "harness" to "local")
            }
            "local-gone" -> { local.value -= m.getString("model"); send("models", "harness" to "local") }
            "hf-results" -> {
                val l = m.getJSONArray("models")
                hfError.value = null
                hfResults.value = (0 until l.length()).map { i -> l.getJSONObject(i).let { HfModel(it.getString("repo"), it.optLong("downloads"), it.optLong("likes")) } }
            }
            "hf-files" -> {
                val l = m.getJSONArray("files")
                hfError.value = null
                hfFiles.value = HfFiles(m.getString("repo"), (0 until l.length()).map { i -> l.getJSONObject(i).let { HfFile(it.getString("name"), it.optLong("size")) } }, m.optLong("ram"))
            }
            "storage" -> {
                val l = m.getJSONArray("entries")
                storage.value = StorageDir(
                    m.getString("path"), m.optString("parent").takeIf { m.has("parent") && !m.isNull("parent") && it.isNotEmpty() },
                    (0 until l.length()).map { i -> l.getJSONObject(i).let { StorageEntry(it.getString("name"), it.getString("path"), it.optLong("bytes"), it.optBoolean("dir")) } },
                    m.optBoolean("done"), m.optLong("total"), m.optLong("free"), m.optString("error").ifEmpty { null }, m.optLong("at"),
                )
            }
            "storage-caches" -> {
                val l = m.getJSONArray("items")
                caches.value = Caches(
                    (0 until l.length()).map { i -> l.getJSONObject(i).let { CacheItem(it.getString("path"), it.getString("label"), it.optString("project").ifEmpty { null }, it.optLong("bytes")) } },
                    m.optBoolean("done"), m.optLong("at"),
                )
            }
            "storage-deleted" -> {
                val p = m.getString("path")
                caches.value = caches.value?.let { c -> c.copy(items = c.items.filterNot { it.path == p }) }
                storage.value = storage.value?.let { d -> d.copy(entries = d.entries.filterNot { it.path == p }) }
            }
            "hf-added" -> { hfFiles.value = null; hfResults.value = null }
            "hf-error" -> hfError.value = m.getString("text")
            "pi-providers" -> {
                val l = m.getJSONArray("list")
                pi.value = PiProviders(
                    m.getBoolean("installed"), m.getBoolean("installing"), m.optString("line"),
                    (0 until l.length()).map { l.getJSONObject(it).let { o -> PiProvider(o.getString("id"), o.getString("name"), o.getBoolean("hasKey")) } },
                )
                if (m.getBoolean("installed")) send("models", "harness" to "pi")
            }
            "local-stats" -> localStats.value += m.getString("model") to LocalStats(
                m.getBoolean("running"), m.optDouble("promptTps"), m.optDouble("genTps"), m.optInt("busy") > 0, m.optInt("rssMb"),
            )
            "scrollbar" -> scrollbar.value = Scrollbar(m.optBoolean("mode"), m.optInt("pos"), m.optInt("hist"), m.optInt("rows"))
            "shells" -> m.getJSONArray("list").let { l -> shells.value = (0 until l.length()).map { l.getString(it) } }
            "limits" -> limits.value += m.optString("harness").ifEmpty { "claude" } to (m.optJSONObject("fiveHour")?.let(::limit) to m.optJSONObject("sevenDay")?.let(::limit))
            "models" -> {
                val list = m.getJSONArray("list")
                val efforts = m.getJSONArray("efforts")
                models.value += m.getString("harness") to Models(
                    (0 until list.length()).map { list.getJSONObject(it).let { o -> Model(o.getString("id"), o.getString("name"), o.optString("group"), o.optString("note"), o.optBoolean("usable", true), o.optJSONArray("efforts")?.let { e -> (0 until e.length()).map { i -> e.getString(i) } }.orEmpty()) } },
                    (0 until efforts.length()).map { efforts.getString(it) },
                    m.getBoolean("ready"),
                    m.optString("info"),
                )
            }
            "commands" -> {
                val list = m.getJSONArray("list")
                commands.value = (0 until list.length()).map {
                    list.getJSONObject(it).let { o -> Command(o.getString("name"), o.optString("description")) }
                }
            }
            "ocauth-state" -> ocAuth.value = OcAuth(
                m.getString("kind"), m.text("title"),
                m.optJSONArray("options")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
                m.optInt("selected"), m.optBoolean("secret"), m.text("url"), m.text("code"), m.text("hint"), m.text("text"),
            )
            "ocauth-list" -> ocAccounts.value = m.getJSONArray("lines").let { a -> (0 until a.length()).map { a.getString(it) } }
            "branches" -> branchInfo.value = BranchInfo(
                m.getString("path"), m.getString("current"), m.getJSONArray("list").let { a -> List(a.length()) { a.getString(it) } }, m.getBoolean("dirty"),
            )
            "branch-ready" -> branchReady.tryEmit(m.getString("path"))
            "workspace-found" -> foundRepos.value = m.getJSONArray("list").let { a -> List(a.length()) { a.getString(it) } }
            "cloned" -> events.tryEmit(Event.Cloned(m.getString("name")))
            "alert" -> events.tryEmit(Event.Alert(m.getString("session"), m.getString("kind"), m.optString("title"), m.optString("text")))
            "trashed" -> events.tryEmit(Event.Trashed(m.getString("name"), m.getString("to")))
            "uploaded" -> events.tryEmit(Event.Uploaded(m.getString("path")))
            "error" -> events.tryEmit(Event.Failed(m.getString("error")))
        }
    }

    /** A string field, or null when it is missing, JSON null or blank. */
    private fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).ifBlank { null }

    private fun limit(o: JSONObject) = Limit(o.optDouble("used_percentage", 0.0).toFloat(), o.optLong("resets_at"))

    /** Adds one item. A tool result goes into its tool card. */
    private fun merge(items: List<ChatItem>, o: JSONObject): List<ChatItem> = when (o.getString("kind")) {
        "user" -> {
            val user = ChatItem.User(o.getString("id"), o.getString("text"), o.optLong("ts").takeIf { it > 0 })
            // A prompt that a Stop gave back to the chat box is not a bubble when its late transcript line comes.
            val back = takenBackText
            if (back != null && user.text.trim() == back.trim()) {
                takenBackText = null
                items
            } else {
                // The transcript line replaces the bubble shown at send time: the one with the same text, else the oldest.
                val pending = items.filter { it is ChatItem.User && it.id.startsWith(PENDING) }
                val sent = pending.firstOrNull { (it as ChatItem.User).text.trim() == user.text.trim() } ?: pending.firstOrNull()
                if (sent != null) items.map { if (it === sent) user.copy(key = (sent as ChatItem.User).key) else it } else items + user
            }
        }
        "text" -> {
            val id = o.getString("id")
            val ts = o.optLong("ts").takeIf { it > 0 }
            val speed = o.optDouble("speed", -1.0).takeIf { it >= 0 }
            // The final reply takes the row key of the live bubble. Each live bubble has its own key.
            val live = items.firstOrNull { it is ChatItem.Reply && it.id == "live" } as ChatItem.Reply?
            val reply = ChatItem.Reply(id, o.getString("text"), ts, speed, live?.key ?: if (id == "live") "live-${liveSeq++}" else id)
            // The final reply replaces the live bubble.
            val base = if (id == "live") items else items.filterNot { (it is ChatItem.Reply && it.id == "live") || (it is ChatItem.Thinking && it.id == "live-think") }
            val idx = base.indexOfLast { it is ChatItem.Reply && it.id == id }
            if (idx >= 0) base.toMutableList().apply { set(idx, reply) } else base + reply
        }
        "thinking" -> {
            val id = o.getString("id")
            val think = ChatItem.Thinking(id, o.getString("text"), o.optLong("ts").takeIf { it > 0 })
            // The final thinking replaces the live one.
            val base = if (id == "live-think") items else items.filterNot { it is ChatItem.Thinking && it.id == "live-think" }
            val idx = base.indexOfLast { it is ChatItem.Thinking && it.id == id }
            if (idx >= 0) base.toMutableList().apply { set(idx, think) } else base + think
        }
        "error" -> items + ChatItem.Failure(o.getString("id"), o.getString("text"), o.optLong("ts").takeIf { it > 0 })
        "image" -> items + ChatItem.Image(o.getString("id"), o.getString("src"), o.optLong("ts").takeIf { it > 0 })
        "tool" -> {
            val input = o.optJSONObject("input")
            val fields = input?.keys()?.asSequence()?.associateWith { input.get(it).let { v -> if (v is String) v else v.toString() } }
            items + ChatItem.Tool(o.getString("id"), o.getString("name"), fields ?: emptyMap(), ts = o.optLong("ts").takeIf { it > 0 })
        }
        "result" -> {
            val tool = o.getString("tool")
            items.map {
                if (it is ChatItem.Tool && it.id == tool) {
                    val pics = o.optJSONArray("images")
                    it.copy(
                        result = o.getString("text"),
                        error = o.optBoolean("error"),
                        images = if (pics == null) emptyList() else (0 until pics.length()).map { i -> pics.getString(i) },
                    )
                } else it
            }
        }
        else -> items
    }

    private fun session(o: JSONObject) = Session(
        o.getString("name"), o.getString("path"), o.getString("window"), o.getString("title"), o.getBoolean("busy"),
        o.optBoolean("ready", true),
        o.text("mode"),
        o.optJSONObject("prompt")?.let { p ->
            val list = p.getJSONArray("options")
            Prompt(
                p.optString("question"), p.optString("detail"), (0 until list.length()).map { list.getString(it) }, p.optInt("selected"), p.optString("kind"),
                p.optJSONArray("form")?.let { f ->
                    (0 until f.length()).map { i ->
                        val q = f.getJSONObject(i)
                        val opts = q.getJSONArray("options")
                        FormQuestion(q.optString("question"), q.optString("header"), q.optBoolean("multi"),
                            (0 until opts.length()).map { j -> opts.getJSONObject(j).let { FormOption(it.optString("label"), it.optString("description")) } })
                    }
                }.orEmpty(),
            )
        },
        o.optJSONObject("login")?.let {
            Login(it.optString("url").ifBlank { null }, it.optBoolean("code"), it.optString("title").ifBlank { null }, it.optString("hint").ifBlank { null }, it.optString("shown").ifBlank { null }, it.optBoolean("key"), it.optBoolean("back"))
        },
        o.optInt("shells"),
        o.text("suggestion"),
        o.optJSONObject("waiting")?.let { Waiting(it.optString("type"), it.optString("message")) },
        o.optBoolean("headless"),
    )

    /** The session the UI wants. The terminal view attaches it when it knows its size. */
    val wanted = MutableStateFlow<String?>(null)

    fun attach(name: String) {
        // The chat and the usage on screen belong to the session before: drop them, so they do not show under the new one.
        if (wanted.value != name) {
            chat.value = emptyList(); usage.value = null; working.value = null
            settling = name; settleUntil = System.currentTimeMillis() + SETTLE_MS
        }
        wanted.value = name
    }

    /** Shows a message you sent at once. The transcript line replaces it when the agent writes it. */
    fun echo(text: String) {
        takenBackText = null
        chat.value = chat.value + ChatItem.User("$PENDING${pendingSeq++}", text, System.currentTimeMillis())
    }

    /** Moves a cancelled prompt out of the chat and back to the chat box: its bubble goes, a late line stays out. */
    fun restore(text: String) {
        takenBackText = text
        val list = chat.value.toMutableList()
        val i = list.indexOfLast { it is ChatItem.User && it.text.trim() == text.trim() }
        if (i >= 0) { list.removeAt(i); chat.value = list }
    }

    private var pendingSeq = 0

    fun send(type: String, vararg fields: Pair<String, Any?>) {
        val o = JSONObject().put("t", type)
        for ((k, v) in fields) o.put(k, v)
        ws?.send(o.toString())
    }

    /** Asks agentd for an image once. The result lands in [images]. */
    fun image(src: String) {
        if (src in images) return
        images[src] = Pic.Loading
        send("image", "src" to src)
    }

    /** Decodes at most about 2048 px on the long side, to keep memory low. */
    private fun decode(b64: String): Pic {
        val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        return if (bitmap == null) Pic.Failed("not a readable image") else Pic.Ready(bitmap.asImageBitmap())
    }

    fun keys(data: ByteArray) {
        ws?.send(data.toByteString())
    }
}
