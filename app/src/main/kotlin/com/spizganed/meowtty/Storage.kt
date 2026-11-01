package com.spizganed.meowtty

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Bytes as "1.2 GB", "340 MB" or "12 KB". */
internal fun bytesText(b: Long): String = when {
    b >= 1_000_000_000 -> "%.1f GB".format(b / 1e9)
    b >= 1_000_000 -> "${b / 1_000_000} MB"
    b >= 1_000 -> "${b / 1_000} KB"
    else -> "$b B"
}

/** The folders that agentd never deletes (see storageDelete in agentd). */
private val KEEP = setOf("/", "/root", "/root/projects", "/root/.config", "/root/.local", "/root/.local/share", "/root/.cache", "/root/.config/meowtty")

/** "Scanned 5 min ago": the sizes come from the last scan until the user scans again. */
private fun scannedText(at: Long): String {
    val min = ((System.currentTimeMillis() - at) / 60_000).coerceAtLeast(0)
    return "Scanned " + when {
        at <= 0 || min < 1 -> "just now"
        min < 60 -> "$min min ago"
        min < 48 * 60 -> "${min / 60} h ago"
        else -> "${min / (24 * 60)} days ago"
    }
}

private fun shortPath(p: String) = p.replace(Regex("^/root(?=/|$)"), "~")

/**
 * Storage, like TreeSize: the build caches that a build makes again, and the biggest folders with drill-down.
 * Every delete asks first. agentd refuses the folders that must stay (home, projects, config).
 */
@Composable
fun StoragePanel(agentd: Agentd) {
    val cs = MaterialTheme.colorScheme
    var tab by rememberSaveable { mutableStateOf("caches") }
    val dir by agentd.storage.collectAsState()
    val caches by agentd.caches.collectAsState()
    var deleting by remember { mutableStateOf<Pair<String, List<String>>?>(null) } // the question, the paths

    LaunchedEffect(tab) {
        if (tab == "caches" && caches == null) agentd.send("storage-caches")
        if (tab == "folders" && dir == null) agentd.send("storage-scan", "path" to "/root")
    }

    dir?.takeIf { it.total > 0 }?.let { d ->
        val used = d.total - d.free
        Spacer(Modifier.height(Space.sm))
        Text("${bytesText(d.free)} free of ${bytesText(d.total)}", color = cs.onSurface, fontSize = TextSize.small)
        LinearProgressIndicator({ (used.toFloat() / d.total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 6.dp))
    }
    Row(Modifier.padding(vertical = Space.md), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
        Chip("Build caches", tab == "caches") { tab = "caches" }
        Chip("Biggest folders", tab == "folders") { tab = "folders" }
    }

    if (tab == "caches") {
        val c = caches
        val total = c?.items?.sumOf { it.bytes } ?: 0L
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (c == null) "Looking for build caches…" else "${bytesText(total)} in ${c.items.size} caches",
                    color = cs.onSurface, fontWeight = FontWeight.SemiBold,
                )
                Text("A build or an install makes them again when it needs them.", color = cs.onSurfaceVariant, fontSize = TextSize.caption)
                if (c?.done == true) Text(scannedText(c.at), color = cs.onSurfaceVariant, fontSize = TextSize.caption)
            }
            if (c?.done == false) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
        if (c != null && c.done && c.items.isNotEmpty()) {
            Row(Modifier.padding(vertical = Space.sm), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                Button({ deleting = "Delete all ${c.items.size} caches (${bytesText(total)})?" to c.items.map { it.path } }) { Text("Delete all") }
                TextButton({ agentd.caches.value = null; agentd.send("storage-caches", "fresh" to true) }) { Text("Scan again") }
            }
        }
        c?.items?.forEach { item ->
            StorageRow(
                icon = Icons.Rounded.Folder, title = item.label, detail = item.project ?: shortPath(item.path), bytes = item.bytes,
                fraction = null, onClick = null,
                onDelete = { deleting = "Delete ${item.label} (${bytesText(item.bytes)})?\n${shortPath(item.path)}" to listOf(item.path) },
            )
        }
        if (c?.done == true && c.items.isEmpty()) Text("No build caches found.", color = cs.onSurfaceVariant, fontSize = TextSize.small)
    } else {
        val d = dir
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Corners.large)
                .clickable(enabled = d?.parent != null) { d?.parent?.let { agentd.send("storage-scan", "path" to it) } },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.KeyboardArrowUp, if (d?.parent != null) "Up one folder" else null, tint = cs.primary)
            Spacer(Modifier.width(Space.md))
            Text(shortPath(d?.path ?: "/root"), Modifier.weight(1f), color = cs.onSurface, fontFamily = FontFamily.Monospace, fontSize = TextSize.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (d?.done == false) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
        if (d?.done == false) Text("Measuring the folders. A big folder takes a minute.", color = cs.onSurfaceVariant, fontSize = TextSize.caption)
        if (d?.done == true && d.error == null) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(scannedText(d.at), Modifier.weight(1f), color = cs.onSurfaceVariant, fontSize = TextSize.caption)
            TextButton({ agentd.send("storage-scan", "path" to d.path, "fresh" to true) }) { Text("Scan again") }
        }
        d?.error?.let { Text(it, color = cs.error, fontSize = TextSize.small) }
        val top = d?.entries?.maxOfOrNull { it.bytes }?.coerceAtLeast(1) ?: 1
        d?.entries?.forEach { e ->
            StorageRow(
                icon = if (e.dir) Icons.Rounded.Folder else Icons.Rounded.Description, title = e.name, detail = null, bytes = e.bytes,
                fraction = e.bytes.toFloat() / top,
                onClick = if (e.dir) ({ agentd.send("storage-scan", "path" to e.path) }) else null,
                // agentd refuses these folders: no Delete button for them.
                onDelete = if (e.path in KEEP) null else ({ deleting = "Delete ${e.name} (${bytesText(e.bytes)})?\n${shortPath(e.path)}" to listOf(e.path) }),
            )
        }
    }

    deleting?.let { (question, paths) ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(question) },
            text = { Text("This cannot be undone.") },
            confirmButton = { TextButton({ paths.forEach { agentd.send("storage-delete", "path" to it) }; deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
        )
    }
}

/** One cache, folder or file: icon, name, optional detail, size, a bar against the biggest, and Delete. */
@Composable
private fun StorageRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    detail: String?,
    bytes: Long,
    fraction: Float?,
    onClick: (() -> Unit)?,
    onDelete: (() -> Unit)?,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).heightIn(min = 56.dp).clip(Corners.large).background(cs.surface)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = cs.primary)
        Spacer(Modifier.width(Space.md))
        Column(Modifier.weight(1f).padding(vertical = Space.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), color = cs.onSurface, fontSize = TextSize.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(bytesText(bytes), color = cs.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.small)
            }
            detail?.let { Text(it, color = cs.onSurfaceVariant, fontSize = TextSize.caption, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            fraction?.let {
                Box(Modifier.padding(top = Space.xs).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(cs.surfaceVariant)) {
                    Box(Modifier.fillMaxWidth(it.coerceIn(0.01f, 1f)).height(4.dp).clip(RoundedCornerShape(2.dp)).background(cs.primary))
                }
            }
        }
        if (onDelete != null) IconButton(onDelete) { Icon(Icons.Rounded.Delete, "Delete $title", tint = cs.onSurfaceVariant) }
        else Spacer(Modifier.width(Space.lg))
    }
}
