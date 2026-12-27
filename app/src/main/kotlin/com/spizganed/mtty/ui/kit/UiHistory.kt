package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.rounded.Add
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/** The earlier chats that the chat list shows for one search: [matches] by title, folder and agent, [inText] by message text. */
internal class HistorySearch(val matches: List<HistoryEntry>, val inText: List<SearchHit>, val more: Boolean) {
    private var cachedPins: Set<String>? = null
    private var cachedRows: List<HistoryEntry> = emptyList()

    /** The matches without the [pinned] chats, newest first (running elsewhere first). Sorted once for each search result and pin set, not for each recomposition. */
    fun byTime(pinned: Set<String>): List<HistoryEntry> {
        if (cachedPins != pinned) { cachedPins = pinned; cachedRows = matches.filter { it.id !in pinned }.sortedWith(compareByDescending<HistoryEntry> { it.external }.thenByDescending { it.modified }) }
        return cachedRows
    }

}

/** The agents that a search can name ([chatQuery]). */
private val QUERY_AGENTS = listOf("claude", "opencode", "pi", "pimono", "codex", "hermes", "antigravity", "cursor", "grok", "deepseek", "shell")

/** A search of the chat list: [agent] is the start of an agent name ("codex: login" gives "codex"), [text] the rest. */
internal data class ChatQuery(val agent: String?, val text: String) {
    /** True when [harness] is the agent of the search, or the search names none. */
    fun agentOk(harness: String) = agent == null || agentLabel(harness).startsWith(agent, ignoreCase = true) || harness.startsWith(agent, ignoreCase = true)
}

/** Reads "agent: text" when the part before the colon starts an agent name; else the whole search is text. */
internal fun chatQuery(q: String): ChatQuery {
    val t = q.trim()
    val m = Regex("^([A-Za-z][A-Za-z ]{0,20}):\\s*(.*)$").find(t) ?: return ChatQuery(null, t)
    val name = m.groupValues[1].trim()
    val known = QUERY_AGENTS.any { agentLabel(it).startsWith(name, ignoreCase = true) || it.startsWith(name, ignoreCase = true) }
    return if (known) ChatQuery(name, m.groupValues[2].trim()) else ChatQuery(null, t)
}

/**
 * The search of the earlier chats for [query]. A chat in [open] (the ids of the open sessions) stays out: it shows in the open
 * chats. 2 or more letters of text also ask mttyd for chats whose messages hold the text. A named agent keeps only its chats.
 */
@Composable
internal fun rememberHistorySearch(mttyd: Mttyd, list: List<HistoryEntry>?, query: ChatQuery, open: Set<String>): HistorySearch {
    val search by mttyd.search.collectAsState()
    val q = query.text
    LaunchedEffect(q) { if (q.length >= 2) { kotlinx.coroutines.delay(Motion.SEARCH_DEBOUNCE_MS); mttyd.send("history-search", "q" to q) } }
    val matches = remember(list, query, open) {
        list.orEmpty().filter { it.id !in open && query.agentOk(it.harness) && (q.isEmpty() || listOf(it.title, it.cwd, it.harness, agentLabel(it.harness)).any { f -> f.contains(q, ignoreCase = true) }) }
    }
    val inText = remember(search, query, matches, open) {
        search?.takeIf { it.q == q && q.length >= 2 }?.hits.orEmpty()
            .filter { h -> h.entry.id !in open && query.agentOk(h.entry.harness) && matches.none { it.id == h.entry.id && it.harness == h.entry.harness } }
    }
    val more = search?.more == true
    return remember(matches, inText, more) { HistorySearch(matches, inText, more) }
}

/** Ours: the earlier chats the chat list shows before "Show More", and how many more each tap adds. */
internal const val HISTORY_PAGE = 40
/** The folder of an earlier chat as a chip and a detail line show it: the last part of its path. */
internal fun historyFolder(cwd: String) = cwd.substringAfterLast('/').ifEmpty { "root" }

/**
 * The section of an earlier chat by the day it ran, as chat apps group them: Today, Yesterday, Previous 7 Days, Previous 30 Days,
 * then one section for each month ("October 2026").
 */
internal fun historySection(at: Long, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
    val day = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val days = java.time.temporal.ChronoUnit.DAYS.between(day, today)
    return when {
        days <= 0 -> "Today"
        days == 1L -> "Yesterday"
        days < 7 -> "Previous 7 Days"
        days < 30 -> "Previous 30 Days"
        else -> day.format(java.time.format.DateTimeFormatter.ofPattern("LLLL yyyy", java.util.Locale.ENGLISH))
    }
}

/** The time at the end of an earlier chat row: the hour today and yesterday (the section names the day), the weekday in the last week, else the date. */
internal fun historyTime(at: Long, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
    val t = java.time.Instant.ofEpochMilli(at).atZone(zone)
    val days = java.time.temporal.ChronoUnit.DAYS.between(t.toLocalDate(), java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
    val pattern = when { days <= 1 -> "HH:mm"; days < 7 -> "EEE"; t.year == java.time.Instant.ofEpochMilli(now).atZone(zone).year -> "d MMM"; else -> "d MMM yyyy" }
    return t.format(java.time.format.DateTimeFormatter.ofPattern(pattern, java.util.Locale.ENGLISH))
}

/**
 * The earlier chats, newest first in one flat list (the user asked: no project sections). The chats that run outside mtty come first.
 * With no search: the [EARLIER] newest, then one row that shows all ([all], [onAll]).
 * With a search: by time, in a section for each day range ([historySection]); it shows [limit] chats and a "Show More" row. Then the
 * chats whose messages hold the text. A tap wakes a chat (it opens when its session shows up).
 * [openHits]: an open chat matches the search, so "No chat matches" does not show.
 */
internal fun LazyListScope.historyItems(
    s: HistorySearch, list: List<HistoryEntry>?, q: String, limit: Int, p: UiTokens.Palette,
    onMore: () -> Unit, onResume: (HistoryEntry) -> Unit, onHold: (HistoryEntry) -> Unit, pinned: Set<String> = emptySet(),
    openHits: Boolean = false, all: Boolean = false, onAll: () -> Unit = {},
) {
    if (list == null) item(key = "h-loading") { UiSkeletonRows() }
    else if (s.matches.isEmpty() && s.inText.isEmpty() && q.isNotEmpty() && !openHits) item(key = "h-none") { UiNote(if (q.length >= 2) "No chat matches \"$q\"." else "No chat matches.") }
    val now = System.currentTimeMillis()
    if (q.isEmpty()) {
        val (running, earlier) = s.byTime(pinned).partition { it.external }
        if (running.isNotEmpty()) item(key = "s-running") { HistoryHeader(p, "Running outside mtty") }
        itemsIndexed(running, key = { _, e -> "${e.harness}:${e.id}" }) { _, e -> HistoryRow(e, "Running", p, onResume, onHold) }
        if (earlier.isNotEmpty()) item(key = "s-history") { ChatsHeader("Earlier", quiet = true, modifier = uiItem()) }
        itemsIndexed(if (all) earlier else earlier.take(EARLIER), key = { _, e -> "${e.harness}:${e.id}" }) { _, e -> HistoryRow(e, groupTime(e.modified, now), p, onResume, onHold) }
        if (earlier.size > EARLIER) item(key = "h-all") { MoreRow(if (all) "Show less" else "Show all ${earlier.size}", all, uiItem(), onAll) }
        return
    }
    // A pinned chat shows in Pinned on top, not here.
    val rows = s.byTime(pinned)
    val shown = rows.take(limit)
    val sections = shown.groupBy { if (it.external) "Running outside mtty" else historySection(it.modified, now) }
    sections.forEach { (title, rowsOf) ->
        item(key = "s-$title") { HistoryHeader(p, title) }
        itemsIndexed(rowsOf, key = { _, e -> "${e.harness}:${e.id}" }) { _, e ->
            HistoryRow(e, historyTime(e.modified, now), p, onResume, onHold)
        }
    }
    if (rows.size > shown.size) item(key = "h-more") {
        Box(uiItem().padding(top = UiTokens.gap)) {
            UiGroup { row { UiActionRow("Show ${minOf(HISTORY_PAGE, rows.size - shown.size)} More", icon = androidx.compose.material.icons.Icons.Rounded.ExpandMore) { onMore() } } }
        }
    }
    // The chats whose messages hold the text: the quote of the first hit is the detail line.
    if (s.inText.isNotEmpty()) item(key = "in-text") { HistoryHeader(p, "In Messages") }
    itemsIndexed(s.inText, key = { _, h -> "text:${h.entry.harness}:${h.entry.id}" }) { _, h ->
        PastChatRow(
            h.entry.harness, h.entry.title, if (h.count > 1) "${h.count} hits" else historyTime(h.entry.modified, now), detail = h.snippet.ifBlank { historyFolder(h.entry.cwd) },
            onLongClick = { onHold(h.entry) },
        ) { onResume(h.entry) }
    }
    if (s.more && s.inText.isNotEmpty()) item(key = "in-text-more") {
        Text("Only the newest chats were searched. Type more to narrow it.", Modifier.padding(start = UiTokens.margin, top = 8.dp), style = UiTokens.footnote, color = p.secondary)
    }
}

/** Ours: the earlier chats before "Show all". */
internal const val EARLIER = 15

/** The row that shows or hides the rest of a section: as quiet as the chats over it, with a small arrow in the place of their mark. */
@Composable
private fun MoreRow(text: String, open: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = uiPaletteOf()
    val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, UiMotion.settle(), label = "moreArrow")
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(UiTokens.fieldRadius)).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .heightIn(min = UiTokens.rowHeight).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Rounded.ExpandMore, null, Modifier.size(16.dp).graphicsLayer { rotationZ = turn }, tint = p.secondary)
        Text(text, style = UiTokens.subhead, color = p.secondary)
    }
}

/** The time of a row in a list with no day headers: the hour today, "Yesterday", then as [historyTime]. */
internal fun groupTime(at: Long, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
    val days = java.time.temporal.ChronoUnit.DAYS.between(java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate(), java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
    return if (days == 1L) "Yesterday" else historyTime(at, now, zone)
}

/** [at] is on the day of [now]. */
internal fun isToday(at: Long, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()) =
    java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate() == java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()

/** One earlier chat, with its folder and its time. */
@Composable
private fun androidx.compose.foundation.lazy.LazyItemScope.HistoryRow(
    e: HistoryEntry, time: String, p: UiTokens.Palette, onResume: (HistoryEntry) -> Unit, onHold: (HistoryEntry) -> Unit,
) {
    // A run that never ran a turn says so in red; a tap opens it read only (T-29).
    PastChatRow(
        e.harness, e.title, if (e.failed != null) "${historyFolder(e.cwd)} · Failed" else historyFolder(e.cwd), uiItem(),
        noteColor = if (e.failed != null) MaterialTheme.colorScheme.error else null, onLongClick = { onHold(e) },
        time = time.takeIf { e.failed == null }, fresh = !e.external && isToday(e.modified, System.currentTimeMillis()),
    ) { onResume(e) }
}

/** The header of one group of earlier chats. */
@Composable
private fun HistoryHeader(p: UiTokens.Palette, text: String) =
    Text(text, Modifier.padding(start = UiTokens.margin, top = UiTokens.margin, bottom = 8.dp), style = UiTokens.footnote, color = p.secondary)
