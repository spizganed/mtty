package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.automirrored.rounded.Login

import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.foundation.border
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontFamily

/** The agents page of Settings: each agent is installed or removed here. A new app has none installed. */
@Composable
fun AgentsPanel(mttyd: Mttyd, agents: List<Agent>, onOpen: (Agent) -> Unit) {
    val system by mttyd.agentSetup.system.collectAsState()
    LaunchedEffect(Unit) { mttyd.agentSetup.refreshSystem() }
    var removing by remember { mutableStateOf<Agent?>(null) }
    UiAgents(mttyd, agents, system, onOpen, onRemove = { removing = it })
    removing?.let { a ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${a.name}?") },
            text = { Text("The program is deleted from the Linux system. Your chats and settings stay. You can install it again later.") },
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

/** What the sign-in of an agent needs, for an agent that has no accounts page of its own. */
private fun signInHint(id: String) = when (id) {
    "codex" -> "Sign In above opens the ChatGPT sign-in page. Or set an OpenAI API key in the environment."
    "antigravity" -> "Sign In above opens the Google sign-in page. Or use a Google Gemini key in Oh My Pi accounts."
    "cursor" -> "Sign In above opens the Cursor sign-in page."
    "grok" -> "Sign In above opens the sign-in page of xAI. Or put XAI_API_KEY in ~/.config/mtty/omp.env."
    "hermes" -> "Sign In above runs the provider wizard of Hermes: pick a provider, then its key, sign-in page or model."
    "deepseek" -> "Put DEEPSEEK_API_KEY in ~/.dsh/.env, or another provider in ~/.dsh/cordis.patch.yml."
    else -> "This agent has no account page. Sign in from a shell session."
}

/**
 * The page of one agent: its version, an update, its accounts, the models, and the removal. [onAccounts] is null when
 * the agent has no accounts page (Codex): the page says how to sign in. [onRemoved] runs after a remove starts.
 */
@Composable
fun AgentPage(mttyd: Mttyd, a: Agent, launch: LaunchPrefs, onAccounts: (() -> Unit)?, onModels: () -> Unit, onSkills: () -> Unit, onRemoved: () -> Unit, afterSkills: @Composable () -> Unit = {}) {
    // The version comes from mttyd (tools-info), not from a shell. It is asked again after an install ends (busy goes to null).
    val tools by mttyd.agentSetup.tools.collectAsState()
    var removing by remember { mutableStateOf(false) }
    LaunchedEffect(a.id, a.busy, a.installed) {
        if (a.busy == null && a.installed) mttyd.agentSetup.refreshTools()
    }
    val version = tools[a.id]?.let { it.version ?: "unknown" } ?: "…"
    UiAgentPage(mttyd, a, launch, version, onAccounts, onModels, onSkills, afterSkills, onRemove = { removing = true })
    if (removing) AlertDialog(
        onDismissRequest = { removing = false },
        title = { Text("Remove ${a.name}?") },
        text = { Text("The program is deleted from the Linux system. Your chats and settings stay. You can install it again later.") },
        confirmButton = { UiAlertButton("Remove", destructive = true) { mttyd.agentSetup.remove(a.id); removing = false; onRemoved() } },
        dismissButton = { UiAlertButton("Cancel") { removing = false } },
    )
}

/**
 * Antigravity: Orchestrator planner/executor models (settings.json) and live account quotas (`agy -p "/usage"`).
 */
@Composable
private fun AntigravityCard(mttyd: Mttyd, launch: LaunchPrefs) {
    val p = uiPaletteOf()
    val usage by mttyd.agentSetup.agyUsage.collectAsState()
    val loading by mttyd.agentSetup.agyLoading.collectAsState()
    val orch by mttyd.agentSetup.agyOrchestrator.collectAsState()
    var orchPart by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { mttyd.agentSetup.loadAgyOrchestrator() }
    orch?.let { o ->
        UiGroup(header = "Orchestrator", footer = "Planner and Executor models saved in ~/.gemini/antigravity-cli/settings.json.") {
            row {
                UiExpandRow("Planner", o.planner, orchPart == "planner", { orchPart = if (orchPart == "planner") null else "planner" }, Icons.Rounded.Psychology) {
                    o.planners.forEach { opt ->
                        val on = opt == o.planner
                        UiRow(opt, copy = false, trailing = { if (on) Icon(Icons.Rounded.Check, "In use", Modifier.size(22.dp), tint = p.accent) }) {
                            if (!on) mttyd.agentSetup.setAgyOrchestrator(planner = opt)
                            orchPart = null
                        }
                    }
                }
            }
            row {
                UiExpandRow("Executor", o.executor, orchPart == "executor", { orchPart = if (orchPart == "executor") null else "executor" }, UiIcons.Settings) {
                    o.executors.forEach { opt ->
                        val on = opt == o.executor
                        UiRow(opt, copy = false, trailing = { if (on) Icon(Icons.Rounded.Check, "In use", Modifier.size(22.dp), tint = p.accent) }) {
                            if (!on) mttyd.agentSetup.setAgyOrchestrator(executor = opt)
                            orchPart = null
                        }
                    }
                }
            }
        }
    }
    UiGroup(header = "Usage", footer = "The quotas of your Google account. A Google Gemini key in Oh My Pi accounts needs no sign-in.") {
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
                                Text(l.pct?.let { "%.1f %% left".format(it) } ?: "", style = UiTokens.footnote, color = p.label)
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
    UiGroup(header = "Updates", footer = "Updates the Linux system and every installed agent.") {
        row {
            if (system.running) UiRow(
                "Update all", detail = if (system.steps > 0) "Step ${system.step.coerceAtMost(system.steps)} of ${system.steps}" else "Starting", detailLines = 1,
                trailing = { WorkingSpinner() }, enabled = false,
            )
            else UiActionRow("Update all", icon = Icons.Rounded.Refresh) { showLog = true; mttyd.agentSetup.updateAll() }
        }
        if (system.running) row { UiBar(if (system.steps > 0) system.step.toFloat() / system.steps else 0f, Modifier.padding(UiTokens.margin)) }
    }
    system.error?.let { UiNote(it, error = true) }
    UiReveal(system.log.isNotEmpty() && (system.running || showLog || system.error != null)) { LogBox(system.log, Modifier.padding(bottom = UiTokens.margin)) }
    val (full, extra) = agents.partition { it.id in FULL_AGENTS }
    AgentGroup(mttyd, "Fully supported", "Tested before each release. Tap an installed agent for its version, accounts and models. Hold it to remove it.", full, onOpen, onRemove)
    if (extra.isNotEmpty()) AgentGroup(mttyd, "Extra", "They work in mtty, but nobody tests them before each release.", extra, onOpen, onRemove)
}

/** The agents that are tested before each release (`docs/RELEASES.md`). The others are "Extra": nothing of them is cut. */
internal val FULL_AGENTS = setOf("claude", "codex", "opencode", "antigravity", "pi", "pimono")

/** One group of agents, each with its state and its action. */
@Composable
private fun AgentGroup(mttyd: Mttyd, header: String, footer: String, agents: List<Agent>, onOpen: (Agent) -> Unit, onRemove: (Agent) -> Unit) {
    UiGroup(header = header, footer = footer) {
        agents.forEach { a ->
            row {
                Column {
                    UiRow(
                        a.name, detail = a.about.substringBefore(". ").trimEnd('.') + ".", detailLines = 1, copy = false,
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
private fun UiAgentPage(mttyd: Mttyd, a: Agent, launch: LaunchPrefs, version: String, onAccounts: (() -> Unit)?, onModels: () -> Unit, onSkills: () -> Unit, afterSkills: @Composable () -> Unit, onRemove: () -> Unit) {
    UiGroup(footer = a.about) {
        row { UiRow("Version", value = if (a.installed) version else "Not installed") }
        row {
            if (a.busy != null) UiRow(if (a.busy == "install") "Installing" else "Removing", trailing = { WorkingSpinner() })
            else UiActionRow(if (a.installed) "Update" else "Install", icon = if (a.installed) androidx.compose.material.icons.Icons.Rounded.Refresh else androidx.compose.material.icons.Icons.Rounded.Download) { mttyd.agentSetup.install(a.id) }
        }
    }
    UiReveal(a.log.isNotEmpty() && (a.busy != null || a.error != null)) { LogBox(a.log, Modifier.padding(bottom = UiTokens.margin)) }
    a.error?.let { UiNote(it, error = true) }
    if (!a.installed) return
    if (a.login || a.key != null) {
        // The sign-in sheet (SignInSheet.kt), the same for every agent. An agent with no sign-in asks for its API key.
        var signing by remember(a.id) { mutableStateOf(false) }
        UiGroup(header = "Account", footer = if (a.key != null) null else "Opens the sign-in of ${a.name}. A page opens in your browser where it needs one.") {
            row {
                UiActionRow(
                    when { a.key == null -> "Sign In"; a.hasKey -> "Change the API Key"; else -> "Add an API Key" },
                    icon = if (a.key != null) androidx.compose.material.icons.Icons.Rounded.Key else androidx.compose.material.icons.Icons.AutoMirrored.Rounded.Login,
                ) { signing = true }
            }
        }
        AgentSignInSheet(mttyd, signing, a.id, a.name, keyName = a.key, onDone = { mttyd.agentSetup.refreshAgents() }, onDismiss = { signing = false })
    }
    if (a.id == "antigravity") AntigravityCard(mttyd, launch)
    val changes by launch.defaultsChanged.collectAsState()
    val d = remember(a.id, changes) { launch.agentDefault(a.id) }
    UiGroup(header = "Account and models", footer = if (onAccounts == null) signInHint(a.id) else if (d == null) "No default model. Pick one in New chat and tap \"Make this the default\"." else null) {
        if (onAccounts != null) row { UiRow("Accounts and keys", icon = androidx.compose.material.icons.Icons.Rounded.Key, chevron = true, onClick = onAccounts) }
        row { UiRow("Models in the list", icon = androidx.compose.material.icons.Icons.AutoMirrored.Rounded.ViewList, chevron = true, onClick = onModels) }
        if (d != null) {
            row { UiRow("Default model", icon = androidx.compose.material.icons.Icons.Rounded.Psychology, value = d.model + (d.effort?.let { " · $it" } ?: "")) }
            row { UiActionRow("Clear Default", icon = androidx.compose.material.icons.Icons.Rounded.Close) { launch.setAgentDefault(a.id, null) } }
        }
    }
    AgentSkillsRow(mttyd, a.id, onSkills)
    afterSkills()
    UiGroup { row { UiActionRow("Remove ${a.name}", icon = androidx.compose.material.icons.Icons.Rounded.Delete, destructive = true, onClick = onRemove) } }
}
