package com.spizganed.mtty

import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.MaterialTheme

import androidx.compose.foundation.rememberScrollState

import androidx.compose.foundation.verticalScroll

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Adb
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

/**
 * The Tools page of the Glass style: the modules (agentADB, Android app builds). Settings has the agents and the desktop: no second
 * way to them here. The layout is Glass: a large title and grouped rows with one capsule button each.
 */
@Composable
fun GlassTools(mttyd: Mttyd, onMenu: () -> Unit, onAdb: () -> Unit) {
    val p = glassPalette()
    val haze = LocalGlassHaze.current
    val userland = (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).userland
    val distro by userland.installed.collectAsState()
    val moduleLog by userland.log.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var line by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(MODULES.filter { userland.moduleInstalled(it) }.map { it.id }.toSet()) }
    LaunchedEffect(Unit) { mttyd.agentSetup.refreshAgents() }
    fun install(m: ModuleDef) {
        error = null; busy = m.id; line = "Starting"
        scope.launch {
            val first = m.id !in done
            error = userland.installModule(m) { line = it.take(60) }; done = MODULES.filter { userland.moduleInstalled(it) }.map { it.id }.toSet(); busy = null
            // agentADB needs ADB to reach this phone: a first install goes on to the setup page.
            if (m.id == "agentadb" && first && error == null && m.id in done) onAdb()
        }
    }
    // Grouped lists (Apple). One grey capsule button for each module row.
    GlassFrame("Tools", menu = onMenu) {
        Column(
            Modifier.fillMaxSize().let { m -> if (haze != null) m.hazeSource(haze) else m }.verticalScroll(rememberScrollState())
                .padding(start = GlassTokens.margin, end = GlassTokens.margin, bottom = glassFoot()),
        ) {
            GlassGroup(header = "Modules", footer = error) {
                MODULES.forEach { m ->
                    val fits = distro?.let { it in m.distros } ?: false
                    row {
                        GlassRow(
                            m.label, icon = moduleIcon(m), detail = when { busy == m.id -> line; fits -> m.line; else -> "Needs ${m.distros.joinToString(" or ") { it.label }}." },
                            trailing = {
                                when {
                                    busy == m.id -> GlassSpinner()
                                    fits -> { if (m.id in done) InstalledMark(); GlassButton(if (m.id in done) "Update" else "Install", icon = if (m.id in done) androidx.compose.material.icons.Icons.Rounded.Refresh else androidx.compose.material.icons.Icons.Rounded.Download, enabled = busy == null) { install(m) } }
                                }
                            },
                        )
                    }
                    if (m.id == "agentadb" && m.id in done) row {
                        GlassRow("Always-on ADB", detail = "Lets pp reach this phone. Set it up once, again after a restart.", icon = Icons.Rounded.Adb, chevron = true, onClick = onAdb)
                    }
                }
            }
            // The output of a module install, live and after a failure.
            GlassReveal(moduleLog.isNotEmpty() && (busy != null || error != null)) { LogBox(moduleLog, Modifier.padding(bottom = GlassTokens.margin)) }
        }
    }
}

/** Green: the agent or module is installed (the color rule: green is done and on). */
@Composable
internal fun InstalledMark() {
    androidx.compose.material3.Icon(Icons.Rounded.CheckCircle, "Installed", Modifier.size(22.dp), tint = glassPaletteOf().green)
}
