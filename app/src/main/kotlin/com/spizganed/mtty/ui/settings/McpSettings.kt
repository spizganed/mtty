package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Tune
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import org.json.JSONArray
import org.json.JSONObject

/*
 * MCP servers and CLI settings of an agent in Settings (Agents, an agent): Claude Code and Antigravity (mttyd `settings/mcpconf.rs`, `settings/agentcfg.rs`).
 * Both pages edit the agent's own files, so they never touch a running chat: the agent reads them when a chat starts.
 * mttyd never sends a secret value. A saved key shows "Keep existing"; an untouched one goes back as null, and mttyd keeps its value.
 * Reference: the MCP page of Claude Desktop (Settings, Developer) and `claude mcp` (list, add, remove).
 */

/** The agents that have these pages. */
internal fun hasAgentConfig(harness: String) = harness == "claude" || harness == "antigravity"

/** The MCP servers row of an agent page: the count, a tap opens the list. */
@Composable
internal fun AgentMcpRow(mttyd: Mttyd, harness: String, onOpen: () -> Unit) {
    LaunchedEffect(harness) { mttyd.listMcp(harness) }
    val all by mttyd.mcpServers.collectAsState()
    val s = all?.takeIf { it.harness == harness }
    if (s != null && !s.supported) return
    GlassGroup(footer = "Extra tools for the agent: a program on this phone, or a web address.") {
        row { GlassRow("MCP Servers", icon = Icons.Rounded.Dns, value = s?.servers?.size?.toString(), chevron = true, onClick = onOpen) }
    }
}

/** The CLI settings row of an agent page. */
@Composable
internal fun AgentConfigRow(mttyd: Mttyd, harness: String, onOpen: () -> Unit) {
    val all by mttyd.agentConfig.collectAsState()
    val c = all?.takeIf { it.harness == harness }
    LaunchedEffect(harness) { mttyd.loadAgentConfig(harness) }
    if (c != null && !c.supported) return
    GlassGroup(footer = "The settings file of the agent itself.") {
        row { GlassRow("CLI Settings", icon = Icons.Rounded.Tune, chevron = true, onClick = onOpen) }
    }
}

private fun McpServer.summary(): String = when {
    !enabled -> "Off"
    transport == "stdio" -> listOfNotNull(command, args.joinToString(" ").ifBlank { null }).joinToString(" ")
    else -> url.orEmpty()
}

/** The MCP servers of [harness]. [onEdit] gets the server name; "" adds a new server. */
@Composable
internal fun McpListPage(mttyd: Mttyd, harness: String, onEdit: (String) -> Unit) {
    LaunchedEffect(harness) { mttyd.listMcp(harness) }
    val all by mttyd.mcpServers.collectAsState()
    val s = all?.takeIf { it.harness == harness }
    if (s == null) { GlassSkeletonRows(); return }
    s.error?.let { GlassNote(it, error = true) }
    if (!s.supported) { GlassNote("This agent has no MCP page."); return }
    if (s.servers.isEmpty()) GlassNote("No MCP servers yet. Add one to give the agent more tools.")
    else GlassGroup(footer = "A change applies to new chats. A running chat keeps its tools.") {
        s.servers.forEach { k ->
            row {
                GlassRow(
                    k.name, detail = k.summary().ifBlank { null }, copy = false, chevron = !k.builtin,
                    trailing = {
                        GlassPill(k.transport.uppercase())
                        if (k.builtin) { Spacer(Modifier.width(Space.sm)); GlassPill("Built-in") }
                        else { Spacer(Modifier.width(Space.sm)); GlassSwitch(k.enabled) { mttyd.toggleMcp(harness, k.name, it) } }
                    },
                    onClick = if (k.builtin) null else ({ onEdit(k.name) }),
                )
            }
        }
    }
    GlassGroup { row { GlassActionRow("Add Server", icon = Icons.Rounded.Add) { onEdit("") } } }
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
    GlassGroup(header = header, footer = if (items.any { it.existing }) "Saved values stay hidden. Leave a value empty to keep it." else null) {
        items.forEach { e ->
            row {
                Column(Modifier.padding(horizontal = GlassTokens.margin, vertical = GlassTokens.rowPad)) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        GlassField(e.name, { e.name = it.trim() }, Modifier.weight(1f), readOnly = e.existing, singleLine = true, placeholder = { Text(keyLabel) })
                        Spacer(Modifier.width(Space.sm))
                        GlassIconButton(Icons.Rounded.Close, "Remove ${e.key.ifBlank { "row" }}", { items.remove(e) })
                    }
                    Spacer(Modifier.height(Space.sm))
                    GlassField(
                        e.value, { e.value = it }, Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text(if (e.existing) "Keep existing" else "Value") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
            }
        }
        row { GlassActionRow(addLabel, icon = Icons.Rounded.Add) { items.add(KeyValue("", false)) } }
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
    val s = all?.takeIf { it.harness == harness }
    if (s == null && name.isNotEmpty()) { GlassSkeletonRows(); return }
    val old = s?.servers?.firstOrNull { it.name == name }
    if (name.isNotEmpty() && old == null) { GlassNote("This server is gone."); return }
    if (old?.builtin == true) { GlassNote("${old.name} is part of mtty. It cannot be changed here."); return }

    var newName by rememberSaveable(name) { mutableStateOf(name) }
    var transport by rememberSaveable(name) { mutableStateOf(old?.transport ?: "stdio") }
    var command by rememberSaveable(name) { mutableStateOf(old?.command.orEmpty()) }
    var args by rememberSaveable(name) { mutableStateOf(old?.args?.joinToString("\n").orEmpty()) }
    var url by rememberSaveable(name) { mutableStateOf(old?.url.orEmpty()) }
    val env = rememberSaveable(name, saver = KeyValueSaver) { mutableStateListOf<KeyValue>().apply { old?.env?.forEach { add(KeyValue(it, true)) } } }
    val headers = rememberSaveable(name, saver = KeyValueSaver) { mutableStateListOf<KeyValue>().apply { old?.headers?.forEach { add(KeyValue(it, true)) } } }
    var tried by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val local = transport == "stdio"
    val nameBad = newName.isBlank()
    val targetBad = if (local) command.isBlank() else url.isBlank()

    GlassGroup(header = "Server") {
        row {
            Column(Modifier.padding(horizontal = GlassTokens.margin, vertical = GlassTokens.rowPad)) {
                GlassField(newName, { newName = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, isError = tried && nameBad, placeholder = { Text("Name") })
                Spacer(Modifier.height(Space.sm))
                GlassSegmented(listOf("stdio", "http", "sse"), transport, copy = false) { transport = it }
            }
        }
    }
    if (local) {
        GlassGroup(header = "Program", footer = "The command that starts the server. One argument on each line.") {
            row {
                Column(Modifier.padding(horizontal = GlassTokens.margin, vertical = GlassTokens.rowPad)) {
                    GlassField(command, { command = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, isError = tried && targetBad, placeholder = { Text("Command, for example npx") })
                    Spacer(Modifier.height(Space.sm))
                    GlassField(args, { args = it }, Modifier.fillMaxWidth(), minLines = 2, placeholder = { Text("Arguments") })
                }
            }
        }
        KeyValueEditor("Environment", "Add Variable", "Name", env)
    } else {
        GlassGroup(header = "Address") {
            row {
                Column(Modifier.padding(horizontal = GlassTokens.margin, vertical = GlassTokens.rowPad)) {
                    GlassField(
                        url, { url = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, isError = tried && targetBad, placeholder = { Text("https://example.com/mcp") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                }
            }
        }
        KeyValueEditor("Headers", "Add Header", "Name", headers)
    }
    if (tried && (nameBad || targetBad)) GlassNote(if (nameBad) "Enter a name." else if (local) "Enter the command." else "Enter the address.", error = true)
    GlassButton("Save", Modifier.fillMaxWidth(), prominent = true, small = true) {
        tried = true
        if (nameBad || targetBad) return@GlassButton
        mttyd.saveMcp(
            harness, "name" to newName, "oldName" to name.takeIf { it.isNotEmpty() && it != newName }, "transport" to transport, "enabled" to (old?.enabled ?: true),
            *(if (local) arrayOf("command" to command, "args" to JSONArray(args.lines().map { it.trim() }.filter { it.isNotEmpty() }), "env" to env.toJson())
            else arrayOf("url" to url, "headers" to headers.toJson())),
        )
        onDone()
    }
    if (old != null) GlassGroup { row { GlassActionRow("Remove Server", icon = Icons.Rounded.Delete, destructive = true) { removing = true } } }
    if (removing) GlassAlert(
        { removing = false }, { Text("Remove ${old?.name}?") }, { Text("The agent loses its tools. Its saved keys and values are deleted.") },
        { GlassAlertButton("Remove", destructive = true, main = true) { mttyd.removeMcp(harness, name); removing = false; onDone() } },
        { GlassAlertButton("Cancel") { removing = false } },
    )
}

private val configTitles = mapOf(
    "autoMemoryEnabled" to "Auto memory", "skipDangerousModePermissionPrompt" to "Skip bypass warning", "permissions" to "Permissions",
    "enabledPlugins" to "Plugins", "plugins" to "Plugins", "theme" to "Theme", "effortLevel" to "Effort level", "model" to "Model",
    "orchestrator" to "Orchestrator", "queuedMessages" to "Queued messages", "showTips" to "Show tips", "trustedWorkspaces" to "Trusted folders",
)

private fun ConfigField.title() = configTitles[key] ?: key

@Suppress("UNCHECKED_CAST")
private fun ConfigField.list(): List<String> = (value as? List<String>) ?: emptyList()

@Suppress("UNCHECKED_CAST")
private fun ConfigField.map(): Map<String, Any?> = (value as? Map<String, Any?>) ?: emptyMap()

/** A short text dialog: one field and Save. */
@Composable
private fun TextAlert(title: String, initial: String, hint: String, saveLabel: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    GlassAlert(
        onDismiss, { Text(title) }, { GlassField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(hint) }) },
        { GlassAlertButton(saveLabel, main = true) { onSave(text.trim()); onDismiss() } }, { GlassAlertButton("Cancel", onClick = onDismiss) },
    )
}

/** A list of strings: a row with Remove for each, and an Add row. */
@Composable
private fun StringListEditor(header: String, items: List<String>, hint: String, footer: String? = null, onChange: (List<String>) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    GlassGroup(header = header, footer = footer) {
        items.forEach { v ->
            row { GlassRow(v, copy = false, mono = true, trailing = { GlassButton("Remove", small = true, destructive = true) { onChange(items - v) } }) }
        }
        row { GlassActionRow("Add", icon = Icons.Rounded.Add) { adding = true } }
    }
    if (adding) TextAlert(header, "", hint, "Add", { if (it.isNotEmpty() && it !in items) onChange(items + it) }) { adding = false }
}

/** The safe settings of [harness] (`settings/agentcfg.rs`): each field by its type. A change saves at once; mttyd answers with the new state. */
@Composable
internal fun AgentConfigPage(mttyd: Mttyd, harness: String) {
    LaunchedEffect(harness) { mttyd.loadAgentConfig(harness) }
    val all by mttyd.agentConfig.collectAsState()
    val c = all?.takeIf { it.harness == harness }
    var pending by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    LaunchedEffect(c) { if (pending && c != null) { pending = false; saved = c.error == null } }
    if (c == null) { GlassSkeletonRows(); return }
    if (!c.supported) { GlassNote("This agent has no settings page."); return }
    fun set(vararg v: Pair<String, Any?>) { saved = false; pending = true; mttyd.setAgentConfig(harness, v.toMap()) }
    var editing by remember { mutableStateOf<ConfigField?>(null) }
    var entry by remember { mutableStateOf<String?>(null) } // the key of a map value in [editing]

    // One note on top keeps its place: the hint, "Saved" or the error.
    GlassNote(c.error ?: if (saved) "Saved." else "A change saves at once and applies to new chats. A running chat is not touched.", error = c.error != null)
    val simple = c.fields.filter { it.type == "bool" || it.type == "string" }
    if (simple.isNotEmpty()) GlassGroup {
        simple.forEach { f ->
            when {
                f.type == "bool" -> row { GlassToggleRow(f.title(), checked = f.value == true) { set(f.key to it) } }
                f.options.isNotEmpty() -> row { GlassChoiceRow(f.title(), null, f.options, f.value as? String) { set(f.key to it) } }
                else -> row { GlassRow(f.title(), value = (f.value as? String)?.ifBlank { null } ?: "Default", chevron = true) { entry = null; editing = f } }
            }
        }
    }
    c.fields.filter { it.type !in listOf("bool", "string") }.forEach { f ->
        when (f.type) {
            "flags", "plugins" -> if (f.map().isNotEmpty()) GlassGroup(header = f.title()) {
                f.map().forEach { (k, on) ->
                    row { GlassRow(k, copy = false, trailing = { GlassSwitch(on == true) { v -> set(f.key to f.map() + (k to v)) } }) }
                }
            }
            "list" -> StringListEditor(f.title(), f.list(), "Path", null) { set(f.key to it) }
            "strings" -> if (f.map().isNotEmpty()) GlassGroup(header = f.title()) {
                f.map().forEach { (k, v) -> row { GlassRow(k, value = v?.toString(), copy = false, chevron = true) { entry = k; editing = f } } }
            }
            "permissions" -> {
                val m = f.map()
                @Suppress("UNCHECKED_CAST") val allow = (m["allow"] as? List<String>) ?: emptyList()
                @Suppress("UNCHECKED_CAST") val deny = (m["deny"] as? List<String>) ?: emptyList()
                StringListEditor("Always Allow", allow, "Rule, for example Bash(git status:*)", "Tools that run with no question.") { set(f.key to mapOf("allow" to it, "deny" to deny)) }
                StringListEditor("Always Deny", deny, "Rule, for example Bash(rm:*)", "Tools that never run.") { set(f.key to mapOf("allow" to allow, "deny" to it)) }
            }
        }
    }
    if (c.hooks.isNotEmpty()) GlassGroup(header = "Hooks", footer = "Read only. Edit hooks in the settings file.") {
        c.hooks.forEach { (event, n) -> row { GlassRow(event, value = "$n", copy = false) } }
    }
    editing?.let { f ->
        val k = entry
        val initial = if (k != null) f.map()[k]?.toString().orEmpty() else (f.value as? String).orEmpty()
        TextAlert(if (k != null) k else f.title(), initial, if (k != null) "Value" else "Empty uses the default", "Save", { v ->
            if (k != null) set(f.key to f.map() + (k to v)) else set(f.key to v.ifEmpty { null })
        }) { editing = null; entry = null }
    }
}
