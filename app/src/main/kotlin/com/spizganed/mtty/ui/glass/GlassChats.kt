package com.spizganed.mtty.ui.glass
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource

/** The agents that "Continue in" offers, in the order of New Chat. */
private val CONTINUE_AGENTS = listOf("claude", "opencode", "pi", "pimono", "codex", "hermes", "antigravity", "cursor", "grok", "deepseek")

/**
 * The Chats page: the search, the pinned chats, the open chats ("Active"), then all earlier chats by day (History). A chat that
 * is open shows only once. The search filters all of them by title, folder and agent; "codex: text" keeps one agent; 2 or more
 * letters also ask mttyd for chats whose messages hold the text.
 * An open row: a tap opens it, a swipe to the start pins it, a swipe to the end closes it, a hold opens its menu. An earlier
 * row: a tap resumes it, a hold opens its actions (Preview, Pin, Continue In, Copy Path, Remove from History).
 * [onStarted] runs when this page starts a new chat ("Continue In"): the home opens it when it shows up.
 */
@Composable
fun GlassChatList(
    mttyd: Mttyd, onMenu: () -> Unit, onSettings: (String) -> Unit, onOpen: (String) -> Unit, onResume: (HistoryEntry) -> Unit, onStarted: () -> Unit,
    snackbar: androidx.compose.material3.SnackbarHostState? = null,
) {
    val p = glassPaletteOf()
    // A close from this page (a swipe, the menu) says so with Undo: Undo resumes the saved chat. A shell has no chat to resume.
    val undoScope = androidx.compose.runtime.rememberCoroutineScope()
    val close: (Session) -> Unit = { s ->
        mttyd.kill(s.name)
        val chat = s.chat
        if (snackbar != null) undoScope.launch {
            val r = snackbar.showSnackbar(if (chat != null) "Chat closed" else "Shell closed", actionLabel = if (chat != null) "Undo" else null, withDismissAction = chat == null)
            if (r == androidx.compose.material3.SnackbarResult.ActionPerformed && chat != null)
                onResume(HistoryEntry(chat, s.window, s.path, s.title, System.currentTimeMillis(), project = s.project))
        }
    }
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as App
    val sessions by mttyd.sessions.collectAsState()
    val history by mttyd.history.collectAsState()
    val agents by mttyd.agentSetup.agents.collectAsState()
    val pins by app.pins.keys.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val launch = remember { LaunchPrefs(context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)) }
    val presets by launch.presets.collectAsState()
    LaunchedEffect(Unit) { if (mttyd.history.value == null) mttyd.send("history") }
    val haze = LocalGlassHaze.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var menuOf by remember { mutableStateOf<String?>(null) }
    var held by remember { mutableStateOf<HistoryEntry?>(null) }
    var preview by remember { mutableStateOf<HistoryEntry?>(null) }
    var continueOf by remember { mutableStateOf<HistoryEntry?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val cq = remember(query) { chatQuery(query) }
    val q = query.trim()
    val unread = unreadSessions()
    // The name too: a chat with no title shows its name in the row.
    fun hit(s: Session) = cq.agentOk(s.window) && (cq.text.isEmpty() ||
        listOf(s.title, s.name, s.path, agentLabel(s.window)).any { it.contains(cq.text, ignoreCase = true) })
    // The project sections that show all their earlier chats, and how many search results show before "Show More".
    var expanded by rememberSaveable { mutableStateOf(listOf<String>()) }
    var limit by rememberSaveable(q) { mutableStateOf(HISTORY_PAGE) }
    // The chats that need you come first, as in the menu drawer. A pinned one shows in Pinned.
    val live = remember(sessions, cq, unread) { activeOrder(sessions.filter(::hit), unread) }
    val pinnedLive = remember(live, pins) { live.filter { Pins.of(it) in pins } }
    val shown = remember(live, pins) { live.filter { Pins.of(it) !in pins } }
    val openChats = remember(sessions) { sessions.mapNotNull { it.chat }.toSet() }
    val search = rememberHistorySearch(mttyd, history, cq, open = openChats)
    val pinnedEarlier = remember(search.matches, pins) { search.matches.filter { it.id in pins } }
    val installed = remember(agents) { CONTINUE_AGENTS.filter { a -> agents.isEmpty() || agents.firstOrNull { it.id == a }?.installed == true } }
    val nav = LocalSessionNav.current
    traceBegin("Chats:page")
    GlassFrame("Chats", menu = onMenu, actions = if (nav != null) {
        { GlassIconButton(Icons.Rounded.Add, "New Chat", { nav.newChat() }) }
    } else null) {
        LazyColumn(
            Modifier.fillMaxSize().let { m -> if (haze != null) m.hazeSource(haze) else m },
            contentPadding = PaddingValues(start = GlassTokens.margin, end = GlassTokens.margin, bottom = glassFoot()),
            verticalArrangement = Arrangement.spacedBy(GlassTokens.cardGap),
        ) {
            item(key = "search") { GlassSearchField(query, { query = it }, Modifier.padding(top = 8.dp, bottom = 4.dp), placeholder = "Search, or codex: text") }
            // First start (docs/PLAN.md): no agent yet. The two first steps show as rows, not a New chat with no agent in it.
            val noAgent = agents.isNotEmpty() && agents.none { it.installed }
            if (sessions.isEmpty() && noAgent) item(key = "first-start") {
                GlassGroup(header = "Get started", footer = "Install an agent first. Then tap + to start a chat.") {
                    row { GlassRow("Choose Your Agents", icon = androidx.compose.material.icons.Icons.Rounded.SmartToy, detail = "Claude Code, Codex, OpenCode and more", chevron = true) { onSettings("agents") } }
                }
            }
            // Pinned: the open chats and the earlier chats that the user pinned, on top.
            val pinCount = pinnedLive.size + pinnedEarlier.size
            if (pinCount > 0) item(key = "pinned") { SectionLabel("Pinned") }
            itemsIndexed(pinnedLive, key = { _, s -> "pin-${s.name}" }) { _, s ->
                SessionRow(mttyd, s, pinned = true, new = s.name in unread,
                    menu = menuOf == s.name, onMenu = { menuOf = if (it) s.name else null }, onOpen = { onOpen(s.name) }, onPin = { app.pins.toggle(Pins.of(s)) },
                    onRead = { app.unread.read(s.name) }, onCopy = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(s.path)) }, onClose = { close(s) }, modifier = glassItem())
            }
            itemsIndexed(pinnedEarlier, key = { _, e -> "pin-${e.harness}:${e.id}" }) { _, e ->
                GlassGroupRow(
                    brand = e.harness, title = e.title.ifBlank { "Chat" },
                    detail = "${historyFolder(e.cwd)} · ${agentLabel(e.harness)}", trailing = historyTime(e.modified, System.currentTimeMillis()), trailingColor = p.secondary,
                    pinned = true, iconPath = e.cwd, modifier = glassItem(), onClick = { onResume(e) }, onLongClick = { held = e },
                )
            }
            if (shown.isNotEmpty()) item(key = "open") { SectionLabel("Active", top = pinCount > 0) }
            itemsIndexed(shown, key = { _, s -> s.name }) { _, s ->
                SessionRow(mttyd, s, pinned = false, new = s.name in unread,
                    menu = menuOf == s.name, onMenu = { menuOf = if (it) s.name else null }, onOpen = { onOpen(s.name) }, onPin = { app.pins.toggle(Pins.of(s)) },
                    onRead = { app.unread.read(s.name) }, onCopy = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(s.path)) }, onClose = { close(s) }, modifier = glassItem())
            }
            // No chat is open: compact quick-start pills right under search so History stays above the fold.
            if (sessions.isEmpty() && q.isEmpty() && !noAgent) item(key = "none-open") {
                val preset = presets.firstOrNull()
                val last = history.orEmpty().firstOrNull { it.failed == null && !it.external }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = GlassTokens.gap),
                    horizontalArrangement = Arrangement.spacedBy(GlassTokens.gap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (preset != null) {
                        GlassButton("New in ${folderName(preset.cwd) ?: "/"}", icon = Icons.Rounded.Add, prominent = true, small = true, copy = false) {
                            mttyd.send("new", "cwd" to preset.cwd, "harness" to preset.harness, "model" to preset.model, "effort" to preset.effort, *launch.fields(),
                                *(if (launch.headlessFor(preset.harness)) arrayOf("headless" to true) else emptyArray()))
                            onStarted()
                        }
                    } else if (nav != null) {
                        GlassButton("New Chat", icon = Icons.Rounded.Add, prominent = true, small = true) { nav.newChat() }
                    }
                    if (last != null) {
                        GlassButton("Resume", icon = Icons.Rounded.PlayArrow, small = true) { onResume(last) }
                    }
                    if (nav != null) {
                        GlassButton("Shell", icon = Icons.Rounded.Terminal, small = true) { nav.newShell() }
                    }
                }
            }
            historyItems(search, history, cq.text, limit, p, onMore = { limit += HISTORY_PAGE }, onResume = onResume, onHold = { held = it }, pinned = pins, openHits = live.isNotEmpty(),
                expanded = expanded.toSet(), onExpand = { g -> expanded = if (g in expanded) expanded - g else expanded + g })
        }
    }
    traceEnd()
    // The actions of an earlier chat (a hold on its row).
    held?.let { e ->
        GlassAlert(
            onDismiss = { held = null }, title = { Text(e.title.ifBlank { "Chat" }, maxLines = 2) },
            text = {
                Column {
                    GlassRow("Preview", icon = Icons.Rounded.Visibility, copy = false) { held = null; preview = e }
                    GlassRow("Resume", icon = Icons.Rounded.PlayArrow, copy = false) { held = null; onResume(e) }
                    GlassRow(if (e.id in pins) "Unpin" else "Pin", icon = Icons.Rounded.PushPin, copy = false) { held = null; app.pins.toggle(e.id) }
                    if (installed.any { it != e.harness }) GlassRow("Continue In Another Agent", icon = Icons.AutoMirrored.Rounded.ArrowForward, copy = false) { held = null; continueOf = e }
                    GlassRow("Copy Path", icon = Icons.Rounded.ContentCopy, copy = false) { held = null; clipboard.setText(androidx.compose.ui.text.AnnotatedString(e.cwd)) }
                    GlassRow("Remove from History", icon = Icons.Rounded.DeleteOutline, destructive = true) { held = null; mttyd.send("history-hide", "id" to e.id) }
                }
            },
            confirm = { GlassAlertButton("Cancel") { held = null } }, dismiss = null,
        )
    }
    preview?.let { e ->
        ChatPreview(mttyd, e, canContinue = installed.any { it != e.harness }, onClose = { preview = null },
            onResume = { preview = null; onResume(e) }, onContinue = { preview = null; continueOf = e })
    }
    continueOf?.let { e ->
        ContinueIn(mttyd, e, installed.filter { it != e.harness }, onDone = { started -> continueOf = null; if (started) onStarted() })
    }
}

/** The small grey label over a group of the Chats page. */
@Composable
internal fun SectionLabel(text: String, top: Boolean = false) {
    Text(text, Modifier.padding(start = GlassTokens.margin, top = if (top) GlassTokens.margin else 0.dp, bottom = 8.dp), style = GlassTokens.footnote, color = glassPaletteOf().secondary)
}

/**
 * One open chat of the Chats page. A swipe to the start pins it (or unpins it), a swipe to the end closes it (Apple: swipe
 * actions of a list row); the row springs back after a pin, and after 2 s when a close did not take. A hold opens its menu.
 * The rows show the last reply ([Session.reply]) under the title.
 */
@Composable
private fun SessionRow(
    mttyd: Mttyd, s: Session, pinned: Boolean, new: Boolean, menu: Boolean, onMenu: (Boolean) -> Unit,
    onOpen: () -> Unit, onPin: () -> Unit, onRead: () -> Unit, onCopy: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier,
) {
    traceBegin("Chats:sessionRow")
    val p = glassPaletteOf()
    val shape = RoundedCornerShape(GlassTokens.groupRadius)
    val view = androidx.compose.ui.platform.LocalView.current
    val swipe = rememberSwipeToDismissBoxState(positionalThreshold = { it * 0.25f }, confirmValueChange = {
        if (it != SwipeToDismissBoxValue.Settled) Haptic.threshold(view)
        true
    })
    LaunchedEffect(swipe.currentValue) {
        when (swipe.currentValue) {
            SwipeToDismissBoxValue.EndToStart -> { onClose(); kotlinx.coroutines.delay(2000); swipe.reset() }
            SwipeToDismissBoxValue.StartToEnd -> { onPin(); swipe.reset() }
            else -> {}
        }
    }
    val waiting = s.prompt != null
    val state = when {
        s.external -> OUTSIDE_LABEL
        waiting -> "Waiting for you"
        s.busy -> "Working"
        s.replyAt > 0 -> historyTime(s.replyAt, System.currentTimeMillis())
        else -> "Ready"
    }
    Box(modifier) {
        SwipeToDismissBox(
            swipe,
            backgroundContent = {
                val dir = swipe.dismissDirection
                // Only while the row moves: at rest no colour shows at the rounded corners.
                if (dir != SwipeToDismissBoxValue.Settled) {
                    val close = dir == SwipeToDismissBoxValue.EndToStart
                    Box(
                        Modifier.fillMaxSize().clip(shape).background(if (close) MaterialTheme.colorScheme.error else p.accent),
                        contentAlignment = if (close) Alignment.CenterEnd else Alignment.CenterStart,
                    ) {
                        Row(Modifier.padding(horizontal = GlassTokens.margin), verticalAlignment = Alignment.CenterVertically) {
                            val ink = if (close) MaterialTheme.colorScheme.onError else p.onAccent
                            Icon(if (close) Icons.Rounded.Close else Icons.Rounded.PushPin, null, Modifier.size(20.dp), tint = ink)
                            Spacer(Modifier.width(6.dp))
                            Text(if (close) "Close" else if (pinned) "Unpin" else "Pin", style = GlassTokens.headline, color = ink)
                        }
                    }
                }
            },
        ) {
            GlassGroupRow(
                brand = s.window, title = s.title.ifBlank { s.name },
                detail = "${historyFolder(s.path)} · ${agentLabel(s.window)}", quote = s.reply?.takeIf { !waiting && !s.busy },
                trailing = state, trailingColor = if (waiting) p.accent else p.secondary, mark = new, busy = s.busy && !waiting, pinned = pinned, iconPath = s.path,
                onClick = onOpen, onLongClick = { onMenu(true) },
            )
        }
        // Apple: a context menu holds the actions of one item. "Close" removes the chat from the list; its history stays.
        GlassDropdownMenu(menu, { onMenu(false) }) {
            GlassMenuItem(if (pinned) "Unpin" else "Pin", Icons.Rounded.PushPin) { onMenu(false); onPin() }
            if (new) GlassMenuItem("Mark as Read", Icons.Rounded.DoneAll) { onMenu(false); onRead() }
            GlassMenuItem("Copy Path", Icons.Rounded.ContentCopy) { onMenu(false); onCopy() }
            GlassMenuItem("Close Chat", Icons.Rounded.Close, destructive = true) { onMenu(false); onClose() }
        }
    }
    traceEnd()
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
        val p = glassPaletteOf()
        GlassFrame(e.title.ifBlank { "Chat" }, subtitle = "${historyFolder(e.cwd)} · ${agentLabel(e.harness)}", copy = false, onBack = close) {
            val list = androidx.compose.foundation.lazy.rememberLazyListState()
            // The newest messages are what the user wants to see first: the list opens at its end.
            LaunchedEffect(messages) { if (!messages.isNullOrEmpty()) list.scrollToItem(messages.lastIndex) }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(GlassTokens.gap)) {
                when {
                    messages == null -> item(key = "skeleton") { GlassSkeletonRows() }
                    messages.isEmpty() -> item(key = "empty") { GlassNote("This chat has no messages that mtty can show.") }
                    else -> items(messages.size, key = { it }) { i ->
                        val m = messages[i]
                        if (m.user) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                            Text(
                                m.text, Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(GlassTokens.groupRadius)).background(p.accent.copy(alpha = GlassTokens.TINT))
                                    .padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap),
                                style = GlassTokens.body, color = p.label,
                            )
                        }
                        else Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(GlassTokens.groupRadius)).background(p.group).padding(GlassTokens.margin)) { Markdown(m.text) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(GlassTokens.margin), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canContinue) GlassButton("Continue In…", Modifier.weight(1f), icon = Icons.AutoMirrored.Rounded.ArrowForward) { onContinue() }
                GlassButton("Resume", Modifier.weight(1f), icon = Icons.Rounded.PlayArrow, prominent = true) { onResume() }
            }
        }
    }
}

/**
 * The agent picker of "Continue In": a tap starts a new chat of that agent in the folder of [e], with the messages of [e] as its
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
    GlassAlert(
        onDismiss = { onDone(false) }, title = { Text("Continue In") },
        text = {
            Column {
                Text("A new chat starts in ${historyFolder(e.cwd)} with the messages of this chat.", style = GlassTokens.footnote, color = glassPaletteOf().secondary)
                agents.forEach { a ->
                    GlassRow(
                        harnessLabel(a), copy = false, enabled = picked == null,
                        leading = brandOfHarness(a)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, glassPaletteOf().label, 22.dp) } },
                        trailing = if (picked == a) ({ GlassSpinner() }) else null,
                    ) { picked = a }
                }
            }
        },
        confirm = { GlassAlertButton("Cancel") { onDone(false) } }, dismiss = null,
    )
}
