package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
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

/** Bytes as "1.2 GB", "340 MB" or "12 KB". */
internal fun bytesText(b: Long): String = when {
    b >= 1_000_000_000 -> "%.1f GB".format(b / 1e9)
    b >= 1_000_000 -> "${b / 1_000_000} MB"
    b >= 1_000 -> "${b / 1_000} KB"
    else -> "$b B"
}

internal fun shortPath(p: String) = p.replace(Regex("^/root(?=/|$)"), "~")

/** One row of Cleanup: what one tick deletes. [risk]: why it is not ticked from the start, in a few words. */
internal data class CleanGroup(
    val key: String, val title: String, val bytes: Long, val count: Int, val risk: String? = null, val detail: String? = null,
    /** What goes to mttyd: the id of a safe clean, or folders. */
    val id: String? = null, val paths: List<String> = emptyList(),
    /** The single files that [id] deletes, for the question before it. */
    val files: List<String> = emptyList(),
)

/** The folders of the build caches that a safe clean of mttyd empties too: each shows once. */
private val SAME_FOLDER = mapOf("pip" to "/.cache/pip", "gradle-caches" to "/.gradle/caches")

/**
 * The groups of Cleanup, biggest first: each safe clean of mttyd, and the build caches by their name. A cache of a project and a
 * download that takes long to get again are not ticked from the start.
 */
internal fun cleanGroups(safe: List<SafeClean>, caches: List<CacheItem>): List<CleanGroup> {
    val cleans = safe.map { CleanGroup("safe:${it.id}", it.label, it.bytes, it.count, risk = "Downloads again".takeIf { _ -> it.id == "gradle-caches" }, id = it.id, files = it.paths) }
    val twice = safe.mapNotNull { SAME_FOLDER[it.id] }
    val builds = caches.filter { c -> twice.none { c.path.endsWith(it) } }.groupBy { it.label to (it.project != null) }.map { (key, items) ->
        val (label, inProject) = key
        CleanGroup(
            "cache:$label:$inProject", label, items.sumOf { it.bytes }, items.size,
            risk = if (inProject) "Needs a rebuild" else "Downloads again",
            detail = items.mapNotNull { it.project?.ifEmpty { null } }.distinct().joinToString().ifEmpty { null },
            paths = items.map { it.path },
        )
    }
    return (cleans + builds).sortedByDescending { it.bytes }
}

/**
 * Cleanup: how much can go as one large number, the groups with their size and a tick, and one button. mttyd lists first;
 * only what is ticked is deleted. Under it the auto clean of /tmp.
 */
@Composable
internal fun StorageSpace(mttyd: Mttyd) {
    val p = uiPaletteOf()
    val context = androidx.compose.ui.platform.LocalContext.current
    val safe by mttyd.storage.safe.collectAsState()
    val caches by mttyd.storage.caches.collectAsState()
    val cleaned by mttyd.storage.cleaned.collectAsState()
    val connected by mttyd.connected.collectAsState()
    val disk = remember(cleaned, caches) { android.os.StatFs(context.filesDir.path) }
    val tmp by mttyd.storage.tmpClean.collectAsState()
    // The ticks that the user changed, by group.
    var ticks by remember { mutableStateOf(emptyMap<String, Boolean>()) }
    // The ids and folders of a clean that runs, and how many it had.
    var pending by remember { mutableStateOf(emptySet<String>()) }
    var total by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        mttyd.storage.cleaned.value = null
        mttyd.storage.scanSafe(); mttyd.storage.tmpCleanState()
        // At each open: the client keeps the first list for ever, and a scan that lost the link never ends. mttyd keeps the sizes.
        mttyd.send("storage-caches")
    }
    // A clean is done when its group left the list. A list that is still filling says nothing about a safe clean.
    LaunchedEffect(safe, caches) {
        val left = safe?.let { s -> pending.filterTo(mutableSetOf()) { k -> s.items.any { it.id == k } } }.orEmpty()
        val folders = caches?.items.orEmpty().mapTo(mutableSetOf()) { it.path }
        pending = pending.filterTo(mutableSetOf()) { k -> if (k.startsWith("/")) k in folders else k in left || safe?.done != true && cleaned?.first != k }
    }
    LaunchedEffect(Unit) { mttyd.events.collect { if (it is Event.Failed && pending.isNotEmpty()) { error = it.error; pending = emptySet() } } }
    LaunchedEffect(connected) { if (!connected) pending = emptySet() }

    val groups = cleanGroups(safe?.items.orEmpty(), caches?.items.orEmpty())
    fun ticked(g: CleanGroup) = ticks[g.key] ?: (g.risk == null)
    val picked = groups.filter(::ticked)
    val bytes = picked.sumOf { it.bytes }
    val looking = safe?.done != true || caches?.done != true
    val busy = pending.isNotEmpty()
    val freed = cleaned?.second?.takeIf { !busy }

    Column(Modifier.fillMaxWidth().padding(vertical = Space.xl), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        UiSwapText(bytesText(freed ?: bytes), UiTokens.bigNumber, p.label)
        Text(
            when { busy -> "Cleaning…"; freed != null -> "Freed"; looking -> "Scanning…"; groups.isEmpty() -> "Nothing to clean"; else -> "${bytesText(disk.availableBytes)} free now" },
            style = UiTokens.footnote, color = p.secondary,
        )
        UiReveal(busy) { UiBar(if (total == 0) 0f else 1f - pending.size.toFloat() / total, Modifier.padding(horizontal = UiTokens.margin), color = p.accent) }
    }
    error?.let { UiNote(it, error = true) }
    if (groups.isNotEmpty()) {
        UiGroup {
            groups.forEach { g ->
                row {
                    val on = ticked(g)
                    UiRow(
                        g.title, copy = false, enabled = !busy, detailLines = 1,
                        detail = listOfNotNull(g.risk, g.detail).joinToString(" · ").ifEmpty { null },
                        trailing = {
                            // Empty folders and files have no size to speak of: their number.
                            Text(if (g.id == "empty") "${g.count}" else bytesText(g.bytes), style = UiTokens.subhead, color = p.secondary)
                            Spacer(Modifier.width(Space.sm))
                            Icon(if (on) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, if (on) "Ticked" else "Not ticked", Modifier.size(UiTokens.rowIcon), tint = if (on) p.accent else p.secondary)
                        },
                    ) { ticks = ticks + (g.key to !on) }
                }
            }
        }
        UiButton("Clean", Modifier.fillMaxWidth().padding(bottom = UiTokens.gap), destructive = true, enabled = picked.isNotEmpty() && !busy && !looking) { asking = true }
    }

    // The auto clean of /tmp (mttyd tmpclean.js): this Linux system never empties /tmp by a boot, so mttyd does it.
    UiGroup {
        row {
            UiToggleRow(
                "Auto Clean Temp Files", checked = tmp?.off != true, busy = tmp == null || tmp?.running == true,
                detail = tmp?.last?.let { "Last: ${bytesText(it.bytes)} ${ago(it.at)}" },
                info = "Every hour, mtty deletes temporary files that did not change for some hours, and leftovers of old installs. Chats stay. Files in use stay.",
            ) { mttyd.storage.tmpCleanOff(!it) }
        }
    }

    if (asking) AlertDialog(
        onDismissRequest = { asking = false }, title = { Text("Delete ${bytesText(bytes)}?") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("${picked.joinToString("\n") { it.title }}\nCannot be undone.")
                val files = picked.flatMap { it.files }
                if (files.isNotEmpty()) Text(files.joinToString("\n", transform = ::shortPath), Modifier.padding(top = Space.sm), style = UiTokens.caption1, color = p.secondary)
            }
        },
        confirmButton = {
            UiAlertButton("Delete", destructive = true) {
                asking = false; error = null; mttyd.storage.cleaned.value = null
                pending = picked.flatMapTo(mutableSetOf()) { g -> g.paths + listOfNotNull(g.id) }
                total = pending.size
                picked.forEach { g -> g.id?.let(mttyd.storage::clean); mttyd.storage.delete(g.paths) }
            }
        },
        dismissButton = { UiAlertButton("Cancel") { asking = false } },
    )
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

