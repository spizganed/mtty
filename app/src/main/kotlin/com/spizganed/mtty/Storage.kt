package com.spizganed.mtty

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
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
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

// Storage has three tabs on the Files screen (Files.kt): Files (Projects or Linux), Space and Cleanup. Every delete asks first.
/** The free space, then the folders of one place by size. A tap on a folder goes into it. */
@Composable
internal fun StorageOverview(mttyd: Mttyd) {
    val cs = MaterialTheme.colorScheme
    val context = androidx.compose.ui.platform.LocalContext.current
    val scan by mttyd.storage.scan.collectAsState()
    val path by mttyd.storage.overviewPath.collectAsState() // "" is the home folder of the Linux system
    LaunchedEffect(path) { mttyd.storage.scanFolder(path, fresh = false) }
    val disk = remember(scan?.done) { android.os.StatFs(context.filesDir.path) }
    // The safe cleans: mttyd names what each one removes. A tap asks first and says the size.
    val safe by mttyd.storage.safe.collectAsState()
    val cleaned by mttyd.storage.cleaned.collectAsState()
    var asking by remember { mutableStateOf<SafeClean?>(null) }
    LaunchedEffect(Unit) { mttyd.storage.scanSafe(); mttyd.storage.tmpCleanState() }
    val tmp by mttyd.storage.tmpClean.collectAsState()
    GlassOverview(scan, disk, safe, cleaned, onClean = { asking = it }, onPath = { mttyd.storage.overviewPath.value = it }, onScan = { mttyd.storage.scanFolder(path, fresh = true); mttyd.storage.scanSafe() },
        tmp = tmp, onTmpOff = { mttyd.storage.tmpCleanOff(it) }, onTmpNow = { mttyd.storage.tmpCleanNow() })
    asking?.let { c ->
        AlertDialog(
            onDismissRequest = { asking = null }, title = { Text("Clean ${c.label} (${bytesText(c.bytes)})?") },
            text = { Text("${c.detail} This cannot be undone.") },
            confirmButton = { GlassAlertButton("Clean", destructive = true) { mttyd.storage.clean(c.id); asking = null } },
            dismissButton = { GlassAlertButton("Cancel") { asking = null } },
        )
    }
}

/** The build caches. */
@Composable
internal fun StorageCleanup(mttyd: Mttyd) {
    val cs = MaterialTheme.colorScheme
    val context = androidx.compose.ui.platform.LocalContext.current
    val caches by mttyd.storage.caches.collectAsState()
    var deleting by remember { mutableStateOf<Pair<String, List<String>>?>(null) } // the question, the paths

    LaunchedEffect(Unit) { mttyd.storage.scanCaches() }
    GlassCleanup(caches, onAsk = { q, paths -> deleting = q to paths }, onScan = { mttyd.storage.scanCaches(fresh = true) })
    deleting?.let { (question, paths) -> DeleteAsk(question, onDelete = { mttyd.storage.delete(paths); deleting = null }, onCancel = { deleting = null }) }
}

/** The question before a delete. */
@Composable
private fun DeleteAsk(question: String, onDelete: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel, title = { Text(question) }, text = { Text("This cannot be undone.") },
        confirmButton = { GlassAlertButton("Delete", destructive = true, onClick = onDelete) },
        dismissButton = { GlassAlertButton("Cancel", onClick = onCancel) },
    )
}

/** The Space tab in the Glass style: the free space as a group with a bar, then the folders by size, each with a bar. */
@Composable
private fun GlassOverview(
    scan: StorageDir?, disk: android.os.StatFs, safe: SafeCleans?, cleaned: Pair<String, Long>?, onClean: (SafeClean) -> Unit,
    onPath: (String) -> Unit, onScan: () -> Unit, tmp: TmpClean?, onTmpOff: (Boolean) -> Unit, onTmpNow: () -> Unit,
) {
    GlassGroup(header = "Phone") {
        row {
            Column(Modifier.padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap)) {
                GlassRowText("${bytesText(disk.availableBytes)} free", "of ${bytesText(disk.totalBytes)}")
                Spacer(Modifier.height(8.dp))
                GlassBar(1f - disk.availableBytes.toFloat() / disk.totalBytes)
            }
        }
    }
    // The auto clean of /tmp (mttyd tmpclean.js): this Linux system never empties /tmp by a boot, so mttyd does it.
    GlassGroup(
        header = "Auto Clean",
        footer = "Every hour mtty removes what nothing used for 6 h in /tmp, and what is 1 h old when the last session closes. It also removes the session folders that Claude Code leaves, the logs of chats closed for a week, and the apt downloads. Open files and the folders of open chats stay.",
    ) {
        row { GlassToggleRow("Clean by Itself", detail = tmp?.last?.let { "Last: ${bytesText(it.bytes)}, ${it.count} ${if (it.count == 1) "item" else "items"}, ${ago(it.at)}" } ?: "Not run yet", checked = tmp?.off != true, busy = tmp == null) { onTmpOff(!it) } }
        row { if (tmp?.running == true) GlassRow("Cleaning", trailing = { GlassSpinner() }) else GlassActionRow("Clean Now", icon = Icons.Rounded.Delete, onClick = onTmpNow) }
    }
    // Safe to clean: each row names what goes, its size and the Clean button.
    GlassGroup(
        header = "Safe to Clean",
        footer = cleaned?.let { "Freed ${bytesText(it.second)}." } ?: "mtty finds these again each time. Each one asks first.",
    ) {
        if (safe == null) row { GlassRow("Looking for things to clean", trailing = { GlassSpinner() }) }
        else {
            if (safe.items.isEmpty() && safe.done) row { GlassRow("Nothing to clean", detail = "No pip cache, old Gradle log or old Claude Code temp folder.", icon = Icons.Rounded.Check) }
            safe.items.forEach { c ->
                row {
                    GlassInfoRow(
                        c.label, detail = c.detail, icon = Icons.Rounded.Delete, status = bytesText(c.bytes), facts = listOf("${c.count} ${if (c.count == 1) "item" else "items"}"),
                        actions = listOf(RowAction("Clean", Icons.Rounded.Delete) { onClean(c) }),
                    )
                }
            }
            if (!safe.done) row { GlassRow("Looking for more", trailing = { GlassSpinner() }) }
        }
    }
    val d = scan
    val done = d?.done == true
    val sorted = d?.entries.orEmpty().sortedByDescending { it.bytes }
    val biggest = sorted.firstOrNull()?.bytes?.coerceAtLeast(1L) ?: 1L
    // The folders come in as du measures them: grey rows first, then the rows fill in.
    if (d == null || (sorted.isEmpty() && !done)) { GlassSkeletonRows(5, "Measuring"); return }
    GlassGroup(header = d.path.let(::shortPath).let { "Folders in $it" }, footer = if (done) scannedText(d.at) else null) {
        if (d.parent != null) row { GlassRow("Parent folder", detail = shortPath(d.parent), icon = Icons.Rounded.Folder, chevron = true) { onPath(d.parent) } }
        sorted.forEach { e ->
            row {
                Column(Modifier.combinedClickableIf(e.dir) { onPath(e.path) }) {
                    GlassRow(e.name, copy = false, icon = if (e.dir) Icons.Rounded.Folder else Icons.Rounded.InsertDriveFile, value = bytesText(e.bytes), chevron = e.dir)
                    GlassBar(e.bytes.toFloat() / biggest, Modifier.padding(start = GlassTokens.margin, end = GlassTokens.margin, bottom = GlassTokens.gap))
                }
            }
        }
        row {
            if (done) GlassActionRow("Scan again", icon = androidx.compose.material.icons.Icons.Rounded.Refresh, onClick = onScan)
            else GlassRow("Measuring", trailing = { GlassSpinner() })
        }
    }
    d.error?.let { GlassNote(it, error = true) }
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
        if (c?.done == true) row { GlassActionRow("Scan again", icon = androidx.compose.material.icons.Icons.Rounded.Refresh, onClick = onScan) }
    }
    if (c == null) GlassSkeletonRows(4, "Caches")
    if (c != null && c.done && c.items.isNotEmpty()) {
        GlassButton("Delete all", Modifier.fillMaxWidth(), prominent = true) { onAsk("Delete all ${c.items.size} caches (${bytesText(total)})?", c.items.map { it.path }) }
        Spacer(Modifier.height(GlassTokens.margin))
        GlassGroup(header = "Caches") {
            c.items.forEach { item ->
                row {
                    GlassRow(item.label, copy = false, detail = item.project ?: shortPath(item.path), value = bytesText(item.bytes), trailing = {
                        GlassIconButton(Icons.Rounded.Delete, "Delete ${item.label}", { onAsk("Delete ${item.label} (${bytesText(item.bytes)})?\n${shortPath(item.path)}", listOf(item.path)) })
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
