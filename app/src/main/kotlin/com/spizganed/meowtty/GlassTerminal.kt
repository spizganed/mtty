package com.spizganed.meowtty

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * The top of the terminal screen in the Glass style: the title in a glass capsule, then round glass buttons.
 * The same layout as the top of [GlassChat]. No back button: system Back returns to the Glass screens.
 * Was: the Classic top bar in Glass colors. Is: a Glass layout.
 */
@Composable
internal fun GlassTerminalBar(
    title: String, path: String?, harness: String?, connected: Boolean, canChat: Boolean, usage: Usage?, headless: Boolean,
    onView: () -> Unit, onTerminal: () -> Unit, onUsage: () -> Unit, onClose: () -> Unit, onSearch: (() -> Unit)? = null,
) {
    val p = glassPaletteOf()
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GlassTokens.gap),
    ) {
        // The same hold-to-close X as the chat. No session: nothing to close.
        if (harness != null) GlassHoldClose("Close session", onClose)
        Column(
            Modifier.weight(1f).heightIn(min = GlassTokens.hit).glass(RoundedCornerShape(50))
                .then(if (harness != null) Modifier.sessionMenu("Chat options") { menu = true } else Modifier)
                .padding(horizontal = GlassTokens.margin, vertical = 6.dp),
        ) {
            SessionMenu(menu, { menu = false }, "Close Chat", onClose, onSearch)
            // The chevron shows that the title opens the session menu.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (harness == null) "MeowTTY" else title, Modifier.weight(1f, fill = false), style = GlassTokens.headline, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (harness != null) Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp), tint = p.secondary)
            }
            val sub = if (!connected) "Not connected" else listOfNotNull(usage?.model ?: harness?.let(::agentLabel), shortPath(path).ifEmpty { null }).joinToString(" · ")
            if (sub.isNotEmpty()) Text(
                sub, style = GlassTokens.caption1, color = if (connected) p.secondary else MaterialTheme.colorScheme.error,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        // A chat-only window has no terminal view of its own: this button starts the terminal in the same session.
        if (headless) GlassIconButton(Icons.Rounded.Terminal, "Open in the terminal", onTerminal)
        if (canChat) GlassSwitchButton(Icons.AutoMirrored.Rounded.Chat, "Show chat", onView)
        // A shell window has no chat and no usage: no usage button.
        if (harness != null && (canChat || headless || usage != null)) GlassUsageButton(usage, onUsage)
    }
}
