package com.spizganed.meowtty

import androidx.compose.material.icons.rounded.Dns
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.font.FontWeight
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
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Background services: the list from services.toml, each with its state and its switch. The file is the truth:
 * the app starts and stops what it names, and a change there shows here at once.
 */
@Composable
internal fun ServicesScreen(services: Services, onBack: () -> Unit) {
    val context = LocalContext.current
    val list = services.list.collectAsState().value
    val states by services.states.collectAsState()
    val reasons by services.reasons.collectAsState()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<SvcEntry?>(null) }
    var editingNew by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<SvcEntry?>(null) }
    var removing by remember { mutableStateOf<SvcEntry?>(null) }
    var logOf by remember { mutableStateOf<SvcEntry?>(null) }
    // Syncthing and Tailscale have a setup page of their own: install, sign in, device ID. It opens from the row.
    var setupOf by remember { mutableStateOf<String?>(null) }
    BackHandler(setupOf != null) { setupOf = null; services.refreshFeatures() }
    setupOf?.let { id ->
        ScreenFrame(if (id == "syncthing") "Syncthing" else "Tailscale", { setupOf = null; services.refreshFeatures() }) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.lg)) {
                if (id == "syncthing") SyncSettings() else TailscaleSettings()
            }
        }
        return
    }

    editing?.let { s ->
        ServiceEditScreen(s, editingNew, list.map { it.id }.toSet(), onSave = { services.save(it); editing = null }, onBack = { editing = null })
        return
    }
    logOf?.let { s -> ServiceLogs(services, s, onBack = { logOf = null }); return }

    ScreenFrame("Servers and services", onBack, action = { TextButton({ adding = true }) { Text("Add") } }, icon = androidx.compose.material.icons.Icons.Rounded.Dns) {
        val prefs = remember { context.getSharedPreferences("meowtty", android.content.Context.MODE_PRIVATE) }
        var boot by remember { mutableStateOf(BootReceiver.enabled(prefs)) }
        val running = list.count { (states[it.id] ?: SvcState.Stopped).let { st -> st == SvcState.Running || st == SvcState.Starting } }
        if (LocalGlassStyle.current) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = GlassTokens.margin)) {
                GlassGroup(footer = "Servers set to start with the app then start too.") { row { GlassToggleRow("Start at phone boot", checked = boot) { boot = it; BootReceiver.enable(prefs, it) } } }
                if (list.isEmpty()) GlassButton("Add a server", Modifier.fillMaxWidth(), prominent = true) { adding = true }
                else GlassGroup(header = "$running of ${list.size} running", footer = "Tap a server for its actions.") {
                    list.forEach { sv ->
                        row {
                            GlassServiceRow(
                                sv, states[sv.id] ?: SvcState.Stopped, reasons[sv.id],
                                onToggle = { on -> if (on) services.start(sv.id) else services.stop(sv.id) },
                                onAutostart = { services.save(sv.copy(autostart = it)) },
                                onOpen = { sv.port?.let { p -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:$p/")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
                                onRename = { renaming = sv }, onEdit = { if (sv.feature) setupOf = sv.id else { editingNew = false; editing = sv } }, onLogs = { logOf = sv }, onRemove = { removing = sv },
                            )
                        }
                    }
                }
            }
        } else
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = Space.lg), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            item {
                Text(
                    if (list.isEmpty()) "No servers yet." else "$running of ${list.size} running",
                    Modifier.padding(top = Space.sm), color = muted, fontSize = TextSize.small,
                )
            }
            item {
                Column(Modifier.fillMaxWidth().clip(Corners.large).background(MaterialTheme.colorScheme.surface).padding(horizontal = Space.lg)) {
                    SwitchRow("Start at phone boot", "Servers set to start with the app then start too.", boot) { boot = it; BootReceiver.enable(prefs, it) }
                }
            }
            if (list.isEmpty()) item {
                Button({ adding = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Add a server") }
            }
            items(list, key = { it.id }) { s ->
                ServiceRow(
                    s, states[s.id] ?: SvcState.Stopped, reasons[s.id],
                    onToggle = { on -> if (on) services.start(s.id) else services.stop(s.id) },
                    onAutostart = { services.save(s.copy(autostart = it)) },
                    onOpen = { s.port?.let { p ->
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:$p/")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } },
                    onRename = { renaming = s }, onEdit = { if (s.feature) setupOf = s.id else { editingNew = false; editing = s } }, onLogs = { logOf = s }, onRemove = { removing = s },
                )
            }
            item { Spacer(Modifier.height(Space.xxl)) }
        }
    }

    if (adding) {
        PresetPicker(
            onPick = { adding = false; editingNew = true; editing = it }, onClose = { adding = false },
            onFeature = { adding = false; setupOf = it },
        )
    }
    renaming?.let { s ->
        var name by remember(s.id) { mutableStateOf(s.label) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true) },
            confirmButton = { TextButton({ services.rename(s.id, name.ifBlank { s.id }); renaming = null }) { Text("Save") } },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } },
        )
    }
    removing?.let { s ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${s.label}?") },
            text = { Text("The service stops and its entry leaves the file.") },
            confirmButton = { TextButton({ services.remove(s.id); removing = null }) { Text("Remove") } },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } },
        )
    }
}

private fun stateText(s: SvcState) = when (s) {
    SvcState.Running -> "Running"
    SvcState.Starting -> "Starting"
    SvcState.Failed -> "Failed"
    SvcState.Stopped -> "Stopped"
}

@Composable
private fun stateColor(s: SvcState) = when (s) {
    SvcState.Running -> StateColor.ok
    SvcState.Starting -> StateColor.warn
    SvcState.Failed -> MaterialTheme.colorScheme.error
    SvcState.Stopped -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
private fun ServiceRow(
    s: SvcEntry,
    state: SvcState,
    reason: String?,
    onToggle: (Boolean) -> Unit,
    onAutostart: (Boolean) -> Unit,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onEdit: () -> Unit,
    onLogs: () -> Unit,
    onRemove: () -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var menu by remember { mutableStateOf(false) }
    val on = state == SvcState.Running || state == SvcState.Starting
    // One card for each server: the state dot, the name and the switch on top; the facts below; the actions at the foot.
    Column(Modifier.fillMaxWidth().clip(Corners.large).background(MaterialTheme.colorScheme.surface).padding(start = Space.lg, end = Space.sm, top = Space.md, bottom = Space.sm)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(Space.sm + Space.xxs).clip(CircleShape).background(stateColor(state)).semantics { contentDescription = stateText(state) })
            Spacer(Modifier.width(Space.md))
            Column(Modifier.weight(1f)) {
                Text(s.label, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    s.error ?: reason ?: buildString {
                        append(stateText(state))
                        s.port?.let { append(" · 127.0.0.1:$it") }
                    },
                    color = if (s.error != null) MaterialTheme.colorScheme.error else stateColor(state), fontSize = TextSize.caption,
                )
            }
            Switch(on, onToggle, Modifier.semantics { contentDescription = "Run ${s.label}" }, enabled = s.error == null)
        }
        // With Tailscale on, the other devices of the tailnet reach the same port by the name of this phone.
        val context = androidx.compose.ui.platform.LocalContext.current
        val tailnet = (context.applicationContext as App).services.states.collectAsState().value["tailscale"] == SvcState.Running
        if (tailnet && s.port != null && s.error == null) {
            val url = "http://${BuildConfig.TS_HOSTNAME}:${s.port}"
            Text(
                "Tailnet: $url", Modifier.padding(top = Space.xs, end = Space.md).clickable { (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("url", url)) },
                color = MaterialTheme.colorScheme.primary, fontSize = TextSize.caption,
            )
        }
        if (s.command.contains("0.0.0.0")) Text("This command listens on all addresses.", Modifier.padding(top = Space.xs), color = StateColor.warn, fontSize = TextSize.caption)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (s.autostart) Text("Starts with the app", Modifier.weight(1f), color = muted, fontSize = TextSize.caption) else Spacer(Modifier.weight(1f))
            if (s.port != null) TextButton(onOpen) { Text("Open") }
            TextButton(onLogs) { Text("Logs") }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "More", tint = muted) }
                DropdownMenu(menu, { menu = false }) {
                    if (s.feature) {
                        DropdownMenuItem({ Text("Set up") }, { menu = false; onEdit() })
                    } else {
                        DropdownMenuItem({ Text("Rename") }, { menu = false; onRename() })
                        DropdownMenuItem({ Text("Edit") }, { menu = false; onEdit() })
                    }
                    DropdownMenuItem({ Text(if (s.autostart) "Start with the app: on" else "Start with the app: off") }, { onAutostart(!s.autostart) })
                    if (!s.feature) DropdownMenuItem({ Text("Remove") }, { menu = false; onRemove() })
                }
            }
        }
    }
}

/** The presets. A preset fills the form; nothing starts until the user saves it. */
@Composable
private fun PresetPicker(onPick: (SvcEntry) -> Unit, onClose: () -> Unit, onFeature: (String) -> Unit) {
    val script = SvcEntry("script", "My script", "", "/root", null, false, false, emptyMap())
    val custom = SvcEntry("service", "My service", "", "/root", null, false, false, emptyMap())
    // The Hermes gateway connects Hermes to chat apps (Telegram, Discord and more). Set it up once with `hermes gateway setup`.
    val hermes = SvcEntry("hermes-gateway", "Hermes gateway", "/root/.local/bin/hermes gateway run", "/root", null, false, true, emptyMap())
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Add") },
        text = {
            Column {
                Preset("Syncthing", "Sync folders between your machines") { onFeature("syncthing") }
                Preset("Tailscale", "Reach this phone from your other devices") { onFeature("tailscale") }
                Preset("Hermes gateway", "Hermes in your chat apps. Needs Hermes (Settings, Agents) and hermes gateway setup") { onPick(hermes) }
                Preset("Run a script", "A command that keeps running") { onPick(script) }
                Preset("Custom", "Fill in every field yourself") { onPick(custom) }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

@Composable
private fun Preset(title: String, detail: String, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp)) {
        Text(title, color = MaterialTheme.colorScheme.onSurface)
        Text(detail, color = muted, fontSize = TextSize.caption)
    }
}

/** The form of one service. A new one gets its id from its name. */
@Composable
private fun ServiceEditScreen(s: SvcEntry, isNew: Boolean, taken: Set<String>, onSave: (SvcEntry) -> Unit, onBack: () -> Unit) {
    var label by remember(s.id) { mutableStateOf(s.label) }
    var command by remember(s.id) { mutableStateOf(s.command) }
    var cwd by remember(s.id) { mutableStateOf(s.cwd) }
    var port by remember(s.id) { mutableStateOf(s.port?.toString() ?: "") }
    var autostart by remember(s.id) { mutableStateOf(s.autostart) }
    var restart by remember(s.id) { mutableStateOf(s.restart) }
    var env by remember(s.id) { mutableStateOf(s.env.entries.joinToString("\n") { "${it.key}=${it.value}" }) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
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
    ScreenFrame(if (isNew) "New service" else "Edit service", onBack, action = {
        TextButton({ onSave(s.copy(id = id, label = label.ifBlank { id }, command = command, cwd = cwd.ifBlank { "/root" }, port = port.toIntOrNull(), autostart = autostart, restart = restart, env = parseEnv(env))) }) { Text("Save") }
    }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.lg)) {
            Field("Name", label, { label = it })
            Field("Command", command, { command = it }, mono = true)
            Field("Working folder", cwd, { cwd = it }, mono = true)
            Field("Port (optional)", port, { port = it.filter { c -> c.isDigit() } }, number = true)
            Text("The Open button opens http://127.0.0.1:<port>/ in the browser.", color = muted, fontSize = TextSize.caption)
            Spacer(Modifier.height(Space.md))
            Toggle("Start with the app", autostart) { autostart = it }
            Toggle("Start again when it stops", restart) { restart = it }
            Field("Environment (one NAME=value on each line)", env, { env = it }, mono = true, lines = 4)
            Spacer(Modifier.height(Space.xl))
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

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, mono: Boolean = false, number: Boolean = false, lines: Int = 1) {
    OutlinedTextField(
        value, onChange,
        Modifier.fillMaxWidth().padding(top = Space.md),
        label = { Text(label) },
        textStyle = if (mono) MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodyMedium,
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        minLines = lines, singleLine = lines == 1,
    )
}

@Composable
private fun Toggle(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    // The whole row is the switch.
    Row(
        Modifier.padding(top = Space.xs).fillMaxWidth().heightIn(min = 48.dp).clip(Corners.medium).toggleable(on, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
        Switch(on, null)
    }
}

/** The last 200 lines of the service log, with a Refresh button. */
@Composable
private fun ServiceLogs(services: Services, s: SvcEntry, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var lines by remember(s.id) { mutableStateOf<List<String>>(emptyList()) }
    val live by services.logs.collectAsState()
    fun load() { scope.launch { lines = services.readLog(s.id) } }
    LaunchedEffect(s.id) { load() }
    LaunchedEffect(live[s.id]) { lines = live[s.id] ?: lines }
    ScreenFrame("${s.label} log", onBack, action = { TextButton({ load() }) { Text("Refresh") } }) {
        if (lines.isEmpty()) {
            Text("No lines yet.", Modifier.padding(Space.lg), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.md, vertical = Space.sm)) {
                Text(lines.joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = TextSize.caption, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

/** One server in the Glass style: the name and its state, a switch, and a tap for the actions (Apple: a menu on the row). */
@Composable
private fun GlassServiceRow(
    s: SvcEntry, state: SvcState, reason: String?, onToggle: (Boolean) -> Unit, onAutostart: (Boolean) -> Unit, onOpen: () -> Unit,
    onRename: () -> Unit, onEdit: () -> Unit, onLogs: () -> Unit, onRemove: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val on = state == SvcState.Running || state == SvcState.Starting
    Box {
        GlassRow(
            s.label, copy = false,
            detail = listOfNotNull(s.error ?: reason ?: (stateText(state) + (s.port?.let { " · 127.0.0.1:$it" } ?: "")), if (s.autostart) "Starts with the app" else null,
                if (s.command.contains("0.0.0.0")) "Listens on all addresses" else null).joinToString(" · "),
            destructive = s.error != null,
            trailing = { Switch(on, onToggle, Modifier.semantics { contentDescription = "Run ${s.label}" }, enabled = s.error == null) },
        ) { menu = true }
        DropdownMenu(menu, { menu = false }) {
            // Apple, Menus: title-style capitals, an ellipsis when more input follows, a checkmark for an attribute that is on.
            if (s.port != null) DropdownMenuItem({ Text("Open in Browser") }, { menu = false; onOpen() })
            DropdownMenuItem({ Text("Logs") }, { menu = false; onLogs() })
            if (s.feature) DropdownMenuItem({ Text("Set Up…") }, { menu = false; onEdit() })
            else {
                DropdownMenuItem({ Text("Rename…") }, { menu = false; onRename() })
                DropdownMenuItem({ Text("Edit…") }, { menu = false; onEdit() })
            }
            DropdownMenuItem(
                { Text("Start with the App") }, { onAutostart(!s.autostart) },
                trailingIcon = { if (s.autostart) Icon(androidx.compose.material.icons.Icons.Rounded.Check, "On") },
            )
            if (!s.feature) DropdownMenuItem({ Text("Remove…", color = MaterialTheme.colorScheme.error) }, { menu = false; onRemove() })
        }
    }
}
