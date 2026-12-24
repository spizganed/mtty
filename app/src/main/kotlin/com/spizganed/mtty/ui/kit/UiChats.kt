package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Visibility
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

/** The agents that "Continue with" offers, in the order of New Chat. */
private val CONTINUE_AGENTS = listOf("claude", "opencode", "pi", "pimono", "codex", "hermes", "antigravity", "cursor", "grok", "deepseek")

/**
 * The one list of chats, in the menu drawer ([SessionsDrawer]): the pinned chats, the open chats, then the chats that sleep, by
 * project. A chat that is open shows only once. [query] filters all of them by title, folder and agent; "codex: text" keeps one
 * agent; 2 or more letters also ask mttyd for chats whose messages hold the text.
 * A tap opens or wakes a chat ([close] closes the drawer first). A hold opens its menu. The + of a project starts a chat in it.
 * No row swipes: a drag across moves the drawer. [top] scrolls with the list, over the chats.
 */
@Composable
internal fun ChatList(
    mttyd: Mttyd, nav: SessionNav?, sessions: List<Session>, current: String?, query: String,
    onOpen: (Session) -> Unit, close: () -> Unit, modifier: Modifier = Modifier, top: @Composable () -> Unit,
) {
    val p = uiPaletteOf()
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as App
    val history by mttyd.history.collectAsState()
    val projects by mttyd.projects.collectAsState()
    val agents by mttyd.agentSetup.agents.collectAsState()
    val pins by app.pins.keys.collectAsState()
    LaunchedEffect(Unit) { mttyd.send("history"); mttyd.send("projects") }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var menuOf by remember { mutableStateOf<String?>(null) }
    // The open chat whose sleep button waits for the second tap.
    var armed by remember { mutableStateOf<String?>(null) }
    var held by remember { mutableStateOf<HistoryEntry?>(null) }
    var preview by remember { mutableStateOf<HistoryEntry?>(null) }
    var continueOf by remember { mutableStateOf<HistoryEntry?>(null) }
    val cq = remember(query) { chatQuery(query) }
    val q = query.trim()
    val unread = unreadSessions()
    // The name too: a chat with no title shows its name in the row.
    fun hit(s: Session) = cq.agentOk(s.window) && (cq.text.isEmpty() ||
        listOf(s.title, s.name, s.path, agentLabel(s.window)).any { it.contains(cq.text, ignoreCase = true) })
    // The project sections that show all their earlier chats, and how many search results show before "Show More".
    var expanded by remember { mutableStateOf(setOf<String>()) }
    var limit by remember(q) { mutableStateOf(HISTORY_PAGE) }
    // The chats that need you come first. A pinned one shows in Pinned.
    val live = remember(sessions, cq, unread) { activeOrder(sessions.filter(::hit), unread) }
    val (pinnedLive, shown) = remember(live, pins) { live.partition { Pins.of(it) in pins } }
    val openChats = remember(sessions) { sessions.mapNotNull { it.chat }.toSet() }
    val search = rememberHistorySearch(mttyd, history, cq, open = openChats)
    val pinnedEarlier = remember(search.matches, pins) { search.matches.filter { it.id in pins } }
    val installed = remember(agents) { CONTINUE_AGENTS.filter { a -> agents.isEmpty() || agents.firstOrNull { it.id == a }?.installed == true } }
    val wake: (HistoryEntry) -> Unit = { e -> close(); nav?.resume?.invoke(e) }
    val sleep: (Session) -> Unit = { s -> nav?.close?.invoke(s); if (s.name == current) close() }
    val row: @Composable (Session, Boolean, Modifier) -> Unit = { s, pinned, m ->
        val new = s.name in unread && s.name != current
        val shell = s.window == SHELL
        Box(m) {
            OpenChatCard(
                s, chatStatus(s, new), current = s.name == current, pinned = pinned,
                trailing = if (nav == null) null else ({
                    DrawerClose(s.title.ifBlank { s.name }, armed == s.name, shell) { if (armed == s.name) { armed = null; sleep(s) } else armed = s.name }
                }),
                onLongClick = { menuOf = s.name },
            ) { close(); if (s.name != current) onOpen(s) }
            UiDropdownMenu(menuOf == s.name, { menuOf = null }) {
                UiMenuItem(if (pinned) "Unpin" else "Pin", Icons.Rounded.PushPin) { menuOf = null; app.pins.toggle(Pins.of(s)) }
                if (new) UiMenuItem("Mark as Read", Icons.Rounded.DoneAll) { menuOf = null; app.unread.read(s.name) }
                if (nav != null) UiMenuItem("New Chat Here", Icons.Rounded.Add) { menuOf = null; close(); nav.newChat(s.path) }
                UiMenuItem("Copy Path", Icons.Rounded.ContentCopy) { menuOf = null; clipboard.setText(androidx.compose.ui.text.AnnotatedString(s.path)) }
                if (nav != null) UiMenuItem(if (shell) "Close Shell" else "Put to Sleep", if (shell) Icons.Rounded.Close else Icons.Rounded.Bedtime, destructive = shell) { menuOf = null; sleep(s) }
            }
        }
    }
    LazyColumn(
        modifier.fillMaxWidth(), contentPadding = PaddingValues(start = UiTokens.margin, end = UiTokens.margin, bottom = UiTokens.gap),
        verticalArrangement = Arrangement.spacedBy(UiTokens.cardGap),
    ) {
        if (q.isEmpty()) item(key = "top") { top() }
        if (pinnedLive.size + pinnedEarlier.size > 0) item(key = "pinned") { ChatsHeader("Pinned") }
        items(pinnedLive, key = { "pin-${it.name}" }) { row(it, true, uiItem()) }
        items(pinnedEarlier, key = { "pin-${it.harness}:${it.id}" }) { e ->
            PastChatRow(e.harness, e.title, "${historyFolder(e.cwd)} · ${groupTime(e.modified, System.currentTimeMillis())}", uiItem(), pinned = true, onLongClick = { held = e }) { wake(e) }
        }
        if (shown.isNotEmpty()) item(key = "open") { ChatsHeader("Open", shown.size) }
        items(shown, key = { "live-${it.name}" }) { row(it, false, uiItem()) }
        if (sessions.isEmpty() && history?.isEmpty() == true && q.isEmpty()) item(key = "none") { UiNote("No chats yet. Start one below.") }
        historyItems(search, history, cq.text, limit, p, onMore = { limit += HISTORY_PAGE }, onResume = wake, onHold = { held = it }, pinned = pins, openHits = live.isNotEmpty(),
            expanded = expanded, onExpand = { g -> expanded = if (g in expanded) expanded - g else expanded + g },
            onNew = { g -> projectNamed(projects, g)?.let { pr -> nav?.let { n -> { close(); n.newChat(pr.path) } } } })
    }
    // The actions of an earlier chat (a hold on its row).
    held?.let { e ->
        UiAlert(
            onDismiss = { held = null }, title = { Text(e.title.ifBlank { "Chat" }, maxLines = 2) },
            text = {
                Column {
                    UiRow("Preview", icon = Icons.Rounded.Visibility, copy = false) { held = null; preview = e }
                    UiRow("Open", icon = Icons.Rounded.PlayArrow, copy = false) { held = null; wake(e) }
                    UiRow(if (e.id in pins) "Unpin" else "Pin", icon = Icons.Rounded.PushPin, copy = false) { held = null; app.pins.toggle(e.id) }
                    if (installed.any { it != e.harness }) UiRow("Continue with another agent", icon = Icons.AutoMirrored.Rounded.ArrowForward, copy = false) { held = null; continueOf = e }
                    UiRow("Copy Path", icon = Icons.Rounded.ContentCopy, copy = false) { held = null; clipboard.setText(androidx.compose.ui.text.AnnotatedString(e.cwd)) }
                    UiRow("Hide from the List", icon = Icons.Rounded.DeleteOutline, destructive = true) { held = null; mttyd.send("history-hide", "id" to e.id) }
                }
            },
            confirm = { UiAlertButton("Cancel") { held = null } }, dismiss = null,
        )
    }
    preview?.let { e ->
        ChatPreview(mttyd, e, canContinue = installed.any { it != e.harness }, onClose = { preview = null },
            onResume = { preview = null; wake(e) }, onContinue = { preview = null; continueOf = e })
    }
    continueOf?.let { e ->
        ContinueIn(mttyd, e, installed.filter { it != e.harness }, onDone = { started -> continueOf = null; if (started) { close(); nav?.openNew?.invoke {} } })
    }
}

/**
 * An earlier chat, read only (its messages from mttyd, `history-peek`): the user's messages on the end side, the replies as
 * Markdown. The foot resumes it or moves it to another agent. Back closes it.
 */
@Composable
private fun ChatPreview(mttyd: Mttyd, e: HistoryEntry, canContinue: Boolean, onClose: () -> Unit, onResume: () -> Unit, onContinue: () -> Unit) {
    val peek by mttyd.peek.collectAsState()
    LaunchedEffect(e.id) { mttyd.peek.value = null; mttyd.send("history-peek", "harness" to e.harness, "id" to e.id) }
    val messages = peek?.takeIf { it.id == e.id }?.messages
    FadeDialog(onClose, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) { close ->
        val p = uiPaletteOf()
        UiFrame(e.title.ifBlank { "Chat" }, subtitle = "${historyFolder(e.cwd)} · ${agentLabel(e.harness)}", copy = false, onBack = close) {
            val list = androidx.compose.foundation.lazy.rememberLazyListState()
            // The newest messages are what the user wants to see first: the list opens at its end.
            LaunchedEffect(messages) { if (!messages.isNullOrEmpty()) list.scrollToItem(messages.lastIndex) }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(UiTokens.margin), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                when {
                    messages == null -> item(key = "skeleton") { UiSkeletonRows() }
                    messages.isEmpty() -> item(key = "empty") { UiNote("This chat has no messages that mtty can show.") }
                    else -> items(messages.size, key = { it }) { i ->
                        val m = messages[i]
                        if (m.user) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                            Text(
                                m.text, Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(UiTokens.groupRadius)).background(p.accent.copy(alpha = UiTokens.TINT))
                                    .padding(horizontal = UiTokens.margin, vertical = UiTokens.gap),
                                style = UiTokens.body, color = p.label,
                            )
                        }
                        else Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(UiTokens.groupRadius)).background(p.group).padding(UiTokens.margin)) { Markdown(m.text) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(UiTokens.margin), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canContinue) UiButton("Continue with…", Modifier.weight(1f), icon = Icons.AutoMirrored.Rounded.ArrowForward) { onContinue() }
                UiButton("Open", Modifier.weight(1f), icon = Icons.Rounded.PlayArrow, prominent = true) { onResume() }
            }
        }
    }
}

/**
 * The agent picker of "Continue with": a tap starts a new chat of that agent in the folder of [e], with the messages of [e] as its
 * first message ([handoffPrompt]). It asks mttyd for the messages first (`history-peek`). [onDone] gets true when a chat started.
 */
@Composable
private fun ContinueIn(mttyd: Mttyd, e: HistoryEntry, agents: List<String>, onDone: (Boolean) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val launch = remember { LaunchPrefs(context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)) }
    val peek by mttyd.peek.collectAsState()
    var picked by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(e.id) { if (mttyd.peek.value?.id != e.id) { mttyd.peek.value = null; mttyd.send("history-peek", "harness" to e.harness, "id" to e.id) } }
    val messages = peek?.takeIf { it.id == e.id }?.messages
    LaunchedEffect(picked, messages) {
        val to = picked ?: return@LaunchedEffect
        val list = messages ?: return@LaunchedEffect
        val items = list.mapIndexed { i, m -> if (m.user) ChatItem.User("p$i", m.text) else ChatItem.Reply("p$i", m.text) }
        mttyd.send("new", "cwd" to e.cwd, "harness" to to, "text" to handoffPrompt(agentLabel(e.harness), items), *(if (launch.headlessFor(to)) arrayOf("headless" to true) else emptyArray()))
        onDone(true)
    }
    UiAlert(
        onDismiss = { onDone(false) }, title = { Text("Continue with") },
        text = {
            Column {
                Text("A new chat starts in ${historyFolder(e.cwd)} with the messages of this one. This one stays.", style = UiTokens.footnote, color = uiPaletteOf().secondary)
                agents.forEach { a ->
                    UiRow(
                        harnessLabel(a), copy = false, enabled = picked == null,
                        leading = brandOfHarness(a)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, uiPaletteOf().label, 22.dp) } },
                        trailing = if (picked == a) ({ UiSpinner() }) else null,
                    ) { picked = a }
                }
            }
        },
        confirm = { UiAlertButton("Cancel") { onDone(false) } }, dismiss = null,
    )
}
