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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Public
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.clickable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import androidx.compose.material.icons.rounded.Stop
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
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The id of the Hermes gateway in services.toml. */
internal const val HERMES_ID = "hermes-gateway"

/** The entry of the Hermes gateway: the one of its page, else one that the user made for the same program. */
internal fun hermesOf(list: List<SvcEntry>): SvcEntry? = list.firstOrNull { it.id == HERMES_ID } ?: list.firstOrNull { "hermes gateway" in it.command }

/** The log of a service that failed, read when it fails. */
@Composable
internal fun rememberServiceLog(services: Services, id: String): List<String> {
    val state = services.states.collectAsState().value[id]
    return androidx.compose.runtime.produceState(emptyList<String>(), id, state) { if (state == SvcState.Failed) value = services.readLog(id) }.value
}

/**
 * Servers: the programs that the user runs, from services.toml, each with its state and Start or Stop. A tap opens the page of one:
 * its state, uptime, addresses, log and settings. The file is the truth: the app starts and stops what it names, and a change there
 * shows here at once. Tailscale ([TunnelsPage]) and the Hermes gateway ([HermesPage]) have pages of their own.
 */
@Composable
internal fun ServicesScreen(
    services: Services,
    onBack: (() -> Unit)? = null,
    onMenu: (() -> Unit)? = null,
    bottomBarHeight: Dp = 0.dp,
    onSubpageChange: (Boolean) -> Unit = {},
) {
    val all = services.list.collectAsState().value
    val list = remember(all) { val hermes = hermesOf(all); all.filter { !it.feature && it !== hermes } }
    val states by services.states.collectAsState()
    val reasons by services.reasons.collectAsState()
    val since by services.since.collectAsState()
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<SvcEntry?>(null) }
    var editingNew by remember { mutableStateOf(false) }
    var detailOf by remember { mutableStateOf<String?>(null) }
    // How long each service runs, in words: the page draws again when a text changes, not each second.
    val clock = rememberNow(since.isNotEmpty()) // seconds
    val ups by remember { androidx.compose.runtime.derivedStateOf { since.mapValues { uptime(clock.value * 1000 - it.value) } } }
    // The system Back closes the inner page first: the form goes back to the page of the service, that page to the list.
    BackHandler(editing != null) { editing = null }
    BackHandler(detailOf != null && editing == null) { detailOf = null }

    // One page at a time. The key holds what the page shows, so a page that leaves keeps its content while it slides out.
    val page = when {
        editing != null -> SvcPage(2, "edit", editing)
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
        pg.entry != null -> {
            val s = pg.entry
            val usedPorts = all.filter { editingNew || it.id != s.id }.mapNotNull { e -> e.port?.let { it to e.label } }.toMap()
            ServiceEditScreen(s, editingNew, all.map { it.id }.toSet() + HERMES_ID, usedPorts, running = !editingNew && services.state(s.id).let { it == SvcState.Running || it == SvcState.Starting }, onSave = { if (services.save(it)) { detailOf = it.id; editing = null } }, onBack = { editing = null })
        }
        pg.depth == 1 -> list.firstOrNull { it.id == pg.id }?.let { s ->
            ServiceDetail(
                services, s, states[s.id] ?: SvcState.Stopped, reasons[s.id], ups[s.id],
                onEdit = { editingNew = false; editing = s }, onRemoved = { detailOf = null }, onBack = { detailOf = null },
            )
        }
        else -> ServiceList(services, list, states, reasons, onAdd = { adding = true }, onOpen = { detailOf = it }, onBack = onBack ?: {}, onMenu = onMenu, bottomBarHeight = bottomBarHeight)
    }
    }

    if (adding) PresetPicker(all.mapNotNull { it.port }.toSet(), onPick = { adding = false; editingNew = true; editing = it }, onClose = { adding = false })
}

/** What a page of the services screen shows: its depth (list 0, a service 1, its form 2), its id and its entry. */
private data class SvcPage(val depth: Int, val id: String, val entry: SvcEntry?)

/** The servers, each a card with its state and its one main action; failed first, stopped last. */
@Composable
private fun ServiceList(
    services: Services, list: List<SvcEntry>, states: Map<String, SvcState>, reasons: Map<String, String>,
    onAdd: () -> Unit, onOpen: (String) -> Unit, onBack: () -> Unit,
    onMenu: (() -> Unit)? = null, bottomBarHeight: Dp = 0.dp,
) {
    val context = LocalContext.current
    ScreenFrame("Servers", onBack, action = { UiButton("Add", icon = Icons.Rounded.Add, small = true, onClick = onAdd) }, icon = UiIcons.Servers, menu = onMenu) {
        fun stateOf(s: SvcEntry) = if (s.error != null) SvcState.Failed else states[s.id] ?: SvcState.Stopped
        val sorted = list.sortedBy { when (stateOf(it)) { SvcState.Failed -> 0; SvcState.Running, SvcState.Starting -> 1; SvcState.Stopped -> 2 } }
        // The RAM counts every process that runs, also one with an entry error.
        val live = list.count { states[it.id] == SvcState.Running || states[it.id] == SvcState.Starting }
        var memory by remember { mutableStateOf(0L) }
        PollWhileResumed(live, everyMs = 5000) { memory = if (live == 0) 0 else withContext(Dispatchers.IO) { services.memoryBytes(list.map { it.id }.toSet()) } }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin).padding(bottom = uiFoot() + bottomBarHeight)) {
            RamWarning(Modifier.padding(bottom = UiTokens.gap))
            androidx.compose.animation.Crossfade(list.isEmpty(), animationSpec = UiMotion.fade(), label = "services-empty") { empty ->
            if (empty) Column {
                UiNote("No servers yet.")
                UiGroup { row { UiActionRow("Add Server", icon = Icons.Rounded.Add, onClick = onAdd) } }
            } else UiGroup(separate = true, footer = if (memory > 0) "${bytesText(memory)} RAM" else null) {
                sorted.forEach { sv ->
                    row {
                        // The key keeps a card's buttons with its server when the cards change places.
                        key(sv.id) {
                            val state = stateOf(sv)
                            val on = state == SvcState.Running || state == SvcState.Starting
                            ServerRow(
                                sv.label, svcKind(sv), state, sv.port?.let { "Port $it" },
                                sv.error ?: reasons[sv.id], onClick = { onOpen(sv.id) },
                            ) {
                                if (sv.port != null && state == SvcState.Running) CircleButton(Icons.Rounded.OpenInBrowser, "Open ${sv.label}", ButtonKind.Main) { openLink(context, "http://127.0.0.1:${sv.port}/") }
                                if (on) CircleButton(Icons.Rounded.Stop, "Stop ${sv.label}", ButtonKind.Danger) { services.stop(sv.id) }
                                else CircleButton(Icons.Rounded.PlayArrow, "Start ${sv.label}", ButtonKind.Go, enabled = sv.error == null) { services.start(sv.id) }
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

/** A server as a card or a head of a card: the badge of its kind, its name, its state in words and colour, then [actions]. */
@Composable
internal fun ServerRow(
    name: String, kind: SvcKind, state: SvcState, facts: String?, reason: String?, onClick: (() -> Unit)? = null,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
) {
    val p = uiPaletteOf()
    Row(
        Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(role = Role.Button, onClick = onClick) else it }.padding(UiTokens.gap),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        ServerBadge(kind)
        Column(Modifier.weight(1f)) {
            Text(name, style = UiTokens.body, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            StateLine(state, facts)
            reason?.let { Text(it, style = UiTokens.footnote, color = if (state == SvcState.Failed) MaterialTheme.colorScheme.error else p.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        actions()
    }
}

/** A dot and the word of the state in its colour, then [facts] in grey. */
@Composable
private fun StateLine(state: SvcState, facts: String?) {
    val color = stateColor(state)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        Box(Modifier.size(Space.sm).clip(CircleShape).background(color))
        Text(stateText(state), style = UiTokens.footnote.copy(fontWeight = FontWeight.SemiBold), color = color, maxLines = 1)
        facts?.let { Text("· $it", style = UiTokens.footnote, color = uiPaletteOf().secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun stateColor(state: SvcState) = when (state) {
    SvcState.Running -> uiPaletteOf().green
    SvcState.Starting -> uiPaletteOf().accent
    SvcState.Failed -> MaterialTheme.colorScheme.error
    SvcState.Stopped -> uiPaletteOf().secondary
}

@Composable
internal fun ServerBadge(kind: SvcKind, size: Dp = 40.dp) {
    val p = uiPaletteOf()
    val icon = when (kind) {
        SvcKind.Web -> Icons.Rounded.Public
        SvcKind.Script -> UiIcons.Terminal
        SvcKind.Database -> Icons.Rounded.Storage
        SvcKind.Game -> Icons.Rounded.SportsEsports
        SvcKind.Other -> UiIcons.Servers
    }
    UiBadge(size = size) { androidx.compose.material3.Icon(icon, null, Modifier.size(size * 0.55f), tint = p.label) }
}

/** A round action button in the colour of its role. With a [caption] it is the big one of a page; [label] is what a screen reader says. */
@Composable
internal fun CircleButton(
    icon: ImageVector, label: String, kind: ButtonKind = ButtonKind.Plain, enabled: Boolean = true, caption: String? = null, onClick: () -> Unit,
) {
    val (fill, ink) = buttonColors(kind, enabled)
    val shown by androidx.compose.animation.animateColorAsState(fill, UiMotion.fade(), label = "circleFill")
    Column(Modifier.widthIn(min = UiTokens.hit), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Box(
            Modifier.pressScale(UiMotion.PRESS_PILL).size(if (caption != null) 56.dp else UiTokens.hit).clip(CircleShape).background(shown)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) { androidx.compose.material3.Icon(icon, null, Modifier.size(if (caption != null) 26.dp else 22.dp), tint = ink) }
        caption?.let { Text(it, style = UiTokens.footnote, color = if (enabled) uiPaletteOf().label else uiPaletteOf().secondary, maxLines = 1) }
    }
}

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

private const val PORT_INFO = "A number that tells programs on one device apart. A web server on port 8000 opens at 127.0.0.1:8000. Two servers cannot share one."
private const val AUTOSTART_INFO = "Starts this server by itself each time you open mtty."
private const val RESTART_INFO = "If the program crashes, mtty starts it again. After five quick crashes in a row it stays off."
private const val ENV_INFO = "Extra settings the program reads when it starts, one NAME=value per line. Its instructions say which ones it knows. Do not put passwords here."
private const val FOLDER_INFO = "The folder the command starts in. A file that the command names without a full path is looked for here."
private const val SITE_INFO = "The files in this folder are the website. A file named index.html is its first page."
private const val REACH_INFO = "Lets other devices on your Wi-Fi open this website. Anyone on that network can then read every file in the folder. Off keeps it on this phone."

/** The page of one server: its state and actions, where it is reached, the end of its log and its settings. */
@Composable
private fun ServiceDetail(
    services: Services, s: SvcEntry, state: SvcState, reason: String?, up: String?,
    onEdit: () -> Unit, onRemoved: () -> Unit, onBack: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val p = uiPaletteOf()
    var removing by remember { mutableStateOf(false) }
    var fullLog by remember { mutableStateOf(false) }
    var log by remember(s.id) { mutableStateOf(emptyList<String>()) }
    PollWhileResumed(s.id, state, everyMs = 3000) { log = services.readLog(s.id) }
    val startedBy by services.startedBy.collectAsState()
    val on = state == SvcState.Running || state == SvcState.Starting
    fun copy(text: String) {
        context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("address", text))
    }
    ScreenFrame(s.label, onBack, copy = false) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin)) {
            UiGroup {
                row {
                    Column(Modifier.fillMaxWidth().padding(UiTokens.margin), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                        ServerBadge(svcKind(s), 64.dp)
                        Text(s.label, style = UiTokens.title2, color = p.label)
                        StateLine(if (s.error != null) SvcState.Failed else state, up?.let { "up $it" })
                        (s.error ?: reason)?.let { Text(it, style = UiTokens.footnote, color = p.secondary, textAlign = TextAlign.Center) }
                        Row(Modifier.fillMaxWidth().padding(top = Space.sm), horizontalArrangement = Arrangement.SpaceEvenly) {
                            if (s.port != null) CircleButton(Icons.Rounded.OpenInBrowser, "Open ${s.label}", ButtonKind.Main, enabled = state == SvcState.Running, caption = "Open") {
                                openLink(context, "http://127.0.0.1:${s.port}/")
                            }
                            if (on) CircleButton(Icons.Rounded.Stop, "Stop ${s.label}", ButtonKind.Danger, caption = "Stop") { services.stop(s.id) }
                            else CircleButton(Icons.Rounded.PlayArrow, "Start ${s.label}", ButtonKind.Go, enabled = s.error == null, caption = "Start") { services.start(s.id) }
                            CircleButton(Icons.Rounded.RestartAlt, "Restart ${s.label}", enabled = on, caption = "Restart") { services.restart(s.id) }
                        }
                    }
                }
                if (state == SvcState.Failed || s.error != null) row { UiActionRow("Fix with Agent", icon = Icons.Rounded.AutoAwesome) { askToFix(app, s) } }
            }
            s.port?.let { port -> Addresses(app, s, port, ::copy) }
            if (log.isNotEmpty()) UiGroup(header = "Log") {
                row {
                    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "Open the log", role = Role.Button) { fullLog = true }.padding(UiTokens.margin)) {
                        log.takeLast(6).forEach { Text(plainLogLine(it), style = CodeStyle, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
            UiGroup(header = "Settings") {
                startedBy[s.id]?.let { chat -> row { UiRow("Started by", icon = UiIcons.Chats, value = chat, copy = false) } }
                row { UiRow("Command", icon = UiIcons.Terminal, detail = s.command, chevron = true, onClick = onEdit) }
                row { UiRow("Folder", icon = UiIcons.Folder, detail = shortPath(s.cwd), copy = false, info = FOLDER_INFO, chevron = true, onClick = onEdit) }
                row { UiToggleRow("Start with app", checked = s.autostart, icon = Icons.Rounded.RocketLaunch, info = AUTOSTART_INFO) { services.save(s.copy(autostart = it)) } }
                row { UiToggleRow("Restart if it crashes", checked = s.restart, icon = Icons.Rounded.Refresh, info = RESTART_INFO) { services.save(s.copy(restart = it)) } }
                row { UiActionRow("Edit Server", icon = Icons.Rounded.Tune, onClick = onEdit) }
            }
            UiGroup {
                row { UiActionRow("Remove Server", icon = Icons.Rounded.Delete, destructive = true) { removing = true } }
            }
            Spacer(Modifier.height(Space.xxl))
        }
    }
    if (fullLog) UiLogScreen("${s.label} Log", log) { fullLog = false }
    if (removing) AlertDialog(
        onDismissRequest = { removing = false },
        title = { Text("Remove ${s.label}?") },
        text = { Text("Stops the server and deletes its log.") },
        confirmButton = { UiAlertButton("Remove", destructive = true) { services.remove(s.id); removing = false; onRemoved() } },
        dismissButton = { UiAlertButton("Cancel") { removing = false } },
    )
}

/**
 * Where the server answers. The Wi-Fi address shows only for a command that listens on every network (0.0.0.0); Tailscale in the
 * app passes its connections on to this phone, so its address works for every server while it is connected.
 */
@Composable
private fun Addresses(app: App, s: SvcEntry, port: Int, copy: (String) -> Unit) {
    val open = siteReach(s.command, port) == true || "0.0.0.0" in s.command || s.env.values.any { "0.0.0.0" in it }
    val wifi = remember(open) { if (open) LocalName.homeNetwork()?.second?.hostAddress else null }
    val tsState = app.services.states.collectAsState().value["tailscale"]
    val tailscale by androidx.compose.runtime.produceState<String?>(null, tsState) {
        value = if (tsState == SvcState.Running) app.userland.tailscaleStatus()?.takeIf { it.state == "Running" }?.ip else null
    }
    val rows = listOfNotNull(
        "This phone" to "127.0.0.1:$port",
        wifi?.let { "Wi-Fi" to "$it:$port" },
        tailscale?.let { "Tailscale" to "$it:$port" },
    )
    UiGroup(header = "Address") {
        rows.forEach { (name, address) ->
            row {
                UiRow(
                    name, address, copy = false,
                    info = when (name) {
                        "This phone" -> "Only apps on this phone can use this address. Another device needs a Wi-Fi or Tailscale address, when one is listed here."
                        "Wi-Fi" -> "Devices on the same Wi-Fi can open this address. So can everyone else on that network."
                        else -> "Your own devices in your Tailscale network can open this address from anywhere."
                    },
                    trailing = { UiIconButton(Icons.Rounded.ContentCopy, "Copy $name address", { copy(address) }) },
                ) { copy(address) }
            }
        }
    }
}

/** What to run. A pick fills the form; nothing is saved until the user saves it. */
@Composable
private fun PresetPicker(usedPorts: Set<Int>, onPick: (SvcEntry) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    UiAlert(
        onDismiss = onClose, wide = true, dismiss = null,
        title = { Text("Add Server") },
        text = {
            UiGroup {
                row { UiRow("Website From a Folder", leading = { ServerBadge(SvcKind.Web) }, chevron = true, copy = false, info = "Shows the files of a folder as a web page, in the browser of this phone.") {
                    scope.launch {
                        val port = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { freePort(usedPorts) }
                        onPick(SvcEntry("web", "", siteCommand(port, false), "", port, false, true, emptyMap()))
                    }
                } }
                row { UiRow("Command or Script", leading = { ServerBadge(SvcKind.Script) }, chevron = true, copy = false, info = "Runs any program in the background, for example a bot, an API or a database. You type the command that starts it.") {
                    onPick(SvcEntry("service", "", "", "/root", null, false, false, emptyMap()))
                } }
            }
        },
        confirm = { UiAlertButton("Cancel", onClick = onClose) },
    )
}

/** The form of one server: the fields of its kind, the rest folded. A new one gets its id from its name. Errors show at their field. */
@Composable
internal fun ServiceEditScreen(
    s: SvcEntry, isNew: Boolean, taken: Set<String>, usedPorts: Map<Int, String>, running: Boolean, onSave: (SvcEntry) -> Unit, onBack: () -> Unit,
) {
    val startReach = remember(s.id) { siteReach(s.command, s.port) }
    var website by remember(s.id) { mutableStateOf(startReach != null) }
    var reach by remember(s.id) { mutableStateOf(startReach == true) }
    var label by remember(s.id) { mutableStateOf(s.label) }
    var command by remember(s.id) { mutableStateOf(s.command) }
    var cwd by remember(s.id) { mutableStateOf(s.cwd) }
    var port by remember(s.id) { mutableStateOf(s.port?.toString() ?: "") }
    var autostart by remember(s.id) { mutableStateOf(s.autostart) }
    var restart by remember(s.id) { mutableStateOf(s.restart) }
    var env by remember(s.id) { mutableStateOf(s.env.entries.joinToString("\n") { "${it.key}=${it.value}" }) }
    var advanced by remember(s.id) { mutableStateOf(false) }
    var tried by remember(s.id) { mutableStateOf(false) }
    var picking by remember(s.id) { mutableStateOf(false) }
    val portNum = port.toIntOrNull()
    // The line in the file stays as it is until the port or the switch changes.
    val run = when {
        !website -> command.trim()
        portNum == s.port && reach == (startReach == true) -> s.command
        else -> siteCommand(portNum ?: 0, reach)
    }
    val name = label.ifBlank { if (isNew) defaultServerName(cwd, run.takeUnless { website }.orEmpty()) else s.id }
    // A new entry gets its id from its name, and never takes the id of an entry that is there.
    val id = if (!isNew) s.id else {
        val base = slug(name)
        var id = base
        var n = 2
        while (id in taken) id = "$base-$n".also { n++ }
        id
    }
    val portError = when {
        port.isEmpty() -> if (website) "Enter a port." else null
        portNum == null || portNum !in 1024..65535 -> "Port must be 1024–65535."
        portNum in usedPorts -> "Used by ${usedPorts[portNum]}."
        else -> null
    }
    // A website hands out every file of its folder: a new one never takes a whole home folder or system.
    val folderError = if (website && isNew && cwd.trimEnd('/') in setOf("", "/root")) "Pick the folder of the website." else null
    val commandError = if (!website && command.isBlank()) "Enter a command." else null
    val envError = env.lines().firstOrNull { it.isNotBlank() && !ServicesToml.ENV_NAME.matches(it.substringBefore('=', "").trim()) }
        ?.let { "Not NAME=value: ${it.take(30)}" }
    fun save() {
        if (portError != null || folderError != null || commandError != null || envError != null) {
            tried = true
            if (envError != null) advanced = true
            return
        }
        onSave(s.copy(id = id, label = name, command = run, cwd = cwd.ifBlank { "/root" }, port = portNum, autostart = autostart, restart = restart, env = parseEnv(env)))
    }
    val mono = UiTokens.body.copy(fontFamily = FontFamily.Monospace)
    val field = Modifier.fillMaxWidth().padding(horizontal = UiTokens.gap, vertical = Space.sm)
    val changed = label != s.label || run != s.command || cwd != s.cwd || port != (s.port?.toString() ?: "") || autostart != s.autostart ||
        restart != s.restart || parseEnv(env) != s.env
    val leave = discardGuard(changed, onBack)
    fun error(text: String?): (@Composable () -> Unit)? = text?.let { { Text(it, style = UiTokens.footnote, color = MaterialTheme.colorScheme.error) } }
    Box(Modifier.fillMaxSize()) {
    ScreenFrame(if (isNew) "New Server" else "Edit Server", leave, action = { UiButton("Save", prominent = true, small = true, onClick = ::save) }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin)) {
            UiGroup {
                if (!website) row {
                    Column {
                        UiRow("Command", icon = UiIcons.Terminal, info = "What you would type in a terminal to start the program, for example python3 bot.py.")
                        val shown = commandError.takeIf { tried }
                        UiField(command, { command = it }, field, textStyle = mono, placeholder = { Text("python3 bot.py") }, minLines = 2, isError = shown != null, supportingText = error(shown))
                    }
                }
                row {
                    Column {
                        UiRow(
                            "Folder", if (cwd.isBlank()) "Pick a folder" else shortPath(cwd), icon = UiIcons.Folder, copy = false, chevron = true,
                            info = if (website) SITE_INFO else FOLDER_INFO,
                        ) { picking = true }
                        folderError.takeIf { tried }?.let { UiNote(it, error = true) }
                    }
                }
                row {
                    Column {
                        UiRow("Port", icon = UiIcons.Servers, info = if (website) PORT_INFO else "Optional. It only adds the Open button: your command must listen on this port itself.")
                        // A wrong number shows at once; a missing one after Save.
                        val shown = portError.takeIf { tried || port.isNotEmpty() }
                        UiField(
                            port, { port = it.filter { c -> c.isDigit() }.take(5) }, field, placeholder = { Text(if (website) "8000" else "None") }, singleLine = true,
                            isError = shown != null, supportingText = error(shown), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                }
                if (website) row { UiToggleRow("Reach from other devices", checked = reach, info = REACH_INFO) { reach = it } }
                row { UiField(label, { label = it }, field, placeholder = { Text(if (isNew) "Name: ${defaultServerName(cwd, run.takeUnless { website }.orEmpty())}" else "Name") }, singleLine = true) }
            }
            UiGroup {
                row {
                    UiExpandRow("Advanced", null, advanced, { advanced = !advanced }, icon = Icons.Rounded.Tune) {
                        UiToggleRow("Start with app", checked = autostart, icon = Icons.Rounded.RocketLaunch, info = AUTOSTART_INFO) { autostart = it }
                        UiToggleRow("Restart if it crashes", checked = restart, icon = Icons.Rounded.Refresh, info = RESTART_INFO) { restart = it }
                        UiRow("Environment", icon = UiIcons.Layers, info = ENV_INFO)
                        val shown = envError.takeIf { tried }
                        UiField(env, { env = it }, field, textStyle = mono, placeholder = { Text("NAME=value") }, minLines = 3, isError = shown != null, supportingText = error(shown))
                        // The command of a website is made from its port; who wants another one edits it as any command.
                        if (website) UiActionRow("Edit as Command", icon = UiIcons.Terminal) { command = run; website = false }
                    }
                }
            }
            if (!website && ("0.0.0.0" in command || "0.0.0.0" in env)) UiNote("0.0.0.0 lets other devices reach it.", error = true)
            if (running && changed) UiNote("Restart it to use the changes.")
            Spacer(Modifier.height(Space.xxl))
        }
    }
    UiCover(picking, "Choose Folder", onDismiss = { picking = false }) { FolderBrowser(cwd.ifBlank { "/root" }, { cwd = it; picking = false }) }
    }
}

/** The id of a new service from its name: only what a section name of services.toml can hold, with room for a "-2" (40 characters at most). */
internal fun slug(name: String): String = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(36).trimEnd('-').ifEmpty { "service" }

private fun parseEnv(text: String): Map<String, String> = text.lines().mapNotNull { line ->
    val i = line.indexOf('=')
    if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
}.toMap()

/**
 * Settings, Tunnels: the ways to reach the phone from other places. Each tunnel is a part of its own that draws its groups; another
 * one is one more call here.
 */
@Composable
internal fun TunnelsPage() {
    TailscaleSettings()
    AskAgentRows(TAILSCALE_TASKS)
}

/** Settings, Hermes gateway: one switch for the program that connects Hermes to chat apps, its state, and what it needs. */
@Composable
internal fun HermesPage(mttyd: Mttyd, onAgent: () -> Unit) {
    val context = LocalContext.current
    val services = (context.applicationContext as App).services
    val entry = hermesOf(services.list.collectAsState().value)
    val id = entry?.id ?: HERMES_ID
    val state = services.states.collectAsState().value[id] ?: SvcState.Stopped
    val reason = services.reasons.collectAsState().value[id]
    val agents by mttyd.agentSetup.agents.collectAsState()
    val installed = agents.firstOrNull { it.id == "hermes" }?.installed == true
    val on = state == SvcState.Running || state == SvcState.Starting
    UiGroup {
        row {
            UiToggleRow(
                "Run gateway", entry?.error ?: reason ?: stateText(state), on, icon = UiIcons.Chats, enabled = on || installed && entry?.error == null,
                info = "Connects your Hermes agent to chat apps such as Telegram, so you can talk to it from there. Run the setup command below once first.",
            ) { wanted ->
                // The switch also decides if it starts with the app.
                val s = (entry ?: SvcEntry(HERMES_ID, "Hermes gateway", "/root/.local/bin/hermes gateway run", "/root", null, false, true, emptyMap())).copy(autostart = wanted)
                if (!wanted) services.stop(id)
                if (services.save(s) && wanted) services.start(id)
            }
        }
        if (state == SvcState.Failed) row { UiFailedRow("Hermes Gateway Log", rememberServiceLog(services, id)) }
        if (entry != null && (state == SvcState.Failed || entry.error != null)) row { UiActionRow("Fix with Agent", icon = Icons.Rounded.AutoAwesome) { askToFix(context.applicationContext as App, entry) } }
    }
    UiGroup(header = "Needs") {
        row { UiRow("Hermes", icon = UiIcons.Helper, value = if (installed) "Installed" else "Not installed", chevron = true, onClick = onAgent) }
        row {
            UiRow(HERMES_SETUP, copy = false, mono = true, trailing = {
                UiButton("Copy", icon = Icons.Rounded.ContentCopy, small = true) {
                    context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("command", HERMES_SETUP))
                }
            })
        }
    }
}

private const val HERMES_SETUP = "hermes gateway setup"
