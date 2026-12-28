package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** The pref (SharedPreferences "mtty") that is true after the user finished or skipped the first-start guide. */
const val FIRST_START_GUIDE_DONE = "first_start_guide_done"

/** The agents that the guide offers, in this order. The agent ids of mttyd (`agents`). */
private val GUIDE_AGENTS = listOf("claude", "codex", "opencode", "antigravity", "pimono")

/** What each agent needs, in one line: people pick by what they have. */
private val GUIDE_NEEDS = mapOf(
    "claude" to "Claude plan or Anthropic key.",
    "codex" to "ChatGPT plan or OpenAI key.",
    "opencode" to "Free models, no account needed.",
    "antigravity" to "Google account.",
    "pimono" to "API key for any provider.",
)

/** The agent for a user who has no plan and no key. */
internal const val FREE_AGENT = "opencode"

/** The step the guide stands on: it goes on there when Android stopped the app, and after the install of the Linux system. */
private const val GUIDE_STEP = "first_start_guide_step"

/** The agent that the user picked in the guide: it installs by itself when the Linux system is there. */
private const val GUIDE_AGENT = "first_start_agent"

/**
 * The pages of the guide. The pages up to [Keep] need no Linux system, so they run while it installs. Everything else (look, detail, how
 * much an agent asks) starts with a good default and has its place in Settings.
 */
internal enum class GuideStep(val title: String) { Hello("Welcome to mtty"), Agent("Pick an Agent"), Keep("Keep Running"), SignIn("Sign In") }

internal fun guideStep(prefs: android.content.SharedPreferences) = GuideStep.entries.firstOrNull { it.name == prefs.getString(GUIDE_STEP, null) } ?: GuideStep.Hello
internal fun saveGuideStep(prefs: android.content.SharedPreferences, step: GuideStep) = prefs.edit().putString(GUIDE_STEP, step.name).apply()

/**
 * Shows the rest of the guide once, over the home, while the pref [FIRST_START_GUIDE_DONE] is false.
 * A user who has a Linux system and an agent, and never began the guide, does not see it: the pref is set at once.
 */
@Composable
internal fun FirstStartGuideAuto(mttyd: Mttyd) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    val begun = remember { prefs.contains(GUIDE_STEP) }
    var decided by rememberSaveable { mutableStateOf(prefs.getBoolean(FIRST_START_GUIDE_DONE, false)) }
    var show by rememberSaveable { mutableStateOf(!decided && begun) }
    val agents by mttyd.agentSetup.agents.collectAsState()
    val distro by (context.applicationContext as App).userland.installed.collectAsState()
    LaunchedEffect(decided) { if (!decided) mttyd.agentSetup.refreshAgents() }
    LaunchedEffect(agents, distro, decided) {
        if (decided || show || agents.isEmpty()) return@LaunchedEffect
        decided = true
        if (distro != null && agents.any { it.installed }) prefs.edit().putBoolean(FIRST_START_GUIDE_DONE, true).apply()
        else show = true
    }
    if (show) FirstStartGuide(mttyd, guideStep(prefs)) { show = false }
}

/**
 * The guide over the home. It starts at [first]; Skip and the last page set [FIRST_START_GUIDE_DONE] and run [onDone]. Back goes to the
 * page before. Settings, Phone access opens it again from its second page: the Linux system is there already.
 */
@Composable
internal fun FirstStartGuide(mttyd: Mttyd, first: GuideStep = GuideStep.Agent, onDone: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    val from = first.coerceAtLeast(GuideStep.Agent)
    var step by rememberSaveable { mutableStateOf(from) }
    fun finish() { prefs.edit().putBoolean(FIRST_START_GUIDE_DONE, true).putBoolean("access.asked", true).remove(GUIDE_STEP).remove(GUIDE_AGENT).apply(); onDone() }
    fun go(to: GuideStep) { step = to; if (!prefs.getBoolean(FIRST_START_GUIDE_DONE, false)) saveGuideStep(prefs, to) }
    val back = { if (step > from) go(GuideStep.entries[step.ordinal - 1]) else finish() }
    val nav = LocalSessionNav.current
    val openSettings = nav?.settings?.let { open -> { page: String -> onDone(); open(page) } }
    BackHandler { back() }
    GuideFrame(step, onBack = back, onSkip = ::finish, action = if (step == GuideStep.SignIn) "Start Chatting" else "Next", onNext = { if (step == GuideStep.SignIn) finish() else go(GuideStep.entries[step.ordinal + 1]) }) { s ->
        when (s) {
            GuideStep.SignIn -> GuideSignIn(mttyd)
            else -> GuideQuestion(s, openSettings)
        }
    }
}

/** The frame of every page: how far you are, the question, the page and one filled button. */
@Composable
internal fun GuideFrame(step: GuideStep, onBack: (() -> Unit)?, onSkip: (() -> Unit)?, action: String, onNext: () -> Unit, enabled: Boolean = true, note: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.(GuideStep) -> Unit) {
    val p = uiPaletteOf()
    val reduced = Motion.reduced()
    Column(Modifier.fillMaxSize().background(p.content).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = MENU_TOP).heightIn(min = UiTokens.hit), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
            if (onBack != null) UiIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack)
            val far by androidx.compose.animation.core.animateFloatAsState((step.ordinal + 1f) / GuideStep.entries.size, UiMotion.settle(), label = "guideFar")
            Box(Modifier.weight(1f).semantics { contentDescription = "Step ${step.ordinal + 1} of ${GuideStep.entries.size}" }) { UiBar(far, color = p.accent) }
            if (onSkip != null) UiButton("Skip", small = true) { onSkip() }
        }
        AnimatedContent(step, Modifier.weight(1f), transitionSpec = { UiMotion.push(targetState > initialState, reduced) }, label = "guideStep") { s ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin).padding(bottom = UiTokens.margin)) {
                if (s == GuideStep.Hello) Box(Modifier.fillMaxWidth().padding(top = Space.xxl, bottom = Space.lg), contentAlignment = Alignment.Center) { LogoHead(100, p.accent) }
                Text(s.title, Modifier.padding(vertical = UiTokens.gap).semantics { heading() }, style = UiTokens.title2, color = p.label)
                content(s)
            }
        }
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(UiTokens.margin), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
            note?.invoke()
            UiButton(action, Modifier.fillMaxWidth(), prominent = true, enabled = enabled, onClick = onNext)
        }
    }
}

/** The pages that need no Linux system. */
@Composable
internal fun ColumnScope.GuideQuestion(step: GuideStep, onOpenSettings: ((String) -> Unit)? = null) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    when (step) {
        GuideStep.Agent -> {
            var picked by remember { mutableStateOf(prefs.getString(GUIDE_AGENT, null) ?: FREE_AGENT) }
            // The pick on screen counts, also when the user taps nothing.
            LaunchedEffect(picked) { prefs.edit().putString(GUIDE_AGENT, picked).apply() }
            UiGroup {
                GUIDE_AGENTS.forEach { id -> row { GuidePick(agentLabel(id), GUIDE_NEEDS[id].orEmpty(), picked == id, brandOfHarness(id)) { picked = id } } }
            }
        }
        GuideStep.Keep -> {
            if (onOpenSettings != null) {
                UiGroup {
                    row { UiRow("Voice mode", "Talk to agents out loud.", icon = UiIcons.Voice, chevron = true, copy = false) { onOpenSettings("Voice") } }
                    row { UiRow("mtty Remote", "Use mtty from a PC browser.", icon = UiIcons.Laptop, chevron = true, copy = false) { onOpenSettings("Browser") } }
                    row { UiRow("Look", "Theme, accent color, and blur.", icon = UiIcons.Look, chevron = true, copy = false) { onOpenSettings("Appearance") } }
                }
            }
            GuidePermissions()
        }
        else -> Unit
    }
}

@Composable
private fun ColumnScope.GuidePermissions() {
    val context = LocalContext.current
    val p = uiPaletteOf()
    val power = context.getSystemService(PowerManager::class.java)
    fun has(perm: String) = context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
    fun hasAllFiles() = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
    fun hasLocation() = has(Manifest.permission.ACCESS_FINE_LOCATION) || has(Manifest.permission.ACCESS_COARSE_LOCATION)
    var notify by remember { mutableStateOf(notifyAllowed(context)) }
    var battery by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    var local by remember { mutableStateOf(localNetworkAllowed(context)) }
    var mic by remember { mutableStateOf(has(Manifest.permission.RECORD_AUDIO)) }
    var location by remember { mutableStateOf(hasLocation()) }
    var files by remember { mutableStateOf(hasAllFiles()) }
    var installs by remember { mutableStateOf(context.packageManager.canRequestPackageInstalls()) }
    var alarms by remember { mutableStateOf(ScheduleAlarm.exact(context)) }
    ResumeCheck {
        notify = notifyAllowed(context)
        battery = power.isIgnoringBatteryOptimizations(context.packageName)
        local = localNetworkAllowed(context)
        mic = has(Manifest.permission.RECORD_AUDIO)
        location = hasLocation()
        files = hasAllFiles()
        installs = context.packageManager.canRequestPackageInstalls()
        alarms = ScheduleAlarm.exact(context)
    }
    val askNotify = rememberPermissionAsk(Manifest.permission.POST_NOTIFICATIONS) { notify = it }
    val askLocal = rememberPermissionAsk(LOCAL_NETWORK) { local = it }
    val askMic = rememberPermissionAsk(Manifest.permission.RECORD_AUDIO) { mic = it }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        location = hasLocation()
    }
    fun state(on: Boolean, open: () -> Unit): @Composable RowScope.() -> Unit = {
        if (on) Icon(Icons.Rounded.Check, "Allowed", Modifier.size(UiTokens.rowChevron), tint = p.accent)
        else UiButton("Allow", small = true, onClick = open)
    }
    UiGroup(header = "Needed") {
        if (Build.VERSION.SDK_INT >= 33) row {
            UiRow("Notifications", "Alerts when agents need you.", icon = Icons.Rounded.Notifications, copy = false, trailing = state(notify) { askNotify() })
        }
        row {
            UiRow("No battery limit", "Keeps agents running in background.", icon = Icons.Rounded.BatteryFull, copy = false, trailing = state(battery) {
                openSystemPage(context, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
            })
        }
        if (Build.VERSION.SDK_INT >= 37) row {
            UiRow("Local network", "Reach router, PC, and Wi-Fi ADB.", icon = Icons.Rounded.Router, copy = false, trailing = state(local) { askLocal() })
        }
    }
    UiGroup(header = "Optional") {
        row {
            UiRow("Microphone", "Voice input and voice mode.", icon = UiIcons.Mic, copy = false, trailing = state(mic) { askMic() })
        }
        row {
            UiRow("Location", "Lets agents read phone location.", icon = Icons.Rounded.LocationOn, copy = false, trailing = state(location) {
                askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            })
        }
        if (Build.VERSION.SDK_INT >= 30) row {
            UiRow("All files", "Lets agents read phone storage.", icon = Icons.Rounded.SdStorage, copy = false, trailing = state(files) {
                openSystemPage(context, Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")))
            })
        }
        row {
            UiRow("Install apps", "Lets agents install built APKs.", icon = Icons.Rounded.InstallMobile, copy = false, trailing = state(installs) {
                openSystemPage(context, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
            })
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) row {
            UiRow("Exact alarms", "Runs scheduled chats on time.", icon = UiIcons.Clock, copy = false, trailing = state(alarms) {
                openSystemPage(context, ScheduleAlarm.settingsIntent(context))
            })
        }
    }
}

@Composable
private fun GuidePick(title: String, detail: String, on: Boolean, brand: String?, onClick: () -> Unit) {
    val p = uiPaletteOf()
    val check by androidx.compose.animation.core.animateFloatAsState(if (on) 1f else 0f, UiMotion.settle(), label = "pick")
    UiRow(title, detail, copy = false, leading = brand?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, UiTokens.rowIcon) } }, trailing = { Icon(Icons.Rounded.Check, if (on) "Picked" else null, Modifier.size(UiTokens.rowChevron).alpha(check), tint = p.accent) }, onClick = onClick)
}

/** The last page: the picked agent installs by itself, then one button signs in. The free agent needs none. */
@Composable
private fun GuideSignIn(mttyd: Mttyd) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    val agents by mttyd.agentSetup.agents.collectAsState()
    val p = uiPaletteOf()
    val id = remember { prefs.getString(GUIDE_AGENT, null) ?: FREE_AGENT }
    val a = agents.firstOrNull { it.id == id }
    var asked by rememberSaveable { mutableStateOf(false) }
    var signing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { mttyd.agentSetup.refreshAgents() }
    LaunchedEffect(a) {
        if (a == null || a.busy != null) return@LaunchedEffect
        if (!a.installed && !asked) { asked = true; mttyd.agentSetup.install(id) }
    }
    // The sign-in runs in a terminal: look again when the user comes back from it.
    ResumeCheck { mttyd.agentSetup.refreshAgents() }
    val name = a?.name ?: agentLabel(id)
    val signed = a?.signedIn == true
    val free = id == FREE_AGENT
    UiGroup(footer = if (a?.installed != true) "Shows in New Chat when ready." else null) {
        row {
            UiInfoRow(
                name, detail = when { a == null -> "Getting ready…"; a.busy != null -> a.line.ifBlank { "Installing…" }; a.installed -> if (signed) "Signed in" else if (free) "Ready, no account needed." else "Installed"; else -> "Not installed" },
                leading = brandOfHarness(id)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, UiTokens.rowIcon) } },
                loading = a == null || a.busy != null, error = a?.error,
                actions = if (a != null && !a.installed && a.busy == null && asked) listOf(RowAction("Install Again", Icons.Rounded.Download) { mttyd.agentSetup.install(id) }) else emptyList(),
            )
        }
        if (a?.installed == true && !signed && !free && (a.login || a.key != null)) row { UiActionRow(if (a.key != null) "Add API Key" else "Sign In", icon = UiIcons.Lock) { signing = true } }
    }
    if (a?.error != null && a.busy == null) UiGroup { row { UiFailedRow("${a.name} Log", logOf(a.error, a.log), again = "Install") { mttyd.agentSetup.install(a.id) } } }
    if (a != null) AgentSignInSheet(mttyd, signing, a.id, a.name, keyName = a.key, onDone = { mttyd.agentSetup.refreshAgents() }, onDismiss = { signing = false })
}
