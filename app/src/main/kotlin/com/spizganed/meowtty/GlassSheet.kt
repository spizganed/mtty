package com.spizganed.meowtty

import androidx.compose.foundation.selection.selectable

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
    var other by remember { mutableStateOf(false) } // "Other folder": the path field shows
    var otherPath by remember { mutableStateOf("/root") }
    val agentNow = agent ?: installed.firstOrNull()?.id ?: SHELL
    val folderNow = if (other) otherPath.trim().takeIf { it.startsWith("/") } else folder ?: projects.firstOrNull()?.path ?: "/"
    val ready = folderNow != null
    Column(Modifier.fillMaxSize().padding(horizontal = GlassTokens.margin)) {
        Row(Modifier.fillMaxWidth().padding(bottom = GlassTokens.gap), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.10f))
                    .clickable(role = Role.Button, onClick = onCancel).padding(horizontal = GlassTokens.margin), contentAlignment = Alignment.Center,
            ) { Text("Cancel", style = GlassTokens.body, color = p.label) }
            Text("New Chat", Modifier.weight(1f), style = GlassTokens.headline, color = p.label, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Spacer(Modifier.width(88.dp))
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(GlassTokens.gap)) {
            // Apple: one pick from a list is a grouped list with a checkmark, not a row of tinted chips. The accent stays for Start chat.
            Text("Agent", Modifier.padding(start = GlassTokens.margin), style = GlassTokens.footnote, color = p.secondary)
            // The shell is no agent, but it starts here too: a plain terminal in the picked folder.
            Column {
                installed.forEachIndexed { i, a ->
                    GlassPickRow(groupShape(i, installed.size + 1), last = false, on = a.id == agentNow, title = a.name, detail = null, brand = a.id) { agent = a.id }
                }
                GlassPickRow(groupShape(installed.size, installed.size + 1), last = true, on = agentNow == SHELL, title = "Shell", detail = "A terminal, no agent", brand = SHELL) { agent = SHELL }
            }
            Text("Folder", Modifier.padding(start = GlassTokens.margin, top = GlassTokens.gap), style = GlassTokens.footnote, color = p.secondary)
            // The workspaces, then the whole Linux system (from /) and any other folder, as in Classic.
            val n = projects.size + 2
            Column {
                projects.forEachIndexed { i, pr ->
                    GlassPickRow(groupShape(i, n), last = false, on = !other && pr.path == folderNow, title = pr.name, detail = pr.branch ?: "folder, no git", brand = null) { folder = pr.path; other = false }
                }
                GlassPickRow(groupShape(n - 2, n), last = false, on = !other && folderNow == "/", title = "Linux System", detail = "The whole system, from /", brand = null) { folder = "/"; other = false }
                GlassPickRow(groupShape(n - 1, n), last = true, on = other, title = "Other Folder", detail = "Any folder of the Linux system", brand = null) { other = true }
            }
            androidx.compose.animation.AnimatedVisibility(other, enter = fadeIn(GlassMotion.fade()) + androidx.compose.animation.expandVertically(GlassMotion.settle()), exit = fadeOut(GlassMotion.fade()) + androidx.compose.animation.shrinkVertically(GlassMotion.settle())) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassTheme(true) {
                        OutlinedTextField(otherPath, { otherPath = it }, Modifier.fillMaxWidth(), placeholder = { Text("Folder path") }, singleLine = true, isError = folderNow == null)
                    }
                    Box(
                        Modifier.heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.10f))
                            .clickable(enabled = folderNow != null, role = Role.Button) { agentd.send("workspace-add", "path" to folderNow); agentd.send("projects") }
                            .padding(horizontal = GlassTokens.margin),
                        contentAlignment = Alignment.Center,
                    ) { Text("Save as Workspace", style = GlassTokens.subhead, color = if (folderNow != null) p.label else p.secondary) }
                }
            }
        }
        val startAlpha by animateFloatAsState(if (ready) 1f else 0.4f, GlassMotion.fade(), label = "start")
        Box(
            Modifier.fillMaxWidth().padding(vertical = GlassTokens.gap).heightIn(min = 52.dp).clip(RoundedCornerShape(50))
                .background(p.accent.copy(alpha = 0.9f * startAlpha))
                .clickable(enabled = ready, role = Role.Button) {
                    val harness = agentNow
                    val headless = harness != SHELL && launch.headlessFor(harness)
                    // The default of the agent (Settings, Agents), as in Classic. With none, the agent picks its own model.
                    // Was: Glass sent no model, so Claude Code always took the model of its settings.json.
                    val d = if (harness == SHELL) null else launch.agentDefault(harness)
                    val real = d?.source?.takeIf { it != "claude" } ?: harness
                    agentd.send(
                        "new", "cwd" to folderNow, "harness" to real, "model" to d?.model, "effort" to d?.effort, *launch.fields(),
                        *(if (headless) arrayOf("headless" to true) else emptyArray()),
                    )
                    onStart()
                },
            contentAlignment = Alignment.Center,
        ) { Text(if (agentNow == SHELL) "Start Shell" else "Start Chat", style = GlassTokens.headline, color = Color.Black.copy(alpha = startAlpha)) }
    }
}

/** One row of a grouped pick list: an optional brand mark, a title, an optional detail line, and a checkmark on the picked row. */
@Composable
private fun GlassPickRow(shape: androidx.compose.ui.graphics.Shape, last: Boolean, on: Boolean, title: String, detail: String?, brand: String?, onClick: () -> Unit) {
    val p = glassPaletteOf()
    Column(Modifier.fillMaxWidth().clip(shape).background(p.group)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight).selectable(on, role = Role.RadioButton, onClick = onClick)
                .padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            brand?.let { brandOfHarness(it) }?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, p.label, 22.dp); Spacer(Modifier.width(GlassTokens.gap)) }
            Column(Modifier.weight(1f)) {
                Text(title, style = GlassTokens.body, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                detail?.let { Text(it, style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            androidx.compose.animation.AnimatedVisibility(on, enter = fadeIn(GlassMotion.fade()), exit = fadeOut(GlassMotion.fade())) {
                Icon(Icons.Rounded.Check, "Picked", Modifier.size(22.dp), tint = p.label)
            }
        }
        if (!last) Box(Modifier.padding(start = GlassTokens.margin).fillMaxWidth().height(0.5.dp).background(p.separator))
    }
}

/** The harness id of a plain shell (agentd: "new" with harness "shell"). */
private const val SHELL = "shell"
