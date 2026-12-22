package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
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
    "Always-on ADB" to
        "Set up always-on ADB for the phone that runs this app. Install the Android platform tools in this Linux system if they are missing. " +
            "I have Developer options, Wireless debugging, Pair device with pairing code open. Ask me for the pairing address, port and code, then run adb pair. " +
            "Then ask me for the address and port on the main Wireless debugging screen (it differs from the pairing port) and run adb connect. " +
            "Then run adb tcpip 5555, run adb connect localhost:5555 and check adb devices. Never guess an address or a code. " +
            "At the end, tell me in two lines that it works on any network and that only a restart of the phone stops it.",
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
    UiGroup(footer = if (copied) "Copied. Start a chat and paste it." else null) {
        titles.forEach { t ->
            row { UiRow("Ask an agent to set up $t", icon = Icons.Rounded.AutoAwesome, chevron = ask != null, copy = false) {
                val text = SETUP_PROMPTS.getValue(t)
                if (ask != null) ask(text) else { clipboard.setText(androidx.compose.ui.text.AnnotatedString(text)); copied = true }
            } }
        }
    }
}
