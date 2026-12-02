package com.spizganed.mtty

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
import org.json.JSONArray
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
    /** Chat only: the tool call ids of the shells that still run, so the chip lists those and no finished one. */
    val shellTools: List<String> = emptyList(),
    /** Chat only: the CronCreate call ids of the scheduled jobs that this agent process still runs. */
    val cronTools: List<String> = emptyList(),
    /** The conversation id of the agent (any agent since D1). A resume of it opens this session. */
    val chat: String? = null,
    /** Claude Code at a plan limit: the reset and the other accounts. Null when no limit stops it. */
    val limit: UsageLimit? = null,
    /** Chat only: a newer version of the agent is out (Codex checks it itself). The terminal asks on its own screen. */
    val update: AgentUpdate? = null,
    /** What the agent can do in this mode (mttyd, agents.js). Null: an old mttyd, so the app keeps its old rules. */
    val caps: Caps? = null,
    /** The chat runs in a process outside mtty: the window follows it read only (mttyd refuses a send while it runs). */
    val external: Boolean = false,
    /** The first part of the last reply (mttyd keeps it from the end of each turn), and when that turn ended (ms). */
    val reply: String? = null,
    val replyAt: Long = 0,
    /** The project of [path] (the first folder under ~/projects); null: a folder of the phone. */
    val project: String? = null,
)

/** The capability booleans of a session or an agent. A key that mttyd leaves out is false. */
data class Caps(private val on: Set<String>) {
    fun has(key: String) = key in on
    companion object {
        fun from(o: JSONObject?): Caps? = o?.let { c -> Caps(c.keys().asSequence().filter { c.optBoolean(it) }.toSet()) }
    }
}

/** A newer agent: [agent] is the id for agent-install, [have] the installed version. */
data class AgentUpdate(val agent: String, val name: String, val version: String, val have: String)

/**
 * A usage limit that stops a chat, of any agent. [resetsAt] and [LimitAccount.resetsAt] are seconds since 1970. [wait]: mttyd sends
 * the last message again at [at] (every limit waits by itself until the user taps Don't Continue). [retry]: the agent named no
 * reset, so [at] is a try again in 15 minutes. [accounts]: the other Claude Code accounts (empty for other agents).
 */
data class UsageLimit(val resetsAt: Long?, val accounts: List<LimitAccount>, val wait: Boolean = false, val at: Long? = null, val retry: Boolean = false)
/** Another Claude Code account: [used] is the last seen use in percent (null: never seen), [resetsAt] is set while it is at a limit. */
data class LimitAccount(val harness: String, val name: String, val signedIn: Boolean, val used: Int?, val resetsAt: Long?)

/** [type] is the Notification type of Claude Code ("permission_prompt", "elicitation_dialog") or "dialog". */
data class Waiting(val type: String, val message: String)

/** The Claude Code sign-in on the screen: the OAuth [url], and [code] when it waits for the pasted code. */
data class Login(
    val url: String?, val code: Boolean, val title: String? = null, val hint: String? = null, val shown: String? = null, val key: Boolean = false, val back: Boolean = false,
)

/** A choice on the agent screen: a permission, the folder trust, a question. [selected] is the highlighted option. */
data class Prompt(
    val question: String, val detail: String, val options: List<String>, val selected: Int,
    /** "permission": a tool asks to run (mttyd holds it in a hook). "form": the questions of Claude Code. Empty: a choice read from the screen. */
    val kind: String = "", val form: List<FormQuestion> = emptyList(),
)
data class FormOption(val label: String, val description: String)
data class FormQuestion(val question: String, val header: String, val multi: Boolean, val options: List<FormOption>)

/** [branch] is null when the folder is not a git repo. */
/**
 * A project of ~/projects. A group folder of repos (mttyd `repoGroup`) is one project: [path] is its main repo, [dir] the folder,
 * [repos] the other repos in it.
 */
data class Project(
    val name: String, val path: String, val branch: String?, val changed: Int, val saved: Boolean = false,
    val dir: String? = null, val repos: List<Project> = emptyList(),
    /** The icon file of the project (mttyd/projecticon.js), or null. */
    val icon: String? = null,
)

/** The branches of the workspace at [path]: [current] is checked out, [dirty] means uncommitted changes. */
data class BranchInfo(val path: String, val current: String, val list: List<String>, val dirty: Boolean)

data class Repo(val name: String, val private: Boolean, val description: String)

/** One entry of the chat view, from the Claude Code transcript (the Reader in docs/PLAN.md). */
sealed interface ChatItem {
    val id: String

    /** The key of the list row. It stays the same when a bubble gets its final id, so the row does not flash. */
    val key: String get() = id

    /**
     * A message of the user. [cid] and [send] are set on a bubble that this app sent and the transcript has not shown yet:
     * [error] says why it failed. A transcript line has none of them.
     */
    /** [images]: the pictures of a message that has no transcript line yet (sent now, or queued). Its bubble shows them. */
    data class User(
        override val id: String, val text: String, val ts: Long? = null, override val key: String = id,
        val cid: String? = null, val send: Send? = null, val error: String? = null, val images: List<String> = emptyList(),
    ) : ChatItem
    data class Reply(override val id: String, val text: String, val ts: Long? = null, val speed: Double? = null, override val key: String = id) : ChatItem

    /** The thinking of the model. The id "live-think" is the part that streams now; the transcript item replaces it ([mergeThinking]). */
    data class Thinking(override val id: String, val text: String, val ts: Long? = null, override val key: String = id) : ChatItem

    /** A turn that failed: the error text of the provider, for example a model that is no longer served. */
    data class Failure(override val id: String, val text: String, val ts: Long? = null) : ChatItem

    /**
     * A system line: a finished background task, a monitor event or a scheduled prompt. It is no message of the user or the agent.
     * [tool]: the tool call that started the finished task (a background subagent), when the agent names it.
     * [task]: a task notification of the agent (a background task ended, or a monitor saw an [event]); [status] says how a task
     * ended (completed, failed, killed, stopped), null for an event.
     */
    data class Notice(
        override val id: String, val text: String, val ts: Long? = null, val tool: String? = null,
        val task: Boolean = false, val event: String? = null, val status: String? = null,
    ) : ChatItem

    /** An image the user sent. [src] is an image source for [Mttyd.image]. */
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
        /** The call starts a subagent: mttyd marks it ([subagentCall] reads the name for an old mttyd). */
        val subagent: Boolean = false,
        /** The subagent works on after the result (a background subagent), until a notice names this call. */
        val running: Boolean = false,
        /** The CLI harness running this subagent (e.g. "claude", "antigravity", "codex"), if known. */
        val harness: String? = null,
        /** Model id reported for this subagent, if known. */
        val model: String? = null,
        /** Effort/thinking level reported for this subagent, if known. */
        val effort: String? = null,
        /** Cross-harness delegate id (from mtty-delegate / MCP delegate), if any. */
        val delegateId: String? = null,
    ) : ChatItem
}

/** One cross-harness delegate run of the attached session (mtty-delegate / MCP delegate). */
data class DelegateRun(
    val id: String, val harness: String, val role: String, val model: String?, val effort: String?,
    val done: Boolean, val error: String?, val startedAt: Long, val endedAt: Long?,
)

/** The steps of one subagent: its own chat. [done] is false while it works. [found] is false when mttyd has no steps for it. */
data class Subagent(
    val tool: String, val title: String, val found: Boolean, val done: Boolean, val items: List<ChatItem>,
    val stats: SubagentStats? = null, val harness: String? = null, val model: String? = null, val effort: String? = null, val delegateId: String? = null,
)

/** What mttyd knows of a subagent (null fields: no data). Times are epoch ms. [cacheTtl] is "5m" or "1h". */
data class SubagentStats(
    val model: String?, val contextUsed: Long?, val contextWindow: Long?, val cacheTtl: String?, val cacheAt: Long?,
    val turns: Int, val toolCalls: Int, val startedAt: Long?, val endedAt: Long?,
) {
    companion object {
        fun from(o: JSONObject?) = o?.let {
            fun long(k: String) = if (it.has(k)) it.optLong(k) else null
            SubagentStats(it.optString("model").ifEmpty { null }, long("contextUsed"), long("contextWindow"), it.optString("cacheTtl").ifEmpty { null }, long("cacheAt"), it.optInt("turns"), it.optInt("toolCalls"), long("startedAt"), long("endedAt"))
        }
    }
}

/** [percent] is 0 to 100. [resetsAt] is in epoch seconds. */
data class Limit(val percent: Float, val resetsAt: Long)

/**
 * The plan limits of one account on the Usage page of all agents: [harness] ("claude", "claude_<id>", "codex"), [agent], its
 * [name], [signedIn], [stale] (the numbers are older than a live answer), [at] (ms of the numbers, 0: unknown) and the limits.
 */
data class AccountUsage(val harness: String, val agent: String, val name: String, val signedIn: Boolean, val stale: Boolean, val at: Long, val usage: Usage)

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
data class Model(val id: String, val name: String, val group: String = "", val note: String = "", val usable: Boolean = true, val efforts: List<String> = emptyList(), val hasEfforts: Boolean = false)

/** The models of one harness. [ready] is false while the harness has no login, for example no OpenCode Go key. */
/** One optional Local AI model. [state] is "none", "installing", "ready" or "failed"; [line] is the last output line. */
/** The scroll state of a tmux pane. [pos] counts lines up from the bottom; [hist] is the lines above the screen. */
data class Scrollbar(val mode: Boolean = false, val pos: Int = 0, val hist: Int = 0, val rows: Int = 0)

/**
 * One earlier chat that can be resumed. [modified] is epoch milliseconds. [external]: it runs in a process outside mtty now.
 * [failed]: the error of a run that never ran a turn (a `claude -p` that failed to sign in). It opens read only, not as a resume.
 */
/** The tokens of one agent on one day (usage history). [cost] only where the agent records it. */
data class UsageTotals(val input: Long, val output: Long, val cacheRead: Long, val cacheWrite: Long, val cost: Double, val turns: Int) {
    /** The tokens that are new on this day: input, output and cache writes. Cache reads cost much less and show apart. */
    val fresh get() = input + output + cacheWrite
}

/** One day of the usage history: [day] is YYYY-MM-DD, [agents] the totals of each agent that ran. */
data class UsageDay(val day: String, val agents: Map<String, UsageTotals>)

/** The usage history: the days, and the totals of the same days by model, by folder and by hour of the day ("0" to "23"). */
data class UsageHistory(val days: List<UsageDay>, val models: Map<String, UsageTotals>, val projects: Map<String, UsageTotals>, val hours: Map<String, UsageTotals>)

/** A hit of the History search: a chat whose messages hold the query, with a quote around the first hit. */
data class SearchHit(val entry: HistoryEntry, val snippet: String, val count: Int)

/** One message of an earlier chat in its preview: from the user ([user]) or a reply of the agent. */
data class PeekMessage(val user: Boolean, val text: String)
/** The messages of the earlier chat [id] of [harness], for the read-only preview (history-peek). */
data class ChatPeek(val harness: String, val id: String, val messages: List<PeekMessage>)

/** The answer to a History search for [q]. [more]: mttyd stopped early (time or count). */
data class ChatSearch(val q: String, val hits: List<SearchHit>, val more: Boolean)

/** The size of a saved chat: [tokens] null when mttyd cannot tell. [exact]: the agent wrote it; else an estimate from the file. */
data class ChatSize(val id: String, val harness: String, val tokens: Long?, val exact: Boolean, val window: Long?)

data class HistoryEntry(val id: String, val harness: String, val cwd: String, val title: String, val modified: Long, val external: Boolean = false, val failed: String? = null, val project: String? = null)

/** One skill of an agent ([SkillsPage]): its SKILL.md [path]; [commandOnly]: only the user's /name starts it. */
data class SkillInfo(val name: String, val description: String, val path: String, val group: String?, val commandOnly: Boolean, val modified: Long)

/** The skills page of [harness]: [canCommandOnly] the agent reads the switch; [shared] the Claude Code skills work here by /name too. */
data class AgentSkills(val harness: String, val list: List<SkillInfo>, val canCommandOnly: Boolean, val shared: Boolean, val error: String? = null)

/** One MCP server of an agent ([McpListPage]). [env] and [headers] are the key names only: mttyd never sends a secret value. */
data class McpServer(val name: String, val transport: String, val enabled: Boolean, val builtin: Boolean, val command: String?, val args: List<String>, val url: String?, val env: List<String>, val headers: List<String>)

/** The MCP servers of [harness]; [error] is the last failure of a save. */
data class AgentMcp(val harness: String, val supported: Boolean, val servers: List<McpServer>, val error: String? = null)

/** One setting of an agent CLI. [value] by [type]: bool Boolean, string String, list List<String>, strings/flags/plugins Map<String, Any?>, permissions Map with "allow" and "deny" lists; null: not set. */
data class ConfigField(val key: String, val type: String, val options: List<String>, val value: Any?)

/** The CLI settings page of [harness]: [hooks] are read-only (event to count). */
data class AgentConfig(val harness: String, val supported: Boolean, val fields: List<ConfigField>, val hooks: List<Pair<String, Int>>, val error: String? = null)

/** The label of a chat that another process runs (a `claude -p` job, an agent in another terminal). */
const val OUTSIDE_LABEL = "Running outside mtty"

/** When a chat of History ran: its age, [OUTSIDE_LABEL] while it runs outside mtty, or "Failed" for a run that never ran a turn. */
internal fun HistoryEntry.whenText() = if (external) OUTSIDE_LABEL else if (failed != null) "Failed" else ago(modified)

/**
 * The agent works: the chat shows a spinner. [detail]: why the agent waits, when it does: a request failed and goes again
 * ("Retry 2/10: No connection to the service · next try in 4 s").
 */
data class Working(val detail: String? = null)

/** A message that waits for the running turn to end. mttyd sends it when the agent stops. */
data class Queued(val id: String, val text: String, val cid: String? = null) {
    /** The pictures that the message attaches: the bubble shows them while it waits. */
    val images: List<String> get() = IMAGE_TAG.findAll(text).map { it.value.trim().removePrefix("@") }.toList()
}

/** The id prefix of a message shown at send time, before the transcript has it. */
internal const val PENDING = "pending-"
/** The id prefix of a bubble that shows a queued message of another window (no bubble of this app has its cid). */
internal const val QUEUED = "${PENDING}q-"

/** The way of a message that this app sent: on its way, in the window or a queue, or failed. */
enum class Send { Sending, Sent, Failed }

/** How long a sent message waits for the answer "sent" of mttyd. Then its bubble turns red and a tap sends it again. */
internal const val SEND_ACK_MS = 20_000L

/** How long a command waits for the link before it fails with "No link to the Linux system". */
internal const val LINK_WAIT_MS = 6_000L

/** An attached file in a sent text: "@/tmp/mtty-attach/NAME" (mttyd upload). */
private val ATTACH_TAG = Regex("""@\S*/mtty-attach/\S+\s*""")
private val IMAGE_TAG = Regex("""@\S*/mtty-attach/\S+\.(png|jpe?g|gif|webp)\s*""", RegexOption.IGNORE_CASE)
/** The words of a message, for a match: the queue and the transcript hold the attachment tags, the early bubble leaves images out. */
internal fun words(text: String) = text.replace(ATTACH_TAG, "").trim()
/** A queued message as its bubble shows it: no image tags (the bubble shows the pictures, [Queued.images]). */
private fun shownText(text: String) = text.replace(IMAGE_TAG, "").trim()

/** The time that a chat, usage or working message of a session switch waits for the answer of mttyd to the attach. */
private const val SETTLE_MS = 1500L
private var liveSeq = 0

/**
 * Inserts [item] after the last non-pending row, so queued and not-yet-confirmed user bubbles stay at the end
 * of the chat while a running turn adds thinking, tool calls, replies or reset items.
 */
internal fun appendBeforePending(items: List<ChatItem>, item: ChatItem): List<ChatItem> {
    val lastReal = items.indexOfLast { !(it is ChatItem.User && it.id.startsWith(PENDING)) }
    val at = lastReal + 1
    return if (at == items.size) items + item else items.toMutableList().apply { add(at, item) }
}

/**
 * Puts a thinking item into the chat. The final item takes the place and the row key of the live one ("live-think").
 * A fixed key stops a ghost row over the step pills and keeps the thinking above the tool calls that follow.
 */
internal fun mergeThinking(items: List<ChatItem>, think: ChatItem.Thinking, keys: MutableMap<String, String> = HashMap()): List<ChatItem> {
    val liveIdx = items.indexOfFirst { it is ChatItem.Thinking && it.id == "live-think" }
    val same = items.indexOfLast { it is ChatItem.Thinking && it.id == think.id }
    val staleLive = liveIdx >= 0 && items.subList(liveIdx + 1, items.size).any {
        (it is ChatItem.User && !it.id.startsWith(PENDING)) || it is ChatItem.Tool || it is ChatItem.Reply
    }
    return when {
        // A new live part, or a part that streams on: the live row keeps its key unless it belongs to an older step/turn.
        think.id == "live-think" ->
            if (liveIdx >= 0 && !staleLive) items.toMutableList().apply { set(liveIdx, think.copy(key = items[liveIdx].key)) }
            else appendBeforePending(if (liveIdx >= 0) items.filterNot { it is ChatItem.Thinking && it.id == "live-think" } else items, think.copy(key = "think-${liveSeq++}"))
        // mttyd sent a final item again: it replaces itself, and the live row goes.
        same >= 0 -> items.toMutableList().apply { set(same, think.copy(key = items[same].key)) }.filterNot { it is ChatItem.Thinking && it.id == "live-think" }
        liveIdx >= 0 -> { keys[think.id] = items[liveIdx].key; items.toMutableList().apply { set(liveIdx, think.copy(key = items[liveIdx].key)) } }
        // A reload of the chat gives the item again: it keeps the key that it took from the live row ([keys]).
        else -> appendBeforePending(items, think.copy(key = keyOf(keys, think.id, items)))
    }
}

/** The row key of an item that comes again: the key that it took from a live row before, while no row has that key; else its id. */
internal fun keyOf(keys: Map<String, String>, id: String, items: List<ChatItem>): String =
    keys[id]?.takeIf { k -> items.none { it.key == k } } ?: id

data class Models(val list: List<Model>, val efforts: List<String>, val ready: Boolean, val info: String = "")

/** A slash command for the chat box hints. */
data class Command(val name: String, val description: String)

/** An image from mttyd: a transcript image ("tx:…") or an image file that a reply names. */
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
    "pimono" -> "pi"
    "local" -> "Oh My Pi · on this phone"
    "codex" -> "Codex"
    "hermes" -> "Hermes"
    "antigravity" -> "Antigravity"
    "cursor" -> "Cursor"
    "grok" -> "Grok"
    "deepseek" -> "DeepSeek"
    "shell" -> "Shell"
    else -> id
}

/** One line under the harness chips: what the harness is and what it needs. */
fun harnessHint(id: String) = when (id) {
    "codex" -> "OpenAI's coding agent. Sign in with ChatGPT or an API key in the chat."
    "claude" -> "Anthropic's coding agent. Claude models need a Claude sign-in; Go and OpenRouter models need a key in Settings."
    "opencode" -> "An open coding agent. Free models need no account. Slow with a model on this phone."
    "pi" -> "Pi with tools built in: LSP, subagents, web search. Cloud models need a key in Settings."
    "pimono" -> "The small agent that Oh My Pi forks. Cloud models need a key in Settings."
    "local" -> "Oh My Pi on a model that runs on this phone. No account. Small models struggle with long tasks."
    "hermes" -> "The self-improving agent of Nous Research. Chat or terminal. Sign In sets its provider."
    "antigravity" -> "Google's terminal coding agent. It replaced Gemini CLI. Sign in with a Google account in the terminal, or add a Google Gemini key in the Oh My Pi accounts."
    "cursor" -> "Cursor's coding agent. Chat or terminal. Needs a Cursor account: run cursor-agent login in a Cursor terminal."
    "grok" -> "xAI's coding agent (Grok Build). Chat or terminal. Sign in once in a Grok terminal, or set XAI_API_KEY."
    "deepseek" -> "DeepSeek Harness, the agent of DeepSeek. Chat only. Put DEEPSEEK_API_KEY in ~/.dsh/.env, or another provider in ~/.dsh/cordis.patch.yml."
    "shell" -> "A plain terminal in the Linux system."
    else -> ""
}

/** One message from mttyd that the UI shows once: a capture, an upload path or an error. */
sealed interface Event {
    data class Uploaded(val path: String) : Event
    data class Failed(val error: String) : Event
    data class Trashed(val name: String, val to: String) : Event
    data class Cloned(val name: String) : Event
    data class Reported(val path: String) : Event

    /** A path that an agent named, resolved by mttyd. */
    /** [line]: the line of a "file:42" link, or null. */
    data class Opened(val path: String, val dir: Boolean, val line: Int? = null) : Event

    /** [kind] is "done" or "waiting". */
    data class Alert(val session: String, val kind: String, val title: String, val text: String, val reply: String? = null) : Event
}

/**
 * The WebSocket link to mttyd (docs/PROTOCOL.md). It connects again 2 s after a drop.
 * Every callback runs on the main thread.
 */
class Mttyd(private val url: String) {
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
    val search = MutableStateFlow<ChatSearch?>(null)
    /** The messages of the earlier chat that the preview shows (history-peek). Null until mttyd answers. */
    val peek = MutableStateFlow<ChatPeek?>(null)
    /** The skills of one agent (Settings, an agent, Skills), and the text of one SKILL.md (path to text; null text: not readable). */
    val skills = MutableStateFlow<AgentSkills?>(null)
    val skillText = MutableStateFlow<Pair<String, String?>?>(null)
    /** The MCP servers and the CLI settings of one agent (Claude Code, Antigravity); mttyd answers every request with the new state. */
    val mcpServers = MutableStateFlow<AgentMcp?>(null)
    val agentConfig = MutableStateFlow<AgentConfig?>(null)
    fun listMcp(harness: String) = send("mcp", "harness" to harness, "action" to "list")
    /** [fields]: name, oldName, transport, enabled, command, args, url, env, headers (a JSONObject; a null value keeps the stored secret). */
    fun saveMcp(harness: String, vararg fields: Pair<String, Any?>) = send("mcp", "harness" to harness, "action" to "save", *fields)
    fun removeMcp(harness: String, name: String) = send("mcp", "harness" to harness, "action" to "remove", "name" to name)
    fun toggleMcp(harness: String, name: String, enabled: Boolean) = send("mcp", "harness" to harness, "action" to "toggle", "name" to name, "enabled" to enabled)
    fun loadAgentConfig(harness: String) = send("agent_config", "harness" to harness)
    /** [set] maps a setting key to its new value, or to JSONObject.NULL to remove the key. */
    fun setAgentConfig(harness: String, set: Map<String, Any?>) = send("agent_config", "harness" to harness, "set" to JSONObject(set.mapValues { it.value ?: JSONObject.NULL }))
    /** The answer to chat-size: the tokens of a saved chat before a resume. */
    val chatSize = MutableStateFlow<ChatSize?>(null)
    val usageHistory = MutableStateFlow<UsageHistory?>(null)
    /** The plan limits of each Claude Code account and of Codex, for the Usage page of all agents (usage-all). */
    val usageAll = MutableStateFlow<List<AccountUsage>?>(null)
    /** The processes of the Linux system (`procs`), for the Processes page. */
    val procs = MutableStateFlow<Procs?>(null)
    /** The metrics of one range (`metrics`: series and summary), for the Metrics page. */
    val metrics = MutableStateFlow<JSONObject?>(null)
    /** Offline speech (mttyd/voice.js): the state of the install, and the listeners of a dictation and of Read Aloud. */
    val voiceStatus = MutableStateFlow<VoiceStatus?>(null)
    @Volatile var onVoiceText: ((String, Boolean) -> Unit)? = null
    @Volatile var onVoiceError: ((String) -> Unit)? = null
    @Volatile var onVoiceSpeech: ((JSONObject) -> Unit)? = null
    /** The events of voice mode (`voice-live`: ready, speech, turn, error); [LiveVoice] sets it. */
    @Volatile var onVoiceLive: ((JSONObject) -> Unit)? = null

    /** The steps of the subagent that the app asked for last ([askSubagent]). Null until mttyd answers. */
    val subagent = MutableStateFlow<Subagent?>(null)
    /** Live cross-harness delegates of the attached session (mtty-delegate / MCP delegate). */
    val delegates = MutableStateFlow<List<DelegateRun>>(emptyList())

    /** Asks mttyd for the steps of the subagent that the tool call [tool] started. The answer lands in [subagent]. */
    fun askSubagent(tool: String) = send("subagent", "tool" to tool)
    /** Stops a running cross-harness delegate by id. */
    fun stopSubagent(id: String) = send("subagent-stop", "id" to id)
    // Until mttyd sends its list. Local models are not in it: they show only once a model is installed.
    val harness = MutableStateFlow(listOf("claude", "opencode", "shell"))
    /** The attached session as mttyd last reported it. */
    val current = MutableStateFlow<Session?>(null)
    val events = MutableSharedFlow<Event>(extraBufferCapacity = 64) // Room for many uploads of one pick at once.
    /** The chat screens that show [Event.Failed] now. With none, the main screen shows it. */
    val errorScreens = java.util.concurrent.atomic.AtomicInteger()

    /** The OpenCode sign-in and the accounts OpenCode lists. */
    val ocAuth = OpenCodeAuthClient(this)
    val chat = MutableStateFlow<List<ChatItem>>(emptyList())
    /**
     * False while no screen shows this link (the app left the screen): mttyd then reads its chat and status less often.
     * Alerts do not depend on it. A bubble link stays visible.
     */
    var visible = true
        set(v) { if (field != v) { field = v; if (connected.value) send("visible", "on" to v) } }
    /** True while an agent of any session works, from mttyd (`wake`). LinkService holds its wake lock then. True until known. */
    val agentsBusy = MutableStateFlow(true)
    /** The text of a prompt that a Stop gave back to the chat box. The screen takes it and clears it. */
    val takenBack = MutableStateFlow<String?>(null)
    /** The text of the bubble that moved back to the chat box: a late transcript line of it is not shown. */
    private var takenBackText: String? = null
    /**
     * The row key that an item took from the row shown before it (item id to key): a user line from the bubble shown at send time,
     * a final reply or thinking from its live bubble. A reload of the chat (a tab switch, a reset) gives the item again: it keeps
     * that key. A new key made the list fade the old row out over the new one, and the fading row stayed on the screen as a
     * ghost bubble (user bugs, 2026-11-26 for user lines, 2026-11-28 for replies).
     */
    private val rowKeys = HashMap<String, String>()
    /** The spinner of a working window: the flavour text, the time and the tokens. Null when no window works. */
    val working = MutableStateFlow<Working?>(null)
    /** The messages that wait for the running turn to end, in the order they go in. */
    val queue = MutableStateFlow<List<Queued>>(emptyList())
    /** False when the attached window has no transcript, for example the shell harness. */
    val chatAvailable = MutableStateFlow(true)
    val usage = MutableStateFlow<Usage?>(null)
    val commands = MutableStateFlow<List<Command>>(emptyList())
    /** The scroll state of the shown pane, for the slider at the side of the terminal. */
    val scrollbar = MutableStateFlow(Scrollbar())
    /** The shells installed in the userland, for the shell setting. */
    val shells = MutableStateFlow<List<String>>(emptyList())
    /** Images by source. An entry exists once the UI asks for the image. */
    val images = mutableStateMapOf<String, Pic>()

    /** The storage screen: the scanned folder and the build caches. */
    val storage = StorageClient(this)

    /** The agents and the update of the Linux system. */
    val agentSetup = AgentSetupClient(this)

    /** The git accounts and the Claude Code accounts. */
    val accountSetup = AccountSetupClient(this)

    /** The Local AI models, their live stats and the pi providers. */
    val localAi = LocalAiClient(this)

    /** The file browser. */
    val files = FilesClient(this)
    /** The Changes screen: git status, diffs and hunk actions. */
    val git = GitClient(this)

    /** The Hugging Face search: results, the files of one repo, and the last error. */
    val hf = HuggingFaceClient(this)

    /** Model lists by harness name. */
    val models = MutableStateFlow<Map<String, Models>>(emptyMap())

    /** Terminal bytes of the attached session. */
    var onBytes: (ByteArray) -> Unit = {}

    /** A services command from the CLI: (command, id, lines) as the answer, or null. The app owns the services. */
    var onServices: ((String, String?, Int) -> JSONObject?)? = null

    /**
     * A command of mtty-run (see [RunCommand]): sends each output line to the first callback.
     * The second callback gets the function that stops the command.
     */
    var onRun: ((JSONObject, (JSONObject) -> Unit, (() -> Unit) -> Unit) -> Unit)? = null
    private val runs = java.util.concurrent.ConcurrentHashMap<Int, () -> Unit>()

    private val main = Handler(Looper.getMainLooper())

    /** Runs a command of mtty-run in its own thread and streams the output lines back, then {done, code}. */
    private fun run(m: JSONObject) {
        val req = m.optInt("req", -1)
        if (m.optBoolean("cancel")) { runs.remove(req)?.invoke(); return }
        fun out(j: JSONObject) { ws?.send(j.put("t", "run").put("req", req).toString()) }
        // mttyd sends the command to every link of the app. Only the main link has a handler; a bubble link stays
        // silent, or its answer would come first and fail the command.
        val handler = onRun ?: return
        handler(m, { j -> if (j.optBoolean("done")) runs.remove(req); out(j) }, { runs[req] = it })
    }

    /** The calls of `mtty-api` (see [ApiCommand]): the command, its text and who asks in, the answer out. Set by the app. */
    var onApi: ((String, String, String) -> JSONObject)? = null

    /** Answers a call of the CLI (mtty-api). Runs on its own thread: the clipboard waits for the main thread. */
    private fun api(m: JSONObject) {
        val req = m.optInt("req", -1)
        // Only the main link answers. A bubble link stays silent, as in [run].
        val handler = onApi ?: return
        val answer = Logs.tryLog("Mttyd", "mtty-api ${m.optString("cmd")}") { handler(m.optString("cmd"), m.optString("text"), asker(m.optString("from"), m.optString("session"))) }
            ?: JSONObject().put("ok", false).put("error", "The call failed")
        ws?.send(answer.put("t", "api").put("req", req).toString())
    }

    /** Who calls mtty-api, for the user: the agent (MCP `initialize`) and the title of its chat, or "A script". */
    private fun asker(from: String, session: String): String {
        val chat = sessions.value.firstOrNull { it.name == session }?.title?.trim()?.ifEmpty { null }
        val who = from.trim().ifEmpty { "A script" }
        return if (chat == null) who else "$who in \u201c$chat\u201d"
    }

    /** Answers a services command of the CLI (mtty-svc). Runs on its own thread: the command can wait for the service. */
    private fun svc(m: JSONObject) {
        val req = m.optInt("req", -1)
        // Only the main link knows the services. A bubble link stays silent, as in [run].
        val handler = onServices ?: return
        val answer = Logs.tryLog("Mttyd", "mtty-svc ${m.optString("cmd")}") { handler(m.optString("cmd"), m.optString("id").ifBlank { null }, m.optInt("lines", 200)) }
            ?: JSONObject().put("ok", false).put("error", "The services command failed")
        ws?.send(answer.put("t", "svc").put("req", req).toString())
    }
    // A ping every 15 s: a mttyd whose event loop hangs keeps the socket open but sends no pong. OkHttp then fails the link,
    // and the app connects again (and App starts mttyd again when the link stays down).
    private val http = OkHttpClient.Builder().pingInterval(15, java.util.concurrent.TimeUnit.SECONDS).build()
    @Volatile private var ws: WebSocket? = null
    private var token = ""
    @Volatile private var closed = true

    /** The pending reconnect. One runnable, so a close or a new connect can cancel it. */
    private val retry = Runnable { if (!closed) connect() }

    /** True after a refused token: the error shows once, not at each try. */
    private var refused = false

    /** True after [close] and until the next [open]: Exit in the notification closed the link. */
    @Volatile private var shut = false

    /**
     * True until [close]: the app wants this link up. A link that never opened is wanted too: a first start of mttyd that
     * timed out (for example, another app held the port) gets its retry.
     */
    val linkWanted get() = !shut

    /** Connects, unless the link is open already with this token. */
    fun open(token: String) {
        if (!closed && this.token == token) return
        if (this.token != token) refused = false
        this.token = token
        closed = false
        shut = false
        connect()
    }

    fun close() {
        closed = true
        shut = true
        main.removeCallbacks(retry)
        ws?.close(1000, null)
        ws = null
        connected.value = false
    }

    private fun connect() {
        main.removeCallbacks(retry)
        // A socket that is still open (a new token, a quick close and open) goes first: no second link, no double messages.
        ws?.close(1000, null)
        val request = Request.Builder().url("$url/?token=$token").build()
        ws = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = main.post {
                if (webSocket !== ws) return@post
                connected.value = true
                refused = false
                if (!visible) send("visible", "on" to false)
                send("list")
                // The schedules set the alarm for a run with the app closed (ScheduleAlarm); an alarm that started the app wakes them.
                send("schedules")
                ScheduleAlarm.wakeAt.takeIf { it > 0 }?.let { ScheduleAlarm.wakeAt = 0; send("schedule-wake", "at" to it) }
                // The requests for state that came while the link was down.
                pending.drain().forEach { webSocket.send(it) }
                flushQueued(webSocket)
                localAi.refresh()
                // A request that the drop lost: ask again for each image that still loads.
                images.filterValues { it is Pic.Loading }.keys.forEach { send("image", "src" to it) }
            }.let {}

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val data = bytes.toByteArray()
                main.post { onBytes(data) }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                // A text that is no JSON object must not end the link (an exception here makes OkHttp close the socket).
                val m = runCatching { JSONObject(text) }.getOrElse { Logs.e("Mttyd", "bad json from mttyd", it); return }
                // Decode images here, off the main thread.
                if (m.optString("t") == "image") {
                    val src = m.optString("src")
                    val pic = try {
                        if (m.has("data")) decode(m.getString("data")) else Pic.Failed(m.optString("error"))
                    } catch (e: Exception) { Pic.Failed("not a readable image") } catch (e: OutOfMemoryError) { Pic.Failed("image too large") }
                    main.post { images[src] = pic }
                } else if (m.optString("t") == "run") {
                    Thread { Logs.tryLog("Mttyd", "mtty-run") { run(m) } }.start()
                } else if (m.optString("t") == "api") {
                    Thread { api(m) }.start()
                } else if (m.optString("t") == "svc") {
                    // A services command waits until the service really started or stopped: off the main thread.
                    Thread { svc(m) }.start()
                } else {
                    // A message with a missing field must not crash the app: log it and go on.
                    main.post { runCatching { handle(m) }.onFailure { Logs.e("Mttyd", "bad message ${m.optString("t")}", it) } }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = dropped(webSocket, reason)

            // mttyd refuses a wrong token before the upgrade: HTTP 401.
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                dropped(webSocket, if (response?.code == 401) "bad token" else t.message ?: "connection failed")
        })
    }

    private fun dropped(socket: WebSocket, reason: String) = main.post {
        if (socket !== ws) return@post
        connected.value = false
        if (reason == "bad token" && !refused) { refused = true; events.tryEmit(Event.Failed("mttyd refused the token")) }
        if (!closed) { main.removeCallbacks(retry); main.postDelayed(retry, 2000) }
    }.let {}

    /**
     * After [attach], messages of the session before can still be on the way. A chat, usage or working message waits until mttyd
     * answers the attach (its queue message names the session), or until [SETTLE_MS] pass, so a lost answer never blanks the chat.
     */
    private var settling: String? = null
    private var settleUntil = 0L

    /** One message of mttyd. Internal for the tests (MttydChatTest). */
    internal fun handle(m: JSONObject) {
        val type = m.optString("t")
        if (type == "chat" || type == "usage" || type == "working" || type == "delegates") {
            // mttyd names the session of each such message: one of a session that this screen no longer shows is dropped.
            if (m.has("session")) {
                if (m.optString("session") != wanted.value) return
            } else if (settling != null) {
                // An older mttyd names no session: wait until it answers the attach, or until SETTLE_MS pass.
                if (System.currentTimeMillis() < settleUntil) return
                settling = null
            }
        }
        if (storage.handle(type, m) || hf.handle(type, m) || ocAuth.handle(type, m) || agentSetup.handle(type, m) ||
            accountSetup.handle(type, m) || localAi.handle(type, m) || files.handle(type, m) || git.handle(type, m)
        ) return
        when (type) {
            "opened" -> events.tryEmit(Event.Opened(m.getString("path"), m.getBoolean("dir"), m.optInt("line").takeIf { it > 0 }))
            "sessions" -> {
                sessionsKnown.value = true
                val list = m.getJSONArray("list")
                val all = (0 until list.length()).map { session(list.getJSONObject(it)) }
                // A session the user just closed stays out of the list until mttyd confirms it is gone.
                if (BuildConfig.DEBUG) closing.filter { c -> all.none { it.name == c } }.forEach { Timing.mark("close:$it", "list without it came") }
                closing.retainAll(all.map { it.name }.toSet())
                closedHere.listed(all.map { it.name })
                // A new session can take the name of a closed one: its chat must not start with the old cached chat.
                chatCache.keys.retainAll(all.map { it.name }.toSet())
                sessions.value = all.filter { it.name !in closing }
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
            "killed" -> { Timing.mark("close:${m.optString("session")}", "mttyd answered killed"); send("list") }
            // The terminal of the shown session ended (the user typed exit, or the agent quit): drop its row at once, then ask for the truth.
            "detached" -> {
                m.optString("session").takeIf { it.isNotEmpty() }?.let { n -> sessions.value = sessions.value.filter { it.name != n } }
                send("list")
            }
            "projects" -> {
                val list = m.getJSONArray("list")
                projects.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    val git = o.optJSONObject("git")
                    val repos = o.optJSONArray("repos")?.let { a ->
                        (0 until a.length()).map { i ->
                            val r = a.getJSONObject(i); val rg = r.optJSONObject("git")
                            Project(r.getString("name"), r.getString("path"), rg?.getString("branch"), rg?.getInt("changed") ?: 0)
                        }
                    }.orEmpty()
                    Project(o.getString("name"), o.getString("path"), git?.getString("branch"), git?.getInt("changed") ?: 0, o.optBoolean("saved"), o.optString("dir").ifEmpty { null }, repos, o.optString("icon").ifEmpty { null })
                }
            }
            "subagent" -> {
                val list = m.getJSONArray("items")
                var items = emptyList<ChatItem>()
                for (i in 0 until list.length()) items = merge(items, list.getJSONObject(i))
                subagent.value = Subagent(
                    m.getString("tool"), m.optString("title"), m.optBoolean("found"), m.optBoolean("done", true), items,
                    SubagentStats.from(m.optJSONObject("stats")), m.text("harness"), m.text("model"), m.text("effort"), m.text("delegateId"),
                )
            }
            "delegates" -> {
                val list = m.optJSONArray("list")
                delegates.value = (0 until (list?.length() ?: 0)).map { i ->
                    val o = list!!.getJSONObject(i)
                    DelegateRun(
                        o.getString("id"), o.optString("harness"), o.optString("role"), o.text("model"), o.text("effort"),
                        o.optBoolean("done"), o.text("error"), o.optLong("startedAt"), if (o.isNull("endedAt")) null else o.optLong("endedAt").takeIf { it > 0 },
                    )
                }
            }
            "history" -> {
                val list = m.getJSONArray("list")
                history.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    HistoryEntry(o.getString("id"), o.getString("harness"), o.getString("cwd"), o.getString("title"), o.getLong("modified"), o.optJSONObject("external") != null,
                        o.optString("failed").takeIf { !o.isNull("failed") && it.isNotEmpty() }, o.text("project"))
                }.distinctBy { it.harness to it.id } // the lists key rows by harness and id: a double key crashes Compose
            }
            "schedules" -> Schedules.list.value = Schedule.list(m.getJSONArray("list"))
            "voice-status" -> voiceStatus.value = VoiceStatus(
                m.optBoolean("ready"), m.optString("installing").takeIf { !m.isNull("installing") && it.isNotEmpty() }, m.optLong("bytes"),
                m.optString("error").ifEmpty { null },
                m.optJSONArray("models")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).let { o -> VoiceModel(o.getString("id"), o.optString("label"), o.optString("size"), o.optBoolean("installed")) } } } ?: emptyList(),
                m.optJSONArray("voices")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).let { o -> FoundVoice(o.optString("name"), o.getString("dir")) } } } ?: emptyList(),
            )
            "voice-text" -> if (m.has("error")) onVoiceError?.invoke(m.getString("error")) else onVoiceText?.invoke(m.optString("text"), m.optBoolean("final"))
            "voice-speech" -> onVoiceSpeech?.invoke(m)
            "voice-live" -> onVoiceLive?.invoke(m)
            "procs" -> procs.value = parseProcs(m)
            "metrics" -> metrics.value = m
            "usage-all" -> {
                val list = m.getJSONArray("list")
                usageAll.value = (0 until list.length()).map { i ->
                    val o = list.getJSONObject(i)
                    val w = o.optJSONArray("windows")
                    AccountUsage(
                        o.getString("harness"), o.getString("agent"), o.getString("name"), o.optBoolean("signedIn"), o.optBoolean("stale"), o.optLong("at"),
                        Usage(o.optJSONObject("fiveHour")?.let(::limit), o.optJSONObject("sevenDay")?.let(::limit), null, null, null, null,
                            windows = (0 until (w?.length() ?: 0)).map { j -> w!!.getJSONObject(j).let { x -> Window(x.optString("label"), limit(x)) } }),
                    )
                }
            }
            "usage-history" -> {
                val list = m.getJSONArray("days")
                fun totals(a: JSONObject?) = a?.keys()?.asSequence()?.associateWith { k ->
                    val t = a.getJSONObject(k)
                    UsageTotals(t.optLong("input"), t.optLong("output"), t.optLong("cacheRead"), t.optLong("cacheWrite"), t.optDouble("cost", 0.0), t.optInt("turns"))
                } ?: emptyMap()
                usageHistory.value = UsageHistory(
                    (0 until list.length()).map { i -> list.getJSONObject(i).let { d -> UsageDay(d.getString("day"), totals(d.getJSONObject("agents"))) } },
                    totals(m.optJSONObject("models")), totals(m.optJSONObject("projects")), totals(m.optJSONObject("hours")),
                )
            }
            "chat-size" -> chatSize.value = ChatSize(m.optString("id"), m.optString("harness"), if (m.isNull("tokens") || !m.has("tokens")) null else m.getLong("tokens"), m.optBoolean("exact"), m.optLong("window").takeIf { it > 0 })
            "skills" -> {
                val list = m.optJSONArray("list")
                skills.value = AgentSkills(m.getString("harness"), (0 until (list?.length() ?: 0)).map { i ->
                    list!!.getJSONObject(i).let { o -> SkillInfo(o.getString("name"), o.optString("description"), o.getString("path"), o.text("group"), o.optBoolean("commandOnly"), o.optLong("modified")) }
                }, m.optBoolean("commandOnly"), m.optBoolean("shared"), m.text("error"))
            }
            "mcp" -> {
                val list = m.optJSONArray("servers")
                fun strs(o: JSONObject, k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
                mcpServers.value = AgentMcp(m.getString("harness"), m.optBoolean("supported"), (0 until (list?.length() ?: 0)).map { i ->
                    list!!.getJSONObject(i).let { o -> McpServer(o.getString("name"), o.optString("transport", "stdio"), o.optBoolean("enabled", true), o.optBoolean("builtin"), o.text("command"), strs(o, "args"), o.text("url"), strs(o, "env"), strs(o, "headers")) }
                }, m.text("error"))
            }
            "agent_config" -> {
                fun plain(v: Any?): Any? = when (v) {
                    is JSONArray -> (0 until v.length()).map { plain(v.get(it)) }
                    is JSONObject -> v.keys().asSequence().associateWith { plain(v.get(it)) }
                    JSONObject.NULL -> null
                    else -> v
                }
                val list = m.optJSONArray("fields")
                val hooks = m.optJSONArray("hooks")
                agentConfig.value = AgentConfig(m.getString("harness"), m.optBoolean("supported"), (0 until (list?.length() ?: 0)).map { i ->
                    list!!.getJSONObject(i).let { o ->
                        ConfigField(o.getString("key"), o.getString("type"), o.optJSONArray("options")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(), plain(o.opt("value")))
                    }
                }, (0 until (hooks?.length() ?: 0)).map { i -> hooks!!.getJSONObject(i).let { it.getString("event") to it.optInt("count") } }, m.text("error"))
            }
            "skill-text" -> skillText.value = m.getString("path") to m.text("text")
            "history-peek" -> {
                val list = m.getJSONArray("messages")
                peek.value = ChatPeek(m.getString("harness"), m.getString("id"), (0 until list.length()).map { list.getJSONObject(it).let { o -> PeekMessage(o.getString("role") == "user", o.getString("text")) } })
            }
            "history-search" -> {
                val list = m.getJSONArray("list")
                search.value = ChatSearch(m.getString("q"), (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    SearchHit(HistoryEntry(o.getString("id"), o.getString("harness"), o.optString("cwd"), o.optString("title"), o.getLong("modified")), o.optString("snippet"), o.optInt("count", 1))
                }.distinctBy { it.entry.harness to it.entry.id }, m.optBoolean("more"))
            }
            "repos" -> {
                val list = m.getJSONArray("list")
                repos.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    Repo(o.getString("nameWithOwner"), o.getBoolean("isPrivate"), o.optString("description"))
                }
            }
            "chat" -> {
                val list = m.getJSONArray("items")
                val reset = m.optBoolean("reset")
                // A reset (a new transcript file) keeps the bubbles that the user sent and the transcript has not shown yet.
                if (reset) wanted.value?.let { Timing.mark("switch:$it", "reset came (${list.length()} items)") }
                val mergeStart = System.nanoTime()
                var items = if (reset) chat.value.filter { it is ChatItem.User && it.id.startsWith(PENDING) } else chat.value
                for (i in 0 until list.length()) items = merge(items, list.getJSONObject(i), reset = reset)
                if (BuildConfig.DEBUG && list.length() > 20) android.util.Log.d("Perf", "chat merge: ${list.length()} items in ${(System.nanoTime() - mergeStart) / 1_000_000} ms")
                chat.value = items
                wanted.value?.let { w -> chatCache[w] = items.filterNot { it is ChatItem.User && it.id.startsWith(PENDING) } }
                showQueued()
                if (m.has("available")) chatAvailable.value = m.getBoolean("available")
            }
            "wake" -> agentsBusy.value = m.optBoolean("busy", true)
            "taken-back" -> takenBack.value = m.getString("text")
            "queue" -> {
                if (m.optString("session") == settling) settling = null
                val list = m.getJSONArray("list")
                queue.value = (0 until list.length()).map { list.getJSONObject(it).let { o -> Queued(o.getString("id"), o.getString("text"), o.text("cid")) } }
                showQueued()
            }
            "working" -> working.value = m.optJSONObject("working")?.let { s ->
                Working(s.text("detail"))
            }
            "usage" -> usage.value = withModelName(m.optJSONObject("usage")?.let { u ->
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
            })
            "scrollbar" -> scrollbar.value = Scrollbar(m.optBoolean("mode"), m.optInt("pos"), m.optInt("hist"), m.optInt("rows"))
            "shells" -> m.getJSONArray("list").let { l -> shells.value = (0 until l.length()).map { l.getString(it) } }
            "models" -> {
                val list = m.getJSONArray("list")
                val efforts = m.getJSONArray("efforts")
                models.value += m.getString("harness") to Models(
                    (0 until list.length()).map { list.getJSONObject(it).let { o -> Model(o.getString("id"), o.getString("name"), o.optString("group"), o.optString("note"), o.optBoolean("usable", true), o.optJSONArray("efforts")?.let { e -> (0 until e.length()).map { i -> e.getString(i) } }.orEmpty(), o.has("efforts")) } },
                    (0 until efforts.length()).map { efforts.getString(it) },
                    m.getBoolean("ready"),
                    m.optString("info"),
                )
                usage.value = withModelName(usage.value) // a list that comes after the usage names its model too
            }
            "commands" -> {
                val list = m.getJSONArray("list")
                commands.value = (0 until list.length()).map {
                    list.getJSONObject(it).let { o -> Command(o.getString("name"), o.optString("description")) }
                }
            }
            "branches" -> branchInfo.value = BranchInfo(
                m.getString("path"), m.getString("current"), m.getJSONArray("list").let { a -> List(a.length()) { a.getString(it) } }, m.getBoolean("dirty"),
            )
            "branch-ready" -> branchReady.tryEmit(m.getString("path"))
            "workspace-found" -> foundRepos.value = m.getJSONArray("list").let { a -> List(a.length()) { a.getString(it) } }
            "cloned" -> events.tryEmit(Event.Cloned(m.getString("name")))
            "alert" -> {
                val a = Event.Alert(m.getString("session"), m.getString("kind"), m.optString("title"), m.optString("text"), m.optString("reply").ifBlank { null })
                // The end of a turn: the session rows show the new reply now, not at the next session list.
                if (a.kind == "done") sessions.value = sessions.value.map { if (it.name == a.session) it.copy(reply = a.reply, replyAt = System.currentTimeMillis()) else it }
                events.tryEmit(a)
            }
            "trashed" -> events.tryEmit(Event.Trashed(m.getString("name"), m.getString("to")))
            "uploaded" -> events.tryEmit(Event.Uploaded(m.getString("path")))
            "error" -> events.tryEmit(Event.Failed(m.getString("error")))
            "sent" -> sendState(m.getString("cid"), Send.Sent, null)
            "send-failed" -> { outbox[m.getString("cid")]?.attempt = -1; sendState(m.getString("cid"), Send.Failed, m.text("error")) }
        }
    }

    private fun limit(o: JSONObject) = Limit(o.optDouble("used_percentage", 0.0).toFloat(), o.optLong("resets_at"))

    /**
     * Adds an image of a sent message. The transcript puts the images of a message before its line, and the chat folds them into
     * its bubble. The bubble of a message on its way sits at the end already, so the image goes in before it. A bubble with
     * pictures and no words gets no transcript line: its first image replaces it.
     */
    private fun withImage(items: List<ChatItem>, image: ChatItem.Image): List<ChatItem> {
        if (items.any { it is ChatItem.Image && it.id == image.id }) return items
        val at = items.indexOfFirst { it is ChatItem.User && it.id.startsWith(PENDING) && it.send != Send.Failed }
        if (at < 0) return items + image
        val bubble = items[at] as ChatItem.User
        val out = items.toMutableList()
        if (bubble.text.isBlank() && bubble.images.isNotEmpty()) out[at] = image else out.add(at, image)
        return out
    }

    /** Adds one item. A tool result goes into its tool card. */
    private fun merge(items: List<ChatItem>, o: JSONObject, reset: Boolean = false): List<ChatItem> = when (o.getString("kind")) {
        "user" -> {
            val user = ChatItem.User(o.getString("id"), o.getString("text"), o.optLong("ts").takeIf { it > 0 })
            // A prompt that a Stop gave back to the chat box is not a bubble when its late transcript line comes.
            val back = takenBackText
            if (back != null && user.text.trim() == back.trim()) {
                takenBackText = null
                items
            } else {
                // A line that is already in the chat (mttyd sent it again) replaces itself: no second bubble.
                val same = items.indexOfFirst { it is ChatItem.User && it.id == user.id }
                // Else it replaces the bubble shown at send time: the one with the same text, else the oldest that is not in the
                // queue. A failed bubble stays: the agent did not get it. A queued bubble stays too: the queue shows it again, and
                // the line that took its key made a second row with that key (a crash of the list).
                val pending = items.filter { it is ChatItem.User && it.id.startsWith(PENDING) && it.send != Send.Failed }
                // mttyd names the cid of the message that made the line: that bubble, and no guess. An older mttyd names none.
                val cid = o.text("cid")
                val sent = if (cid != null) pending.firstOrNull { (it as ChatItem.User).cid == cid }
                else pending.firstOrNull { words((it as ChatItem.User).text) == words(user.text) }
                    ?: if (reset) null else pending.firstOrNull { queuedOf(it) == null }
                when {
                    same >= 0 -> items.toMutableList().apply { set(same, user.copy(key = items[same].key)) }
                    // The line keeps the cid of the bubble it replaces: a queue message that comes after it still names that
                    // cid, and showQueued must not add the message again.
                    // Its pictures came as image items before it: the bubble shows those.
                    sent != null -> {
                        rowKeys[user.id] = (sent as ChatItem.User).key
                        items.map { if (it === sent) user.copy(key = sent.key, cid = sent.cid) else it }
                    }
                    // The old key only while no row has it: a queued bubble that came back holds it (two rows with one key crash the list).
                    else -> appendBeforePending(items, user.copy(key = rowKeys[user.id]?.takeIf { k -> items.none { it.key == k } } ?: user.key))
                }
            }
        }
        "text" -> {
            val id = o.getString("id")
            val ts = o.optLong("ts").takeIf { it > 0 }
            val speed = o.optDouble("speed", -1.0).takeIf { it >= 0 }
            // The final reply takes the row key of the live bubble. Each live bubble has its own key.
            val liveIdx = items.indexOfFirst { it is ChatItem.Reply && it.id == "live" }
            val staleLive = id == "live" && liveIdx >= 0 && items.subList(liveIdx + 1, items.size).any {
                (it is ChatItem.User && !it.id.startsWith(PENDING)) || it is ChatItem.Tool
            }
            val live = if (liveIdx >= 0 && !staleLive) items[liveIdx] as ChatItem.Reply else null
            val reply = ChatItem.Reply(id, o.getString("text"), ts, speed, live?.key ?: if (id == "live") "live-${liveSeq++}" else keyOf(rowKeys, id, items))
            if (live != null && id != "live") rowKeys[id] = live.key
            // The final reply takes the place of the live bubble: a tool call that came after the live text stays below it.
            val same = items.indexOfLast { it is ChatItem.Reply && it.id == id }
            val placed = when {
                same >= 0 && !staleLive -> items.toMutableList().apply { set(same, reply) }
                liveIdx >= 0 && !staleLive -> items.toMutableList().apply { set(liveIdx, reply) }
                else -> appendBeforePending(if (staleLive) items.filterNot { it is ChatItem.Reply && it.id == "live" } else items, reply)
            }
            if (id == "live") placed else placed.filterNot { (it is ChatItem.Reply && it.id == "live") || (it is ChatItem.Thinking && it.id == "live-think") }
        }
        "thinking" -> mergeThinking(items, ChatItem.Thinking(o.getString("id"), o.getString("text"), o.optLong("ts").takeIf { it > 0 }), rowKeys)
        "notice" -> if (items.any { it.id == o.getString("id") }) items else appendBeforePending(items, ChatItem.Notice(
            o.getString("id"), o.getString("text"), o.optLong("ts").takeIf { it > 0 }, o.optString("tool").ifEmpty { null },
            o.optBoolean("task"), o.optString("event").ifEmpty { null }, o.optString("status").ifEmpty { null },
        ))
        "error" -> appendBeforePending(items, ChatItem.Failure(o.getString("id"), o.getString("text"), o.optLong("ts").takeIf { it > 0 }))
        "image" -> withImage(items, ChatItem.Image(o.getString("id"), o.getString("src"), o.optLong("ts").takeIf { it > 0 }))
        "tool" -> {
            val input = o.optJSONObject("input")
            val fields = input?.keys()?.asSequence()?.associateWith { input.get(it).let { v -> if (v is String) v else v.toString() } }
            val name = o.getString("name")
            val tool = ChatItem.Tool(
                o.getString("id"), name, fields ?: emptyMap(), ts = o.optLong("ts").takeIf { it > 0 },
                subagent = subagentCall(name, o.optBoolean("subagent"), marksSubagents),
                harness = o.text("harness"), model = o.text("model"), effort = o.text("effort"), delegateId = o.text("delegateId"),
            )
            // A call that comes again (new input from an ACP agent, a plan update) replaces its card in place and keeps the result.
            val same = items.indexOfFirst { it is ChatItem.Tool && it.id == tool.id }
            if (same < 0) appendBeforePending(items, tool)
            else items.toMutableList().apply {
                val old = this[same] as ChatItem.Tool
                set(same, tool.copy(
                    result = old.result, error = old.error, images = old.images, running = old.running,
                    subagent = old.subagent || tool.subagent, ts = old.ts ?: tool.ts,
                    harness = tool.harness ?: old.harness, model = tool.model ?: old.model,
                    effort = tool.effort ?: old.effort, delegateId = tool.delegateId ?: old.delegateId,
                ))
            }
        }
        "result" -> {
            val tool = o.getString("tool")
            items.map {
                if (it is ChatItem.Tool && it.id == tool) {
                    val pics = o.optJSONArray("images")
                    withSubagentResult(it, o.getString("text"), o.optBoolean("running"), o.optBoolean("subagent"), marksSubagents).copy(
                        error = o.optBoolean("error"),
                        images = if (pics == null) emptyList() else (0 until pics.length()).map { i -> pics.getString(i) },
                        harness = o.text("harness") ?: it.harness,
                        delegateId = o.text("delegateId") ?: it.delegateId,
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
        o.optJSONArray("shellTools")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
        o.optJSONArray("cronTools")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
        o.text("chat"),
        o.optJSONObject("limit")?.let { l ->
            val a = l.optJSONArray("accounts")
            UsageLimit(
                l.optLong("resetsAt").takeIf { it > 0 },
                (0 until (a?.length() ?: 0)).map { i ->
                    val x = a!!.getJSONObject(i)
                    LimitAccount(x.getString("harness"), x.getString("name"), x.optBoolean("signedIn"), if (x.isNull("used")) null else x.optInt("used"), x.optLong("resetsAt").takeIf { it > 0 })
                },
                l.optBoolean("wait"), l.optLong("at").takeIf { it > 0 }, l.optBoolean("retry"),
            )
        },
        o.optJSONObject("update")?.let { u -> AgentUpdate(u.getString("agent"), u.getString("name"), u.getString("version"), u.optString("have")) },
        Caps.from(o.optJSONObject("caps")).also { if (it != null) marksSubagents = true },
        o.optJSONObject("external") != null,
        o.text("reply"),
        o.optLong("replyAt"),
        o.text("project"),
    )

    /** mttyd marks the subagent calls and results itself: it sends `caps`, which came in the same version. */
    @Volatile private var marksSubagents = false

    /** The session the UI wants. The terminal view attaches it when it knows its size. */
    val wanted = MutableStateFlow<String?>(null)

    /** The last chat of each session, so a switch shows it at once. mttyd then sends a reset that replaces it. */
    private val chatCache = HashMap<String, List<ChatItem>>()

    /** The first message of New Chat: it went with the start (`new` with "text"). The next chat that opens shows it at once. */
    @Volatile var firstMessage: String? = null

    fun attach(name: String) {
        // The chat and the usage on screen belong to the session before: drop them, so they do not show under the new one.
        if (wanted.value != name) {
            chat.value = chatCache[name].orEmpty(); usage.value = null; working.value = null; delegates.value = emptyList()
            // A chat that New Chat started: its first message shows as a bubble on its way until the transcript line replaces it
            // (merge matches it by its words).
            firstMessage?.let { t -> firstMessage = null; chat.value = chat.value + ChatItem.User("${PENDING}first", t, System.currentTimeMillis(), send = Send.Sending) }
            settling = name; settleUntil = System.currentTimeMillis() + SETTLE_MS
            // The chat of the new session is asked for at once. The terminal view attaches later, after the frame that shows the
            // new screen, and its attach follows the same session again.
            send("follow", "session" to name)
        }
        wanted.value = name
    }

    /** A message on its way: kept until mttyd answers "sent", so a retry sends the same text and files with the same id. */
    private data class Outgoing(val text: String, val files: List<String>, var attempt: Int = 0)

    /** The messages of this app that mttyd has not answered yet, by their id (cid). The main thread only. */
    private val outbox = LinkedHashMap<String, Outgoing>()

    /**
     * Sends a message of the user to the open chat. Its bubble ([shown]) shows at once and says Sending; the answer of mttyd
     * makes it Sent, or a red Failed that a tap sends again ([retry]). The transcript line replaces the bubble later.
     */
    fun sendMessage(text: String, files: List<String>, shown: String, images: List<String> = emptyList()) {
        takenBackText = null
        val cid = java.util.UUID.randomUUID().toString()
        if (shown.isNotBlank() || images.isNotEmpty()) chat.value = chat.value + ChatItem.User("$PENDING$cid", shown, System.currentTimeMillis(), cid = cid, send = Send.Sending, images = images)
        outbox[cid] = Outgoing(text, files)
        deliver(cid)
    }

    /** Sends a failed message again, with its id: mttyd types it only once. */
    fun retry(item: ChatItem.User) {
        val cid = item.cid ?: return
        if (cid !in outbox) return
        sendState(cid, Send.Sending, null)
        deliver(cid)
    }

    private fun deliver(cid: String) {
        val out = outbox[cid] ?: return
        val attempt = ++out.attempt
        val json = JSONObject().put("t", "send").put("text", out.text).put("files", org.json.JSONArray(out.files)).put("cid", cid)
        // No link: say so now. Requests for state wait for the link (PendingRequests); a message must not go in late unseen.
        // The link is starting or back in a moment: the message waits for it ([LINK_WAIT_MS]).
        if (!connected.value && !shut) return queue(json.toString(), cid)
        if (!connected.value || ws?.send(json.toString()) != true) return sendState(cid, Send.Failed, "No link to the Linux system")
        awaitAck(cid, attempt)
    }

    private fun awaitAck(cid: String, attempt: Int) =
        main.postDelayed({ if (outbox[cid]?.attempt == attempt) sendState(cid, Send.Failed, "No answer from the Linux system") }, SEND_ACK_MS)

    /** A command of [send] or [deliver] that waits for the link. [cid]: the message it carries, if any. */
    private class PendingCmd(val text: String, val cid: String?)
    private val queued = ArrayList<PendingCmd>()

    /** Holds [text] until the link opens. After [LINK_WAIT_MS] with no link, it fails with the visible error. */
    private fun queue(text: String, cid: String?) {
        val item = PendingCmd(text, cid)
        synchronized(queued) { queued += item }
        main.postDelayed({
            if (synchronized(queued) { queued.remove(item) }) {
                if (cid != null) sendState(cid, Send.Failed, "No link to the Linux system") else noLink()
            }
        }, LINK_WAIT_MS)
    }

    /** The link is open: sends the queued commands in order. */
    private fun flushQueued(webSocket: WebSocket) {
        val items = synchronized(queued) { queued.toList().also { queued.clear() } }
        for (q in items) {
            if (!webSocket.send(q.text)) { if (q.cid != null) sendState(q.cid, Send.Failed, "No link to the Linux system") else noLink(); continue }
            q.cid?.let { cid -> outbox[cid]?.let { awaitAck(cid, it.attempt) } }
        }
    }

    /** Sets the way of the bubble of [cid]. A message with no bubble (files only) that fails shows its error as an event. */
    private fun sendState(cid: String, send: Send, error: String?) {
        if (send == Send.Sent) outbox.remove(cid)
        var found = false
        val items = chat.value.map { if (it is ChatItem.User && it.cid == cid) { found = true; it.copy(send = send, error = error) } else it }
        if (found) chat.value = items else if (send == Send.Failed) events.tryEmit(Event.Failed("Not sent: ${error ?: "unknown error"}"))
    }

    /** Moves a cancelled prompt out of the chat and back to the chat box: its bubble goes, a late line stays out. */
    fun restore(text: String) {
        takenBackText = text
        val list = chat.value.toMutableList()
        val i = list.indexOfLast { it is ChatItem.User && it.text.trim() == text.trim() }
        if (i >= 0) { list.removeAt(i); chat.value = list }
    }

    /**
     * The usage with the name of its model from the model list of the open agent: "GPT-6-Luna", not "gpt-6-luna". Every
     * screen (the pill, the terminal bar, Usage) reads it.
     */
    private fun withModelName(u: Usage?): Usage? {
        u ?: return null
        val name = modelShownName(u.modelId, models.value[current.value?.window]?.list) ?: return u
        return if (name == u.model) u else u.copy(model = name)
    }

    /** The text of a queued message that the user took back: the chat box of the open chat adds it. */
    val backToBox = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4)

    /**
     * The queued message [q] goes back to the chat box, as the Up key does in Claude Code: the queue drops it and its bubble goes.
     * Send queues it again if the turn still runs.
     */
    fun takeBack(q: Queued) {
        send("unqueue", "id" to q.id)
        takenBackText = q.text
        q.cid?.let { outbox.remove(it) }
        chat.value = chat.value.filterNot { it is ChatItem.User && ((q.cid != null && it.cid == q.cid) || it.id == "$QUEUED${q.id}") }
        backToBox.tryEmit(q.text)
    }

    /**
     * The bubble is the only mark of a queued message. A queued message of this app has the cid of its bubble. A queued message
     * with no bubble (sent from another window, or the chat loaded again) gets one at the end of the chat, with the id [QUEUED]
     * and the queue id; it goes when its message leaves the queue. The match is by id, never by text.
     */
    private fun showQueued() {
        val q = queue.value
        val qids = q.map { it.id }.toSet()
        var items = chat.value.filterNot { it is ChatItem.User && it.id.startsWith(QUEUED) && it.id.removePrefix(QUEUED) !in qids }
        val users = items.filterIsInstance<ChatItem.User>()
        val cids = users.mapNotNull { it.cid }.toSet()
        // A row key must stay unique: a bubble that a transcript line replaced keeps the key of the queued bubble.
        val shownQids = users.flatMap { listOf(it.id, it.key) }.filter { it.startsWith(QUEUED) }.map { it.removePrefix(QUEUED) }.toSet()
        val missing = q.filter { (it.cid == null || it.cid !in cids) && it.id !in shownQids }
        items = items + missing.map { ChatItem.User("$QUEUED${it.id}", shownText(it.text), null, images = it.images) }
        if (items != chat.value) chat.value = items
    }

    /** The queued message that the bubble [item] shows, or null. A bubble is the only mark of a queued message. */
    fun queuedOf(item: ChatItem): Queued? {
        if (item !is ChatItem.User || !item.id.startsWith(PENDING)) return null
        return queue.value.firstOrNull { (item.cid != null && it.cid == item.cid) || item.id == "$QUEUED${it.id}" }
    }

    private val closing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private val closedHere = ClosedSessions()

    /** True when this app closed [session]: its screen can leave at once, with no wait for the list ([SessionGoneEffect]). */
    fun closedHere(session: String) = session in closedHere

    /**
     * Closes a session in the UI at once. mttyd kills it in the background. If the session is still listed after 5 s,
     * the close failed: the row comes back and an error shows.
     */
    fun kill(session: String) {
        val name = sessions.value.firstOrNull { it.name == session }?.name ?: session
        Timing.start("close:$session")
        closing += session
        closedHere.add(session)
        chatCache.remove(session)
        sessions.value = sessions.value.filter { it.name != session }
        send("kill", "session" to session)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (closing.remove(session)) {
                send("list")
                events.tryEmit(Event.Failed("Could not close $name."))
            }
        }, 5000)
    }

    /** The requests for state that the link keeps while it is down ([PendingRequests]). */
    private val pending = PendingRequests()

    /**
     * Sends a message. While the link is down, a request for state (commands, models, follow, list, history, agents) waits
     * in [pending], and the open of the link sends it. Any other message goes to the socket as before.
     */
    /**
     * Sends one message to mttyd. With no link, a request for state waits for the link ([PendingRequests]), a view signal
     * ([QUIET]) goes, and any other action waits up to [LINK_WAIT_MS] for the link, then fails with an error that the user
     * sees (at once when the link is shut). False: it did not go.
     */
    fun send(type: String, vararg fields: Pair<String, Any?>): Boolean {
        val o = JSONObject().put("t", type)
        for ((k, v) in fields) o.put(k, v)
        val text = o.toString()
        if (!connected.value && pending.keep(type, o.optString("harness").ifEmpty { o.optString("path") }.ifEmpty { null }, text)) return true
        if (connected.value && ws?.send(text) == true) return true
        if (type !in QUIET && !shut) { queue(text, null); return true }
        if (type !in QUIET) noLink()
        return false
    }

    private var noLinkShown = 0L

    /** One error for a burst of actions with no link. */
    private fun noLink() {
        val now = System.currentTimeMillis()
        if (now - noLinkShown < 3_000) return
        noLinkShown = now
        events.tryEmit(Event.Failed("No link to the Linux system. It starts again: try once more in a moment."))
    }

    /** Drops the decoded images (each up to 2048 px, about 16 MB). A screen that shows one asks again ([rememberPic]). */
    fun dropImages() = images.clear()

    /** Asks mttyd for an image once. The result lands in [images]. */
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

/**
 * The messages that only follow the view (size, scroll, a picture to show, attach and visible: the link sends them again when it
 * opens). With no link they go with no error. Only a user action (send, model, mode, effort, account) reports "No link".
 */
private val QUIET = setOf("resize", "scrollbar", "scroll-end", "scroll-to", "image", "keys", "attach", "visible")

/** A string field, or null when it is missing, JSON null or blank. */
internal fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).ifBlank { null }

/**
 * The requests for state that a link keeps while it is down. Each one gives the same answer when sent twice, so only the
 * last one of each kind waits: one for each type, one for each harness for "models". Pure, for tests.
 */
internal class PendingRequests {
    private val waiting = LinkedHashMap<String, String>()

    /** Keeps [text] when [type] is a request for state. False: the caller sends it as it is. */
    @Synchronized fun keep(type: String, harness: String?, text: String): Boolean {
        if (type !in KEPT) return false
        val key = if (type == "models" || type == "git-status") "$type:${harness.orEmpty()}" else type
        waiting.remove(key)
        waiting[key] = text
        return true
    }

    /** The kept requests, oldest first. The list is empty after the call. */
    @Synchronized fun drain(): List<String> = waiting.values.toList().also { waiting.clear() }

    companion object {
        val KEPT = setOf("commands", "models", "follow", "list", "history", "agents", "git-status", "usage-all", "usage-refresh", "usage-history", "schedules")
    }
}

/** The sessions that this app closed. A list that names one again (a new session with that name, or a failed close) drops it. */
internal class ClosedSessions {
    private val names: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun add(session: String) { names += session }

    /** mttyd sent the session list [listed]: a name in it is a live session. */
    fun listed(listed: Collection<String>) { names.removeAll(listed.toSet()) }

    operator fun contains(session: String) = session in names
}

/** The image [src] from mttyd: asks for it when it is not in memory (the first time, and again after [Mttyd.dropImages]). */
@androidx.compose.runtime.Composable
internal fun rememberPic(mttyd: Mttyd, src: String): Pic {
    val pic = mttyd.images[src]
    androidx.compose.runtime.LaunchedEffect(src, pic == null) { if (pic == null) mttyd.image(src) }
    return pic ?: Pic.Loading
}
