package com.spizganed.mtty.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.QrCodeScanner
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
import androidx.compose.ui.window.DialogProperties
import com.spizganed.mtty.App
import com.spizganed.mtty.daemon.Event
import com.spizganed.mtty.daemon.Mttyd
import com.spizganed.mtty.daemon.WebPc
import com.spizganed.mtty.daemon.WebState
import com.spizganed.mtty.platform.LocalName
import com.spizganed.mtty.platform.rememberPermissionAsk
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
    val tail by produceState<String?>(null, net) { value = app.userland.tailscaleStatus()?.takeIf { it.state == "Running" }?.let { it.name ?: it.ip } }
    val far = s.tailUrl ?: tail?.let { "https://$it:${s.port}" }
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
            PairCode(s, mttyd)
            if (s.pcs.isNotEmpty()) Devices(s.pcs, mttyd.web::remove)
        }
    }
}

/** Where a browser finds mtty: through Tailscale first (with no port when mttyd could set it up), then in the home network. */
@Composable
private fun Addresses(s: WebState, far: String?, home: String?) {
    UiGroup(header = "Address") {
        val short = shortAddress(s.tailUrl)
        if (short != null) row { Address(short, "Tailscale, or ${s.tailUrl}", "Type in your browser") }
        else far?.let { row { Address(it, "Tailscale") } }
        home?.let { row { Address("https://${LocalName.NAME}.local:${s.port}", "At home, or $it:${s.port}") } }
        if (far == null && home == null) row { UiRow("No network", "Connect Wi-Fi or Tailscale.", icon = UiIcons.Warning, copy = false) }
    }
}

/** What to type for the address with no port: "mtty/". With the slash a browser opens it, without it the word goes to a search. */
internal fun shortAddress(tailUrl: String?): String? = tailUrl?.substringAfter("://")?.substringBefore('.')?.ifEmpty { null }?.let { "$it/" }

@Composable
private fun Address(url: String, where: String, title: String? = null) = Column(Modifier.fillMaxWidth().padding(UiTokens.margin)) {
    val p = uiPaletteOf()
    title?.let { Text(it, style = UiTokens.footnote, color = p.secondary) }
    SelectionContainer { Text(url, style = UiTokens.title2, color = p.accentText) }
    Text(where, style = UiTokens.footnote, color = p.secondary)
}

@Composable
private fun PairCode(s: WebState, mttyd: Mttyd) {
    var left by remember(s.code, s.codeEnds) { mutableStateOf(secondsTo(s.codeEnds)) }
    LaunchedEffect(s.code, s.codeEnds) { while (s.code != null && left > 0) { delay(1000); left = secondsTo(s.codeEnds) } }
    val code = s.code?.takeIf { left > 0 }
    var scanning by remember { mutableStateOf(false) }
    val camera = rememberPermissionAsk(android.Manifest.permission.CAMERA) { scanning = it }
    UiGroup(header = "Pair a Device", footer = if (code != null) "Expires in ${left}s." else null) {
        row { UiActionRow("Scan QR Code", icon = Icons.Rounded.QrCodeScanner, info = "Open the address on your PC. It shows a QR code: point the camera at it.", onClick = camera) }
        if (code != null) row {
            Text(
                "${code.take(3)} ${code.drop(3)}",
                Modifier.fillMaxWidth().padding(UiTokens.margin).semantics { contentDescription = code.toList().joinToString(" ") },
                style = UiTokens.title2.copy(fontFamily = FontFamily.Monospace), color = uiPaletteOf().accentText,
            )
        }
        row { UiActionRow(if (code != null) "New Code" else "Show Code", icon = if (code != null) Icons.Rounded.Refresh else Icons.Rounded.Visibility, onClick = mttyd.web::newCode) }
    }
    if (scanning) ScanPage(mttyd) { scanning = false }
}

/** The camera, then who asks: a scan alone lets nobody in, since the code can be that of someone else. */
@Composable
private fun ScanPage(mttyd: Mttyd, onClose: () -> Unit) {
    var note by remember { mutableStateOf<String?>(null) }
    var asked by remember { mutableStateOf<String?>(null) }
    val scan by mttyd.web.scanned.collectAsState()
    val who = scan?.takeIf { it.ask == asked }
    LaunchedEffect(Unit) { mttyd.events.collect { if (it is Event.Failed && asked != null) { note = it.error; asked = null } } }
    LaunchedEffect(who?.yes) { if (who?.yes == true) onClose() }
    FadeDialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false), page = true) { close ->
        UiPage("Scan QR Code", onBack = close) {
            QrScanner { text ->
                val ask = pairAsk(text)
                if (ask == null) note = "This is not a code of mtty Remote." else { note = null; asked = ask; mttyd.web.scan(ask) }
            }
            note?.let { UiNote(it, error = true) }
        }
        if (who != null && !who.yes) UiAlert(
            { asked = null }, { Text("Pair ${who.name}?") }, { Text("${who.from} gets your chats and terminals.") },
            { UiAlertButton("Pair", main = true) { mttyd.web.let(who.ask) } }, { UiAlertButton("Cancel") { asked = null; close() } },
        )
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
