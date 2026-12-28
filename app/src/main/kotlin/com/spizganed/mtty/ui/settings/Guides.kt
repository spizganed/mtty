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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** A job an agent does together with the user: [title] is what the user gets, [info] explains it, [does] says what the agent will do. */
internal class AgentTask(val title: String, val info: String, val does: String, val prompt: String)

internal val TAILSCALE_TASKS = listOf(
    AgentTask(
        "Test the Connection",
        "Checks that this phone and another device of yours reach each other over Tailscale, and finds what blocks them.",
        "The agent asks which device to test, tries to reach it and tells you what to fix if that fails. You read the request and send it.",
        "Help me test the Tailscale connection between this phone and another device of mine.\n" +
            "First ask me which device it is (its Tailscale name or 100.x.y.z address) and what I want to reach on it. Wait for my answer.\n" +
            "Tailscale here runs in userspace mode: use `tailscale --socket=/root/.local/share/tailscale/tailscaled.sock` with `status` and `ping`, " +
            "and go through the SOCKS5 proxy at 127.0.0.1:1055 for a TCP connection.\n" +
            "If it fails, check one cause at a time and tell me in plain words what to do. Ask before you change anything. " +
            "Never print a private key, an auth key or a password.",
    ),
    AgentTask(
        "Set Up SSH With Your PC",
        "SSH lets one computer run commands on another. After this, your PC can open a terminal on the phone and the phone one on your PC, with keys instead of passwords.",
        "The agent asks about your PC, sets up SSH on this phone and takes you through the steps on the PC. You read the request and send it.",
        "Set up SSH key login in both directions between this Linux system on my phone and my PC.\n" +
            "First ask me for the PC's address, user name and operating system. Wait for my answer.\n" +
            "Then: 1. Install an SSH server here on port 2222 with password login off, and add it to ~/.config/mtty/services.toml so it keeps running. " +
            "2. Make an ed25519 key here if there is none, and show me the public key only. " +
            "3. Tell me each step to do on the PC, ask me for the PC's public key and add it to authorized_keys here. " +
            "4. Test both directions and give me the two ssh commands.\n" +
            "To reach the PC over Tailscale from here, use the SOCKS5 proxy at 127.0.0.1:1055. " +
            "Never print a private key or a password, and never ask me to send one.",
    ),
)

/** What a tap on [action] does, before it does it. */
@Composable
internal fun AskDialog(title: String, text: String, action: String, onGo: () -> Unit, onClose: () -> Unit) = UiAlert(
    onClose, { Text(title) }, { Text(text) }, { UiAlertButton(action, main = true) { onClose(); onGo() } },
    { UiAlertButton("Cancel", onClick = onClose) }, wide = true,
)

/** One row for each of [tasks]. A tap says what the agent will do; its button opens a new chat with the request in the message box, not sent. */
@Composable
internal fun AskAgentRows(tasks: List<AgentTask>) {
    var open by remember { mutableStateOf<AgentTask?>(null) }
    UiGroup(header = "Ask Agent") {
        tasks.forEach { t -> row { UiRow(t.title, icon = Icons.Rounded.AutoAwesome, chevron = true, copy = false, info = t.info) { open = t } } }
    }
    open?.let { t ->
        AskDialog(t.title, t.does, "Start in New Chat", { Shared.waiting.value = Shared(t.prompt, emptyList()) }) { open = null }
    }
}
