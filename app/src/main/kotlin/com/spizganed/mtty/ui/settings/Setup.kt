package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.BatteryFull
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** A new phone takes a backup in place of the setup. It stays on until the restart of the app: a restore installs Linux in its middle, and nothing may start in it then. */
internal val setupRestore = mutableStateOf(false)

@Composable
private fun SetupRestore() {
    val app = LocalContext.current.applicationContext as App
    val busy = BackupJob.state.collectAsState().value.busy
    val back = { setupRestore.value = false }
    val stay = busy || app.userland.halted
    BackHandler(!stay) { back() } // else Android puts the app in the background, and the restore goes on
    UiFrame("Restore a Backup", onBack = if (stay) null else back) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin).padding(bottom = uiFoot())) { PhoneBackupPage {} }
    }
}

/**
 * First start: the pages of the guide that need no Linux system ([GuideQuestion]) run while it installs. The install starts when the first
 * page is left. It runs in the app (the foreground service keeps the process), so the user can leave this screen. [onInstall] starts it.
 * When it ends, the home shows and [FirstStartGuideAuto] goes on with the same step.
 */
@Composable
fun SetupScreen(userland: Userland, onInstall: (Distro, Set<String>) -> Unit) {
    if (setupRestore.value) { SetupRestore(); return }
    val running by userland.running.collectAsState()
    val steps by userland.steps.collectAsState()
    val log by userland.log.collectAsState()
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    var step by remember { mutableStateOf(guideStep(prefs)) }
    val failed = steps.any { it.state == Step.State.Failed } && !running
    fun go(to: GuideStep) { step = to; saveGuideStep(prefs, to) }
    // The app started again in the middle of the guide: the install goes on too.
    LaunchedEffect(Unit) { if (step != GuideStep.Hello && !running && steps.isEmpty()) onInstall(Distro.Ubuntu, emptySet()) }
    // Past the last question: only the progress is left.
    if (step > GuideStep.Keep) { Install(steps, log, running) { onInstall(Distro.Ubuntu, emptySet()) }; return }
    BackHandler(step > GuideStep.Hello) { go(GuideStep.entries[step.ordinal - 1]) }
    val free = remember { freeMb(context) }
    GuideFrame(
        step, onBack = if (step > GuideStep.Hello) ({ go(GuideStep.entries[step.ordinal - 1]) }) else null, onSkip = null,
        action = if (step == GuideStep.Hello) "Set Up" else "Next", enabled = step != GuideStep.Hello || running || free >= NEED_MB,
        onNext = { if (step == GuideStep.Hello && !running) onInstall(Distro.Ubuntu, emptySet()); go(GuideStep.entries[step.ordinal + 1]) },
        note = if (step == GuideStep.Hello) (if (running) null else ({ UiButton("Restore a Backup", Modifier.fillMaxWidth()) { setupRestore.value = true } })) else ({
            val now = steps.firstOrNull { it.state == Step.State.Running }
            UiSwapText(if (failed) "Install stopped; finish to try again." else "Setting up" + (now?.let { ": ${it.name}" } ?: ""), UiTokens.footnote, if (failed) MaterialTheme.colorScheme.error else uiPaletteOf().secondary)
        }),
    ) { s -> if (s == GuideStep.Hello) Hello(free) else GuideQuestion(s) }
}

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

/** MB the install needs: the download, the unpacked system, the packages and Claude Code. */
private const val NEED_MB = 1000

/** What mtty does, in one sentence. */
@Composable
private fun Hello(free: Long) {
    Body("AI agents that build on your phone.")
    Spacer(Modifier.height(Space.lg))
    Body(
        if (free >= NEED_MB) "Needs about ${NEED_MB / 1000} GB (${free / 1000} GB free)."
        else "Needs ${NEED_MB / 1000} GB; only ${free / 1000} GB free.",
    )
}

/** The access items: Settings, Permissions & access shows all; the page Keep it running of the guide those that keep an agent alive ([access] false). */
@Composable
internal fun ColumnScope.KeepAliveItems(childRow: Boolean = true, access: Boolean = true) {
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
    UiGroup(header = "Keep agents running", footer = if (childRow && Build.VERSION.SDK_INT in 31..33 && !noLimit) "PC command: " + ChildLimit.commands.joinToString(", then ") else null) {
        if (Build.VERSION.SDK_INT >= 33) row { UiRow("Notifications", icon = androidx.compose.material.icons.Icons.Rounded.Notifications, trailing = state(notify) { ask() }) }
        row { UiToggleRow("Chat bubbles", checked = bubbles, icon = UiIcons.Chat) { bubbles = it; prefs.edit().putBoolean(Notify.BUBBLES, it).apply() } }
        row {
            UiRow("No battery limit", icon = androidx.compose.material.icons.Icons.Rounded.BatteryFull, trailing = state(battery) {
                openSystemPage(context, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
            })
        }
        // Settings, Permissions & access links to its own child limit page instead.
        if (childRow && Build.VERSION.SDK_INT >= 34) row {
            if (noLimit) UiRow("No process limit", icon = androidx.compose.material.icons.Icons.Rounded.AccountTree, trailing = state(true) {})
            else UiRow("No process limit", icon = androidx.compose.material.icons.Icons.Rounded.AccountTree, detail = "Enable \"Disable child process restrictions\".", chevron = true) { openSystemPage(context, Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
        }
    }
    if (access) UiGroup(header = "Access") {
        if (Build.VERSION.SDK_INT >= 37) row { UiRow("Local network", icon = androidx.compose.material.icons.Icons.Rounded.Router, trailing = state(local) { askLocal() }) }
        row { PhoneStorageToggle() }
        row { UiRow("Install apps", icon = androidx.compose.material.icons.Icons.Rounded.InstallMobile, trailing = state(installs) { openSystemPage(context, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))) }) }
    }
}

internal fun localNetworkAllowed(context: Context) =
    Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

/**
 * Once after an update that added access: the special access pages (storage, installs) have no pop-up of their own,
 * so a dialog sends the user to Settings, Permissions & access, which has the buttons.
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
        title = { Text("Allow App Installs") },
        text = { Text("Lets agents install apps they build.") },
        confirmButton = { UiAlertButton("Open Settings", main = true) { done(); onOpen() } },
        dismissButton = { UiAlertButton("Not Now") { done() } },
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
    SetupFrame(if (failed && !running) "Try Again" else null, onAction = onRetry) {
        Title("Installing")
        Body("5–20 minutes, continues in the background.")
        Spacer(Modifier.height(Space.lg))
        Column(verticalArrangement = Arrangement.spacedBy(Space.lg)) {
            steps.forEach { StepRow(it) }
            if (failed && !running) UiGroup { row { UiFailedRow("Install Log", logOf(steps.firstOrNull { it.state == Step.State.Failed }?.detail?.ifEmpty { null }, log)) } }
        }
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
                    Step.State.Failed -> Icon(UiIcons.Close, "Failed", tint = MaterialTheme.colorScheme.error)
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
