package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

/*
 * MCP servers of an agent in Settings (Agents, an agent), and the CLI settings of Claude Code and Antigravity (mttyd-go `settings.go`, `mcphub.go`).
 * Both pages edit the agent's own files, so they never touch a running chat: the agent reads them when a chat starts.
 * mttyd never sends a secret value. A saved key shows "Keep existing"; an untouched one goes back as null, and mttyd keeps its value.
 * Reference: the MCP page of Claude Desktop (Settings, Developer) and `claude mcp` (list, add, remove).
 */

/** The agents with a page of CLI settings. */
internal fun hasAgentConfig(harness: String) = harness == "claude" || harness == "antigravity"

/** A row that opens its choices, with a check on the picked one. A long list has a search and starts short. */
@Composable
internal fun <T> PickListRow(title: String, options: List<Pair<T, String>>, picked: T, icon: ImageVector? = null, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var all by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    UiExpandRow(title, options.firstOrNull { it.first == picked }?.second, open, { open = !open }, icon) {
        if (options.size > 10) Box(Modifier.padding(horizontal = UiTokens.margin, vertical = Space.xs)) {
            UiField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search") }, singleLine = true)
        }
        val found = options.filter { query.isBlank() || it.second.contains(query.trim(), true) }
        val short = if (all || query.isNotBlank() || found.size <= MODELS_SHORT + 1) found else found.filterIndexed { i, o -> i < MODELS_SHORT || o.first == picked }
        short.forEach { (value, name) ->
            UiRow(name, copy = false, trailing = { if (value == picked) Icon(Icons.Rounded.Check, "Picked", Modifier.size(UiTokens.rowChevron), tint = uiPaletteOf().accent) }) {
                if (value != picked) onPick(value)
                open = false
            }
        }
        if (short.size < found.size) UiActionRow("Show All ${found.size}", icon = Icons.Rounded.ExpandMore) { all = true }
    }
}

internal fun McpServer.summary(): String = if (transport == "stdio") (listOfNotNull(command) + args).joinToString(" ") else url.orEmpty()

/** The MCP servers of [harness]. [onEdit] gets the server name; "" adds a new server. */
@Composable
internal fun McpListPage(mttyd: Mttyd, harness: String, onEdit: (String) -> Unit) {
    LaunchedEffect(harness) { mttyd.listMcp(harness) }
    val all by mttyd.mcpServers.collectAsState()
    val s = all?.takeIf { it.harness == harness }
    if (s == null) { UiSkeletonRows(); return }
    s.error?.let { UiNote(it, error = true) }
    if (!s.supported) { UiNote("This agent has no MCP page."); return }
    val (own, given) = s.servers.partition { it.from == null }
    UiGroup(header = "Yours") {
        own.forEach { k ->
            row { UiRow(k.name, detail = k.summary().ifBlank { null }, detailLines = 1, copy = false, trailing = { UiSwitch(k.enabled) { mttyd.toggleMcp(harness, k.name, it) } }) { onEdit(k.name) } }
        }
        row { UiActionRow("Add Server", icon = Icons.Rounded.Add) { onEdit("") } }
    }
    // Read only: mtty adds its own, claude.ai has the connectors, and a project keeps its servers.
    given.groupBy { it.from }.forEach { (from, list) ->
        UiGroup(header = when (from) { "mtty" -> "From mtty"; "claude.ai" -> "Connectors on claude.ai"; else -> "Only in ${from.orEmpty().substringAfterLast('/').ifEmpty { "/" }}" }) {
            list.forEach { k -> row { UiRow(k.name, copy = false) } }
        }
    }
}

/** One env variable or header of the edit page: [existing] keys come from mttyd and show no value. */
private class KeyValue(val key: String, val existing: Boolean) {
    var name by mutableStateOf(key)
    var value by mutableStateOf("")
}

/** Keeps the rows over a rotation or a theme change: four strings for each row (key, existing, name, value). */
private val KeyValueSaver = androidx.compose.runtime.saveable.Saver<androidx.compose.runtime.snapshots.SnapshotStateList<KeyValue>, List<String>>(
    save = { l -> l.flatMap { listOf(it.key, it.existing.toString(), it.name, it.value) } },
    restore = { raw ->
        mutableStateListOf<KeyValue>().apply {
            raw.chunked(4).forEach { c -> add(KeyValue(c[0], c[1].toBoolean()).also { it.name = c[2]; it.value = c[3] }) }
        }
    },
)

/** A list of key and value rows. A saved row keeps its key; an untouched value shows "Keep existing". */
@Composable
private fun KeyValueEditor(header: String, addLabel: String, keyLabel: String, items: MutableList<KeyValue>) {
    UiGroup(header = header) {
        items.forEach { e ->
            row {
                Column(Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad)) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        UiField(e.name, { e.name = it.trim() }, Modifier.weight(1f), readOnly = e.existing, singleLine = true, placeholder = { Text(keyLabel) })
                        Spacer(Modifier.width(Space.sm))
                        UiIconButton(UiIcons.Close, "Remove ${e.key.ifBlank { "row" }}", { items.remove(e) }, tint = androidx.compose.material3.MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(Space.sm))
                    UiField(
                        e.value, { e.value = it }, Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text(if (e.existing) "Keep existing" else "Value") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
            }
        }
        row { UiActionRow(addLabel, icon = Icons.Rounded.Add) { items.add(KeyValue("", false)) } }
    }
}

private fun List<KeyValue>.toJson(): JSONObject = JSONObject().also { o ->
    filter { it.name.isNotBlank() }.forEach { e -> o.put(e.name, if (e.existing && e.value.isEmpty() && e.name == e.key) JSONObject.NULL else e.value) }
}

/** Adds ([name] "") or edits one MCP server: a program (stdio) or a web address (http, sse). */
@Composable
internal fun McpEditPage(mttyd: Mttyd, harness: String, name: String, onDone: () -> Unit) {
    LaunchedEffect(harness) { mttyd.listMcp(harness) }
    val all by mttyd.mcpServers.collectAsState()
    val answer = all?.takeIf { it.harness == harness }
    // The last list stays while a change waits for its answer: the form must not close under the user.
    var s by remember(harness) { mutableStateOf(answer) }
    if (answer != null) s = answer
    // A save or a remove leaves the page only when mttyd took it. Else the reason shows and the form keeps its text.
    var sending by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf<String?>(null) }
    fun change(send: () -> Unit) { refused = null; mttyd.mcpServers.value = null; sending = true; send() }
    LaunchedEffect(sending) {
        if (!sending) return@LaunchedEffect
        val error = mttyd.mcpServers.filterNotNull().first { it.harness == harness }.error
        if (error == null) { FormGuard.ask = null; onDone() } else { refused = error; sending = false }
    }
    LaunchedEffect(mttyd) { mttyd.events.collect { if (sending && it is Event.Failed) { refused = it.error; sending = false } } }
    if (s == null && name.isNotEmpty()) { UiSkeletonRows(); return }
    val old = s?.servers?.firstOrNull { it.name == name && it.from == null }
    if (name.isNotEmpty() && old == null && !sending) { UiNote("This server is gone."); return }
    McpForm(
        name, old, sending, refused, webToo = harness != "antigravity", onLeave = onDone,
        onRemove = { change { mttyd.removeMcp(harness, name) } },
    ) { fields -> change { mttyd.saveMcp(harness, *fields) } }
}

/**
 * The form of a server: [old] is the one that it changes. [onSave] gets the fields of a save; an untouched secret goes as null.
 * [onRemove] null: no Remove. [more] stands over Save and gets the picked transport.
 */
@Composable
internal fun McpForm(
    name: String, old: McpServer?, sending: Boolean, refused: String?, webToo: Boolean = true, onLeave: () -> Unit, onRemove: (() -> Unit)?,
    more: @Composable (transport: String) -> Unit = {}, onSave: (Array<Pair<String, Any?>>) -> Unit,
) {
    var newName by rememberSaveable(name) { mutableStateOf(name) }
    var transport by rememberSaveable(name) { mutableStateOf(old?.transport ?: "stdio") }
    var command by rememberSaveable(name) { mutableStateOf(old?.command.orEmpty()) }
    var args by rememberSaveable(name) { mutableStateOf(old?.args?.joinToString("\n").orEmpty()) }
    var url by rememberSaveable(name) { mutableStateOf(old?.url.orEmpty()) }
    val env = rememberSaveable(name, saver = KeyValueSaver) { mutableStateListOf<KeyValue>().apply { old?.env?.forEach { add(KeyValue(it, true)) } } }
    val headers = rememberSaveable(name, saver = KeyValueSaver) { mutableStateListOf<KeyValue>().apply { old?.headers?.forEach { add(KeyValue(it, true)) } } }
    var tried by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    fun rows(saved: List<String>?, now: List<KeyValue>) = now.map { it.name to it.value } != saved.orEmpty().map { it to "" }
    val changed = newName != name || transport != (old?.transport ?: "stdio") || command != old?.command.orEmpty() ||
        args != old?.args?.joinToString("\n").orEmpty() || url != old?.url.orEmpty() || rows(old?.env, env) || rows(old?.headers, headers)
    // The page goes by itself when mttyd took the change.
    discardGuard(changed && !sending, onLeave)
    val local = transport == "stdio"
    val nameBad = newName.isBlank()
    val targetBad = if (local) command.isBlank() else url.isBlank()

    UiGroup(header = "Server") {
        row {
            Column(Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad)) {
                UiField(newName, { newName = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, isError = tried && nameBad, placeholder = { Text("Name") })
                if (webToo) {
                    Spacer(Modifier.height(Space.sm))
                    val kinds = mapOf("stdio" to "Program", "http" to "HTTP", "sse" to "SSE")
                    UiSegmented(kinds.values.toList(), kinds[transport], copy = false) { l -> transport = kinds.entries.first { it.value == l }.key }
                }
            }
        }
    }
    if (local) {
        UiGroup(header = "Program") {
            row {
                Column(Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad)) {
                    UiField(command, { command = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, isError = tried && targetBad, placeholder = { Text("Command, for example npx") })
                    Spacer(Modifier.height(Space.sm))
                    UiField(args, { args = it }, Modifier.fillMaxWidth(), minLines = 2, placeholder = { Text("Arguments, one per line") })
                }
            }
        }
        KeyValueEditor("Environment", "Add Variable", "Name", env)
    } else {
        UiGroup(header = "Address") {
            row {
                Column(Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad)) {
                    UiField(
                        url, { url = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, isError = tried && targetBad, placeholder = { Text("https://example.com/mcp") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                }
            }
        }
        KeyValueEditor("Headers", "Add Header", "Name", headers)
    }
    if (tried && (nameBad || targetBad)) UiNote(if (nameBad) "Enter a name." else if (local) "Enter the command." else "Enter the address.", error = true)
    more(transport)
    refused?.let { UiNote(it, error = true) }
    UiButton(if (sending) "Saving" else "Save", Modifier.fillMaxWidth(), prominent = true, small = true, enabled = !sending) {
        tried = true
        if (nameBad || targetBad) return@UiButton
        onSave(arrayOf(
            "name" to newName, "oldName" to name.takeIf { it.isNotEmpty() && it != newName }, "transport" to transport, "enabled" to (old?.enabled ?: true),
            *(if (local) arrayOf("command" to command, "args" to JSONArray(args.lines().map { it.trim() }.filter { it.isNotEmpty() }), "env" to env.toJson())
            else arrayOf("url" to url, "headers" to headers.toJson())),
        ))
    }
    if (old != null && onRemove != null) UiGroup { row { UiActionRow("Remove Server", icon = Icons.Rounded.Delete, destructive = true) { removing = true } } }
    if (removing) UiAlert(
        { removing = false }, { Text("Remove ${old?.name}?") }, { Text("Its saved keys are deleted.") },
        { UiAlertButton("Remove", destructive = true, main = true) { removing = false; onRemove?.invoke() } },
        { UiAlertButton("Cancel") { removing = false } },
    )
}

private val configTitles = mapOf(
    "autoMemoryEnabled" to "Auto memory", "skipDangerousModePermissionPrompt" to "No warning before Never ask", "permissions" to "Permissions",
    "enabledPlugins" to "Plugins", "plugins" to "Plugins", "theme" to "Theme", "effortLevel" to "Effort level", "model" to "Model in the terminal",
    "queuedMessages" to "Queued messages", "showTips" to "Show tips", "trustedWorkspaces" to "Trusted folders",
)

private fun ConfigField.title() = uiTitle(configTitles[key] ?: key)

@Suppress("UNCHECKED_CAST")
private fun ConfigField.list(): List<String> = (value as? List<String>) ?: emptyList()

@Suppress("UNCHECKED_CAST")
private fun ConfigField.map(): Map<String, Any?> = (value as? Map<String, Any?>) ?: emptyMap()

/** A short text dialog: one field and Save. */
@Composable
private fun TextAlert(title: String, initial: String, hint: String, saveLabel: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    UiAlert(
        onDismiss, { Text(title) }, { UiField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(hint) }) },
        { UiAlertButton(saveLabel, main = true) { onSave(text.trim()); onDismiss() } }, { UiAlertButton("Cancel", onClick = onDismiss) },
    )
}

/** A list of strings: a row with Remove for each, and an Add row. */
@Composable
private fun StringListEditor(header: String, items: List<String>, hint: String, onChange: (List<String>) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    UiGroup(header = header) {
        items.forEach { v ->
            row { UiRow(v, copy = false, mono = true, trailing = { UiButton("Remove", small = true, destructive = true) { onChange(items - v) } }) }
        }
        row { UiActionRow("Add", icon = Icons.Rounded.Add) { adding = true } }
    }
    if (adding) TextAlert(header, "", hint, "Add", { if (it.isNotEmpty() && it !in items) onChange(items + it) }) { adding = false }
}

/** The safe settings of [harness] (`settings/agentcfg.rs`): each field by its type. A change saves at once; mttyd answers with the new state. */
@Composable
internal fun AgentConfigPage(mttyd: Mttyd, harness: String) {
    LaunchedEffect(harness) { mttyd.loadAgentConfig(harness) }
    val all by mttyd.agentConfig.collectAsState()
    val c = all?.takeIf { it.harness == harness }
    if (c == null) { UiSkeletonRows(); return }
    if (!c.supported) { UiNote("This agent has no settings page."); return }
    fun set(key: String, value: Any?) = mttyd.setAgentConfig(harness, mapOf(key to value))
    var editing by remember { mutableStateOf<ConfigField?>(null) }
    val models by mttyd.models.collectAsState()
    LaunchedEffect(harness) { mttyd.send("models", "harness" to harness) }
    fun name(f: ConfigField, v: String) = when {
        f.key != "model" -> v.replace('-', ' ').replaceFirstChar { it.uppercase() }
        harness == "claude" && '-' !in v -> "${v.replaceFirstChar { it.uppercase() }} (latest)"
        else -> modelShownName(v, models[harness]?.list) ?: v
    }

    c.error?.let { UiNote(it, error = true) }
    UiGroup {
        c.fields.forEach { f ->
            val value = f.value as? String
            when {
                // No value: the agent has its own default. Auto memory is on then.
                f.type == "bool" -> row { UiToggleRow(f.title(), detail = if (f.value == null) "Default" else null, checked = f.value as? Boolean ?: (f.key == "autoMemoryEnabled")) { set(f.key, it) } }
                f.type != "string" -> Unit
                f.options.isNotEmpty() -> row {
                    // A value that the list does not have (a theme of the user, an old model name) stays in it.
                    PickListRow(f.title(), listOf<Pair<String?, String>>(null to "Default") + (listOfNotNull(value).filter { it !in f.options } + f.options).map { it to name(f, it) }, value) { set(f.key, it) }
                }
                else -> row { UiRow(f.title(), value = value?.ifBlank { null } ?: "Default", chevron = true) { editing = f } }
            }
        }
    }
    c.fields.forEach { f ->
        when (f.type) {
            "flags", "plugins" -> if (f.map().isNotEmpty()) UiGroup(header = f.title()) {
                f.map().forEach { (k, on) ->
                    row { UiRow(k, copy = false, trailing = { UiSwitch(on == true) { v -> set(f.key, mapOf(k to v)) } }) }
                }
            }
            "list" -> StringListEditor(f.title(), f.list(), "Path") { set(f.key, it) }
            "permissions" -> {
                @Suppress("UNCHECKED_CAST") val allow = (f.map()["allow"] as? List<String>) ?: emptyList()
                @Suppress("UNCHECKED_CAST") val deny = (f.map()["deny"] as? List<String>) ?: emptyList()
                StringListEditor("Always Allow", allow, "Rule, for example Bash(git status:*)") { set(f.key, mapOf("allow" to it)) }
                StringListEditor("Always Deny", deny, "Rule, for example Bash(rm:*)") { set(f.key, mapOf("deny" to it)) }
            }
        }
    }
    if (c.hooks.isNotEmpty()) UiGroup(header = "Hooks (read only)") {
        c.hooks.forEach { (event, n) -> row { UiRow(event, value = "$n", copy = false) } }
    }
    editing?.let { f ->
        TextAlert(f.title(), (f.value as? String).orEmpty(), "Empty uses the default", "Save", { v -> set(f.key, v.ifEmpty { null }) }) { editing = null }
    }
}
