package com.spizganed.meowtty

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
fun GlassHistory(meowttyd: Meowttyd, onResume: (HistoryEntry) -> Unit) {
    val p = glassPalette()
    val list by meowttyd.history.collectAsState()
    val haze = LocalGlassHaze.current
    LaunchedEffect(Unit) { if (meowttyd.history.value == null) meowttyd.send("history") }
    GlassFrame("History") {
        LazyColumn(
            Modifier.fillMaxSize().let { m -> if (haze != null) m.hazeSource(haze) else m },
            contentPadding = PaddingValues(start = GlassTokens.margin, end = GlassTokens.margin, bottom = GlassTabBarHeight + 48.dp),
        ) {
            if (list == null) item { GlassNote("Loading") }
            else if (list.orEmpty().isEmpty()) item { GlassNote("No earlier chat yet.") }
            // One group for each folder: the folder with the newest chat comes first, and the chats of a folder are newest first.
            // A chat that runs outside MeowTTY is active, not history: the group "Active" comes first.
            val active = list.orEmpty().filter { it.external }.sortedByDescending { it.modified }
            val groups = (if (active.isEmpty()) emptyList() else listOf(ACTIVE to active)) + list.orEmpty().filter { !it.external }.groupBy { it.cwd }.entries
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
        }
    }
}
