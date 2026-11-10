package com.spizganed.meowtty

import androidx.compose.material3.MaterialTheme

import androidx.compose.foundation.rememberScrollState

import androidx.compose.foundation.verticalScroll

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

/**
 * The Tools tab of the Glass style: the agents (install, remove), the modules (whiskerADB, Android app builds) and the desktop.
 * Same actions as Settings, Agents and Developer tools; the layout is Glass: a large title and grouped rows with one capsule button each.
 */
@Composable
fun GlassTools(agentd: Agentd, onDesktop: () -> Unit) {
    val p = glassPalette()
    val haze = LocalGlassHaze.current
    val agents by agentd.agentSetup.agents.collectAsState()
    val userland = (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).userland
    val distro by userland.installed.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var line by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(MODULES.filter { userland.moduleInstalled(it) }.map { it.id }.toSet()) }
    var removing by remember { mutableStateOf<Agent?>(null) }
    LaunchedEffect(Unit) { agentd.agentSetup.refreshAgents() }
    fun install(m: ModuleDef) {
        error = null; busy = m.id; line = "Starting"
        scope.launch { error = userland.installModule(m) { line = it.take(60) }; done = MODULES.filter { userland.moduleInstalled(it) }.map { it.id }.toSet(); busy = null }
    }
    // Grouped lists (Apple): the agents, the modules, the desktop. One grey capsule button for each row; a remove asks first.
    GlassFrame("Tools") {
        Column(
            Modifier.fillMaxSize().let { m -> if (haze != null) m.hazeSource(haze) else m }.verticalScroll(rememberScrollState())
                .padding(start = GlassTokens.margin, end = GlassTokens.margin, bottom = GlassTabBarHeight + 48.dp),
        ) {
            GlassGroup(header = "Agents") {
                agents.forEach { a ->
                    row {
                        GlassRow(
                            a.name, copy = false, detail = if (a.busy != null) a.line.ifBlank { if (a.busy == "install") "Installing" else "Removing" } else a.about.substringBefore(". ").trimEnd('.') + ".",
                            leading = brandOfHarness(a.id)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, 24.dp) } },
                            trailing = {
                                when {
                                    a.busy != null -> GlassSpinner()
                                    a.installed -> GlassButton("Remove") { removing = a }
                                    else -> GlassButton("Install") { agentd.agentSetup.install(a.id) }
                                }
                            },
                        )
                    }
                }
            }
            GlassGroup(header = "Modules", footer = error) {
                MODULES.forEach { m ->
                    val fits = distro?.let { it in m.distros } ?: false
                    row {
                        GlassRow(
                            m.label, detail = when { busy == m.id -> line; fits -> m.line; else -> "Needs ${m.distros.joinToString(" or ") { it.label }}." },
                            trailing = {
                                when {
                                    busy == m.id -> GlassSpinner()
                                    fits -> GlassButton(if (m.id in done) "Update" else "Install", enabled = busy == null) { install(m) }
                                }
                            },
                        )
                    }
                }
            }
            GlassGroup(header = "Desktop") {
                row { GlassRow("Linux Desktop", detail = "KDE Plasma or XFCE. Install and open it in Settings.", icon = Icons.Rounded.DesktopWindows, chevron = true, onClick = onDesktop) }
            }
        }
    }
    // Apple: an alert before an action that destroys data. The destructive button is red, with Cancel.
    removing?.let { a ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${a.name}?") },
            text = { Text("The program goes. Your chats and logins stay.") },
            confirmButton = { androidx.compose.material3.TextButton({ agentd.agentSetup.remove(a.id); removing = null }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { androidx.compose.material3.TextButton({ removing = null }) { Text("Cancel") } },
        )
    }
}
