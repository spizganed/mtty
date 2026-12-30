package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The agents that "Continue with" offers, in the order of New Chat. */
private val CONTINUE_AGENTS = listOf("claude", "opencode", "pi", "pimono", "codex", "hermes", "antigravity", "cursor", "grok", "deepseek")

/**
 * The one list of chats, in the side menu ([SideMenu]), flat and with no headers: the pinned chats, the open chats, the chats outside mtty,
 * the terminals, then under "History" the closed chats, newest first. A chat that is open shows only once. [query] filters all of them by
 * title, folder and agent; "codex: text" keeps one agent; 2 or more letters also ask mttyd for chats whose messages hold the text.
 * A tap opens a chat, also a closed one ([close] closes the drawer first). A hold opens its menu.
 * No row swipes: a drag across moves the menu.
 */
@Composable
internal fun ChatList(
    mttyd: Mttyd, nav: SessionNav?, sessions: List<Session>, current: String?, query: String,
    onOpen: (Session) -> Unit, close: () -> Unit, modifier: Modifier = Modifier, list: androidx.compose.foundation.lazy.LazyListState,
) {
    val p = uiPaletteOf()
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as App
    val history by mttyd.history.collectAsState()
    val agents by mttyd.agentSetup.agents.collectAsState()
    val pins by app.pins.keys.collectAsState()
    LaunchedEffect(Unit) { mttyd.send("history") }
    var menuOf by remember { mutableStateOf<String?>(null) }
    var held by remember { mutableStateOf<HistoryEntry?>(null) }
    var continueOf by remember { mutableStateOf<HistoryEntry?>(null) }
    var deleteOf by remember { mutableStateOf<HistoryEntry?>(null) }
    // The hits of a search come from before the delete.
    var deleted by remember { mutableStateOf(emptySet<String>()) }
    val cq = remember(query) { chatQuery(query) }
    val unread = unreadSessions()
    // The name too: a chat with no title shows its name in the row.
    fun hit(s: Session) = cq.agentOk(s.window) && (cq.text.isEmpty() ||
        listOf(s.title, s.name, s.path, agentLabel(s.window)).any { it.contains(cq.text, ignoreCase = true) })
    // All earlier chats show, and how many search results show before "Show More".
    var all by remember { mutableStateOf(false) }
    var limit by remember(cq) { mutableStateOf(HISTORY_PAGE) }
    // The chats that need you come first.
    val (shells, chats) = remember(sessions, cq, unread) { activeOrder(sessions.filter(::hit), unread).partition { it.window == SHELL } }
    val (pinnedLive, live) = remember(chats, pins) { chats.partition { Pins.of(it) in pins } }
    val terminals = remember(shells, pins) { shells.sortedByDescending { Pins.of(it) in pins } }
    val openChats = remember(sessions) { sessions.mapNotNull { it.chat }.toSet() }
    val search = rememberHistorySearch(mttyd, history, cq, open = openChats)
    val inText = remember(search.inText, deleted) { search.inText.filter { it.entry.id !in deleted } }
    val pinnedEarlier = remember(search.matches, pins) { search.matches.filter { it.id in pins } }
    val (outside, earlier) = remember(search, pins) { search.byTime(pins).partition { it.external } }
    val installed = remember(agents) { CONTINUE_AGENTS.filter { a -> agents.isEmpty() || agents.firstOrNull { it.id == a }?.installed == true } }
    val row: @Composable (Session, Modifier) -> Unit = { s, m ->
        val new = s.name in unread && s.name != current
        val shell = s.window == SHELL
        val pinned = Pins.of(s) in pins
        val hold = { menuOf = s.name }
        val open = { close(); if (s.name != current) onOpen(s) }
        Box(m) {
            if (shell) TerminalPill(s, chatStatus(s, new), s.name == current, pinned, hold, open)
            else OpenChatRow(s, chatStatus(s, new), s.name == current, pinned, hold, open)
            UiDropdownMenu(menuOf == s.name, { menuOf = null }) {
                UiMenuItem(if (pinned) "Unpin" else "Pin", Icons.Rounded.PushPin) { menuOf = null; app.pins.toggle(Pins.of(s)) }
                if (new) UiMenuItem("Mark as Read", Icons.Rounded.DoneAll) { menuOf = null; app.unread.read(s.name) }
                if (nav != null) UiMenuItem("New Chat Here", UiIcons.NewChat) { menuOf = null; close(); nav.newChat(s.path) }
                if (nav != null) UiMenuItem(if (shell) "Close Shell" else "Close Chat", UiIcons.Close, destructive = true) { menuOf = null; nav.close?.invoke(s); if (s.name == current) close() }
            }
        }
    }
    // An earlier chat. A search shows why it is there: the folder, or the text of its messages ([hit]). A tap opens it, so the menu does not.
    val past: @Composable (HistoryEntry, SearchHit?, Modifier) -> Unit = { e, hit, m ->
        Box(m) {
            PastChatRow(
                e, e.id in pins, detail = hit?.snippet?.ifBlank { null } ?: historyFolder(e.cwd).takeIf { cq.text.isNotEmpty() }, note = hit?.count?.takeIf { it > 1 }?.let { "$it hits" },
                onLongClick = { held = e },
            ) { close(); nav?.resume?.invoke(e) }
            UiDropdownMenu(held == e, { held = null }) {
                UiMenuItem(if (e.id in pins) "Unpin" else "Pin", Icons.Rounded.PushPin) { held = null; app.pins.toggle(e.id) }
                if (nav != null) UiMenuItem("New Chat Here", UiIcons.NewChat) { held = null; close(); nav.newChat(e.cwd) }
                if (installed.any { it != e.harness }) UiMenuItem("Continue with…", Icons.AutoMirrored.Rounded.ArrowForward) { held = null; continueOf = e }
                if (!e.external) UiMenuItem("Delete Chat", Icons.Rounded.Delete, destructive = true) { held = null; deleteOf = e }
            }
        }
    }
    val key = { e: HistoryEntry -> "${e.harness}:${e.id}" }
    val perRow = if (largeFont()) 1 else 2
    // A lazy list holds on to its first row: a chat that comes over it (a new one, one that needs you, the end of a search) would stay out of sight.
    val top = chats.firstOrNull()?.name ?: terminals.firstOrNull()?.name
    remember(top, chats.size, cq) { if (list.firstVisibleItemIndex == 0) list.requestScrollToItem(0) }
    LazyColumn(modifier.fillMaxWidth(), list, contentPadding = PaddingValues(horizontal = UiTokens.margin, vertical = Space.xs), verticalArrangement = Arrangement.spacedBy(UiTokens.cardGap)) {
        val above = chats.size + pinnedEarlier.size + outside.size + terminals.size > 0
        if (above) item(key = "s-active") { ListHead("Active", UiIcons.Chats, uiItem()) }
        items(pinnedLive, key = { "pin-${it.name}" }) { row(it, uiItem()) }
        items(pinnedEarlier, key = { "pin-${key(it)}" }) { past(it, null, uiItem()) }
        items(live, key = { "live-${it.name}" }) { row(it, uiItem()) }
        items(outside, key = key) { past(it, null, uiItem()) }
        items(terminals.chunked(perRow), key = { "term-${it.first().name}" }) { line ->
            Row(uiItem(), horizontalArrangement = Arrangement.spacedBy(UiTokens.cardGap)) { line.forEach { row(it, Modifier.weight(1f)) } }
        }
        if (history == null) item(key = "h-loading") { UiSkeletonRows() }
        else if (!above && earlier.isEmpty() && inText.isEmpty()) item(key = "h-none") {
            UiNote(if (query.isBlank()) "No chats yet. Tap the pen above." else if (cq.text.length >= 2) "No chat matches \"${cq.text}\"." else "No chat matches.")
        }
        if (above && earlier.size + inText.size > 0) item(key = "s-history") { ListHead("History", UiIcons.History, uiItem()) }
        val searching = cq.text.isNotEmpty()
        val shown = earlier.take(if (searching) limit else if (all) earlier.size else EARLIER)
        items(shown, key = key) { past(it, null, uiItem()) }
        if (searching && earlier.size > shown.size) item(key = "h-more") { MoreRow("Show ${minOf(HISTORY_PAGE, earlier.size - shown.size)} More", false, uiItem()) { limit += HISTORY_PAGE } }
        if (!searching && earlier.size > EARLIER) item(key = "h-all") { MoreRow(if (all) "Show Less" else "Show All ${earlier.size}", all, uiItem()) { all = !all } }
        items(inText, key = { "text:${key(it.entry)}" }) { past(it.entry, it, uiItem()) }
        if (search.more && inText.isNotEmpty()) item(key = "in-text-more") {
            Text("Only the newest chats were searched. Type more to narrow it.", Modifier.padding(horizontal = UiTokens.menuRowPad, vertical = Space.sm), style = UiTokens.footnote, color = p.secondary)
        }
    }
    deleteOf?.let { e ->
        UiAlert(
            { deleteOf = null },
            { Text("Delete Chat?") },
            { Text("${e.title.ifBlank { "Chat" }}. " + if (e.harness in KEEPS_COPY) "${agentLabel(e.harness)} can keep its own copy." else "You cannot undo this.") },
            {
                UiAlertButton("Delete", destructive = true, main = true) {
                    deleteOf = null
                    deleted = deleted + e.id
                    if (e.id in pins) app.pins.toggle(e.id)
                    mttyd.send("history-delete", "harness" to e.harness, "id" to e.id)
                }
            },
            { UiAlertButton("Cancel") { deleteOf = null } },
        )
    }
    continueOf?.let { e ->
        ContinueIn(mttyd, e, installed.filter { it != e.harness }, onDone = { started -> continueOf = null; if (started) { close(); nav?.openNew?.invoke {} } })
    }
}

/** These agents have a store of their own that mtty does not write to (`historydelete.go`). */
private val KEEPS_COPY = setOf("hermes", "antigravity", "cursor", "grok", "deepseek")

/** The longest wait for the messages of an earlier chat, also a long one, before the picker says that they did not come. */
private const val PEEK_WAIT_MS = 15_000L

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
    var failed by remember { mutableStateOf(false) }
    val ask = { mttyd.send("history-peek", "harness" to e.harness, "id" to e.id) }
    LaunchedEffect(e.id) { if (mttyd.peek.value?.id != e.id) { mttyd.peek.value = null; ask() } }
    val messages = peek?.takeIf { it.id == e.id }?.messages
    LaunchedEffect(picked, messages) {
        val to = picked ?: return@LaunchedEffect
        val list = messages ?: run { kotlinx.coroutines.delay(PEEK_WAIT_MS); picked = null; failed = true; return@LaunchedEffect }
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
                    ) { if (failed) { failed = false; if (messages == null) ask() }; picked = a }
                }
                if (failed) Text("Could not load messages. No chat started. Tap an agent to try again.", style = UiTokens.footnote, color = androidx.compose.material3.MaterialTheme.colorScheme.error)
            }
        },
        confirm = { UiAlertButton("Cancel") { onDone(false) } }, dismiss = null, wide = true,
    )
}
