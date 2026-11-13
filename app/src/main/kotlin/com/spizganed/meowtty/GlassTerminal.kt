package com.spizganed.meowtty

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
    menu: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit,
) {
    val p = glassPaletteOf()
    val here = tabs.indexOfFirst { it.name == current }
    fun by(step: Int) { tabs.getOrNull(here + step)?.let { onTab?.invoke(it) } }
    val switches = onTab != null && tabs.size > 1
    // Ours: the bottom edge of this bar, so the switch reveal leaves it in place (TerminalSwitch.keepTop).
    Column(modifier.fillMaxWidth().onGloballyPositioned { TerminalSwitch.keepTop = it.boundsInRoot().bottom }) {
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
                    Text(title, Modifier.weight(1f, fill = false), style = GlassTokens.headline, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp), tint = p.secondary)
                }
                if (sub.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    brand?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, p.secondary, 14.dp) }
                    Text(sub, Modifier.weight(1f, fill = false), style = GlassTokens.caption1, color = subColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            actions()
        }
        // The other open sessions as tabs under the bar: a tap switches.
        if (switches) Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = GlassTokens.margin).padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            tabs.forEach { s -> GlassChip(s.title.ifBlank { s.name }.take(SESSION_TAB_MAX), s.name == current, brandOfHarness(s.window), Icons.Rounded.Terminal) { onTab?.invoke(s) } }
        }
    }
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
) {
    val p = glassPaletteOf()
    var menu by remember { mutableStateOf(false) }
    val harness = session?.window?.takeIf { it != "shell" }
    val waiting = session?.prompt != null
    val sub = when {
        !connected -> "Not connected"
        else -> if (harness == null) listOfNotNull("Shell", shortPath(session?.path).ifEmpty { null }).joinToString(" · ")
        // The same words as the chat: a switch changes nothing in the bar.
        else listOfNotNull(if (waiting) "Waiting for you" else null, usage?.model ?: agentName(harness), usage?.effort?.let { "$it effort" }).joinToString(" · ")
    }
    GlassSessionTop(
        title = session?.title?.ifBlank { null } ?: session?.name ?: "MeowTTY",
        sub = sub, subColor = if (!connected) MaterialTheme.colorScheme.error else if (waiting) p.accent else p.secondary,
        brand = harness?.let(::brandOfHarness), titleLabel = "Chat options", onTitle = { menu = true },
        tabs = sessions, current = session?.name, onTab = onTab,
        menu = { SessionMenu(menu, { menu = false }, if (harness != null) "Close Chat" else "Close Shell", onClose, onSearch) },
    ) {
        // A chat-only window has no terminal view of its own: this button starts the terminal in the same session.
        if (headless) GlassIconButton(Icons.Rounded.Terminal, "Open in the terminal", onTerminal)
        if (canChat) GlassSwitchButton(Icons.AutoMirrored.Rounded.Chat, "Show chat", onView)
        // A shell window has no chat and no usage: no usage button.
        if (harness != null && (canChat || headless || usage != null)) GlassUsageButton(usage, onUsage)
    }
}
