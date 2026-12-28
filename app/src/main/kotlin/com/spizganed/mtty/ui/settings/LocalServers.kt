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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Stop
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
/** Ports that are no server of the user, so a chat that names them starts no checks: ADB, SSH, the proxy of Tailscale, and mtty itself. */
private val IGNORED_CHAT_PORTS = setOf(2222, 5037, 5555, 8022, 1055, 7777, 8767, 8768, 17777, 18767, 18768)

/** Ports (with the first full URL seen for each) that [texts] name, as localhost or 127.0.0.1. */
internal fun localUrlsIn(texts: Sequence<String>): Map<Int, String> {
    val out = linkedMapOf<Int, String>()
    for (t in texts) {
        if ("localhost" !in t && "127.0.0.1" !in t) continue
        for (m in LOCAL_URL.findAll(t)) {
            val port = m.groupValues[1].toIntOrNull()?.takeIf { it in 1024..65535 && it !in IGNORED_CHAT_PORTS } ?: continue
            out.putIfAbsent(port, "http://127.0.0.1:$port${m.groupValues[2]}")
        }
        for (m in LOCAL_BARE.findAll(t)) {
            val port = m.groupValues[1].toIntOrNull()?.takeIf { it in 1024..65535 && it !in IGNORED_CHAT_PORTS } ?: continue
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

/** Android 10 and later let no app read the port table. Asked once: each try is a denial in the log of the phone. */
@Volatile private var portTable = true

/** Reads listening TCP ports from /proc/net/tcp and /proc/net/tcp6 with 0 sockets created. Null if unreadable. */
private suspend fun listeningPorts(): Set<Int>? = if (!portTable) null else withContext(Dispatchers.IO) {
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
    }.getOrNull().also { if (it == null) portTable = false }
}

private const val CHECK_MS = 10_000L

private suspend fun reachable(port: Int): Boolean = withContext(Dispatchers.IO) {
    runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 300); true } }.getOrDefault(false)
}

/**
 * The local servers of this chat: the ports its messages and tool output name, joined with the services of services.toml
 * that have a port. A port from the chat alone shows only while it answers; a registered service stays in the list when
 * stopped, so the dialog can start it. The probe runs again when the ports change and every [CHECK_MS] while this composes.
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
    PollWhileResumed(ports, everyMs = CHECK_MS) {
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

/** Every local server of the chat, running first: a card each with round buttons, as on the Servers page. */
@Composable
fun LocalServersDialog(visible: Boolean, servers: List<LocalServerEntry>, onKeep: (LocalServerEntry) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val services = (context.applicationContext as App).services
    val entries by services.list.collectAsState()
    val states by services.states.collectAsState()
    val stoppable = servers.filter { it.running && it.serviceId != null }
    var keeping by remember { mutableStateOf<LocalServerEntry?>(null) }
    var editing by remember { mutableStateOf<SvcEntry?>(null) }
    LaunchedEffect(servers.isEmpty()) { if (servers.isEmpty()) onClose() }
    UiDialog(visible, onClose, at = DialogAt.Bar) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin).padding(bottom = UiTokens.margin), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                servers.sortedByDescending { it.running }.forEach { s ->
                    // The key keeps a card with its server when the order changes.
                    key(s.port) {
                        val id = s.serviceId
                        val entry = entries.firstOrNull { it.id == id }
                        // The port answers: it runs. A service that runs with a silent port still starts.
                        val state = if (s.running) SvcState.Running else when (val x = states[id] ?: SvcState.Stopped) { SvcState.Running -> SvcState.Starting; else -> x }
                        val on = state == SvcState.Running || state == SvcState.Starting
                        Column(Modifier.fillMaxWidth().glass(Corners.row)) {
                            ServerRow(s.label, entry?.let(::svcKind) ?: SvcKind.Web, state, "Port ${s.port}", null)
                            androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(bottom = UiTokens.gap), horizontalArrangement = Arrangement.SpaceEvenly) {
                                if (on) CircleButton(Icons.Rounded.OpenInBrowser, "Open ${s.label} in the browser", ButtonKind.Main) { openLink(context, s.url) }
                                if (id != null) {
                                    if (on) CircleButton(Icons.Rounded.Stop, "Stop ${s.label}", ButtonKind.Danger) { services.stop(id) }
                                    else CircleButton(Icons.Rounded.PlayArrow, "Start ${s.label}", ButtonKind.Go) { services.start(id) }
                                    if (on) CircleButton(Icons.Rounded.RestartAlt, "Restart ${s.label}") { services.restart(id) }
                                }
                                CircleButton(Icons.Rounded.ContentCopy, "Copy the address of ${s.label}") {
                                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("address", s.url))
                                }
                                if (id == null) CircleButton(Icons.Rounded.PushPin, "Keep ${s.label} running") { keeping = s }
                                if (entry != null) CircleButton(Icons.Rounded.Edit, "Edit ${s.label}") { editing = entry }
                            }
                        }
                    }
                }
                if (stoppable.size >= 2) UiButton("Stop All", Modifier.fillMaxWidth(), destructive = true) { stoppable.forEach { services.stop(it.serviceId!!) } }
            }
    }
    editing?.let { s ->
        FadeDialog({ editing = null }, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false), page = true) { close ->
            ServiceEditScreen(
                s, isNew = false, taken = emptySet(), usedPorts = entries.filter { it.id != s.id }.mapNotNull { e -> e.port?.let { it to e.label } }.toMap(),
                running = states[s.id] == SvcState.Running || states[s.id] == SvcState.Starting, onSave = { if (services.save(it)) close() }, onBack = close,
            )
        }
    }
    keeping?.let { s ->
        AskDialog(
            "Keep It Running", "The agent of this chat makes port ${s.port} a server of mtty, so you can start and stop it here.",
            "Send to Chat", { onKeep(s); onClose() },
        ) { keeping = null }
    }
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
    FlowRow(Modifier.padding(start = UiTokens.margin), horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        if (on && s.port != null) UiButton("Open", icon = Icons.Rounded.OpenInBrowser, small = true) { openLink(context, "http://127.0.0.1:${s.port}/") }
        if (states[id] == SvcState.Failed) UiFailedButton("${s.label} Log", rememberServiceLog(services, id))
        if (on) UiButton("Stop", icon = Icons.Rounded.Stop, small = true) { services.stop(id) }
        else UiButton("Start", icon = Icons.Rounded.PlayArrow, small = true, enabled = s.error == null) { services.start(id) }
    }
}
