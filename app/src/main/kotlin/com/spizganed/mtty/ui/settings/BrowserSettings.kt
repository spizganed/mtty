package com.spizganed.mtty.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import com.spizganed.mtty.App
import com.spizganed.mtty.daemon.Mttyd
import com.spizganed.mtty.daemon.WebPc
import com.spizganed.mtty.daemon.WebState
import com.spizganed.mtty.ui.kit.*
import kotlinx.coroutines.delay

/** Settings, mtty on your PC: the switch, the address, the pairing code and the paired PCs. */
@Composable
internal fun BrowserSettings(mttyd: Mttyd) {
    val state by mttyd.web.state.collectAsState()
    LaunchedEffect(Unit) { mttyd.web.ask() }
    val s = state ?: return
    UiGroup(footer = "Your chats and the terminal in the browser of your PC, with nothing to install. A paired PC can do what you can do in mtty, so pair only your own.") {
        row { UiToggleRow("mtty on your PC", checked = s.on, icon = UiIcons.Desktop) { mttyd.web.turn(it) } }
    }
    s.error?.let { UiNote("The page cannot start: $it", error = true) }
    UiReveal(s.on) {
        Column {
            Addresses(s.port)
            PairCode(s, onNew = mttyd.web::newCode)
            if (s.pcs.isNotEmpty()) PairedPcs(s.pcs, mttyd.web::remove)
        }
    }
}

@Composable
private fun Addresses(port: Int) {
    val app = LocalContext.current.applicationContext as App
    val net by app.network.online.collectAsState()
    val home = remember(net) { homeAddress() }
    val tail by produceState<String?>(null, net) { value = app.userland.tailscaleStatus()?.takeIf { it.state == "Running" }?.let { it.name ?: it.ip } }
    UiGroup(
        header = "Open this on your PC",
        footer = if (home != null) "Tailscale is encrypted and works from anywhere. The Wi-Fi address is not encrypted: others on the same Wi-Fi could read along. Use it only at home." else null,
    ) {
        tail?.let { a -> row { UiRow("http://$a:$port", "Tailscale", icon = UiIcons.Tunnel) } }
        home?.let { a -> row { UiRow("http://$a:$port", "Same Wi-Fi, or the hotspot of the phone", icon = UiIcons.Desktop) } }
        if (tail == null && home == null) row { UiRow("No Wi-Fi and no Tailscale", "Connect one of them, then the address shows here.", icon = UiIcons.Warning, copy = false) }
    }
}

@Composable
private fun PairCode(s: WebState, onNew: () -> Unit) {
    var left by remember(s.code, s.codeEnds) { mutableStateOf(secondsTo(s.codeEnds)) }
    LaunchedEffect(s.code, s.codeEnds) { while (s.code != null && left > 0) { delay(1000); left = secondsTo(s.codeEnds) } }
    val code = s.code?.takeIf { left > 0 }
    UiGroup(header = "Pair a PC", footer = if (code != null) "Type it on the PC. It works once, for $left more seconds." else "The PC asks for a code the first time.") {
        if (code != null) row {
            Text(
                "${code.take(3)} ${code.drop(3)}", Modifier.fillMaxWidth().padding(UiTokens.margin).semantics { contentDescription = code.toList().joinToString(" ") },
                style = UiTokens.title2.copy(fontFamily = FontFamily.Monospace), color = uiPaletteOf().accentText,
            )
        }
        row { UiActionRow(if (code != null) "New code" else "Show a code", icon = if (code != null) Icons.Rounded.Refresh else Icons.Rounded.Add, onClick = onNew) }
    }
}

@Composable
private fun PairedPcs(pcs: List<WebPc>, onRemove: (String) -> Unit) {
    UiGroup(header = "Paired PCs", footer = "Remove ends the connection at once. The PC needs a new code after that.") {
        pcs.forEach { pc ->
            row {
                UiInfoRow(
                    pc.name, if (pc.open) null else "Used ${ago(pc.seen)}", icon = UiIcons.Desktop, status = if (pc.open) "Connected" else null, tone = PillTone.Good,
                    actions = listOf(RowAction("Remove", Icons.Rounded.DeleteOutline, destructive = true) { onRemove(pc.id) }),
                )
            }
        }
    }
}

private fun secondsTo(ms: Long) = ((ms - System.currentTimeMillis()) / 1000).toInt().coerceAtLeast(0)

/** The links that a PC can be on with the phone: Wi-Fi, the hotspot, a cable, USB. Mobile data (rmnet, ccmni) and a VPN (tun) are not. */
private val HOME_LINKS = listOf("wlan", "ap", "swlan", "softap", "eth", "rndis", "usb")

/** The IPv4 address of the phone on such a link, or null. */
private fun homeAddress(): String? = runCatching {
    java.net.NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { n -> n.isUp && HOME_LINKS.any(n.name::startsWith) }
        .flatMap { it.inetAddresses.asSequence() }
        .firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }?.hostAddress
}.getOrNull()
