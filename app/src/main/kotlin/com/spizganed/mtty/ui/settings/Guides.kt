package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** What an agent is told to set a thing up together with the user. */
private val SETUP_PROMPTS = mapOf(
    "Tailscale" to
        "Check that Tailscale works between this Linux system and my other device. Ask me for the Tailscale address (100.x.x.x) of the other device, " +
            "then test the link with ping and with a TCP connection to port 22. If it fails, list the likely causes one by one: " +
            "Tailscale off on a device, a different account, a firewall on the PC, or battery limits on the phone.",
    "SSH in both ways" to
        "Set up SSH key login in both directions between this Linux system and my PC. On this side, install an SSH server " +
            "and run it on port 2222 with password login off. Make an ed25519 key here and show me its public key so I can add it to the PC. " +
            "Ask me for the PC address and user, then add the PC public key to the authorized keys here. Test both directions and write the " +
            "ssh commands I should use. Never print a private key.",
)

/** One row for each of [titles]: an agent sets it up with you. The text goes into the message box of the open chat, or is copied when there is none. */
@Composable
internal fun AskAgentRows(vararg titles: String) {
    val ask = LocalAskAgent.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    UiGroup(footer = if (copied) "Copied, paste in a chat." else null) {
        titles.forEach { t ->
            row { UiRow("Ask agent: $t", icon = Icons.Rounded.AutoAwesome, chevron = ask != null, copy = false) {
                val text = SETUP_PROMPTS.getValue(t)
                if (ask != null) ask(text) else { clipboard.setText(androidx.compose.ui.text.AnnotatedString(text)); copied = true }
            } }
        }
    }
}
