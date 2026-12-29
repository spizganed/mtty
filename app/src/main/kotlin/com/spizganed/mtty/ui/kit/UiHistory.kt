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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer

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

private val AGENT_QUERY = Regex("^([A-Za-z][A-Za-z ]{0,20}):\\s*(.*)$")

/** Reads "agent: text" when the part before the colon starts an agent name; else the whole search is text. */
internal fun chatQuery(q: String): ChatQuery {
    val t = q.trim()
    val m = AGENT_QUERY.find(t) ?: return ChatQuery(null, t)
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

/** The time at the end of an earlier chat row: the hour today and yesterday, the weekday in the last week, else the date. */
internal fun historyTime(at: Long, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
    val t = java.time.Instant.ofEpochMilli(at).atZone(zone)
    val days = java.time.temporal.ChronoUnit.DAYS.between(t.toLocalDate(), java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
    val pattern = when { days <= 1 -> "HH:mm"; days < 7 -> "EEE"; t.year == java.time.Instant.ofEpochMilli(now).atZone(zone).year -> "d MMM"; else -> "d MMM yyyy" }
    return t.format(java.time.format.DateTimeFormatter.ofPattern(pattern, java.util.Locale.ENGLISH))
}

/** Ours: the earlier chats before "Show all". */
internal const val EARLIER = 15

/** The row that shows or hides more chats: as quiet as the chats over it, with a small arrow in the place of their mark. */
@Composable
internal fun MoreRow(text: String, open: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = uiPaletteOf()
    val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, UiMotion.settle(), label = "moreArrow")
    Row(
        modifier.fillMaxWidth().clip(Corners.small).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .heightIn(min = UiTokens.hit).padding(horizontal = UiTokens.menuRowPad),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.md),
    ) {
        Box(Modifier.size(UiTokens.menuMarkSlot), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.ExpandMore, null, Modifier.size(UiTokens.pillIcon).graphicsLayer { rotationZ = turn }, tint = p.secondary) }
        Text(text, style = UiTokens.footnote, color = p.secondary)
    }
}

internal fun sameDay(a: Long, b: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()) =
    java.time.Instant.ofEpochMilli(a).atZone(zone).toLocalDate() == java.time.Instant.ofEpochMilli(b).atZone(zone).toLocalDate()

/** The time of a row in a list with no day headers: the hour today, "Yesterday", then as [historyTime]. */
internal fun groupTime(at: Long, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
    val days = java.time.temporal.ChronoUnit.DAYS.between(java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate(), java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
    return if (days == 1L) "Yesterday" else historyTime(at, now, zone)
}
