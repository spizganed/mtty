package com.spizganed.meowtty

import androidx.compose.material.icons.rounded.History
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal fun ago(at: Long): String {
    val min = (System.currentTimeMillis() - at) / 60_000
    return when {
        min < 1 -> "now"
        min < 60 -> "$min min ago"
        min < 60 * 24 -> "${min / 60} h ago"
        else -> "${min / (60 * 24)} d ago"
    }
}

/** The day group of an entry: Today, Yesterday, This week or Earlier. */
private fun dayGroup(at: Long): String {
    val c = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }
    val today = c.timeInMillis
    val day = 24 * 60 * 60_000L
    return when {
        at >= today -> "Today"
        at >= today - day -> "Yesterday"
        at >= today - 6 * day -> "This week"
        else -> "Earlier"
    }
}

/**
 * The earlier chats of every agent, newest first, in day groups. Project chips filter the list.
 * A tap resumes a chat in a new window of its project.
 */
@Composable
fun HistoryScreen(meowttyd: Meowttyd, launch: LaunchPrefs, onBack: () -> Unit, onResumed: () -> Unit) {
    val list by meowttyd.history.collectAsState()
    LaunchedEffect(Unit) { meowttyd.send("history") }
    BackHandler(onBack = onBack)
    var project by rememberSaveable { mutableStateOf<String?>(null) }
    ScreenFrame("History", onBack, icon = androidx.compose.material.icons.Icons.Rounded.History) {
        val entries = list
        when {
            entries == null -> Text("Loading…", Modifier.padding(Space.lg), color = MaterialTheme.colorScheme.onSurfaceVariant)
            entries.isEmpty() -> Text("No earlier chats yet.", Modifier.padding(Space.lg), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> {
                // The projects, the one with the most chats first.
                val projects = entries.groupingBy { it.cwd.substringAfterLast('/') }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
                if (projects.size > 1) LazyRow(
                    contentPadding = PaddingValues(horizontal = Space.lg, vertical = Space.xs),
                    horizontalArrangement = Arrangement.spacedBy(Space.sm),
                ) {
                    item { Chip("All", project == null) { project = null } }
                    items(projects) { p -> Chip(p, project == p) { project = if (project == p) null else p } }
                }
                val shown = entries.filter { project == null || it.cwd.substringAfterLast('/') == project }.sortedWith(compareByDescending<HistoryEntry> { it.external }.thenByDescending { it.modified })
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = Space.lg, end = Space.lg, bottom = Space.xl)) {
                    // A chat that runs outside MeowTTY is active, not history: its group comes first.
                    shown.groupBy { if (it.external) "Active" else dayGroup(it.modified) }.forEach { (group, rows) ->
                        item(key = "g-$group") {
                            Text(
                                group, color = MaterialTheme.colorScheme.primary, fontSize = TextSize.small, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = Space.xs, top = Space.lg, bottom = Space.sm),
                            )
                        }
                        items(rows, key = { "${it.harness}:${it.id}" }) { e ->
                            HistoryRow(e) {
                                meowttyd.send("new", "cwd" to e.cwd, "harness" to e.harness, "resume" to e.id, *(if (launch.headlessFor(e.harness)) arrayOf("headless" to true) else emptyArray()))
                                onResumed()
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One earlier chat: the mark of its agent, its first message, then the project, the agent and its age. A tap resumes it. */
@Composable
internal fun HistoryRow(e: HistoryEntry, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).heightIn(min = 64.dp).clip(Corners.large)
            .background(cs.surface).clickable(onClick = onClick).padding(start = Space.md, end = Space.lg, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // No disc behind the mark: it sits on the surface of the row.
        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
            val brand = brandOfHarness(e.harness)
            if (hasBrandIcon(brand)) BrandIcon(brand!!, cs.onSurface, 18.dp)
            else Icon(Icons.Rounded.Terminal, null, Modifier.size(18.dp), tint = cs.onSurface)
        }
        Spacer(Modifier.width(Space.md))
        Column(Modifier.weight(1f)) {
            Text(e.title, color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = TextSize.body)
            Spacer(Modifier.height(Space.xxs))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(e.cwd.substringAfterLast('/'), color = cs.primary, fontSize = TextSize.caption, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(
                    " · ${harnessLabel(e.harness)} · ${e.whenText()}",
                    color = cs.onSurfaceVariant, fontSize = TextSize.caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
