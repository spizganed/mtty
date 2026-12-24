package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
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
    private var cachedGroups: HistoryGroups? = null

    /** The matches without the [pinned] chats, newest first (running elsewhere first). Sorted once for each search result and pin set, not for each recomposition. */
    fun byTime(pinned: Set<String>): List<HistoryEntry> {
        if (cachedPins != pinned) { cachedPins = pinned; cachedRows = matches.filter { it.id !in pinned }.sortedWith(compareByDescending<HistoryEntry> { it.external }.thenByDescending { it.modified }); cachedGroups = null }
        return cachedRows
    }

    /** The project sections for [pinned], built once for each search result and pin set. */
    fun groups(pinned: Set<String>): HistoryGroups {
        val rows = byTime(pinned)
        return cachedGroups ?: run {
            val earlier = rows.filter { !it.external }
            val first = chatGroups(earlier, emptyList(), phoneLast = false).take(GROUP_PREVIEW)
            HistoryGroups(rows.filter { it.external }, earlier, earlier.groupBy { chatGroup(it.project) }, first, first + chatGroups(earlier, emptyList()).filter { it !in first })
                .also { cachedGroups = it }
        }
    }
}

/** The project sections of the chat list: [first] show at once, [all] after "More Projects". [byGroup] keeps each list newest first. */
internal class HistoryGroups(val running: List<HistoryEntry>, val earlier: List<HistoryEntry>, val byGroup: Map<String, List<HistoryEntry>>, val first: List<String>, val all: List<String>)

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
/** The group of the chats whose folder is no project (home, /tmp, a folder that is gone): "Linux System". */
internal const val PHONE_GROUP = ""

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

/** The group of a chat for the project tabs of the chat list: its project, or [PHONE_GROUP]. */
internal fun chatGroup(project: String?) = project ?: PHONE_GROUP

/** The label of a project tab. */
internal fun groupLabel(group: String) = if (group == PHONE_GROUP) "Linux System" else group

/**
 * The project sections of the chat list: the project with the newest chat first (an open chat counts as now), "Linux System"
 * last ([phoneLast]) or in its place by its newest chat.
 * [open]: the projects of the open chats.
 */
internal fun chatGroups(list: List<HistoryEntry>, open: List<String?>, phoneLast: Boolean = true): List<String> {
    val newest = HashMap<String, Long>()
    list.filter { !it.external }.forEach { e -> val g = chatGroup(e.project); newest[g] = maxOf(newest[g] ?: 0L, e.modified) }
    open.forEach { newest[chatGroup(it)] = Long.MAX_VALUE }
    if (!phoneLast) return newest.keys.sortedByDescending { newest[it] }
    val projects = newest.keys.filter { it != PHONE_GROUP }.sortedByDescending { newest[it] }
    return if (PHONE_GROUP in newest) projects + PHONE_GROUP else projects
}

/**
 * The folder part of a row detail: the last part of [cwd]. In the tab of its own project ([group]) a chat in the project
 * folder itself leaves it out; a chat in a folder under the project shows that folder.
 */
internal fun folderDetail(cwd: String, project: String?, group: String?): String? {
    val f = historyFolder(cwd)
    return if (group != null && group != PHONE_GROUP && f == project) null else f
}

/**
 * The earlier chats in the Chats list. The chats that run outside mtty come first ("Running outside mtty").
 * With no search: one section for each project ([chatGroups]: newest first, "Linux System" last), with its [GROUP_CHATS] newest
 * chats and a row that shows all of them in place ([expanded], [onExpand]). Only the [GROUP_PREVIEW] newest projects show;
 * a last row shows the others.
 * With a search: one list by time, in a section for each day range ([historySection]); it shows [limit] chats and a
 * "Show More" row. Then the chats whose messages hold the text. A tap resumes a chat (it opens when its session shows up).
 * [onNew]: the action of the + at a project header (a new chat in it), or null for no +.
 * [openHits]: an open chat on the page matches the search, so "No chat matches" does not show.
 */
internal fun LazyListScope.historyItems(
    s: HistorySearch, list: List<HistoryEntry>?, q: String, limit: Int, p: UiTokens.Palette,
    onMore: () -> Unit, onResume: (HistoryEntry) -> Unit, onHold: (HistoryEntry) -> Unit, pinned: Set<String> = emptySet(),
    openHits: Boolean = false, expanded: Set<String> = emptySet(), onExpand: (String) -> Unit = {}, onNew: (String) -> (() -> Unit)? = { null },
) {
    if (list == null) item(key = "h-loading") { UiSkeletonRows() }
    else if (s.matches.isEmpty() && s.inText.isEmpty() && q.isNotEmpty() && !openHits) item(key = "h-none") { UiNote(if (q.length >= 2) "No chat matches \"$q\"." else "No chat matches.") }
    val now = System.currentTimeMillis()
    if (q.isEmpty()) { groupedHistory(s.groups(pinned), p, now, expanded, onExpand, onResume, onHold, onNew); return }
    // A pinned chat shows in Pinned on top, not here.
    val rows = s.byTime(pinned)
    val shown = rows.take(limit)
    val sections = shown.groupBy { if (it.external) "Running outside mtty" else historySection(it.modified, now) }
    sections.forEach { (title, rowsOf) ->
        item(key = "s-$title") { HistoryHeader(p, title) }
        itemsIndexed(rowsOf, key = { _, e -> "${e.harness}:${e.id}" }) { _, e ->
            HistoryRow(e, null, historyTime(e.modified, now), p, onResume, onHold)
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

/** Ours: the project sections before "More Projects". */
internal const val GROUP_PREVIEW = 3
/** The chats that a project section shows before its "Show All" row (the user: 2 are enough). */
internal const val GROUP_CHATS = 2

/** The earlier chats, by project: a header, the [GROUP_CHATS] newest chats, and a row that shows or hides the rest. */
private fun LazyListScope.groupedHistory(
    hg: HistoryGroups, p: UiTokens.Palette, now: Long, expanded: Set<String>, onExpand: (String) -> Unit,
    onResume: (HistoryEntry) -> Unit, onHold: (HistoryEntry) -> Unit, onNew: (String) -> (() -> Unit)?,
) {
    val running = hg.running
    if (running.isNotEmpty()) {
        item(key = "s-running") { HistoryHeader(p, "Running outside mtty") }
        itemsIndexed(running, key = { _, e -> "${e.harness}:${e.id}" }) { _, e -> HistoryRow(e, null, "Running", p, onResume, onHold) }
    }
    val earlier = hg.earlier
    val first = hg.first
    val groups = hg.all
    val allGroups = MORE_GROUPS in expanded
    if (earlier.isNotEmpty()) item(key = "s-history") { ChatsHeader("Earlier", quiet = true, modifier = uiItem()) }
    (if (allGroups) groups else first).forEach { g ->
        val chats = hg.byGroup[g].orEmpty()
        val open = g in expanded
        item(key = "g-$g") {
            val projects by (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).mttyd.projects.collectAsState()
            Box(uiItem()) {
                HistoryHeader(
                    p,
                    groupLabel(g),
                    projectIconOf(projects, g.takeIf { it != PHONE_GROUP }),
                    vector = Icons.Rounded.Terminal.takeIf { g == PHONE_GROUP },
                    onNew = onNew(g),
                )
            }
        }
        itemsIndexed(if (open) chats else chats.take(GROUP_CHATS), key = { _, e -> "${e.harness}:${e.id}" }) { _, e ->
            HistoryRow(e, g, groupTime(e.modified, now), p, onResume, onHold)
        }
        if (chats.size > GROUP_CHATS) item(key = "g-more-$g") {
            MoreRow(if (open) "Show less" else "Show all ${chats.size}", open, uiItem()) { onExpand(g) }
        }
    }
    if (groups.size > GROUP_PREVIEW) item(key = "g-more-groups") {
        MoreRow(if (allGroups) "Show fewer projects" else "Show ${groups.size - GROUP_PREVIEW} more projects", allGroups, uiItem()) { onExpand(MORE_GROUPS) }
    }
}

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

/** The key in the expanded set of the chat list for "show every project section". */
internal const val MORE_GROUPS = "\u0000more"

/** The time of a row in a project section, which has no day headers: the hour today, "Yesterday", then as [historyTime]. */
internal fun groupTime(at: Long, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
    val days = java.time.temporal.ChronoUnit.DAYS.between(java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate(), java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
    return if (days == 1L) "Yesterday" else historyTime(at, now, zone)
}

/** One earlier chat. [group]: the project section it shows in (its folder shows only when it adds something), null in a search. */
@Composable
private fun androidx.compose.foundation.lazy.LazyItemScope.HistoryRow(
    e: HistoryEntry, group: String?, time: String, p: UiTokens.Palette, onResume: (HistoryEntry) -> Unit, onHold: (HistoryEntry) -> Unit,
) {
    // A run that never ran a turn says so in red; a tap opens it read only (T-29).
    PastChatRow(
        e.harness, e.title, listOfNotNull(folderDetail(e.cwd, e.project, group), if (e.failed != null) "Failed" else time).joinToString(" · "), uiItem(),
        noteColor = if (e.failed != null) MaterialTheme.colorScheme.error else null, onLongClick = { onHold(e) },
    ) { onResume(e) }
}

/** The header of one group of earlier chats. */
@Composable
private fun HistoryHeader(p: UiTokens.Palette, text: String, icon: String? = null, vector: ImageVector? = null, onNew: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(start = UiTokens.margin, top = UiTokens.gap).heightIn(min = UiTokens.hit), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
        if (vector != null) Icon(vector, null, Modifier.size(HEADER_ICON), tint = p.secondary)
        else ProjectIcon(icon, HEADER_ICON)
        Text(text, Modifier.weight(1f), style = UiTokens.footnote, color = p.secondary, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if (onNew != null) Box(
            Modifier.pressScale().size(UiTokens.hit).clip(Corners.pill).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onNew)
                .semantics { contentDescription = "New chat in $text" },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Add, null, Modifier.size(20.dp), tint = p.secondary) }
    }
}

/** Ours: the project icon in a section header of the chat list. */
private val HEADER_ICON = 18.dp
