package com.spizganed.mtty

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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings, mtty sync: the switch that runs the daemon, then what waits for an answer (a device that asks to pair, a folder
 * that a peer shares, an agent found on this phone), the devices, the folders with their repos, the agents and the conflicts.
 * The page reads the daemon every 2 s while it shows. The PC side is the mtty sync window (github.com/spizganed/mtty-sync).
 */
@Composable
internal fun MttySyncSettings() {
    val app = LocalContext.current.applicationContext as App
    val sync = app.mttySync
    val p = glassPaletteOf()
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
    val progress = remember { SyncProgress() }

    LaunchedEffect(on, tick) {
        if (!on) { status = null; return@LaunchedEffect }
        while (true) {
            val r = withContext(Dispatchers.IO) { sync.status() }
            r.onSuccess { progress.track(it); status = it; error = null; startError = null }.onFailure { if (!starting) error = it.message }
            delay(2000)
        }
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
    GlassGroup(footer = if (on) null else "Keeps your git repos, folders and agent data (memories, chats, skills) in sync with your PC. No cloud: the devices talk directly, on the LAN or Tailscale.") {
        row {
            GlassToggleRow(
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
    (startError ?: error)?.let { GlassNote(it, error = true) }
    if (!on) {
        GlassNote("On the PC: download mtty sync from github.com/spizganed/mtty-sync (Releases), start it, then pair it here.")
        return
    }
    if (s == null) { if (error == null) GlassNote("Starting…"); return }

    // What waits for an answer comes first: it is the one job of this page until it is empty.
    if (s.asks.isNotEmpty() || s.asked.isNotEmpty() || s.offers.isNotEmpty() || s.agentsNew.isNotEmpty()) {
        GlassGroup(header = "Waiting for you") {
            // The pairing code: the same on both devices. A device that only claims a name shows another code.
            s.asks.forEach { a ->
                row {
                    WaitRow(a.name, if (a.code.isNotEmpty()) "Asks to pair  ·  code ${a.code}. Pair only when the other device shows the same code." else "Asks to pair  ·  ${a.addr}") {
                        GlassButton("Reject") { act("pair-answer", "id" to a.id, "ok" to false) }
                        GlassButton("Pair", prominent = true) { act("pair-answer", "id" to a.id, "ok" to true) }
                    }
                }
            }
            s.asked.forEach { a ->
                row { WaitRow(a.name, "Waiting for it to accept  ·  code ${a.code}. Accept there only when it shows the same code.") {} }
            }
            s.offers.forEach { o ->
                row {
                    WaitRow(o.label, "${o.peerName} shares ${if (o.agent != null) "this agent's data" else "this folder"}. It goes to ${o.suggested}") {
                        GlassButton("Not Now") { act("folder-accept", "peer" to o.peer, "id" to o.id, "path" to "") }
                        GlassButton("Accept", prominent = true) { act("folder-accept", "peer" to o.peer, "id" to o.id, "path" to o.suggested) }
                    }
                }
            }
            // Found agents that do not sync: new ones and the ones turned off. A switch turns one on.
            (s.agentsNew + s.agentsOff).forEach { a ->
                row {
                    WaitRow(a.name, "Found at ${a.path}. Its memories, chats and skills can sync; its logins stay here.") {
                        GlassButton("Skip") { act("agent", "profile" to a.profile, "on" to false) }
                        GlassButton("Sync", prominent = true) { act("agent", "profile" to a.profile, "on" to true) }
                    }
                }
            }
        }
    }

    GlassGroup(header = "Devices", footer = if (s.peers.isEmpty() && s.nearby.isEmpty()) "Start mtty sync on the PC. It shows here when both are on the same network or tailnet." else null) {
        row { GlassRow(s.name, detail = "This phone  ·  ${s.id.take(13)}", icon = Icons.Rounded.PhoneAndroid, copy = false) }
        s.peers.forEach { d ->
            row {
                var menu by remember { mutableStateOf(false) }
                GlassRow(d.name, detail = if (d.online) "Online  ·  ${d.addr}" else "Offline", icon = Icons.Rounded.Computer, copy = false, trailing = {
                    StateDot(if (d.online) p.green else p.secondary)
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "More for ${d.name}", tint = p.secondary) }
                        DropdownMenu(menu, { menu = false }) {
                            GlassMenuItem("Remove", Icons.Rounded.Delete, destructive = true) { menu = false; act("peer-remove", "id" to d.id) }
                        }
                    }
                })
            }
        }
        s.nearby.forEach { n ->
            row { GlassRow(n.name, detail = "Nearby  ·  ${n.addr}", icon = Icons.Rounded.Computer, copy = false, trailing = { GlassButton("Pair", prominent = true) { act("pair", "id" to n.id, "addr" to n.addr) } }) }
        }
        row { GlassActionRow("Pair by Address", icon = Icons.Rounded.Link) { pairing = true } }
    }

    val plain = s.folders.filter { it.agent == null }
    GlassGroup(header = "Folders", footer = if (plain.isEmpty()) "Add your projects folder. Git repos inside it get one writer at a time: the others mirror it." else null) {
        plain.forEach { f -> row { FolderRow(f, s, progress.done(f)) { t, args -> act(t, *args) } } }
        row { GlassActionRow("Add a Folder", icon = Icons.Rounded.Add) { adding = true } }
    }

    val agents = s.folders.filter { it.agent != null }
    if (agents.isNotEmpty() || s.agentsNew.isNotEmpty() || s.agentsOff.isNotEmpty()) {
        GlassGroup(header = "Agents", footer = "Logins, keys and caches never sync. Paths inside the data follow each machine.") {
            agents.forEach { f ->
                row { GlassToggleRow(f.label, detail = "${stateText(f, progress.done(f))}  ·  ${plural(f.files, "file")}", checked = true) { act("agent", "profile" to f.agent!!, "on" to false) } }
            }
            s.agentsNew.forEach { a ->
                row { GlassToggleRow(a.name, detail = "Not synced", checked = false) { act("agent", "profile" to a.profile, "on" to true) } }
            }
        }
    }

    if (s.conflicts.isNotEmpty()) {
        GlassGroup(header = "Conflicts", footer = "Both devices changed these files at once. One version is in the folder; the other is saved.") {
            s.conflicts.forEach { c ->
                row {
                    var menu by remember { mutableStateOf(false) }
                    GlassRow(c.path.substringAfterLast('/'), detail = "${c.path}  ·  kept: ${c.keptBy}, saved: ${c.savedBy}", icon = Icons.Rounded.Warning, copy = false, trailing = {
                        Box {
                            GlassButton("Resolve") { menu = true }
                            DropdownMenu(menu, { menu = false }) {
                                GlassMenuItem("Keep This", Icons.Rounded.Folder) { menu = false; act("resolve", "id" to c.id, "keep" to "kept") }
                                GlassMenuItem("Use Saved", Icons.Rounded.Folder) { menu = false; act("resolve", "id" to c.id, "keep" to "saved") }
                                GlassMenuItem("Keep Both", Icons.Rounded.Add) { menu = false; act("resolve", "id" to c.id, "keep" to "both") }
                            }
                        }
                    })
                }
            }
        }
    }
    // Remote control: a paired PC opens the chats, files and terminals of mtty here (the mtty sync window, Phone).
    // Off by default: it gives that PC the same power as this app.
    GlassGroup(header = "Remote Control", footer = if (s.remote) "Your paired PCs can read and send chats, start agents and open files here." else "A paired PC can use the chats and files of mtty from its mtty sync window. Turn it on only for your own PCs.") {
        row { GlassToggleRow("Control from Paired PCs", checked = s.remote) { act("remote", "on" to it) } }
    }
    if (!s.git) GlassNote("Git is not installed in this Linux system: repos sync as plain folders.", error = true)
    GlassGroup {
        row { GlassExpandRow("Activity", null, showLog, { showLog = !showLog }) { LogBox(s.coloredLog(), Modifier.padding(GlassTokens.gap)) } }
    }

    if (pairing) {
        var addr by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pairing = false },
            title = { Text("Pair by Address") },
            text = { OutlinedTextField(addr, { addr = it.trim() }, Modifier.fillMaxWidth(), label = { Text("PC name or IP") }, placeholder = { Text("pc-name or 100.x.y.z") }, singleLine = true) },
            confirmButton = { TextButton({ act("pair-addr", "addr" to (if (':' in addr) addr else "$addr:8391")); pairing = false }, enabled = addr.isNotEmpty()) { Text("Pair") } },
            dismissButton = { TextButton({ pairing = false }) { Text("Cancel") } },
        )
    }
    if (adding) {
        var path by remember { mutableStateOf(s.projects) }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Add a Folder") },
            text = { OutlinedTextField(path, { path = it }, Modifier.fillMaxWidth(), label = { Text("Path in the Linux system") }, singleLine = true) },
            confirmButton = {
                TextButton({
                    val label = if (path.trimEnd('/') == s.projects.trimEnd('/')) "Projects" else path.trimEnd('/').substringAfterLast('/')
                    act("folder-add", "label" to label, "path" to path.trim()); adding = false
                }, enabled = path.startsWith("/")) { Text("Add") }
            },
            dismissButton = { TextButton({ adding = false }) { Text("Cancel") } },
        )
    }
}

/** An item that waits for an answer: the text on the full width, the buttons below it at the end. */
@Composable
private fun WaitRow(title: String, detail: String, buttons: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Column(Modifier.padding(bottom = GlassTokens.gap)) {
        GlassRow(title, detail = detail, copy = false, leading = { StateDot(glassPaletteOf().accent) })
        Row(Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp, Alignment.End), content = buttons)
    }
}

/** One synced folder: its state, then each git repo inside it with the device that writes there. */
@Composable
private fun FolderRow(f: SyncFolderState, s: SyncStatus, done: Float?, act: (String, Array<out Pair<String, Any>>) -> Unit) {
    val p = glassPaletteOf()
    var menu by remember { mutableStateOf(false) }
    Column {
        GlassRow(f.label, detail = "${stateText(f, done)}  ·  ${plural(f.files, "file")}, ${sizeText(f.bytes)}\n${f.path}", icon = Icons.Rounded.Folder, copy = false, trailing = {
            StateDot(stateColor(f))
            Box {
                IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "More for ${f.label}", tint = p.secondary) }
                DropdownMenu(menu, { menu = false }) {
                    GlassMenuItem(if (f.paused) "Resume" else "Pause", if (f.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause) { menu = false; act("folder-pause", arrayOf("id" to f.id, "paused" to !f.paused)) }
                    GlassMenuItem("Remove", Icons.Rounded.Delete, destructive = true) { menu = false; act("folder-remove", arrayOf("id" to f.id)) }
                }
            }
        })
        // While the folder syncs: a bar of the share that came (the same number as the text).
        androidx.compose.animation.AnimatedVisibility(done != null) {
            val shown by androidx.compose.animation.core.animateFloatAsState(done ?: 0f, GlassMotion.settle(), label = "syncBar")
            GlassBar(shown, Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin).padding(bottom = GlassTokens.gap), color = p.accent)
        }
        f.repos.forEach { r ->
            val mine = r.holder == s.id
            val who = when { r.holder.isEmpty() -> "nobody writes now"; mine -> "this phone writes here"; else -> "${r.holderName} writes here" }
            val wait = if (r.waiting > 0) "  ·  ${r.waiting} changes wait" else ""
            Row(Modifier.fillMaxWidth().padding(start = GlassTokens.margin + 36.dp, end = GlassTokens.margin, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.path.ifEmpty { "(the folder)" }, style = GlassTokens.body, color = p.label)
                    Text("${r.branch.ifEmpty { "no commit" }}  ·  $who$wait", style = GlassTokens.footnote, color = p.secondary)
                }
                if (!mine) GlassButton("Take Over") { act("lease-take", arrayOf("folder" to f.id, "repo" to r.path)) }
            }
        }
    }
}

/** The state of a folder; a sync names its share done ([done]) and what is left. */
private fun stateText(f: SyncFolderState, done: Float?) = when (f.state) {
    "idle" -> "Up to date"
    "syncing" -> if (done != null) "Syncing, ${(done * 100).toInt()} %  ·  ${sizeText(f.needBytes)} left" else "Syncing, ${f.need} to go"
    "paused" -> "Paused"
    "error" -> "Error: ${f.error}"
    else -> "Scanning"
}

@Composable
private fun stateColor(f: SyncFolderState): Color {
    val p = glassPaletteOf()
    return when (f.state) { "idle" -> p.green; "syncing" -> p.accent; "error" -> MaterialTheme.colorScheme.error; else -> p.secondary }
}

/** A state dot. The text next to it says the same, so color is never the only signal. */
@Composable
private fun StateDot(c: Color) = Box(Modifier.padding(end = 8.dp).size(8.dp).background(c, CircleShape))


private fun plural(n: Long, word: String) = if (n == 1L) "1 $word" else "$n ${word}s"
