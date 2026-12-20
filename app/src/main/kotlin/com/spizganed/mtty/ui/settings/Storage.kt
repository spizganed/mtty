package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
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

    UiGroup(header = "Phone") {
        row {
            Column(Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.gap)) {
                UiRowText("${bytesText(disk.availableBytes)} free", "of ${bytesText(disk.totalBytes)}")
                Spacer(Modifier.height(Space.sm))
                UiBar(1f - disk.availableBytes.toFloat() / disk.totalBytes)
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
    val totalBytes = items.sumOf { it.bytes }
    UiGroup(
        header = if (items.isEmpty()) "Clean Up" else "Clean Up · ${bytesText(totalBytes)}",
        footer = cleaned?.let { "Freed ${bytesText(it.second)}." } ?: "Builds and installs make these again when they need them.",
    ) {
        if (items.isNotEmpty()) row {
            UiActionRow("Clean All · ${bytesText(totalBytes)}", icon = Icons.Rounded.DeleteSweep, destructive = true) {
                asking = CleanAsk("Clean all (${items.size} items, ${bytesText(totalBytes)})?", items.joinToString("\n") { "${it.label} (${bytesText(it.bytes)})" }) { items.forEach { it.ask.go() } }
            }
        }
        items.forEach { c ->
            row {
                UiRow(c.label, detail = c.detail, copy = false, trailing = {
                    Text(bytesText(c.bytes), style = UiTokens.subhead, color = uiPaletteOf().secondary)
                    Spacer(Modifier.width(Space.sm))
                    UiButton("Clean", small = true) { asking = c.ask }
                })
            }
        }
        // The two states share one row and cross-fade; the group animates its size when rows leave.
        if (looking || items.isEmpty()) row {
            androidx.compose.animation.Crossfade(looking, animationSpec = UiMotion.fade(), label = "cleanState") { l ->
                if (l) UiRow("Looking for more", trailing = { UiSpinner() }) else UiRow("Nothing to clean", icon = Icons.Rounded.Check)
            }
        }
    }

    // The auto clean of /tmp (mttyd tmpclean.js): this Linux system never empties /tmp by a boot, so mttyd does it.
    UiGroup(footer = "Each hour: files in /tmp unused for 6 h, Claude Code temp folders, logs of chats closed a week ago, apt downloads. Open files stay.") {
        row {
            UiToggleRow(
                "Auto Clean", checked = tmp?.off != true, busy = tmp == null || tmp?.running == true,
                detail = tmp?.last?.let { "Last: ${bytesText(it.bytes)} ${ago(it.at)}" } ?: "Not run yet",
            ) { mttyd.storage.tmpCleanOff(!it) }
        }
    }

    StorageFolders(scan) { mttyd.storage.overviewPath.value = it }

    asking?.let { a ->
        AlertDialog(
            onDismissRequest = { asking = null }, title = { Text(a.title) }, text = { Text("${a.detail}\nThis cannot be undone.") },
            confirmButton = { UiAlertButton("Clean", destructive = true) { a.go(); asking = null } },
            dismissButton = { UiAlertButton("Cancel") { asking = null } },
        )
    }
}

/** The folders of one place by size, each with a bar against the biggest. A folder change slides like a push. */
@Composable
private fun StorageFolders(scan: StorageDir?, onPath: (String) -> Unit) {
    if (scan == null) { UiSkeletonRows(5, "Folders"); return }
    val reduced = Motion.reduced()
    androidx.compose.animation.AnimatedContent(
        scan, label = "spaceFolder", contentKey = { it.path },
        transitionSpec = { UiMotion.push(forward = targetState.path.length > initialState.path.length, reduced) },
    ) { d ->
        Column {
            val sorted = d.entries.sortedByDescending { it.bytes }
            val biggest = sorted.firstOrNull()?.bytes?.coerceAtLeast(1L) ?: 1L
            if (sorted.isEmpty() && !d.done) { UiSkeletonRows(5, "Folders"); return@Column }
            UiGroup(header = "Folders in ${shortPath(d.path)}", footer = if (d.done) scannedText(d.at) else null) {
                if (d.parent != null) row { UiRow("Up to ${shortPath(d.parent).ifEmpty { "/" }}", copy = false, icon = Icons.Rounded.ArrowUpward, onClick = { onPath(d.parent) }) }
                sorted.forEach { e ->
                    row {
                        Column(if (e.dir) Modifier.clickable { onPath(e.path) } else Modifier) {
                            UiRow(e.name, copy = false, icon = if (e.dir) Icons.Rounded.Folder else Icons.Rounded.InsertDriveFile, value = bytesText(e.bytes), chevron = e.dir)
                            UiBar(e.bytes.toFloat() / biggest, Modifier.padding(start = UiTokens.margin, end = UiTokens.margin, bottom = UiTokens.gap))
                        }
                    }
                }
                if (!d.done) row { UiRow("Measuring", trailing = { UiSpinner() }) }
            }
            d.error?.let { UiNote(it, error = true) }
        }
    }
}

/** Two lines of a Glass row: a title and a grey detail. */
@Composable
private fun UiRowText(title: String, detail: String) {
    Text(title, style = UiTokens.body, color = uiPaletteOf().label)
    Text(detail, style = UiTokens.footnote, color = uiPaletteOf().secondary)
}

