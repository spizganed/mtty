package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*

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

/** The agents that step 3 of the guide offers, in this order. The agent ids of mttyd (`agents`). */
private val GUIDE_AGENTS = listOf("claude", "codex", "opencode", "antigravity", "pimono")

/** The titles of the 3 steps of the guide. */
private val GUIDE_STEPS = listOf("Permissions", "Linux Distro & Storage", "Install First Agent")

/**
 * Shows the first-start guide once, over the Glass home, when the pref [FIRST_START_GUIDE_DONE] is false.
 * A user who has a Linux system and 1 or more installed agents does not see it: the pref is set at once.
 * The decision waits for the first agent list of mttyd.
 */
@Composable
internal fun FirstStartGuideAuto(mttyd: Mttyd) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    var show by rememberSaveable { mutableStateOf(false) }
    var decided by rememberSaveable { mutableStateOf(prefs.getBoolean(FIRST_START_GUIDE_DONE, false)) }
    val agents by mttyd.agentSetup.agents.collectAsState()
    val distro by (context.applicationContext as App).userland.installed.collectAsState()
    LaunchedEffect(decided) { if (!decided) mttyd.agentSetup.refreshAgents() }
    LaunchedEffect(agents, distro, decided) {
        if (decided || agents.isEmpty()) return@LaunchedEffect
        decided = true
        if (distro != null && agents.any { it.installed }) prefs.edit().putBoolean(FIRST_START_GUIDE_DONE, true).apply()
        else show = true
    }
    if (show) FirstStartGuide(mttyd) { show = false }
}

/**
 * The first-start guide, a full screen in 3 steps: 1 permissions, 2 the Linux system and storage, 3 the first agent.
 * Skip and Finish set [FIRST_START_GUIDE_DONE] and run [onDone]. Back goes to the step before; on step 1 it skips.
 * Settings, Permissions & Setup opens it again at any time.
 */
@Composable
internal fun FirstStartGuide(mttyd: Mttyd, onDone: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    var step by rememberSaveable { mutableIntStateOf(0) }
    var forward by remember { mutableStateOf(true) }
    fun finish() { prefs.edit().putBoolean(FIRST_START_GUIDE_DONE, true).apply(); onDone() }
    fun go(to: Int) { forward = to > step; step = to }
    BackHandler { if (step > 0) go(step - 1) else finish() }
    val reduced = Motion.reduced()
    GlassFrame(
        GUIDE_STEPS[step], subtitle = "Step ${step + 1} of ${GUIDE_STEPS.size}",
        onBack = { if (step > 0) go(step - 1) else finish() },
        actions = { GlassButton("Skip", small = true) { finish() } },
    ) {
        AnimatedContent(step, Modifier.weight(1f), transitionSpec = { GlassMotion.push(forward, reduced) }, label = "guideStep") { s ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = GlassTokens.margin).padding(bottom = GlassTokens.margin)) {
                when (s) {
                    0 -> KeepAliveItems()
                    1 -> {
                        Spacer(Modifier.height(Space.sm))
                        LinuxSystemsPanel()
                        val free = remember { context.filesDir.usableSpace shr 30 }
                        GlassGroup(header = "Storage") {
                            row { GlassRow("Free space", value = "$free GB", copy = false) }
                            row { PhoneStorageToggle() }
                        }
                    }
                    else -> GuideAgents(mttyd)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(GlassTokens.margin),
            horizontalArrangement = Arrangement.spacedBy(GlassTokens.gap),
        ) {
            if (step > 0) GlassButton("Back", Modifier.weight(1f)) { go(step - 1) }
            val last = step == GUIDE_STEPS.lastIndex
            GlassButton(if (last) "Finish" else "Next", Modifier.weight(1f), prominent = true) { if (last) finish() else go(step + 1) }
        }
    }
}

/** Step 3: the main agents, each with Install, its progress, or "Installed". Sign-in happens in the first chat. */
@Composable
private fun GuideAgents(mttyd: Mttyd) {
    val agents by mttyd.agentSetup.agents.collectAsState()
    LaunchedEffect(Unit) { mttyd.agentSetup.refreshAgents() }
    val p = glassPaletteOf()
    val shown = GUIDE_AGENTS.mapNotNull { id -> agents.firstOrNull { it.id == id } }
    if (shown.isEmpty()) {
        GlassGroup { row { GlassRow("Loading agents", detail = "mttyd starts with the Linux system.", copy = false) } }
        return
    }
    GlassGroup(footer = "Install 1 agent now. You can add more in Settings, Agents. Sign in when the first chat starts.") {
        shown.forEach { a ->
            val brand = brandOfHarness(a.id)?.takeIf { hasBrandIcon(it) }
            row {
                GlassInfoRow(
                    a.name,
                    detail = when { a.busy != null -> a.line.ifBlank { "Installing" }; else -> a.about },
                    leading = brand?.let { b -> { BrandIcon(b, p.label, 24.dp) } },
                    icon = if (brand == null) Icons.Rounded.SmartToy else null,
                    status = if (a.installed && a.busy == null) "Installed" else null, tone = PillTone.Good,
                    statusIcon = if (a.installed && a.busy == null) Icons.Rounded.CheckCircle else null,
                    loading = a.busy != null, error = a.error,
                    actions = if (a.installed || a.busy != null) emptyList() else listOf(RowAction("Install", Icons.Rounded.Download) { mttyd.agentSetup.install(a.id) }),
                )
            }
            if (a.log.isNotEmpty() && (a.busy != null || a.error != null)) row { LogBox(a.log, Modifier.padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap)) }
        }
    }
}
