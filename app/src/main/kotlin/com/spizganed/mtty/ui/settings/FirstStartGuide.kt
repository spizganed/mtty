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
import androidx.compose.material.icons.rounded.Download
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
internal enum class GuideStep(val title: String) { Hello("Welcome to mtty"), Agent("Pick your agent"), Keep("Keep it running"), SignIn("Sign in") }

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
    BackHandler { back() }
    GuideFrame(step, onBack = back, onSkip = ::finish, action = if (step == GuideStep.SignIn) "Start Chatting" else "Next", onNext = { if (step == GuideStep.SignIn) finish() else go(GuideStep.entries[step.ordinal + 1]) }) { s ->
        when (s) {
            GuideStep.SignIn -> GuideSignIn(mttyd)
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
internal fun ColumnScope.GuideQuestion(step: GuideStep) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    when (step) {
        GuideStep.Agent -> {
            var picked by remember { mutableStateOf(prefs.getString(GUIDE_AGENT, null) ?: FREE_AGENT) }
            // The pick on screen counts, also when the user taps nothing.
            LaunchedEffect(picked) { prefs.edit().putString(GUIDE_AGENT, picked).apply() }
            UiGroup(footer = "Pick by what you have. You can add more agents later in Settings, Agents and accounts.") {
                GUIDE_AGENTS.forEach { id -> row { GuidePick(agentLabel(id), GUIDE_NEEDS[id].orEmpty(), picked == id, brandOfHarness(id)) { picked = id } } }
            }
        }
        GuideStep.Keep -> KeepAliveItems(access = false)
        else -> Unit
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
    val tools by mttyd.agentSetup.tools.collectAsState()
    val p = uiPaletteOf()
    val id = remember { prefs.getString(GUIDE_AGENT, null) ?: FREE_AGENT }
    val a = agents.firstOrNull { it.id == id }
    var asked by rememberSaveable { mutableStateOf(false) }
    var signing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { mttyd.agentSetup.refreshAgents() }
    LaunchedEffect(a) {
        if (a == null || a.busy != null) return@LaunchedEffect
        if (a.installed) mttyd.agentSetup.refreshTools(fresh = true)
        else if (!asked) { asked = true; mttyd.agentSetup.install(id) }
    }
    // The sign-in runs in a terminal: look again when the user comes back from it.
    ResumeCheck { if (a?.installed == true) mttyd.agentSetup.refreshTools(fresh = true) }
    val name = a?.name ?: agentLabel(id)
    val signed = tools[id]?.signedIn == true
    val free = id == FREE_AGENT
    UiGroup(footer = when {
        a?.installed != true -> "You can go on: it shows in New Chat when it is ready."
        free -> "Type what you want on the next page."
        signed -> "Type what you want on the next page."
        else -> "You can also do it later: the first chat asks for it."
    }) {
        row {
            UiInfoRow(
                name, detail = when { a == null -> "Getting ready"; a.busy != null -> a.line.ifBlank { "Installing" }; a.installed -> if (signed) "Signed in" else if (free) "Ready. Its free models need no account." else "Installed"; else -> "Not installed" },
                leading = brandOfHarness(id)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, UiTokens.rowIcon) } },
                loading = a == null || a.busy != null, error = a?.error,
                actions = if (a != null && !a.installed && a.busy == null && asked) listOf(RowAction("Install Again", Icons.Rounded.Download) { mttyd.agentSetup.install(id) }) else emptyList(),
            )
        }
        if (a?.installed == true && !signed && !free && (a.login || a.key != null)) row { UiActionRow(if (a.key != null) "Add an API Key" else "Sign In", icon = UiIcons.Lock) { signing = true } }
    }
    if (a != null && a.log.isNotEmpty() && (a.busy != null || a.error != null)) LogBox(a.log, Modifier.padding(vertical = UiTokens.gap))
    if (a != null) AgentSignInSheet(mttyd, signing, a.id, a.name, keyName = a.key, onDone = { mttyd.agentSetup.refreshTools(fresh = true) }, onDismiss = { signing = false })
}
