package com.spizganed.meowtty

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * A sheet of the Glass style (Apple, HIG Sheets): a scoped task over the current screen. It has a grabber, two detents (medium and
 * large) and a swipe down that closes it. It is inset from the screen edge so the content peeks through, it has a large corner
 * radius, and at full height it turns more opaque to keep the focus on the task. [content] gets `expanded`.
 */
@Composable
fun GlassSheet(visible: Boolean, onDismiss: () -> Unit, content: @Composable (expanded: Boolean) -> Unit) {
    var expanded by remember(visible) { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = visible, onBack = onDismiss)
    val screen = LocalConfiguration.current.screenHeightDp.dp
    val height by animateDpAsState(if (expanded) screen * 0.9f else screen * 0.58f, GlassMotion.settle(), label = "detent")
    val opaque by animateFloatAsState(if (expanded) 0.82f else 0.30f, GlassMotion.fade(Motion.SCREEN), label = "opaque")
    AnimatedVisibility(visible, enter = fadeIn(GlassMotion.fade(Motion.SCREEN)), exit = fadeOut(GlassMotion.fade(Motion.SCREEN))) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))
                    .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
            )
            Column(
                Modifier.align(Alignment.BottomCenter)
                    .animateEnterExit(enter = slideInVertically(GlassMotion.settle()) { it }, exit = slideOutVertically(GlassMotion.fade(Motion.SCREEN)) { it })
                    .padding(horizontal = 8.dp).navigationBarsPadding().padding(bottom = 8.dp)
                    .fillMaxWidth().height(height)
                    .glass(RoundedCornerShape(32.dp)).background(Color.Black.copy(alpha = opaque)),
            ) {
                // The grabber and its drag area.
                var drag by remember { mutableStateOf(0f) }
                Box(
                    Modifier.fillMaxWidth().height(28.dp).pointerInput(expanded) {
                        detectVerticalDragGestures(
                            onDragStart = { drag = 0f },
                            onDragEnd = {
                                when {
                                    drag < -60f -> expanded = true
                                    drag > 60f -> if (expanded) expanded = false else onDismiss()
                                }
                            },
                        ) { _, dy -> drag += dy }
                    },
                    contentAlignment = Alignment.Center,
                ) { Box(Modifier.width(40.dp).height(5.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.4f))) }
                content(expanded)
            }
        }
    }
}

/**
 * "New chat" as a sheet. Cancel is at the leading edge and the title is in the middle (Apple). Two choices, agent and folder, then one
 * prominent button. [onStart] runs after the message is sent.
 */
@Composable
fun GlassNewChat(agentd: Agentd, launch: LaunchPrefs, expanded: Boolean, onCancel: () -> Unit, onStart: () -> Unit) {
    val p = glassPaletteOf()
    val agents by agentd.agentSetup.agents.collectAsState()
    val projects by agentd.projects.collectAsState()
    LaunchedEffect(Unit) { agentd.agentSetup.refreshAgents(); agentd.send("projects") }
    val installed = agents.filter { it.installed }
    var agent by remember { mutableStateOf<String?>(null) }
    var folder by remember { mutableStateOf<String?>(null) }
    val agentNow = agent ?: installed.firstOrNull()?.id
    val folderNow = folder ?: projects.firstOrNull()?.path
    val ready = agentNow != null && folderNow != null
    Column(Modifier.fillMaxSize().padding(horizontal = GlassTokens.margin)) {
        Row(Modifier.fillMaxWidth().padding(bottom = GlassTokens.gap), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.10f))
                    .clickable(role = Role.Button, onClick = onCancel).padding(horizontal = GlassTokens.margin), contentAlignment = Alignment.Center,
            ) { Text("Cancel", style = GlassTokens.body, color = p.label) }
            Text("New chat", Modifier.weight(1f), style = GlassTokens.headline, color = p.label, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Spacer(Modifier.width(88.dp))
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(GlassTokens.gap)) {
            Text("Agent", style = GlassTokens.footnote, color = p.secondary)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                installed.forEach { a ->
                    val on = a.id == agentNow
                    val bg by animateColorAsState(if (on) p.accent.copy(alpha = 0.9f) else p.label.copy(alpha = 0.10f), GlassMotion.fade(), label = "chip")
                    Row(
                        Modifier.heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).background(bg)
                            .clickable(role = Role.RadioButton) { agent = a.id }.padding(horizontal = GlassTokens.margin),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        brandOfHarness(a.id)?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, if (on) Color.Black else p.label, 18.dp, useTint = on) }
                        Text(a.name, style = GlassTokens.subhead, color = if (on) Color.Black else p.label, maxLines = 1)
                    }
                }
                if (installed.isEmpty()) Text("No agent is installed. Add one in Settings, Agents.", style = GlassTokens.subhead, color = p.secondary)
            }
            Text("Folder", Modifier.padding(top = GlassTokens.gap), style = GlassTokens.footnote, color = p.secondary)
            projects.forEach { pr ->
                val on = pr.path == folderNow
                val bg by animateColorAsState(if (on) p.label.copy(alpha = 0.14f) else p.label.copy(alpha = 0.05f), GlassMotion.fade(), label = "row")
                Row(
                    Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight).clip(RoundedCornerShape(16.dp)).background(bg)
                        .clickable(role = Role.RadioButton) { folder = pr.path }.padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(pr.name, style = GlassTokens.body, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(pr.branch ?: "folder, no git", style = GlassTokens.footnote, color = p.secondary, maxLines = 1)
                    }
                    androidx.compose.animation.AnimatedVisibility(on, enter = fadeIn(GlassMotion.fade()), exit = fadeOut(GlassMotion.fade())) {
                        Icon(Icons.Rounded.Check, "Picked", Modifier.size(22.dp), tint = p.label)
                    }
                }
            }
        }
        val startAlpha by animateFloatAsState(if (ready) 1f else 0.4f, GlassMotion.fade(), label = "start")
        Box(
            Modifier.fillMaxWidth().padding(vertical = GlassTokens.gap).heightIn(min = 52.dp).clip(RoundedCornerShape(50))
                .background(p.accent.copy(alpha = 0.9f * startAlpha))
                .clickable(enabled = ready, role = Role.Button) {
                    val harness = agentNow!!
                    val headless = launch.headlessFor(harness)
                    agentd.send("new", "cwd" to folderNow, "harness" to harness, *launch.fields(), *(if (headless) arrayOf("headless" to true) else emptyArray()))
                    onStart()
                },
            contentAlignment = Alignment.Center,
        ) { Text("Start chat", style = GlassTokens.headline, color = Color.Black.copy(alpha = startAlpha)) }
    }
}
