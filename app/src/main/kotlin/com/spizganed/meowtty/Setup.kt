package com.spizganed.meowtty

import android.Manifest
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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

    AnimatedContent(
        page,
        transitionSpec = {
            if (targetState > initialState) {
                slideInHorizontally(tween(Motion.SCREEN, easing = LinearOutSlowInEasing)) { it } togetherWith fadeOut(tween(Motion.SMALL))
            } else {
                fadeIn(tween(Motion.SMALL)) togetherWith slideOutHorizontally(tween(Motion.SMALL, easing = FastOutLinearInEasing)) { it }
            }
        },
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
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        Column(Modifier.weight(1f).padding(horizontal = Space.lg).verticalScroll(rememberScrollState()).padding(top = Space.xl, bottom = Space.lg)) {
            content()
        }
        if (action != null) {
            Button(onAction, Modifier.fillMaxWidth().padding(Space.lg).heightIn(min = 52.dp), enabled = enabled) { Text(action) }
        }
    }
}

@Composable
private fun Title(text: String) =
    Text(text, Modifier.padding(bottom = Space.sm), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)

@Composable
private fun Body(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.body)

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
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { LogoHead(100, MaterialTheme.colorScheme.onSurface) }
        Spacer(Modifier.height(Space.lg))
        Title("Welcome to MeowTTY")
        Body("MeowTTY runs coding agents, such as Claude Code, on a Linux system inside the app. Pick the Linux system to install.")
        Spacer(Modifier.height(Space.lg))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Distro.ordered.filter { it.listed }.forEachIndexed { n, d ->
                // Ubuntu first, then the others under their own heading.
                if (n == 1) Text("Other systems", Modifier.padding(top = Space.md, bottom = Space.xs), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small, fontWeight = FontWeight.SemiBold)
                val on = d == distro
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(Corners.large)
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable { onDistro(d) }.padding(horizontal = Space.lg, vertical = Space.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BrandIcon(d.brand, MaterialTheme.colorScheme.onSurface, 24.dp)
                    Spacer(Modifier.width(Space.md))
                    Column(Modifier.weight(1f)) {
                        Text(d.label + if (d == Distro.RECOMMENDED) " (recommended)" else "", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                        Text("${d.line} ${d.size} MB download.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
                    }
                    if (on) Icon(Icons.Rounded.Check, "Picked", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        val offered = MODULES.filter { distro in it.distros }
        if (offered.isNotEmpty()) {
            Spacer(Modifier.height(Space.lg))
            Text("Optional tools", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            Body("Install them now, or later in Settings, Developer tools.")
            Spacer(Modifier.height(Space.sm))
            offered.forEach { m ->
                val on = m.id in modules
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(Corners.large).background(MaterialTheme.colorScheme.surface)
                        .toggleable(on, role = Role.Checkbox) { onModules(if (on) modules - m.id else modules + m.id) }.padding(horizontal = Space.lg, vertical = Space.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(m.label, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                        Text("${m.line} About ${m.sizeMb} MB.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
                    }
                    androidx.compose.material3.Checkbox(on, null)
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

/** Notifications, the battery exemption and the child process limit: without them Android stops the agents. */
@Composable
private fun KeepAlive(onNext: () -> Unit) {
    SetupFrame("Install", onAction = onNext) {
        Title("Keep the agents running")
        KeepAliveItems()
    }
}

/** The items of the keep-alive page. Settings, Help, Setup guide shows them again. */
@Composable
internal fun ColumnScope.KeepAliveItems() {
    val context = LocalContext.current
    val power = context.getSystemService(PowerManager::class.java)
    var notify by remember { mutableStateOf(notifyAllowed(context)) }
    var battery by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    // The answers come from system screens: read them again while this page shows.
    LaunchedEffect(Unit) {
        while (true) {
            notify = notifyAllowed(context)
            battery = power.isIgnoringBatteryOptimizations(context.packageName)
            delay(1000)
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notify = it }
    var local by remember { mutableStateOf(localNetworkAllowed(context)) }
    var installs by remember { mutableStateOf(context.packageManager.canRequestPackageInstalls()) }
    var noLimit by remember { mutableStateOf(childLimitOff(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            local = localNetworkAllowed(context); installs = context.packageManager.canRequestPackageInstalls(); noLimit = childLimitOff(context)
            delay(1000)
        }
    }
    val askLocal = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { local = it }
    if (LocalGlassStyle.current) {
        val prefs = remember { context.getSharedPreferences("meowtty", Context.MODE_PRIVATE) }
        var bubbles by remember { mutableStateOf(prefs.getBoolean(Notify.BUBBLES, Notify.BUBBLES_DEFAULT)) }
        fun state(on: Boolean, open: () -> Unit): @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = { if (on) Text("Allowed", style = GlassTokens.body, color = glassPaletteOf().secondary) else GlassButton("Allow", onClick = open) }
        GlassGroup(header = "Keep agents running", footer = "Allow these so an agent runs on with the screen off.") {
            if (Build.VERSION.SDK_INT >= 33) row { GlassRow("Notifications", detail = "Alerts when an agent ends or waits.", trailing = state(notify) { ask.launch(Manifest.permission.POST_NOTIFICATIONS) }) }
            row { GlassToggleRow("Chat bubbles", "Answer an agent from any app.", bubbles) { bubbles = it; prefs.edit().putBoolean(Notify.BUBBLES, it).apply() } }
            row {
                GlassRow("No battery limit", detail = "Android does not stop MeowTTY.", trailing = state(battery) {
                    context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
                })
            }
        }
        GlassGroup(header = "Access for the Linux system and the agents", footer = if (Build.VERSION.SDK_INT in 31..33) "Android stops the processes of an app above a limit. From a PC: adb shell device_config set_sync_disabled_for_tests persistent, then adb shell device_config put activity_manager max_phantom_processes 2147483647" else null) {
            if (Build.VERSION.SDK_INT >= 37) row { GlassRow("Local network", detail = "Reach your router, PCs and NAS.", trailing = state(local) { askLocal.launch(LOCAL_NETWORK) }) }
            row { GlassRow("Install apps", detail = "Agents install the apps they build.", trailing = state(installs) { context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))) }) }
            if (Build.VERSION.SDK_INT >= 34) row {
                if (noLimit) GlassRow("No child process limit", detail = "Android stops no child process of MeowTTY.", trailing = state(true) {})
                else GlassRow("No child process limit", detail = "Developer options: switch on \"Disable child process restrictions\".", chevron = true) { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
            }
        }
        return
    }

    run {
        Body("Allow these so an agent runs on with the screen off.")
        Spacer(Modifier.height(Space.sm))
        if (Build.VERSION.SDK_INT >= 33) {
            Permission("Notifications", "Alerts when an agent ends or waits.", notify, "Allow") {
                ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        // Optional: the answer is saved in the same place as the switch in Settings.
        val prefs = remember { context.getSharedPreferences("meowtty", Context.MODE_PRIVATE) }
        var bubbles by remember { mutableStateOf(prefs.getBoolean(Notify.BUBBLES, Notify.BUBBLES_DEFAULT)) }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).toggleable(bubbles, role = Role.Switch) { bubbles = it; prefs.edit().putBoolean(Notify.BUBBLES, it).apply() }.padding(vertical = Space.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = Space.md)) {
                Text("Chat bubbles (optional)", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                Text("Answer an agent from any app.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
            }
            androidx.compose.material3.Switch(bubbles, null)
        }
        Permission("No battery limit", "Android does not stop MeowTTY.", battery, "Allow") {
            context.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")),
            )
        }
        Spacer(Modifier.height(Space.md))
        Body("Access for the Linux system and the agents:")
        if (Build.VERSION.SDK_INT >= 37) {
            Permission("Local network", "Reach your router, PCs and NAS.", local, "Allow") {
                askLocal.launch(LOCAL_NETWORK)
            }
        }
        Permission("Install apps", "Agents install the apps they build.", installs, "Allow") {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
        }
        when {
            Build.VERSION.SDK_INT >= 34 -> Permission(
                "No child process limit",
                "Developer options: switch on \"Disable child process restrictions\".",
                noLimit, "Open",
            ) { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
            Build.VERSION.SDK_INT >= 31 -> {
                Permission(
                    "No child process limit",
                    "Android stops the processes of an app above a limit. Run this from a PC with adb:",
                    null, null,
                ) {}
                Text(
                    "adb shell device_config set_sync_disabled_for_tests persistent\n" +
                        "adb shell device_config put activity_manager max_phantom_processes 2147483647",
                    Modifier.clip(Corners.medium).background(MaterialTheme.colorScheme.surface).padding(Space.md),
                    color = MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace, fontSize = TextSize.caption,
                )
            }
        }
    }
}

internal fun localNetworkAllowed(context: Context) =
    Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

/**
 * Once after an update that added access: the special access pages (storage, installs) have no pop-up of their own,
 * so a dialog sends the user to the setup guide page that has the buttons.
 */
@Composable
internal fun AccessReminder(onOpen: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("meowtty", Context.MODE_PRIVATE) }
    var show by remember { mutableStateOf(!prefs.getBoolean("access.asked", false) && !context.packageManager.canRequestPackageInstalls()) }
    if (!show) return
    fun done() { prefs.edit().putBoolean("access.asked", true).apply(); show = false }
    AlertDialog(
        onDismissRequest = { done() },
        title = { Text("Allow app installs") },
        text = { Text("Agents can install the apps they build. Android asks on its own page.") },
        confirmButton = { androidx.compose.material3.TextButton({ done(); onOpen() }) { Text("Open the list") } },
        dismissButton = { androidx.compose.material3.TextButton({ done() }) { Text("Not now") } },
    )
}

private fun notifyAllowed(context: Context) =
    Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

/** One item: [done] true shows a checkmark, false the button, null (the app cannot read it) the button too. */
/**
 * True when Android stops no child process of the app: the developer option "Disable child process restrictions" (Android 14
 * and later) or an adb raise of max_phantom_processes. Both are global settings that any app can read.
 * Was: the row always showed "Open", also with the option on (T-01).
 */
internal fun childLimitOff(context: Context): Boolean {
    val cr = context.contentResolver
    val monitor = runCatching { Settings.Global.getString(cr, "settings_enable_monitor_phantom_procs") }.getOrNull()
    val max = runCatching { Settings.Global.getString(cr, "max_phantom_processes")?.toLongOrNull() }.getOrNull()
    return monitor == "false" || (max != null && max >= Int.MAX_VALUE)
}

@Composable
private fun Permission(title: String, text: String, done: Boolean?, button: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = Space.md)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            if (done != true) Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
        }
        if (done == true) Icon(Icons.Rounded.Check, "Done", tint = MaterialTheme.colorScheme.primary)
        else if (button != null) OutlinedButton(onClick) { Text(button) }
    }
}

@Composable
private fun Install(steps: List<Step>, log: List<String>, running: Boolean, onRetry: () -> Unit) {
    val failed = steps.any { it.state == Step.State.Failed }
    SetupFrame(if (failed && !running) "Try again" else null, onAction = onRetry) {
        Title("Installing")
        Body("This takes 5 to 20 minutes. You can leave the app: the install goes on.")
        Spacer(Modifier.height(Space.lg))
        Column(verticalArrangement = Arrangement.spacedBy(Space.lg)) {
            steps.forEach { StepRow(it) }
        }
        // The output of the steps, live: a slow or failed step shows what it does.
        androidx.compose.animation.AnimatedVisibility(log.isNotEmpty()) { LogBox(log, Modifier.padding(top = Space.lg)) }
    }
}

@Composable
internal fun StepRow(s: Step) {
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when (s.state) {
                Step.State.Done -> Icon(Icons.Rounded.Check, "Done", tint = MaterialTheme.colorScheme.primary)
                Step.State.Failed -> Icon(Icons.Rounded.Close, "Failed", tint = MaterialTheme.colorScheme.error)
                Step.State.Running -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Step.State.Waiting -> Box(Modifier.size(8.dp).clip(Corners.pill).background(MaterialTheme.colorScheme.outline))
            }
        }
        Spacer(Modifier.width(Space.md))
        Column(Modifier.weight(1f)) {
            Text(
                s.name,
                color = if (s.state == Step.State.Waiting) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            if (s.state == Step.State.Running) {
                Spacer(Modifier.height(6.dp))
                if (s.progress != null) LinearProgressIndicator({ s.progress }, Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (s.detail.isNotEmpty() && s.state != Step.State.Done) {
                Text(
                    s.detail, Modifier.padding(top = Space.xs), maxLines = 3,
                    color = if (s.state == Step.State.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = TextSize.caption,
                )
            }
        }
    }
}
