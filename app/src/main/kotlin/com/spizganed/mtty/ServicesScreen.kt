package com.spizganed.mtty

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Background services: the list from services.toml, each with its state and its switch. A tap opens the page of a service:
 * its state, uptime, address, the newest log lines and its settings. The file is the truth: the app starts and stops what
 * it names, and a change there shows here at once. Syncthing and Tailscale are features of the app with setup pages of their own.
 */
@Composable
internal fun ServicesScreen(services: Services, onBack: () -> Unit) {
    val list = services.list.collectAsState().value
    val states by services.states.collectAsState()
    val reasons by services.reasons.collectAsState()
    val since by services.since.collectAsState()
    val live by services.logs.collectAsState()
    val context = LocalContext.current
    // The last log line of each service: the live lines first, else the end of its log file, read once.
    var fileLast by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(list.map { it.id }) { fileLast = list.mapNotNull { e -> services.readLog(e.id, 1).lastOrNull()?.let { e.id to it } }.toMap() }
    // The Tailscale address, while Tailscale runs: a service with a port also answers there.
    val userland = (context.applicationContext as App).userland
    val tsRunning = states["tailscale"] == SvcState.Running
    var tsIp by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tsRunning) { tsIp = if (tsRunning) userland.tailscaleStatus()?.takeIf { it.state == "Running" }?.ip else null }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<SvcEntry?>(null) }
    var editingNew by remember { mutableStateOf(false) }
    var detailOf by remember { mutableStateOf<String?>(null) }
    var logOf by remember { mutableStateOf<SvcEntry?>(null) }
    // Syncthing and Tailscale have a setup page of their own: install, sign in, device ID.
    var setupOf by remember { mutableStateOf<String?>(null) }
    val nowSec by rememberNow(true) // seconds
    val now = nowSec * 1000
    // The system Back closes the inner page first: setup, edit and log go back to the page of the service, that page to the list.
    BackHandler(setupOf != null) { setupOf = null; services.refreshFeatures() }
    BackHandler(editing != null && setupOf == null) { editing = null }
    BackHandler(logOf != null && editing == null && setupOf == null) { logOf = null }
    BackHandler(detailOf != null && logOf == null && editing == null && setupOf == null) { detailOf = null }

    // One page at a time. The key holds what the page shows, so a page that leaves keeps its content while it slides out.
    val page = when {
        setupOf != null -> SvcPage(2, setupOf!!, null)
        editing != null -> SvcPage(2, "edit", editing)
        logOf != null -> SvcPage(2, "log", logOf)
        detailOf != null && list.any { it.id == detailOf } -> SvcPage(1, detailOf!!, null)
        else -> SvcPage(0, "list", null)
    }
    LaunchedEffect(detailOf, list) { if (detailOf != null && list.none { it.id == detailOf }) detailOf = null }
    val reduced = Motion.reduced()
    androidx.compose.animation.AnimatedContent(
        page,
        transitionSpec = { GlassMotion.push(targetState.depth > initialState.depth, reduced) },
        label = "services-page",
    ) { pg ->
    when {
        pg.depth == 2 && pg.entry == null && pg.id != "log" -> {
            val id = pg.id
            ScreenFrame(if (id == "syncthing") "Syncthing" else "Tailscale", { setupOf = null; services.refreshFeatures() }) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.lg)) {
                    if (id == "syncthing") SyncSettings() else TailscaleSettings()
                }
            }
        }
        pg.id == "edit" && pg.entry != null -> {
            val s = pg.entry
            val usedPorts = list.filter { it.id != s.id }.mapNotNull { e -> e.port?.let { it to e.label } }.toMap()
            ServiceEditScreen(s, editingNew, list.map { it.id }.toSet(), usedPorts, onSave = { services.save(it); detailOf = it.id; editing = null }, onBack = { editing = null })
        }
        pg.id == "log" && pg.entry != null -> ServiceLogs(services, pg.entry, onBack = { logOf = null })
        pg.depth == 1 -> list.firstOrNull { it.id == pg.id }?.let { s ->
            ServiceDetail(
                services, s, states[s.id] ?: SvcState.Stopped, reasons[s.id], since[s.id]?.let { now - it },
                onEdit = { if (s.feature) setupOf = s.id else { editingNew = false; editing = s } }, onLogs = { logOf = s },
                onRemoved = { detailOf = null }, onBack = { detailOf = null },
            )
        }
        else -> ServiceList(services, list, states, reasons, since, live, fileLast, tsIp, now, onAdd = { adding = true }, onOpen = { detailOf = it }, onBack = onBack)
    }
    }

    if (adding) {
        PresetPicker(
            onPick = { adding = false; editingNew = true; editing = it }, onClose = { adding = false },
            onFeature = { adding = false; setupOf = it },
        )
    }
}

/** What a page of the services screen shows: its depth (list 0, a service 1, its setup, edit and log 2), its id and its entry. */
private data class SvcPage(val depth: Int, val id: String, val entry: SvcEntry?)

/** The list of services, or a note and an Add button while it is empty. */
@Composable
private fun ServiceList(
    services: Services, list: List<SvcEntry>, states: Map<String, SvcState>, reasons: Map<String, String>, since: Map<String, Long>,
    live: Map<String, List<String>>, fileLast: Map<String, String>, tsIp: String?, now: Long,
    onAdd: () -> Unit, onOpen: (String) -> Unit, onBack: () -> Unit,
) {
    val context = LocalContext.current
    ScreenFrame("Servers and services", onBack, action = { GlassIconButton(Icons.Rounded.Add, "Add a service", onAdd) }, icon = Icons.Rounded.Dns) {
        val running = list.count { (states[it.id] ?: SvcState.Stopped).let { st -> st == SvcState.Running || st == SvcState.Starting } }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = GlassTokens.margin)) {
            androidx.compose.animation.Crossfade(list.isEmpty(), animationSpec = GlassMotion.fade(), label = "services-empty") { empty ->
            if (empty) Column {
                GlassNote("No service yet. A service is a program that keeps running in the Linux system: a web server, a bot, a sync tool. It runs while the app runs, also with the screen off.")
                GlassButton("Add a Service", Modifier.fillMaxWidth(), icon = Icons.Rounded.Add, prominent = true, onClick = onAdd)
            } else GlassGroup(
                header = "$running of ${list.size} running",
                footer = "Tap a service for its page: its log, its address and its settings. Start and Stop work on the row.",
            ) {
                list.forEach { sv ->
                    row {
                      // The row grows and shrinks when its pills and buttons change.
                      Box(Modifier.animateContentSize(GlassMotion.settle())) {
                        val st = states[sv.id] ?: SvcState.Stopped
                        val on = st == SvcState.Running || st == SvcState.Starting
                        val last = (live[sv.id]?.lastOrNull() ?: fileLast[sv.id])?.trim()?.takeIf { it.isNotEmpty() }?.take(160)
                        val crashed = st == SvcState.Failed || sv.error != null
                        val up = since[sv.id]?.let { uptime(now - it) }
                        val tsAddress = if (sv.port != null && tsIp != null && st == SvcState.Running) "$tsIp:${sv.port}" else null
                        GlassInfoRow(
                            sv.label, leading = { ServiceMark(sv, st) },
                            // A crash is a red row: the reason first, then the last line of the log.
                            error = if (crashed) (sv.error ?: reasons[sv.id] ?: "It stopped with an error. Open the log.") else null,
                            detail = if (crashed) last?.let { "Last log line: $it" } else reasons[sv.id] ?: last,
                            status = stateText(st).takeIf { st != SvcState.Stopped || sv.error == null },
                            tone = when (st) { SvcState.Running -> PillTone.Good; SvcState.Starting -> PillTone.Act; SvcState.Failed -> PillTone.Bad; SvcState.Stopped -> PillTone.Neutral },
                            facts = listOfNotNull(
                                if (st == SvcState.Running && up != null) "Up $up" else null,
                                sv.port?.let { "Port $it" }, tsAddress?.let { "Tailscale $it" }, if (sv.autostart) "Starts with the app" else null,
                            ),
                            actions = listOfNotNull(
                                if (sv.port != null && st == SvcState.Running) RowAction("Open in Browser", Icons.Rounded.OpenInBrowser) { openLink(context, "http://127.0.0.1:${sv.port}/") } else null,
                                if (on) RowAction("Stop", Icons.Rounded.Stop) { services.stop(sv.id) }
                                else RowAction("Start", Icons.Rounded.PlayArrow, enabled = sv.error == null) { services.start(sv.id) },
                            ),
                            onClick = { onOpen(sv.id) },
                        )
                      }
                    }
                }
            }
            }
        }
    }
}

/** The mark of a service on its row: its kind (Syncthing, Tailscale, a server with a port, a script) and a dot with its state. */
@Composable
private fun ServiceMark(s: SvcEntry, state: SvcState) {
    val p = glassPaletteOf()
    val icon = when {
        s.id == "syncthing" -> Icons.Rounded.Sync
        s.id == "tailscale" -> Icons.Rounded.VpnLock
        s.id.startsWith("hermes") -> Icons.Rounded.Forum
        s.port != null -> Icons.Rounded.Dns
        else -> Icons.Rounded.Terminal
    }
    Box(Modifier.size(28.dp)) {
        androidx.compose.material3.Icon(icon, null, Modifier.size(24.dp).align(Alignment.Center), tint = p.secondary)
        // Green runs, the accent starts, red failed, no dot is stopped (color is not the only sign: the detail line says it).
        val dot = when (state) { SvcState.Running -> p.green; SvcState.Starting -> p.accent; SvcState.Failed -> MaterialTheme.colorScheme.error; SvcState.Stopped -> null }
        dot?.let { Box(Modifier.size(10.dp).align(Alignment.BottomEnd).clip(CircleShape).background(p.content).padding(1.5.dp).clip(CircleShape).background(it)) }
    }
}

private fun stateText(s: SvcState) = when (s) {
    SvcState.Running -> "Running"
    SvcState.Starting -> "Starting"
    SvcState.Failed -> "Failed"
    SvcState.Stopped -> "Stopped"
}

/** "42 s", "12 min", "3 h 5 min", "2 d 4 h". */
internal fun uptime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "$s s"
        s < 3600 -> "${s / 60} min"
        s < 86400 -> "${s / 3600} h ${s % 3600 / 60} min"
        else -> "${s / 86400} d ${s % 86400 / 3600} h"
    }
}

/** The page of one service: what it does now, its newest log lines, and its settings. */
@Composable
private fun ServiceDetail(
    services: Services, s: SvcEntry, state: SvcState, reason: String?, up: Long?,
    onEdit: () -> Unit, onLogs: () -> Unit, onRemoved: () -> Unit, onBack: () -> Unit,
) {
    val context = LocalContext.current
    val p = glassPaletteOf()
    val live by services.logs.collectAsState()
    var lines by remember(s.id) { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(s.id) { lines = services.readLog(s.id, 8) }
    LaunchedEffect(live[s.id]) { live[s.id]?.let { lines = it.takeLast(8) } }
    var removing by remember { mutableStateOf(false) }
    val on = state == SvcState.Running || state == SvcState.Starting
    ScreenFrame(s.label, onBack) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = GlassTokens.margin)) {
            // The state and the main actions.
            GlassGroup {
                row {
                    Column(Modifier.fillMaxWidth().padding(GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ServiceMark(s, state)
                            Spacer(Modifier.width(GlassTokens.gap))
                            Column(Modifier.weight(1f)) {
                                Text(stateText(state) + (up?.let { " for ${uptime(it)}" } ?: ""), style = GlassTokens.title2, color = if (state == SvcState.Failed) MaterialTheme.colorScheme.error else p.label)
                                (s.error ?: reason)?.let { Text(it, style = GlassTokens.footnote, color = p.secondary) }
                            }
                            Crossfade(state == SvcState.Starting, animationSpec = GlassMotion.fade(), label = "svc-spin") { if (it) GlassSpinner() else Spacer(Modifier) }
                        }
                        // Two buttons a row at most: three cut their labels on a phone.
                        Row(Modifier.animateContentSize(GlassMotion.settle()), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                            if (on) GlassButton("Stop", Modifier.weight(1f), icon = Icons.Rounded.Stop) { services.stop(s.id) }
                            else GlassButton("Start", Modifier.weight(1f), icon = Icons.Rounded.PlayArrow, prominent = true, enabled = s.error == null) { services.start(s.id) }
                            if (on) GlassButton("Restart", Modifier.weight(1f), icon = Icons.Rounded.RestartAlt) { services.restart(s.id) }
                        }
                        GlassReveal(s.port != null && on) { GlassButton("Open in Browser", Modifier.fillMaxWidth(), icon = Icons.Rounded.OpenInBrowser) { openLink(context, "http://127.0.0.1:${s.port}/") } }
                    }
                }
            }
            // The newest lines of the log, live.
            GlassGroup(header = "Log") {
                row {
                    Column(Modifier.fillMaxWidth().padding(GlassTokens.margin)) {
                        if (lines.isEmpty()) Text("No lines yet.", style = GlassTokens.footnote, color = p.secondary)
                        else Text(lines.joinToString("\n"), Modifier.horizontalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace, style = GlassTokens.footnote, color = p.label, softWrap = false)
                    }
                }
                row { GlassRow("Full Log", icon = Icons.AutoMirrored.Rounded.Article, chevron = true, onClick = onLogs) }
            }
            // Syncthing and Tailscale: their own setup (folders and computers; sign-in, address and SSH) on this page.
            if (s.id == "syncthing") SyncSettings(embedded = true)
            if (s.id == "tailscale") TailscaleSettings(embedded = true)
            GlassGroup(header = "Settings") {
                if (s.port != null) row { GlassRow("Address", icon = Icons.Rounded.Dns, value = "127.0.0.1:${s.port}", copy = false) }
                if (!s.feature) row { GlassRow("Command", icon = Icons.Rounded.Terminal, detail = s.command, chevron = true, onClick = onEdit) }
                if (!s.feature) row { GlassRow("Folder", icon = Icons.Rounded.Folder, value = s.cwd, copy = false) }
                row { GlassToggleRow("Start with the app", checked = s.autostart, icon = Icons.Rounded.RocketLaunch) { services.save(s.copy(autostart = it)) } }
                if (!s.feature) row { GlassToggleRow("Start again when it stops", "After a crash it waits longer each time.", s.restart, icon = Icons.Rounded.Refresh) { services.save(s.copy(restart = it)) } }
                if (!s.feature) row { GlassRow("Edit", icon = Icons.Rounded.Edit, chevron = true, onClick = onEdit) }
            }
            if (!s.feature) GlassGroup(footer = "The service stops and its entry leaves services.toml. Its log stays.") {
                row { GlassActionRow("Remove Service", icon = Icons.Rounded.Delete, destructive = true) { removing = true } }
            }
            Spacer(Modifier.height(Space.xxl))
        }
    }
    if (removing) AlertDialog(
        onDismissRequest = { removing = false },
        title = { Text("Remove ${s.label}?") },
        text = { Text("The service stops and its entry leaves services.toml.") },
        confirmButton = { GlassAlertButton("Remove", destructive = true) { services.remove(s.id); removing = false; onRemoved() } },
        dismissButton = { GlassAlertButton("Cancel") { removing = false } },
    )
}

/** The presets. A preset fills the form; nothing starts until the user saves it. */
@Composable
private fun PresetPicker(onPick: (SvcEntry) -> Unit, onClose: () -> Unit, onFeature: (String) -> Unit) {
    val script = SvcEntry("script", "My script", "", "/root", null, false, false, emptyMap())
    val web = SvcEntry("web", "Web server", "python3 -m http.server 8080", "/root", 8080, false, true, emptyMap())
    val custom = SvcEntry("service", "My service", "", "/root", null, false, false, emptyMap())
    // The Hermes gateway connects Hermes to chat apps (Telegram, Discord and more). Set it up once with `hermes gateway setup`.
    val hermes = SvcEntry("hermes-gateway", "Hermes gateway", "/root/.local/bin/hermes gateway run", "/root", null, false, true, emptyMap())
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Add a Service") },
        text = {
            Column {
                GlassRow("Syncthing", icon = Icons.Rounded.Sync, detail = "Sync folders between your machines.", chevron = true) { onFeature("syncthing") }
                GlassRow("Tailscale", icon = Icons.Rounded.VpnLock, detail = "Reach this phone from your other devices.", chevron = true) { onFeature("tailscale") }
                GlassRow("Web server", icon = Icons.Rounded.Dns, detail = "Serves the files of a folder on a port.", chevron = true) { onPick(web) }
                GlassRow("Hermes gateway", icon = Icons.Rounded.Forum, detail = "Hermes in your chat apps. Needs Hermes and hermes gateway setup.", chevron = true) { onPick(hermes) }
                GlassRow("Run a script", icon = Icons.Rounded.Terminal, detail = "A command that keeps running.", chevron = true) { onPick(script) }
                GlassRow("Custom", icon = Icons.Rounded.Tune, detail = "Fill in every field yourself.", chevron = true) { onPick(custom) }
            }
        },
        confirmButton = { GlassAlertButton("Cancel", onClick = onClose) },
    )
}

/** The form of one service. A new one gets its id from its name. Save says why it cannot save. */
@Composable
private fun ServiceEditScreen(
    s: SvcEntry, isNew: Boolean, taken: Set<String>, usedPorts: Map<Int, String>, onSave: (SvcEntry) -> Unit, onBack: () -> Unit,
) {
    var label by remember(s.id) { mutableStateOf(s.label) }
    var command by remember(s.id) { mutableStateOf(s.command) }
    var cwd by remember(s.id) { mutableStateOf(s.cwd) }
    var port by remember(s.id) { mutableStateOf(s.port?.toString() ?: "") }
    var autostart by remember(s.id) { mutableStateOf(s.autostart) }
    var restart by remember(s.id) { mutableStateOf(s.restart) }
    var env by remember(s.id) { mutableStateOf(s.env.entries.joinToString("\n") { "${it.key}=${it.value}" }) }
    // A new entry gets its id from its name, and never takes the id of an entry that is there.
    val id = remember(s.id, label, isNew) {
        if (!isNew) s.id else {
            val base = slug(label)
            var id = base
            var n = 2
            while (id in taken) id = "$base-$n".also { n++ }
            id
        }
    }
    val portNum = port.toIntOrNull()
    val portError = when {
        port.isEmpty() -> null
        portNum == null || portNum !in 1024..65535 -> "Use a port from 1024 to 65535: Android blocks the lower ones."
        portNum in usedPorts -> "${usedPorts[portNum]} uses this port already."
        else -> null
    }
    val badEnv = env.lines().filter { it.isNotBlank() && it.indexOf('=') <= 0 }
    val why = when {
        command.isBlank() -> "Type the command."
        portError != null -> portError
        badEnv.isNotEmpty() -> "Each environment line is NAME=value: ${badEnv.first().take(30)}"
        else -> null
    }
    fun save() = onSave(s.copy(id = id, label = label.ifBlank { id }, command = command.trim(), cwd = cwd.ifBlank { "/root" }, port = portNum, autostart = autostart, restart = restart, env = parseEnv(env)))
    val mono = GlassTokens.body.copy(fontFamily = FontFamily.Monospace)
    val field = Modifier.fillMaxWidth().padding(horizontal = GlassTokens.gap, vertical = Space.sm)
    ScreenFrame(if (isNew) "New Service" else "Edit Service", onBack, action = { GlassButton("Save", prominent = true, enabled = why == null, onClick = ::save) }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = GlassTokens.margin)) {
            GlassGroup(header = "Service", footer = "The command runs in bash in the Linux system, in the folder.") {
                row { OutlinedTextField(label, { label = it }, field, placeholder = { Text("Name") }, singleLine = true) }
                row { OutlinedTextField(command, { command = it }, field, textStyle = mono, placeholder = { Text("Command, for example python3 -m http.server 8080") }, minLines = 2, isError = command.isBlank() && !isNew) }
                row { OutlinedTextField(cwd, { cwd = it }, field, textStyle = mono, placeholder = { Text("Folder, /root when empty") }, singleLine = true) }
            }
            GlassGroup(header = "Port", footer = portError ?: "Optional. With a port, the page of the service has an Open button for http://127.0.0.1:<port>/.") {
                row {
                    OutlinedTextField(port, { port = it.filter { c -> c.isDigit() }.take(5) }, field, placeholder = { Text("Port, for example 8080") }, singleLine = true,
                        isError = portError != null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            }
            GlassGroup(header = "When It Runs") {
                row { GlassToggleRow("Start with the app", checked = autostart, icon = Icons.Rounded.RocketLaunch) { autostart = it } }
                row { GlassToggleRow("Start again when it stops", "After a crash it waits longer each time.", restart, icon = Icons.Rounded.Refresh) { restart = it } }
            }
            GlassGroup(header = "Environment", footer = "One NAME=value on each line.") {
                row { OutlinedTextField(env, { env = it }, field, textStyle = mono, placeholder = { Text("PORT=8080") }, minLines = 3) }
            }
            why?.let { GlassNote(it, error = !(isNew && command.isBlank())) }
            GlassButton("Save", Modifier.fillMaxWidth(), prominent = true, enabled = why == null) { save() }
            Spacer(Modifier.height(Space.xxl))
        }
    }
}

private fun slug(name: String): String {
    val s = name.lowercase().map { if (it.isLetterOrDigit()) it else '-' }.joinToString("").trim('-').replace(Regex("-+"), "-")
    return s.ifBlank { "service" }.take(40)
}

private fun parseEnv(text: String): Map<String, String> = text.lines().mapNotNull { line ->
    val i = line.indexOf('=')
    if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
}.toMap()

/** The last 200 lines of the log of a service, live, newest at the end. Copy and Share give all of them. */
@Composable
private fun ServiceLogs(services: Services, s: SvcEntry, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lines by remember(s.id) { mutableStateOf<List<String>>(emptyList()) }
    val live by services.logs.collectAsState()
    // A live line that came while the file was read is newer: keep it.
    fun load() { scope.launch { val read = services.readLog(s.id); if (live[s.id] == null) lines = read } }
    LaunchedEffect(s.id) { load() }
    LaunchedEffect(live[s.id]) { lines = live[s.id] ?: lines }
    val scroll = rememberScrollState()
    // The newest line shows: the view follows the end while new lines come.
    LaunchedEffect(lines.size) { scroll.scrollTo(scroll.maxValue) }
    val text = lines.joinToString("\n")
    ScreenFrame("Log of ${s.label}", onBack, action = {
        Row {
            GlassIconButton(Icons.Rounded.ContentCopy, "Copy the log", {
                context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("log", text))
            })
            Spacer(Modifier.width(Space.sm))
            GlassIconButton(Icons.Rounded.Share, "Share the log", {
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, Logs.redact(text))
                context.startActivity(android.content.Intent.createChooser(send, "Log of ${s.label}").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            })
        }
    }) {
        if (lines.isEmpty()) GlassNote("No lines yet. A service writes here what it prints.")
        else Box(Modifier.fillMaxSize().padding(horizontal = GlassTokens.margin).padding(bottom = Space.lg).clip(Corners.large).background(LocalAppColors.current.terminal)) {
            Text(
                text, Modifier.fillMaxSize().verticalScroll(scroll).horizontalScroll(rememberScrollState()).padding(Space.md),
                fontFamily = FontFamily.Monospace, style = GlassTokens.footnote, color = LocalAppColors.current.terminalText, softWrap = false,
            )
        }
    }
}
