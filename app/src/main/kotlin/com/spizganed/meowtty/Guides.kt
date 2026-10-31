package com.spizganed.meowtty

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One setup guide: what it gives, the steps you do by hand, and a prompt that lets an agent do the rest. */
private class Guide(val title: String, val gives: String, val steps: List<String>, val prompt: String)

private val GUIDES = listOf(
    Guide(
        "ADB over Wi-Fi",
        "Agents can install apps on this phone, read its logs, take screenshots and tap. This phone connects to itself.",
        listOf(
            "Join a Wi-Fi network. Wireless debugging needs Wi-Fi and Android 11 or newer.",
            "Open Settings, About phone, and tap Build number 7 times.",
            "Open Settings, System, Developer options. Turn on Wireless debugging and allow it on this network.",
            "Tap Pair device with pairing code. Keep that screen open: it shows an address, a port and a code.",
            "Paste the prompt below into a session and follow the agent.",
        ),
        "Set up ADB over Wi-Fi for the phone that runs this app. Install the Android platform tools in this Linux system. " +
            "I will open Developer options, Wireless debugging, Pair device with pairing code. Ask me for the pairing address, port and code, " +
            "then run adb pair. Then ask me for the address and port on the main Wireless debugging screen (it differs from the pairing port) " +
            "and run adb connect. Check the result with adb devices. Never guess an address or a code.",
    ),
    Guide(
        "Keep ADB on",
        "The Wi-Fi port changes each time. A fixed port lets agents reconnect without you.",
        listOf(
            "Finish the guide above first: adb devices must list this phone.",
            "Paste the prompt below. The agent runs adb tcpip 5555, which gives ADB a fixed port until the phone restarts.",
            "After a restart, turn Wireless debugging on again and run the prompt again. Android turns it off at a restart.",
        ),
        "ADB over Wi-Fi works already. Make it easier to reconnect: run adb tcpip 5555 through the working connection, then run " +
            "adb connect localhost:5555 and check adb devices. Explain in two lines what stays after a restart and what I must do again. " +
            "Then add a short note to the file ~/.config/meowtty/pi-agent/AGENTS.md that says: ADB is at localhost:5555 and the phone is the device.",
    ),
    Guide(
        "Tailscale",
        "Your phone and your PC reach each other from any network, with no port forwarding.",
        listOf(
            "Install the Tailscale app on the phone and sign in.",
            "Install Tailscale on the PC and sign in to the same account.",
            "Check that both devices show an address that starts with 100.",
            "Paste the prompt below if you want an agent to check the link.",
        ),
        "Check that Tailscale works between this phone and my other device. Ask me for the Tailscale address (100.x.x.x) of the other device, " +
            "then test the link with ping and with a TCP connection to port 22. If it fails, list the likely causes one by one: " +
            "Tailscale off on a device, a different account, a firewall on the PC, or battery limits on the phone.",
    ),
    Guide(
        "SSH in both ways",
        "You open a terminal on the PC from this phone, and the PC opens one here.",
        listOf(
            "Set up Tailscale first (see the guide above).",
            "On the phone, an SSH server runs in this Linux system on port 2222 (an app cannot use port 22).",
            "On each side, make a key and copy the public key to the other side.",
            "Paste the prompt below and let the agent do the setup with you.",
        ),
        "Set up SSH key login in both directions between this phone and my PC. On the phone side, install openssh-server in this Linux system " +
            "and run it on port 2222 with password login off. Make an ed25519 key here and show me its public key so I can add it to the PC. " +
            "Ask me for the PC address and user, then add the PC public key to the authorized keys here. Test both directions and write the " +
            "ssh commands I should use. Never print a private key.",
    ),
)

/** The guides: short setup steps and a copy button for the prompt that an agent can follow. */
@Composable
fun GuidesScreen(onBack: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    ScreenFrame("Guides", onBack) {
        Column(Modifier.padding(horizontal = 16.dp).scrollFaded().padding(bottom = 32.dp)) {
            GUIDES.forEach { g ->
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surface).padding(16.dp),
                ) {
                    Text(g.title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.heading)
                    Spacer(Modifier.height(4.dp))
                    Text(g.gives, color = muted, fontSize = TextSize.small)
                    Spacer(Modifier.height(12.dp))
                    g.steps.forEachIndexed { i, step ->
                        Text("${i + 1}. $step", Modifier.padding(vertical = 2.dp), color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.body)
                    }
                    Spacer(Modifier.height(4.dp))
                    CopyText("Copy prompt", g.prompt, wide = true)
                }
            }
        }
    }
}
