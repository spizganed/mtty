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

import androidx.compose.material.icons.rounded.Sync
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings, Files and backup, mtty sync: the switch that runs the daemon, then what waits for an answer (a device that asks to pair, a folder
 * that a peer shares, an agent found on this phone), the devices, the folders with their repos, the agents and the conflicts.
 * The page reads the daemon every 2 s while it shows. The PC side is the mtty sync window (github.com/spizganed/mtty-sync).
 */
@Composable
internal fun MttySyncSettings() {
    val app = LocalContext.current.applicationContext as App
    val sync = app.mttySync
    val p = uiPaletteOf()
    val scope = rememberCoroutineScope()
    val distro by app.userland.installed.collectAsState()
    var on by remember { mutableStateOf(sync.wanted) }
    var starting by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<SyncStatus?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var startError by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableStateOf(0) }
    var pairing by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<SyncAsk?>(null) }
    val progress = remember { SyncProgress() }

    PollWhileResumed(on, tick, everyMs = 2000) {
        if (!on) status = null
        else withContext(Dispatchers.IO) { sync.status() }
            .onSuccess { progress.track(it); status = it; error = null; startError = null }.onFailure { if (!starting) error = it.message }
    }
    fun turn(v: Boolean) {
        on = v; sync.wanted = v; error = null; startError = null
        scope.launch {
            starting = v
            startError = withContext(Dispatchers.IO) { if (v) sync.start() else { sync.stop(); null } }
            starting = false
            tick++
        }
    }
    fun act(t: String, vararg f: Pair<String, Any>) = scope.launch {
        withContext(Dispatchers.IO) { sync.act(t, *f) }.onFailure { error = it.message }
        status = withContext(Dispatchers.IO) { sync.status().getOrNull() } ?: status
    }

    val s = status
    UiGroup(footer = if (on) null else "Keeps your git repos, folders and agent data (memories, chats, skills) in sync with your PC. No cloud: the devices talk directly, on the LAN or Tailscale.") {
        row {
            UiToggleRow(
                "mtty sync",
                detail = when {
                    distro == null -> "Install a Linux system first."
                    starting -> "Starting…"
                    on && s != null -> "${s.name}  ·  ${s.peers.count { it.online }} of ${s.peers.size} devices online"
                    on -> "Not running"
                    else -> "Off"
                },
                checked = on, busy = starting || distro == null, icon = androidx.compose.material.icons.Icons.Rounded.Sync,
            ) { turn(it) }
        }
    }
    MobileDataRow()
    (startError ?: error)?.let { UiNote(it, error = true) }
    if (!on) {
        UiNote("On the PC: download mtty sync from github.com/spizganed/mtty-sync (Releases), start it, then pair it here.")
        return
    }
    if (s == null) { if (error == null) UiSkeletonRows(); return }

    // What waits for an answer comes first: it is the one job of this page until it is empty.
    if (s.asks.isNotEmpty() || s.asked.isNotEmpty() || s.offers.isNotEmpty() || s.agentsNew.isNotEmpty()) {
        UiGroup(header = "Waiting for you") {
            // The pairing code: the same on both devices. A device that only claims a name shows another code.
            s.asks.forEach { a ->
                row {
                    WaitRow(a.name, if (a.code.isNotEmpty()) "Asks to pair  ·  code ${a.code}. Pair only when the other device shows the same code." else "Asks to pair  ·  ${a.addr}") {
                        UiButton("Reject", small = true) { act("pair-answer", "id" to a.id, "ok" to false) }
                        UiButton("Pair", prominent = true, small = true) { act("pair-answer", "id" to a.id, "ok" to true) }
                    }
                }
            }
            s.asked.forEach { a ->
                row { WaitRow(a.name, "Waiting for it to accept  ·  code ${a.code}. Accept there only when it shows the same code.") {} }
            }
            s.offers.forEach { o ->
                row {
                    WaitRow(o.label, "${o.peerName} shares ${if (o.agent != null) "this agent's data" else "this folder"}. It goes to ${o.suggested}") {
                        UiButton("Not Now", small = true) { act("folder-accept", "peer" to o.peer, "id" to o.id, "path" to "") }
                        UiButton("Accept", prominent = true, small = true) { act("folder-accept", "peer" to o.peer, "id" to o.id, "path" to o.suggested) }
                    }
                }
            }
            // Found agents that do not sync: new ones and the ones turned off. A switch turns one on.
            (s.agentsNew + s.agentsOff).forEach { a ->
                row {
                    WaitRow(a.name, "Found at ${a.path}. Its memories, chats and skills can sync; its logins stay here.") {
                        UiButton("Skip", small = true) { act("agent", "profile" to a.profile, "on" to false) }
                        UiButton("Sync", prominent = true, small = true) { act("agent", "profile" to a.profile, "on" to true) }
                    }
                }
            }
        }
    }

    UiGroup(header = "Devices", footer = if (s.peers.isEmpty() && s.nearby.isEmpty()) "Start mtty sync on the PC. It shows here when both are on the same network or tailnet." else null) {
        row { UiRow(s.name, detail = "This phone  ·  ${s.id.take(13)}", icon = Icons.Rounded.PhoneAndroid, copy = false) }
        s.peers.forEach { d ->
            row {
                UiInfoRow(
                    d.name, detail = if (d.online) d.addr else null, icon = Icons.Rounded.Computer,
                    status = if (d.online) "Online" else "Offline", tone = if (d.online) PillTone.Good else PillTone.Neutral,
                    menu = listOf(RowAction("Remove", Icons.Rounded.Delete, destructive = true) {
                        ask = SyncAsk("Remove ${d.name}?", "It stops syncing with this phone. To sync again, pair it again.", "Remove") { act("peer-remove", "id" to d.id) }
                    }),
                )
            }
        }
        s.nearby.forEach { n ->
            row { UiRow(n.name, detail = "Nearby  ·  ${n.addr}", icon = Icons.Rounded.Computer, copy = false, trailing = { UiButton("Pair", prominent = true, small = true) { act("pair", "id" to n.id, "addr" to n.addr) } }) }
        }
        row { UiActionRow("Pair by Address", icon = Icons.Rounded.Link) { pairing = true } }
    }

    val plain = s.folders.filter { it.agent == null }
    UiGroup(header = "Folders", footer = if (plain.isEmpty()) "Add your projects folder. Git repos inside it get one writer at a time: the others mirror it." else null) {
        plain.forEach { f -> row { FolderRow(f, s, progress.done(f)) { t, args ->
            if (t == "folder-remove") ask = SyncAsk("Remove ${f.label}?", "mtty sync stops syncing this folder. To sync it again, add it again.", "Remove") { act(t, *args) }
            else act(t, *args)
        } } }
        row { UiActionRow("Add a Folder", icon = Icons.Rounded.Add) { adding = true } }
    }

    val agents = s.folders.filter { it.agent != null }
    if (agents.isNotEmpty() || s.agentsNew.isNotEmpty() || s.agentsOff.isNotEmpty()) {
        UiGroup(header = "Agents", footer = "Logins, keys and caches never sync. Paths inside the data follow each machine.") {
            agents.forEach { f ->
                row { UiToggleRow(f.label, detail = "${stateText(f, progress.done(f))}  ·  ${plural(f.files, "file")}", checked = true) { act("agent", "profile" to f.agent!!, "on" to false) } }
            }
            s.agentsNew.forEach { a ->
                row { UiToggleRow(a.name, detail = "Not synced", checked = false) { act("agent", "profile" to a.profile, "on" to true) } }
            }
        }
    }

    if (s.conflicts.isNotEmpty()) {
        UiGroup(header = "Conflicts", footer = "Both devices changed these files at once. One version is in the folder; the other is saved.") {
            s.conflicts.forEach { c ->
                row {
                    var menu by remember { mutableStateOf(false) }
                    UiRow(c.path.substringAfterLast('/'), detail = "${c.path}  ·  kept: ${c.keptBy}, saved: ${c.savedBy}", icon = Icons.Rounded.Warning, copy = false, trailing = {
                        Box {
                            UiButton("Resolve", small = true) { menu = true }
                            UiDropdownMenu(menu, { menu = false }) {
                                UiMenuItem("Keep This", Icons.Rounded.Folder) {
                                    menu = false
                                    ask = SyncAsk("Keep This Version?", "You may not get the saved version of ${c.path.substringAfterLast('/')} back.", "Keep This") { act("resolve", "id" to c.id, "keep" to "kept") }
                                }
                                UiMenuItem("Use Saved", Icons.Rounded.Folder) {
                                    menu = false
                                    ask = SyncAsk("Use the Saved Version?", "It replaces ${c.path.substringAfterLast('/')} in the folder. You may not get that version back.", "Use Saved") { act("resolve", "id" to c.id, "keep" to "saved") }
                                }
                                UiMenuItem("Keep Both", Icons.Rounded.Add) { menu = false; act("resolve", "id" to c.id, "keep" to "both") }
                            }
                        }
                    })
                }
            }
        }
    }
    // Remote control: a paired PC opens the chats, files and terminals of mtty here (the mtty sync window, Phone).
    // Off by default: it gives that PC the same power as this app.
    UiGroup(header = "Remote Control", footer = if (s.remote) "Your paired PCs can read and send chats, start agents and open files here." else "A paired PC can use the chats and files of mtty from its mtty sync window. Turn it on only for your own PCs.") {
        row { UiToggleRow("Control from Paired PCs", checked = s.remote) { act("remote", "on" to it) } }
    }
    if (!s.git) UiNote("Git is not installed in this Linux system: repos sync as plain folders.", error = true)
    UiGroup {
        row { UiExpandRow("Activity", null, showLog, { showLog = !showLog }) { LogBox(s.coloredLog(), Modifier.padding(UiTokens.gap)) } }
    }

    ask?.let { a ->
        AlertDialog(
            onDismissRequest = { ask = null }, title = { Text(a.title) }, text = { Text(a.text) },
            confirmButton = { UiAlertButton(a.button, destructive = true) { ask = null; a.run() } },
            dismissButton = { UiAlertButton("Cancel") { ask = null } },
        )
    }
    if (pairing) {
        var addr by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pairing = false },
            title = { Text("Pair by Address") },
            text = { UiField(addr, { addr = it.trim() }, Modifier.fillMaxWidth(), label = { Text("PC name or IP") }, placeholder = { Text("pc-name or 100.x.y.z") }, singleLine = true) },
            confirmButton = { UiAlertButton("Pair", main = true, enabled = addr.isNotEmpty()) { act("pair-addr", "addr" to (if (':' in addr) addr else "$addr:8391")); pairing = false } },
            dismissButton = { UiAlertButton("Cancel") { pairing = false } },
        )
    }
    if (adding) {
        var path by remember { mutableStateOf(s.projects) }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Add a Folder") },
            text = { UiField(path, { path = it }, Modifier.fillMaxWidth(), label = { Text("Path in the Linux system") }, singleLine = true) },
            confirmButton = {
                UiAlertButton("Add", main = true, enabled = path.startsWith("/")) {
                    val label = if (path.trimEnd('/') == s.projects.trimEnd('/')) "Projects" else path.trimEnd('/').substringAfterLast('/')
                    act("folder-add", "label" to label, "path" to path.trim()); adding = false
                }
            },
            dismissButton = { UiAlertButton("Cancel") { adding = false } },
        )
    }
}

/** A question before an action that drops something. */
private class SyncAsk(val title: String, val text: String, val button: String, val run: () -> Unit)

/** An item that waits for an answer: the text on the full width, the buttons below it at the end. */
@Composable
private fun WaitRow(title: String, detail: String, buttons: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Column(Modifier.padding(bottom = UiTokens.gap)) {
        UiRow(title, detail = detail, copy = false, leading = { StateDot(uiPaletteOf().accent) })
        Row(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp, Alignment.End), content = buttons)
    }
}

/** One synced folder: its state, then each git repo inside it with the device that writes there. */
@Composable
private fun FolderRow(f: SyncFolderState, s: SyncStatus, done: Float?, act: (String, Array<out Pair<String, Any>>) -> Unit) {
    val p = uiPaletteOf()
    Column {
        UiInfoRow(
            f.label, icon = Icons.Rounded.Folder, detail = "${plural(f.files, "file")}, ${sizeText(f.bytes)}\n${f.path}",
            status = statePill(f, done), tone = stateTone(f), facts = listOfNotNull(stateText(f, done).takeIf { f.state == "syncing" }),
            error = f.error.takeIf { f.state == "error" && it.isNotBlank() },
            menu = listOf(
                RowAction(if (f.paused) "Resume" else "Pause", if (f.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause) { act("folder-pause", arrayOf("id" to f.id, "paused" to !f.paused)) },
                RowAction("Remove", Icons.Rounded.Delete, destructive = true) { act("folder-remove", arrayOf("id" to f.id)) },
            ),
        )
        // While the folder syncs: a bar of the share that came (the same number as the text).
        UiReveal(done != null) {
            val shown by androidx.compose.animation.core.animateFloatAsState(done ?: 0f, UiMotion.settle(), label = "syncBar")
            UiBar(shown, Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin).padding(bottom = UiTokens.gap), color = p.accent)
        }
        f.repos.forEach { r ->
            val mine = r.holder == s.id
            val who = when { r.holder.isEmpty() -> "nobody writes now"; mine -> "this phone writes here"; else -> "${r.holderName} writes here" }
            val wait = if (r.waiting > 0) "  ·  ${r.waiting} changes wait" else ""
            // The repo rows sit in line with the text of the folder row.
            UiRow(
                r.path.ifEmpty { "(the folder)" }, detail = "${r.branch.ifEmpty { "no commit" }}  ·  $who$wait", copy = false,
                leading = { Spacer(Modifier.size(UiTokens.rowIcon)) },
                trailing = if (mine) null else ({ UiButton("Take Over", small = true) { act("lease-take", arrayOf("folder" to f.id, "repo" to r.path)) } }),
            )
        }
    }
}

/** The short state of a folder for its pill. */
private fun statePill(f: SyncFolderState, done: Float?) = when (f.state) {
    "idle" -> "Up to date"
    "syncing" -> if (done != null) "Syncing ${(done * 100).toInt()} %" else "Syncing"
    "paused" -> "Paused"
    "error" -> "Error"
    else -> "Scanning"
}

private fun stateTone(f: SyncFolderState) = when (f.state) { "idle" -> PillTone.Good; "syncing" -> PillTone.Act; "error" -> PillTone.Bad; else -> PillTone.Neutral }

/** The state of a folder; a sync names its share done ([done]) and what is left. */
private fun stateText(f: SyncFolderState, done: Float?) = when (f.state) {
    "idle" -> "Up to date"
    "syncing" -> if (done != null) "Syncing, ${(done * 100).toInt()} %  ·  ${sizeText(f.needBytes)} left" else "Syncing, ${f.need} to go"
    "paused" -> "Paused"
    "error" -> "Error: ${f.error}"
    else -> "Scanning"
}

/** A state dot. The text next to it says the same, so color is never the only signal. */
@Composable
private fun StateDot(c: Color) = Box(Modifier.padding(end = 8.dp).size(8.dp).background(c, CircleShape))


private fun plural(n: Long, word: String) = if (n == 1L) "1 $word" else "$n ${word}s"
