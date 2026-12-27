package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.DoneAll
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
 * The one list of chats, in the side menu ([SideMenu]): the pinned chats, the open chats, then the closed chats,
 * newest first. A chat that is open shows only once. [query] filters all of them by title, folder and agent; "codex: text" keeps one
 * agent; 2 or more letters also ask mttyd for chats whose messages hold the text.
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
    // The open chat whose close button waits for the second tap.
    var armed by remember { mutableStateOf<String?>(null) }
    var held by remember { mutableStateOf<HistoryEntry?>(null) }
    var continueOf by remember { mutableStateOf<HistoryEntry?>(null) }
    val cq = remember(query) { chatQuery(query) }
    val q = query.trim()
    val unread = unreadSessions()
    // The name too: a chat with no title shows its name in the row.
    fun hit(s: Session) = cq.agentOk(s.window) && (cq.text.isEmpty() ||
        listOf(s.title, s.name, s.path, agentLabel(s.window)).any { it.contains(cq.text, ignoreCase = true) })
    // All earlier chats show, and how many search results show before "Show More".
    var all by remember { mutableStateOf(false) }
    var limit by remember(q) { mutableStateOf(HISTORY_PAGE) }
    // The chats that need you come first. A pinned one shows in Pinned.
    val live = remember(sessions, cq, unread) { activeOrder(sessions.filter(::hit), unread) }
    val (pinnedLive, shown) = remember(live, pins) { live.partition { Pins.of(it) in pins } }
    val openChats = remember(sessions) { sessions.mapNotNull { it.chat }.toSet() }
    val search = rememberHistorySearch(mttyd, history, cq, open = openChats)
    val pinnedEarlier = remember(search.matches, pins) { search.matches.filter { it.id in pins } }
    val installed = remember(agents) { CONTINUE_AGENTS.filter { a -> agents.isEmpty() || agents.firstOrNull { it.id == a }?.installed == true } }
    val reopen: (HistoryEntry) -> Unit = { e -> close(); nav?.resume?.invoke(e) }
    val shut: (Session) -> Unit = { s -> nav?.close?.invoke(s); if (s.name == current) close() }
    val row: @Composable (Session, Boolean, Modifier) -> Unit = { s, pinned, m ->
        val new = s.name in unread && s.name != current
        val shell = s.window == SHELL
        Box(m) {
            OpenChatCard(
                s, chatStatus(s, new), current = s.name == current, pinned = pinned,
                trailing = if (nav == null) null else ({
                    DrawerClose(s.title.ifBlank { s.name }, armed == s.name) { if (armed == s.name) { armed = null; shut(s) } else armed = s.name }
                }),
                onLongClick = { menuOf = s.name },
            ) { close(); if (s.name != current) onOpen(s) }
            UiDropdownMenu(menuOf == s.name, { menuOf = null }) {
                UiMenuItem(if (pinned) "Unpin" else "Pin", Icons.Rounded.PushPin) { menuOf = null; app.pins.toggle(Pins.of(s)) }
                if (new) UiMenuItem("Mark as Read", Icons.Rounded.DoneAll) { menuOf = null; app.unread.read(s.name) }
                if (nav != null) UiMenuItem("New Chat Here", UiIcons.NewChat) { menuOf = null; close(); nav.newChat(s.path) }
                if (nav != null) UiMenuItem(if (shell) "Close Shell" else "Close Chat", UiIcons.Close, destructive = shell) { menuOf = null; shut(s) }
            }
        }
    }
    // The actions of an earlier chat, at its row (a hold). A tap opens it, so the menu does not.
    val pastMenu: @Composable (HistoryEntry) -> Unit = { e ->
        UiDropdownMenu(held === e, { held = null }) {
            UiMenuItem(if (e.id in pins) "Unpin" else "Pin", Icons.Rounded.PushPin) { held = null; app.pins.toggle(e.id) }
            if (nav != null) UiMenuItem("New Chat Here", UiIcons.NewChat) { held = null; close(); nav.newChat(e.cwd) }
            if (installed.any { it != e.harness }) UiMenuItem("Continue with…", Icons.AutoMirrored.Rounded.ArrowForward) { held = null; continueOf = e }
        }
    }
    LazyColumn(
        modifier.fillMaxWidth(), list,
        contentPadding = PaddingValues(start = UiTokens.margin, end = UiTokens.margin, top = Space.xs, bottom = Space.md),
    ) {
        items(pinnedLive, key = { "pin-${it.name}" }) { row(it, true, uiItem().padding(bottom = Space.xs)) }
        itemsIndexed(pinnedEarlier, key = { _, it -> "pin-${it.harness}:${it.id}" }) { i, e ->
            val now = System.currentTimeMillis()
            Box(uiItem().boxRow(i == 0, i == pinnedEarlier.lastIndex)) {
                PastChatRow(e.harness, e.title, historyFolder(e.cwd), pinned = true, time = groupTime(e.modified, now), fresh = isToday(e.modified, now), onLongClick = { held = e }) { reopen(e) }
                pastMenu(e)
            }
        }
        val pinnedAny = pinnedLive.size + pinnedEarlier.size > 0
        if (pinnedAny && shown.isNotEmpty()) item(key = "open") { ChatsDivider(uiItem()) }
        items(shown, key = { "live-${it.name}" }) { row(it, false, uiItem().padding(bottom = Space.xs)) }
        if (sessions.isEmpty() && history?.isEmpty() == true && q.isEmpty()) item(key = "none") { UiNote("No chats yet. Tap the pen above.") }
        historyItems(search, history, cq.text, limit, p, onMore = { limit += HISTORY_PAGE }, onResume = reopen, onHold = { held = it }, pinned = pins, openHits = live.isNotEmpty(),
            all = all, onAll = { all = !all }, divider = pinnedAny || shown.isNotEmpty(), menu = pastMenu)
    }
    continueOf?.let { e ->
        ContinueIn(mttyd, e, installed.filter { it != e.harness }, onDone = { started -> continueOf = null; if (started) { close(); nav?.openNew?.invoke {} } })
    }
}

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
        confirm = { UiAlertButton("Cancel") { onDone(false) } }, dismiss = null,
    )
}
