package com.spizganed.meowtty

import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * One guide: what the thing is, why you use it, notes, then the steps you do by hand and an optional prompt that
 * lets an agent do the rest.
 */
private class Guide(
    val title: String,
    val what: String,
    val why: String,
    val notes: List<String> = emptyList(),
    val steps: List<String> = emptyList(),
    val prompt: String? = null,
)

private val GUIDES = listOf(
    Guide(
        "Always-on ADB",
        "ADB (Android Debug Bridge) lets a program control this phone: install apps, read logs, take screenshots and tap. " +
            "MeowTTY and its agents connect to this phone from the Linux system in the app.",
        "Agents can build an app, install it and test it on this phone with no PC and no cable.",
        listOf(
            "Wireless debugging gives ADB a random port that works only on Wi-Fi. Android turns it off when Wi-Fi goes off or changes.",
            "The command adb tcpip 5555 opens a fixed port on the phone itself (localhost:5555). It needs no Wi-Fi: it works on mobile data and with no network at all. Wi-Fi changes do not stop it.",
            "Only a restart of the phone stops it: a manual restart, or an automatic update at night. After a restart, do the steps again.",
        ),
        listOf(
            "Open Settings, About phone, and tap Build number 7 times.",
            "Join a Wi-Fi network. You need it only for this setup.",
            "Open Settings, System, Developer options. Turn on Wireless debugging, then tap Pair device with pairing code. Keep that screen open.",
            "Copy the prompt into a session. The agent pairs, connects and opens the fixed port.",
        ),
        "Set up always-on ADB for the phone that runs this app. Install the Android platform tools in this Linux system if they are missing. " +
            "I have Developer options, Wireless debugging, Pair device with pairing code open. Ask me for the pairing address, port and code, then run adb pair. " +
            "Then ask me for the address and port on the main Wireless debugging screen (it differs from the pairing port) and run adb connect. " +
            "Then run adb tcpip 5555, run adb connect localhost:5555 and check adb devices. Never guess an address or a code. " +
            "At the end, tell me in two lines that it works on any network and that only a restart of the phone stops it.",
    ),
    Guide(
        "Tailscale",
        "A private network between your devices (a tailnet). Each device gets a fixed address that starts with 100. " +
            "The link is encrypted and works from any network, with no port forwarding.",
        "Reach the Linux system of this app from your other machines, and reach them from here: Syncthing, ADB, web servers, " +
            "services, SSH, and SSH through one machine into the next.",
        listOf(
            "Servers, Tailscale runs tailscaled inside the Linux system of the app. It is sandboxed: only the programs in the Linux system use the tailnet.",
            "For Tailscale on the whole phone and in your other apps, install the Tailscale app from the Play Store.",
            "A home lab or a server on the tailnet gives more: Pi-hole or your own DNS (blocks ads on every device), sync to a NAS with RAID, and more.",
        ),
        listOf(
            "Open Settings, Servers, then Add, then Tailscale. Install it and sign in.",
            "Install Tailscale on your PC and sign in with the same account.",
            "Check that both devices show an address that starts with 100.",
        ),
        "Check that Tailscale works between this Linux system and my other device. Ask me for the Tailscale address (100.x.x.x) of the other device, " +
            "then test the link with ping and with a TCP connection to port 22. If it fails, list the likely causes one by one: " +
            "Tailscale off on a device, a different account, a firewall on the PC, or battery limits on the phone.",
    ),
    Guide(
        "Syncthing",
        "Syncs folders between your devices directly, with no cloud between them. Settings, Servers (Add, Syncthing) installs it in the Linux system.",
        "The same projects on the phone and on the PC, with no git push for each small change. Your agent memory and sessions on every device.",
        listOf("Syncthing finds your devices on the same Wi-Fi. With Tailscale it finds them from any network."),
        listOf(
            "Open Settings, Servers, then Add, then Syncthing. Install it.",
            "Install Syncthing on your PC. Add the device ID of each side on the other side.",
            "Share a folder. Accept it on the other side. See the example setups below.",
        ),
    ),
    Guide(
        "SSH in both ways",
        "A terminal on another machine. SSH connects with a key, so no password crosses the network.",
        "Open a terminal on the PC from this phone, and open this Linux system from the PC.",
        listOf("The SSH server of the Linux system uses port 2222: an app cannot use port 22."),
        listOf(
            "Set up Tailscale first (see above).",
            "Copy the prompt into a session and let the agent do the setup with you.",
        ),
        "Set up SSH key login in both directions between this Linux system and my PC. On this side, install an SSH server " +
            "and run it on port 2222 with password login off. Make an ed25519 key here and show me its public key so I can add it to the PC. " +
            "Ask me for the PC address and user, then add the PC public key to the authorized keys here. Test both directions and write the " +
            "ssh commands I should use. Never print a private key.",
    ),
)

/** An example setup: a title and what to do. */
private val EXAMPLES = listOf(
    "Claude sessions on every device" to
        "Sync ~/.claude/projects (the sessions) and the memory files between the PC and the phone with Syncthing. Resume a session on any synced device. " +
        "Claude Code keeps the sessions of each project in a folder named after the project path: use the same path on both machines.",
    "One projects folder" to
        "Sync ~/projects with your projects folder on the PC. Work on the PC, then go on with the same files on the phone. " +
        "Add build folders (node_modules, build, .gradle) to the ignore list of the folder: each machine builds its own.",
    "Your own setup" to
        "Any folder with any device: a NAS, a server, a second phone. Mix Syncthing, Tailscale, SSH and ADB as you need.",
)

/** The guides: what each tool is and why, the steps, and a copy button for the prompt that an agent can follow. */
@Composable
fun GuidesScreen(onBack: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val ink = MaterialTheme.colorScheme.onSurface
    ScreenFrame("Guides", onBack, icon = androidx.compose.material.icons.Icons.Rounded.MenuBook) {
        Column(Modifier.padding(horizontal = Space.lg).scrollFaded().padding(bottom = Space.xxl)) {
            GUIDES.forEach { g ->
                SettingsCard(Modifier.padding(vertical = Space.xs)) {
                    Text(g.title, color = ink, fontWeight = FontWeight.SemiBold, fontSize = TextSize.heading)
                    Spacer(Modifier.height(Space.xs))
                    Text(g.what, color = ink, fontSize = TextSize.body)
                    Spacer(Modifier.height(Space.sm))
                    Text("Why: ${g.why}", color = muted, fontSize = TextSize.small)
                    g.notes.forEach { Text(it, Modifier.padding(top = Space.sm), color = muted, fontSize = TextSize.small) }
                    if (g.steps.isNotEmpty()) {
                        Text("Steps", Modifier.padding(top = Space.md, bottom = Space.xs), color = MaterialTheme.colorScheme.primary, fontSize = TextSize.small, fontWeight = FontWeight.SemiBold)
                        g.steps.forEachIndexed { i, step -> Text("${i + 1}. $step", Modifier.padding(vertical = Space.xxs), color = ink, fontSize = TextSize.body) }
                    }
                    g.prompt?.let { Spacer(Modifier.height(Space.sm)); CopyText("Copy prompt", it, wide = true) }
                }
            }
            SectionTitle("Example setups")
            EXAMPLES.forEach { (title, text) ->
                SettingsCard(Modifier.padding(vertical = Space.xs)) {
                    Text(title, color = ink, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(Space.xs))
                    Text(text, color = muted, fontSize = TextSize.small)
                }
            }
        }
    }
}
