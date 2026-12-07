package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.Refresh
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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

// Storage has one page (StoragePage.kt): the entries that open the system Files app, and Space. Every delete asks first.

/** A question before a clean or a delete: the title names what goes and its size. */
private class CleanAsk(val title: String, val detail: String, val go: () -> Unit)

/** One thing to clean in the Clean Up group: a safe clean of mttyd or a build cache. */
private class CleanItem(val label: String, val detail: String, val bytes: Long, val ask: CleanAsk)

/** Measures the Space part again: the folder in view, the safe cleans and the build caches. */
internal fun rescanSpace(mttyd: Mttyd) {
    mttyd.storage.scanFolder(mttyd.storage.overviewPath.value, fresh = true)
    mttyd.storage.scanSafe()
    mttyd.storage.scanCaches(fresh = true)
}

/**
 * The Space part: the free space of the phone, what is safe to clean (the safe cleans and the build caches in one list, biggest
 * first), the auto clean, and the folders by size. A tap on a folder goes into it.
 */
@Composable
internal fun StorageSpace(mttyd: Mttyd) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scan by mttyd.storage.scan.collectAsState()
    val path by mttyd.storage.overviewPath.collectAsState() // "" is the home folder of the Linux system
    LaunchedEffect(path) { mttyd.storage.scanFolder(path, fresh = false) }
    val disk = remember(scan?.done) { android.os.StatFs(context.filesDir.path) }
    val safe by mttyd.storage.safe.collectAsState()
    val caches by mttyd.storage.caches.collectAsState()
    val cleaned by mttyd.storage.cleaned.collectAsState()
    val tmp by mttyd.storage.tmpClean.collectAsState()
    LaunchedEffect(Unit) { mttyd.storage.scanSafe(); mttyd.storage.tmpCleanState(); mttyd.storage.scanCaches() }
    var asking by remember { mutableStateOf<CleanAsk?>(null) }

    GlassGroup(header = "Phone") {
        row {
            Column(Modifier.padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap)) {
                GlassRowText("${bytesText(disk.availableBytes)} free", "of ${bytesText(disk.totalBytes)}")
                Spacer(Modifier.height(Space.sm))
                GlassBar(1f - disk.availableBytes.toFloat() / disk.totalBytes)
            }
        }
    }

    val items = buildList {
        safe?.items?.forEach { c ->
            add(CleanItem(c.label, c.detail, c.bytes, CleanAsk("Clean ${c.label} (${bytesText(c.bytes)})?", c.detail) { mttyd.storage.clean(c.id) }))
        }
        caches?.items?.forEach { c ->
            add(CleanItem(c.label, c.project ?: shortPath(c.path), c.bytes, CleanAsk("Delete ${c.label} (${bytesText(c.bytes)})?", shortPath(c.path)) { mttyd.storage.delete(listOf(c.path)) }))
        }
    }.sortedByDescending { it.bytes }
    val looking = safe?.done != true || caches?.done != true
    GlassGroup(
        header = if (items.isEmpty()) "Clean Up" else "Clean Up · ${bytesText(items.sumOf { it.bytes })}",
        footer = cleaned?.let { "Freed ${bytesText(it.second)}." } ?: "Builds and installs make these again when they need them.",
    ) {
        if (items.isNotEmpty()) row {
            GlassActionRow("Clean All", icon = Icons.Rounded.DeleteSweep, destructive = true) {
                asking = CleanAsk("Clean all (${items.size} items, ${bytesText(items.sumOf { it.bytes })})?", items.joinToString("\n") { "${it.label} (${bytesText(it.bytes)})" }) { items.forEach { it.ask.go() } }
            }
        }
        items.forEach { c ->
            row {
                GlassRow(c.label, detail = c.detail, copy = false, trailing = {
                    Text(bytesText(c.bytes), style = GlassTokens.subhead, color = glassPaletteOf().secondary)
                    Spacer(Modifier.width(Space.sm))
                    GlassButton("Clean", small = true) { asking = c.ask }
                })
            }
        }
        // The two states share one row and cross-fade; the group animates its size when rows leave.
        if (looking || items.isEmpty()) row {
            androidx.compose.animation.Crossfade(looking, animationSpec = GlassMotion.fade(), label = "cleanState") { l ->
                if (l) GlassRow("Looking for more", trailing = { GlassSpinner() }) else GlassRow("Nothing to clean", icon = Icons.Rounded.Check)
            }
        }
    }

    // The auto clean of /tmp (mttyd tmpclean.js): this Linux system never empties /tmp by a boot, so mttyd does it.
    GlassGroup(footer = "Each hour: files in /tmp unused for 6 h, Claude Code temp folders, logs of chats closed a week ago, apt downloads. Open files stay.") {
        row {
            GlassToggleRow(
                "Auto Clean", checked = tmp?.off != true, busy = tmp == null || tmp?.running == true,
                detail = tmp?.last?.let { "Last: ${bytesText(it.bytes)} ${ago(it.at)}" } ?: "Not run yet",
            ) { mttyd.storage.tmpCleanOff(!it) }
        }
    }

    StorageFolders(scan) { mttyd.storage.overviewPath.value = it }

    asking?.let { a ->
        AlertDialog(
            onDismissRequest = { asking = null }, title = { Text(a.title) }, text = { Text("${a.detail}\nThis cannot be undone.") },
            confirmButton = { GlassAlertButton("Clean", destructive = true) { a.go(); asking = null } },
            dismissButton = { GlassAlertButton("Cancel") { asking = null } },
        )
    }
}

/** The folders of one place by size, each with a bar against the biggest. A folder change slides like a push. */
@Composable
private fun StorageFolders(scan: StorageDir?, onPath: (String) -> Unit) {
    if (scan == null) { GlassSkeletonRows(5, "Folders"); return }
    val context = androidx.compose.ui.platform.LocalContext.current
    val reduced = Motion.reduced()
    androidx.compose.animation.AnimatedContent(
        scan, label = "spaceFolder", contentKey = { it.path },
        transitionSpec = { GlassMotion.push(forward = targetState.path.length > initialState.path.length, reduced) },
    ) { d ->
        Column {
            val sorted = d.entries.sortedByDescending { it.bytes }
            val biggest = sorted.firstOrNull()?.bytes?.coerceAtLeast(1L) ?: 1L
            if (sorted.isEmpty() && !d.done) { GlassSkeletonRows(5, "Folders"); return@Column }
            GlassGroup(header = "Folders in ${shortPath(d.path)}", footer = if (d.done) scannedText(d.at) else null) {
                if (d.parent != null) row { GlassRow("Up to ${shortPath(d.parent).ifEmpty { "/" }}", copy = false, icon = Icons.Rounded.ArrowUpward, onClick = { onPath(d.parent) }) }
                sorted.forEach { e ->
                    row {
                        Column(if (e.dir) Modifier.clickable { onPath(e.path) } else Modifier) {
                            GlassRow(e.name, copy = false, icon = if (e.dir) Icons.Rounded.Folder else Icons.Rounded.InsertDriveFile, value = bytesText(e.bytes), chevron = e.dir)
                            GlassBar(e.bytes.toFloat() / biggest, Modifier.padding(start = GlassTokens.margin, end = GlassTokens.margin, bottom = GlassTokens.gap))
                        }
                    }
                }
                if (!d.done) row { GlassRow("Measuring", trailing = { GlassSpinner() }) }
                row { GlassActionRow("Open in Files", icon = Icons.Rounded.FolderOpen) { openSystemFiles(context, if (d.path == "/root" || d.path.startsWith("/root/")) "home" else "linux") } }
            }
            d.error?.let { GlassNote(it, error = true) }
        }
    }
}

/** Two lines of a Glass row: a title and a grey detail. */
@Composable
private fun GlassRowText(title: String, detail: String) {
    Text(title, style = GlassTokens.body, color = glassPaletteOf().label)
    Text(detail, style = GlassTokens.footnote, color = glassPaletteOf().secondary)
}

