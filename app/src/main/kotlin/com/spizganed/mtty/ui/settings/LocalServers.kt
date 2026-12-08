package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

/**
 * A server on this phone that the chat or a service points at. [serviceId] is set for a service of services.toml (it can
 * start and stop). [running]: the port answers a TCP connect now. [fromChat]: the chat names this port.
 */
data class LocalServerEntry(
    val port: Int, val url: String, val label: String, val serviceId: String?, val running: Boolean, val fromChat: Boolean,
)

private val LOCAL_URL = Regex("""https?://(?:localhost|127\.0\.0\.1):(\d+)(/[^\s)\]>"]*)?""")
private val LOCAL_BARE = Regex("""(?<![\w.:/@-])(?:localhost|127\.0\.0\.1):(\d+)(?![\w])""")

/** Ports (with the first full URL seen for each) that [texts] name, as localhost or 127.0.0.1. */
internal fun localUrlsIn(texts: Sequence<String>): Map<Int, String> {
    val out = linkedMapOf<Int, String>()
    for (t in texts) {
        if ("localhost" !in t && "127.0.0.1" !in t) continue
        for (m in LOCAL_URL.findAll(t)) {
            val port = m.groupValues[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: continue
            out.putIfAbsent(port, "http://127.0.0.1:$port${m.groupValues[2]}")
        }
        for (m in LOCAL_BARE.findAll(t)) {
            val port = m.groupValues[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: continue
            out.putIfAbsent(port, "http://127.0.0.1:$port")
        }
    }
    return out
}

private fun chatTexts(items: List<ChatItem>): Sequence<String> = items.asSequence().flatMap { i ->
    when (i) {
        is ChatItem.User -> sequenceOf(i.text)
        is ChatItem.Reply -> sequenceOf(i.text)
        is ChatItem.Notice -> sequenceOf(i.text)
        is ChatItem.Tool -> i.input.values.asSequence() + sequenceOf(i.result.orEmpty())
        else -> emptySequence()
    }
}

private suspend fun reachable(port: Int): Boolean = withContext(Dispatchers.IO) {
    runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 300); true } }.getOrDefault(false)
}

/**
 * The local servers of this chat: the ports its messages and tool output name, joined with the services of services.toml
 * that have a port. A port from the chat alone shows only while it answers; a registered service stays in the list when
 * stopped, so the dialog can start it. The probe runs again when the ports change and every 4 s while this composes.
 */
@Composable
fun rememberLocalServers(items: List<ChatItem>): List<LocalServerEntry> {
    val services = (LocalContext.current.applicationContext as App).services
    val list by services.list.collectAsState()
    // A streamed item is a new object each token; the finished items keep their scan.
    val scans = remember { java.util.IdentityHashMap<ChatItem, Map<Int, String>>() }
    val chat = remember(items) {
        if (scans.size > items.size * 2 + 16) scans.clear()
        val out = linkedMapOf<Int, String>()
        for (i in items) scans.getOrPut(i) { localUrlsIn(chatTexts(listOf(i))) }.forEach { (k, v) -> out.putIfAbsent(k, v) }
        out
    }
    val registered = list.filter { (it.port ?: 0) > 0 && !it.feature && it.error == null }
    val ports = (chat.keys + registered.mapNotNull { it.port }).toSortedSet().toList()
    var up by remember { mutableStateOf<Map<Int, Boolean>>(emptyMap()) }
    LaunchedEffect(ports) {
        while (true) {
            up = coroutineScope { ports.map { p -> async { p to reachable(p) } }.awaitAll().toMap() }
            delay(4000)
        }
    }
    return ports.mapNotNull { port ->
        val svc = registered.firstOrNull { it.port == port }
        val live = up[port] == true
        if (svc == null && !live) return@mapNotNull null
        LocalServerEntry(
            port = port, url = chat[port] ?: "http://127.0.0.1:$port", label = svc?.label ?: "Port $port", serviceId = svc?.id,
            running = live,
            fromChat = port in chat,
        )
    }
}

/** The round glass button of the bar: a tap and a long press. A count badge goes on top as a Box child. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GlassServersButton(label: String, onClick: () -> Unit, onLongClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    Box(
        Modifier.pressScale().size(GlassTokens.hit).glass(CircleShape, pressed)
            .combinedClickable(src, null, role = Role.Button, onClick = onClick, onLongClick = onLongClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Rounded.Dns, null, Modifier.size(22.dp), tint = glassPaletteOf().label) }
}

/** Every local server of the chat: status dot, name, address and the actions. Same glass alert as the subagents list. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LocalServersDialog(servers: List<LocalServerEntry>, onClose: () -> Unit) {
    val p = glassPaletteOf()
    val context = LocalContext.current
    val services = (context.applicationContext as App).services
    LaunchedEffect(servers.isEmpty()) { if (servers.isEmpty()) onClose() }
    GlassAlert(
        onDismiss = onClose, title = { Text(if (servers.size == 1) "1 Local Server" else "${servers.size} Local Servers") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(GlassTokens.gap)) {
                servers.forEach { s ->
                    Column {
                        GlassRow(
                            s.label, detail = "127.0.0.1:${s.port}" + if (s.running) "" else " · Stopped", copy = false,
                            leading = { Box(Modifier.size(10.dp).background(if (s.running) p.green else p.secondary, CircleShape)) },
                        )
                        FlowRow(
                            Modifier.padding(start = GlassTokens.margin), horizontalArrangement = Arrangement.spacedBy(GlassTokens.gap),
                        ) {
                            if (s.running) GlassButton("Open", icon = Icons.Rounded.OpenInBrowser, small = true) { openLink(context, s.url) }
                            GlassButton("Copy URL", icon = Icons.Rounded.ContentCopy, small = true) {
                                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("url", s.url))
                            }
                            val id = s.serviceId
                            if (id != null) {
                                if (s.running) {
                                    GlassButton("Restart", icon = Icons.Rounded.Refresh, small = true) { services.restart(id) }
                                    GlassButton("Stop", icon = Icons.Rounded.Stop, small = true, destructive = true) { services.stop(id) }
                                } else GlassButton("Start", icon = Icons.Rounded.PlayArrow, small = true) { services.start(id) }
                            }
                        }
                    }
                }
            }
        },
        confirm = { GlassAlertButton("Close") { onClose() } }, dismiss = null,
    )
}
