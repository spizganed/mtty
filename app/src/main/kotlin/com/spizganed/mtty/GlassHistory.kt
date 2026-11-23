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
import androidx.compose.foundation.lazy.LazyColumn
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
import dev.chrisbanes.haze.hazeSource

/**
 * The History screen of the Glass style: earlier chats, newest first. A tap resumes one (the chat opens when its session shows up).
 * Same rules as the Chats screen: a large title, one list on solid black, and a scroll edge fade. Back is the system Back.
 */
// The key of the group of active chats: no folder path has this name.
private const val ACTIVE = "\u0000active"

@Composable
fun GlassHistory(mttyd: Mttyd, onResume: (HistoryEntry) -> Unit, focusSearch: Boolean = false, onFocused: () -> Unit = {}) {
    val p = glassPalette()
    val list by mttyd.history.collectAsState()
    val haze = LocalGlassHaze.current
    LaunchedEffect(Unit) { if (mttyd.history.value == null) mttyd.send("history") }
    // The search: the title, folder and agent of each chat; 2 or more letters also ask mttyd for chats whose messages hold the text.
    var query by remember { mutableStateOf("") }
    val q = query.trim()
    val search by mttyd.search.collectAsState()
    LaunchedEffect(q) { if (q.length >= 2) { kotlinx.coroutines.delay(Motion.SEARCH_DEBOUNCE_MS); mttyd.send("history-search", "q" to q) } }
    LaunchedEffect(focusSearch) { if (focusSearch) onFocused() }
    val matches = remember(list, q) { list.orEmpty().filter { q.isEmpty() || listOf(it.title, it.cwd, it.harness, agentLabel(it.harness)).any { f -> f.contains(q, ignoreCase = true) } } }
    val inText = remember(search, q, matches) {
        search?.takeIf { it.q == q && q.length >= 2 }?.hits.orEmpty().filter { h -> matches.none { it.id == h.entry.id && it.harness == h.entry.harness } }
    }
    GlassFrame("History") {
        LazyColumn(
            Modifier.fillMaxSize().let { m -> if (haze != null) m.hazeSource(haze) else m },
            contentPadding = PaddingValues(start = GlassTokens.margin, end = GlassTokens.margin, bottom = GlassTabBarHeight + 48.dp),
        ) {
            item(key = "search") { GlassSearchField(query, { query = it }, Modifier.padding(top = 8.dp), placeholder = "Search chats and messages", focus = focusSearch) }
            if (list == null) item { GlassNote("Loading") }
            else if (list.orEmpty().isEmpty()) item { GlassNote("No earlier chat yet.") }
            else if (matches.isEmpty() && inText.isEmpty()) item { GlassNote(if (q.length >= 2) "No chat matches \"$q\"." else "No chat matches.") }
            // One group for each folder: the folder with the newest chat comes first, and the chats of a folder are newest first.
            // A chat that runs outside mtty is active, not history: the group "Active" comes first.
            val active = matches.filter { it.external }.sortedByDescending { it.modified }
            val groups = (if (active.isEmpty()) emptyList() else listOf(ACTIVE to active)) + matches.filter { !it.external }.groupBy { it.cwd }.entries
                .sortedByDescending { g -> g.value.maxOf { it.modified } }
                .map { g -> g.key to g.value.sortedByDescending { it.modified } }
            groups.forEach { (cwd, rows) ->
                item(key = "g-$cwd") {
                    Text(
                        if (cwd == ACTIVE) "Active" else cwd.substringAfterLast('/').ifEmpty { "root" },
                        Modifier.padding(start = GlassTokens.margin, top = GlassTokens.margin + GlassTokens.gap, bottom = 8.dp),
                        style = GlassTokens.footnote, color = p.secondary,
                    )
                }
                itemsIndexed(rows, key = { _, e -> "${e.harness}:${e.id}" }) { i, e ->
                    Column(Modifier.fillMaxWidth().clip(groupShape(i, rows.size)).background(p.group)) {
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
            if (inText.isNotEmpty()) item(key = "in-text") {
                Text("In Messages", Modifier.padding(start = GlassTokens.margin, top = GlassTokens.margin + GlassTokens.gap, bottom = 8.dp), style = GlassTokens.footnote, color = p.secondary)
            }
            itemsIndexed(inText, key = { _, h -> "text:${h.entry.harness}:${h.entry.id}" }) { i, h ->
                GlassGroupRow(
                    groupShape(i, inText.size), last = i == inText.lastIndex, brand = h.entry.harness,
                    title = h.entry.title.ifBlank { "Chat" }, detail = h.snippet.ifBlank { "${agentLabel(h.entry.harness)} · ${h.entry.cwd.substringAfterLast('/').ifEmpty { "root" }}" },
                    trailing = if (h.count > 1) "${h.count} hits" else h.entry.whenText(), trailingColor = p.secondary, onClick = { onResume(h.entry) },
                )
            }
            if (search?.more == true && inText.isNotEmpty()) item(key = "in-text-more") {
                Text("Only the newest chats were searched. Type more to narrow it.", Modifier.padding(start = GlassTokens.margin, top = 8.dp), style = GlassTokens.footnote, color = p.secondary)
            }
        }
    }
}
