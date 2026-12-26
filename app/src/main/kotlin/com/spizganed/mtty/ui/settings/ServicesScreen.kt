package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.activity.compose.BackHandler
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Background services: the list from services.toml, each with its state and its switch. A tap opens the page of a service:
 * its state, uptime, address, the newest log lines and its settings. The file is the truth: the app starts and stops what
 * it names, and a change there shows here at once. Tailscale is a feature of the app with a setup page of its own.
 */
@Composable
internal fun ServicesScreen(
    services: Services,
    onBack: (() -> Unit)? = null,
    onMenu: (() -> Unit)? = null,
    bottomBarHeight: Dp = 0.dp,
    onSubpageChange: (Boolean) -> Unit = {},
) {
    val list = services.list.collectAsState().value
    val states by services.states.collectAsState()
    val reasons by services.reasons.collectAsState()
    val since by services.since.collectAsState()
    val context = LocalContext.current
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
    // Tailscale has a setup page of its own: install, sign in, address.
    var setupOf by remember { mutableStateOf<String?>(null) }
    // How long each service runs, in words: the page draws again when a text changes, not each second.
    val clock = rememberNow(true) // seconds
    val ups by remember { androidx.compose.runtime.derivedStateOf { since.mapValues { uptime(clock.value * 1000 - it.value) } } }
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
    val isSubpage = page.depth > 0
    LaunchedEffect(isSubpage) { onSubpageChange(isSubpage) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onSubpageChange(false) } }
    val reduced = Motion.reduced()
    androidx.compose.animation.AnimatedContent(
        page,
        transitionSpec = { UiMotion.push(targetState.depth > initialState.depth, reduced) },
        label = "services-page",
    ) { pg ->
    when {
        pg.depth == 2 && pg.entry == null && pg.id != "log" -> {
            val id = pg.id
            ScreenFrame("Tunnel", { setupOf = null; services.refreshFeatures() }) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.lg).padding(bottom = uiFoot())) {
                    TailscaleSettings()
                }
            }
        }
        pg.id == "edit" && pg.entry != null -> {
            val s = pg.entry
            val usedPorts = list.filter { it.id != s.id }.mapNotNull { e -> e.port?.let { it to e.label } }.toMap()
            ServiceEditScreen(s, editingNew, list.map { it.id }.toSet(), usedPorts, running = services.state(s.id).let { it == SvcState.Running || it == SvcState.Starting }, onSave = { if (services.save(it)) { detailOf = it.id; editing = null } }, onBack = { editing = null })
        }
        pg.id == "log" && pg.entry != null -> ServiceLogs(services, pg.entry, onBack = { logOf = null })
        pg.depth == 1 -> list.firstOrNull { it.id == pg.id }?.let { s ->
            ServiceDetail(
                services, s, states[s.id] ?: SvcState.Stopped, reasons[s.id], ups[s.id],
                onEdit = { if (s.feature) setupOf = s.id else { editingNew = false; editing = s } }, onLogs = { logOf = s },
                onRemoved = { detailOf = null }, onBack = { detailOf = null },
            )
        }
        else -> ServiceList(services, list, states, reasons, ups, tsIp, onAdd = { adding = true }, onOpen = { detailOf = it }, onBack = onBack ?: {}, onMenu = onMenu, bottomBarHeight = bottomBarHeight)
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

/** The list of services in groups by state, or a note and an Add button while it is empty. */
@Composable
private fun ServiceList(
    services: Services, list: List<SvcEntry>, states: Map<String, SvcState>, reasons: Map<String, String>, ups: Map<String, String>, tsIp: String?,
    onAdd: () -> Unit, onOpen: (String) -> Unit, onBack: () -> Unit,
    onMenu: (() -> Unit)? = null, bottomBarHeight: Dp = 0.dp,
) {
    val context = LocalContext.current
    ScreenFrame("Servers", onBack, action = { UiButton("Add", icon = Icons.Rounded.Add, small = true, onClick = onAdd) }, icon = UiIcons.Servers, menu = onMenu) {
        fun stateOf(s: SvcEntry) = states[s.id] ?: SvcState.Stopped
        fun isOn(s: SvcEntry) = stateOf(s).let { it == SvcState.Running || it == SvcState.Starting }
        val broken = list.filter { it.error != null || stateOf(it) == SvcState.Failed }
        val running = (list - broken.toSet()).filter { isOn(it) }
        val off = list - broken.toSet() - running.toSet()
        // The RAM counts every process that runs, also one with an entry error.
        val live = list.count { isOn(it) }
        var memory by remember { mutableStateOf(0L) }
        PollWhileResumed(live, everyMs = 5000) { memory = if (live == 0) 0 else withContext(Dispatchers.IO) { services.memoryBytes() } }
        // One row of any group. The key keeps the state of a switch with its service when rows move.
        fun UiGroupScope.service(sv: SvcEntry, detail: String?, red: Boolean = false, lines: Int = 1, open: Boolean = false) = row {
            key(sv.id) {
                UiRow(
                    sv.label, detail, copy = false, detailLines = lines,
                    detailColor = if (red) MaterialTheme.colorScheme.error else null,
                    leading = { ServiceMark(sv, stateOf(sv)) },
                    trailing = {
                        if (open && sv.port != null) UiIconButton(Icons.Rounded.OpenInBrowser, "Open ${sv.label}", { openLink(context, "http://127.0.0.1:${sv.port}/") })
                        Box(Modifier.semantics { contentDescription = sv.label }) { UiSwitch(isOn(sv), enabled = sv.error == null) { if (it) services.start(sv.id) else services.stop(sv.id) } }
                    },
                ) { onOpen(sv.id) }
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin).padding(bottom = uiFoot() + bottomBarHeight)) {
            androidx.compose.animation.Crossfade(list.isEmpty(), animationSpec = UiMotion.fade(), label = "services-empty") { empty ->
            if (empty) Column {
                UiNote("Nothing here yet. A server is a program that keeps running: a website, a bot, a sync tool. It runs while the app runs, also with the screen off. You can ask an agent to set one up.")
                UiGroup { row { UiActionRow("Add a Server", icon = Icons.Rounded.Add, onClick = onAdd) } }
            } else Column {
                if (broken.isNotEmpty()) UiGroup(header = "Needs a look") {
                    broken.forEach { sv -> service(sv, sv.error ?: reasons[sv.id] ?: "It stopped with an error. Tap for the log.", red = true, lines = 2) }
                }
                if (running.isNotEmpty()) UiGroup(
                    header = "Running · ${running.size}",
                    footer = (if (memory > 0) "They use about ${bytesText(memory)} of RAM. " else "") + "Tap one for its log, address and settings.",
                ) {
                    running.forEach { sv ->
                        // A reason here says why it starts again.
                        val reason = reasons[sv.id]
                        val facts = if (stateOf(sv) == SvcState.Starting) "Starting" else listOfNotNull(
                            sv.port?.let { "Port $it" }, ups[sv.id]?.let { "up $it" }, if (sv.id == "tailscale") tsIp else null,
                        ).joinToString(" · ").replaceFirstChar { it.uppercaseChar() }.ifEmpty { "Running" }
                        service(sv, reason ?: facts, lines = if (reason != null) 2 else 1, open = true)
                    }
                }
                if (off.isNotEmpty()) UiGroup(header = "Off") {
                    off.forEach { sv ->
                        val reason = reasons[sv.id]
                        service(sv, reason ?: if (sv.id == "tailscale") TUNNEL_WHAT else null, lines = 2)
                    }
                }
            }
            }
        }
    }
}

/** The mark of a service on its row: its kind (Tailscale, a server with a port, a script) and a dot with its state. */
@Composable
private fun ServiceMark(s: SvcEntry, state: SvcState) {
    val p = uiPaletteOf()
    val icon = when {
        s.id == "tailscale" -> UiIcons.Tunnel
        s.id.startsWith("hermes") -> UiIcons.Chats
        s.port != null -> UiIcons.Servers
        else -> UiIcons.Terminal
    }
    Box(Modifier.size(28.dp)) {
        androidx.compose.material3.Icon(icon, null, Modifier.size(24.dp).align(Alignment.Center), tint = p.secondary)
        // Green runs, the accent starts, red failed, no dot is stopped (color is not the only sign: the detail line says it).
        val dot = when (state) { SvcState.Running -> p.green; SvcState.Starting -> p.accent; SvcState.Failed -> MaterialTheme.colorScheme.error; SvcState.Stopped -> null }
        dot?.let { Box(Modifier.size(10.dp).align(Alignment.BottomEnd).clip(CircleShape).background(p.content).padding(1.5.dp).clip(CircleShape).background(it)) }
    }
}

private const val TUNNEL_WHAT = "Reach this phone from your other devices"

/** The request to an agent to repair a service that failed. */
internal fun fixRequest(s: SvcEntry, reason: String?) =
    "The service \"${s.id}\" (${s.label}) of this phone does not run" + (reason?.let { ": $it" } ?: ".") +
        "\nRead `mtty-svc logs ${s.id}` and its entry in ~/.config/mtty/services.toml, find the cause, fix it, start it with `mtty-svc start ${s.id}` and check that it stays up."

/** Opens Home with [fixRequest] in the message box: the user picks the agent and sends it. */
internal fun askToFix(app: App, s: SvcEntry) { Shared.waiting.value = Shared(fixRequest(s, s.error ?: app.services.reasons.value[s.id]), emptyList()) }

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
    services: Services, s: SvcEntry, state: SvcState, reason: String?, up: String?,
    onEdit: () -> Unit, onLogs: () -> Unit, onRemoved: () -> Unit, onBack: () -> Unit,
) {
    val context = LocalContext.current
    val p = uiPaletteOf()
    val live by services.logs.collectAsState()
    var lines by remember(s.id) { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(s.id) { lines = services.readLog(s.id, 8) }
    LaunchedEffect(live[s.id]) { live[s.id]?.let { lines = it.takeLast(8) } }
    var removing by remember { mutableStateOf(false) }
    val startedBy by services.startedBy.collectAsState()
    val on = state == SvcState.Running || state == SvcState.Starting
    ScreenFrame(s.label, onBack) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin)) {
            // The state and the main actions.
            UiGroup {
                row {
                    Column(Modifier.fillMaxWidth().padding(UiTokens.margin), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ServiceMark(s, state)
                            Spacer(Modifier.width(UiTokens.gap))
                            Column(Modifier.weight(1f)) {
                                Text(stateText(state) + (up?.let { " for $it" } ?: ""), style = UiTokens.title2, color = if (state == SvcState.Failed) MaterialTheme.colorScheme.error else p.label)
                                (s.error ?: reason)?.let { Text(it, style = UiTokens.footnote, color = p.secondary) }
                            }
                            Crossfade(state == SvcState.Starting, animationSpec = UiMotion.fade(), label = "svc-spin") { if (it) UiSpinner() else Spacer(Modifier) }
                        }
                        // Two buttons a row at most: three cut their labels on a phone.
                        Row(Modifier.animateContentSize(UiMotion.settle()), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                            if (on) UiButton("Stop", Modifier.weight(1f), icon = Icons.Rounded.Stop, small = true) { services.stop(s.id) }
                            else UiButton("Start", Modifier.weight(1f), icon = Icons.Rounded.PlayArrow, prominent = true, small = true, enabled = s.error == null) { services.start(s.id) }
                            if (on) UiButton("Restart", Modifier.weight(1f), icon = Icons.Rounded.RestartAlt, small = true) { services.restart(s.id) }
                        }
                    }
                }
                if (state == SvcState.Failed || s.error != null) row { UiActionRow("Ask an Agent to Fix It", icon = Icons.Rounded.AutoAwesome) { askToFix(context.applicationContext as App, s) } }
                if (s.port != null && on) row { UiActionRow("Open in Browser", icon = Icons.Rounded.OpenInBrowser) { openLink(context, "http://127.0.0.1:${s.port}/") } }
            }
            // The newest lines of the log, live.
            UiGroup(header = "Log") {
                row {
                    Column(Modifier.fillMaxWidth().padding(UiTokens.margin)) {
                        if (lines.isEmpty()) Text("No lines yet.", style = UiTokens.footnote, color = p.secondary)
                        else Text(lines.joinToString("\n"), Modifier.horizontalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace, style = UiTokens.footnote, color = p.label, softWrap = false)
                    }
                }
                row { UiRow("Full Log", icon = Icons.AutoMirrored.Rounded.Article, chevron = true, onClick = onLogs) }
            }
            // Tailscale: its own setup (sign-in, address and SSH) on this page.
            if (s.id == "tailscale") TailscaleSettings(embedded = true)
            UiGroup(header = "Settings") {
                startedBy[s.id]?.let { chat -> row { UiRow("Started by the chat", icon = UiIcons.Chats, value = chat, copy = false) } }
                if (s.port != null) row { UiRow("Address", icon = UiIcons.Servers, value = "127.0.0.1:${s.port}", copy = false) }
                if (!s.feature) row { UiRow("Command", icon = UiIcons.Terminal, detail = s.command, chevron = true, onClick = onEdit) }
                if (!s.feature) row { UiRow("Folder", icon = UiIcons.Folder, value = s.cwd, copy = false) }
                row { UiToggleRow("Start with the app", checked = s.autostart, icon = Icons.Rounded.RocketLaunch) { services.save(s.copy(autostart = it)) } }
                if (!s.feature) row { UiToggleRow("Start again when it stops", "After a crash it waits longer each time.", s.restart, icon = Icons.Rounded.Refresh) { services.save(s.copy(restart = it)) } }
            }
            if (!s.feature) UiGroup(footer = "The service stops. Its entry leaves services.toml and its log is deleted.") {
                row { UiActionRow("Remove Service", icon = Icons.Rounded.Delete, destructive = true) { removing = true } }
            }
            Spacer(Modifier.height(Space.xxl))
        }
    }
    if (removing) AlertDialog(
        onDismissRequest = { removing = false },
        title = { Text("Remove ${s.label}?") },
        text = { Text("The service stops and its entry leaves services.toml.") },
        confirmButton = { UiAlertButton("Remove", destructive = true) { services.remove(s.id); removing = false; onRemoved() } },
        dismissButton = { UiAlertButton("Cancel") { removing = false } },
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
        title = { Text("Add a Server") },
        text = {
            Column {
                UiRow("Tunnel", icon = UiIcons.Tunnel, detail = "$TUNNEL_WHAT, with Tailscale.", chevron = true) { onFeature("tailscale") }
                UiRow("Web server", icon = UiIcons.Servers, detail = "Serves the files of a folder on a port.", chevron = true) { onPick(web) }
                UiRow("Hermes gateway", icon = UiIcons.Chats, detail = "Hermes in your chat apps. Needs Hermes and hermes gateway setup.", chevron = true) { onPick(hermes) }
                UiRow("Run a script", icon = UiIcons.Terminal, detail = "A command that keeps running.", chevron = true) { onPick(script) }
                UiRow("Custom", icon = Icons.Rounded.Tune, detail = "Fill in every field yourself.", chevron = true) { onPick(custom) }
            }
        },
        confirmButton = { UiAlertButton("Cancel", onClick = onClose) },
    )
}

/** The form of one service. A new one gets its id from its name. Save says why it cannot save. */
@Composable
private fun ServiceEditScreen(
    s: SvcEntry, isNew: Boolean, taken: Set<String>, usedPorts: Map<Int, String>, running: Boolean, onSave: (SvcEntry) -> Unit, onBack: () -> Unit,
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
    val badEnv = env.lines().filter { it.isNotBlank() && !ServicesToml.ENV_NAME.matches(it.substringBefore('=', "").trim()) }
    val why = when {
        command.isBlank() -> "Type the command."
        portError != null -> portError
        badEnv.isNotEmpty() -> "Each environment line is NAME=value, the name with only letters, digits and _: ${badEnv.first().take(30)}"
        else -> null
    }
    fun save() = onSave(s.copy(id = id, label = label.ifBlank { id }, command = command.trim(), cwd = cwd.ifBlank { "/root" }, port = portNum, autostart = autostart, restart = restart, env = parseEnv(env)))
    val mono = UiTokens.body.copy(fontFamily = FontFamily.Monospace)
    val field = Modifier.fillMaxWidth().padding(horizontal = UiTokens.gap, vertical = Space.sm)
    val changed = label != s.label || command != s.command || cwd != s.cwd || port != (s.port?.toString() ?: "") || autostart != s.autostart ||
        restart != s.restart || parseEnv(env) != s.env
    val leave = discardGuard(changed, onBack)
    ScreenFrame(if (isNew) "New Server" else "Edit Server", leave, action = { UiButton("Save", prominent = true, small = true, enabled = why == null, onClick = ::save) }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin)) {
            UiGroup(header = "Service", footer = "The command runs in bash in the Linux system, in the folder.") {
                row { UiField(label, { label = it }, field, placeholder = { Text("Name") }, singleLine = true) }
                row { UiField(command, { command = it }, field, textStyle = mono, placeholder = { Text("Command, for example python3 -m http.server 8080") }, minLines = 2, isError = command.isBlank() && !isNew) }
                row { UiField(cwd, { cwd = it }, field, textStyle = mono, placeholder = { Text("Folder, /root when empty") }, singleLine = true) }
            }
            UiGroup(header = "Port", footer = portError ?: "Optional. With a port, the page of the service has an Open button for http://127.0.0.1:<port>/.") {
                row {
                    UiField(port, { port = it.filter { c -> c.isDigit() }.take(5) }, field, placeholder = { Text("Port, for example 8080") }, singleLine = true,
                        isError = portError != null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            }
            UiGroup(header = "When It Runs") {
                row { UiToggleRow("Start with the app", checked = autostart, icon = Icons.Rounded.RocketLaunch) { autostart = it } }
                row { UiToggleRow("Start again when it stops", "After a crash it waits longer each time.", restart, icon = Icons.Rounded.Refresh) { restart = it } }
            }
            UiGroup(header = "Environment", footer = "One NAME=value on each line.") {
                row { UiField(env, { env = it }, field, textStyle = mono, placeholder = { Text("PORT=8080") }, minLines = 3) }
            }
            why?.let { UiNote(it, error = !(isNew && command.isBlank())) }
            if ("0.0.0.0" in command || env.contains("0.0.0.0")) UiNote("0.0.0.0 opens the service to every device on the network. Use 127.0.0.1 to keep it on this phone.", error = true)
            if (running && !isNew) UiNote("The service runs now. A new command, folder, port or variable counts after a restart.")
            Spacer(Modifier.height(Space.xxl))
        }
    }
}

/** The id of a new service from its name: only what a section name of services.toml can hold, with room for a "-2" (40 characters at most). */
internal fun slug(name: String): String = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(36).trimEnd('-').ifEmpty { "service" }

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
            UiIconButton(Icons.Rounded.ContentCopy, "Copy the log", {
                context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("log", text))
            })
            Spacer(Modifier.width(Space.sm))
            UiIconButton(Icons.Rounded.Share, "Share the log", {
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, Logs.redact(text))
                context.startActivity(android.content.Intent.createChooser(send, "Log of ${s.label}").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            })
        }
    }) {
        if (lines.isEmpty()) UiNote("No lines yet. A service writes here what it prints.")
        else Box(Modifier.fillMaxSize().padding(horizontal = UiTokens.margin).padding(bottom = Space.lg).clip(Corners.large).background(LocalAppColors.current.terminal)) {
            Text(
                text, Modifier.fillMaxSize().verticalScroll(scroll).horizontalScroll(rememberScrollState()).padding(Space.md),
                fontFamily = FontFamily.Monospace, style = UiTokens.footnote, color = LocalAppColors.current.terminalText, softWrap = false,
            )
        }
    }
}
