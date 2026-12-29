package com.spizganed.mtty.daemon

import com.spizganed.mtty.ui.kit.agentLabel
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** The chat settings that mttyd keeps (`chat-prefs`). [stepLimit]: a turn pauses after this many steps, 0 never. [guard]: new chats change only their project. */
data class ChatPrefs(val checkpoints: Boolean, val stepLimit: Int, val guard: Boolean = false)

/** What goes back in a rewind. */
enum class RewindWhat { Files, Chat, Both }

/** Files of one kind in a rewind: how many, and the first [names]. */
data class RewindPart(val count: Int, val names: List<String>)

/**
 * What the rewind of [session] to before the message [item] does. [id]: its checkpoint, "" for none. [now] is null until mttyd looked; [error] says why it cannot. The files
 * that come [back], [change] and are [gone] after it. [what]: the choice of the user, one flow for all states of this look.
 */
data class RewindLook(
    val session: String, val id: String, val now: String? = null, val back: RewindPart = NONE, val change: RewindPart = NONE, val gone: RewindPart = NONE,
    val error: String? = null, val what: MutableStateFlow<RewindWhat> = MutableStateFlow(RewindWhat.Files),
    val item: String = "",
) {
    val count get() = back.count + change.count + gone.count

    companion object { val NONE = RewindPart(0, emptyList()) }
}

/** The files of [session] went back ([undo]: the checkpoint of the files before it), or [error]. */
data class Rewound(val session: String, val undo: String?, val count: Int, val error: String?)

/** One file that a turn or a command changed, from the files before and after it, so also by a script. [path] is in the project. [binary]: no lines to count. */
data class TurnFile(val path: String, val added: Int, val removed: Int, val binary: Boolean)

/** The text of a file [before] and [after] a turn or a command, or [error]. */
data class TurnDiff(val before: String, val after: String, val error: String? = null)

/** One change of a file in a turn, with some lines around it. [state]: "in" the file, "out" (undone), or "changed" by somebody since. */
data class TurnHunk(val before: String, val after: String, val state: String)

/** The changes of a file in a turn. [error]: why the last wish did not work. */
data class TurnHunks(val list: List<TurnHunk>, val error: String? = null)

/** The file checkpoints of the open chat, and the chat settings of mttyd. */
class RewindClient(private val mttyd: Mttyd) {
    /** The session of the marks, and the checkpoint before each of its messages: item id to checkpoint id. */
    val marks = MutableStateFlow<Pair<String, Map<String, String>>?>(null)
    /** The session, and the changed files of the turn after each of its messages, for the turns that mttyd compared. */
    val changes = MutableStateFlow<Pair<String, Map<String, List<TurnFile>>>?>(null)
    /** The session, and the files that each of its commands changed, by the id of the step. */
    val steps = MutableStateFlow<Pair<String, Map<String, List<TurnFile>>>?>(null)
    /** The answers of [askDiff], by session, checkpoint (or "step:" and the id of a step) and path. */
    val diffs = MutableStateFlow<Map<Triple<String, String, String>, TurnDiff>>(emptyMap())
    /** The answers of [askHunks] and [setHunks], by checkpoint and path. */
    val hunks = MutableStateFlow<Map<Pair<String, String>, TurnHunks>>(emptyMap())
    /** The changes that the user keeps: checkpoint, path and place in [hunks]. */
    val kept = MutableStateFlow<Set<Triple<String, String, Int>>>(emptySet())
    /** The rewind that the user looks at. Null: none. */
    val look = MutableStateFlow<RewindLook?>(null)
    /** The answer to the last rewind. The chat that shows it sets it back to null. */
    val done = MutableStateFlow<Rewound?>(null)
    /** Null until mttyd answers. */
    val prefs = MutableStateFlow<ChatPrefs?>(null)

    /** Asks about a rewind to before the message [item]. With no checkpoint of the files only the chat can go back. */
    fun ask(session: String, item: String) {
        val id = marks.value?.takeIf { it.first == session }?.second?.get(item)
        look.value = RewindLook(session, id.orEmpty(), item = item, what = MutableStateFlow(if (id == null) RewindWhat.Chat else RewindWhat.Files))
        if (id != null && !mttyd.send("rewind-look", "session" to session, "id" to id)) look.value = null
    }

    fun askDiff(session: String, id: String, path: String) { if (Triple(session, id, path) !in diffs.value) mttyd.send("turn-diff", "session" to session, "id" to id, "path" to path) }

    fun askHunks(session: String, id: String, path: String) { mttyd.send("turn-hunks", "session" to session, "id" to id, "path" to path) }

    /** Takes the changes [ns] of a file back, or puts them in again: one write of the file. */
    fun setHunks(session: String, id: String, path: String, ns: List<Int>, undo: Boolean) {
        kept.value -= ns.map { Triple(id, path, it) }.toSet()
        mttyd.send("turn-hunk", "session" to session, "id" to id, "path" to path, "ns" to JSONArray(ns), "undo" to undo)
    }

    fun rewind(l: RewindLook) {
        look.value = null
        if (l.what.value == RewindWhat.Files) mttyd.send("rewind", "session" to l.session, "id" to l.id, "now" to l.now)
        else rewindChat(l, files = l.what.value == RewindWhat.Both)
    }

    /** The words of the message that a chat goes back to, by session: they go into the message box when it did. */
    private val words = mutableMapOf<String, String>()

    /** An agent that cannot go back itself gets the messages before that one as words ([handoffPrompt]). */
    private fun rewindChat(l: RewindLook, files: Boolean) {
        val items = mttyd.chat.value.takeIf { mttyd.wanted.value == l.session }.orEmpty()
        val at = items.indexOfFirst { it.id == l.item }
        val agent = mttyd.sessions.value.firstOrNull { it.name == l.session }?.window
        if (at < 0 || agent == null) { done.value = Rewound(l.session, null, 0, "This message is not in the chat any more."); return }
        words[l.session] = (items[at] as? ChatItem.User)?.text.orEmpty()
        mttyd.send(
            "rewind-chat", "session" to l.session, "item" to l.item, "text" to handoffPrompt(agentLabel(agent), items.take(at)),
            *(if (files) arrayOf("id" to l.id, "now" to l.now) else emptyArray()),
        )
    }

    fun undo(session: String, id: String) { mttyd.send("rewind", "session" to session, "id" to id) }

    fun askPrefs() { mttyd.send("chat-prefs") }
    fun setCheckpoints(on: Boolean) { mttyd.send("chat-prefs", "checkpoints" to on) }
    fun setGuard(on: Boolean) { mttyd.send("chat-prefs", "guard" to on) }
    fun setStepLimit(n: Int) { mttyd.send("chat-prefs", "stepLimit" to n) }

    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "checkpoints" -> {
                val o = m.getJSONObject("items")
                marks.value = m.getString("session") to o.keys().asSequence().associateWith { o.getString(it) }
                changes.value = m.getString("session") to files(m.optJSONObject("changes"))
                steps.value = m.getString("session") to files(m.optJSONObject("steps"))
            }
            // The last ones are enough: a diff that was closed asks again.
            "turn-diff" -> diffs.value = (diffs.value.entries.toList().takeLast(DIFFS_KEPT).associate { it.toPair() }) +
                (Triple(m.getString("session"), m.getString("id"), m.getString("path")) to TurnDiff(m.optString("before"), m.optString("after"), m.text("error")))
            "turn-hunks" -> {
                val key = m.getString("id") to m.getString("path")
                val list = m.optJSONArray("hunks")?.let { a -> List(a.length()) { i -> a.getJSONObject(i).let { TurnHunk(it.getString("before"), it.getString("after"), it.getString("state")) } } }
                hunks.value = hunks.value.entries.filter { it.key != key }.takeLast(DIFFS_KEPT).associate { it.toPair() } + (key to TurnHunks(list ?: hunks.value[key]?.list.orEmpty(), m.text("error")))
            }
            // The answer to an older look, or to one that the user closed, changes nothing.
            "rewind-look" -> look.value = look.value?.let { l ->
                if (l.session != m.optString("session") || l.id != m.optString("id")) l
                else m.text("error")?.let { l.copy(error = it) } ?: l.copy(now = m.getString("now"), back = part(m, "back"), change = part(m, "change"), gone = part(m, "gone"))
            }
            "rewind", "rewound" -> done.value = Rewound(m.getString("session"), m.text("undo"), m.optInt("count"), m.text("error"))
            "rewound-chat" -> {
                val session = m.getString("session")
                val text = words.remove(session)
                val error = m.text("error")
                if (error == null && !text.isNullOrBlank() && mttyd.wanted.value == session) mttyd.backToBox.tryEmit(Queued("", text))
                if (error != null || m.optInt("count") > 0) done.value = Rewound(session, m.text("undo"), m.optInt("count"), error)
            }
            "chat-prefs" -> prefs.value = ChatPrefs(m.optBoolean("checkpoints", true), m.optInt("stepLimit"), m.optBoolean("guard"))
            else -> return false
        }
        return true
    }

    private companion object { const val DIFFS_KEPT = 12 }

    private fun files(o: JSONObject?): Map<String, List<TurnFile>> = o?.keys()?.asSequence()?.associateWith { k ->
        o.getJSONArray(k).let { a -> List(a.length()) { i -> a.getJSONObject(i).let { f -> TurnFile(f.getString("path"), f.optInt("added"), f.optInt("removed"), f.optBoolean("binary")) } } }
    }.orEmpty()

    private fun part(m: JSONObject, key: String) = m.getJSONObject(key).let { o -> o.getJSONArray("names").let { a -> RewindPart(o.getInt("count"), List(a.length()) { a.getString(it) }) } }
}
