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
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.InsertDriveFile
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

/** The folders that meowttyd never deletes (see storageDelete in meowttyd). */

/** "Scanned 5 min ago": the sizes come from the last scan until the user scans again. */
internal fun scannedText(at: Long): String {
    val min = ((System.currentTimeMillis() - at) / 60_000).coerceAtLeast(0)
    return "Scanned " + when {
        at <= 0 || min < 1 -> "just now"
        min < 60 -> "$min min ago"
        min < 48 * 60 -> "${min / 60} h ago"
        else -> "${min / (24 * 60)} days ago"
    }
}

internal fun shortPath(p: String) = p.replace(Regex("^/root(?=/|$)"), "~")

// Storage has three tabs on the Files screen (Files.kt): Files, Overview and Cleanup. Every delete asks first.
/** The free space, then the folders of one place by size. A tap on a folder goes into it. */
@Composable
internal fun StorageOverview(meowttyd: Meowttyd) {
    val cs = MaterialTheme.colorScheme
    val context = androidx.compose.ui.platform.LocalContext.current
    val scan by meowttyd.storage.scan.collectAsState()
    var path by remember { mutableStateOf("") } // "" is the home folder of the Linux system
    var fresh by remember { mutableStateOf(0) }
    LaunchedEffect(path, fresh) {
        meowttyd.storage.scanFolder(path, fresh > 0)
    }
    val disk = remember(scan?.done) { android.os.StatFs(context.filesDir.path) }
    if (LocalGlassStyle.current) { GlassOverview(scan, disk, onPath = { path = it }, onScan = { fresh++ }); return }
    Spacer(Modifier.height(Space.sm))
    Text("${bytesText(disk.availableBytes)} free of ${bytesText(disk.totalBytes)}", color = cs.onSurface, fontSize = TextSize.small)
    LinearProgressIndicator({ (1f - disk.availableBytes.toFloat() / disk.totalBytes).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 6.dp, bottom = Space.lg))
    val d = scan
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (d == null) "Measuring…" else shortPath(d.path), Modifier.weight(1f), color = cs.onSurface, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (d?.done == false || d == null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        else TextButton({ fresh++ }) { Text("Scan again") }
    }
    if (d?.done == true) Text(scannedText(d.at), color = cs.onSurfaceVariant, fontSize = TextSize.caption)
    d?.error?.let { Text(it, color = cs.error, fontSize = TextSize.small) }
    if (d != null && d.parent != null) {
        StorageRow(Icons.Rounded.Folder, "..", shortPath(d.parent), 0L, null, onClick = { path = d.parent }, onDelete = null, showSize = false)
    }
    val sorted = d?.entries.orEmpty().sortedByDescending { it.bytes }
    val biggest = sorted.firstOrNull()?.bytes?.coerceAtLeast(1L) ?: 1L
    sorted.forEach { e ->
        StorageRow(
            if (e.dir) Icons.Rounded.Folder else Icons.Rounded.InsertDriveFile, e.name, null, e.bytes, e.bytes.toFloat() / biggest,
            onClick = if (e.dir) ({ path = e.path }) else null, onDelete = null,
        )
    }
}

/** The build caches. */
@Composable
internal fun StorageCleanup(meowttyd: Meowttyd) {
    val cs = MaterialTheme.colorScheme
    val context = androidx.compose.ui.platform.LocalContext.current
    val caches by meowttyd.storage.caches.collectAsState()
    var deleting by remember { mutableStateOf<Pair<String, List<String>>?>(null) } // the question, the paths

    LaunchedEffect(Unit) { meowttyd.storage.scanCaches() }
    if (LocalGlassStyle.current) {
        GlassCleanup(caches, onAsk = { q, paths -> deleting = q to paths }, onScan = { meowttyd.storage.scanCaches(fresh = true) })
        deleting?.let { (question, paths) -> DeleteAsk(question, onDelete = { meowttyd.storage.delete(paths); deleting = null }, onCancel = { deleting = null }) }
        return
    }

    Spacer(Modifier.height(Space.md))

    run {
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
                TextButton({ meowttyd.storage.scanCaches(fresh = true) }) { Text("Scan again") }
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
    }

    deleting?.let { (question, paths) ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(question) },
            text = { Text("This cannot be undone.") },
            confirmButton = { TextButton({ meowttyd.storage.delete(paths); deleting = null }) { Text("Delete") } },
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
    showSize: Boolean = true,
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
                if (showSize) Text(bytesText(bytes), color = cs.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.small)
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

/** The question before a delete. Both styles use it. */
@Composable
private fun DeleteAsk(question: String, onDelete: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel, title = { Text(question) }, text = { Text("This cannot be undone.") },
        confirmButton = { TextButton(onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onCancel) { Text("Cancel") } },
    )
}

/** Overview in the Glass style: the free space as a group with a bar, then the folders by size, each with a bar. */
@Composable
private fun GlassOverview(scan: StorageDir?, disk: android.os.StatFs, onPath: (String) -> Unit, onScan: () -> Unit) {
    GlassGroup(header = "Phone") {
        row {
            Column(Modifier.padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap)) {
                GlassRowText("${bytesText(disk.availableBytes)} free", "of ${bytesText(disk.totalBytes)}")
                Spacer(Modifier.height(8.dp))
                GlassBar(1f - disk.availableBytes.toFloat() / disk.totalBytes)
            }
        }
    }
    val d = scan
    val done = d?.done == true
    val sorted = d?.entries.orEmpty().sortedByDescending { it.bytes }
    val biggest = sorted.firstOrNull()?.bytes?.coerceAtLeast(1L) ?: 1L
    GlassGroup(header = d?.path?.let(::shortPath)?.let { "Folders in $it" } ?: "Measuring", footer = if (done) scannedText(d!!.at) else null) {
        if (d?.parent != null) row { GlassRow("Parent folder", detail = shortPath(d.parent), icon = Icons.Rounded.Folder, chevron = true) { onPath(d.parent) } }
        sorted.forEach { e ->
            row {
                Column(Modifier.combinedClickableIf(e.dir) { onPath(e.path) }) {
                    GlassRow(e.name, copy = false, icon = if (e.dir) Icons.Rounded.Folder else Icons.Rounded.InsertDriveFile, value = bytesText(e.bytes), chevron = e.dir)
                    GlassBar(e.bytes.toFloat() / biggest, Modifier.padding(start = GlassTokens.margin, end = GlassTokens.margin, bottom = GlassTokens.gap))
                }
            }
        }
        row {
            if (done) GlassActionRow("Scan again", onClick = onScan)
            else GlassRow("Measuring", trailing = { GlassSpinner() })
        }
    }
    d?.error?.let { GlassNote(it, error = true) }
}

/** Cleanup in the Glass style: the total, Delete all as the one prominent button, then each cache with its delete action. */
@Composable
private fun GlassCleanup(caches: Caches?, onAsk: (String, List<String>) -> Unit, onScan: () -> Unit) {
    val c = caches
    val total = c?.items?.sumOf { it.bytes } ?: 0L
    GlassGroup(footer = "A build or an install makes the caches again when it needs them.") {
        row {
            GlassRow(
                if (c == null) "Looking for build caches" else "${bytesText(total)} in ${c.items.size} caches", detail = if (c?.done == true) scannedText(c.at) else null,
                trailing = if (c?.done == false || c == null) ({ GlassSpinner() }) else null,
            )
        }
        if (c?.done == true) row { GlassActionRow("Scan again", onClick = onScan) }
    }
    if (c != null && c.done && c.items.isNotEmpty()) {
        GlassButton("Delete all", Modifier.fillMaxWidth(), prominent = true) { onAsk("Delete all ${c.items.size} caches (${bytesText(total)})?", c.items.map { it.path }) }
        Spacer(Modifier.height(GlassTokens.margin))
        GlassGroup(header = "Caches") {
            c.items.forEach { item ->
                row {
                    GlassRow(item.label, copy = false, detail = item.project ?: shortPath(item.path), value = bytesText(item.bytes), trailing = {
                        androidx.compose.material3.IconButton({ onAsk("Delete ${item.label} (${bytesText(item.bytes)})?\n${shortPath(item.path)}", listOf(item.path)) }) {
                            Icon(Icons.Rounded.Delete, "Delete ${item.label}", tint = glassPaletteOf().secondary)
                        }
                    })
                }
            }
        }
    }
    if (c?.done == true && c.items.isEmpty()) GlassNote("No build caches found.")
}

/** Two lines of a Glass row: a title and a grey detail. */
@Composable
private fun GlassRowText(title: String, detail: String) {
    Text(title, style = GlassTokens.body, color = glassPaletteOf().label)
    Text(detail, style = GlassTokens.footnote, color = glassPaletteOf().secondary)
}

private fun Modifier.combinedClickableIf(on: Boolean, onClick: () -> Unit) = if (on) this.then(Modifier.clickable(onClick = onClick)) else this
