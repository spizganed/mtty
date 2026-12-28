package com.spizganed.mtty.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.spizganed.mtty.App
import com.spizganed.mtty.daemon.Mttyd
import com.spizganed.mtty.daemon.WebPc
import com.spizganed.mtty.daemon.WebState
import com.spizganed.mtty.platform.LocalName
import com.spizganed.mtty.ui.kit.*
import kotlinx.coroutines.delay

/** Settings, mtty Remote: the switch, the address, the pairing code and the devices that mtty remembers. */
@Composable
internal fun BrowserSettings(mttyd: Mttyd) {
    val state by mttyd.web.state.collectAsState()
    LaunchedEffect(Unit) { mttyd.web.ask() }
    val s = state ?: return
    val app = LocalContext.current.applicationContext as App
    val net by app.network.online.collectAsState()
    val home = remember(net) { LocalName.homeNetwork()?.second?.hostAddress }
    val tail by produceState<String?>(null, net) { value = app.userland.tailscaleStatus()?.takeIf { it.state == "Running" }?.let { it.name?.substringBefore('.') ?: it.ip } }
    val far = s.tailUrl ?: tail?.let { "https://$it:${s.port}" }
    val pairUrl = far ?: home?.let { "https://${LocalName.NAME}.local:${s.port}" }
    UiGroup {
        val print = s.print?.let { " Its fingerprint starts with $it." }.orEmpty()
        row {
            UiToggleRow(
                "Use in a browser", checked = s.on, icon = UiIcons.Laptop,
                info = "A paired device can use your chats and terminals, so treat it as full access. Your browser warns once, because mtty makes its own certificate.$print",
            ) { mttyd.web.turn(it) }
        }
    }
    s.error?.let { UiNote("Cannot start: $it", error = true) }
    UiReveal(s.on) {
        Column {
            Addresses(s, far, home)
            PairCode(s, pairUrl, onNew = mttyd.web::newCode)
            if (s.pcs.isNotEmpty()) Devices(s.pcs, mttyd.web::remove)
        }
    }
}

/** Where a browser finds mtty: through Tailscale first (with no port when mttyd could set it up), then in the home network. */
@Composable
private fun Addresses(s: WebState, far: String?, home: String?) {
    UiGroup(header = "Address") {
        far?.let { row { Address(it, "Tailscale") } }
        home?.let { row { Address("https://${LocalName.NAME}.local:${s.port}", "At home, or $it:${s.port}") } }
        if (far == null && home == null) row { UiRow("No network", "Connect Wi-Fi or Tailscale.", icon = UiIcons.Warning, copy = false) }
    }
}

@Composable
private fun Address(url: String, where: String) = Column(Modifier.fillMaxWidth().padding(UiTokens.margin)) {
    val p = uiPaletteOf()
    SelectionContainer { Text(url, style = UiTokens.title2, color = p.accentText) }
    Text(where, style = UiTokens.footnote, color = p.secondary)
}

@Composable
private fun PairCode(s: WebState, pairUrl: String?, onNew: () -> Unit) {
    var left by remember(s.code, s.codeEnds) { mutableStateOf(secondsTo(s.codeEnds)) }
    LaunchedEffect(s.code, s.codeEnds) { while (s.code != null && left > 0) { delay(1000); left = secondsTo(s.codeEnds) } }
    val code = s.code?.takeIf { left > 0 }
    val qr = remember(pairUrl, code) { if (pairUrl != null && code != null) runCatching { QrCode.encode("$pairUrl#pair=$code") }.getOrNull() else null }
    UiGroup(header = "Pair a Device", footer = if (code != null) "Expires in ${left}s." else null) {
        if (code != null) row {
            Row(
                Modifier.fillMaxWidth().padding(UiTokens.margin),
                horizontalArrangement = Arrangement.spacedBy(UiTokens.margin),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${code.take(3)} ${code.drop(3)}",
                    Modifier.weight(1f).semantics { contentDescription = code.toList().joinToString(" ") },
                    style = UiTokens.title2.copy(fontFamily = FontFamily.Monospace),
                    color = uiPaletteOf().accentText,
                )
                qr?.let { QrView(it, Modifier.size(132.dp)) }
            }
        }
        row { UiActionRow(if (code != null) "New Code" else "Show Code", icon = if (code != null) Icons.Rounded.Refresh else Icons.Rounded.Add, onClick = onNew) }
    }
}

@Composable
private fun QrView(qr: QrCode, modifier: Modifier = Modifier) {
    val quiet = 4
    Canvas(
        modifier.clip(Corners.small).semantics { contentDescription = "QR code for pairing" },
    ) {
        drawRect(Color.White)
        val total = qr.size + quiet * 2
        val cell = size.width / total
        for (y in 0 until qr.size) {
            for (x in 0 until qr.size) {
                if (qr[x, y]) {
                    drawRect(
                        Color.Black,
                        topLeft = Offset((x + quiet) * cell, (y + quiet) * cell),
                        size = Size(cell, cell),
                    )
                }
            }
        }
    }
}

@Composable
private fun Devices(pcs: List<WebPc>, onRemove: (String) -> Unit) {
    var asking by remember { mutableStateOf<WebPc?>(null) }
    UiGroup(header = "Devices") {
        pcs.forEach { pc ->
            row {
                UiRow(
                    pc.name, if (pc.open) "Connected" else "Used ${ago(pc.seen)}", icon = UiIcons.Laptop, copy = false, detailColor = if (pc.open) uiPaletteOf().green else null,
                    trailing = { UiIconButton(Icons.Rounded.DeleteOutline, "Remove ${pc.name}", { asking = pc }, tint = androidx.compose.material3.MaterialTheme.colorScheme.error) },
                )
            }
        }
    }
    asking?.let { pc ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text("Remove ${pc.name}?") },
            text = { Text("It must pair again to use mtty.") },
            confirmButton = { UiAlertButton("Remove", destructive = true) { onRemove(pc.id); asking = null } },
            dismissButton = { UiAlertButton("Cancel") { asking = null } },
        )
    }
}

private fun secondsTo(ms: Long) = ((ms - System.currentTimeMillis()) / 1000).toInt().coerceAtLeast(0)
