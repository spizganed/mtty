package com.spizganed.mtty.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.DialogProperties
import com.spizganed.mtty.App
import com.spizganed.mtty.daemon.Mttyd
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.MarkdownDocument

/** The title, the icon and, where the title does not tell, the info of a group of tools. A group that this app does not know shows its id. */
internal fun groupLook(id: String) = when (id) {
    "alerts" -> Triple("Alerts & questions", Icons.Rounded.Notifications, null)
    "clipboard" -> Triple("Clipboard", Icons.Rounded.ContentPaste, null)
    "device" -> Triple("Battery & network", Icons.Rounded.BatteryFull, null)
    "location" -> Triple("Location", Icons.Rounded.LocationOn, null)
    "share" -> Triple("Open, share, speak", Icons.Rounded.Share, null)
    "agents" -> Triple("Other agents", UiIcons.Helper, "An agent can hand part of its work to another agent. That work counts against the plan of the other agent.")
    "delegate-subagents" -> Triple("Subagents in Delegates", UiIcons.Helper, "Allow a delegated agent to start its own subagents or further delegates. Off by default.")
    "apps" -> Triple("Control apps", Icons.Rounded.TouchApp, "Agents can open, tap and read apps on this phone, to test what they build. It needs Always-on ADB.")
    "servers" -> Triple("Servers", UiIcons.Servers, null)
    "keys" -> Triple("Keys", Icons.Rounded.Key, null)
    "browser" -> Triple("Browser", Icons.Rounded.Public, null)
    else -> Triple(id, Icons.Rounded.Extension, null)
}

/** Settings, Agent tools: what agents may use and add to a chat, and what they are told. */
@Composable
internal fun AgentToolsPage(mttyd: Mttyd, onAdb: () -> Unit) {
    val state by mttyd.agentTools.state.collectAsState()
    LaunchedEffect(Unit) { mttyd.agentTools.ask() }
    val s = state
    if (s == null) UiSkeletonRows(3)
    else UiGroup {
        s.groups.forEach { g ->
            val (title, icon, info) = groupLook(g.id)
            row { UiToggleRow(title, null, g.on, icon = icon, info = info) { mttyd.agentTools.turn(g.id, it) } }
        }
    }
    AgentExtraRows()
    UiGroup { row { UiRow("agentADB", icon = Icons.Rounded.TouchApp, chevron = true, onClick = onAdb) } }
    if (s != null) {
        var open by remember { mutableStateOf(false) }
        UiGroup { row { UiRow("What agents are told", icon = Icons.Rounded.Description, value = "${s.chars} characters", chevron = true) { open = true } } }
        if (open) PromptPage(s.prompt) { open = false }
    }
}

/** The prompt of the agents, a full page over Settings. */
@Composable
private fun PromptPage(text: String, onBack: () -> Unit) {
    FadeDialog(onBack, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false), page = true) { close ->
        val context = LocalContext.current
        UiFrame("What agents are told", onBack = close, actions = {
            UiIconButton(Icons.Rounded.ContentCopy, "Copy all", {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("prompt", text))
            })
        }) {
            Column(Modifier.fillMaxSize().scrollFaded(rememberScrollState()).padding(horizontal = UiTokens.margin)) {
                // Plain: as Markdown its examples (an image, <topic>) would not show.
                SelectionContainer { androidx.compose.material3.Text(text, style = UiTokens.subhead, color = uiPaletteOf().label) }
                Spacer(Modifier.height(Space.xxl))
            }
        }
    }
}

/** What agents may add to a chat. */
@Composable
private fun AgentExtraRows() {
    val userland = (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).userland
    UiGroup(header = "Extras") {
        row {
            var react by remember { mutableStateOf(userland.quickReactions) }
            UiToggleRow("Quick reactions", null, react, icon = Icons.Rounded.EmojiEmotions, info = "When a message needs no real answer, such as thanks, the agent can reply with an emoji on it. This adds about 80 tokens to each new chat.") { react = it; userland.quickReactions = it }
        }
        row {
            var offer by remember { mutableStateOf(userland.projectIconOffer) }
            UiToggleRow("Offer project icons", null, offer, icon = Icons.Rounded.Image, info = "If a project has no icon, the agent offers once to make one.") { offer = it; userland.projectIconOffer = it }
        }
    }
}
