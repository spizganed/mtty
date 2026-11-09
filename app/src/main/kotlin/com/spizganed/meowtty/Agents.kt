package com.spizganed.meowtty

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp

/** The agents page of Settings: each agent is installed or removed here. A new app has none installed. */
@Composable
fun AgentsPanel(agentd: Agentd, agents: List<Agent>, onOpen: (Agent) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val system by agentd.agentSetup.system.collectAsState()
    LaunchedEffect(Unit) { agentd.agentSetup.refreshSystem() }
    var removing by remember { mutableStateOf<Agent?>(null) }
    Spacer(Modifier.height(Space.sm))
    SystemUpdateCard(agentd, system)
    Spacer(Modifier.height(Space.sm))
    agents.forEach { a ->
        Column(Modifier.fillMaxWidth().padding(top = Space.sm).clip(Corners.large).background(MaterialTheme.colorScheme.surface).padding(horizontal = Space.lg, vertical = Space.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                brandOfHarness(a.id)?.let { b ->
                    if (hasBrandIcon(b)) {
                        BrandIcon(b, MaterialTheme.colorScheme.primary, 18.dp)
                        Spacer(Modifier.width(10.dp))
                    }
                }
                Text(a.name, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.heading)
                when {
                    a.busy != null -> WorkingSpinner()
                    a.installed -> {
                        // The page of this agent (version, update, accounts, models, remove), then the installed mark and the bin.
                        IconButton({ onOpen(a) }) { Icon(Icons.Rounded.Settings, "${a.name} settings", tint = MaterialTheme.colorScheme.primary) }
                        Icon(Icons.Rounded.CheckCircle, "Installed", tint = MaterialTheme.colorScheme.primary)
                        IconButton({ removing = a }) { Icon(Icons.Rounded.Delete, "Remove ${a.name}", tint = muted) }
                    }
                    else -> Button({ agentd.agentSetup.install(a.id) }) { Text("Install") }
                }
            }
            Text(a.about.substringBefore(". ").trimEnd('.') + ".", color = muted, fontSize = TextSize.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // The output of the job in a small terminal: while it runs, and after a failure.
            androidx.compose.animation.AnimatedVisibility(a.log.isNotEmpty() && (a.busy != null || a.error != null)) { LogBox(a.log, Modifier.padding(top = Space.sm)) }
            a.error?.let { Text(it, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.error, fontSize = TextSize.small, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        }
    }
    removing?.let { a ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${a.name}?") },
            text = { Text("The program is deleted from the Linux system. Your chats and settings stay. You can install it again later.") },
            confirmButton = { TextButton({ agentd.agentSetup.remove(a.id); removing = null }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } },
        )
    }
}

/**
 * One button updates the packages of the Linux system and each installed agent. While it runs: a progress bar by
 * steps, the step in work, and the output as a small terminal. The output of the last run stays below the button.
 */
@Composable
private fun SystemUpdateCard(agentd: Agentd, system: SystemUpdate) {
    val cs = MaterialTheme.colorScheme
    var showLog by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(Corners.large).background(cs.surface).padding(Space.lg)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Updates", color = cs.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.heading)
                Text("The Linux system and every agent", color = cs.onSurfaceVariant, fontSize = TextSize.caption)
            }
            if (system.running) WorkingSpinner()
            else Button({ showLog = true; agentd.agentSetup.updateAll() }) { Text("Update all") }
        }
        androidx.compose.animation.AnimatedVisibility(system.running) {
            Column(Modifier.padding(top = Space.md)) {
                val target = if (system.steps > 0) (system.step.toFloat() / system.steps).coerceIn(0f, 1f) else 0f
                val shown by androidx.compose.animation.core.animateFloatAsState(target, Motion.settle(), label = "update")
                androidx.compose.material3.LinearProgressIndicator({ shown }, Modifier.fillMaxWidth().height(6.dp).clip(Corners.pill), color = cs.primary, trackColor = cs.surfaceVariant)
                Text(
                    if (system.steps > 0) "Step ${system.step.coerceAtMost(system.steps)} of ${system.steps}" else "Starting",
                    Modifier.padding(top = Space.xs), color = cs.onSurfaceVariant, fontSize = TextSize.caption,
                )
            }
        }
        system.error?.let { Text(it, Modifier.padding(top = Space.sm), color = cs.error, fontSize = TextSize.small, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        // The output: open while it runs, and after a run until the page closes.
        androidx.compose.animation.AnimatedVisibility(system.log.isNotEmpty() && (system.running || showLog || system.error != null)) {
            LogBox(system.log, Modifier.padding(top = Space.md))
        }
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
    "codex" -> "Sign in from a shell session: run codex login. Or set an OpenAI API key in the environment."
    "antigravity" -> "Use Sign in above, or a Google Gemini key in Oh My Pi accounts."
    else -> "This agent has no account page. Sign in from a shell session."
}

/** The command that prints the version of an agent. The folders of its program are on the PATH. */
private fun versionCommand(id: String) = "PATH=\$HOME/.local/bin:\$HOME/.opencode/bin:\$PATH; ${if (id == "antigravity") "agy" else id} --version 2>&1 | head -1"

/**
 * The page of one agent: its version, an update, its accounts, the models, and the removal. [onAccounts] is null when
 * the agent has no accounts page (Codex): the page says how to sign in. [onRemoved] runs after a remove starts.
 */
@Composable
fun AgentPage(agentd: Agentd, a: Agent, launch: LaunchPrefs, onAccounts: (() -> Unit)?, onModels: () -> Unit, onRemoved: () -> Unit) {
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
    Spacer(Modifier.height(Space.sm))
    Column(Modifier.fillMaxWidth().clip(Corners.large).background(cs.surface).padding(Space.lg)) {
        Text(a.about, color = cs.onSurface, fontSize = TextSize.small)
        Spacer(Modifier.height(Space.sm))
        Text("Version", color = cs.onSurfaceVariant, fontSize = TextSize.caption)
        Text(if (a.installed) version else "Not installed", color = cs.onSurface, fontFamily = FontFamily.Monospace, fontSize = TextSize.small)
        Spacer(Modifier.height(Space.md))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
            if (a.busy != null) WorkingSpinner()
            else Button({ agentd.agentSetup.install(a.id) }) { Text(if (a.installed) "Update" else "Install") }
            if (a.busy != null) Text(if (a.busy == "install") "Installing" else "Removing", color = cs.onSurfaceVariant, fontSize = TextSize.caption)
        }
        androidx.compose.animation.AnimatedVisibility(a.log.isNotEmpty() && (a.busy != null || a.error != null)) { LogBox(a.log, Modifier.padding(top = Space.sm)) }
        a.error?.let { Text(it, Modifier.padding(top = Space.sm), color = cs.error, fontSize = TextSize.small, maxLines = 3, overflow = TextOverflow.Ellipsis) }
    }
    if (a.installed && a.id == "antigravity") {
        Spacer(Modifier.height(Space.md))
        AntigravityCard(agentd, launch)
    }
    if (a.installed) {
        Spacer(Modifier.height(Space.md))
        Column(Modifier.fillMaxWidth().clip(Corners.large).background(cs.surface).padding(Space.lg)) {
            Text("Account", color = cs.onSurface, fontWeight = FontWeight.SemiBold)
            if (onAccounts != null) OutlinedButton(onAccounts, Modifier.padding(top = Space.sm)) { Text("Accounts and keys") }
            else Text(signInHint(a.id), Modifier.padding(top = Space.xs), color = cs.onSurfaceVariant, fontSize = TextSize.small)
            Text("Models", Modifier.padding(top = Space.md), color = cs.onSurface, fontWeight = FontWeight.SemiBold)
            OutlinedButton(onModels, Modifier.padding(top = Space.sm)) { Text("Choose the models in the list") }
            Text("Default model", Modifier.padding(top = Space.md), color = cs.onSurface, fontWeight = FontWeight.SemiBold)
            val changes by launch.defaultsChanged.collectAsState()
            val d = remember(a.id, changes) { launch.agentDefault(a.id) }
            if (d == null) Text("None. Pick a model in New chat and tap \"Make this the default\".", Modifier.padding(top = Space.xs), color = cs.onSurfaceVariant, fontSize = TextSize.small)
            else {
                Text(d.model + (d.effort?.let { " · $it" } ?: ""), Modifier.padding(top = Space.xs), color = cs.onSurface, fontFamily = FontFamily.Monospace, fontSize = TextSize.small)
                TextButton({ launch.setAgentDefault(a.id, null) }) { Text("Remove the default") }
            }
        }
        Spacer(Modifier.height(Space.md))
        TextButton({ removing = true }) { Text("Remove ${a.name}", color = cs.error) }
    }
    if (removing) AlertDialog(
        onDismissRequest = { removing = false },
        title = { Text("Remove ${a.name}?") },
        text = { Text("The program is deleted from the Linux system. Your chats and settings stay. You can install it again later.") },
        confirmButton = { TextButton({ agentd.agentSetup.remove(a.id); removing = false; onRemoved() }) { Text("Remove", color = cs.error) } },
        dismissButton = { TextButton({ removing = false }) { Text("Cancel") } },
    )
}

/**
 * Antigravity: the sign-in and the quotas. Sign in opens agy in a terminal chat: choose "Google OAuth" (browser) or a Google Cloud project there.
 * A Gemini key of Oh My Pi needs no sign-in. Check usage runs /usage in a hidden window (agy shows quotas only there): up to a minute.
 */
@Composable
private fun AntigravityCard(agentd: Agentd, launch: LaunchPrefs) {
    val cs = MaterialTheme.colorScheme
    val usage by agentd.agentSetup.agyUsage.collectAsState()
    val loading by agentd.agentSetup.agyLoading.collectAsState()
    Column(Modifier.fillMaxWidth().clip(Corners.large).background(cs.surface).padding(Space.lg)) {
        Text("Sign in and usage", color = cs.onSurface, fontWeight = FontWeight.SemiBold)
        Text("Sign in with a Google account in a terminal chat, or add a Google Gemini key in Oh My Pi accounts.", Modifier.padding(top = Space.xs), color = cs.onSurfaceVariant, fontSize = TextSize.small)
        Row(Modifier.padding(top = Space.sm), horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton({ agentd.send("new", "harness" to "antigravity", *launch.fields()) }) { Text("Sign in") }
            if (loading) WorkingSpinner() else Button({ agentd.agentSetup.checkAgyUsage() }) { Text("Check usage") }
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
