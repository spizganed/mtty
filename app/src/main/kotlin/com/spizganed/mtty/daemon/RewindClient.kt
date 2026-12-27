package com.spizganed.mtty.daemon

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** The chat settings that mttyd keeps (`chat-prefs`). [stepLimit]: a turn pauses after this many steps, 0 never. [guard]: new chats change only their project. */
data class ChatPrefs(val checkpoints: Boolean, val stepLimit: Int, val guard: Boolean = false)

/** Files of one kind in a rewind: how many, and the first [names]. */
data class RewindPart(val count: Int, val names: List<String>)

/**
 * What the rewind of [session] to the checkpoint [id] does. [now] is null until mttyd looked; [error] says why it cannot. The files
 * that come [back], [change] and are [gone] after it.
 */
data class RewindLook(
    val session: String, val id: String, val now: String? = null, val back: RewindPart = NONE, val change: RewindPart = NONE, val gone: RewindPart = NONE,
    val error: String? = null,
) {
    val count get() = back.count + change.count + gone.count

    companion object { val NONE = RewindPart(0, emptyList()) }
}

/** The files of [session] went back ([undo]: the checkpoint of the files before it), or [error]. */
data class Rewound(val session: String, val undo: String?, val count: Int, val error: String?)

/** One file that a turn changed, from the files before and after it, so also by a script. [path] is in the project. [binary]: no lines to count. */
data class TurnFile(val path: String, val added: Int, val removed: Int, val binary: Boolean)

/** The text of a file [before] and [after] a turn, or [error]. */
data class TurnDiff(val before: String, val after: String, val error: String? = null)

/** The file checkpoints of the open chat, and the chat settings of mttyd. */
class RewindClient(private val mttyd: Mttyd) {
    /** The session of the marks, and the checkpoint before each of its messages: item id to checkpoint id. */
    val marks = MutableStateFlow<Pair<String, Map<String, String>>?>(null)
    /** The session, and the changed files of the turn after each of its messages, for the turns that mttyd compared. */
    val changes = MutableStateFlow<Pair<String, Map<String, List<TurnFile>>>?>(null)
    /** The answers of [askDiff], by checkpoint and path. */
    val diffs = MutableStateFlow<Map<Pair<String, String>, TurnDiff>>(emptyMap())
    /** The rewind that the user looks at. Null: none. */
    val look = MutableStateFlow<RewindLook?>(null)
    /** The answer to the last rewind. The chat that shows it sets it back to null. */
    val done = MutableStateFlow<Rewound?>(null)
    /** Null until mttyd answers. */
    val prefs = MutableStateFlow<ChatPrefs?>(null)

    fun ask(session: String, id: String) {
        look.value = RewindLook(session, id)
        if (!mttyd.send("rewind-look", "session" to session, "id" to id)) look.value = null
    }

    fun askDiff(session: String, id: String, path: String) { if (id to path !in diffs.value) mttyd.send("turn-diff", "session" to session, "id" to id, "path" to path) }

    fun rewind(l: RewindLook) { look.value = null; mttyd.send("rewind", "session" to l.session, "id" to l.id, "now" to l.now) }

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
                val c = m.optJSONObject("changes")
                changes.value = m.getString("session") to c?.keys()?.asSequence()?.associateWith { k ->
                    c.getJSONArray(k).let { a -> List(a.length()) { i -> a.getJSONObject(i).let { f -> TurnFile(f.getString("path"), f.optInt("added"), f.optInt("removed"), f.optBoolean("binary")) } } }
                }.orEmpty()
            }
            // The last ones are enough: a diff that was closed asks again.
            "turn-diff" -> diffs.value = (diffs.value.entries.toList().takeLast(DIFFS_KEPT).associate { it.toPair() }) +
                ((m.getString("id") to m.getString("path")) to TurnDiff(m.optString("before"), m.optString("after"), m.text("error")))
            // The answer to an older look, or to one that the user closed, changes nothing.
            "rewind-look" -> look.value = look.value?.let { l ->
                if (l.session != m.optString("session") || l.id != m.optString("id")) l
                else m.text("error")?.let { l.copy(error = it) } ?: l.copy(now = m.getString("now"), back = part(m, "back"), change = part(m, "change"), gone = part(m, "gone"))
            }
            "rewind", "rewound" -> done.value = Rewound(m.getString("session"), m.text("undo"), m.optInt("count"), m.text("error"))
            "chat-prefs" -> prefs.value = ChatPrefs(m.optBoolean("checkpoints", true), m.optInt("stepLimit"), m.optBoolean("guard"))
            else -> return false
        }
        return true
    }

    private companion object { const val DIFFS_KEPT = 12 }

    private fun part(m: JSONObject, key: String) = m.getJSONObject(key).let { o -> o.getJSONArray("names").let { a -> RewindPart(o.getInt("count"), List(a.length()) { a.getString(it) }) } }
}
