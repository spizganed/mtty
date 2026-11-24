package com.spizganed.mtty

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onPlaced
import kotlinx.coroutines.launch
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * The top of a session in the Glass style: the title in a glass capsule, the round buttons, then the open sessions as tabs.
 * The chat ([GlassChat]) and its terminal ([GlassTerminalBar]) both draw it, at the same place. A switch between them changes
 * only the content and the bottom; this bar stays. Was: the terminal had its own bar with no tabs.
 * A swipe on the title moves to the next (left) or the previous (right) tab, as the address bar of Safari.
 */
@Composable
internal fun GlassSessionTop(
    title: String, sub: String, subColor: androidx.compose.ui.graphics.Color, brand: String?,
    titleLabel: String, onTitle: () -> Unit,
    tabs: List<Session>, current: String?, onTab: ((Session) -> Unit)?,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    menu: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit,
) {
    val p = glassPaletteOf()
    val here = tabs.indexOfFirst { it.name == current }
    fun by(step: Int) { tabs.getOrNull(here + step)?.let { onTab?.invoke(it) } }
    val switches = onTab != null && tabs.size > 1
    // Ours: the bottom edge of this bar, so the switch reveal leaves it in place (SwitchMemory.keepTop). Only the bar in front writes it.
    val memory = LocalSwitchMemory.current
    Column(modifier.fillMaxWidth().onGloballyPositioned { if (active) memory.keepTop = it.boundsInRoot().bottom }) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GlassTokens.gap),
        ) {
            val swipe = with(LocalDensity.current) { GlassTokens.hit.toPx() }
            Column(
                Modifier.weight(1f).heightIn(min = GlassTokens.hit).glass(RoundedCornerShape(50))
                    .then(if (switches) Modifier.pointerInput(here, tabs.size) {
                        var dx = 0f
                        detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = { if (kotlin.math.abs(dx) > swipe) by(if (dx < 0) 1 else -1) }) { c, d -> c.consume(); dx += d }
                    }.semantics {
                        customActions = listOfNotNull(
                            tabs.getOrNull(here + 1)?.let { CustomAccessibilityAction("Next chat") { by(1); true } },
                            tabs.getOrNull(here - 1)?.let { CustomAccessibilityAction("Previous chat") { by(-1); true } },
                        )
                    } else Modifier)
                    .sessionMenu(titleLabel, onTitle)
                    .padding(horizontal = GlassTokens.margin, vertical = 6.dp),
            ) {
                menu()
                // The chevron shows that the title opens the options.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FadeText(title, "title", active, Modifier.weight(1f, fill = false)) { Text(it, style = GlassTokens.headline, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp), tint = p.secondary)
                }
                if (sub.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    brand?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, p.secondary, 14.dp) }
                    val ink by androidx.compose.animation.animateColorAsState(subColor, GlassMotion.fade(), label = "subInk")
                    FadeText(sub, "sub", active, Modifier.weight(1f, fill = false)) { Text(it, style = GlassTokens.caption1, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
            actions()
        }
        // The open sessions as tabs under the bar: a tap switches.
        if (switches) SessionTabs(tabs, current, active, onTab!!)
    }
}

/**
 * The tabs of the open sessions. The selection is one pill that slides to the tapped tab and stretches on the way: the edge in
 * front leads, the edge behind follows (Glass lens). Each chip draws only its text; the row draws the chip grounds and the pill.
 */
@Composable
private fun SessionTabs(tabs: List<Session>, current: String?, active: Boolean, onTab: (Session) -> Unit) {
    val p = glassPaletteOf()
    val bounds = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateMapOf<String, androidx.compose.ui.geometry.Rect>() }
    val target = bounds[current]
    val memory = LocalSwitchMemory.current
    val start = memory.pill
    val left = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(start?.left ?: Float.NaN) }
    val right = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(start?.right ?: Float.NaN) }
    val reduced = Motion.reduced()
    androidx.compose.runtime.LaunchedEffect(target) {
        val t = target ?: return@LaunchedEffect
        if (left.value.isNaN() || reduced) { left.snapTo(t.left); right.snapTo(t.right); return@LaunchedEffect }
        // The leading edge moves with the stiff spring, the trailing edge with the soft one: the pill stretches, then settles.
        val toRight = t.left > left.value
        kotlinx.coroutines.coroutineScope {
            launch { left.animateTo(t.left, if (toRight) GlassMotion.lensTrail() else GlassMotion.lensLead()) }
            launch { right.animateTo(t.right, if (toRight) GlassMotion.lensLead() else GlassMotion.lensTrail()) }
        }
    }
    val ground = p.label.copy(alpha = 0.12f).compositeOver(p.content)
    val wash = p.accent.copy(alpha = 0.22f).compositeOver(p.content)
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = GlassTokens.margin).padding(bottom = 8.dp)
            .drawBehind {
                bounds.values.forEach { b -> drawRoundRect(ground, b.topLeft, b.size, CornerRadius(b.height / 2)) }
                val t = target ?: return@drawBehind
                if (left.value.isNaN()) return@drawBehind
                val pill = androidx.compose.ui.geometry.Rect(left.value, t.top, right.value, t.bottom)
                if (active) memory.pill = pill
                drawRoundRect(wash, pill.topLeft, pill.size, CornerRadius(pill.height / 2))
            },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        tabs.forEach { s ->
            GlassChip(
                s.title.ifBlank { s.name }.take(SESSION_TAB_MAX), s.name == current, brandOfHarness(s.window), Icons.Rounded.Terminal,
                fill = false, modifier = Modifier.onPlaced { bounds[s.name] = it.boundsInParent() },
            ) { onTab(s) }
        }
    }
    // A tab that closed leaves no ground behind.
    androidx.compose.runtime.SideEffect { bounds.keys.retainAll(tabs.map { it.name }.toSet()) }
}

/**
 * A label that cross-fades to its new words: a tab switch or a new model does not change it in one frame. The first words come
 * from the bar before ([SwitchMemory.words]), so a new screen fades from the old label. [key] names the label.
 */
@Composable
private fun FadeText(text: String, key: String, active: Boolean, modifier: Modifier, content: @Composable (String) -> Unit) {
    val memory = LocalSwitchMemory.current
    var shown by remember { mutableStateOf(memory.words[key] ?: text) }
    androidx.compose.runtime.LaunchedEffect(text) { shown = text }
    if (active) androidx.compose.runtime.SideEffect { memory.words[key] = text }
    val inSpec = GlassMotion.fade<Float>()
    val outSpec = GlassMotion.fade<Float>()
    androidx.compose.animation.AnimatedContent(
        shown, modifier, label = "fadeText",
        transitionSpec = { androidx.compose.animation.fadeIn(inSpec) togetherWith androidx.compose.animation.fadeOut(outSpec) using androidx.compose.animation.SizeTransform(clip = false) },
    ) { content(it) }
}

/** Ours: the longest tab title, in characters. */
internal const val SESSION_TAB_MAX = 24

/**
 * The top of the terminal screen in the Glass style: the same bar and tabs as the chat ([GlassSessionTop]). The title opens
 * the session menu (Close Chat, search). A tab shows that session in the terminal. No back button: system Back returns to Glass.
 */
@Composable
internal fun GlassTerminalBar(
    session: Session?, sessions: List<Session>, connected: Boolean, canChat: Boolean, usage: Usage?, headless: Boolean,
    onView: () -> Unit, onTerminal: () -> Unit, onUsage: () -> Unit, onClose: () -> Unit, onSearch: (() -> Unit)?, onTab: (Session) -> Unit,
    onOpenApp: (() -> Unit)? = null,
    onChatOnly: (() -> Unit)? = null,
    switchButton: Boolean = false,
) {
    val p = glassPaletteOf()
    var menu by remember { mutableStateOf(false) }
    val harness = session?.window?.takeIf { it != "shell" }
    val waiting = session?.prompt != null
    val sub = when {
        !connected -> "Not connected"
        else -> if (harness == null) listOfNotNull("Shell", shortPath(session?.path).ifEmpty { null }).joinToString(" · ")
        // The same words as the chat: a switch changes nothing in the bar. The agent's own screen shows its model.
        else listOfNotNull(if (waiting) "Waiting for you" else null, session?.title?.ifBlank { null } ?: session?.name).joinToString(" · ")
    }
    GlassSessionTop(
        title = (if (harness != null) folderName(session?.path) else null) ?: session?.title?.ifBlank { null } ?: session?.name ?: "mtty",
        sub = sub, subColor = if (!connected) MaterialTheme.colorScheme.error else if (waiting) p.accent else p.secondary,
        brand = harness?.let(::brandOfHarness), titleLabel = "Chat options", onTitle = { menu = true },
        tabs = sessions, current = session?.name, onTab = onTab,
        menu = { SessionMenu(menu, { menu = false }, if (harness != null) "Close Chat" else "Close Shell", onClose, onSearch, onChatOnly.takeUnless { switchButton }) },
    ) {
        // A bubble: the cat opens the app on this session (as in the bubble chat).
        if (onOpenApp != null) GlassOpenAppButton(onOpenApp)
        // A chat-only window has no terminal view of its own: this button starts the terminal in the same session.
        if (headless && canOpenTerminal(session)) GlassIconButton(Icons.Rounded.Terminal, "Open in the terminal", onTerminal)
        if (canChat) GlassSwitchButton(Icons.AutoMirrored.Rounded.Chat, "Show chat", onView)
        // No chat view (the default): this button resumes the conversation in chat only.
        if (switchButton && onChatOnly != null) GlassSwitchButton(Icons.AutoMirrored.Rounded.Chat, "Continue in chat", onChatOnly)
        // A shell window has no chat and no usage: no usage button.
        if (harness != null && (canChat || headless || usage != null)) GlassUsageButton(usage, onUsage)
    }
}
