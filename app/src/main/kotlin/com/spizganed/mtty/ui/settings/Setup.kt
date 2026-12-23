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

/**
 * First start: the pages of the guide that need no Linux system ([GuideQuestion]) run while it installs. The install starts when the first
 * page is left. It runs in the app (the foreground service keeps the process), so the user can leave this screen. [onInstall] starts it.
 * When it ends, the home shows and [FirstStartGuideAuto] goes on with the same step.
 */
@Composable
fun SetupScreen(userland: Userland, onInstall: (Distro, Set<String>) -> Unit) {
    val running by userland.running.collectAsState()
    val steps by userland.steps.collectAsState()
    val log by userland.log.collectAsState()
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    var step by remember { mutableStateOf(guideStep(prefs)) }
    // The pick is saved: after Android stops the app, the install goes on with it, not with the default.
    var distro by remember { mutableStateOf(Distro.entries.firstOrNull { it.name == prefs.getString(FIRST_START_DISTRO, null) } ?: Distro.RECOMMENDED) }
    val failed = steps.any { it.state == Step.State.Failed } && !running
    fun go(to: GuideStep) { step = to; saveGuideStep(prefs, to) }
    // The app started again in the middle of the guide: the install goes on too.
    LaunchedEffect(Unit) { if (step != GuideStep.Hello && !running && steps.isEmpty()) onInstall(distro, emptySet()) }
    // Past the last question: only the progress is left.
    if (step > GuideStep.Keep) { Install(steps, log, running) { onInstall(distro, emptySet()) }; return }
    BackHandler(step > GuideStep.Hello) { go(GuideStep.entries[step.ordinal - 1]) }
    val need = needMb(distro)
    val free = remember { freeMb(context) }
    GuideFrame(
        step, onBack = if (step > GuideStep.Hello) ({ go(GuideStep.entries[step.ordinal - 1]) }) else null, onSkip = null,
        action = if (step == GuideStep.Hello) "Set Up" else "Next", enabled = step != GuideStep.Hello || running || free >= need,
        onNext = { if (step == GuideStep.Hello && !running) onInstall(distro, emptySet()); go(GuideStep.entries[step.ordinal + 1]) },
        note = if (step == GuideStep.Hello) null else ({
            val now = steps.firstOrNull { it.state == Step.State.Running }
            UiSwapText(if (failed) "The install stopped. Finish the questions, then try again." else "Setting up in the background" + (now?.let { ": ${it.name}" } ?: ""), UiTokens.footnote, if (failed) MaterialTheme.colorScheme.error else uiPaletteOf().secondary)
        }),
    ) { s -> if (s == GuideStep.Hello) Hello(distro, need, free, running) { distro = it; prefs.edit().putString(FIRST_START_DISTRO, it.name).apply() } else GuideQuestion(s) }
}

private const val FIRST_START_DISTRO = "first_start_distro"

/** A setup page: black, in the safe area, the content scrolls, the main action is at the bottom. */
@Composable
private fun SetupFrame(action: String?, enabled: Boolean = true, onAction: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(uiPaletteOf().content).safeDrawingPadding()) {
        Column(Modifier.weight(1f).padding(horizontal = UiTokens.margin).verticalScroll(rememberScrollState()).padding(top = Space.xl, bottom = UiTokens.margin)) {
            content()
        }
        // The main action fades in and out with the page state (the Try again button of a failed install).
        val last = remember { arrayOf("") }
        if (action != null) last[0] = action
        UiReveal(action != null) {
            UiButton(last[0], Modifier.fillMaxWidth().padding(UiTokens.margin), prominent = true, enabled = enabled, onClick = onAction)
        }
    }
}

@Composable
private fun Title(text: String) =
    Text(text, Modifier.padding(bottom = Space.sm), style = UiTokens.title2, color = uiPaletteOf().label)

@Composable
private fun Body(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = UiTokens.subhead, color = uiPaletteOf().secondary)

/** Free space in the app's files, in MB. */
private fun freeMb(context: Context) = context.filesDir.usableSpace shr 20

/** MB the install needs: the download, the unpacked distro, the packages and Claude Code. */
private fun needMb(d: Distro) = if (d == Distro.Arch) 3000 else 1000

/** What mtty does, in one sentence. The Linux system is a detail: Ubuntu, unless the user opens the choice. */
@Composable
private fun Hello(distro: Distro, need: Int, free: Long, running: Boolean, onDistro: (Distro) -> Unit) {
    var choose by remember { mutableStateOf(false) }
    Body("AI agents that build things for you, right on this phone: websites, scripts, apps. You say what you want, they do the work.")
    Spacer(Modifier.height(Space.lg))
    Body(
        if (free >= need) "It needs about ${need / 1000} GB. You have ${free / 1000} GB."
        else "It needs about ${need / 1000} GB, but only ${free / 1000} GB is free. Free some space, then open the app again.",
    )
    if (!running) {
        Spacer(Modifier.height(Space.lg))
        UiGroup { row { UiRow("Choose another system", "mtty uses ${distro.label}. Only change this if you know why.", copy = false, chevron = !choose) { choose = !choose } } }
        UiReveal(choose) { UiGroup { Distro.ordered.filter { it.listed }.forEach { d -> row { DistroRow(d, d == distro) { onDistro(d) } } } } }
    }
}

/** One choice of the Linux system: its mark, name and download size; the check shows the pick. */
@Composable
private fun DistroRow(d: Distro, on: Boolean, onPick: () -> Unit) {
    val p = uiPaletteOf()
    val check by androidx.compose.animation.core.animateFloatAsState(if (on) 1f else 0f, UiMotion.settle(), label = "pick")
    UiRow(
        d.label + if (d == Distro.RECOMMENDED) " (recommended)" else "", detail = "${d.line} ${d.size} MB download.", copy = false,
        leading = { BrandIcon(d.brand, p.label, UiTokens.rowIcon) },
        trailing = { Icon(Icons.Rounded.Check, "Picked", Modifier.size(UiTokens.rowChevron).alpha(check), tint = p.accent) },
        onClick = onPick,
    )
}

/** All the access items: the pages Keep it running and Extras of the guide and Settings, Phone access show them. */
@Composable
internal fun ColumnScope.KeepAliveItems(childRow: Boolean = true, keep: Boolean = true, access: Boolean = true) {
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
    fun state(on: Boolean, open: () -> Unit): @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = { if (on) Text("Allowed", style = UiTokens.body, color = uiPaletteOf().secondary) else UiButton("Allow", small = true, onClick = open) }
    if (keep) UiGroup(header = "Keep agents running", footer = "Allow these so an agent runs on with the screen off.") {
        if (Build.VERSION.SDK_INT >= 33) row { UiRow("Notifications", icon = androidx.compose.material.icons.Icons.Rounded.Notifications, detail = "Alerts when an agent ends or waits.", trailing = state(notify) { ask() }) }
        row { UiToggleRow("Chat bubbles", "Answer an agent from any app.", bubbles, icon = androidx.compose.material.icons.Icons.Rounded.ChatBubble) { bubbles = it; prefs.edit().putBoolean(Notify.BUBBLES, it).apply() } }
        row {
            UiRow("No battery limit", icon = androidx.compose.material.icons.Icons.Rounded.BatteryFull, detail = "Android does not stop mtty.", trailing = state(battery) {
                openSystemPage(context, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
            })
        }
    }
    if (access) UiGroup(header = "Access for the Linux system and the agents", footer = if (Build.VERSION.SDK_INT in 31..33 && !noLimit) "Android stops the processes of an app above a limit. From a PC: " + ChildLimit.commands.joinToString(", then ") else null) {
        if (Build.VERSION.SDK_INT >= 37) row { UiRow("Local network", icon = androidx.compose.material.icons.Icons.Rounded.Router, detail = "Reach your router, PCs and NAS.", trailing = state(local) { askLocal() }) }
        row { PhoneStorageToggle() }
        row { UiRow("Install apps", icon = androidx.compose.material.icons.Icons.Rounded.InstallMobile, detail = "Agents install the apps they build.", trailing = state(installs) { openSystemPage(context, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))) }) }
        // Settings, Phone access links to its own child limit page instead.
        if (childRow && Build.VERSION.SDK_INT >= 34) row {
            if (noLimit) UiRow("No child process limit", icon = androidx.compose.material.icons.Icons.Rounded.AccountTree, detail = "Android stops no child process of mtty.", trailing = state(true) {})
            else UiRow("No child process limit", icon = androidx.compose.material.icons.Icons.Rounded.AccountTree, detail = "Developer options: switch on \"Disable child process restrictions\".", chevron = true) { openSystemPage(context, Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
        }
    }
}

internal fun localNetworkAllowed(context: Context) =
    Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

/**
 * Once after an update that added access: the special access pages (storage, installs) have no pop-up of their own,
 * so a dialog sends the user to Settings, Phone access, which has the buttons.
 */
@Composable
internal fun AccessReminder(onOpen: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    var show by remember { mutableStateOf(prefs.getBoolean(FIRST_START_GUIDE_DONE, false) && !prefs.getBoolean("access.asked", false) && !context.packageManager.canRequestPackageInstalls()) }
    if (!show) return
    fun done() { prefs.edit().putBoolean("access.asked", true).apply(); show = false }
    AlertDialog(
        onDismissRequest = { done() },
        title = { Text("Allow app installs") },
        text = { Text("Agents can install the apps they build. Android asks on its own page.") },
        confirmButton = { UiAlertButton("Open the list", main = true) { done(); onOpen() } },
        dismissButton = { UiAlertButton("Not now") { done() } },
    )
}

internal fun notifyAllowed(context: Context) =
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
        UiReveal(log.isNotEmpty()) { LogBox(log, Modifier.padding(top = Space.lg)) }
    }
}

@Composable
internal fun StepRow(s: Step, detail: Boolean = true) {
    val p = uiPaletteOf()
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            androidx.compose.animation.Crossfade(s.state, animationSpec = UiMotion.fade(), label = "stepState") { state ->
                when (state) {
                    Step.State.Done -> Icon(Icons.Rounded.Check, "Done", tint = p.green)
                    Step.State.Failed -> Icon(Icons.Rounded.Close, "Failed", tint = MaterialTheme.colorScheme.error)
                    Step.State.Running -> UiSpinner(18.dp)
                    Step.State.Waiting -> Box(Modifier.size(8.dp).clip(Corners.pill).background(p.separator))
                }
            }
        }
        Spacer(Modifier.width(UiTokens.gap))
        Column(Modifier.weight(1f)) {
            Text(s.name, style = UiTokens.body, color = if (s.state == Step.State.Waiting) p.secondary else p.label)
            // Determinate progress shows a bar; with none the spinner at the start says the step works.
            val shown by androidx.compose.animation.core.animateFloatAsState(s.progress ?: 0f, UiMotion.settle(), label = "stepProgress")
            UiReveal(s.state == Step.State.Running && s.progress != null) {
                UiBar(shown, Modifier.padding(top = Space.sm), color = p.accent)
            }
            if (s.detail.isNotEmpty() && (s.state == Step.State.Failed || detail && s.state != Step.State.Done)) {
                Text(
                    s.detail, Modifier.padding(top = Space.xs), maxLines = 3, style = UiTokens.caption1,
                    color = if (s.state == Step.State.Failed) MaterialTheme.colorScheme.error else p.secondary,
                )
            }
        }
    }
}
