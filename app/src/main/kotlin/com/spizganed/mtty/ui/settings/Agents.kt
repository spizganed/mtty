package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.automirrored.rounded.Login

import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.border
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** The agents page of Settings: each agent is installed or removed here. A new app has none installed. */
@Composable
fun AgentsPanel(mttyd: Mttyd, agents: List<Agent>, onOpen: (Agent) -> Unit) {
    val system by mttyd.agentSetup.system.collectAsState()
    LaunchedEffect(Unit) { mttyd.agentSetup.refreshSystem(); mttyd.agentSetup.refreshAgents() }
    var removing by remember { mutableStateOf<Agent?>(null) }
    UiAgents(mttyd, agents, system, onOpen, onRemove = { removing = it })
    removing?.let { a ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${a.name}?") },
            text = { Text("Your chats and settings stay.") },
            confirmButton = { UiAlertButton("Remove", destructive = true) { mttyd.agentSetup.remove(a.id); removing = null } },
            dismissButton = { UiAlertButton("Cancel") { removing = null } },
        )
    }
}

/** The output of a job in a small real terminal window with rounded corners: the updates, a desktop install. */
@Composable
internal fun LogBox(lines: List<String>, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val term = remember { LogTerm(context) }
    androidx.compose.runtime.DisposableEffect(term) { onDispose { term.close() } }
    androidx.compose.runtime.LaunchedEffect(lines) { term.show(lines) }
    // The padding keeps the first and last column away from the rounded corners; the ground is the terminal ground.
    val p = uiPaletteOf()
    val edge = p.edge
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(UiTokens.groupRadius)
    androidx.compose.foundation.layout.Box(
        modifier.fillMaxWidth().height(180.dp).clip(shape).background(LocalAppColors.current.terminal)
            .border(UiTokens.sheetBorderWidth, edge, shape).padding(Space.sm),
    ) {
        androidx.compose.ui.viewinterop.AndroidView({ term.view }, Modifier.fillMaxWidth().height(180.dp - Space.lg))
    }
}

/**
 * The page of one agent: its version, an update, its accounts, the models, its tools, and the removal. [onAccounts] is null
 * when the agent has no accounts page (Codex): it signs in here. [onRemoved] runs after a remove starts.
 */
@Composable
fun AgentPage(mttyd: Mttyd, a: Agent, launch: LaunchPrefs, onAccounts: (() -> Unit)?, onModels: () -> Unit, onSkills: () -> Unit, onMcp: () -> Unit, onConfig: () -> Unit, onRemoved: () -> Unit) {
    // The version comes from mttyd (tools-info), not from a shell. It is asked again after an install ends (busy goes to null).
    val tools by mttyd.agentSetup.tools.collectAsState()
    var removing by remember { mutableStateOf(false) }
    LaunchedEffect(a.id, a.busy, a.installed) {
        if (a.busy == null && a.installed) mttyd.agentSetup.refreshTools()
    }
    val version = tools[a.id]?.let { it.version ?: "unknown" } ?: "…"
    UiAgentPage(mttyd, a, launch, version, onAccounts, onModels, onSkills, onMcp, onConfig, onRemove = { removing = true })
    if (removing) AlertDialog(
        onDismissRequest = { removing = false },
        title = { Text("Remove ${a.name}?") },
        text = { Text("Your chats and settings stay.") },
        confirmButton = { UiAlertButton("Remove", destructive = true) { mttyd.agentSetup.remove(a.id); removing = false; onRemoved() } },
        dismissButton = { UiAlertButton("Cancel") { removing = false } },
    )
}

/**
 * Antigravity: Orchestrator planner/executor models (settings.json) and live account quotas (`agy -p "/usage"`).
 */
@Composable
private fun AntigravityCard(mttyd: Mttyd) {
    val p = uiPaletteOf()
    val usage by mttyd.agentSetup.agyUsage.collectAsState()
    val loading by mttyd.agentSetup.agyLoading.collectAsState()
    val orch by mttyd.agentSetup.agyOrchestrator.collectAsState()
    LaunchedEffect(Unit) { mttyd.agentSetup.loadAgyOrchestrator() }
    orch?.let { o ->
        UiGroup(header = "Orchestrator") {
            row { PickListRow("Planner", (listOf(o.planner) + o.planners).distinct().map { it to it }, o.planner, Icons.Rounded.Psychology) { mttyd.agentSetup.setAgyOrchestrator(planner = it) } }
            row { PickListRow("Executor", (listOf(o.executor) + o.executors).distinct().map { it to it }, o.executor, UiIcons.Settings) { mttyd.agentSetup.setAgyOrchestrator(executor = it) } }
        }
    }
    UiGroup(header = "Usage") {
        row {
            if (loading) UiRow("Checking Usage", trailing = { UiSpinner() })
            else UiActionRow("Check Usage", icon = androidx.compose.material.icons.Icons.Rounded.Refresh) { mttyd.agentSetup.checkAgyUsage() }
        }
        usage?.let { u ->
            u.error?.let { e -> row { UiRow(e, destructive = true, copy = false) } }
            if (u.account.isNotBlank()) row { UiRow(u.account, icon = androidx.compose.material.icons.Icons.Rounded.Person, copy = false) }
            u.groups.forEach { g ->
                row {
                    Column(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = UiTokens.gap)) {
                        Text(g.name, style = UiTokens.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.label)
                        g.limits.forEach { l ->
                            Row(Modifier.fillMaxWidth().padding(top = Space.sm)) {
                                Text(l.label, Modifier.weight(1f), style = UiTokens.footnote, color = p.secondary)
                                Text(l.pct?.let { "%.1f%% left".format(it) } ?: "", style = UiTokens.footnote, color = p.label)
                            }
                            l.pct?.let { pct ->
                                val shown by androidx.compose.animation.core.animateFloatAsState((pct / 100.0).toFloat().coerceIn(0f, 1f), UiMotion.settle(), label = "agyLimit")
                                UiBar(shown, Modifier.padding(top = Space.xs), color = p.accent)
                            }
                            if (l.note.isNotBlank()) Text(l.note, style = UiTokens.caption1, color = p.secondary)
                        }
                    }
                }
            }
        }
    }
}

/** Agents in the Glass style: Updates as the first group, then one group of every agent with its state and its action. */
@Composable
private fun UiAgents(mttyd: Mttyd, agents: List<Agent>, system: SystemUpdate, onOpen: (Agent) -> Unit, onRemove: (Agent) -> Unit) {
    var showLog by remember { mutableStateOf(false) }
    UiGroup {
        row {
            if (system.running) UiRow(
                "Update Agents and System", detail = if (system.steps > 0) "Step ${system.step.coerceAtMost(system.steps)} of ${system.steps}" else "Starting", detailLines = 1,
                trailing = { WorkingSpinner() }, enabled = false,
            )
            else UiActionRow("Update Agents and System", icon = Icons.Rounded.Refresh) { showLog = true; mttyd.agentSetup.updateAll() }
        }
        if (system.running) row { UiBar(if (system.steps > 0) system.step.toFloat() / system.steps else 0f, Modifier.padding(UiTokens.margin)) }
    }
    system.error?.let { UiNote(it, error = true) }
    UiReveal(system.log.isNotEmpty() && (system.running || showLog || system.error != null)) { LogBox(system.log, Modifier.padding(bottom = UiTokens.margin)) }
    val (full, extra) = agents.partition { it.id in FULL_AGENTS }
    AgentGroup(mttyd, "Fully tested", full, onOpen, onRemove)
    if (extra.isNotEmpty()) AgentGroup(mttyd, "Not fully tested", extra, onOpen, onRemove)
}

/** The agents that are tested before each release (`docs/RELEASES.md`). The others are "Extra": nothing of them is cut. */
internal val FULL_AGENTS = setOf("claude", "codex", "opencode", "antigravity", "pi", "pimono")

/** One group of agents, each with its state and its action. */
@Composable
private fun AgentGroup(mttyd: Mttyd, header: String, agents: List<Agent>, onOpen: (Agent) -> Unit, onRemove: (Agent) -> Unit) {
    UiGroup(header = header) {
        agents.forEach { a ->
            row {
                Column {
                    UiRow(
                        a.name, detail = when { !a.installed -> a.about.substringBefore(". ").trimEnd('.'); a.signedIn == false -> "Not signed in"; else -> null }, detailLines = 1, copy = false,
                        leading = brandOfHarness(a.id)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, uiPaletteOf().label, 24.dp) } },
                        chevron = a.installed && a.busy == null,
                        onLongClick = if (a.installed && a.busy == null) ({ onRemove(a) }) else null,
                        onClick = if (a.installed && a.busy == null) ({ onOpen(a) }) else null,
                        trailing = when {
                            a.busy != null -> ({ WorkingSpinner() })
                            !a.installed -> ({ UiButton("Install", icon = Icons.Rounded.Download, small = true) { mttyd.agentSetup.install(a.id) } })
                            else -> ({ InstalledMark() })
                        },
                    )
                    UiReveal(a.log.isNotEmpty() && (a.busy != null || a.error != null)) { LogBox(a.log, Modifier.padding(horizontal = UiTokens.margin).padding(bottom = UiTokens.gap)) }
                    a.error?.let { UiNote(it, error = true) }
                }
            }
        }
    }
}

/** The page of one agent in the Glass style: about and version, then account and models, then Remove in red at the end. */
@Composable
private fun UiAgentPage(mttyd: Mttyd, a: Agent, launch: LaunchPrefs, version: String, onAccounts: (() -> Unit)?, onModels: () -> Unit, onSkills: () -> Unit, onMcp: () -> Unit, onConfig: () -> Unit, onRemove: () -> Unit) {
    UiGroup(footer = a.about.takeIf { !a.installed }) {
        row { UiRow("Version", value = if (a.installed) version else "Not installed") }
        row {
            if (a.busy != null) UiRow(if (a.busy == "install") "Installing" else "Removing", trailing = { WorkingSpinner() })
            else UiActionRow(if (a.installed) "Update" else "Install", icon = if (a.installed) androidx.compose.material.icons.Icons.Rounded.Refresh else androidx.compose.material.icons.Icons.Rounded.Download) { mttyd.agentSetup.install(a.id) }
        }
    }
    UiReveal(a.log.isNotEmpty() && (a.busy != null || a.error != null)) { LogBox(a.log, Modifier.padding(bottom = UiTokens.margin)) }
    a.error?.let { UiNote(it, error = true) }
    if (!a.installed) return
    if (a.login || a.key != null || onAccounts != null) {
        // The sign-in sheet (SignInSheet.kt), the same for every agent. An agent with no sign-in asks for its API key.
        var signing by remember(a.id) { mutableStateOf(false) }
        UiGroup {
            if (onAccounts != null) row { UiRow("Accounts and keys", icon = Icons.Rounded.Key, chevron = true, onClick = onAccounts) }
            else row {
                if (a.signedIn == true) UiRow("Signed in", icon = Icons.Rounded.Check, copy = false, onClick = { signing = true })
                else UiActionRow(
                    when { a.key == null -> "Sign In"; a.hasKey -> "Change Key"; else -> "Add API Key" },
                    icon = if (a.key != null) Icons.Rounded.Key else Icons.AutoMirrored.Rounded.Login,
                ) { signing = true }
            }
        }
        AgentSignInSheet(mttyd, signing, a.id, a.name, keyName = a.key, onDone = { mttyd.agentSetup.refreshAgents() }, onDismiss = { signing = false })
    }
    DefaultModel(mttyd, a.id, launch, onModels)
    if (a.id == "antigravity") AntigravityCard(mttyd)
    val skills by mttyd.skills.collectAsState()
    val mcp by mttyd.mcpServers.collectAsState()
    val config = hasAgentConfig(a.id)
    LaunchedEffect(a.id) { mttyd.send("skills", "harness" to a.id); if (config) mttyd.listMcp(a.id) }
    val s = skills?.takeIf { it.harness == a.id && (it.list.isNotEmpty() || it.shared) }
    if (s != null || config) UiGroup {
        if (s != null) row { UiRow("Skills", icon = Icons.Rounded.AutoAwesome, value = "${s.list.size}", chevron = true, onClick = onSkills) }
        if (config) {
            row { UiRow("MCP Servers", icon = UiIcons.Servers, value = mcp?.takeIf { it.harness == a.id }?.servers?.size?.toString(), chevron = true, onClick = onMcp) }
            row { UiRow("CLI Settings", icon = Icons.Rounded.Tune, chevron = true, onClick = onConfig) }
        }
    }
    UiGroup { row { UiActionRow("Remove ${a.name}", icon = androidx.compose.material.icons.Icons.Rounded.Delete, destructive = true, onClick = onRemove) } }
}

/** What a new chat of [agent] starts with ([LaunchPrefs.agentDefault]), from the models that New Chat lists, and the row of the hidden ones. */
@Composable
private fun DefaultModel(mttyd: Mttyd, agent: String, launch: LaunchPrefs, onModels: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val hidden by remember { HiddenModels(context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)) }.map.collectAsState()
    val lists by mttyd.models.collectAsState()
    val harnesses by mttyd.harness.collectAsState()
    LaunchedEffect(agent, harnesses) { modelSources(agent).filter { it in harnesses }.forEach { mttyd.send("models", "harness" to it) } }
    val changes by launch.defaultsChanged.collectAsState()
    val d = remember(agent, changes) { launch.agentDefault(agent) }
    val picks = modelSources(agent).flatMap { h -> lists[h]?.list.orEmpty().filter { it.usable && it.id !in hidden[h].orEmpty() }.map { h to it } }
    // The source and the id: two sources can have the same id.
    val picked = d?.let { (it.source ?: realHarness(agent, it.model, lists)) to it.model }
    fun levels(source: String, id: String): List<String> =
        (lists[source]?.list?.firstOrNull { it.id == id && it.hasEfforts && source == "claude" }?.efforts ?: newChatEfforts(source, id, lists)).filter { it != "default" }
    val named = picks.map { (h, m) -> sourceLabel(h, m) }.distinct().size > 1
    val options = listOf<Pair<Pair<String, String>?, String>>(null to "Last used") +
        listOfNotNull(picked).filter { k -> picks.none { (h, m) -> h == k.first && m.id == k.second } }.map { it to (modelShownName(it.second, lists[it.first]?.list) ?: it.second) } +
        picks.map { (h, m) -> (h to m.id) to modelName(m.name) + if (named) " · ${sourceLabel(h, m)}" else "" }
    UiGroup(header = "Models", footer = lists[agent]?.takeIf { it.list.isEmpty() }?.let { it.info.ifBlank { "The first chat brings the model list." } }) {
        row {
            PickListRow("Default model", options, picked, Icons.Rounded.Psychology) { k ->
                launch.setAgentDefault(agent, k?.let { (h, id) -> AgentDefault(id, h, d?.effort?.takeIf { it in levels(h, id) }) })
            }
        }
        val efforts = picked?.let { (h, id) -> levels(h, id) }.orEmpty()
        if (d != null && efforts.isNotEmpty()) row {
            PickListRow(
                "Default effort", listOf<Pair<String?, String>>(null to "Default") + (listOfNotNull(d.effort) + efforts).distinct().map { it to it.replaceFirstChar { c -> c.uppercase() } }, d.effort, UiIcons.Settings,
            ) { launch.setAgentDefault(agent, d.copy(effort = it)) }
        }
        row { UiRow("Visible models", icon = Icons.AutoMirrored.Rounded.ViewList, chevron = true, onClick = onModels) }
    }
}
