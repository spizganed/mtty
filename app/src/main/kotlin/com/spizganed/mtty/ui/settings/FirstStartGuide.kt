package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.SmartToy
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
    "claude" to "You have a Claude plan, or an Anthropic key.",
    "codex" to "You have a ChatGPT plan, or an OpenAI key.",
    "opencode" to "You have nothing yet: it has free models.",
    "antigravity" to "You have a Google account.",
    "pimono" to "You have an API key of any service.",
)

/** The step the guide stands on: it goes on there when Android stopped the app, and after the install of the Linux system. */
private const val GUIDE_STEP = "first_start_guide_step"

/** The pages of the guide, one question each. The pages up to [Keep] need no Linux system, so they run while it installs. */
internal enum class GuideStep(val title: String) {
    Hello("Welcome to mtty"), Experience("Have you used coding agents before?"), Look("Pick your look"), Ask("How much should it ask?"),
    Keep("Keep it running"), Agent("Pick your agent"), Extras("Extras"), Ready("Ready"),
}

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
internal fun FirstStartGuide(mttyd: Mttyd, first: GuideStep = GuideStep.Experience, onDone: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    val from = first.coerceAtLeast(GuideStep.Experience)
    var step by rememberSaveable { mutableStateOf(from) }
    fun finish() { prefs.edit().putBoolean(FIRST_START_GUIDE_DONE, true).putBoolean("access.asked", true).remove(GUIDE_STEP).apply(); onDone() }
    fun go(to: GuideStep) { step = to; if (!prefs.getBoolean(FIRST_START_GUIDE_DONE, false)) saveGuideStep(prefs, to) }
    val back = { if (step > from) go(GuideStep.entries[step.ordinal - 1]) else finish() }
    BackHandler { back() }
    GuideFrame(step, onBack = back, onSkip = ::finish, action = if (step == GuideStep.Ready) "Start" else "Next", onNext = { if (step == GuideStep.Ready) finish() else go(GuideStep.entries[step.ordinal + 1]) }) { s ->
        when (s) {
            GuideStep.Agent -> GuideAgents(mttyd)
            GuideStep.Extras -> GuideExtras()
            GuideStep.Ready -> GuideReady(mttyd)
            else -> GuideQuestion(s)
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
                if (s == GuideStep.Hello || s == GuideStep.Ready) Box(Modifier.fillMaxWidth().padding(top = Space.xxl, bottom = Space.lg), contentAlignment = Alignment.Center) { LogoHead(100, p.accent) }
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

/** The pages that need no Linux system. Each has a good answer picked already. */
@Composable
internal fun ColumnScope.GuideQuestion(step: GuideStep) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    when (step) {
        GuideStep.Experience -> UiGroup(footer = "This sets how much mtty shows. You can change it at any time in Settings, Look.") {
            row { GuidePick("New to this", "mtty tells you what happened, in plain words.", AppTheme.detail == DetailLevel.Simple) { AppTheme.pickDetail(DetailLevel.Simple) } }
            row { GuidePick("I know my way", "Every tool, command, timer and thought.", AppTheme.detail == DetailLevel.Detailed) { AppTheme.pickDetail(DetailLevel.Detailed) } }
        }
        GuideStep.Look -> GuideLook()
        GuideStep.Ask -> {
            val launch = remember { LaunchPrefs(prefs) }
            val mode by launch.mode.collectAsState()
            UiGroup(footer = "An agent can edit files and run commands. Claude Code can tell what is risky, and Antigravity can ask every time. Most other agents work without asking.") {
                listOf("auto", "manual", "bypassPermissions").forEach { id ->
                    row { GuidePick(PERMISSION_MODES.first { it.first == id }.second + if (id == "auto") " (recommended)" else "", PERMISSION_HELP[id].orEmpty(), mode == id) { launch.setMode(id) } }
                }
            }
        }
        GuideStep.Keep -> KeepAliveItems(access = false)
        else -> Unit
    }
}

@Composable
private fun GuidePick(title: String, detail: String, on: Boolean, onClick: () -> Unit) {
    val p = uiPaletteOf()
    val check by androidx.compose.animation.core.animateFloatAsState(if (on) 1f else 0f, UiMotion.settle(), label = "pick")
    UiRow(title, detail, copy = false, trailing = { Icon(Icons.Rounded.Check, if (on) "Picked" else null, Modifier.size(UiTokens.rowChevron).alpha(check), tint = p.accent) }, onClick = onClick)
}

/** What is not needed to start. Each has its place in Settings, so nothing here has to be decided now. */
@Composable
private fun ColumnScope.GuideExtras() {
    KeepAliveItems(keep = false)
    UiGroup(header = "Later, in Settings") {
        row { UiRow("Voice", "Speak a message, listen to a reply. In Chats and alerts.", icon = Icons.Rounded.RecordVoiceOver, copy = false) }
        row { UiRow("Backup", "One locked file with everything. In Files and backup.", icon = Icons.Rounded.Save, copy = false) }
        row { UiRow("Remote access", "Reach this phone from your other devices.", icon = Icons.Rounded.VpnLock, copy = false) }
        row { UiRow("Desktop", "A Linux desktop on this phone. In Advanced.", icon = Icons.Rounded.DesktopWindows, copy = false) }
    }
}

/** The last page checks what a first chat needs, and says what to do about what is missing. */
@Composable
private fun GuideReady(mttyd: Mttyd) {
    val agents by mttyd.agentSetup.agents.collectAsState()
    val p = uiPaletteOf()
    val have = agents.filter { it.installed }
    val working = agents.any { it.busy != null }
    UiGroup(footer = if (have.isEmpty() && !working) null else "Type what you want on the next page, or tap one of the examples.") {
        row { UiRow("The Linux system works", icon = Icons.Rounded.CheckCircle, copy = false) }
        row {
            when {
                have.isNotEmpty() -> UiRow(have.joinToString(", ") { it.name }, "Sign in when the first chat starts.", icon = Icons.Rounded.CheckCircle, copy = false)
                working -> UiRow("Your agent installs", "You can go on. It shows on the next page when it is ready.", copy = false, trailing = { UiSpinner() })
                else -> UiRow("No agent yet", "Go back one or two pages and install one, or do it later in Settings, Agents and accounts.", icon = Icons.Rounded.SmartToy, copy = false)
            }
        }
    }
}

/** The main agents, each with Install, its progress, or "Installed". Sign-in happens in the first chat. */
@Composable
private fun GuideAgents(mttyd: Mttyd) {
    val agents by mttyd.agentSetup.agents.collectAsState()
    LaunchedEffect(Unit) { mttyd.agentSetup.refreshAgents() }
    val p = uiPaletteOf()
    val shown = GUIDE_AGENTS.mapNotNull { id -> agents.firstOrNull { it.id == id } }
    if (shown.isEmpty()) {
        UiGroup { row { UiRow("Loading agents", detail = "This takes a moment after the install.", copy = false) } }
        return
    }
    UiGroup(footer = "Install the one you have a plan for. You can add more later in Settings, Agents and accounts.") {
        shown.forEach { a ->
            val brand = brandOfHarness(a.id)?.takeIf { hasBrandIcon(it) }
            row {
                UiInfoRow(
                    a.name,
                    detail = when { a.busy != null -> a.line.ifBlank { "Installing" }; else -> GUIDE_NEEDS[a.id] ?: a.about },
                    leading = brand?.let { b -> { BrandIcon(b, p.label, 24.dp) } },
                    icon = if (brand == null) Icons.Rounded.SmartToy else null,
                    status = if (a.installed && a.busy == null) "Installed" else null, tone = PillTone.Good,
                    statusIcon = if (a.installed && a.busy == null) Icons.Rounded.CheckCircle else null,
                    loading = a.busy != null, error = a.error,
                    actions = if (a.installed || a.busy != null) emptyList() else listOf(RowAction("Install", Icons.Rounded.Download) { mttyd.agentSetup.install(a.id) }),
                )
            }
            if (a.log.isNotEmpty() && (a.busy != null || a.error != null)) row { LogBox(a.log, Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.gap)) }
        }
    }
}
