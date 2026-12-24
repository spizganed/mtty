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

internal fun shortPath(p: String) = p.replace(Regex("^/root(?=/|$)"), "~")

/** A question before a clean or a delete: the title names what goes and its size. */
private class CleanAsk(val title: String, val detail: String, val go: () -> Unit)

/** One thing to clean in the Clean Up group: a safe clean of mttyd or a build cache. */
private class CleanItem(val label: String, val detail: String, val bytes: Long, val ask: CleanAsk)

/**
 * The Space part: the free space of the phone, what is safe to clean (the safe cleans and the build caches in one list, biggest
 * first), and the auto clean.
 */
@Composable
internal fun StorageSpace(mttyd: Mttyd) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val safe by mttyd.storage.safe.collectAsState()
    val caches by mttyd.storage.caches.collectAsState()
    val cleaned by mttyd.storage.cleaned.collectAsState()
    val disk = remember(cleaned, caches) { android.os.StatFs(context.filesDir.path) }
    val tmp by mttyd.storage.tmpClean.collectAsState()
    LaunchedEffect(Unit) {
        mttyd.storage.scanSafe(); mttyd.storage.tmpCleanState()
        // At each open: the client keeps the first list for ever, and a scan that lost the link never ends. mttyd keeps the sizes.
        mttyd.send("storage-caches")
    }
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

    asking?.let { a ->
        AlertDialog(
            onDismissRequest = { asking = null }, title = { Text(a.title) }, text = { Text("${a.detail}\nThis cannot be undone.") },
            confirmButton = { UiAlertButton("Clean", destructive = true) { mttyd.storage.cleaned.value = null; a.go(); asking = null } },
            dismissButton = { UiAlertButton("Cancel") { asking = null } },
        )
    }
}

/** Two lines of a Glass row: a title and a grey detail. */
@Composable
private fun UiRowText(title: String, detail: String) {
    Text(title, style = UiTokens.body, color = uiPaletteOf().label)
    Text(detail, style = UiTokens.footnote, color = uiPaletteOf().secondary)
}


/** How long ago [at] was: "now", "5 min ago", "3 h ago", "2 d ago". */
internal fun ago(at: Long): String {
    val min = (System.currentTimeMillis() - at) / 60_000
    return when {
        min < 1 -> "now"
        min < 60 -> "$min min ago"
        min < 60 * 24 -> "${min / 60} h ago"
        else -> "${min / (60 * 24)} d ago"
    }
}

