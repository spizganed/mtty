package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.daemon.*

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.first
import org.json.JSONArray

/*
 * MCP & Skills in Settings (Agents): the servers and the skills of all agents, each once, with a switch for each agent.
 * The files of the agents hold the truth (mttyd-go `mcphub.go`); the page of one agent shows the same servers and skills.
 */

/** The list starts with this many skills. */
private const val SKILLS_SHORT = 12

/** A change that a page waits for. It leaves the page when mttyd took it, else [refused] shows and the page stays. */
private class HubChange(private val mttyd: Mttyd) {
    var sending by mutableStateOf(false)
    var refused by mutableStateOf<String?>(null)
    var since = 0
    fun run(action: String, vararg fields: Pair<String, Any?>) {
        since = mttyd.agentSetup.hubAnswers.value
        refused = null; sending = true
        mttyd.agentSetup.hub(action, *fields)
    }
}

@Composable
private fun hubChange(mttyd: Mttyd, onDone: () -> Unit): HubChange {
    val c = remember { HubChange(mttyd) }
    LaunchedEffect(c.sending) {
        if (!c.sending) return@LaunchedEffect
        mttyd.agentSetup.hubAnswers.first { it != c.since }
        val error = mttyd.agentSetup.hub.value?.error
        if (error == null) { FormGuard.ask = null; onDone() } else { c.refused = error; c.sending = false }
    }
    LaunchedEffect(mttyd) { mttyd.events.collect { if (c.sending && it is Event.Failed) { c.refused = it.error; c.sending = false } } }
    return c
}

private fun Map<String, HubTick>.names() = filterValues { it.state == "on" || it.state == "shared" }.keys.joinToString { harnessLabel(it) }.ifEmpty { "Off" }

/** A change can move a row to another agent: [AgentHub.at] has its new place. */
private fun AgentHub.server(name: String, of: String) = servers.firstOrNull { it.server.name == name && it.of == of } ?: servers.firstOrNull { it.server.name == name && it.of == at }
private fun AgentHub.skill(path: String) = skills.firstOrNull { it.skill.path == path }

/** The title of the page of the skill at [path]. */
@Composable
internal fun hubSkillName(mttyd: Mttyd, path: String): String? {
    val hub by mttyd.agentSetup.hub.collectAsState()
    var name by remember(path) { mutableStateOf<String?>(null) }
    hub?.skill(path)?.let { name = it.skill.name }
    return name
}

/** The servers and skills of all agents. [onServer] and [onSkill] get null to add one. */
@Composable
internal fun HubPage(mttyd: Mttyd, onServer: (HubServer?) -> Unit, onSkill: (HubSkill?) -> Unit) {
    LaunchedEffect(Unit) { mttyd.agentSetup.hub() }
    val state by mttyd.agentSetup.hub.collectAsState()
    val hub = state ?: run { UiSkeletonRows(); return }
    var query by rememberSaveable { mutableStateOf("") }
    var all by rememberSaveable { mutableStateOf(false) }
    hub.error?.let { UiNote(it, error = true) }
    hub.agents.forEach { a -> a.error?.let { UiNote("${harnessLabel(a.id)}: $it", error = true) } }
    if (hub.servers.size + hub.skills.size >= 8) UiSearchField(query, { query = it }, Modifier.padding(bottom = UiTokens.gap))
    fun found(vararg words: String) = query.isBlank() || words.any { it.contains(query.trim(), true) }
    UiGroup(header = "MCP servers") {
        hub.servers.filter { found(it.server.name, it.server.summary()) }.forEach { s ->
            row { UiRow(s.server.name, detail = s.ticks.names(), detailLines = 1, copy = false, chevron = true) { onServer(s) } }
        }
        row { UiActionRow("Add Server", icon = Icons.Rounded.Add) { onServer(null) } }
    }
    UiGroup(header = "Skills") {
        val skills = hub.skills.filter { found(it.skill.name, it.skill.description) }
        (if (all || query.isNotBlank()) skills else skills.take(SKILLS_SHORT)).forEach { k ->
            row { UiRow(k.skill.name, detail = k.ticks.names(), detailLines = 1, copy = false, chevron = true) { onSkill(k) } }
        }
        if (!all && query.isBlank() && skills.size > SKILLS_SHORT) row { UiActionRow("Show All ${skills.size}", icon = Icons.Rounded.ExpandMore) { all = true } }
        row { UiActionRow("Add Skill", icon = Icons.Rounded.Add) { onSkill(null) } }
    }
}

@Composable
private fun AgentTick(id: String, on: Boolean, enabled: Boolean, detail: String?, onChange: (Boolean) -> Unit) {
    UiRow(
        harnessLabel(id), detail = detail, copy = false,
        leading = brandOfHarness(id)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, uiPaletteOf().secondary, UiTokens.rowIcon) } },
        trailing = { UiSwitch(on, enabled, onChange = onChange) },
    )
}

/** A switch for each agent. An agent that has another one with this name asks before it is replaced. */
@Composable
private fun HubTicks(hub: AgentHub, ticks: Map<String, HubTick>, other: String, onSet: (id: String, on: Boolean, replace: Boolean) -> Unit) {
    var replacing by remember { mutableStateOf<String?>(null) }
    UiGroup(header = "Agents") {
        hub.agents.forEach { a ->
            val tick = ticks[a.id] ?: return@forEach
            row {
                AgentTick(
                    a.id, tick.state == "on" || tick.state == "shared", tick.state !in setOf("no", "shared", "error"),
                    a.error ?: when (tick.state) { "other" -> other; "shared" -> "Shared folder"; "no" -> tick.why.ifEmpty { "Shared folder" }; else -> null },
                ) { on -> if (tick.state == "other") replacing = a.id else onSet(a.id, on, false) }
            }
        }
    }
    replacing?.let { id ->
        UiAlert(
            { replacing = null }, { Text("Replace the one in ${harnessLabel(id)}?") }, null,
            { UiAlertButton("Replace", destructive = true, main = true) { replacing = null; onSet(id, true, true) } },
            { UiAlertButton("Cancel") { replacing = null } },
        )
    }
}

/** One server: the agents that have it, Edit for all of them, and Remove. [onEdit] gets the place of the server now. */
@Composable
internal fun HubServerPage(mttyd: Mttyd, name: String, of: String, onEdit: (of: String) -> Unit, onBack: () -> Unit) {
    LaunchedEffect(Unit) { mttyd.agentSetup.hub() }
    val state by mttyd.agentSetup.hub.collectAsState()
    val change = hubChange(mttyd, onBack)
    var asking by remember { mutableStateOf(false) }
    val hub = state ?: run { UiSkeletonRows(); return }
    val s = hub.server(name, of) ?: run { if (!change.sending) UiNote("This server is gone."); return }
    val key = arrayOf<Pair<String, Any?>>("name" to name, "of" to s.of)
    (change.refused ?: hub.error)?.let { UiNote(it, error = true) }
    UiGroup { row { UiRow(s.server.summary(), mono = true) } }
    HubTicks(hub, s.ticks, "Has other settings") { id, on, replace -> mttyd.agentSetup.hub("server-set", *key, "agent" to id, "on" to on, "replace" to replace) }
    UiGroup {
        row { UiActionRow("Edit", icon = UiIcons.Pen) { onEdit(s.of) } }
        row { UiActionRow("Remove", icon = Icons.Rounded.Delete, destructive = true, enabled = !change.sending) { asking = true } }
    }
    if (asking) UiAlert(
        { asking = false }, { Text("Remove $name from all agents?") }, { Text("Its saved keys are deleted.") },
        { UiAlertButton("Remove", destructive = true, main = true) { asking = false; change.run("server-remove", *key) } },
        { UiAlertButton("Cancel") { asking = false } },
    )
}

/** Adds ([name] "") a server and picks its agents, or edits one in every agent that has it. [onDone] gets the saved name, or null. */
@Composable
internal fun HubServerEditPage(mttyd: Mttyd, name: String, of: String, onDone: (String?) -> Unit) {
    LaunchedEffect(Unit) { mttyd.agentSetup.hub() }
    val state by mttyd.agentSetup.hub.collectAsState()
    var saved by remember { mutableStateOf<String?>(null) }
    val change = hubChange(mttyd) { onDone(saved) }
    val hub = state ?: run { UiSkeletonRows(); return }
    // The first answer stays: the form must not close under the user while a save runs.
    val old = remember { hub.server(name, of) }
    if (name.isNotEmpty() && old == null) { UiNote("This server is gone."); return }
    var picked by rememberSaveable { mutableStateOf(emptyList<String>()) }
    McpForm(
        name, old?.server, change.sending, change.refused, onLeave = { onDone(null) }, onRemove = null,
        more = { transport ->
            if (old == null) PickAgents(hub, picked, { a -> if (transport == "stdio" || a.sse || transport == "http" && a.url) null else if (a.url) "No SSE" else "Programs only" }) { picked = it }
        },
    ) { fields ->
        saved = fields.first { it.first == "name" }.second as String
        change.run("server-save", *fields, "of" to old?.of, "agents" to JSONArray(picked))
    }
}

/** The agents for a new server or skill. [refuses] says why one cannot take it. */
@Composable
private fun PickAgents(hub: AgentHub, picked: List<String>, refuses: (HubAgent) -> String? = { null }, onChange: (List<String>) -> Unit) {
    UiGroup(header = "Agents") {
        hub.agents.forEach { a ->
            val why = refuses(a)
            row { AgentTick(a.id, a.id in picked && why == null, why == null, why ?: a.error) { on -> onChange(if (on) picked + a.id else picked - a.id) } }
        }
    }
}

/** One skill: the agents that have it, its file, and Remove. */
@Composable
internal fun HubSkillPage(mttyd: Mttyd, path: String, onBack: () -> Unit) {
    LaunchedEffect(Unit) { mttyd.agentSetup.hub() }
    val state by mttyd.agentSetup.hub.collectAsState()
    val change = hubChange(mttyd, onBack)
    var asking by remember { mutableStateOf(false) }
    var at by rememberSaveable(path) { mutableStateOf(path) }
    val hub = state ?: run { UiSkeletonRows(); return }
    // A switch can move the folder: the page follows it.
    val k = hub.skill(at) ?: hub.at?.let { hub.skill(it) } ?: run { if (!change.sending) UiNote("This skill is gone."); return }
    LaunchedEffect(k.skill.path) { at = k.skill.path }
    if (k.skill.description.isNotBlank()) UiNote(k.skill.description)
    (change.refused ?: hub.error)?.let { UiNote(it, error = true) }
    HubTicks(hub, k.ticks, "Has another one") { id, on, replace -> mttyd.agentSetup.hub("skill-set", "path" to k.skill.path, "agent" to id, "on" to on, "replace" to replace) }
    UiGroup {
        row { UiActionRow("Edit file", icon = UiIcons.Pen) { mttyd.events.tryEmit(Event.Opened(k.skill.path, false)) } }
        row { UiActionRow("Remove", icon = Icons.Rounded.Delete, destructive = true, enabled = !change.sending) { asking = true } }
    }
    if (asking) UiAlert(
        { asking = false }, { Text("Remove ${k.skill.name} from all agents?") }, { Text("Its folder is deleted.") },
        { UiAlertButton("Remove", destructive = true, main = true) { asking = false; change.run("skill-remove", "path" to k.skill.path) } },
        { UiAlertButton("Cancel") { asking = false } },
    )
    SkillBody(mttyd, k.skill)
}

/** A new skill: written here, or a [folder] with a SKILL.md. */
@Composable
internal fun HubSkillAddPage(mttyd: Mttyd, folder: String?, onBrowse: () -> Unit, onDone: () -> Unit) {
    LaunchedEffect(Unit) { mttyd.agentSetup.hub() }
    val state by mttyd.agentSetup.hub.collectAsState()
    val change = hubChange(mttyd, onDone)
    var name by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf("") }
    var picked by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val hub = state ?: run { UiSkeletonRows(); return }
    discardGuard((name + description + text).isNotBlank() && !change.sending, onDone)
    UiGroup {
        row { UiRow("From Folder", icon = UiIcons.Folder, value = folder?.substringAfterLast('/'), chevron = true, copy = false) { onBrowse() } }
        if (folder == null) row {
            Column(Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad)) {
                UiField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Name") })
                Spacer(Modifier.height(Space.sm))
                UiField(description, { description = it }, Modifier.fillMaxWidth(), placeholder = { Text("When to use it") })
                Spacer(Modifier.height(Space.sm))
                UiField(text, { text = it }, Modifier.fillMaxWidth(), minLines = 6, placeholder = { Text("Instructions") })
            }
        }
    }
    PickAgents(hub, picked) { picked = it }
    change.refused?.let { UiNote(it, error = true) }
    UiButton(if (change.sending) "Saving" else "Save", Modifier.fillMaxWidth(), prominent = true, small = true, enabled = !change.sending && (folder != null || name.isNotBlank() && description.isNotBlank())) {
        if (folder != null) change.run("skill-add", "path" to folder, "agents" to JSONArray(picked))
        else change.run("skill-add", "name" to name, "description" to description, "text" to text, "agents" to JSONArray(picked))
    }
}
