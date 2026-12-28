package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import org.json.JSONArray
import com.spizganed.mtty.daemon.SETTLED
import org.json.JSONObject

/**
 * One chat item of mttyd (docs/PROTOCOL-CHAT.md), decoded from its JSON. The decode is pure, so the WebSocket thread does it
 * and the main thread only merges ([ChatMerger]). The subagent marks of tools and results need the session caps: [ChatMerger]
 * sets them.
 */
internal sealed interface ChatEntry {
    /** [cids]: the messages that the agent joined into this one line. */
    data class User(val item: ChatItem.User, val cid: String?, val cids: List<String> = emptyList()) : ChatEntry
    data class Text(val id: String, val text: String, val ts: Long?, val pics: Map<String, String> = emptyMap()) : ChatEntry
    data class Think(val item: ChatItem.Thinking) : ChatEntry
    data class Notice(val item: ChatItem.Notice) : ChatEntry
    data class Failure(val item: ChatItem.Failure) : ChatEntry
    data class Image(val item: ChatItem.Image) : ChatEntry
    /** [item] has `subagent = false`; [marked] is the mark of mttyd. */
    data class Tool(val item: ChatItem.Tool, val marked: Boolean) : ChatEntry
    data class Result(
        val tool: String, val text: String, val running: Boolean, val subagent: Boolean, val error: Boolean,
        val images: List<String>, val harness: String?, val delegateId: String?, val ts: Long? = null,
    ) : ChatEntry
}

private fun JSONObject.ts() = optLong("ts").takeIf { it > 0 }

/** Decodes one item. Null for a kind this app does not know. A missing field throws, as the merge did before. */
internal fun chatEntry(o: JSONObject): ChatEntry? = when (o.getString("kind")) {
    "user" -> helperNote(o.getString("id"), o.getString("text"), o.ts())?.let { ChatEntry.Notice(it) } ?: ChatEntry.User(ChatItem.User(o.getString("id"), withoutVoiceNote(o.getString("text")), o.ts()), o.text("cid"), o.optJSONArray("cids")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty())
    "text" -> ChatEntry.Text(o.getString("id"), o.getString("text"), o.ts(), o.optJSONObject("pics")?.let { p -> p.keys().asSequence().associateWith { p.getString(it) } }.orEmpty())
    "thinking" -> ChatEntry.Think(ChatItem.Thinking(o.getString("id"), o.getString("text"), o.ts()))
    "notice" -> ChatEntry.Notice(ChatItem.Notice(
        o.getString("id"), o.getString("text"), o.ts(), o.optString("tool").ifEmpty { null },
        o.optBoolean("task"), o.optString("event").ifEmpty { null }, o.optString("status").ifEmpty { null },
    ))
    "error" -> ChatEntry.Failure(ChatItem.Failure(o.getString("id"), o.getString("text"), o.ts()))
    "image" -> ChatEntry.Image(ChatItem.Image(o.getString("id"), o.getString("src"), o.ts()))
    "tool" -> {
        val input = o.optJSONObject("input")
        val fields = input?.keys()?.asSequence()?.associateWith { input.get(it).let { v -> if (v is String) v else v.toString() } }
        ChatEntry.Tool(
            ChatItem.Tool(
                o.getString("id"), o.getString("name"), fields ?: emptyMap(), ts = o.ts(),
                harness = o.text("harness"), model = o.text("model"), effort = o.text("effort"), delegateId = o.text("delegateId"),
            ),
            o.optBoolean("subagent"),
        )
    }
    "result" -> {
        val pics = o.optJSONArray("images")
        ChatEntry.Result(
            o.getString("tool"), o.getString("text"), o.optBoolean("running"), o.optBoolean("subagent"), o.optBoolean("error"),
            if (pics == null) emptyList() else (0 until pics.length()).map { pics.getString(it) }, o.text("harness"), o.text("delegateId"), o.ts(),
        )
    }
    else -> null
}

/** Decodes the items of a chat message, in order. */
internal fun chatEntries(items: JSONArray): List<ChatEntry> = (0 until items.length()).mapNotNull { chatEntry(items.getJSONObject(it)) }

/**
 * Merges the items of one chat message into the chat in one mutable list, then [items] gives the result once.
 *
 * Each step finds its row by an index (kind and id to position, plus counts of ids, row keys and pending bubbles), so a
 * message of N items costs O(N) and not O(N²). A row goes in before the pending bubbles at the end, so an insert or a removal
 * moves only the rows after it, and only their index entries change.
 *
 * [keys]: the row key that an item took from a row shown before it ([Mttyd] keeps one map for each session).
 * [takenBack]: the text of a prompt that a Stop gave back to the chat box: its late transcript line is not shown. The merge
 * clears it when that line comes. [queuedOf]: the queued message that a bubble shows, or null. [marksSubagents]: mttyd marks
 * subagent calls itself.
 */
internal class ChatMerger(
    start: List<ChatItem>,
    private val keys: MutableMap<String, String> = HashMap(),
    var takenBack: String? = null,
    internal var marksSubagents: Boolean = false,
    private val queuedOf: (ChatItem) -> Queued? = { null },
) {
    private val list = ArrayList<ChatItem>(start.size + 16)
    /** Kind and id to the position of the row ([slot]). For a double: the first row, the last for a reply or thinking. */
    private val pos = HashMap<String, Int>()
    /** The number of rows for each kind and id, for each id (any kind) and for each row key. */
    private val slots = HashMap<String, Int>()
    private val ids = HashMap<String, Int>()
    private val rowKeys = HashMap<String, Int>()
    /** The number of rows that are bubbles of this app ([PENDING] ids). */
    private var pendingRows = 0

    init {
        for (item in start) { list.add(item); count(item, 1) }
        for (i in list.indices) {
            val s = slot(list[i])
            if (lastWins(list[i]) || s !in pos) pos[s] = i
        }
    }

    val items: List<ChatItem> get() = list.toList()

    fun merge(e: ChatEntry, reset: Boolean = false) {
        when (e) {
            is ChatEntry.User -> {
                user(e.item, e.cid, reset)
                if (e.cids.size > 1) for (i in list.indices.reversed()) list[i].let { if (it is ChatItem.User && it.id != e.item.id && (isPending(it) || isSettled(it)) && it.cid in e.cids) removeAt(i) }
            }
            is ChatEntry.Text -> text(e.id, e.text, e.ts, e.pics)
            is ChatEntry.Think -> think(e.item)
            // Claude Code writes the end of a task twice (in its queue and as a message): one line is enough.
            is ChatEntry.Notice -> if (e.item.id !in ids && items.takeLast(NOTICE_LOOKBACK).none { it is ChatItem.Notice && e.item.task && it.tool != null && it.tool == e.item.tool && it.text == e.item.text && it.event == e.item.event && e.item.status != null }) appendBeforePending(e.item)
            is ChatEntry.Failure -> {
                // The same error with new words ("Resets in 31m"): a second row with its id crashes the list.
                val at = find(ChatItem.Failure::class.java, e.item.id)
                if (at >= 0) set(at, e.item) else appendBeforePending(e.item)
            }
            is ChatEntry.Image -> image(e.item)
            is ChatEntry.Tool -> tool(e.item.copy(subagent = subagentCall(e.item.name, e.marked, marksSubagents)))
            is ChatEntry.Result -> {
                val at = find(ChatItem.Tool::class.java, e.tool)
                if (at >= 0) {
                    val old = list[at] as ChatItem.Tool
                    set(at, withSubagentResult(old, e.text, e.running, e.subagent, marksSubagents).copy(end = e.ts.takeIf { !e.running }, 
                        error = e.error, images = e.images, harness = e.harness ?: old.harness, delegateId = e.delegateId ?: old.delegateId,
                    ))
                }
            }
        }
    }

    /**
     * No turn runs. A bubble that the agent got before its last reply, and that has no line in the chat, goes to its place in time: at
     * the end it would hang under each new reply. Its line can still come: it takes the place ([user]).
     */
    fun settle() {
        while (true) {
            val i = pendingBubbles().firstOrNull { at ->
                val b = list[at] as ChatItem.User
                b.send == Send.Sent && queuedOf(b) == null && b.ts != null && list.any { it is ChatItem.Reply && (it.ts ?: 0) > b.ts }
            } ?: return
            val b = list[i] as ChatItem.User
            removeAt(i)
            add(list.indexOfFirst { !isPending(it) && (time(it) ?: 0) > b.ts!! }, b.copy(id = SETTLED + b.id.removePrefix(PENDING)))
        }
    }

    private fun time(x: ChatItem): Long? = when (x) {
        is ChatItem.User -> x.ts
        is ChatItem.Reply -> x.ts
        is ChatItem.Tool -> x.ts
        is ChatItem.Thinking -> x.ts
        is ChatItem.Image -> x.ts
        is ChatItem.Notice -> x.ts
        else -> null
    }

    private fun isSettled(x: ChatItem) = x is ChatItem.User && x.id.startsWith(SETTLED)

    private fun user(user: ChatItem.User, cid: String?, reset: Boolean) {
        // A prompt that a Stop gave back to the chat box is not a bubble when its late transcript line comes.
        val back = takenBack
        // A reset replays a whole chat: the same words there are a message of their own.
        if (!reset && back != null && user.text.trim() == back.trim()) { takenBack = null; return }
        // A line that is already in the chat (mttyd sent it again) replaces itself: no second bubble.
        val same = find(ChatItem.User::class.java, user.id)
        // Else it replaces the bubble shown at send time: the one with the same text, else the oldest that is not in the
        // queue. A failed bubble stays: the agent did not get it. A queued bubble stays too: the queue shows it again, and
        // the line that took its key made a second row with that key (a crash of the list).
        // mttyd names the cid of the message that made the line: that bubble, and no guess. An older mttyd names none.
        val settled = if (same >= 0) null else list.indexOfFirst { isSettled(it) && (it as ChatItem.User).let { b -> if (cid != null) b.cid == cid else words(b.text) == words(user.text) } }.takeIf { it >= 0 }
        val sent = if (same >= 0) null else settled ?: pendingBubbles().let { pending ->
            if (cid != null) pending.firstOrNull { (list[it] as ChatItem.User).cid == cid }
            else pending.firstOrNull { words((list[it] as ChatItem.User).text) == words(user.text) }
                ?: if (reset) null else pending.firstOrNull { queuedOf(list[it]) == null }
        }
        when {
            same >= 0 -> set(same, user.copy(key = list[same].key))
            // The line keeps the cid of the bubble it replaces: a queue message that comes after it still names that
            // cid, and showQueued must not add the message again. Its pictures came as image items before it.
            sent != null -> {
                val bubble = list[sent] as ChatItem.User
                keys[user.id] = bubble.key
                set(sent, user.copy(key = bubble.key, cid = bubble.cid))
            }
            // The old key only while no row has it: a queued bubble that came back holds it (two rows with one key crash the list).
            else -> appendBeforePending(user.copy(key = keys[user.id]?.takeIf { it !in rowKeys } ?: user.key))
        }
    }

    private fun text(id: String, text: String, ts: Long?, pics: Map<String, String>) {
        // The final reply takes the row key of the live bubble. Each live bubble has its own key.
        val liveIdx = find(ChatItem.Reply::class.java, "live")
        val staleLive = id == "live" && liveIdx >= 0 && (liveIdx + 1 until list.size).any {
            list[it].let { x -> (x is ChatItem.User && !x.id.startsWith(PENDING)) || x is ChatItem.Tool }
        }
        // O(1) fast path for streaming live-tail updates: same slot, id, and key, so indices do not change.
        if (id == "live" && liveIdx >= 0 && !staleLive) {
            val old = list[liveIdx] as ChatItem.Reply
            list[liveIdx] = ChatItem.Reply("live", text, ts, old.key, pics)
            return
        }
        val live = if (liveIdx >= 0 && !staleLive) list[liveIdx] as ChatItem.Reply else null
        val reply = ChatItem.Reply(id, text, ts, live?.key ?: if (id == "live") "live-${liveSeq++}" else keyOf(id), pics)
        if (live != null && id != "live") keys[id] = live.key
        // The final reply takes the place of the live bubble: a tool call that came after the live text stays below it.
        val same = find(ChatItem.Reply::class.java, id)
        when {
            same >= 0 && !staleLive -> set(same, reply)
            liveIdx >= 0 && !staleLive -> set(liveIdx, reply)
            else -> { if (staleLive) removeAll(ChatItem.Reply::class.java, "live"); appendBeforePending(reply) }
        }
        if (id != "live") { removeAll(ChatItem.Reply::class.java, "live"); removeAll(ChatItem.Thinking::class.java, "live-think") }
    }

    /**
     * Puts a thinking item into the chat. The final item takes the place and the row key of the live one ("live-think").
     * A fixed key stops a ghost row over the step pills and keeps the thinking above the tool calls that follow.
     */
    fun think(think: ChatItem.Thinking) {
        val liveIdx = find(ChatItem.Thinking::class.java, "live-think")
        val staleLive = liveIdx >= 0 && (liveIdx + 1 until list.size).any {
            list[it].let { x -> (x is ChatItem.User && !x.id.startsWith(PENDING)) || x is ChatItem.Tool || x is ChatItem.Reply }
        }
        // O(1) fast path for streaming live-think updates: same slot, id, and key, so indices do not change.
        if (think.id == "live-think" && liveIdx >= 0 && !staleLive) {
            list[liveIdx] = think.copy(key = list[liveIdx].key)
            return
        }
        val same = find(ChatItem.Thinking::class.java, think.id)
        when {
            // A new live part, or a part that streams on: the live row keeps its key unless it belongs to an older step/turn.
            think.id == "live-think" -> {
                if (liveIdx >= 0) removeAll(ChatItem.Thinking::class.java, "live-think")
                appendBeforePending(think.copy(key = "think-${liveSeq++}"))
            }
            // mttyd sent a final item again: it replaces itself, and the live row goes.
            same >= 0 -> { set(same, think.copy(key = list[same].key)); removeAll(ChatItem.Thinking::class.java, "live-think") }
            liveIdx >= 0 -> { val k = list[liveIdx].key; keys[think.id] = k; set(liveIdx, think.copy(key = k)) }
            // A reload of the chat gives the item again: it keeps the key that it took from the live row ([keys]).
            else -> appendBeforePending(think.copy(key = keyOf(think.id)))
        }
    }

    /**
     * Adds an image of a sent message. The transcript puts the images of a message before its line, and the chat folds them into
     * its bubble. The bubble of a message on its way sits at the end already, so the image goes in before it. A bubble with
     * pictures and no words gets no transcript line: its first image replaces it.
     */
    private fun image(image: ChatItem.Image) {
        if (find(ChatItem.Image::class.java, image.id) >= 0) return
        // The bubble that waits for a picture, not a text that was sent before it.
        val waiting = pendingBubbles()
        val at = waiting.firstOrNull { (list[it] as ChatItem.User).images.isNotEmpty() } ?: waiting.firstOrNull() ?: return add(list.size, image)
        val bubble = list[at] as ChatItem.User
        if (bubble.text.isBlank() && bubble.images.isNotEmpty()) set(at, image) else add(at, image)
    }

    /** A call that comes again (new input from an ACP agent, a plan update) replaces its card in place and keeps the result. */
    private fun tool(tool: ChatItem.Tool) {
        val same = find(ChatItem.Tool::class.java, tool.id)
        if (same < 0) return appendBeforePending(tool)
        val old = list[same] as ChatItem.Tool
        set(same, tool.copy(
            result = old.result, error = old.error, images = old.images, running = old.running,
            subagent = old.subagent || tool.subagent, ts = old.ts ?: tool.ts,
            harness = tool.harness ?: old.harness, model = tool.model ?: old.model,
            effort = tool.effort ?: old.effort, delegateId = tool.delegateId ?: old.delegateId,
        ))
    }

    /** The row key of an item that comes again: the key that it took from a live row before, while no row has that key; else its id. */
    private fun keyOf(id: String): String = keys[id]?.takeIf { it !in rowKeys } ?: id

    /**
     * Inserts [item] after the last non-pending row, so queued and not-yet-confirmed user bubbles stay at the end
     * of the chat while a running turn adds thinking, tool calls, replies or reset items.
     */
    private fun appendBeforePending(item: ChatItem) {
        var at = list.size
        while (at > 0 && isPending(list[at - 1])) at--
        add(at, item)
    }

    /** The positions of the bubbles on their way that did not fail, in order. They sit at the end, so the scan stops early. */
    private fun pendingBubbles(): List<Int> {
        if (pendingRows == 0) return emptyList()
        val out = ArrayList<Int>()
        var seen = 0
        var i = list.size - 1
        while (i >= 0 && seen < pendingRows) {
            val x = list[i]
            if (isPending(x)) { seen++; if ((x as ChatItem.User).send != Send.Failed) out.add(i) }
            i--
        }
        out.reverse()
        return out
    }

    // The index.

    private fun isPending(x: ChatItem) = x is ChatItem.User && x.id.startsWith(PENDING)
    private fun lastWins(x: ChatItem) = x is ChatItem.Reply || x is ChatItem.Thinking
    private fun slot(x: ChatItem) = slot(x.javaClass, x.id)
    private fun slot(kind: Class<*>, id: String) = "${kind.simpleName}\u0000$id"

    private fun inc(m: HashMap<String, Int>, k: String, by: Int) {
        val n = (m[k] ?: 0) + by
        if (n <= 0) m.remove(k) else m[k] = n
    }

    private fun count(x: ChatItem, by: Int) {
        inc(slots, slot(x), by); inc(ids, x.id, by); inc(rowKeys, x.key, by)
        if (isPending(x)) pendingRows += by
    }

    /** The position of the row of [kind] with [id], or -1. */
    private fun find(kind: Class<out ChatItem>, id: String): Int = pos[slot(kind, id)] ?: -1

    /** Sets the index entry of the row at [i], keeping the first (or the last) of doubles. */
    private fun indexAt(i: Int) {
        val x = list[i]
        val s = slot(x)
        val cur = pos[s]
        if (cur == null || cur == i || cur >= list.size || slot(list[cur]) != s) { pos[s] = i; return }
        if (lastWins(x) == (i > cur)) pos[s] = i
    }

    /** The row left position [i]: its entry goes, or moves to a double. */
    private fun unindex(x: ChatItem, i: Int) {
        val s = slot(x)
        if (pos[s] != i) return
        pos.remove(s)
        if (s !in slots) return
        val range = if (lastWins(x)) list.indices.reversed() else list.indices
        for (j in range) if (j != i && slot(list[j]) == s) { pos[s] = j; return }
    }

    private fun add(at: Int, item: ChatItem) {
        list.add(at, item)
        count(item, 1)
        reindexFrom(at)
    }

    private fun set(i: Int, item: ChatItem) {
        val old = list[i]
        count(old, -1)
        list[i] = item
        count(item, 1)
        // The same kind and id at the same place: the entry stays.
        if (slot(old) == slot(item)) return
        unindex(old, i)
        indexAt(i)
    }

    private fun removeAt(i: Int) {
        val old = list.removeAt(i)
        count(old, -1)
        if (pos[slot(old)] == i) pos.remove(slot(old))
        reindexFrom(i)
        // A double of the removed row takes its entry.
        val s = slot(old)
        if (s !in pos && s in slots) {
            val range = if (lastWins(old)) list.indices.reversed() else list.indices
            for (j in range) if (slot(list[j]) == s) { pos[s] = j; break }
        }
    }

    private fun removeAll(kind: Class<out ChatItem>, id: String) {
        while (true) { val i = find(kind, id); if (i < 0) return; removeAt(i) }
    }

    /** The rows from [from] on moved: their entries point to the new positions. */
    private fun reindexFrom(from: Int) {
        var fixed: HashSet<String>? = null
        for (k in from until list.size) {
            val x = list[k]
            val s = slot(x)
            val cur = pos[s]
            when {
                lastWins(x) -> pos[s] = k
                // The first of doubles: a row before [from] keeps it; else the first row of this pass.
                cur != null && cur < from && slot(list[cur]) == s -> {}
                fixed?.contains(s) == true -> {}
                else -> { pos[s] = k; (fixed ?: HashSet<String>().also { fixed = it }).add(s) }
            }
        }
    }
}

/** The rows in which the second copy of a notice comes. */
private const val NOTICE_LOOKBACK = 6

/** How a message of voice mode starts: a note to the agent on one line, which the chat does not show ([com.spizganed.mtty.platform.VoiceMode]). */
internal const val VOICE_NOTE = "[Voice mode: "
/** The later messages: spoken, and the first typed one after a spoken one. */
internal const val VOICE_ON = "[voice mode-on]\n"
internal const val VOICE_OFF = "[voice mode-off]\n"
internal fun withoutVoiceNote(text: String) = if (text.startsWith(VOICE_NOTE)) text.substringAfter("]\n", text) else text.removePrefix(VOICE_ON).removePrefix(VOICE_OFF)

/** "[mtty-delegate del-1 opencode 'Say hi'] finished: ok after 4s", under a line that says that mttyd wrote it (mttyd, `format_bg_completion_note`). */
private val HELPER_NOTE = Regex("""^\[Automated event from mtty-delegate[^\n]*\n\[mtty-delegate (\S+) (\S+) '(.*?)'] (finished|waiting)(?:: (\w+))?(?: after (\S+(?: \S+)?))?""")

/** The note of mttyd that a helper ended or waits: a quiet line, not a message of the user. Null: any other text. */
internal fun helperNote(id: String, text: String, ts: Long?): ChatItem.Notice? {
    val m = HELPER_NOTE.find(text) ?: return null
    val (run, agent, role, event, state, time) = m.destructured
    val who = "${harnessLabel(agent)} subagent" + if (role.isBlank()) "" else " “$role”"
    val words = when {
        event == "waiting" -> "$who needs permission"
        state == "ok" -> "$who finished" + if (time.isBlank()) "" else " in $time"
        state == "stopped" -> "$who stopped"
        else -> "$who failed"
    }
    return ChatItem.Notice(id, words, ts, task = true, status = if (event == "waiting") null else if (state == "ok") "completed" else if (state == "stopped") "stopped" else "failed",
        helper = ChatItem.HelperNote(agent, role, run, event == "waiting", time.takeIf { event != "waiting" && it.isNotBlank() }))
}
