package com.spizganed.mtty

import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** The REST API of Syncthing in the Linux system. The key comes from its config.xml. */
class SyncApi(private val config: File) {
    private fun key() = config.takeIf { it.exists() }?.readText()?.let { Regex("<apikey>([^<]+)</apikey>").find(it)?.groupValues?.get(1) }

    /** Sends one request. Returns the body, or throws. */
    fun call(method: String, path: String, body: String? = null): String {
        val k = key() ?: error("Syncthing has no config yet.")
        val c = URL("http://127.0.0.1:$SYNC_PORT/rest/$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.setRequestProperty("X-API-Key", k)
        c.connectTimeout = 2000; c.readTimeout = 5000
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        if (c.responseCode >= 400) error(c.errorStream?.bufferedReader()?.readText()?.trim()?.ifEmpty { null } ?: "Syncthing answered ${c.responseCode}.")
        return c.inputStream.bufferedReader().readText()
    }

    fun obj(path: String) = JSONObject(call("GET", path))

    /** The device ID of this Syncthing. system/status can hang for many seconds: every answer has the ID in a header. */
    fun myId(): String {
        val k = key() ?: error("Syncthing has no config yet.")
        val c = URL("http://127.0.0.1:$SYNC_PORT/rest/system/ping").openConnection() as HttpURLConnection
        c.setRequestProperty("X-API-Key", k)
        c.connectTimeout = 2000; c.readTimeout = 5000
        if (c.responseCode >= 400) error("Syncthing answered ${c.responseCode}.")
        return c.getHeaderField("X-Syncthing-Id")?.takeIf { it.isNotBlank() } ?: error("Syncthing sent no device ID.")
    }
    fun arr(path: String) = JSONArray(call("GET", path))
}

data class SyncDevice(val id: String, val name: String, val connected: Boolean, val lastSeen: String?)
data class SyncFolder(
    val id: String, val label: String, val path: String, val devices: List<String>, val paused: Boolean,
    val state: String, val completion: Double, val errors: Int,
)
/** A computer that asks to connect, or a folder that a computer offers. */
data class PendingDevice(val id: String, val name: String)
data class PendingFolder(val id: String, val label: String, val from: String, val fromName: String)

data class SyncView(
    val me: String, val devices: List<SyncDevice>, val folders: List<SyncFolder>,
    val pendingDevices: List<PendingDevice>, val pendingFolders: List<PendingFolder>,
)

/** A Syncthing id or folder name inside a URL. */
private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

/** Reads everything the screen shows in one go. */
private fun readSync(api: SyncApi): SyncView {
    val me = api.myId()
    val conns = api.obj("system/connections").getJSONObject("connections")
    val stats = runCatching { api.obj("stats/device") }.getOrNull()
    val devices = api.arr("config/devices").objects().filter { it.getString("deviceID") != me }.map { d ->
        val id = d.getString("deviceID")
        SyncDevice(
            id, d.optString("name").ifEmpty { id.take(7) },
            conns.optJSONObject(id)?.optBoolean("connected") == true,
            stats?.optJSONObject(id)?.optString("lastSeen")?.takeIf { !it.startsWith("1970") },
        )
    }
    val folders = api.arr("config/folders").objects().map { f ->
        val id = f.getString("id")
        val q = enc(id) // a folder id is free text
        val st = runCatching { api.obj("db/status?folder=$q") }.getOrNull()
        val done = runCatching { api.obj("db/completion?folder=$q").optDouble("completion", 100.0) }.getOrDefault(100.0)
        SyncFolder(
            id, f.optString("label").ifEmpty { id }, f.getString("path"),
            f.getJSONArray("devices").objects().map { it.getString("deviceID") }.filter { it != me },
            f.optBoolean("paused"), st?.optString("state").orEmpty(), done, st?.optInt("errors") ?: 0,
        )
    }
    val pd = runCatching { api.obj("cluster/pending/devices") }.getOrNull()
    val pendingDevices = pd?.keys()?.asSequence()?.map { id -> PendingDevice(id, pd.getJSONObject(id).optString("name").ifEmpty { id.take(7) }) }?.toList().orEmpty()
    val pf = runCatching { api.obj("cluster/pending/folders") }.getOrNull()
    val names = devices.associate { it.id to it.name }
    val pendingFolders = pf?.keys()?.asSequence()?.flatMap { fid ->
        val by = pf.getJSONObject(fid).getJSONObject("offeredBy")
        by.keys().asSequence().map { dev -> PendingFolder(fid, by.getJSONObject(dev).optString("label").ifEmpty { fid }, dev, names[dev] ?: dev.take(7)) }
    }?.filter { p -> folders.none { it.id == p.id } }?.toList().orEmpty()
    return SyncView(me, devices, folders, pendingDevices, pendingFolders)
}

/** "2026-10-28T20:25:53+01:00" as "3 d ago". */
private fun seenAgo(iso: String): String = runCatching { ago(java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()) }.getOrDefault(iso)

/**
 * Syncthing without its web page: folders with their state, computers with their connection, offers to accept,
 * and Add computer. Polls every 3 s while it shows.
 */
@Composable
fun SyncPanel(api: SyncApi) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var view by remember { mutableStateOf<SyncView?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableStateOf(0) }
    var adding by remember { mutableStateOf<PendingDevice?>(null) }
    var accepting by remember { mutableStateOf<PendingFolder?>(null) }
    var sharing by remember { mutableStateOf<SyncFolder?>(null) }
    var removing by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    LaunchedEffect(tick) {
        while (true) {
            withContext(Dispatchers.IO) { runCatching { readSync(api) } }
                .onSuccess { view = it; error = null }.onFailure { error = it.message }
            delay(3000)
        }
    }
    /** Runs a change, then reads again at once. */
    fun act(block: () -> Unit) = scope.launch {
        withContext(Dispatchers.IO) { runCatching(block) }.onFailure { error = it.message }
        tick++
    }

    val v = view ?: run {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            if (error == null) GlassSpinner()
            Text(error ?: "Connecting to Syncthing…", style = GlassTokens.footnote, color = if (error != null) cs.error else glassPaletteOf().secondary)
        }
        return
    }
    GlassReveal(error != null) { Text(error.orEmpty(), Modifier.padding(vertical = Space.xs), style = GlassTokens.footnote, color = cs.error) }
    val names = v.devices.associate { it.id to it.name }

    // Offers first: they wait for the user.
    // An offer fades in, and the block moves smoothly when one comes or goes.
    Column(Modifier.fillMaxWidth().animateContentSize(GlassMotion.settle())) {
        v.pendingDevices.forEach { p ->
            GlassEnter {
                OfferCard("${p.name} wants to connect", p.id) {
                    GlassButton("Ignore") { act { api.call("DELETE", "cluster/pending/devices?device=${enc(p.id)}") } }
                    GlassButton("Add", prominent = true) { adding = p }
                }
            }
        }
        v.pendingFolders.forEach { p ->
            GlassEnter {
                OfferCard("${p.fromName} shares \"${p.label}\"", "Folder ID: ${p.id}") {
                    GlassButton("Ignore") { act { api.call("DELETE", "cluster/pending/folders?folder=${enc(p.id)}&device=${enc(p.from)}") } }
                    GlassButton("Accept", prominent = true) { accepting = p }
                }
            }
        }
    }

    GlassGroup(header = "Folders", footer = if (v.folders.isEmpty()) "No folder yet. A computer offers a folder; the offer shows above." else null) {
        v.folders.forEach { f ->
            row {
                val state = when {
                    f.paused -> "Paused"
                    f.errors > 0 -> "${f.errors} errors"
                    f.state == "syncing" || f.state == "sync-preparing" -> "Syncing ${f.completion.toInt()} %"
                    f.state == "scanning" -> "Scanning"
                    f.completion < 100 -> "Behind: ${f.completion.toInt()} %"
                    else -> "Up to date"
                }
                SyncMenuRow(
                    f.label, Icons.Rounded.Folder,
                    listOf(state, f.path.replace(Regex("^/root"), "~"), f.devices.joinToString(", ") { names[it] ?: it.take(7) }.ifEmpty { "Not shared yet" }).joinToString(" · "),
                    bad = f.errors > 0,
                    menu = listOf(
                        Triple(if (f.paused) "Resume" else "Pause", if (f.paused) androidx.compose.material.icons.Icons.Rounded.PlayArrow else androidx.compose.material.icons.Icons.Rounded.Pause) { act { api.call("PATCH", "config/folders/${enc(f.id)}", JSONObject().put("paused", !f.paused).toString()) } },
                        Triple("Scan Now", androidx.compose.material.icons.Icons.Rounded.Refresh) { act { api.call("POST", "db/scan?folder=${enc(f.id)}") } },
                        Triple("Share With…", androidx.compose.material.icons.Icons.Rounded.Share) { sharing = f },
                        Triple("Remove", androidx.compose.material.icons.Icons.Rounded.Delete) { removing = "Stop syncing \"${f.label}\"? The files stay on the phone." to { act { api.call("DELETE", "config/folders/${enc(f.id)}") } } },
                    ),
                )
            }
        }
    }
    GlassGroup(header = "Computers") {
        v.devices.forEach { d ->
            row {
                SyncMenuRow(
                    d.name, Icons.Rounded.Computer,
                    (if (d.connected) "Connected" else "Offline" + (d.lastSeen?.let { " · seen ${seenAgo(it)}" } ?: "")) + " · " + d.id.take(7),
                    bad = false,
                    menu = listOf(Triple("Remove", androidx.compose.material.icons.Icons.Rounded.Delete) { removing = "Remove ${d.name}? Its folders stop syncing with it." to { act { api.call("DELETE", "config/devices/${enc(d.id)}") } } }),
                )
            }
        }
        row { GlassActionRow("Add Computer", icon = androidx.compose.material.icons.Icons.Rounded.Add) { adding = PendingDevice("", "") } }
    }
    val copyView = androidx.compose.ui.platform.LocalView.current
    GlassGroup(header = "This Device", footer = "Add this ID on the other computer, or add its ID here. A tap copies it.") {
        row {
            GlassRow("Device ID", icon = androidx.compose.material.icons.Icons.Rounded.ContentCopy, detail = v.me, copy = false) {
                copyView.context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Device ID", v.me))
                copyView.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
            }
        }
    }

    adding?.let { p ->
        var id by remember(p) { mutableStateOf(p.id) }
        var name by remember(p) { mutableStateOf(p.name) }
        AlertDialog(
            onDismissRequest = { adding = null },
            title = { Text("Add computer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                    OutlinedTextField(id, { id = it.trim().uppercase() }, label = { Text("Device ID") }, enabled = p.id.isEmpty())
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                }
            },
            confirmButton = {
                GlassAlertButton("Add", main = true, enabled = id.length >= 56) {
                    val dev = JSONObject().put("deviceID", id).put("name", name.ifBlank { id.take(7) }).put("addresses", JSONArray().put("dynamic"))
                    act { api.call("POST", "config/devices", dev.toString()) }
                    adding = null
                }
            },
            dismissButton = { GlassAlertButton("Cancel") { adding = null } },
        )
    }
    accepting?.let { p ->
        var path by remember(p) { mutableStateOf("/root/Sync/${p.label.replace('/', '-')}") }
        AlertDialog(
            onDismissRequest = { accepting = null },
            title = { Text("Accept \"${p.label}\"") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                    Text("The folder syncs with ${p.fromName}. Pick where it lives in the Linux system.", style = GlassTokens.footnote)
                    OutlinedTextField(path, { path = it }, label = { Text("Folder") }, singleLine = true)
                }
            },
            confirmButton = {
                GlassAlertButton("Accept", main = true, enabled = path.startsWith("/")) {
                    val folder = JSONObject().put("id", p.id).put("label", p.label).put("path", path)
                        .put("devices", JSONArray().put(JSONObject().put("deviceID", p.from)))
                    act { api.call("POST", "config/folders", folder.toString()) }
                    accepting = null
                }
            },
            dismissButton = { GlassAlertButton("Cancel") { accepting = null } },
        )
    }
    sharing?.let { f ->
        var picked by remember(f) { mutableStateOf(f.devices.toSet()) }
        AlertDialog(
            onDismissRequest = { sharing = null },
            title = { Text("Share \"${f.label}\"") },
            text = {
                Column {
                    if (v.devices.isEmpty()) Text("Add a computer first.", style = GlassTokens.footnote)
                    v.devices.forEach { d ->
                        val on = d.id in picked
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit).toggleable(on, role = Role.Switch) { picked = if (on) picked - d.id else picked + d.id },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(d.name, Modifier.weight(1f), style = GlassTokens.body.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Start))
                            Spacer(Modifier.width(Space.sm))
                            GlassSwitch(on)
                        }
                    }
                }
            },
            confirmButton = {
                GlassAlertButton("Save", main = true) {
                    val devs = JSONArray().apply { (picked + v.me).forEach { put(JSONObject().put("deviceID", it)) } }
                    act { api.call("PATCH", "config/folders/${enc(f.id)}", JSONObject().put("devices", devs).toString()) }
                    sharing = null
                }
            },
            dismissButton = { GlassAlertButton("Cancel") { sharing = null } },
        )
    }
    removing?.let { (question, go) ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(question) },
            confirmButton = { GlassAlertButton("Remove", destructive = true) { go(); removing = null } },
            dismissButton = { GlassAlertButton("Cancel") { removing = null } },
        )
    }
}

/** An offer from another computer, with its two buttons. */
@Composable
private fun OfferCard(title: String, detail: String, buttons: @Composable () -> Unit) {
    val p = glassPaletteOf()
    Column(
        Modifier.fillMaxWidth().padding(bottom = GlassTokens.gap).clip(RoundedCornerShape(GlassTokens.groupRadius)).background(p.group)
            .animateContentSize(GlassMotion.settle()).padding(GlassTokens.margin),
    ) {
        Text(title, style = GlassTokens.body.copy(fontWeight = FontWeight.SemiBold), color = p.label)
        Text(detail, style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.align(Alignment.End).padding(top = Space.sm), horizontalArrangement = Arrangement.spacedBy(Space.sm)) { buttons() }
    }
}

/** One folder or computer: the icon, the name, detail lines, a state with its colour and dot, and a menu. */

/** A row of the Syncthing panel: an icon, a title, one detail line, and a button that opens its actions. */
@Composable
private fun SyncMenuRow(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, detail: String, bad: Boolean, menu: List<Triple<String, androidx.compose.ui.graphics.vector.ImageVector, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        GlassRow(title, icon = icon, detail = detail, copy = false, destructive = bad, trailing = {
            RowMoreButton("Actions for $title") { open = true }
        }) { open = true }
        GlassDropdownMenu(open, { open = false }) {
            menu.forEach { (label, i, go) -> GlassMenuItem(label, i, destructive = label == "Remove") { open = false; go() } }
        }
    }
}
