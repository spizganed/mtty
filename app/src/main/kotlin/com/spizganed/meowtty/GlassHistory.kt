package com.spizganed.meowtty

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource

/**
 * The History screen of the Glass style: earlier chats, newest first. A tap resumes one (the chat opens when its session shows up).
 * Same rules as the Chats screen: a large title, one list on solid black, and a scroll edge fade. Back is the system Back.
 */
@Composable
fun GlassHistory(agentd: Agentd, onResume: (HistoryEntry) -> Unit) {
    val p = glassPalette()
    val list by agentd.history.collectAsState()
    val haze = LocalGlassHaze.current
    LaunchedEffect(Unit) { if (agentd.history.value == null) agentd.send("history") }
    GlassFrame("History") {
        LazyColumn(
            Modifier.fillMaxSize().let { m -> if (haze != null) m.hazeSource(haze) else m },
            contentPadding = PaddingValues(start = GlassTokens.margin, end = GlassTokens.margin, bottom = GlassTabBarHeight + 48.dp),
        ) {
            if (list == null) item { GlassNote("Loading") }
            else if (list.orEmpty().isEmpty()) item { GlassNote("No earlier chat yet.") }
            // One group for each folder: the folder with the newest chat comes first, and the chats of a folder are newest first.
            val groups = list.orEmpty().groupBy { it.cwd }.entries
                .sortedByDescending { g -> g.value.maxOf { it.modified } }
                .map { g -> g.key to g.value.sortedByDescending { it.modified } }
            groups.forEach { (cwd, rows) ->
                item(key = "g-$cwd") {
                    Text(
                        cwd.substringAfterLast('/').ifEmpty { "root" },
                        Modifier.padding(start = GlassTokens.margin, top = GlassTokens.margin + GlassTokens.gap, bottom = 8.dp),
                        style = GlassTokens.footnote, color = p.secondary,
                    )
                }
                itemsIndexed(rows, key = { _, e -> "${e.harness}:${e.id}" }) { i, e ->
                    Column(Modifier.fillMaxWidth().clip(groupShape(i, rows.size)).background(p.group)) {
                        GlassRow(
                            e.title.ifBlank { "Chat" }, copy = false,
                            detail = "${agentName(e.harness)} · ${ago(e.modified)}",
                            leading = brandOfHarness(e.harness)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.accent, 24.dp) } },
                        ) { onResume(e) }
                        if (i != rows.lastIndex) Box(Modifier.padding(start = GlassTokens.margin).fillMaxWidth().height(0.5.dp).background(p.separator))
                    }
                }
            }
        }
    }
}
