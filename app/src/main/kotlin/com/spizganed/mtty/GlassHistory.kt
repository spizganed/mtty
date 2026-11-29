package com.spizganed.mtty

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.background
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
import androidx.compose.ui.unit.dp

/** The earlier chats that the Chats page shows for one search: [matches] by title, folder and agent, [inText] by message text. */
internal class HistorySearch(val matches: List<HistoryEntry>, val inText: List<SearchHit>, val more: Boolean)

// The key of the group of active chats: no folder path has this name.
private const val ACTIVE = "\u0000active"

/**
 * The search of the earlier chats for [q]. A chat in [open] (the ids of the open sessions) stays out: it shows in the open chats.
 * 2 or more letters also ask mttyd for chats whose messages hold the text.
 */
@Composable
internal fun rememberHistorySearch(mttyd: Mttyd, list: List<HistoryEntry>?, q: String, open: Set<String>): HistorySearch {
    val search by mttyd.search.collectAsState()
    LaunchedEffect(q) { if (q.length >= 2) { kotlinx.coroutines.delay(Motion.SEARCH_DEBOUNCE_MS); mttyd.send("history-search", "q" to q) } }
    val matches = remember(list, q, open) {
        list.orEmpty().filter { it.id !in open && (q.isEmpty() || listOf(it.title, it.cwd, it.harness, agentLabel(it.harness)).any { f -> f.contains(q, ignoreCase = true) }) }
    }
    val inText = remember(search, q, matches, open) {
        search?.takeIf { it.q == q && q.length >= 2 }?.hits.orEmpty().filter { h -> h.entry.id !in open && matches.none { it.id == h.entry.id && it.harness == h.entry.harness } }
    }
    return HistorySearch(matches, inText, search?.more == true)
}

/**
 * The earlier chats in the Chats list: one group for each folder, the folder with the newest chat first, the chats of a folder newest
 * first. A chat that runs outside mtty is active, not history: the group "Active" comes first. Then the chats whose messages hold
 * the text. A tap resumes a chat (it opens when its session shows up).
 */
internal fun LazyListScope.historyItems(s: HistorySearch, list: List<HistoryEntry>?, q: String, p: GlassTokens.Palette, onResume: (HistoryEntry) -> Unit) {
    if (list == null) item(key = "h-loading") { GlassNote("Loading") }
    else if (s.matches.isEmpty() && s.inText.isEmpty() && q.isNotEmpty()) item(key = "h-none") { GlassNote(if (q.length >= 2) "No chat matches \"$q\"." else "No chat matches.") }
    val active = s.matches.filter { it.external }.sortedByDescending { it.modified }
    val groups = (if (active.isEmpty()) emptyList() else listOf(ACTIVE to active)) + s.matches.filter { !it.external }.groupBy { it.cwd }.entries
        .sortedByDescending { g -> g.value.maxOf { it.modified } }
        .map { g -> g.key to g.value.sortedByDescending { it.modified } }
    groups.forEach { (cwd, rows) ->
        // Each project starts closed (OpenGroups); a search shows every match, so it opens all groups.
        val open = q.isNotEmpty() || cwd in OpenGroups.paths
        item(key = "g-$cwd") {
            Box(glassItem().padding(top = GlassTokens.gap)) {
                GlassGroupHeader(if (cwd == ACTIVE) "Active" else cwd.substringAfterLast('/').ifEmpty { "root" }, if (rows.size == 1) "1 chat" else "${rows.size} chats", open) {
                    if (cwd in OpenGroups.paths) OpenGroups.paths -= cwd else OpenGroups.paths += cwd
                }
            }
        }
        if (open) itemsIndexed(rows, key = { _, e -> "${e.harness}:${e.id}" }) { i, e ->
            Column(glassItem().fillMaxWidth().clip(groupShape(i, rows.size)).background(p.group)) {
                GlassRow(
                    e.title.ifBlank { "Chat" }, copy = false,
                    detail = "${agentLabel(e.harness)} · ${if (e.failed != null) ago(e.modified) else e.whenText()}",
                    leading = brandOfHarness(e.harness)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, 24.dp) } },
                    // A run that never ran a turn says so in red; a tap opens it read only (T-29).
                    trailing = if (e.failed != null) ({ Text("Failed", style = GlassTokens.body, color = MaterialTheme.colorScheme.error) }) else null,
                ) { onResume(e) }
                if (i != rows.lastIndex) Box(Modifier.padding(start = GlassTokens.margin).fillMaxWidth().height(0.5.dp).background(p.separator))
            }
        }
    }
    // The chats whose messages hold the text: the quote of the first hit is the detail line.
    if (s.inText.isNotEmpty()) item(key = "in-text") { HistoryHeader(p, "In Messages") }
    itemsIndexed(s.inText, key = { _, h -> "text:${h.entry.harness}:${h.entry.id}" }) { i, h ->
        GlassGroupRow(
            groupShape(i, s.inText.size), last = i == s.inText.lastIndex, brand = h.entry.harness,
            title = h.entry.title.ifBlank { "Chat" }, detail = h.snippet.ifBlank { "${agentLabel(h.entry.harness)} · ${h.entry.cwd.substringAfterLast('/').ifEmpty { "root" }}" },
            trailing = if (h.count > 1) "${h.count} hits" else h.entry.whenText(), trailingColor = p.secondary, onClick = { onResume(h.entry) },
        )
    }
    if (s.more && s.inText.isNotEmpty()) item(key = "in-text-more") {
        Text("Only the newest chats were searched. Type more to narrow it.", Modifier.padding(start = GlassTokens.margin, top = 8.dp), style = GlassTokens.footnote, color = p.secondary)
    }
}

/** The header of one group of earlier chats. */
@Composable
private fun HistoryHeader(p: GlassTokens.Palette, text: String) {
    Text(text, Modifier.padding(start = GlassTokens.margin, top = GlassTokens.margin + GlassTokens.gap, bottom = 8.dp), style = GlassTokens.footnote, color = p.secondary)
}
