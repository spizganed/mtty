package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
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
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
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

/**
 * Runs [tick] now and every [everyMs] while the app is in front, and starts again when a key changes. A loop in a plain
 * LaunchedEffect goes on in the background.
 */
@Composable
internal fun PollWhileResumed(vararg keys: Any?, everyMs: Long, tick: suspend () -> Unit) {
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val run by rememberUpdatedState(tick)
    LaunchedEffect(owner, *keys) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { run(); delay(everyMs) }
        }
    }
}

private val PROC_WS = Regex("\\s+")

/** Reads listening TCP ports from /proc/net/tcp and /proc/net/tcp6 with 0 sockets created. Null if unreadable. */
private suspend fun listeningPorts(): Set<Int>? = withContext(Dispatchers.IO) {
    runCatching {
        val out = HashSet<Int>()
        var readAny = false
        for (path in arrayOf("/proc/net/tcp", "/proc/net/tcp6")) {
            val f = java.io.File(path)
            if (!f.canRead()) continue
            readAny = true
            f.useLines { seq ->
                seq.drop(1).forEach { line ->
                    val parts = line.trim().split(PROC_WS)
                    if (parts.size > 3 && parts[3] == "0A") {
                        val colon = parts[1].indexOf(':')
                        if (colon >= 0) parts[1].substring(colon + 1).toIntOrNull(16)?.let { out += it }
                    }
                }
            }
        }
        if (readAny) out else null
    }.getOrNull()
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
    PollWhileResumed(ports, everyMs = 4000) {
        if (ports.isEmpty()) { up = emptyMap(); return@PollWhileResumed }
        val open = listeningPorts()
        up = if (open != null) {
            ports.associateWith { it in open }
        } else {
            coroutineScope { ports.map { p -> async { p to reachable(p) } }.awaitAll().toMap() }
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

/**
 * Every local server of the chat, running first: one row each. A tap opens a running server and starts a stopped one.
 * The More menu has the other actions.
 */
@Composable
fun LocalServersDialog(servers: List<LocalServerEntry>, onKeep: (LocalServerEntry) -> Unit, onClose: () -> Unit) {
    val p = uiPaletteOf()
    val context = LocalContext.current
    val services = (context.applicationContext as App).services
    val stoppable = servers.filter { it.running && it.serviceId != null }
    LaunchedEffect(servers.isEmpty()) { if (servers.isEmpty()) onClose() }
    UiAlert(
        onDismiss = onClose, title = { Text(if (servers.size == 1) "1 Local Server" else "${servers.size} Local Servers") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                servers.sortedByDescending { it.running }.forEach { s ->
                    // The key keeps an open menu with its server when the order changes.
                    key(s.port) {
                        var menu by remember { mutableStateOf(false) }
                        val id = s.serviceId
                        UiRow(
                            s.label, detail = if (s.running) "127.0.0.1:${s.port}" else "Stopped", copy = false,
                            leading = { Box(Modifier.size(10.dp).background(if (s.running) p.green else p.secondary, CircleShape)) },
                            trailing = {
                                Box {
                                    UiIconButton(Icons.Rounded.MoreVert, "More for ${s.label}", { menu = true })
                                    UiDropdownMenu(menu, { menu = false }) {
                                        UiMenuItem("Copy Address", Icons.Rounded.ContentCopy) {
                                            menu = false
                                            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("url", s.url))
                                        }
                                        // A server that the agent started by hand ends with its command: the agent makes a service of it.
                                        if (id == null) UiMenuItem("Keep It Running", Icons.Rounded.PushPin) { menu = false; onKeep(s); onClose() }
                                        else if (s.running) {
                                            UiMenuItem("Restart", Icons.Rounded.Refresh) { menu = false; services.restart(id) }
                                            UiMenuItem("Stop", Icons.Rounded.Stop, destructive = true) { menu = false; services.stop(id) }
                                        } else UiMenuItem("Start", Icons.Rounded.PlayArrow) { menu = false; services.start(id) }
                                    }
                                }
                            },
                        ) { if (s.running) openLink(context, s.url) else if (id != null) services.start(id) }
                    }
                }
            }
        },
        confirm = { UiAlertButton("Close") { onClose() } },
        dismiss = if (stoppable.size >= 2) {
            { UiAlertButton("Stop All", destructive = true) { stoppable.forEach { services.stop(it.serviceId!!) } } }
        } else null,
    )
}

/** The message that asks the agent of the chat to make a service of the server on [port]. */
internal fun keepRequest(port: Int) = "Keep the server on port $port running: add it to ~/.config/mtty/services.toml as a service with port, autostart and restart, " +
    "stop the copy that you started, start the service with mtty-svc and check that the port answers."

/** The buttons under the newest step of the service [id] in a chat: what it can do now, not what it could at the time of the step. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ServiceStepActions(id: String) {
    val context = LocalContext.current
    val services = (context.applicationContext as App).services
    val s = services.list.collectAsState().value.firstOrNull { it.id == id } ?: return
    val states by services.states.collectAsState()
    val on = states[id] == SvcState.Running || states[id] == SvcState.Starting
    var log by remember { mutableStateOf<List<String>?>(null) }
    var logOpen by remember { mutableStateOf(false) }
    LaunchedEffect(logOpen) { log = if (logOpen) services.readLog(id, 60) else null }
    FlowRow(Modifier.padding(start = UiTokens.margin), horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        if (on && s.port != null) UiButton("Open", icon = Icons.Rounded.OpenInBrowser, small = true) { openLink(context, "http://127.0.0.1:${s.port}/") }
        UiButton("Log", icon = Icons.AutoMirrored.Rounded.Article, small = true) { logOpen = true }
        if (on) UiButton("Stop", icon = Icons.Rounded.Stop, small = true) { services.stop(id) }
        else UiButton("Start", icon = Icons.Rounded.PlayArrow, small = true, enabled = s.error == null) { services.start(id) }
    }
    if (logOpen) UiAlert(
        onDismiss = { logOpen = false }, title = { Text("Log of ${s.label}") },
        text = {
            Text(
                log?.joinToString("\n")?.ifBlank { "No lines yet." }.orEmpty(), Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                style = UiTokens.footnote.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace), color = uiPaletteOf().label,
            )
        },
        confirm = { UiAlertButton("Close") { logOpen = false } },
        dismiss = null,
    )
}
