package com.spizganed.mtty

import androidx.compose.material.icons.automirrored.rounded.Login

import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Settings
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
import androidx.compose.material3.MaterialTheme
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
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val system by mttyd.agentSetup.system.collectAsState()
    LaunchedEffect(Unit) { mttyd.agentSetup.refreshSystem() }
    var removing by remember { mutableStateOf<Agent?>(null) }
    GlassAgents(mttyd, agents, system, onOpen, onRemove = { removing = it })
    removing?.let { a ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${a.name}?") },
            text = { Text("The program is deleted from the Linux system. Your chats and settings stay. You can install it again later.") },
            confirmButton = { TextButton({ mttyd.agentSetup.remove(a.id); removing = null }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } },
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
    androidx.compose.foundation.layout.Box(
        modifier.fillMaxWidth().height(180.dp).clip(Corners.large).background(LocalAppColors.current.terminal)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, Corners.large).padding(Space.sm),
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

/** The command that prints the version of an agent. The folders of its program are on the PATH. */
private fun versionCommand(id: String) = "PATH=\$HOME/.local/bin:\$HOME/.opencode/bin:\$PATH; ${when (id) { "antigravity" -> "agy"; "cursor" -> "cursor-agent"; "deepseek" -> "dsh"; else -> id }} --version 2>&1 | head -1"

/**
 * The page of one agent: its version, an update, its accounts, the models, and the removal. [onAccounts] is null when
 * the agent has no accounts page (Codex): the page says how to sign in. [onRemoved] runs after a remove starts.
 */
@Composable
fun AgentPage(mttyd: Mttyd, a: Agent, launch: LaunchPrefs, onAccounts: (() -> Unit)?, onModels: () -> Unit, onRemoved: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val userland = (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).userland
    var version by remember(a.id) { mutableStateOf("…") }
    var removing by remember { mutableStateOf(false) }
    // The version is read again after an install ends (busy goes from "install" to null).
    LaunchedEffect(a.id, a.busy, a.installed) {
        if (a.busy != null || !a.installed) return@LaunchedEffect
        val d = userland.installed.value ?: return@LaunchedEffect
        version = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val out = StringBuilder(); userland.runIn(d, versionCommand(a.id)) { out.append(it) }; out.toString().trim().ifBlank { "unknown" }
        }
    }
    GlassAgentPage(mttyd, a, launch, version, onAccounts, onModels, onRemove = { removing = true })
    if (removing) AlertDialog(
        onDismissRequest = { removing = false },
        title = { Text("Remove ${a.name}?") },
        text = { Text("The program is deleted from the Linux system. Your chats and settings stay. You can install it again later.") },
        confirmButton = { TextButton({ mttyd.agentSetup.remove(a.id); removing = false; onRemoved() }) { Text("Remove", color = cs.error) } },
        dismissButton = { TextButton({ removing = false }) { Text("Cancel") } },
    )
}

/**
 * Antigravity: the quotas. The sign-in is the Account group above (AgentSignIn). A Gemini key of Oh My Pi needs no sign-in.
 * Check usage runs /usage in a hidden window (agy shows quotas only there): up to a minute.
 */
@Composable
private fun AntigravityCard(mttyd: Mttyd, launch: LaunchPrefs) {
    val cs = MaterialTheme.colorScheme
    val usage by mttyd.agentSetup.agyUsage.collectAsState()
    val loading by mttyd.agentSetup.agyLoading.collectAsState()
    Column(Modifier.fillMaxWidth().clip(Corners.large).background(cs.surface).padding(Space.lg)) {
        Text("Usage", color = cs.onSurface, fontWeight = FontWeight.SemiBold)
        Text("The quotas of your Google account. A Google Gemini key in Oh My Pi accounts needs no sign-in.", Modifier.padding(top = Space.xs), color = cs.onSurfaceVariant, fontSize = TextSize.small)
        Row(Modifier.padding(top = Space.sm), horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
            if (loading) WorkingSpinner() else Button({ mttyd.agentSetup.checkAgyUsage() }) { Text("Check usage") }
        }
        usage?.let { u ->
            u.error?.let { Text(it, Modifier.padding(top = Space.sm), color = cs.error, fontSize = TextSize.small) }
            if (u.account.isNotBlank()) Text(u.account, Modifier.padding(top = Space.sm), color = cs.onSurfaceVariant, fontSize = TextSize.caption)
            u.groups.forEach { g ->
                Text(g.name, Modifier.padding(top = Space.md), color = cs.onSurface, fontSize = TextSize.caption, fontWeight = FontWeight.SemiBold)
                g.limits.forEach { l ->
                    Row(Modifier.fillMaxWidth().padding(top = Space.xs)) {
                        Text(l.label, Modifier.weight(1f), color = cs.onSurfaceVariant, fontSize = TextSize.small)
                        Text(l.pct?.let { "%.1f %% left".format(it) } ?: "", color = cs.onSurface, fontSize = TextSize.small)
                    }
                    l.pct?.let { androidx.compose.material3.LinearProgressIndicator(progress = { (it / 100.0).toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 2.dp)) }
                    if (l.note.isNotBlank()) Text(l.note, color = cs.onSurfaceVariant, fontSize = TextSize.caption)
                }
            }
        }
    }
}

/** Agents in the Glass style: Updates as the first group, then one group of every agent with its state and its action. */
@Composable
private fun GlassAgents(mttyd: Mttyd, agents: List<Agent>, system: SystemUpdate, onOpen: (Agent) -> Unit, onRemove: (Agent) -> Unit) {
    var showLog by remember { mutableStateOf(false) }
    GlassGroup(header = "Updates", footer = "Updates the Linux system and every installed agent.") {
        row {
            GlassRow(
                "Update all", detail = if (system.running) (if (system.steps > 0) "Step ${system.step.coerceAtMost(system.steps)} of ${system.steps}" else "Starting") else null,
                trailing = if (system.running) ({ WorkingSpinner() }) else null, enabled = !system.running,
            ) { showLog = true; mttyd.agentSetup.updateAll() }
        }
        if (system.running) row { GlassBar(if (system.steps > 0) system.step.toFloat() / system.steps else 0f, Modifier.padding(GlassTokens.margin)) }
    }
    system.error?.let { GlassNote(it, error = true) }
    androidx.compose.animation.AnimatedVisibility(system.log.isNotEmpty() && (system.running || showLog || system.error != null)) { LogBox(system.log, Modifier.padding(bottom = GlassTokens.margin)) }
    GlassGroup(header = "Agents", footer = "Tap an installed agent for its version, accounts and models. Hold it to remove it.") {
        agents.forEach { a ->
            row {
                Column {
                    GlassRow(
                        a.name, detail = a.about.substringBefore(". ").trimEnd('.') + ".", copy = false,
                        leading = brandOfHarness(a.id)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, glassPaletteOf().label, 24.dp) } },
                        chevron = a.installed && a.busy == null,
                        onLongClick = if (a.installed && a.busy == null) ({ onRemove(a) }) else null,
                        onClick = if (a.installed && a.busy == null) ({ onOpen(a) }) else null,
                        trailing = when {
                            a.busy != null -> ({ WorkingSpinner() })
                            !a.installed -> ({ GlassButton("Install", icon = androidx.compose.material.icons.Icons.Rounded.Download) { mttyd.agentSetup.install(a.id) } })
                            else -> ({ InstalledMark() })
                        },
                    )
                    androidx.compose.animation.AnimatedVisibility(a.log.isNotEmpty() && (a.busy != null || a.error != null)) { LogBox(a.log, Modifier.padding(horizontal = GlassTokens.margin).padding(bottom = GlassTokens.gap)) }
                    a.error?.let { GlassNote(it, error = true) }
                }
            }
        }
    }
}

/** The page of one agent in the Glass style: about and version, then account and models, then Remove in red at the end. */
@Composable
private fun GlassAgentPage(mttyd: Mttyd, a: Agent, launch: LaunchPrefs, version: String, onAccounts: (() -> Unit)?, onModels: () -> Unit, onRemove: () -> Unit) {
    GlassGroup(footer = a.about) {
        row { GlassRow("Version", value = if (a.installed) version else "Not installed") }
        row {
            if (a.busy != null) GlassRow(if (a.busy == "install") "Installing" else "Removing", trailing = { WorkingSpinner() })
            else GlassActionRow(if (a.installed) "Update" else "Install", icon = if (a.installed) androidx.compose.material.icons.Icons.Rounded.Refresh else androidx.compose.material.icons.Icons.Rounded.Download) { mttyd.agentSetup.install(a.id) }
        }
    }
    androidx.compose.animation.AnimatedVisibility(a.log.isNotEmpty() && (a.busy != null || a.error != null)) { LogBox(a.log, Modifier.padding(bottom = GlassTokens.margin)) }
    a.error?.let { GlassNote(it, error = true) }
    if (!a.installed) return
    if (a.login || a.key != null) {
        // The sign-in sheet (SignInSheet.kt), the same for every agent. An agent with no sign-in asks for its API key.
        var signing by remember(a.id) { mutableStateOf(false) }
        GlassGroup(header = "Account", footer = if (a.key != null) null else "Opens the sign-in of ${a.name}. A page opens in your browser where it needs one.") {
            row {
                GlassActionRow(
                    when { a.key == null -> "Sign In"; a.hasKey -> "Change the API Key"; else -> "Add an API Key" },
                    icon = if (a.key != null) androidx.compose.material.icons.Icons.Rounded.Key else androidx.compose.material.icons.Icons.AutoMirrored.Rounded.Login,
                ) { signing = true }
            }
        }
        AgentSignInSheet(mttyd, signing, a.id, a.name, keyName = a.key, onDone = { mttyd.agentSetup.refreshAgents() }, onDismiss = { signing = false })
    }
    if (a.id == "antigravity") GlassGroup(header = "Usage") { row { Box(Modifier.padding(GlassTokens.gap)) { AntigravityCard(mttyd, launch) } } }
    val changes by launch.defaultsChanged.collectAsState()
    val d = remember(a.id, changes) { launch.agentDefault(a.id) }
    GlassGroup(header = "Account and models", footer = if (onAccounts == null) signInHint(a.id) else if (d == null) "No default model. Pick one in New chat and tap \"Make this the default\"." else null) {
        if (onAccounts != null) row { GlassRow("Accounts and keys", icon = androidx.compose.material.icons.Icons.Rounded.Key, chevron = true, onClick = onAccounts) }
        row { GlassRow("Models in the list", icon = androidx.compose.material.icons.Icons.AutoMirrored.Rounded.ViewList, chevron = true, onClick = onModels) }
        if (d != null) {
            row { GlassRow("Default model", icon = androidx.compose.material.icons.Icons.Rounded.Psychology, value = d.model + (d.effort?.let { " · $it" } ?: "")) }
            row { GlassActionRow("Remove the default", icon = androidx.compose.material.icons.Icons.Rounded.Close) { launch.setAgentDefault(a.id, null) } }
        }
    }
    GlassGroup { row { GlassActionRow("Remove ${a.name}", icon = androidx.compose.material.icons.Icons.Rounded.Delete, destructive = true, onClick = onRemove) } }
}
