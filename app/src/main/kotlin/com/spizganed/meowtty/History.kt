package com.spizganed.meowtty

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.unit.sp

internal fun ago(at: Long): String {
    val min = (System.currentTimeMillis() - at) / 60_000
    return when {
        min < 1 -> "now"
        min < 60 -> "$min min ago"
        min < 60 * 24 -> "${min / 60} h ago"
        else -> "${min / (60 * 24)} d ago"
    }
}

/** The earlier chats of Claude Code and pi. A tap resumes one in a new window of its project. */
@Composable
fun HistoryScreen(agentd: Agentd, onBack: () -> Unit, onResumed: () -> Unit) {
    val list by agentd.history.collectAsState()
    LaunchedEffect(Unit) { agentd.send("history") }
    BackHandler(onBack = onBack)
    ScreenFrame("History", onBack) {
        val entries = list
        when {
            entries == null -> Text("Loading…", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            entries.isEmpty() -> Text("No earlier chats yet.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                items(entries, key = { "${it.harness}:${it.id}" }) { e ->
                    HistoryRow(e) {
                        agentd.send("new", "cwd" to e.cwd, "harness" to e.harness, "resume" to e.id)
                        onResumed()
                    }
                }
            }
        }
    }
}

/** One earlier chat: its first message, the project, the agent and its age. A tap resumes it. */
@Composable
internal fun HistoryRow(e: HistoryEntry, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).heightIn(min = 64.dp).clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(e.title, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = TextSize.reading)
        Text(
            "${e.cwd.substringAfterLast('/')} · ${harnessLabel(e.harness)} · ${ago(e.modified)}",
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption, maxLines = 1,
        )
    }
}
