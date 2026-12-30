package com.spizganed.mtty.daemon
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.widthIn
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import okio.ByteString
import okio.ByteString.Companion.toByteString
import okio.source
import org.json.JSONArray
import org.json.JSONObject

/** [mode] is the permission mode of a chat-only window. [prompt] is its open permission card or question form, if any. */
@Immutable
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
    /** What the agent can do in this mode (mttyd `agents/table.rs`). Null: an old mttyd, so the app keeps its old rules. */
    val caps: Caps? = null,
    /** The chat runs in a process outside mtty: the window follows it read only (mttyd refuses a send while it runs). */
    val external: Boolean = false,
    /** The first part of the last reply (mttyd keeps it from the end of each turn), and when that turn ended (ms). */
    val reply: String? = null,
    val replyAt: Long = 0,
    /** When the user opened it (ms), also over a restart of mttyd. 0: an old mttyd. */
    val startedAt: Long = 0,
    /** The project of [path] (the first folder under ~/projects); null: a folder of the phone. */
    val project: String? = null,
    /** Chat only: the subagents that work on after the turn, and whether the last turn ended with an error (a limit is [limit]). */
    val helpers: Int = 0,
    val failed: Boolean = false,
    /** Chat only: the step limit stopped the last turn after this many steps. 0: it did not. */
    val paused: Int = 0,
    /** The agent changes only its project (Settings, Chats and alerts, Protect other folders). */
    val guard: Boolean = false,
    /** Chat only: background jobs owned by subagents (their tool call is in the subagent's transcript, not the chat). */
    val subagentShells: List<SubagentShell> = emptyList(),
    /** Chat only: tool call ids of subagents currently paused waiting for a background job. */
    val waitingHelpers: List<String> = emptyList(),
    /** Chat only: tool call ids of subagents currently running a turn. */
    val runningHelpers: List<String> = emptyList(),
    /** The permission modes of its agent ([mode] is one of them). Empty: it has none. */
    val modes: List<AgentMode> = emptyList(),
)

/** A background job started by a subagent: its tool call is in the subagent's transcript, not the chat. */
@Immutable
data class SubagentShell(
    val task: String,
    val tool: String,
    val desc: String,
    val parent: String? = null,
    val parentTool: String? = null,
    val startedAt: Long? = null,
)

/** A display that no one sees, with the app under test on it. [id] names this one: the next one of the same agent has another. */
@Immutable
data class HiddenScreen(val id: String, val app: String, val width: Int, val height: Int)

/** The capability booleans of a session or an agent. A key that mttyd leaves out is false. */
@Immutable
data class Caps(private val on: Set<String>) {
    fun has(key: String) = key in on
    companion object {
        fun from(o: JSONObject?): Caps? = o?.let { c -> Caps(c.keys().asSequence().filter { c.optBoolean(it) }.toSet()) }
    }
}

/** A permission mode of an agent, with its own id and name. [kind] is for the icon: read, ask, edits, plan, auto, full, or empty. */
@Immutable
data class AgentMode(val id: String, val name: String, val kind: String) {
    companion object {
        fun list(a: org.json.JSONArray?): List<AgentMode> = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }.map { AgentMode(it.optString("id"), it.optString("name"), it.optString("kind")) }
    }
}

/** A newer agent: [agent] is the id for agent-install, [have] the installed version. */
@Immutable
data class AgentUpdate(val agent: String, val name: String, val version: String, val have: String)

/**
 * A usage limit that stops a chat, of any agent. [resetsAt] and [LimitAccount.resetsAt] are seconds since 1970. [wait]: mttyd sends
 * the last message again at [at] (every limit waits by itself until turned off). [retry]: the agent named no reset, so [at] is a
 * try again in 15 minutes. [mode]: `"auto"`, `"same"`, or `"new"`. [willHandOff]: true when auto-resume will start a fresh chat
 * with a summary instead of continuing in place. [coldTokens]: estimated prompt-cache tokens that will be cold at reset.
 * [accounts]: the other Claude Code accounts (empty for other agents).
 */
@Immutable
data class UsageLimit(
    val resetsAt: Long?,
    val accounts: List<LimitAccount>,
    val wait: Boolean = false,
    val at: Long? = null,
    val retry: Boolean = false,
    val mode: String = "auto",
    val willHandOff: Boolean = false,
    val coldTokens: Long? = null,
)
/** Another Claude Code account: [used] is the last seen use in percent (null: never seen), [resetsAt] is set while it is at a limit. */
@Immutable
data class LimitAccount(val harness: String, val name: String, val signedIn: Boolean, val used: Int?, val resetsAt: Long?)

/** The Claude Code sign-in on the screen: the OAuth [url], and [code] when it waits for the pasted code. */
@Immutable
data class Login(
    val url: String?, val code: Boolean, val title: String? = null, val hint: String? = null, val shown: String? = null, val key: Boolean = false,
)

/** A choice on the agent screen: a permission, the folder trust, a question. [selected] is the highlighted option. */
@Immutable
data class Prompt(
    val question: String, val detail: String, val options: List<String>, val selected: Int,
    /** "permission": a tool asks to run (mttyd holds it in a hook). "form": the questions of Claude Code. Empty: a choice read from the screen. */
    val kind: String = "", val form: List<FormQuestion> = emptyList(),
    val id: String? = null, val agent: String? = null, val tool: String? = null, val reason: String? = null, val expiresAt: Long? = null,
)
@Immutable
data class FormOption(val label: String, val description: String)
@Immutable
data class FormQuestion(val question: String, val header: String, val multi: Boolean, val options: List<FormOption>)

/** [branch] is null when the folder is not a git repo. */
/**
 * A project of ~/projects. A group folder of repos (mttyd `repoGroup`) is one project: [path] is its main repo, [dir] the folder,
 * [repos] the other repos in it.
 */
@Immutable
data class Project(
    val name: String, val path: String, val branch: String?, val changed: Int, val saved: Boolean = false,
    val dir: String? = null, val repos: List<Project> = emptyList(),
    /** The icon file of the project (mttyd `settings/projecticon.rs`), or null. */
    val icon: String? = null,
)

/** The branches of the workspace at [path]: [current] is checked out, [dirty] means uncommitted changes. */
@Immutable
data class BranchInfo(val path: String, val current: String, val list: List<String>, val dirty: Boolean)

@Immutable
data class Repo(val name: String, val private: Boolean, val description: String)

/** One entry of the chat view, from the Claude Code transcript (the Reader in docs/PLAN.md). */
@Immutable
sealed interface ChatItem {
    val id: String

    /** The key of the list row. It stays the same when a bubble gets its final id, so the row does not flash. */
    val key: String get() = id

    /**
     * A message of the user. [cid] and [send] are set on a bubble that this app sent and the transcript has not shown yet:
     * [error] says why it failed. A transcript line has none of them.
     */
    /** [images]: the pictures of a message that has no transcript line yet (sent now, or queued). Its bubble shows them. */
    @Immutable
    data class User(
        override val id: String, val text: String, val ts: Long? = null, override val key: String = id,
        val cid: String? = null, val send: Send? = null, val error: String? = null, val images: List<String> = emptyList(),
    ) : ChatItem
    @Immutable
    data class Reply(override val id: String, val text: String, val ts: Long? = null, override val key: String = id,
        /** The pictures of [text] as they were when it came: the path in the text to the copy that mttyd keeps. */
        val pics: Map<String, String> = emptyMap()) : ChatItem

    /** The thinking of the model. The id "live-think" is the part that streams now; the transcript item replaces it ([mergeThinking]). */
    @Immutable
    data class Thinking(override val id: String, val text: String, val ts: Long? = null, override val key: String = id) : ChatItem

    /** A turn that failed: the error text of the provider, for example a model that is no longer served. */
    @Immutable
    data class Failure(override val id: String, val text: String, val ts: Long? = null) : ChatItem

    /**
     * A system line: a finished background task, a monitor event or a scheduled prompt. It is no message of the user or the agent.
     * [tool]: the tool call that started the finished task (a background subagent), when the agent names it.
     * [task]: a task notification of the agent (a background task ended, or a monitor saw an [event]); [status] says how a task
     * ended (completed, failed, killed, stopped), null for an event.
     */
    @Immutable
    data class Notice(
        override val id: String, val text: String, val ts: Long? = null, val tool: String? = null,
        val task: Boolean = false, val event: String? = null, val status: String? = null,
        /** The helper that a note of mttyd tells of ([com.spizganed.mtty.ui.kit.helperNote]). */
        val helper: HelperNote? = null,
    ) : ChatItem

    /** [run] is the id of the delegate. [took] is its run time as mttyd writes it. */
    @Immutable
    data class HelperNote(val agent: String, val role: String, val run: String, val waits: Boolean, val took: String?)

    /** An image the user sent. [src] is an image source for [Mttyd.image]. */
    @Immutable
    data class Image(override val id: String, val src: String, val ts: Long? = null) : ChatItem

    /** [result] is null while the tool runs. [input] holds the tool arguments as text. */
    @Immutable
    data class Tool(
        override val id: String,
        val name: String,
        val input: Map<String, String>,
        val result: String? = null,
        val error: Boolean = false,
        val images: List<String> = emptyList(),
        val ts: Long? = null,
        /** When the result came. Null while it runs, or when the agent gives no time. */
        val end: Long? = null,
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
@Immutable
data class DelegateRun(
    val id: String, val harness: String, val role: String, val model: String?, val effort: String?,
    val done: Boolean, val error: String?, val startedAt: Long, val endedAt: Long?,
)

/** The steps of one subagent: its own chat. [done] is false while it works. [found] is false when mttyd has no steps for it. */
@Immutable
data class Subagent(
    val tool: String, val title: String, val found: Boolean, val done: Boolean, val items: List<ChatItem>,
    val stats: SubagentStats? = null, val harness: String? = null, val model: String? = null, val effort: String? = null, val delegateId: String? = null,
    val session: String? = null,
)

/** What mttyd knows of a subagent (null fields: no data). Times are epoch ms. [cacheTtl] is "5m" or "1h". */
@Immutable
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
@Immutable
data class Limit(val percent: Float, val resetsAt: Long)

/**
 * The plan limits of one account on the Usage page of all agents: [harness] ("claude", "claude_<id>", "codex"), [agent], its
 * [name], [signedIn], [stale] (the numbers are older than a live answer), [at] (ms of the numbers, 0: unknown) and the limits.
 */
@Immutable
data class AccountUsage(val harness: String, val agent: String, val name: String, val signedIn: Boolean, val stale: Boolean, val at: Long, val usage: Usage, val oldSignIn: Boolean = false)

/** A limit with its own window, such as the 30 days of the Codex free plan. */
@Immutable
data class Window(val label: String, val limit: Limit)

@Immutable
data class Context(val percent: Float, val used: Long, val size: Long)

/** The prompt cache: warm until [expiresAt] (s since 1970; 0 when the agent does not know it, as OpenCode). [ttl] is "5m" or "1h". [coldTokens] is what a cold cache caches again. */
@Immutable
data class Cache(val ttl: String, val expiresAt: Long, val hitRatio: Double?, val coldTokens: Long?)

/** From the Claude Code status line JSON. A field is null when Claude Code does not report it. */
@Immutable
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
    /** The effort levels of the model in use, as the agent reports them. Null: it did not say. */
    val efforts: List<String>? = null,
) {
    companion object {
        /** A session that has sent no usage yet: the rings show 0. */
        val EMPTY = Usage(null, null, null, null, null, null)
    }
}

/** [group] and [note] are for the Settings list; an unusable model is on a route the harness cannot use. */
@Immutable
data class Model(val id: String, val name: String, val group: String = "", val note: String = "", val usable: Boolean = true, val efforts: List<String> = emptyList(), val hasEfforts: Boolean = false, /** The level it runs at when a chat names none. Null: mttyd cannot tell. */ val defaultEffort: String? = null)


/**
 * One earlier chat that can be resumed. [modified] is epoch milliseconds. [external]: it runs in a process outside mtty now.
 * [failed]: the error of a run that never ran a turn (a `claude -p` that failed to sign in). It opens read only, not as a resume.
 */
/**
 * The tokens of one agent on one day (usage history). [cost] only where the agent records it. [api]: dollars at the public API prices,
 * [saved]: what the cache saved at those, [unpriced]: the new tokens of models with no public price.
 */
data class UsageTotals(val input: Long, val output: Long, val cacheRead: Long, val cacheWrite: Long, val cost: Double, val turns: Int, val api: Double = 0.0, val saved: Double = 0.0, val unpriced: Long = 0) {
    /** The tokens that are new on this day: input, output and cache writes. Cache reads cost much less and show apart. */
    val fresh get() = input + output + cacheWrite
    /** Dollars: the API price, else what the agent recorded. */
    val dollars get() = if (api > 0) api else cost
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

/**
 * One MCP server of an agent ([McpListPage]). [env] and [headers] are the key names only: mttyd never sends a secret value.
 * [from]: where a server that the page cannot change comes from ("mtty", "claude.ai", the folder of a project); null: of the user.
 */
data class McpServer(val name: String, val transport: String, val enabled: Boolean, val builtin: Boolean, val command: String?, val args: List<String>, val url: String?, val env: List<String>, val headers: List<String>, val from: String? = null)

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
 * ("Retry 2/10: No connection to the service · next try in 4 s"). [skippable]: running tool ids whose bridge can end the
 * step and let the agent go on.
 */
@Immutable
data class Working(val detail: String? = null, val skippable: Set<String> = emptySet())

/** Matching project files returned by `project-files` for `@` autocomplete in the message box. */
@Immutable
data class ProjectFiles(val cwd: String, val query: String, val files: List<String>)

/** A message that waits for the running turn to end. mttyd sends it when the agent stops. [failed]: why it could not go in; it waits for the user. */
@Immutable
data class Queued(val id: String, val text: String, val cid: String? = null, val failed: String? = null, val files: List<String> = emptyList()) {
    /** The pictures that the message attaches: the bubble shows them while it waits. */
    val images: List<String> get() = (IMAGE_TAG.findAll(text).map { it.value.trim().removePrefix("@") } + files.filter { GLASS_IMAGE.containsMatchIn(it) }).distinct().toList()
    /** The words of the message. With files alone mttyd puts their names there. */
    val words: String get() = if (files.isNotEmpty() && text == files.joinToString(" ") { it.substringAfterLast('/') }) "" else withoutVoiceNote(text)
}

/** The id prefix of a message shown at send time, before the transcript has it. */
internal const val PENDING = "pending-"

/** A bubble that the agent got and did not write into its chat ([com.spizganed.mtty.ui.kit.ChatMerger.settle]). */
internal const val SETTLED = "settled-"
internal const val CHAT_RESET_ITEMS = 400
/** The id prefix of a bubble that shows a queued message of another window (no bubble of this app has its cid). */
internal const val QUEUED = "${PENDING}q-"

/** The way of a message that this app sent: on its way, in the window or a queue, or failed. */
enum class Send { Sending, Sent, Failed }

/** How long a sent message waits for the answer "sent" of mttyd. Then its bubble turns red and a tap sends it again. */
internal const val SEND_ACK_MS = 20_000L
/** How many messages the outbox holds before it drops the oldest failed ones. */
internal const val OUTBOX_MAX = 64
internal const val EXPIRED_ERROR = "Too old to resend. Type it again."

/** How long a command waits for the link before it fails with "No link to the Linux system". */
internal const val LINK_WAIT_MS = 6_000L

/** An attached file in a sent text: "@/tmp/mtty-attach/NAME" (mttyd upload). */
private val ATTACH_TAG = Regex("""@\S*/mtty-attach/\S+\s*""")
private val IMAGE_TAG = Regex("""@\S*/mtty-attach/\S+\.(png|jpe?g|gif|webp)\s*""", RegexOption.IGNORE_CASE)
/** The words of a message, for a match: the queue and the transcript hold the attachment tags, the early bubble leaves images out. */
internal fun words(text: String) = text.replace(ATTACH_TAG, "").replace(IMAGE_MARK, "").trim()
/** The mark that an agent puts into the text for each picture of a message. */
private val IMAGE_MARK = Regex("""\[Image #?\d+]\s*""")
/** A queued message as its bubble shows it: no image tags (the bubble shows the pictures, [Queued.images]). */
private fun shownText(text: String) = text.replace(IMAGE_TAG, "").trim()

/** The time that a chat, usage or working message of a session switch waits for the answer of mttyd to the attach. */
private const val SETTLE_MS = 1500L
/** The counter of the row keys of live bubbles ([ChatMerger]). */
internal var liveSeq = 0

/** The models of one harness. [ready] is false while the harness has no login, for example no OpenCode Go key. */
@Immutable
data class Models(val list: List<Model>, val efforts: List<String>, val ready: Boolean, val info: String = "", /** The level in the settings of the agent: it wins over that of the model. */ val defaultEffort: String? = null)

/** A slash command for the chat box hints. */
@Immutable
data class Command(val name: String, val description: String)

/** An image from mttyd: a transcript image ("tx:…") or an image file that a reply names. */
@Immutable
sealed interface Pic {
    @Immutable
    data object Loading : Pic
    /** [full]: decoded for the viewer ([FULL_PX]), or as good as the file gets; else a smaller one for the chat ([PREVIEW_PX]). */
    @Immutable
    data class Ready(val bitmap: ImageBitmap, val full: Boolean = true) : Pic
    @Immutable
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
    "hermes" -> "The self-improving agent of Nous Research. Chat or terminal. Sign In sets its provider."
    "antigravity" -> "Google's terminal coding agent. It replaced Gemini CLI. Sign in with a Google account in the terminal, or add a Google Gemini key in the Oh My Pi accounts."
    "cursor" -> "Cursor's coding agent. Chat or terminal. Needs a Cursor account: run cursor-agent login in a Cursor terminal."
    "grok" -> "xAI's coding agent (Grok Build). Chat or terminal. Sign in once in a Grok terminal, or set XAI_API_KEY."
    "deepseek" -> "DeepSeek Harness, the agent of DeepSeek. Chat only. Put DEEPSEEK_API_KEY in ~/.dsh/.env, or another provider in ~/.dsh/cordis.patch.yml."
    "shell" -> "A plain terminal in Ubuntu."
    else -> ""
}

/** One message from mttyd that the UI shows once: a capture, an upload path or an error. */
sealed interface Event {
    /** [to]: "new" for a file of the first message of New Chat; null for the open chat. */
    data class Uploaded(val path: String, val to: String? = null) : Event
    data class Failed(val error: String) : Event
    data class Trashed(val name: String, val to: String) : Event
    data class Cloned(val name: String) : Event
    data class Reported(val path: String) : Event

    /** A path that an agent named, resolved by mttyd. */
    /** [line]: the line of a "file:42" link, or null. */
    data class Opened(val path: String, val dir: Boolean, val line: Int? = null) : Event

    /** [kind] is "done" or "waiting". */
    data class Alert(
        val session: String, val kind: String, val title: String, val text: String, val reply: String? = null,
        val detail: String = "", val options: List<String> = emptyList(),
        val id: String? = null, val agent: String? = null, val tool: String? = null, val reason: String? = null,
        /** A turn that ended while this many helpers still work: the chat is not done yet. */
        val helpers: Int = 0,
    ) : Event
}

/**
 * The WebSocket link to mttyd (docs/PROTOCOL.md). It connects again 2 s after a drop.
 * Every callback runs on the main thread.
 */
class Mttyd(private val url: String, socket: () -> java.io.File? = { null }) {
    /** The user names a chat. Every list that shows it comes again with the new name. */
    fun rename(chat: String, name: String) { ChatNames.set(chat, name); send("list"); send("history") }

    val connected = MutableStateFlow(false)
    /**
     * Counts the links that opened; 0 while there is none. What a screen asks of each new link hangs on this, not on [connected]: a screen
     * that is not drawn (the app in the background) misses a drop that is over when it comes back.
     */
    val link = MutableStateFlow(0)
    private var links = 0
    val sessions = MutableStateFlow<List<Session>>(emptyList())

    /** True after the first session list of this run: before it, an empty list means nothing. */
    val sessionsKnown = MutableStateFlow(false)
    /** The session of the last `created` answer. The screen that starts one sets null first, then opens the session named here. */
    val newSession = MutableStateFlow<String?>(null)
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
    /** The last statistics of each range, by its number of days: the page shows them while new ones come. */
    val usageHistory = MutableStateFlow(emptyMap<Int, UsageHistory>())
    /** The plan limits of each Claude Code account and of Codex, for the Usage page of all agents (usage-all). */
    val usageAll = MutableStateFlow<List<AccountUsage>?>(null)

    /** The steps of the subagent that the app asked for last ([askSubagent]). Null until mttyd answers. */
    val subagent = MutableStateFlow<Subagent?>(null)
    /** Live cross-harness delegates of the attached session (mtty-delegate / MCP delegate). */
    val delegates = MutableStateFlow<List<DelegateRun>>(emptyList())
    /** The hidden screen that the agent of a session tests an app on (agentADB), by session. No entry: none. */
    val screens = MutableStateFlow<Map<String, HiddenScreen>>(emptyMap())

    /** Matching files of a project for `@` in the message box. */
    val projectFiles = MutableStateFlow<ProjectFiles?>(null)
    fun findProjectFiles(cwd: String, query: String, limit: Int = 15) = send("project-files", "cwd" to cwd, "query" to query, "limit" to limit)
    /** Ends one running step where the agent protocol lets the turn go on. */
    fun skipStep(session: String, tool: String) = send("skip-step", "session" to session, "tool" to tool)

    /** Asks mttyd for the steps of the subagent that the tool call [tool] started. The answer lands in [subagent]. */
    fun askSubagent(tool: String, session: String? = wanted.value) = send("subagent", "tool" to tool, "session" to session?.takeIf { it.isNotEmpty() })
    /** Stops a running cross-harness delegate by id. */
    fun stopSubagent(id: String) = send("subagent-stop", "id" to id)

    /** Types to a helper that works. A delegate gets it at once. A subagent of Claude Code itself gets it from the main agent. */
    fun sayToHelper(delegate: String?, title: String, text: String) {
        if (delegate != null) send("subagent-say", "id" to delegate, "text" to text)
        else sendMessage("Pass this on to your running subagent \"$title\" now, with SendMessage, word for word: $text", emptyList(), "To subagent “$title”: $text")
    }
    /** Sets the auto-deny timeout for waiting subagent permission prompts (0 = off). */
    fun setSubagentTimeout(minutes: Int) { send("set-subagent-timeout", "minutes" to minutes) }
    // Until mttyd sends its list.
    val harness = MutableStateFlow(listOf("claude", "opencode", "shell"))
    /** The attached session as mttyd last reported it. */
    val current = MutableStateFlow<Session?>(null)
    val events = MutableSharedFlow<Event>(extraBufferCapacity = 64) // Room for many uploads of one pick at once.
    /** The chat screens that show [Event.Failed] now. With none, the main screen shows it. */
    val errorScreens = java.util.concurrent.atomic.AtomicInteger()

    /** The OpenCode sign-in and the accounts OpenCode lists. */
    val ocAuth = OpenCodeAuthClient(this)
    /** The user's own providers, and "Check mtty". */
    val providers = ProviderClient(this)
    val selfCheck = SelfCheckClient(this)
    /** The file checkpoints of the open chat, and the chat settings. */
    val rewind = RewindClient(this)
    /** mtty in the browser of a PC: the switch, the code and the paired PCs. */
    val web = WebClient(this)
    /** The groups of tools that agents get, and what they are told. */
    val agentTools = AgentToolsClient(this)
    /** The questions of agents for a key, and the keys that lie in Linux. */
    val keys = KeysClient(this)
    val chat = MutableStateFlow<List<ChatItem>>(emptyList())
    /** The ids of the rows of the last reset batch (a tab switch, a reload). The chat does not animate these rows as new. */
    @Volatile var resetIds: Set<String> = emptySet()
        private set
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
     * One map for each session (session name to item id to key); a closed session drops its map.
     */
    private val rowKeys = HashMap<String, HashMap<String, String>>()
    /** The spinner of a working window: the flavour text, the time and the tokens. Null when no window works. */
    val working = MutableStateFlow<Working?>(null)
    /** The messages that wait for the running turn to end, in the order they go in. */
    val queue = MutableStateFlow<List<Queued>>(emptyList())
    /** False when the attached window has no transcript, for example the shell harness. */
    val chatAvailable = MutableStateFlow(true)
    val usage = MutableStateFlow<Usage?>(null)
    val commands = MutableStateFlow<List<Command>>(emptyList())
    /** The shells installed in the userland, for the shell setting. */
    val shells = MutableStateFlow<List<String>>(emptyList())
    /**
     * Images by source. An entry exists once the UI asks for the image. At most [PIC_COUNT] decoded pictures or [PIC_BYTES]
     * stay: the one used longest ago goes first ([pics]), and a screen that shows it again asks again ([rememberPic]).
     */
    val images = mutableStateMapOf<String, Pic>()
    private val imageMtimes = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val pics = PicBudget(PIC_COUNT, PIC_BYTES)

    /** How many places on screen show each picture now: such a picture stays, also over the budget. Else the pictures of one screen drop each other for ever. */
    private val onScreen = java.util.concurrent.ConcurrentHashMap<String, Int>()
    fun showPic(key: String) { onScreen.merge(key, 1, Int::plus) }
    fun hidePic(key: String) { onScreen.computeIfPresent(key) { _, n -> (n - 1).takeIf { it > 0 } } }

    /** A decoded picture (or its error) came: it goes into [images], and the oldest pictures over the budget go out. */
    private fun putPic(src: String, pic: Pic, bytes: Long, mtime: Long? = null) {
        val old = images[src]
        // The file is gone, but its picture is still here: keep it, as the best there is.
        if (pic is Pic.Failed && old is Pic.Ready) { images[src] = old.copy(full = true); return }
        images[src] = pic
        if (pic is Pic.Ready) {
            if (mtime != null) imageMtimes[src] = mtime else imageMtimes.remove(src)
            pics.put(src, bytes, onScreen.keys).forEach { images.remove(it); imageMtimes.remove(it); fullSrcs.remove(it) }
        } else {
            pics.remove(src)
            imageMtimes.remove(src)
        }
    }

    /** The storage screen: the scanned folder and the build caches. */
    val storage = StorageClient(this)

    /** The agents and the update of the Linux system. */
    val agentSetup = AgentSetupClient(this)

    /** The Claude Code accounts. */
    val accountSetup = AccountSetupClient(this)

    /** The file viewer: the open file and the answers to a save. */
    val viewer = ViewerClient()

    /** Model lists by harness name. */
    val models = MutableStateFlow<Map<String, Models>>(emptyMap())

    /** Terminal bytes of the attached session. */
    var onBytes: (ByteArray) -> Unit = {}

    /** A services command from the CLI or a page of mtty Remote ([entry]: its form), with the answer, or null. The app owns the services. */
    var onServices: ((cmd: String, id: String?, lines: Int, chat: String?, entry: JSONObject?) -> JSONObject?)? = null

    /**
     * A command of mtty-run (see [RunCommand]): sends each output line to the first callback.
     * The second callback gets the function that stops the command.
     */
    var onRun: ((JSONObject, (JSONObject) -> Unit, (() -> Unit) -> Unit) -> Unit)? = null
    private val runs = java.util.concurrent.ConcurrentHashMap<Pair<WebSocket, Int>, () -> Unit>()
    /** The requests that were cancelled, and the links that are down: a command that still waits in [runLane] must not start. */
    private val cancelled = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<WebSocket, Int>>()
    private val downLinks = java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(java.util.WeakHashMap<WebSocket, Boolean>()))
    private fun gone(key: Pair<WebSocket, Int>) = key in cancelled || key.first in downLinks

    private val main = Handler(Looper.getMainLooper())

    /**
     * The work of the CLI calls (mtty-run, mtty-api, mtty-svc), off the main thread. Each kind has its own lane of a few
     * threads: a burst of calls waits in the lane and starts no thread for each call, and a full lane of one kind does not
     * block the other kinds. [close] drops the calls that did not start yet.
     */
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @OptIn(ExperimentalCoroutinesApi::class) private val runLane = Dispatchers.IO.limitedParallelism(8)
    @OptIn(ExperimentalCoroutinesApi::class) private val apiLane = Dispatchers.IO.limitedParallelism(4)
    // A dialog waits up to 5 minutes for the user: its own lane, so it does not block the other calls.
    @OptIn(ExperimentalCoroutinesApi::class) private val askLane = Dispatchers.IO.limitedParallelism(8)
    @OptIn(ExperimentalCoroutinesApi::class) private val svcLane = Dispatchers.IO.limitedParallelism(4)

    /**
     * Runs a command of mtty-run in [runLane] and streams the output lines back, then {done, code}. [from]: the link that asked. Only it gets
     * the answer, here and in [api] and [svc]: a new mttyd counts its requests from 1 again, so there the answer would reach another one.
     */
    internal fun run(m: JSONObject, from: WebSocket) {
        val req = m.optInt("req", -1)
        val key = from to req
        if (m.optBoolean("cancel")) { cancelled += key; runs.remove(key)?.invoke(); return }
        fun out(j: JSONObject) { from.send(j.put("t", "run").put("req", req).toString()) }
        // mttyd sends the command to every link of the app. Only the main link has a handler; a bubble link stays
        // silent, or its answer would come first and fail the command.
        val handler = onRun ?: return
        // The link went down, or the cancel came, while this waited in the lane or before the command could be stopped.
        if (gone(key)) return
        try {
            handler(m, { j -> if (j.optBoolean("done")) runs.remove(key); out(j) }, { runs[key] = it; if (gone(key)) runs.remove(key)?.invoke() })
        } catch (e: Exception) { runs.remove(key); throw e }
    }

    /** The link [from] is down: nobody reads the output of its commands. */
    internal fun stopRuns(from: WebSocket) { downLinks += from; cancelled.removeIf { it.first === from }; runs.keys.filter { it.first === from }.forEach { runs.remove(it)?.invoke() } }

    /** The calls of `mtty-api` (see [ApiCommand]): the command, its text, who asks and the chat of the caller (blank: none) in, the answer out. Set by the app. */
    var onApi: ((String, String, String, String) -> JSONObject)? = null
    /** A PC set how long a request of a subagent waits: the app keeps it too. Set by the app. */
    var onSubagentTimeout: ((Int) -> Unit)? = null
    /** The state of the sound of the Linux system (LinuxSound). */
    var onSound: ((JSONObject) -> Unit)? = null

    /** Answers a call of the CLI (mtty-api). Runs in [apiLane]: the clipboard waits for the main thread. */
    internal fun api(m: JSONObject, from: WebSocket) {
        val req = m.optInt("req", -1)
        // Only the main link answers. A bubble link stays silent, as in [run].
        val handler = onApi ?: return
        val answer = Logs.tryLog("Mttyd", "mtty-api ${m.optString("cmd")}") { handler(m.optString("cmd"), m.optString("text"), asker(m.optString("from"), m.optString("session")), m.optString("session")) }
            ?: JSONObject().put("ok", false).put("error", "The call failed")
        from.send(answer.put("t", "api").put("req", req).toString())
    }

    /** Answers a `key-ask`. Only over the link as it is: a new link knows nothing of the question. */
    internal fun answerKey(o: JSONObject) { ws?.send(o.toString()) }

    /** Who calls mtty-api, for the user: the agent (MCP `initialize`) and the title of its chat, or "A script". */
    private fun asker(from: String, session: String): String {
        val chat = sessions.value.firstOrNull { it.name == session }?.title?.trim()?.ifEmpty { null }
        val who = from.trim().ifEmpty { "A script" }
        return if (chat == null) who else "$who in \u201c$chat\u201d"
    }

    /** Answers a services command of the CLI (mtty-svc). Runs in [svcLane]: the command can wait for the service. */
    internal fun svc(m: JSONObject, from: WebSocket) {
        val req = m.optInt("req", -1)
        // Only the main link knows the services. A bubble link stays silent, as in [run].
        val handler = onServices ?: return
        val answer = Logs.tryLog("Mttyd", "mtty-svc ${m.optString("cmd")}") { handler(m.optString("cmd"), if (m.isNull("id")) null else m.optString("id").ifBlank { null }, m.optInt("lines", 200), sessions.value.firstOrNull { it.name == m.optString("session") }?.let { chatName(it, it.name) }, m.optJSONObject("entry")) }
            ?: JSONObject().put("ok", false).put("error", "The servers command failed")
        from.send(answer.put("t", "svc").put("req", req).toString())
    }
    // A ping every 15 s: a mttyd whose event loop hangs keeps the socket open but sends no pong. OkHttp then fails the link,
    // and the app connects again (and App starts mttyd again when the link stays down).
    private val http = OkHttpClient.Builder().socketFactory(UnixSocketFactory(socket)).proxy(java.net.Proxy.NO_PROXY).pingInterval(15, java.util.concurrent.TimeUnit.SECONDS).build()
    private val uploadHttp by lazy {
        http.newBuilder()
            .pingInterval(0, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(5, java.util.concurrent.TimeUnit.MINUTES)
            .readTimeout(5, java.util.concurrent.TimeUnit.MINUTES)
            .callTimeout(0, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }
    @Volatile private var ws: WebSocket? = null
    @Volatile private var token = ""
    @Volatile private var closed = true

    /** The pending reconnect. One runnable, so a close or a new connect can cancel it. */
    private val retry = Runnable { if (!closed) connect() }

    /** True after a refused token: the error shows once, not at each try. */
    private var refused = false

    /** The reason of the last drop: a link that fails each 2 s for one reason logs it once. */
    private var lastDrop: String? = null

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

    /**
     * Streams a file directly to mttyd's HTTP `/upload` endpoint without full-file RAM buffering or Base64.
     * Emits [Event.Uploaded] on success and returns true, or false on any failure.
     */
    internal fun uploadStream(name: String, to: String?, length: Long, open: () -> java.io.InputStream?): Boolean {
        val tok = token
        if (tok.isEmpty()) return false
        val base = url.replaceFirst("ws://", "http://").replaceFirst("wss://", "https://").trimEnd('/')
        val encoded = java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = if (length >= 0) length else -1L
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) {
                val input = open() ?: throw java.io.IOException("Unable to open upload stream")
                input.source().use { sink.writeAll(it) }
            }
        }
        val req = Request.Builder()
            .url("$base/upload?name=$encoded")
            .header("X-Mtty-Token", tok)
            .post(body)
            .build()
        return runCatching {
            uploadHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use false
                val text = resp.body.string()
                val path = JSONObject(text).optString("path").ifEmpty { return@use false }
                events.tryEmit(Event.Uploaded(path, to))
                true
            }
        }.getOrDefault(false)
    }

    fun close() {
        closed = true
        shut = true
        main.removeCallbacks(retry)
        main.removeCallbacks(flushWsChatRunnable)
        synchronized(wsChatLock) { wsChatQueue.clear(); wsChatFlushPosted = false }
        ws?.close(1000, null)
        ws = null
        connected.value = false
        link.value = 0
        jobs.coroutineContext.cancelChildren()
    }

    /** Coalesces rapid streaming "chat" WS deltas over a 48 ms window (~20 Hz, matching reveal cadence) before posting to the UI. */
    private class PendingWsChat(val webSocket: WebSocket, val msg: JSONObject, val entries: List<ChatEntry>)
    private val wsChatLock = Any()
    private val wsChatQueue = ArrayList<PendingWsChat>()
    private var wsChatFlushPosted = false
    private val flushWsChatRunnable = Runnable { flushWsChat() }

    private fun flushWsChat() {
        val batch: List<PendingWsChat>
        synchronized(wsChatLock) {
            wsChatFlushPosted = false
            if (wsChatQueue.isEmpty()) return
            batch = ArrayList(wsChatQueue)
            wsChatQueue.clear()
        }
        val entries = ArrayList<ChatEntry>()
        var available: Boolean? = null
        for (p in batch) {
            if (p.webSocket !== ws) continue
            val m = p.msg
            if (m.has("session")) {
                if (m.optString("session") != wanted.value) continue
            } else if (settling != null) {
                if (System.currentTimeMillis() < settleUntil) continue
                settling = null
            }
            entries.addAll(p.entries)
            if (m.has("available")) available = m.getBoolean("available")
        }
        if (entries.isEmpty() && available == null) return
        runCatching { applyChat(entries, reset = false, available = available) }
            .onFailure { Logs.e("Mttyd", "bad message chat", it) }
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
                link.value = ++links
                refused = false
                screens.value = emptyMap() // mttyd tells a new link only of the screens that are there
                lastDrop = null
                if (!visible) send("visible", "on" to false)
                send("list")
                // The schedules set the alarm for a run with the app closed (ScheduleAlarm); an alarm that started the app wakes them.
                send("schedules")
                ScheduleAlarm.wakeAt.takeIf { it > 0 }?.let { ScheduleAlarm.wakeAt = 0; send("schedule-wake", "at" to it) }
                // mttyd forgets with the old link which chat it showed: the new one follows it here, whatever is on screen. Without it the chat stands still.
                wanted.value?.let { pending.keep("follow", null, JSONObject().put("t", "follow").put("session", it).toString()) }
                // The requests for state that came while the link was down.
                pending.drain().forEach { webSocket.send(it) }
                flushQueued(webSocket)
                // A request that the drop lost: ask again for each image that still loads.
                images.filterValues { it is Pic.Loading }.keys.forEach { askImage(it, null) }
            }.let {}

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (webSocket !== ws) return
                val data = bytes.toByteArray()
                main.post {
                    if (webSocket !== ws) return@post
                    onBytes(data)
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== ws) return
                // A text that is no JSON object must not end the link (an exception here makes OkHttp close the socket).
                val m = runCatching { JSONObject(text) }.getOrElse { Logs.e("Mttyd", "bad json from mttyd", it); return }
                // Offload Base64 + BitmapFactory decode to Dispatchers.Default so large images never stall OkHttp's reader thread.
                if (m.optString("t") == "image") {
                    val src = picKey(m.optString("src"), m.text("session"))
                    if (m.optBoolean("unchanged")) return
                    val mtime = if (m.has("mtime") && !m.isNull("mtime")) m.getLong("mtime") else null
                    val data = if (m.has("data")) m.getString("data") else null
                    val err = if (data == null) m.optString("error") else ""
                    jobs.launch(Dispatchers.Default) {
                        val pic = try {
                            if (data != null) decode(src, data) else Pic.Failed(err)
                        } catch (e: Exception) { Pic.Failed("not a readable image") } catch (e: OutOfMemoryError) { Pic.Failed("image too large") }
                        val bytes = (pic as? Pic.Ready)?.bitmap?.asAndroidBitmap()?.allocationByteCount?.toLong() ?: 0L
                        main.post {
                            if (webSocket !== ws) return@post
                            putPic(src, pic, bytes, mtime)
                        }
                    }
                } else if (m.optString("t") == "run") {
                    // A cancel goes at once: the lane can be full of commands that run for long.
                    jobs.launch(if (m.optBoolean("cancel")) Dispatchers.IO else runLane) { Logs.tryLog("Mttyd", "mtty-run") { run(m, webSocket) } }
                } else if (m.optString("t") == "api") {
                    jobs.launch(if (m.optString("cmd") == "dialog") askLane else apiLane) { api(m, webSocket) }
                } else if (m.optString("t") == "svc") {
                    // A services command waits until the service really started or stopped: off the main thread.
                    jobs.launch(svcLane) { svc(m, webSocket) }
                } else if (m.optString("t") == "chat" && !m.optBoolean("reset")) {
                    val entries = runCatching { keepSizes(m); chatEntries(m.getJSONArray("items")) }.getOrNull()
                    if (entries != null) {
                        val post = synchronized(wsChatLock) {
                            wsChatQueue.add(PendingWsChat(webSocket, m, entries))
                            if (!wsChatFlushPosted) { wsChatFlushPosted = true; true } else false
                        }
                        if (post) main.postDelayed(flushWsChatRunnable, 48L)
                    } else {
                        main.post {
                            if (webSocket !== ws) return@post
                            flushWsChat()
                            runCatching { handle(m, null) }.onFailure { Logs.e("Mttyd", "bad message chat", it) }
                        }
                    }
                } else {
                    // Heavy JSON payloads (chat items, sessions, projects, history, subagent, usage-history, models, repos) are
                    // decoded here on OkHttp's single WebSocket reader thread, off the main thread. This one thread reads messages
                    // in order and the main thread runs them in that order: a reset never passes a later delta. A malformed payload
                    // decodes again in handle, which logs it.
                    val decoded = runCatching { decodePayload(m) }.getOrNull()
                    // A message with a missing field must not crash the app: log it and go on.
                    main.post {
                        if (webSocket !== ws) return@post
                        flushWsChat()
                        runCatching { handle(m, decoded) }.onFailure { Logs.e("Mttyd", "bad message ${m.optString("t")}", it) }
                    }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = dropped(webSocket, reason)

            // mttyd refuses a wrong token before the upgrade: HTTP 401 (403 from an older mttyd).
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                dropped(webSocket, if (response?.code == 401 || response?.code == 403) "bad token" else t.message ?: "connection failed")
        })
    }

    /** The process of mttyd ended: the link is down now, also when its socket does not say so. */
    fun lost(reason: String) { ws?.let { dropped(it, reason); it.cancel() } }

    private fun dropped(socket: WebSocket, reason: String) = main.post {
        jobs.launch { stopRuns(socket) }
        if (socket !== ws) return@post
        if (reason != lastDrop) { lastDrop = reason; Logs.w("Mttyd", "link down: $reason") }
        connected.value = false
        link.value = 0
        // A pending first message from an in-flight New Chat must not leak into a restored session after reconnect.
        if (firstMessage?.session == null) firstMessage = null
        if (reason == "bad token" && !refused) { refused = true; events.tryEmit(Event.Failed("mttyd refused the token")) }
        if (!closed) { main.removeCallbacks(retry); main.postDelayed(retry, 2000) }
    }.let {}

    /**
     * After [attach], messages of the session before can still be on the way. A chat, usage or working message waits until mttyd
     * answers the attach (its queue message names the session), or until [SETTLE_MS] pass, so a lost answer never blanks the chat.
     */
    private var settling: String? = null
    private var settleUntil = 0L

    private sealed interface DecodedPayload {
        class Chat(val entries: List<ChatEntry>) : DecodedPayload
        class Sessions(val all: List<Session>, val harnesses: List<String>) : DecodedPayload
        class Projects(val list: List<Project>) : DecodedPayload
        class History(val list: List<HistoryEntry>) : DecodedPayload
        class UsageHist(val data: UsageHistory) : DecodedPayload
        class ModelList(val harness: String, val data: Models) : DecodedPayload
        class Repos(val list: List<Repo>) : DecodedPayload
    }

    private fun decodePayload(m: JSONObject): DecodedPayload? = when (m.optString("t")) {
        "chat", "subagent" -> { keepSizes(m); DecodedPayload.Chat(chatEntries(m.getJSONArray("items"))) }
        "sessions" -> decodeSessions(m)
        "projects" -> DecodedPayload.Projects(decodeProjects(m))
        "history" -> DecodedPayload.History(decodeHistory(m))
        "usage-history" -> DecodedPayload.UsageHist(decodeUsageHistory(m))
        "models" -> decodeModels(m)
        "repos" -> DecodedPayload.Repos(decodeRepos(m))
        else -> null
    }

    private fun decodeSessions(m: JSONObject): DecodedPayload.Sessions {
        val list = m.getJSONArray("list")
        val all = (0 until list.length()).map { session(list.getJSONObject(it)) }
        val h = m.getJSONArray("harness")
        val harnesses = (0 until h.length()).map { h.getString(it) }
        return DecodedPayload.Sessions(all, harnesses)
    }

    private fun decodeProjects(m: JSONObject): List<Project> {
        val list = m.getJSONArray("list")
        return (0 until list.length()).map {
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

    private fun decodeHistory(m: JSONObject): List<HistoryEntry> {
        val list = m.getJSONArray("list")
        return (0 until list.length()).map {
            val o = list.getJSONObject(it)
            HistoryEntry(o.getString("id"), o.getString("harness"), o.getString("cwd"), ChatNames.of(o.getString("id")) ?: o.getString("title"), o.getLong("modified"), o.optJSONObject("external") != null,
                o.optString("failed").takeIf { !o.isNull("failed") && it.isNotEmpty() }, o.text("project"))
        }.distinctBy { it.harness to it.id } // the lists key rows by harness and id: a double key crashes Compose
    }

    private fun decodeUsageHistory(m: JSONObject): UsageHistory {
        val list = m.getJSONArray("days")
        fun totals(a: JSONObject?) = a?.keys()?.asSequence()?.associateWith { k ->
            val t = a.getJSONObject(k)
            UsageTotals(t.optLong("input"), t.optLong("output"), t.optLong("cacheRead"), t.optLong("cacheWrite"), t.optDouble("cost", 0.0), t.optInt("turns"), t.optDouble("api", 0.0), t.optDouble("saved", 0.0), t.optLong("unpriced"))
        } ?: emptyMap()
        return UsageHistory(
            (0 until list.length()).map { i -> list.getJSONObject(i).let { d -> UsageDay(d.getString("day"), totals(d.getJSONObject("agents"))) } },
            totals(m.optJSONObject("models")), totals(m.optJSONObject("projects")), totals(m.optJSONObject("hours")),
        )
    }

    private fun decodeRepos(m: JSONObject): List<Repo> {
        val list = m.getJSONArray("list")
        return (0 until list.length()).map {
            val o = list.getJSONObject(it)
            Repo(o.getString("nameWithOwner"), o.getBoolean("isPrivate"), o.optString("description"))
        }
    }

    private fun decodeModels(m: JSONObject): DecodedPayload.ModelList {
        val list = m.getJSONArray("list")
        val efforts = m.getJSONArray("efforts")
        return DecodedPayload.ModelList(
            m.getString("harness"),
            Models(
                (0 until list.length()).map { list.getJSONObject(it).let { o -> Model(o.getString("id"), o.getString("name"), o.optString("group"), o.optString("note"), o.optBoolean("usable", true), o.optJSONArray("efforts")?.let { e -> (0 until e.length()).map { i -> e.getString(i) } }.orEmpty(), o.has("efforts"), o.text("defaultEffort")) } },
                (0 until efforts.length()).map { efforts.getString(it) },
                m.getBoolean("ready"),
                m.optString("info"),
                m.text("defaultEffort"),
            ),
        )
    }

    /** One message of mttyd. Internal for the tests (MttydChatTest). */
    internal fun handle(m: JSONObject) = handle(m, null)

    private fun handle(m: JSONObject, decoded: DecodedPayload?) {
        val type = m.optString("t")
        if (type == "chat" || type == "usage" || type == "working" || type == "delegates" || type == "subagent" || type == "checkpoints") {
            // mttyd names the session of each such message: one of a session that this screen no longer shows is dropped.
            if (m.has("session")) {
                if (m.optString("session") != wanted.value) return
            } else if (settling != null) {
                // An older mttyd names no session: wait until it answers the attach, or until SETTLE_MS pass.
                if (System.currentTimeMillis() < settleUntil) return
                settling = null
            }
        }
        if (storage.handle(type, m) || ocAuth.handle(type, m) || agentSetup.handle(type, m) ||
            accountSetup.handle(type, m) || viewer.handle(type, m) ||
            providers.handle(type, m) || selfCheck.handle(type, m) || rewind.handle(type, m) || web.handle(type, m) || agentTools.handle(type, m) || keys.handle(type, m)
        ) return
        when (type) {
            "opened" -> events.tryEmit(Event.Opened(m.getString("path"), m.getBoolean("dir"), m.optInt("line").takeIf { it > 0 }))
            "sessions" -> {
                val parsed = (decoded as? DecodedPayload.Sessions) ?: decodeSessions(m)
                val all = parsed.all
                // A session the user just closed stays out of the list until mttyd confirms it is gone.
                if (BuildConfig.DEBUG) closing.filter { c -> all.none { it.name == c } }.forEach { Timing.mark("close:$it", "list without it came") }
                closing.retainAll(all.map { it.name }.toSet())
                closedHere.listed(all.map { it.name })
                // A new session can take the name of a closed one: its chat must not start with the old cached chat.
                val liveNames = all.mapTo(HashSet(all.size)) { it.name }
                chatCache.keys.retainAll(liveNames)
                rowKeys.keys.retainAll { it.isEmpty() || it in liveNames }
                resetChat.keys.retainAll(liveNames)
                sessions.value = all.filter { it.name !in closing }
                sessionsKnown.value = true // after the list: who sees it true sees the list too
                harness.value = parsed.harnesses
            }
            "status" -> {
                val s = m.optJSONObject("session")?.let(::session)
                current.value = s
                if (s != null) {
                    val prev = sessions.value
                    val idx = prev.indexOfFirst { it.name == s.name }
                    if (idx >= 0 && prev[idx] != s) {
                        val updated = ArrayList(prev)
                        updated[idx] = s
                        sessions.value = updated
                    }
                }
            }
            "created" -> {
                val created = m.getString("session")
                // Bind any pending first message from New Chat to this exact created session.
                firstMessage?.takeIf { it.session == null }?.let { firstMessage = it.copy(session = created) }
                send("list")
                newSession.value = created
                attach(created)
                showFirst(created) // the session list came first and opened the chat already
            }
            "reported" -> events.tryEmit(Event.Reported(m.getString("path")))
            // The account of a chat switched (the limit card): the session list has the new window.
            "interface" -> send("list")
            "killed" -> { Timing.mark("close:${m.optString("session")}", "mttyd answered killed"); send("list") }
            // The terminal of the shown session ended (the user typed exit, or the agent quit): drop its row at once, then ask for the truth.
            "detached" -> {
                m.optString("session").takeIf { it.isNotEmpty() }?.let { n ->
                    sessions.value = sessions.value.filter { it.name != n }
                    chatCache.remove(n); rowKeys.remove(n); resetChat.remove(n)
                }
                send("list")
            }
            "projects" -> projects.value = (decoded as? DecodedPayload.Projects)?.list ?: decodeProjects(m)
            "subagent" -> {
                val entries = (decoded as? DecodedPayload.Chat)?.entries ?: chatEntries(m.getJSONArray("items"))
                val merge = ChatMerger(emptyList(), marksSubagents = marksSubagents)
                for (e in entries) merge.merge(e)
                val items = merge.items
                subagent.value = Subagent(
                    m.getString("tool"), m.optString("title"), m.optBoolean("found"), m.optBoolean("done", true), items,
                    SubagentStats.from(m.optJSONObject("stats")), m.text("harness"), m.text("model"), m.text("effort"), m.text("delegateId"),
                    m.text("session"),
                )
            }
            "app-screen" -> m.getString("session").let { s ->
                screens.value = if (m.optBoolean("on")) screens.value + (s to HiddenScreen(m.getString("id"), m.optString("app"), m.getInt("w"), m.getInt("h"))) else screens.value - s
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
            "sound" -> onSound?.invoke(m)
            "history" -> history.value = (decoded as? DecodedPayload.History)?.list ?: decodeHistory(m)
            "schedules" -> Schedules.list.value = Schedule.list(m.getJSONArray("list"))
            "usage-all" -> {
                val list = m.getJSONArray("list")
                usageAll.value = (0 until list.length()).map { i ->
                    val o = list.getJSONObject(i)
                    val w = o.optJSONArray("windows")
                    AccountUsage(
                        o.getString("harness"), o.getString("agent"), o.getString("name"), o.optBoolean("signedIn"), o.optBoolean("stale"), o.optLong("at"),
                        Usage(o.optJSONObject("fiveHour")?.let(::limit), o.optJSONObject("sevenDay")?.let(::limit), null, null, null, null,
                            windows = (0 until (w?.length() ?: 0)).map { j -> w!!.getJSONObject(j).let { x -> Window(x.optString("label"), limit(x)) } }),
                        oldSignIn = o.optBoolean("oldSignIn"),
                    )
                }
            }
            "usage-history" -> ((decoded as? DecodedPayload.UsageHist)?.data ?: decodeUsageHistory(m)).let { h -> usageHistory.value = usageHistory.value - h.days.size + (h.days.size to h) }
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
                    list!!.getJSONObject(i).let { o -> McpServer(o.getString("name"), o.optString("transport", "stdio"), o.optBoolean("enabled", true), o.optBoolean("builtin"), o.text("command"), strs(o, "args"), o.text("url"), strs(o, "env"), strs(o, "headers"), o.optString("from").ifEmpty { null }) }
                }, m.text("error"))
            }
            "subagent-timeout" -> onSubagentTimeout?.invoke(m.optInt("minutes"))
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
            "repos" -> repos.value = (decoded as? DecodedPayload.Repos)?.list ?: decodeRepos(m)
            "chat" -> {
                // The WebSocket thread decodes the items ([decoded]); a test decodes them here.
                val list = (decoded as? DecodedPayload.Chat)?.entries ?: chatEntries(m.getJSONArray("items"))
                val reset = m.optBoolean("reset")
                applyChat(list, reset, if (m.has("available")) m.getBoolean("available") else null)
            }
            "wake" -> agentsBusy.value = m.optBoolean("busy", true)
            "taken-back" -> m.getString("text").let { wanted.value?.let { s -> VoiceNotes.lost(voiceKey(s), it) }; takenBack.value = withoutVoiceNote(it) }
            "queue" -> {
                // The queue of a chat that this screen left can still be on the way: it must not show in the next chat.
                if (m.has("session") && m.optString("session") != wanted.value) return
                if (m.optString("session") == settling) settling = null
                val list = m.getJSONArray("list")
                queue.value = (0 until list.length()).map { list.getJSONObject(it).let { o -> Queued(o.getString("id"), o.getString("text"), o.text("cid"), o.text("failed"), o.optJSONArray("files")?.let { a -> List(a.length()) { i -> a.getString(i) } }.orEmpty()) } }
                showQueued()
            }
            "working" -> {
                working.value = m.optJSONObject("working")?.let { s ->
                    val skip = s.optJSONArray("skippable")?.let { a -> (0 until a.length()).mapTo(HashSet()) { a.getString(it) } }.orEmpty()
                    Working(s.text("detail"), skip)
                }
                if (working.value == null && chat.value.any { it is ChatItem.User && it.id.startsWith(PENDING) }) applyChat(emptyList(), false, null)
            }
            "project-files" -> {
                val arr = m.optJSONArray("files")
                val list = if (arr == null) emptyList() else List(arr.length()) { arr.getString(it) }
                projectFiles.value = ProjectFiles(m.optString("cwd"), m.optString("query"), list)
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
                    u.optJSONArray("efforts")?.let { e -> List(e.length()) { i -> e.getString(i) } },
                )
            }).also { u -> u?.context?.let { c -> wanted.value?.let { VoiceNotes.context(voiceKey(it), c.percent) } } }
            "shells" -> m.getJSONArray("list").let { l -> shells.value = (0 until l.length()).map { l.getString(it) } }
            "models" -> {
                val parsed = (decoded as? DecodedPayload.ModelList) ?: decodeModels(m)
                models.value += parsed.harness to parsed.data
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
                val opts = m.optJSONArray("options")?.let { arr -> List(arr.length()) { arr.getString(it) } }.orEmpty()
                val a = Event.Alert(
                    m.getString("session"), m.getString("kind"), m.optString("title"), m.optString("text"), m.optString("reply").ifBlank { null },
                    m.optString("detail"), opts, m.text("id"), m.text("agent"), m.text("tool"), m.text("reason"), m.optInt("helpers"),
                )
                // The end of a turn: the session rows show the new reply now, not at the next session list.
                if (a.kind != "waiting") sessions.value = sessions.value.map { if (it.name == a.session) it.copy(reply = a.reply ?: it.reply, replyAt = System.currentTimeMillis()) else it }
                events.tryEmit(a)
            }
            "trashed" -> events.tryEmit(Event.Trashed(m.getString("name"), m.getString("to")))
            "uploaded" -> events.tryEmit(Event.Uploaded(m.getString("path"), m.optString("to").takeIf { it.isNotEmpty() && !m.isNull("to") }))
            "error" -> {
                if (firstMessage?.session == null) firstMessage = null
                events.tryEmit(Event.Failed(m.optString("error").ifEmpty { m.optString("message", "Unknown error") }))
            }
            "unqueued" -> takingBack.remove(m.getString("id"))?.let { if (m.optBoolean("ok")) tookBack(it) else events.tryEmit(Event.Failed("The agent already has this message")) }
            "sent" -> { sendResults.tryEmit(m.getString("cid") to null); sendState(m.getString("cid"), Send.Sent, null) }
            "send-failed" -> { sendResults.tryEmit(m.getString("cid") to (m.text("error") ?: "unknown error")); outbox[m.getString("cid")]?.attempt = -1; sendState(m.getString("cid"), Send.Failed, m.text("error")) }
        }
    }

    private fun limit(o: JSONObject) = Limit(o.optDouble("used_percentage", 0.0).toFloat(), o.optLong("resets_at"))

    /** The row keys of the attached session ([rowKeys]). */
    private fun sessionKeys() = rowKeys.getOrPut(wanted.value.orEmpty()) { HashMap() }

    /** Persistent merger for the attached session so streaming tokens do not rebuild 4 HashMaps across all N items. */
    private var activeMerger: ChatMerger? = null
    private var activeMergerSession: String? = null
    /** Chat id of each session at its last reset, to drop settled bubbles when a session changes chat. */
    private val resetChat = HashMap<String, String>()

    private fun setChat(items: List<ChatItem>, keepMerger: Boolean = false) {
        if (!keepMerger) activeMerger = null
        chat.value = items
    }

    private fun applyChat(list: List<ChatEntry>, reset: Boolean, available: Boolean?) {
        // A reset (a new transcript file) keeps the bubbles that the user sent and the transcript has not shown yet.
        if (reset) wanted.value?.let { Timing.mark("switch:$it", "reset came (${list.size} items)") }
        val mergeStart = System.nanoTime()
        val w = wanted.value
        val merge = if (!reset && activeMerger != null && activeMergerSession == w) {
            activeMerger!!.also {
                it.takenBack = takenBackText
                it.marksSubagents = marksSubagents
            }
        } else {
            // Drop settled bubbles only when the session's chat changed, or when a cut reset (>= 400 items) starts after them.
            val start = if (reset) {
                val session = w?.let { s -> sessions.value.firstOrNull { it.name == s } }
                val chatId = session?.chat
                val chatChanged = w != null && session != null && w in resetChat && resetChat[w] != chatId
                if (w != null && session != null) {
                    if (chatId != null) resetChat[w] = chatId else resetChat.remove(w)
                }
                val cut = list.size >= CHAT_RESET_ITEMS
                val first = if (cut) {
                    list.firstNotNullOfOrNull { e -> when (e) { is ChatEntry.User -> e.item.ts; is ChatEntry.Text -> e.ts; is ChatEntry.Tool -> e.item.ts; else -> null } } ?: Long.MAX_VALUE
                } else Long.MIN_VALUE
                chat.value.filterIsInstance<ChatItem.User>().filter {
                    it.id.startsWith(PENDING) || (it.id.startsWith(SETTLED) && !chatChanged && (!cut || (it.ts ?: 0) >= first))
                }.map { if (it.id.startsWith(SETTLED)) it.copy(id = PENDING + it.id.removePrefix(SETTLED)) else it }
            } else chat.value
            merger(start).also {
                activeMerger = it
                activeMergerSession = w
            }
        }
        for (e in list) merge.merge(e, reset = reset)
        if (working.value == null) merge.settle()
        takenBackText = merge.takenBack
        val items = merge.items
        if (BuildConfig.DEBUG && list.size > 20) android.util.Log.d("Perf", "chat merge: ${list.size} items in ${(System.nanoTime() - mergeStart) / 1_000_000} ms")
        if (reset) resetIds = items.mapTo(HashSet()) { it.id }
        setChat(items, keepMerger = true)
        w?.let {
            val hasPending = items.any { x -> x is ChatItem.User && x.id.startsWith(PENDING) }
            chatCache[it] = if (hasPending) items.filterNot { x -> x is ChatItem.User && x.id.startsWith(PENDING) } else items
        }
        showQueued()
        if (available != null) chatAvailable.value = available
    }

    /** A merge of chat items into [start], with the state of this link. Set [takenBackText] from it after the merge. */
    private fun merger(start: List<ChatItem>) = ChatMerger(start, sessionKeys(), takenBackText, marksSubagents, ::queuedOf)

    // mttyd titles a new session with its session name ("home"): a chat has no title then, and reads "New Chat". A terminal keeps it.
    private fun session(o: JSONObject) = sessionAsSent(o).let { s ->
        ChatNames.of(s.chat)?.let { s.copy(title = it) } ?: if (s.window != SHELL && s.title == s.name) s.copy(title = "") else s
    }

    private fun sessionAsSent(o: JSONObject) = Session(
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
                p.text("id"), p.text("agent"), p.text("tool"), p.text("reason"), p.optLong("expiresAt").takeIf { it > 0 },
            )
        },
        o.optJSONObject("login")?.let {
            Login(it.optString("url").ifBlank { null }, it.optBoolean("code"), it.optString("title").ifBlank { null }, shown = it.optString("shown").ifBlank { null })
        },
        o.optInt("shells"),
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
                l.optBoolean("wait"),
                l.optLong("at").takeIf { it > 0 },
                l.optBoolean("retry"),
                l.optString("mode").ifBlank { "auto" },
                l.optBoolean("willHandOff"),
                l.optLong("coldTokens").takeIf { it > 0 },
            )
        },
        o.optJSONObject("update")?.let { u -> AgentUpdate(u.getString("agent"), u.getString("name"), u.getString("version"), u.optString("have")) },
        Caps.from(o.optJSONObject("caps")).also { if (it != null) marksSubagents = true },
        o.optJSONObject("external") != null,
        o.text("reply"),
        o.optLong("replyAt"),
        o.optLong("startedAt"),
        o.text("project"),
        helpers = o.optInt("helpers"), failed = o.optBoolean("failed"), paused = o.optInt("paused"), guard = o.optBoolean("guard"),
        subagentShells = o.optJSONArray("subagentShells")?.let { a ->
            (0 until a.length()).map { i ->
                val x = a.getJSONObject(i)
                SubagentShell(
                    x.optString("task"), x.optString("tool"), x.optString("desc"),
                    x.text("parent"), x.text("parentTool"), x.optLong("startedAt").takeIf { it > 0 },
                )
            }
        }.orEmpty(),
        waitingHelpers = o.optJSONArray("waitingHelpers")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
        runningHelpers = o.optJSONArray("runningHelpers")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
        modes = AgentMode.list(o.optJSONArray("modes")),
    )

    /** mttyd marks the subagent calls and results itself: it sends `caps`, which came in the same version. */
    @Volatile private var marksSubagents = false

    /** The session the UI wants. The terminal view attaches it when it knows its size. */
    val wanted = MutableStateFlow<String?>(null)

    /** The last chat of each session, so a switch shows it at once. mttyd then sends a reset that replaces it. */
    private val chatCache = HashMap<String, List<ChatItem>>()

    /** The first message of New Chat: it went with the start (`new` with "text" and "files"). The next chat that opens shows it at once. */
    @Volatile var firstMessage: FirstMessage? = null

    /** [shown]: the bubble text (the words and "@path" of each file that is no image); [images]: the attached pictures; [session]: bound once `created` arrives. */
    data class FirstMessage(val shown: String, val images: List<String>, val session: String? = null)

    fun attach(name: String) {
        // The chat and the usage on screen belong to the session before: drop them, so they do not show under the new one.
        if (wanted.value != name) {
            synchronized(wsChatLock) { wsChatQueue.clear() }
            setChat(chatCache[name].orEmpty() + outbox.values.filter { it.session == name }.mapNotNull { it.bubble }); queue.value = emptyList(); usage.value = null; working.value = null; delegates.value = emptyList(); subagent.value = null
            showFirst(name)
            takenBackText = null // it belonged to the chat before
            settling = name; settleUntil = System.currentTimeMillis() + SETTLE_MS
            // The chat of the new session is asked for at once. The terminal view attaches later, after the frame that shows the
            // new screen, and its attach follows the same session again.
            send("follow", "session" to name)
        }
        wanted.value = name
    }

    /**
     * A chat that New Chat started: its first message shows as a bubble on its way until the transcript line replaces it
     * (merge matches it by its words). Only in the session that `created` named, never in an unrelated chat.
     */
    private fun showFirst(name: String) {
        val f = firstMessage?.takeIf { it.session == name } ?: return
        firstMessage = null
        setChat(chat.value + ChatItem.User("${PENDING}first", f.shown, System.currentTimeMillis(), send = Send.Sending, images = f.images))
    }

    /**
     * A message on its way: kept until mttyd answers "sent", so a retry sends the same text and files with the same id to the same
     * chat. [bubble]: its row, which comes back when the user returns to that chat ([attach]).
     */
    private data class Outgoing(val text: String, val files: List<String>, val session: String?, var bubble: ChatItem.User?, var attempt: Int = 0, var failedAt: Long = 0L)

    /** The messages of this app that mttyd has not answered yet, by their id (cid). The main thread only. */
    private val outbox = LinkedHashMap<String, Outgoing>()

    /**
     * Sends a message of the user to the open chat. Its bubble ([shown]) shows at once and says Sending; the answer of mttyd
     * makes it Sent, or a red Failed that a tap sends again ([retry]). The transcript line replaces the bubble later.
     */
    fun sendMessage(text: String, files: List<String>, shown: String, images: List<String> = emptyList(), spoken: Boolean = false) {
        takenBackText = null
        val cid = java.util.UUID.randomUUID().toString()
        val bubble = if (shown.isBlank() && images.isEmpty()) null else ChatItem.User("$PENDING$cid", shown, System.currentTimeMillis(), cid = cid, send = Send.Sending, images = images)
        if (bubble != null) setChat(chat.value + bubble)
        pruneOutbox()
        outbox[cid] = Outgoing(voiceTag(text, spoken) + text, files, wanted.value, bubble)
        deliver(cid)
    }

    private fun voiceKey(session: String) = VoiceNotes.key(session, sessions.value.firstOrNull { it.name == session }?.chat)

    /** The note of voice mode before [text] ([VoiceNotes]). A slash command must stay first, and files alone have no words: the next message has it. */
    private fun voiceTag(text: String, spoken: Boolean): String {
        val key = voiceKey(wanted.value ?: return "")
        if (!spoken && text.startsWith("/compact")) VoiceNotes.forget(key)
        return if (!spoken && (text.isBlank() || text.startsWith("/"))) "" else VoiceNotes.before(key, spoken)
    }

    /** A failed message stays in [outbox] for a retry. Above [OUTBOX_MAX] the oldest failed ones go, and their bubbles say [EXPIRED_ERROR]. */
    private fun pruneOutbox() {
        if (outbox.size < OUTBOX_MAX) return
        val it = outbox.entries.iterator()
        while (it.hasNext() && outbox.size >= OUTBOX_MAX) {
            val e = it.next()
            if (e.value.failedAt > 0) { it.remove(); expire(e.key) }
        }
    }

    /** The bubble of [cid] stays red and says that a tap cannot send it again. */
    private fun expire(cid: String) {
        setChat(chat.value.map { if (it is ChatItem.User && it.cid == cid) it.copy(send = Send.Failed, error = EXPIRED_ERROR) else it })
    }

    /** Sends a failed message again, with its id: mttyd types it only once. */
    fun retry(item: ChatItem.User) {
        val cid = item.cid
        // mttyd took it into the queue and could not send it: this app has no copy any more, so the text goes back to the box.
        if (cid == null || cid !in outbox) return queuedOf(item)?.let(::takeBack) ?: cid?.let(::expire) ?: Unit
        sendState(cid, Send.Sending, null)
        deliver(cid)
    }

    private fun deliver(cid: String) {
        val out = outbox[cid] ?: return
        val attempt = ++out.attempt
        val json = JSONObject().put("t", "send").put("text", out.text).put("files", org.json.JSONArray(out.files)).put("cid", cid).put("session", out.session)
        // No link: say so now. Requests for state wait for the link (PendingRequests); a message must not go in late unseen.
        // The link is starting or back in a moment: the message waits for it ([LINK_WAIT_MS]).
        if (!connected.value && !shut) return queue(json.toString(), cid)
        if (!connected.value || ws?.send(json.toString()) != true) return sendState(cid, Send.Failed, "No link to Ubuntu")
        awaitAck(cid, attempt)
    }

    private fun awaitAck(cid: String, attempt: Int) =
        main.postDelayed({ if (outbox[cid]?.attempt == attempt) sendState(cid, Send.Failed, "No answer from Ubuntu") }, SEND_ACK_MS)

    /** A command of [send] or [deliver] that waits for the link. [cid]: the message it carries, if any. */
    private class PendingCmd(val text: String, val cid: String?)
    private val queued = ArrayList<PendingCmd>()

    /** Holds [text] until the link opens. After [LINK_WAIT_MS] with no link, it fails with the visible error. */
    private fun queue(text: String, cid: String?) {
        val item = PendingCmd(text, cid)
        synchronized(queued) { queued += item }
        main.postDelayed({
            if (synchronized(queued) { queued.remove(item) }) {
                if (cid != null) sendState(cid, Send.Failed, "No link to Ubuntu") else noLink()
            }
        }, LINK_WAIT_MS)
    }

    /** The link is open: sends the queued commands in order. */
    private fun flushQueued(webSocket: WebSocket) {
        val items = synchronized(queued) { queued.toList().also { queued.clear() } }
        for (q in items) {
            if (!webSocket.send(q.text)) { if (q.cid != null) sendState(q.cid, Send.Failed, "No link to Ubuntu") else noLink(); continue }
            q.cid?.let { cid -> outbox[cid]?.let { awaitAck(cid, it.attempt) } }
        }
    }

    /** Sets the way of the bubble of [cid]. A message with no bubble (files only) that fails shows its error as an event. */
    private fun sendState(cid: String, send: Send, error: String?) {
        if (send == Send.Failed) outbox[cid]?.let { o -> o.session?.let { VoiceNotes.lost(voiceKey(it), o.text) } }
        if (send == Send.Sent) outbox.remove(cid)
        else outbox[cid]?.let { it.failedAt = if (send == Send.Failed) System.currentTimeMillis() else 0L; it.bubble = it.bubble?.copy(send = send, error = error) }
        var found = false
        val items = chat.value.map { if (it is ChatItem.User && it.cid == cid) { found = true; it.copy(send = send, error = error) } else it }
        if (found) setChat(items) else if (send == Send.Failed) events.tryEmit(Event.Failed("Not sent: ${error ?: "unknown error"}"))
    }

    /** Moves a cancelled prompt out of the chat and back to the chat box: its bubble goes, a late line stays out. */
    fun restore(text: String) {
        takenBackText = text
        val list = chat.value.toMutableList()
        val i = list.indexOfLast { it is ChatItem.User && it.text.trim() == text.trim() }
        if (i >= 0) { list.removeAt(i); setChat(list) }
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

    /** Held by the one window that reads the uploads and the texts that come back: two bubbles can share this link. */
    val uploadsTaken = kotlinx.coroutines.sync.Mutex()
    val backToBoxTaken = kotlinx.coroutines.sync.Mutex()

    /** A queued message that the user took back: the chat box of the open chat adds its text and files. */
    val backToBox = kotlinx.coroutines.flow.MutableSharedFlow<Queued>(extraBufferCapacity = 4)

    /**
     * The queued message [q] goes back to the chat box, as the Up key does in Claude Code: the queue drops it and its bubble goes.
     * Send queues it again if the turn still runs. The agent can have it by now: the bubble goes only when mttyd says that it took it out.
     */
    fun takeBack(q: Queued) {
        takingBack[q.id] = q
        send("unqueue", "id" to q.id)
    }

    /** The take-backs that wait for the answer of mttyd, by the id of the queued message. */
    private val takingBack = HashMap<String, Queued>()

    /** The end of each send, by its cid: null, or the error. A reply typed in a notification waits for it. */
    val sendResults = kotlinx.coroutines.flow.MutableSharedFlow<Pair<String, String?>>(extraBufferCapacity = 16)

    private fun tookBack(q: Queued) {
        wanted.value?.let { VoiceNotes.lost(voiceKey(it), q.text) }
        takenBackText = withoutVoiceNote(q.text)
        q.cid?.let { outbox.remove(it) }
        setChat(chat.value.filterNot { it is ChatItem.User && ((q.cid != null && it.cid == q.cid) || it.id == "$QUEUED${q.id}") })
        backToBox.tryEmit(q)
    }

    /**
     * The bubble is the only mark of a queued message. A queued message of this app has the cid of its bubble. A queued message
     * with no bubble (sent from another window, or the chat loaded again) gets one at the end of the chat, with the id [QUEUED]
     * and the queue id; it goes when its message leaves the queue. The match is by id, never by text.
     */
    private fun showQueued() {
        val q = queue.value
        val currentItems = chat.value
        if (q.isEmpty() && currentItems.none { it is ChatItem.User && it.id.startsWith(QUEUED) }) return
        val qids = q.mapTo(HashSet(q.size)) { it.id }
        var items = currentItems.filterNot { it is ChatItem.User && it.id.startsWith(QUEUED) && it.id.removePrefix(QUEUED) !in qids }
        val users = items.filterIsInstance<ChatItem.User>()
        val cids = users.mapNotNullTo(HashSet()) { it.cid }
        // A row key must stay unique: a bubble that a transcript line replaced keeps the key of the queued bubble.
        val shownQids = HashSet<String>()
        for (u in users) {
            if (u.id.startsWith(QUEUED)) shownQids.add(u.id.removePrefix(QUEUED))
            if (u.key.startsWith(QUEUED)) shownQids.add(u.key.removePrefix(QUEUED))
        }
        val missing = q.filter { (it.cid == null || it.cid !in cids) && it.id !in shownQids }
        if (missing.isNotEmpty()) {
            items = items + missing.map { ChatItem.User("$QUEUED${it.id}", shownText(it.words), null, images = it.images, send = if (it.failed != null) Send.Failed else null, error = it.failed) }
        }
        if (items != currentItems) setChat(items)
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
    /** A chat that the user closed: its alerts and its bubble go. Set by the app. */
    var onKill: ((String) -> Unit)? = null

    fun kill(session: String) {
        onKill?.invoke(session)
        val name = sessions.value.firstOrNull { it.name == session }?.name ?: session
        Timing.start("close:$session")
        closing += session
        closedHere.add(session)
        chatCache.remove(session)
        rowKeys.remove(session)
        resetChat.remove(session)
        VoiceNotes.forget(session)
        sessions.value = sessions.value.filter { it.name != session }
        send("kill", "session" to session)
        main.postDelayed({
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
        // The chat that the user acts on: the link can follow another one, or none yet, when the message arrives.
        if (type in OF_CHAT && !o.has("session")) o.put("session", wanted.value)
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
        events.tryEmit(Event.Failed("No link to Ubuntu. It is restarting; try again shortly."))
    }

    /** Drops the decoded images. A screen that shows one asks again ([rememberPic]). */
    fun dropImages() { images.clear(); pics.clear(); imageMtimes.clear(); fullSrcs.clear() }

    /** Drops decoded images and cached transcripts of non-active sessions when Android trims memory. */
    fun trimMemory() {
        dropImages()
        val active = wanted.value
        chatCache.keys.retainAll { it == active }
        val live = sessions.value.mapTo(HashSet()) { it.name }
        rowKeys.keys.retainAll { it == active || it in live }
        resetChat.keys.retainAll { it == active || it in live }
        val kept = onScreen.keys
        if (picSizes.size > PIC_META_MAX) picSizes.keys.retainAll { it in images || it in kept }
        if (iconSrcs.size > PIC_META_MAX) iconSrcs.retainAll { it in images || it in kept }
    }

    /** The sources that are project icons: they decode to [ICON_PX] at most, so many icons stay inside the [pics] budget. */
    private val iconSrcs: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** The sources that the viewer shows: they decode to [FULL_PX]. */
    private val fullSrcs: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** The size in px of each picture file seen, by key. It outlives the bitmap, so the box of a dropped picture keeps its shape. */
    private val picSizes = java.util.concurrent.ConcurrentHashMap<String, androidx.compose.ui.unit.IntSize>()

    /** The sizes that mttyd read for the pictures of a chat message, before the first of them loads. */
    internal fun keepSizes(m: JSONObject) {
        val sizes = m.optJSONObject("sizes") ?: return
        for (src in sizes.keys()) sizes.getJSONArray(src).let {
            val (w, h) = it.getInt(0) to it.getInt(1)
            if (w > 0 && h > 0) picSizes[picKey(src, m.text("session"))] = androidx.compose.ui.unit.IntSize(w, h) // a broken file says 0: it has no shape
        }
    }

    fun picSize(key: String): androidx.compose.ui.unit.IntSize? = picSizes[key]

    /** Like [image], in the size for the viewer. The smaller one stays visible until it comes. */
    fun fullImage(key: String) {
        fullSrcs.add(key)
        if ((images[key] as? Pic.Ready)?.full == false) askImage(key, null) else image(key)
    }

    /** Asks mttyd for a project icon once (small decode); the result lands in [images] like [image]. */
    fun icon(src: String) { iconSrcs.add(src); image(src) }

    /** Asks mttyd for the image of [key] ([picKey]); a cached one stays visible while mttyd compares its time, a failed one is asked for again. */
    fun image(key: String) {
        val existing = images[key]
        if (existing is Pic.Loading) return
        if (existing is Pic.Ready) {
            pics.touch(key)
            askImage(key, imageMtimes[key] ?: return)
            return
        }
        if (existing == null) images[key] = Pic.Loading
        askImage(key, null)
    }

    private fun askImage(key: String, mtime: Long?) {
        val (session, src) = if (PIC_SEP in key) key.substringBefore(PIC_SEP) to key.substringAfter(PIC_SEP) else null to key
        send("image", "src" to src, "session" to session, "mtime" to mtime)
    }

    /** Decodes the picture of [key] to the size of its use, to keep memory low, and notes the size of the file ([picSizes]). */
    private fun decode(key: String, b64: String): Pic {
        val maxPx = when (key) { in fullSrcs -> FULL_PX; in iconSrcs -> ICON_PX; else -> PREVIEW_PX }
        val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val long = maxOf(bounds.outWidth, bounds.outHeight)
        // The sample halves the picture while it stays big enough; the density scales the rest, so a picture just over the limit stays sharp.
        var sample = 1
        while (long / (sample * 2) >= maxPx) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            if (long / sample > maxPx) { inScaled = true; inDensity = long / sample; inTargetDensity = maxPx }
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return Pic.Failed("not a readable image")
        picSizes[key] = androidx.compose.ui.unit.IntSize(bounds.outWidth, bounds.outHeight)
        return Pic.Ready(bitmap.asImageBitmap(), full = maxPx == FULL_PX || long <= maxPx)
    }

    fun keys(data: ByteArray) {
        ws?.send(data.toByteString())
    }
}

/**
 * The messages that only follow the view (size, scroll, a picture to show, attach and visible: the link sends them again when it
 * opens). With no link they go with no error. Only a user action (send, model, mode, effort, account) reports "No link".
 */
private val QUIET = setOf("resize", "scroll-end", "image", "keys", "attach", "visible", "look", "chat-pins", "chat-names")

/** The actions on the open chat. */
private val OF_CHAT = setOf("send", "stop", "answer", "unqueue", "mode", "model", "effort", "commands", "subagent-stop", "subagent-say")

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
        val key = if (type == "models") "$type:${harness.orEmpty()}" else type
        waiting.remove(key)
        waiting[key] = text
        return true
    }

    /** The kept requests, oldest first. The list is empty after the call. */
    @Synchronized fun drain(): List<String> = waiting.values.toList().also { waiting.clear() }

    companion object {
        val KEPT = setOf("commands", "models", "follow", "list", "history", "agents", "usage-all", "usage-refresh", "usage-history", "schedules")
    }
}

/** The long side of a decoded project icon, of a picture in the chat (about 4 MB at most) and of one in the viewer (16 MB at most). */
internal const val ICON_PX = 256
internal const val PREVIEW_PX = 1024
internal const val FULL_PX = 2048
/** The budget of [Mttyd.images]: at most this many decoded pictures, and at most this many bytes of them. */
internal const val PIC_COUNT = 64
internal const val PIC_BYTES = 64L * 1024 * 1024
private const val PIC_META_MAX = 256

/**
 * The decoded pictures in memory by their last use, oldest first, with their size. Pure, for tests: [Mttyd] removes from its
 * map the sources that [put] gives back.
 */
internal class PicBudget(private val maxCount: Int, private val maxBytes: Long) {
    private val sizes = LinkedHashMap<String, Long>(16, 0.75f, true)
    private var total = 0L

    /** Adds [src] or uses it again. Gives back the sources to drop, oldest first; never [src] itself or one of [keep]. */
    fun put(src: String, bytes: Long, keep: Set<String> = emptySet()): List<String> {
        sizes.remove(src)?.let { total -= it }
        sizes[src] = bytes
        total += bytes
        val drop = ArrayList<String>()
        val it = sizes.entries.iterator()
        while ((sizes.size > maxCount || total > maxBytes) && it.hasNext()) {
            val e = it.next()
            if (e.key == src || e.key in keep) continue
            total -= e.value
            drop += e.key
            it.remove()
        }
        return drop
    }

    /** Marks [src] as used now. */
    fun touch(src: String) { sizes.get(src) }

    fun remove(src: String) { sizes.remove(src)?.let { total -= it } }

    fun clear() { sizes.clear(); total = 0 }

    val count get() = sizes.size
    val bytes get() = total
}

/** The sessions that this app closed. A list that names one again (a new session with that name, or a failed close) drops it. */
internal class ClosedSessions {
    private val names: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun add(session: String) { names += session }

    /** mttyd sent the session list [listed]: a name in it is a live session. */
    fun listed(listed: Collection<String>) { names.removeAll(listed.toSet()) }

    operator fun contains(session: String) = session in names
}

private const val PIC_SEP = '\u0000'
private const val PIC_RETRIES = 3
private const val PIC_RETRY_MS = 1500L

/** The cache key of the image [src]: a path relative to the folder of a chat, and a picture of its transcript, belong to that [session]. */
internal fun picKey(src: String, session: String?) =
    if (session == null || src.startsWith("/") || src.startsWith("~/")) src else "$session$PIC_SEP$src"

/** The image [src] from mttyd: asks for it when it is not in memory (the first time, and again after [Mttyd.dropImages]). [full]: for the viewer. */
@androidx.compose.runtime.Composable
internal fun rememberPic(mttyd: Mttyd, src: String, full: Boolean = false): Pic {
    // The chat of the first show: while a chat slides out, the link follows the next one already.
    val key = androidx.compose.runtime.remember(src) { picKey(src, mttyd.wanted.value) }
    val pic = mttyd.images[key]
    androidx.compose.runtime.DisposableEffect(mttyd, key) { mttyd.showPic(key); onDispose { mttyd.hidePic(key) } }
    // Asks when the picture is not in memory; else marks it as used now, so the budget drops another one first.
    androidx.compose.runtime.LaunchedEffect(key, pic == null, full && (pic as? Pic.Ready)?.full == false) { if (full) mttyd.fullImage(key) else mttyd.image(key) }
    // The agent can name a picture before it is written: ask again a few times.
    androidx.compose.runtime.LaunchedEffect(key, pic is Pic.Failed) { if (pic is Pic.Failed) repeat(PIC_RETRIES) { kotlinx.coroutines.delay(PIC_RETRY_MS); mttyd.image(key) } }
    return pic ?: Pic.Loading
}

/** The box of the picture [src], at most [max] on each side, in the shape of its file: the same before and after the bitmap is there. Null: never loaded yet. */
@androidx.compose.runtime.Composable
internal fun picBox(mttyd: Mttyd, src: String, max: androidx.compose.ui.unit.Dp): androidx.compose.ui.Modifier? {
    val key = androidx.compose.runtime.remember(src) { picKey(src, mttyd.wanted.value) }
    val size = mttyd.picSize(key) ?: return null
    val width = with(androidx.compose.ui.platform.LocalDensity.current) { fitWidth(size.width, size.height, max.toPx()).toDp() }
    return androidx.compose.ui.Modifier.widthIn(max = width).aspectRatio(size.width.toFloat() / size.height)
}

/** The width of a [w] x [h] picture that fits in a square of [max] px. It never grows. */
internal fun fitWidth(w: Int, h: Int, max: Float): Float = w * minOf(1f, max / maxOf(w, h))
