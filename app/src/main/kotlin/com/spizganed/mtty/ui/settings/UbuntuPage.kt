package com.spizganed.mtty.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.spizganed.mtty.App
import com.spizganed.mtty.daemon.Mttyd
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.userland.*

/** Settings, Update Ubuntu: which packages have an update, and the update. A phone with an older system sees the way to Ubuntu under it. */
@Composable
internal fun UbuntuPage(mttyd: Mttyd) {
    val inUse by (LocalContext.current.applicationContext as App).userland.installed.collectAsState()
    val connected by mttyd.connected.collectAsState()
    val system by mttyd.agentSetup.system.collectAsState()
    val packages by mttyd.agentSetup.packages.collectAsState()
    var all by remember { mutableStateOf(false) }
    LaunchedEffect(connected) { if (connected) mttyd.agentSetup.refreshSystem() }
    // Also after an update: the list is short then.
    LaunchedEffect(connected, system.running, inUse) { if (connected && !system.running && inUse == Distro.Ubuntu) mttyd.agentSetup.checkPackages(false) }
    val ubuntu = inUse == Distro.Ubuntu
    inUse?.let { d ->
        val list = packages?.first.orEmpty()
        val error = packages?.second
        UiGroup {
            row { UiRow(d.label, copy = false, leading = { BrandIcon(d.brand, uiPaletteOf().label, UiTokens.rowIcon) }) }
            if (system.running) {
                row { UiRow("Updating", detail = plainLogLine(system.line).ifBlank { "Starting…" }, detailLines = 1, trailing = { WorkingSpinner() }) }
                row { UiBar(if (system.steps > 0) system.step.toFloat() / system.steps else 0f, Modifier.padding(UiTokens.margin)) }
            } else {
                // Only the packages of Ubuntu can be listed. An older system gets the button alone.
                if (ubuntu) row {
                    if (packages == null) UiRow("Checking…", icon = Icons.Rounded.Inventory2, trailing = { UiSpinner() })
                    else if (error != null) UiFailedRow("Package Check", error.lines(), "Check the network.", "Check Again") { mttyd.agentSetup.checkPackages(true) }
                    else if (list.isEmpty()) UiRow("Up to Date", icon = Icons.Rounded.CheckCircle, iconTint = Hue.Green.ink())
                    else UiExpandRow(if (list.size == 1) "1 Update" else "${list.size} Updates", null, all, { all = !all }, Icons.Rounded.Inventory2) { UiNote(list.joinToString(", ")) }
                }
                if (system.error != null) row { UiFailedRow("Update Log", logOf(system.error, system.log), again = "Update") { mttyd.agentSetup.updatePackages() } }
                else if (list.isNotEmpty() || !ubuntu) row { UiActionRow("Update Packages", icon = Icons.Rounded.Download, info = "Installs the newest versions of the programs in Linux. Your files, chats and settings stay. Keep mtty open until it is done.") { mttyd.agentSetup.updatePackages() } }
                if (ubuntu && packages != null && error == null) row { UiRow("Check Now", icon = Icons.Rounded.Refresh) { mttyd.agentSetup.checkPackages(true) } }
            }
        }
    }
    LinuxSystemsPanel()
}
