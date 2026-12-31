package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.scrollBy
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The rows of one chat in [UiChat]. UiChat keeps one bar and one composer for every chat, and a switch slides only this
 * list.
 * mttyd sends only the chat of the attached session: the list that slides out keeps its last rows.
 */
@Composable
internal fun UiChatRows(
    mttyd: Mttyd, state: SessionScreenState, attached: String?, shownItems: List<ChatItem>, current: Boolean, working: Working?, busy: Boolean,
    topBar: androidx.compose.ui.unit.Dp, bottomBar: androidx.compose.ui.unit.Dp, window: String? = null,
    pendingApproval: Boolean = false, workingSubagents: Int = 0, onOpenSubagents: (() -> Unit)? = null,
    /** A sign-in opens its terminal, and there is no [LocalSessionNav] to show it (a bubble): the app opens it. */
    onStarted: () -> Unit = {},
    cwd: String? = null,
    skippable: Set<String> = emptySet(),
) {
    val name = state.name
    // A "not signed in" error gets a Sign In button, for every agent.
    val agents by mttyd.agentSetup.agents.collectAsState()
    var signingIn by remember { mutableStateOf(false) }
    if (window != null && window != SHELL) {
        val agent = agents.firstOrNull { it.id == window }
        AgentSignInDialog(mttyd, signingIn, window, agent?.name ?: agentLabel(window), keyName = agent?.key, onStart = onStarted, onDone = { mttyd.agentSetup.refreshAgents() }, onDismiss = { signingIn = false })
    }
    val p = uiPalette()
    // [shownItems] already went through steadyItems in UiChat.
    var kept by remember { mutableStateOf(shownItems) }
    if (current) SideEffect { kept = shownItems }
    // Rows that come while the chat slides in wait for the end of the slide, then fade in: to lay them out stops the motion.
    val sliding = LocalSliding.current
    var ready by remember(name) { mutableStateOf(shownItems.isNotEmpty()) }
    LaunchedEffect(name) { snapshotFlow { sliding() }.first { !it }; ready = true }
    val items = if (!ready) emptyList() else if (current) shownItems else kept
    MarkDrawn("switch:$name", "first rows drawn (${items.size})", attached == name && items.isNotEmpty())
    val list = state.uiScroll.list
    // Compact tool steps (Settings, Look): a run of two or more tool calls in a row shows as one strip.
    val compact = ChatLook.toolSteps == ToolSteps.Compact
    // The live text changes several times a second and is always last: what reads the whole chat looks at the finished rows only.
    val settled = settled(items)
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val prefs = remember(app) { app.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
    val collapseThinking = rememberPref(prefs, COLLAPSE_THINKING) { it.getBoolean(COLLAPSE_THINKING, false) }
    val runs = remember(settled, compact, collapseThinking) { toolRuns(settled, compact, collapseThinking) }
    // Images sent one after another show in one row. The first image of a run holds the whole run. The transcript puts the
    // images of a message right before its line: that run shows with the message, under its bubble ([bubbleImages]), not as a row.
    val (imageRuns, bubbleImages) = remember(settled) {
        val runs = mutableMapOf<String, List<String>>()
        val inBubble = mutableMapOf<String, List<String>>()
        var first: String? = null
        for (item in settled) {
            if (item is ChatItem.Image) { val f = first ?: item.key.also { first = it }; runs[f] = runs[f].orEmpty() + item.src; continue }
            val f = first
            if (item is ChatItem.User && f != null) inBubble[item.key] = runs.remove(f).orEmpty()
            first = null
        }
        runs to inBubble
    }
    // A quick reaction of the agent ("[react: 👍]") sits on the bubble of the message it answers, as in a messenger: the key of
    // that message to the emoji. The reaction gets no row of its own. Thinking steps and tool calls may sit between the message and the reaction.
    // The agent also answers a system line (a background task that ended) with no message of yours: the reaction goes on that line.
    val reactions = remember(settled) {
        val out = mutableMapOf<String, String>()
        var last: ChatItem? = null
        for (item in settled) when {
            item is ChatItem.User || item is ChatItem.Notice -> last = item
            item is ChatItem.Reply && item.id != "live" -> {
                val r = splitReaction(item.text).first
                if (r != null && last != null) out[last.key] = r
                last = null
            }
            item is ChatItem.Thinking || item is ChatItem.Tool -> {}
            else -> last = null
        }
        out
    }
    // The call that an approval holds back: it waits, it does not run.
    val lastTool = remember(settled, runs) { settled.lastOrNull { it is ChatItem.Tool && it.result == null }?.let { t -> runs.entries.firstOrNull { e -> e.value.any { it.key == t.key } }?.key ?: t.key } }
    // The newest finished step of each service: its buttons show under it.
    val serviceSteps = remember(settled) {
        settled.filterIsInstance<ChatItem.Tool>().filter { !toolRunning(it) }.mapNotNull { t -> serviceStep(t)?.let { it.second to t.key } }.toMap().entries.associate { (id, key) -> key to id }
    }
    // The messages with a checkpoint of the files before them.
    val marks by mttyd.rewind.marks.collectAsState()
    val rewinds = marks?.takeIf { it.first == name }?.second.orEmpty()
    // A terminal chat goes back in its terminal.
    val sessions = mttyd.sessions.collectAsState()
    val canGoBack by remember(name) { androidx.compose.runtime.derivedStateOf { sessions.value.any { it.name == name && it.headless } } }
    val compared = mttyd.rewind.changes.collectAsState().value?.takeIf { it.first == name }?.second.orEmpty()
    val steps = mttyd.rewind.steps.collectAsState().value?.takeIf { it.first == name }?.second.orEmpty()
    val changes = remember(settled, busy, compared, rewinds, steps) { turnChanges(settled, busy, compared, rewinds, steps) }.takeIf { ChatLook.diffSummary }.orEmpty()
    // Read once for the list, not in each row: the queued message of each pending bubble.
    val queue by mttyd.queue.collectAsState()
    val queuedFor = remember(queue, items) {
        if (queue.isEmpty()) emptyMap() else items.mapNotNull { item -> mttyd.queuedOf(item)?.let { item.key to it } }.toMap()
    }
    // Filter settled items once (only when settled changes), then append the 0..2 live tail items on streaming chunks.
    val settledRows = remember(settled, runs, imageRuns, reactions) { filterChatRows(settled, runs, imageRuns, reactions) }
    val liveAtTail = remember(items, settled) { liveTailAtEnd(items, settled.size) }
    val rows = remember(items, settledRows, liveAtTail, runs, imageRuns, reactions) {
        when {
            liveAtTail == null -> filterChatRows(items, runs, imageRuns, reactions)
            liveAtTail.isEmpty() -> settledRows
            else -> settledRows + liveAtTail
        }
    }
    val settledClose = remember(settledRows, collapseThinking) { closeRows(settledRows, collapseThinking) }
    val close = remember(settledClose, settledRows, liveAtTail, rows, collapseThinking) {
        if (liveAtTail == null) closeRows(rows, collapseThinking)
        else closeRowsWithTail(settledClose, settledRows.lastOrNull(), liveAtTail, collapseThinking)
    }
    val speakingId = com.spizganed.mtty.platform.ReadAloud.speakingId.collectAsState()
    // The chat follows the end while it is pinned. A drag unpins it at once. A scroll of the user that rests at the
    // end pins it again. A send pins it. A scroll of the app does not change the flag.
    var pinned by state.uiScroll::pinned
    val places = remember { ChatPlaces.of(app) }
    val shownRows by androidx.compose.runtime.rememberUpdatedState(rows)
    val restored = remember(name) { mutableStateOf(false) }
    val back = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    // A chat that opens is at its place in its first frame, and stays there while mttyd sends it again: each new list of rows gets the
    // place before it is measured. A scroll after the frame would show as a jump.
    val opening = remember(state, name) { ChatOpening(places[name]) }
    if (rows.isNotEmpty() && opening.takes(rows)) SideEffect {
        // A send, or the button to the newest message: the end holds from now on.
        if (opening.up && pinned) { opening.over = true; return@SideEffect }
        val at = opening.place?.takeIf { !it.end }?.at(rows) ?: rows.lastIndex
        if (at >= 0) {
            pinned = opening.place?.end != false
            opening.up = !pinned
            list.requestScrollToItem(at, if (pinned) TO_THE_END else opening.place?.offset ?: 0)
        }
    }
    LaunchedEffect(opening) {
        val drag = launch { list.interactionSource.interactions.first { it is androidx.compose.foundation.interaction.DragInteraction.Start }; opening.over = true }
        kotlinx.coroutines.delay(HOLD_PLACE_MS)
        drag.cancel()
        opening.over = true
    }
    // The chat comes back, or the other window (the app, a bubble) scrolled it: go to the place where the user read. mttyd sends the whole
    // chat again at that moment, and a row can be missing for a while: the place holds for a moment, or until the user scrolls.
    LaunchedEffect(list, name) {
        back.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            var first = true
            snapshotFlow { places[name] }.collectLatest { place ->
                val mine = place?.by === state
                if (place == null || mine && !first) { first = false; restored.value = true; return@collectLatest }
                first = false
                pinned = place.end
                restored.value = place.end
                var there = false
                if (!place.end) kotlinx.coroutines.withTimeoutOrNull(HOLD_PLACE_MS) {
                    val hold = launch { snapshotFlow { place.at(shownRows) }.collect { at -> if (at >= 0) there = true; if (at >= 0 && !pinned && (list.firstVisibleItemIndex != at || list.firstVisibleItemScrollOffset != place.offset)) list.scrollToItem(at, place.offset) } }
                    list.interactionSource.interactions.first { it is androidx.compose.foundation.interaction.DragInteraction.Start }
                    there = true // the user scrolls
                    hold.cancel()
                }
                if (!there) pinned = true // the message is gone: the end, as a new chat
                restored.value = true
            }
        }
    }
    LaunchedEffect(list) {
        var dragged = false
        launch { list.interactionSource.interactions.collect { if (it is androidx.compose.foundation.interaction.DragInteraction.Start) { dragged = true; pinned = false } } }
        snapshotFlow { list.isScrollInProgress }.collect { moving -> if (moving) return@collect
            if (dragged) { dragged = false; pinned = !list.canScrollForward }
            // A mouse wheel or TalkBack scrolls with no drag. The app itself only scrolls towards the end.
            else if (list.lastScrolledBackward && list.canScrollForward) pinned = false
            else return@collect
            placeOf(list, shownRows, pinned, state)?.let { places[name] = it }
        }
    }
    // The reply that the user reads is finished: now it has an id that the other window and the next start of the app know.
    LaunchedEffect(settledRows) {
        val place = places[name]?.takeIf { it.by === state && it.id.startsWith("live") } ?: return@LaunchedEffect
        settledRows.firstOrNull { it.key == place.key }?.let { places[name] = place.copy(id = it.id) }
    }
    // A send, or the button to the newest message.
    LaunchedEffect(list) { snapshotFlow { pinned && restored.value }.collect { if (it && places[name]?.end == false) places[name] = ChatPlaces.Place(true, by = state) } }
    // The end of the chat is on screen: what this chat sent to the shade goes.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val rowCount by androidx.compose.runtime.rememberUpdatedState(rows.size)
    LaunchedEffect(name, current) {
        if (current) lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            snapshotFlow { if (rowCount > 0 && !list.canScrollForward) rowCount else 0 }.collect {
                if (it > 0) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { Notify.seen(app, name) }
            }
        }
    }
    // Follow only when the list can scroll forward. A scroll of the user that rests at the end does not jump again.
    LaunchedEffect(list) {
        // Scroll by the gap, not to an item: a jump to an item lays out every row again, and the rows fade in (a flash).
        snapshotFlow { list.canScrollForward && pinned && !list.isScrollInProgress }.collect { if (it) list.scrollBy(1_000_000f) }
    }
    // A new message (yours or the agent's) glides into view. What came while the chat was closed (a chat that opens, a reload: Mttyd.resetIds)
    // is there at once, and so is a bulk load (more than 3 rows).
    var count by remember { mutableStateOf(rows.size) }
    val still = Motion.reduced()
    LaunchedEffect(rows.size) {
        val added = rows.size - count
        count = rows.size
        if (pinned && opening.over && added in 1..3 && !rows.takeLast(added).all { it.id in mttyd.resetIds }) { if (still) list.animateScrollToItem(rows.size) else list.glideToEnd() }
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    // The keyboard opens: the composer rises, and the list rises with it, so the message you answer stays in view.
    var lastBottom by remember { mutableStateOf(bottomBar) }
    LaunchedEffect(bottomBar) {
        val grow = bottomBar - lastBottom
        lastBottom = bottomBar
        // And back: without it each growth of the box moved the chat down a little for good.
        if (grow != 0.dp && !pinned && restored.value) list.scrollBy(with(density) { grow.toPx() })
    }
    // Only a row that arrives after the first load pops in. A bulk load (a history reload: more than 3 new rows) never does, and
    // a row of a reset batch (a tab switch, a reload: Mttyd.resetIds) never does. The rows of the first load are also seen in
    // ChatMotionMemory, so they do not pop when the chat opens again; a row pops at most once (firstPop), also after a scroll.
    val seenIds = remember(name) { HashSet<String>() }
    val liveIds = remember(name) { HashSet<String>() }
    if (seenIds.isEmpty()) {
        items.mapTo(seenIds) { it.id }
        ChatMotionMemory.seen(name, items.map { it.key } + reactions.keys.map { reactionKey(it) })
    } else {
        var fresh: ArrayList<ChatItem>? = null
        for (item in items) if (item.id !in seenIds) (fresh ?: ArrayList<ChatItem>(4).also { fresh = it }).add(item)
        fresh?.let { newItems ->
            if (newItems.size <= 3) { val reset = mttyd.resetIds; for (it in newItems) if (it.id !in reset) liveIds.add(it.id) }
            for (it in newItems) seenIds.add(it.id)
        }
    }
    traceBegin("UiChat:list")
    androidx.compose.runtime.CompositionLocalProvider(
        LocalChatSession provides name,
        LocalMotionSpeed provides AppTheme.chatSpeed,
        LocalStepFiles provides steps,
        LocalSpeakingId provides speakingId,
    ) {
    ChatTextScale {
    LazyColumn(
        Modifier.fillMaxSize().markInFrame("switch:$name", "rows in a frame (${items.size})", attached == name && items.isNotEmpty()), list,
        contentPadding = PaddingValues(start = UiTokens.chatMargin, end = UiTokens.chatMargin, top = topBar + UiTokens.chatMargin, bottom = bottomBar + UiTokens.gap),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        items(rows, key = { it.key }, contentType = { if (it.key in runs) "toolRun" else it::class }) { item ->
            // Once for each row: the answer stays while the row is on screen, and firstPop is false when it comes back.
            val popped = remember(item.key) { item.id == items.lastOrNull()?.id && item.id in liveIds && ChatMotionMemory.firstPop(name, item.key) }
            // A new row rises, with its own fade. Any other row that comes only fades.
            // No fade out or placement glide (placementSpec = null, fadeOutSpec = null): placement gliding caused shifted rows
            // to ghost over neighboring thinking/tool blocks when rows inserted, collapsed, or changed key on a loaded phone.
            Box(Modifier.animateItem(fadeInSpec = if (popped) null else UiMotion.fade(Motion.SCREEN), placementSpec = null, fadeOutSpec = null).rise(popped, end = item is ChatItem.User).rowGap(item.key in close)) {
                traceBegin("UiChat:row")
                val run = runs[item.key]
                if (item is ChatItem.Image) UiUserImages(imageRuns[item.key].orEmpty(), mttyd)
                else if (run != null) UiToolRun(run, p, held = pendingApproval && item.key == lastTool, skippable = skippable)
                else if (item is ChatItem.Failure && window != null && window != SHELL && needsSignIn(item.text)) {
                    Column(verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                        UiChatItem(item, p, mttyd)
                        UiButton("Sign In", icon = Icons.AutoMirrored.Rounded.Login, prominent = true) { signingIn = true }
                    }
                } else Column(verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) { UiChatItem(
                    item, p, mttyd, held = pendingApproval && item.key == lastTool, reaction = reactions[item.key], images = bubbleImages[item.key].orEmpty(),
                    queuedNow = queuedFor[item.key], canRewind = item is ChatItem.User && canGoBack,
                    thinkingLive = busy && item.id == items.lastOrNull()?.id,
                    collapseThinking = collapseThinking,
                    skippable = skippable,
                )
                serviceSteps[item.key]?.let { ServiceStepActions(it) }
                changes[item.key]?.let { UiTurnChanges(it, p, name, cwd) } }
                traceEnd()
            }
        }
        item(key = "working", contentType = "working") {
            UiWorkingRow(items, working, busy, Modifier.fillMaxWidth().rowGap(), pendingApproval, workingSubagents, onOpenSubagents)
        }
    }
    }
    }
    traceEnd()
}

/**
 * The working row: "Thinking" with a spinner, or the reason when the agent waits. Rendered at the bottom of the chat list
 * so it scrolls with the conversation instead of floating over earlier messages.
 * The agent works and no tool call of this turn spins. A running tool call shows its own spinner, so the chat never shows two
 * (the user asked). A queued message (a pending User row) does not start a turn.
 */
@Composable
internal fun UiWorkingRow(
    items: List<ChatItem>, working: Working?, busy: Boolean, modifier: Modifier,
    pendingApproval: Boolean = false, workingSubagents: Int = 0, onOpenSubagents: (() -> Unit)? = null,
) {
    val p = uiPalette()
    val toolSpins = items.asReversed().takeWhile { it !is ChatItem.User || it.id.startsWith(PENDING) }
        .any { it is ChatItem.Tool && it.result == null }
    val showSubagents = !pendingApproval && workingSubagents > 0 && !toolSpins
    // The last sign of life: a new row, more text or another state. After [QUIET_S] with none the row says so.
    val sign = remember(items, working) { System.currentTimeMillis() / 1000 }
    val turnStart = remember(items) { items.lastOrNull { it is ChatItem.User && !it.id.startsWith(PENDING) }?.let { (it as ChatItem.User).ts }?.div(1000) }
    val visible = !pendingApproval && (showSubagents || ((working != null || busy) && (!toolSpins || working?.detail != null)))
    Box(modifier) {
        androidx.compose.animation.AnimatedVisibility(
            visible,
            enter = fadeIn(UiMotion.fade()) + androidx.compose.animation.expandVertically(UiMotion.settle()),
            exit = fadeOut(UiMotion.fade()) + androidx.compose.animation.shrinkVertically(UiMotion.settle()),
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .let { m -> if (showSubagents && onOpenSubagents != null) m.clickable(role = Role.Button, onClickLabel = "Subagents") { onOpenSubagents() } else m }
                    .padding(vertical = 4.dp)
                    .semantics(mergeDescendants = true) {}, // TalkBack reads the words of the row: the retry reason too
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val online by (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).network.online.collectAsState()
                val why = working?.detail ?: if (!online) "No internet. The agent waits for the network." else null
                val waiting = why == null && !showSubagents && items.asReversed()
                    .takeWhile { it !is ChatItem.User || it.id.startsWith(PENDING) }
                    .any { it is ChatItem.Tool && isMonitorTool(it) }
                if (waiting) {
                    UiSpinner(22.dp)
                } else {
                    WorkingMark(22.dp)
                }
                val statusKey = when {
                    why != null -> "why:$why"
                    showSubagents -> "sub:$workingSubagents"
                    waiting -> "waiting"
                    else -> "thinking"
                }
                val now by rememberNow(statusKey == "thinking" || statusKey == "waiting")
                val quiet = now - sign
                androidx.compose.animation.Crossfade(statusKey, Modifier.weight(1f), animationSpec = UiMotion.fade(), label = "workingWhy") { key ->
                    when {
                        key.startsWith("why:") -> Text(key.removePrefix("why:"), style = UiTokens.footnote, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        key.startsWith("sub:") -> {
                            val n = key.removePrefix("sub:").toIntOrNull() ?: workingSubagents
                            val label = if (n == 1) "1 subagent working" else "$n subagents working"
                            ShimmerText(label, style = UiTokens.subhead, color = p.accent)
                        }
                        key == "waiting" -> ShimmerText("Waiting", style = UiTokens.subhead, color = p.secondary)
                        quiet >= QUIET_S -> ShimmerText("Still working, last sign ${quiet / 60} min ago", style = UiTokens.subhead, color = p.secondary)
                        else -> ShimmerText("Thinking", style = UiTokens.subhead, color = p.secondary)
                    }
                }
                val took = turnStart?.let { now - it } ?: 0
                if (statusKey == "thinking" && took in TIME_AFTER_S until 86_400) Text(
                    if (took < 60) "$took s" else "${took / 60}:${(took % 60).toString().padStart(2, '0')}",
                    style = UiTokens.footnote.copy(fontFeatureSettings = "tnum"), color = p.secondary, maxLines = 1,
                )
            }
        }
    }
}

/** Seconds of a turn before the working row shows its time, and seconds with no sign before it says so. */
private const val TIME_AFTER_S = 10L
private const val QUIET_S = 60L

@Composable
internal fun UiChatItem(
    item: ChatItem, p: UiTokens.Palette, mttyd: Mttyd, held: Boolean = false, reaction: String? = null, images: List<String> = emptyList(),
    queuedNow: Queued? = null, thinkingLive: Boolean = false, canRewind: Boolean = false, collapseThinking: Boolean? = null,
    skippable: Set<String> = emptySet(),
) {
    CountRedraws("UiChatItem")
    when (item) {
        // Mine: an outlined bubble in the accent color with no fill and plain words. That is how a person sees whose turn it is.
        // A message that waits for the running turn ([queuedNow], read once for the list): it says "Queued", and a tap
        // takes it back to the box.
        is ChatItem.User -> {
            val failed = item.send == Send.Failed
            Column(
                Modifier.fillMaxWidth().let { m ->
                    when {
                        failed -> m.clickable(role = Role.Button, onClickLabel = "Retry") { mttyd.retry(item) }
                        queuedNow != null -> m.clickable(role = Role.Button, onClickLabel = "Edit queued message") { mttyd.takeBack(queuedNow) }
                        else -> m
                    }
                },
                horizontalAlignment = Alignment.End,
            ) {
            // The pictures show under the bubble, with no bubble around them (the user asked): those of the transcript, else those of
            // a message on its way or queued.
            val pics = images.ifEmpty { item.images }
            val text = remember(item.text) { cleanPaste(item.text) }
            androidx.compose.runtime.CompositionLocalProvider(LocalTextSelectionColors provides TextSelectionColors(p.label, p.label.copy(alpha = 0.3f))) {
                if (text.isNotBlank()) {
                    if (ChatLook.ownBubble) {
                        Box(Modifier.widthIn(max = 300.dp).pillLine(p.accent, Corners.box).animateContentSize(UiMotion.settle())) {
                            SelectionContainer {
                                Text(
                                    text, Modifier.padding(horizontal = UiTokens.margin, vertical = 10.dp),
                                    style = UiTokens.subhead, color = p.label, // the size of a reply
                                )
                            }
                        }
                    } else {
                        Box(Modifier.widthIn(max = 300.dp).padding(horizontal = Space.sm, vertical = Space.xs).animateContentSize(UiMotion.settle())) {
                            SelectionContainer { Markdown(text, selectable = false, codeColor = p.accent, textColor = p.accent) }
                        }
                    }
                }
                // The text first, the pictures under it (the user asked).
                if (pics.isNotEmpty()) Box(Modifier.padding(top = if (text.isNotBlank()) 6.dp else 0.dp)) { UiImageRow(pics, mttyd) }
            }
            // A clock while the message is on its way, then only its time.
            // A failed message is red and a tap sends it again.
            val sending = item.send == Send.Sending || (item.send == null && item.id.startsWith(PENDING))
            val error = MaterialTheme.colorScheme.error
            // The reaction of the agent leads this line: it covers no text and moves nothing when it comes.
            Row(Modifier.padding(top = 2.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (reaction != null) ReactionMark(reaction, reactionKey(item.key), p)
                if (text.isNotBlank() && !failed && queuedNow == null) MessageActions(text, md = false, "Copy", item.id.takeIf { !it.startsWith(PENDING) }, rewind = canRewind)
                if (failed || sending || queuedNow != null) Icon(
                    if (failed) Icons.Rounded.ErrorOutline else UiIcons.Clock,
                    null, Modifier.size(12.dp), tint = if (failed) error else p.secondary,
                )
                val status = when {
                    failed -> "Not sent · tap to send again" + (item.error?.let { " · $it" } ?: "")
                    queuedNow != null -> "Queued · tap to edit"
                    sending -> "Sending"
                    else -> item.ts?.let { formatTime(it) }.orEmpty()
                }
                val tint = when { failed -> error; queuedNow != null -> p.accentText; else -> p.secondary }
                // The words swap only under a message that was sent while it is on screen: a row of history costs a plain text.
                val swaps = remember { item.id.startsWith(PENDING) }
                if (swaps) UiSwapText(status, UiTokens.caption1, tint, maxLines = Int.MAX_VALUE) else Text(status, style = UiTokens.caption1, color = tint)
            }
            }
        }
        is ChatItem.Reply -> { val (reaction, body) = remember(item.text) { splitReaction(item.text) }
        // A reaction with no message to sit on: the same mark, on your side.
        if (reaction != null && body.isBlank()) Box(Modifier.fillMaxWidth().padding(end = 8.dp), contentAlignment = Alignment.CenterEnd) { ReactionMark(reaction, reactionKey(item.key), p) }
        else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // A quick reaction before the text sits on your message, not in this bubble ([body]).
            // A streaming reply shows at a steady pace (smoothReveal), for every agent; the final reply finishes it.
            val shown = smoothReveal(ChatMotionMemory.rowKey(LocalChatSession.current, item.key), body, item.id == "live")
            val live = item.id == "live" || shown.length < body.length
            // Text goes in bubbles. Images go in their own row between them, with no bubble around them.
            val parts = remember(shown, item.pics) { replyParts(shown).map { part -> if (part is ReplyPart.Pictures) ReplyPart.Pictures(part.srcs.map { item.pics[it] ?: it }) else part } }
            parts.forEachIndexed { i, part -> when (part) {
                is ReplyPart.Pictures -> UiImageRow(part.srcs, mttyd, start = true)
                // Plain: the text gets the whole width. Bubble: an outlined card with no fill (Settings, Look, Bubbles for agent replies).
                is ReplyPart.Text -> Box(if (ChatLook.replyStyle == ReplyStyle.Bubble) Modifier.pillLine(p.edge, Corners.box).padding(horizontal = UiTokens.margin, vertical = 10.dp) else Modifier) {
                    // Inline code, file names and links take p.accentText directly without a per-bubble MaterialTheme wrapper.
                    SelectionContainer { Markdown(part.md, live = live && i == parts.lastIndex, selectable = false, codeColor = p.accentText) }
                }
            } }
            // Copy, the speaker, More and the time, under a finished reply.
            if (item.id != "live") Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                MessageActions(body, md = true, "Copy", item.id, afterCopy = {
                    val speakingId = (LocalSpeakingId.current ?: com.spizganed.mtty.platform.ReadAloud.speakingId.collectAsState()).value
                    val speakingThis = speakingId == item.id
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    Box(
                        Modifier.pressScale().size(32.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = if (speakingThis) "Stop reading" else "Read aloud") {
                            com.spizganed.mtty.platform.ReadAloud.toggle(ctx, item.id, body)
                        }.semantics { contentDescription = if (speakingThis) "Stop reading" else "Read aloud" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (speakingThis) Icons.Rounded.Stop else UiIcons.Volume,
                            null,
                            Modifier.size(16.dp),
                            tint = if (speakingThis) p.accent else p.secondary,
                        )
                    }
                })
                item.ts?.let { Text(formatTime(it), style = UiTokens.caption1, color = p.secondary) }
            }
        } }
        // What the agent writes between tool calls: shown whole, in the look of a reply (plain or a bubble, Settings, Look, Replies), in dimmer text: it is not the answer.
        // With Settings, Look, Hide thinking on, it folds into one row like a tool call.
        is ChatItem.Thinking -> {
            val fold = collapseThinking ?: run {
                val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)
                rememberPref(prefs, COLLAPSE_THINKING) { it.getBoolean(COLLAPSE_THINKING, false) }
            }
            if (fold) UiThinkingStep(item, thinkingLive || item.id == "live-think", p)
            else Box(Modifier.fillMaxWidth(LocalCardWidth.current)) { Box(if (ChatLook.replyStyle == ReplyStyle.Bubble) Modifier.pillLine(p.edge, Corners.box).padding(horizontal = UiTokens.margin, vertical = 10.dp) else Modifier) {
                // Trimmed: the thinking text can end in blank lines.
                val rising = rememberRisingText()
                val text = remember(item.text) { thought(item.text) }
                SelectionContainer { Text(text, Modifier.risingText(rising, p.secondary), style = UiTokens.subhead, color = p.secondary, onTextLayout = { rising?.laidOut(it) }) }
            } }
        }
        is ChatItem.Tool -> planSteps(item)?.let { UiPlanCard(it, p) } ?: if (item.subagent) HandOverCard(item) else UiToolStep(item, p, held, skippable = skippable)
        is ChatItem.Failure -> SelectionContainer { Text(item.text, style = UiTokens.subhead, color = MaterialTheme.colorScheme.error) }
        // A system line (a recap, a finished task, a scheduled prompt): a full message, in grey text, so it reads whole.
        // A short line (a finished task) is a small grey caption, not a bubble. A recap or a long text reads whole, as below.
        // A reaction of the agent to the line comes under it.
        is ChatItem.Notice -> Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            if (item.task) HelperEndCard(item) { UiTaskNotice(item, p) }
            else if (item.text.length <= 110) Text(item.text, Modifier.padding(horizontal = 4.dp), style = UiTokens.caption1, color = p.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            else Box(Modifier.fillMaxWidth(LocalCardWidth.current)) { Box(Modifier.clip20().background(p.label.copy(alpha = 0.06f)).padding(horizontal = UiTokens.margin, vertical = 10.dp)) {
                Text(item.text, style = UiTokens.subhead, color = p.secondary)
            } }
            if (reaction != null) ReactionMark(reaction, reactionKey(item.key), p)
        }
        is ChatItem.Image -> UiUserImages(listOf(item.src), mttyd)
    }
}

/**
 * The folded thinking of the agent: a strip like a step (the label, the first line, the line count). A tap opens the whole text,
 * selectable. While the text still streams ([live]) the strip shows its last 2 lines, so the newest thought shows.
 */
@Composable
internal fun UiThinkingStep(item: ChatItem.Thinking, live: Boolean, p: UiTokens.Palette, flat: Boolean = false) {
    var open by remember(item.key) { mutableStateOf(false) }
    val text = remember(item.text) { thought(item.text) }
    val lines = remember(text) { text.lines().filter { it.isNotBlank() } }
    val peek = if (live) lines.takeLast(THINK_LIVE_LINES).joinToString("\n") else lines.firstOrNull().orEmpty()
    val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, UiMotion.settle(), label = "thinkChevron")
    StepStrip(p, open = open, flat = flat) {
        // Only the header folds the strip: the open text takes a long press to select it.
        Row(
            Modifier.foldTap(if (open) "Hide thinking" else "Show thinking") { open = !open }
                .semantics { contentDescription = if (open) "Thinking, open" else "Thinking, folded" }.stepHead(),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            StepTag("Thinking", p)
            if (!open) Text(peek, Modifier.weight(1f), style = UiTokens.footnote, color = p.secondary, minLines = if (live) THINK_LIVE_LINES else 1, maxLines = if (live) THINK_LIVE_LINES else 1, overflow = TextOverflow.Ellipsis)
            else Spacer(Modifier.weight(1f))
            Text(if (lines.size == 1) "1 line" else "${lines.size} lines", style = UiTokens.footnote, color = p.secondary, maxLines = 1)
            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(UiTokens.toolIcon).graphicsLayer { rotationZ = turn }, tint = p.secondary)
        }
        if (open) SelectionContainer {
            Text(text, Modifier.padding(horizontal = Space.md).padding(bottom = Space.md), style = UiTokens.subhead, color = p.secondary)
        }
    }
}

/** The words of a thought. Some models write their headings as Markdown: the text is plain, so the marks go. */
private fun thought(text: String) = text.replace("**", "").trim().ifBlank { "Thinking" }

/** The lines of a live thinking that a folded strip shows. */
private const val THINK_LIVE_LINES = 2

/**
 * A task notification: a background task ended, or a monitor saw an event. Its own row, not a bubble: an icon that says how
 * (green done, red failed, grey stopped, a bell for an event), the summary, and the event text in a code box.
 */
@Composable
private fun UiTaskNotice(item: ChatItem.Notice, p: UiTokens.Palette) {
    val (icon, tint, said) = when (item.status) {
        null, "" -> Triple(Icons.Rounded.Notifications, p.accent, "Event")
        "completed" -> Triple(Icons.Rounded.CheckCircle, p.green, "Done")
        "failed" -> Triple(Icons.Rounded.ErrorOutline, MaterialTheme.colorScheme.error, "Failed")
        else -> Triple(Icons.Rounded.Stop, p.secondary, "Stopped")
    }
    Row(
        Modifier.fillMaxWidth(LocalCardWidth.current).glass(Corners.row)
            .semantics(mergeDescendants = true) {}.padding(horizontal = UiTokens.gap, vertical = Space.sm),
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        Icon(icon, said, Modifier.padding(top = 2.dp).size(16.dp), tint = tint)
        Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Text(item.text, style = UiTokens.footnote, color = p.secondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
            item.event?.let {
                Text(
                    it, Modifier.clip(Corners.small).background(p.label.copy(alpha = 0.06f)).padding(horizontal = Space.sm, vertical = Space.xxs),
                    style = UiTokens.footnote.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace), color = p.label, maxLines = 6, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The reaction of the agent to a message: the emoji on a quiet tint of your bubble. It springs in once. */
@Composable
private fun ReactionMark(reaction: String, key: String, p: UiTokens.Palette) {
    val session = LocalChatSession.current
    val pop = remember(key) { ChatMotionMemory.firstPop(session, key) }
    Text(
        reaction,
        Modifier.popIn(pop, from = 0.3f).padding(horizontal = Space.sm, vertical = Space.xxs)
            .semantics { contentDescription = "Agent reacted $reaction" },
        style = UiTokens.body,
    )
}

/** Glides to the end of the list. A last row that is not on screen yet gets a glide of its own. */
private suspend fun androidx.compose.foundation.lazy.LazyListState.glideToEnd() = scroll {
    // One scroll from the start on: the jump that follows the end waits for it.
    androidx.compose.runtime.withFrameNanos { } // the new row has its place
    while (true) {
        val info = layoutInfo
        val last = info.visibleItemsInfo.lastOrNull() ?: break
        val way = (last.offset + last.size + info.afterContentPadding - info.viewportEndOffset).toFloat()
        if (way < 1f) break
        var at = 0f
        androidx.compose.animation.core.animate(0f, way, animationSpec = UiMotion.follow()) { v, _ -> at += scrollBy(v - at) }
        if (at < 1f || last.index == info.totalItemsCount - 1) break
    }
}

/** The ChatMotionMemory key of the reaction on the bubble of [rowKey]. */
private fun reactionKey(rowKey: String) = "$rowKey:reaction"

/**
 * A new row of the chat rises to its place and fades in, as the text of a sent message lifts off ([FluidText]). [end]: it grows from
 * its right edge (your message). [newest] must be true only once for a row (ChatMotionMemory.firstPop): this state goes when the row
 * leaves the screen.
 */
@Composable
private fun Modifier.rise(newest: Boolean, end: Boolean): Modifier {
    if (!newest || Motion.reduced()) return this
    val shown = remember { androidx.compose.animation.core.Animatable(0f) }
    val spec = UiMotion.rise<Float>()
    LaunchedEffect(Unit) { shown.animateTo(1f, spec) }
    return this.graphicsLayer {
        val at = shown.value
        alpha = at
        // The alpha goes to each part: a long reply needs no buffer of its whole size.
        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
        translationY = (1f - at) * UiMotion.rowRise.toPx()
        scaleX = UiMotion.ROW_SCALE + (1f - UiMotion.ROW_SCALE) * at
        scaleY = scaleX
        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(if (end) 1f else 0f, 1f)
    }
}

/** A reaction springs in from [from] with a small overshoot, only once ([newest], as in [rise]). With Reduce Motion it just appears. */
@Composable
private fun Modifier.popIn(newest: Boolean, from: Float): Modifier {
    val reduced = Motion.reduced()
    val speed = UiMotion.speed()
    val scale = remember { androidx.compose.animation.core.Animatable(if (newest && !reduced) from else 1f) }
    LaunchedEffect(Unit) { if (scale.value != 1f) scale.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 500f * speed * speed)) }
    return this.graphicsLayer { scaleX = scale.value; scaleY = scale.value; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f) }
}

private fun Modifier.clip20() = this.then(Modifier.clip(Corners.box))

/** The pictures of a message with no words, at the right, with no bubble around them. */
@Composable
private fun UiUserImages(srcs: List<String>, mttyd: Mttyd) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        UiImageRow(srcs, mttyd)
    }
}

/**
 * The images of one message. One image fits in a box of [Sizes.image] on each side and keeps its shape. Two or more are square
 * thumbnails (at least [Sizes.thumbnail]) in one row, as many as fit the width; when more are left, the last thumbnail shows "+N" for the
 * rest. A tap opens the viewer (zoom and drag), which holds every image of the chat, so the rest are a swipe away there.
 * [start]: at the left, for the images of an agent reply; else at the right.
 */
@Composable
internal fun UiImageRow(srcs: List<String>, mttyd: Mttyd, start: Boolean = false) {
    val open = LocalOpenImage.current
    val p = uiPalette()
    val corner = Corners.row
    val gap = 6.dp
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = if (start) Alignment.CenterStart else Alignment.CenterEnd) {
        val fit = ((maxWidth + gap) / (Sizes.thumbnail + gap)).toInt().coerceAtLeast(1)
        val shown = if (srcs.size > fit) srcs.take(fit) else srcs
        val rest = srcs.size - shown.size
        // A full row reaches both edges of the chat, as the cards do; two pictures stand on the same grid.
        val cell = (maxWidth - gap * (fit - 1)) / fit
        // One picture is as wide as most of the chat, whatever the screen: the loading box has the shape the picture takes,
        // so the row does not jump when the picture arrives (user, Read of an image, user bubble, reply).
        val single = maxWidth * SINGLE_IMAGE_FRACTION
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            shown.forEachIndexed { i, src ->
                val thumb = srcs.size > 1
                val more = if (i == shown.lastIndex && rest > 0) rest + 1 else 0
                val label = when { more > 0 -> "Open images, $more more"; start -> "Agent image"; else -> "Your image" }
                val tap = Modifier.clip(corner).clickable(role = Role.Button, onClickLabel = "Open image") { open(src) }.semantics { contentDescription = label }
                Box(if (thumb) Modifier.size(cell) else Modifier.sizeIn(maxWidth = single, maxHeight = single), contentAlignment = Alignment.Center) {
                    val pic = rememberPic(mttyd, src)
                    val box = if (thumb) Modifier.fillMaxSize() else picBox(mttyd, src, single)
                    when (pic) {
                        Pic.Loading -> Box((box ?: Modifier.width(single).aspectRatio(SINGLE_IMAGE_ASPECT)).clip(corner).background(p.label.copy(alpha = 0.08f)))
                        is Pic.Failed -> Text("Cannot load image", style = UiTokens.footnote, color = p.secondary)
                        is Pic.Ready -> androidx.compose.foundation.Image(
                            pic.bitmap, null, (box ?: Modifier).then(tap),
                            contentScale = if (thumb) androidx.compose.ui.layout.ContentScale.Crop else androidx.compose.ui.layout.ContentScale.Fit,
                        )
                    }
                    if (more > 0) Box(Modifier.matchParentSize().clip(corner).background(UiTokens.scrim), contentAlignment = Alignment.Center) {
                        Text("+$more", style = UiTokens.title2, color = UiTokens.onScrim)
                    }
                }
            }
        }
    }
}

/** Ours: a single picture in the chat is this share of the chat width; its loading box is this shape (width / height). */
private const val SINGLE_IMAGE_FRACTION = 0.7f
private const val SINGLE_IMAGE_ASPECT = 4f / 3f

/** Shared TTS speaking id for the active chat list, avoiding one StateFlow collector per finished reply. */
private val LocalSpeakingId = androidx.compose.runtime.compositionLocalOf<androidx.compose.runtime.State<String?>?> { null }

/** Filters hidden tool-run children, placed reaction replies, and bubble-attached images out of [items]. */
/** The place of [list] for [ChatPlaces], or null when it shows no row of the chat. */
private fun placeOf(list: androidx.compose.foundation.lazy.LazyListState, rows: List<ChatItem>, end: Boolean, by: Any): ChatPlaces.Place? =
    if (end) ChatPlaces.Place(true, by = by)
    else rows.getOrNull(list.firstVisibleItemIndex)?.let { ChatPlaces.Place(false, it.id, list.firstVisibleItemScrollOffset, by, it.key) }

/** A chat that opens at [place] (null: at its end), until it is [over]: the time is up, or the user scrolls or sends. */
private class ChatOpening(val place: ChatPlaces.Place?) {
    var over = false
    /** The list is at a [place] above the end. */
    var up = false
    private var last: List<ChatItem>? = null

    /** True once for each new list of rows while the chat opens. */
    fun takes(rows: List<ChatItem>): Boolean = !over && rows !== last.also { last = rows }
}

/** Ours: longer than mttyd takes to send a chat again. */
private const val HOLD_PLACE_MS = 2_500L

/** An offset past every row: the list stops at its end. */
private const val TO_THE_END = 1_000_000

private fun filterChatRows(
    items: List<ChatItem>,
    runs: Map<String, List<ChatItem>>,
    imageRuns: Map<String, List<String>>,
    reactions: Map<String, String>,
): List<ChatItem> {
    val hidden = runs.values.flatMap { r -> r.drop(1).map { it.key } }.toSet()
    var after: String? = null
    return items.filter { item ->
        val placed = item is ChatItem.Reply && after != null && reactions.containsKey(after) && splitReaction(item.text).let { it.first != null && it.second.isBlank() }
        if (item is ChatItem.User || item is ChatItem.Notice) after = item.key else if (item !is ChatItem.Thinking && item !is ChatItem.Tool) after = null
        !placed && item.key !in hidden && (item !is ChatItem.Image || item.key in imageRuns)
    }
}

/**
 * Returns the trailing live items ("live" / "live-think") when all live items sit at the end of [items] right after [settledSize]
 * settled items; returns null if any non-live item follows a live item (e.g. a queued message), so the caller falls back to full filtering.
 */
internal fun liveTailAtEnd(items: List<ChatItem>, settledSize: Int): List<ChatItem>? {
    val tailCount = items.size - settledSize
    if (tailCount < 0) return null
    if (tailCount == 0) return emptyList()
    for (i in settledSize until items.size) {
        val id = items[i].id
        if (id != "live" && id != "live-think") return null
        if ((items[i] as? ChatItem.Reply)?.text?.trimStart()?.startsWith("[react") == true) return null // it goes on the message of the user, not in a row
    }
    return items.subList(settledSize, items.size)
}

/** The chat without the text that streams now. The same list as before while only that text changes, so what is worked out from it stays. */
@Composable
internal fun settled(items: List<ChatItem>): List<ChatItem> {
    val memory = remember { arrayOf<List<ChatItem>>(emptyList()) }
    return remember(items) {
        val old = memory[0]
        var same = true
        var idx = 0
        for (item in items) {
            if (item.id == "live" || item.id == "live-think") continue
            if (idx >= old.size || old[idx] !== item) { same = false; break }
            idx++
        }
        if (same && idx == old.size) old
        else items.filter { it.id != "live" && it.id != "live-think" }.also { memory[0] = it }
    }
}
