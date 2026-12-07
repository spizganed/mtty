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

import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Notifications
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private enum class Page { Welcome, KeepAlive, Install }

/**
 * First start: pick a distro, keep the app alive, install. The install runs in the app (the foreground service
 * keeps the process), so the user can leave this screen. [onInstall] starts it.
 */
@Composable
fun SetupScreen(userland: Userland, onInstall: (Distro, Set<String>) -> Unit) {
    val running by userland.running.collectAsState()
    val steps by userland.steps.collectAsState()
    val log by userland.log.collectAsState()
    var page by remember { mutableStateOf(if (running || steps.isNotEmpty()) Page.Install else Page.Welcome) }
    var distro by remember { mutableStateOf(Distro.RECOMMENDED) }
    var modules by remember { mutableStateOf(emptySet<String>()) }
    BackHandler(page == Page.KeepAlive) { page = Page.Welcome }
    BackHandler(page == Page.Install && !running) { page = Page.KeepAlive }

    val reduced = Motion.reduced()
    AnimatedContent(
        page,
        transitionSpec = { GlassMotion.push(targetState > initialState, reduced) },
        label = "setup",
    ) { p ->
        when (p) {
            Page.Welcome -> Welcome(userland, distro, { distro = it }, modules, { modules = it }) { page = Page.KeepAlive }
            Page.KeepAlive -> KeepAlive {
                onInstall(distro, modules)
                page = Page.Install
            }
            Page.Install -> Install(steps, log, running) { onInstall(distro, modules) }
        }
    }
}

/** A setup page: black, in the safe area, the content scrolls, the main action is at the bottom. */
@Composable
private fun SetupFrame(action: String?, enabled: Boolean = true, onAction: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(glassPaletteOf().content).safeDrawingPadding()) {
        Column(Modifier.weight(1f).padding(horizontal = GlassTokens.margin).verticalScroll(rememberScrollState()).padding(top = Space.xl, bottom = GlassTokens.margin)) {
            content()
        }
        // The main action fades in and out with the page state (the Try again button of a failed install).
        val last = remember { arrayOf("") }
        if (action != null) last[0] = action
        GlassReveal(action != null) {
            GlassButton(last[0], Modifier.fillMaxWidth().padding(GlassTokens.margin), prominent = true, enabled = enabled, onClick = onAction)
        }
    }
}

@Composable
private fun Title(text: String) =
    Text(text, Modifier.padding(bottom = Space.sm), style = GlassTokens.title2, color = glassPaletteOf().label)

@Composable
private fun Body(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = GlassTokens.subhead, color = glassPaletteOf().secondary)

/** Free space in the app's files, in MB. */
private fun freeMb(context: Context) = context.filesDir.usableSpace shr 20

/** MB the install needs: the download, the unpacked distro, the packages and Claude Code. */
private fun needMb(d: Distro, modules: Set<String> = emptySet()) =
    (if (d == Distro.Arch) 3000 else 1000) + MODULES.filter { it.id in modules && d in it.distros }.sumOf { it.sizeMb }

@Composable
private fun Welcome(userland: Userland, distro: Distro, onDistro: (Distro) -> Unit, modules: Set<String>, onModules: (Set<String>) -> Unit, onNext: () -> Unit) {
    val context = LocalContext.current
    val free = remember { freeMb(context) }
    SetupFrame("Continue", enabled = free >= needMb(distro, modules), onAction = onNext) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { LogoHead(100, MaterialTheme.colorScheme.primary) }
        Spacer(Modifier.height(Space.lg))
        Title("Welcome to mtty")
        Body("mtty runs coding agents, such as Claude Code, on a Linux system inside the app. Pick the Linux system to install.")
        Spacer(Modifier.height(Space.lg))
        // Ubuntu first, then the others under their own heading.
        val listed = Distro.ordered.filter { it.listed }
        listed.take(1).takeIf { it.isNotEmpty() }?.let { first -> GlassGroup { first.forEach { d -> row { DistroRow(d, d == distro) { onDistro(d) } } } } }
        if (listed.size > 1) GlassGroup(header = "Other systems") { listed.drop(1).forEach { d -> row { DistroRow(d, d == distro) { onDistro(d) } } } }
        val offered = MODULES.filter { distro in it.distros }
        if (offered.isNotEmpty()) {
            GlassGroup(header = "Optional tools", footer = "Install them now, or later in Settings, Developer tools.") {
                offered.forEach { m ->
                    val on = m.id in modules
                    row { GlassToggleRow(m.label, "${m.line} About ${m.sizeMb} MB.", on) { onModules(if (on) modules - m.id else modules + m.id) } }
                }
            }
        } else if (MODULES.isNotEmpty()) {
            Spacer(Modifier.height(Space.md))
            Body("Optional developer tools need Debian or Ubuntu.")
        }
        Spacer(Modifier.height(Space.md))
        val need = needMb(distro, modules)
        Body(
            if (free >= need) "Needs about ${need / 1000} GB. Free: ${free / 1000} GB."
            else "Needs about ${need / 1000} GB, but only ${free / 1000} GB is free. Free some space, then open the app again.",
        )
        Body("Programs only for x86 PCs do not run: the phone is ARM.", Modifier.padding(top = Space.xs))
    }
}

/** One choice of the Linux system: its mark, name and download size; the check shows the pick. */
@Composable
private fun DistroRow(d: Distro, on: Boolean, onPick: () -> Unit) {
    val p = glassPaletteOf()
    val check by androidx.compose.animation.core.animateFloatAsState(if (on) 1f else 0f, GlassMotion.settle(), label = "pick")
    GlassRow(
        d.label + if (d == Distro.RECOMMENDED) " (recommended)" else "", detail = "${d.line} ${d.size} MB download.", copy = false,
        leading = { BrandIcon(d.brand, p.label, GlassTokens.rowIcon) },
        trailing = { Icon(Icons.Rounded.Check, "Picked", Modifier.size(GlassTokens.rowChevron).alpha(check), tint = p.accent) },
        onClick = onPick,
    )
}

/** Notifications, the battery exemption and the child process limit: without them Android stops the agents. */
@Composable
private fun KeepAlive(onNext: () -> Unit) {
    SetupFrame("Install", onAction = onNext) {
        Title("Keep the agents running")
        KeepAliveItems()
    }
}

/** All the access items: the keep-alive page of the first start, step 1 of the first-start guide and Settings, Permissions & Setup show them. */
@Composable
internal fun ColumnScope.KeepAliveItems(childRow: Boolean = true) {
    val context = LocalContext.current
    val power = context.getSystemService(PowerManager::class.java)
    var notify by remember { mutableStateOf(notifyAllowed(context)) }
    var battery by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    // The answers come from system screens: read them again when the app comes back.
    ResumeCheck { notify = notifyAllowed(context); battery = power.isIgnoringBatteryOptimizations(context.packageName) }
    val ask = rememberPermissionAsk(Manifest.permission.POST_NOTIFICATIONS) { notify = it }
    var local by remember { mutableStateOf(localNetworkAllowed(context)) }
    var installs by remember { mutableStateOf(context.packageManager.canRequestPackageInstalls()) }
    var noLimit by remember { mutableStateOf(childLimitOff(context)) }
    ResumeCheck { local = localNetworkAllowed(context); installs = context.packageManager.canRequestPackageInstalls(); noLimit = childLimitOff(context) }
    val askLocal = rememberPermissionAsk(LOCAL_NETWORK) { local = it }
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    var bubbles by remember { mutableStateOf(prefs.getBoolean(Notify.BUBBLES, Notify.BUBBLES_DEFAULT)) }
    fun state(on: Boolean, open: () -> Unit): @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = { if (on) Text("Allowed", style = GlassTokens.body, color = glassPaletteOf().secondary) else GlassButton("Allow", small = true, onClick = open) }
    GlassGroup(header = "Keep agents running", footer = "Allow these so an agent runs on with the screen off.") {
        if (Build.VERSION.SDK_INT >= 33) row { GlassRow("Notifications", icon = androidx.compose.material.icons.Icons.Rounded.Notifications, detail = "Alerts when an agent ends or waits.", trailing = state(notify) { ask() }) }
        row { GlassToggleRow("Chat bubbles", "Answer an agent from any app.", bubbles, icon = androidx.compose.material.icons.Icons.Rounded.ChatBubble) { bubbles = it; prefs.edit().putBoolean(Notify.BUBBLES, it).apply() } }
        row {
            GlassRow("No battery limit", icon = androidx.compose.material.icons.Icons.Rounded.BatteryFull, detail = "Android does not stop mtty.", trailing = state(battery) {
                openSystemPage(context, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
            })
        }
    }
    GlassGroup(header = "Access for the Linux system and the agents", footer = if (Build.VERSION.SDK_INT in 31..33 && !noLimit) "Android stops the processes of an app above a limit. From a PC: " + ChildLimit.commands.joinToString(", then ") else null) {
        if (Build.VERSION.SDK_INT >= 37) row { GlassRow("Local network", icon = androidx.compose.material.icons.Icons.Rounded.Router, detail = "Reach your router, PCs and NAS.", trailing = state(local) { askLocal() }) }
        row { PhoneStorageToggle() }
        row { GlassRow("Install apps", icon = androidx.compose.material.icons.Icons.Rounded.InstallMobile, detail = "Agents install the apps they build.", trailing = state(installs) { openSystemPage(context, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))) }) }
        // Settings, Permissions & Setup links to its own child limit page instead.
        if (childRow && Build.VERSION.SDK_INT >= 34) row {
            if (noLimit) GlassRow("No child process limit", icon = androidx.compose.material.icons.Icons.Rounded.AccountTree, detail = "Android stops no child process of mtty.", trailing = state(true) {})
            else GlassRow("No child process limit", icon = androidx.compose.material.icons.Icons.Rounded.AccountTree, detail = "Developer options: switch on \"Disable child process restrictions\".", chevron = true) { openSystemPage(context, Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
        }
    }
}

internal fun localNetworkAllowed(context: Context) =
    Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

/**
 * Once after an update that added access: the special access pages (storage, installs) have no pop-up of their own,
 * so a dialog sends the user to Settings, Permissions & Setup, which has the buttons.
 */
@Composable
internal fun AccessReminder(onOpen: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    var show by remember { mutableStateOf(!prefs.getBoolean("access.asked", false) && !context.packageManager.canRequestPackageInstalls()) }
    if (!show) return
    fun done() { prefs.edit().putBoolean("access.asked", true).apply(); show = false }
    AlertDialog(
        onDismissRequest = { done() },
        title = { Text("Allow app installs") },
        text = { Text("Agents can install the apps they build. Android asks on its own page.") },
        confirmButton = { GlassAlertButton("Open the list", main = true) { done(); onOpen() } },
        dismissButton = { GlassAlertButton("Not now") { done() } },
    )
}

private fun notifyAllowed(context: Context) =
    Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

/**
 * True when Android stops no child process of the app: the developer option "Disable child process restrictions" (Android 14
 * and later) or `adb shell settings put global settings_enable_monitor_phantom_procs false` (Android 12L and later). Any app can
 * read this global setting. max_phantom_processes is a DeviceConfig value: apps cannot read it, so Android 12 always gives false.
 */
internal fun childLimitOff(context: Context): Boolean =
    runCatching { Settings.Global.getString(context.contentResolver, "settings_enable_monitor_phantom_procs") }.getOrNull() == "false"

@Composable
private fun Install(steps: List<Step>, log: List<String>, running: Boolean, onRetry: () -> Unit) {
    val failed = steps.any { it.state == Step.State.Failed }
    SetupFrame(if (failed && !running) "Try again" else null, onAction = onRetry) {
        Title("Installing")
        Body("This takes 5 to 20 minutes. You can leave the app: the install goes on.")
        Spacer(Modifier.height(Space.lg))
        Column(verticalArrangement = Arrangement.spacedBy(Space.lg)) {
            // The log box alone shows it.
            steps.forEach { StepRow(it, detail = log.isEmpty()) }
        }
        // The output of the steps, live: a slow or failed step shows what it does.
        GlassReveal(log.isNotEmpty()) { LogBox(log, Modifier.padding(top = Space.lg)) }
    }
}

@Composable
internal fun StepRow(s: Step, detail: Boolean = true) {
    val p = glassPaletteOf()
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            androidx.compose.animation.Crossfade(s.state, animationSpec = GlassMotion.fade(), label = "stepState") { state ->
                when (state) {
                    Step.State.Done -> Icon(Icons.Rounded.Check, "Done", tint = p.green)
                    Step.State.Failed -> Icon(Icons.Rounded.Close, "Failed", tint = MaterialTheme.colorScheme.error)
                    Step.State.Running -> GlassSpinner(18.dp)
                    Step.State.Waiting -> Box(Modifier.size(8.dp).clip(Corners.pill).background(p.separator))
                }
            }
        }
        Spacer(Modifier.width(GlassTokens.gap))
        Column(Modifier.weight(1f)) {
            Text(s.name, style = GlassTokens.body, color = if (s.state == Step.State.Waiting) p.secondary else p.label)
            // Determinate progress shows a bar; with none the spinner at the start says the step works.
            val shown by androidx.compose.animation.core.animateFloatAsState(s.progress ?: 0f, GlassMotion.settle(), label = "stepProgress")
            GlassReveal(s.state == Step.State.Running && s.progress != null) {
                GlassBar(shown, Modifier.padding(top = Space.sm), color = p.accent)
            }
            if (s.detail.isNotEmpty() && (s.state == Step.State.Failed || detail && s.state != Step.State.Done)) {
                Text(
                    s.detail, Modifier.padding(top = Space.xs), maxLines = 3, style = GlassTokens.caption1,
                    color = if (s.state == Step.State.Failed) MaterialTheme.colorScheme.error else p.secondary,
                )
            }
        }
    }
}
