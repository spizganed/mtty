package com.spizganed.mtty

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Adb
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

/**
 * The Tools page of the Glass style. Agents: each installed agent with its version, size and sign-in state, "Update available" when npm
 * has a newer version, and Open, Update and Remove. Modules (agentADB, Android app builds): size, version, Install or Update. Under them
 * the links to Servers and to Scheduled Chats. [onOpenAgent] opens the agents page of Settings; [onSchedules] opens Settings, Scheduled
 * chats. A link with no callback does not show. The facts come from mttyd (`tools-info`): a row shows grey bars until its answer comes.
 */
@Composable
fun GlassTools(mttyd: Mttyd, onMenu: () -> Unit, onAdb: () -> Unit, onOpenAgent: (() -> Unit)? = null, onSchedules: (() -> Unit)? = null) {
    val haze = LocalGlassHaze.current
    val userland = (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).userland
    val nav = LocalSessionNav.current
    val distro by userland.installed.collectAsState()
    val moduleLog by userland.log.collectAsState()
    val agents by mttyd.agentSetup.agents.collectAsState()
    val tools by mttyd.agentSetup.tools.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var line by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<Agent?>(null) }
    var usageOpen by remember { mutableStateOf(false) }
    var procsOpen by remember { mutableStateOf(false) }
    var metricsOpen by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(MODULES.filter { userland.moduleInstalled(it) }.map { it.id }.toSet()) }
    LaunchedEffect(Unit) { mttyd.agentSetup.refreshAgents() }
    // The first look uses what mttyd knows; after an install, an update or a remove ends, mttyd looks again.
    val working = agents.count { it.busy != null }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(working, done) { mttyd.agentSetup.refreshTools(fresh = !first); first = false }
    fun install(m: ModuleDef) {
        error = null; busy = m.id; line = "Starting"
        scope.launch {
            val before = m.id !in done
            error = userland.installModule(m) { line = it.take(60) }; done = MODULES.filter { userland.moduleInstalled(it) }.map { it.id }.toSet(); busy = null
            // agentADB needs ADB to reach this phone: a first install goes on to the setup page.
            if (m.id == "agentadb" && before && error == null && m.id in done) onAdb()
        }
    }
    val installed = agents.filter { it.installed || it.busy != null }
    if (usageOpen) UsageAllPage(mttyd) { usageOpen = false }
    if (procsOpen) ProcessesPage(mttyd) { procsOpen = false }
    if (metricsOpen) MetricsPage(mttyd) { metricsOpen = false }
    GlassFrame("Tools", menu = onMenu) {
        Column(
            Modifier.fillMaxSize().let { m -> if (haze != null) m.hazeSource(haze) else m }.verticalScroll(rememberScrollState())
                .padding(start = GlassTokens.margin, end = GlassTokens.margin, bottom = glassFoot()),
        ) {
            // The usage of every agent and account, with no chat open (UsageAllPage).
            GlassGroup {
                row { GlassRow("Usage", icon = androidx.compose.material.icons.Icons.Rounded.DataUsage, detail = "The limits of every account, and the tokens of all chats", chevron = true) { usageOpen = true } }
                // Every process of the Linux system with its RAM, CPU and writes (ProcessesPage).
                row { GlassRow("Processes", icon = androidx.compose.material.icons.Icons.Rounded.Memory, detail = "What runs now: RAM, CPU, disk writes, and Stop", chevron = true) { procsOpen = true } }
                // CPU, writes, memory, frames and battery over an hour, a day or a week (MetricsPage).
                row { GlassRow("Metrics", icon = Icons.Rounded.Insights, detail = "What mtty costs the phone over time, frame times too", chevron = true) { metricsOpen = true } }
            }
            if (agents.isNotEmpty()) GlassGroup(
                header = "Agents",
                footer = if (installed.isEmpty()) "No agent is installed. Install one in Settings, Agents." else "An update installs the newest version. Your chats and settings stay.",
            ) {
                installed.forEach { a ->
                    val info = tools[a.id]
                    row { AgentToolRow(mttyd, a, info, onOpenAgent, onRemove = { removing = a }) }
                    if (a.log.isNotEmpty() && (a.busy != null || a.error != null)) row { LogBox(a.log, Modifier.padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap)) }
                }
            }
            GlassGroup(header = "Modules", footer = error) {
                MODULES.forEach { m ->
                    val fits = distro?.let { it in m.distros } ?: false
                    val on = m.id in done
                    val info = tools[m.id]
                    row {
                        GlassInfoRow(
                            m.label, icon = moduleIcon(m), copy = true,
                            detail = when { busy == m.id -> line; fits -> m.line; else -> "Needs ${m.distros.joinToString(" or ") { it.label }}." },
                            status = if (on) "Installed" else null, tone = PillTone.Good, statusIcon = if (on) Icons.Rounded.CheckCircle else null,
                            facts = when {
                                on && info != null -> listOfNotNull(info.version?.let { "v$it" }, if (info.bytes > 0) bytesText(info.bytes) else null)
                                on -> emptyList()
                                else -> listOf("About ${m.sizeMb} MB")
                            },
                            loading = busy == m.id || (on && info == null),
                            actions = if (!fits || busy == m.id) emptyList() else listOfNotNull(
                                if (on && m.id == "agentadb") RowAction("Open", Icons.Rounded.Adb) { onAdb() } else null,
                                RowAction(if (on) "Update" else "Install", if (on) Icons.Rounded.Refresh else Icons.Rounded.Download, enabled = busy == null) { install(m) },
                            ),
                        )
                    }
                }
            }
            // The output of a module install, live and after a failure.
            GlassReveal(moduleLog.isNotEmpty() && (busy != null || error != null)) { LogBox(moduleLog, Modifier.padding(bottom = GlassTokens.margin)) }
            if (nav != null || onSchedules != null) GlassGroup(header = "More") {
                if (nav != null) row { GlassRow("Servers", "Programs that keep running: state, address and log.", icon = Icons.Rounded.Dns, chevron = true) { nav.services() } }
                if (onSchedules != null) row { GlassRow("Scheduled Chats", "Chats that start at a set time.", icon = Icons.Rounded.Schedule, chevron = true) { onSchedules() } }
            }
        }
    }
    removing?.let { a ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${a.name}?") },
            text = { Text("The program is deleted from the Linux system${tools[a.id]?.bytes?.takeIf { it > 0 }?.let { " (${bytesText(it)})" } ?: ""}. Your chats and settings stay. You can install it again later.") },
            confirmButton = { GlassAlertButton("Remove", destructive = true) { mttyd.agentSetup.remove(a.id); removing = null } },
            dismissButton = { GlassAlertButton("Cancel") { removing = null } },
        )
    }
}

/** One installed agent: its version, size and sign-in, and the actions Open, Update and Remove. */
@Composable
private fun AgentToolRow(mttyd: Mttyd, a: Agent, info: ToolInfo?, onOpen: (() -> Unit)?, onRemove: () -> Unit) {
    val p = glassPaletteOf()
    val working = a.busy != null
    val signed = info?.signedIn
    val status = when {
        working -> if (a.busy == "install") "Updating" else "Removing"
        info?.update == true -> "Update available"
        signed == true -> "Signed in"
        signed == false -> "Sign in needed"
        else -> null
    }
    val tone = when { working || info?.update == true || signed == false -> PillTone.Act; else -> PillTone.Good }
    GlassInfoRow(
        a.name,
        detail = when {
            working -> a.line.ifBlank { "Working" }
            info?.update == true -> "v${info.version} now, v${info.latest} is available."
            else -> null
        },
        leading = brandOfHarness(a.id)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, 24.dp) } },
        icon = if (brandOfHarness(a.id)?.let { hasBrandIcon(it) } == true) null else Icons.Rounded.SmartToy,
        status = status, tone = tone,
        statusIcon = when { working -> null; info?.update == true -> Icons.Rounded.Download; signed == true -> Icons.Rounded.CheckCircle; else -> null },
        facts = if (info == null) emptyList() else listOfNotNull(
            // With an update the detail line names both versions: the pill would say it twice.
            info.version?.takeIf { !info.update }?.let { "v$it" }, if (info.bytes > 0) bytesText(info.bytes) else null,
            // The sign-in state shows as a pill of its own when the status pill says "Update available".
            if (info.update && signed != null) (if (signed) "Signed in" else "Not signed in") else null,
        ),
        loading = info == null || working,
        error = a.error,
        actions = if (working) emptyList() else listOfNotNull(
            onOpen?.let { RowAction("Open", Icons.Rounded.OpenInNew, onClick = it) },
            // Update only when a newer version is out: on the newest version the button did nothing useful (the user asked to cut it).
            if (info?.update == true) RowAction("Update", Icons.Rounded.Refresh) { mttyd.agentSetup.install(a.id) } else null,
        ),
        // Remove is rare: in the More menu, not a red button on every agent.
        menu = if (working) emptyList() else listOf(RowAction("Remove", Icons.Rounded.Delete, destructive = true, onClick = onRemove)),
    )
}

/** Green: the agent or module is installed (the color rule: green is done and on). */
@Composable
internal fun InstalledMark() {
    androidx.compose.material3.Icon(Icons.Rounded.CheckCircle, "Installed", Modifier.size(22.dp), tint = glassPaletteOf().green)
}
