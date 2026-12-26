package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PendingActions

import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** The last measured heights of the two bars of a chat: the guess of the next one. */
private object BarHeights { var top = 104.dp; var bottom = 168.dp }

/** What Go On sends to a chat that the step limit paused. */
private const val GO_ON = "Go on."

/** True while the page of the caller still slides in. Rows that come during it wait for its end ([UiChatRows]). */
internal val LocalSliding = androidx.compose.runtime.staticCompositionLocalOf<() -> Boolean> { { false } }

/**
 * The chat screen of the Glass style. The chat is the content layer on
 * solid black and runs under the glass bars. The agent writes plain text with no bubble; the user's message is a quiet bubble;
 * a tool step is a small capsule. Glass is for the bars only: the back button, the title, the permission card and the composer.
 */
@Composable
internal fun UiChat(
    mttyd: Mttyd, state: SessionScreenState, snackbar: androidx.compose.material3.SnackbarHostState? = null,
    onTerminal: () -> Unit = {}, onOpenApp: (() -> Unit)? = null, onClosed: () -> Unit = {},
    onSwitch: ((String, Boolean) -> Unit)? = null, onAccounts: (() -> Unit)? = null,
    /** A new chat starts from this one (a move to another agent, a summary): the app opens it when it shows up. */
    onStarted: () -> Unit = {},
    /** The room of the bottom bar of the app under the message box (0: no bar, as in a bubble). */
    bottomBarHeight: androidx.compose.ui.unit.Dp = 0.dp,
    /** What the chat with no name shows and starts ([newChat]). A bubble has none: its chat runs already. */
    newChat: (@Composable () -> NewChat)? = null,
) {
    val name = state.name
    // A chat before its first message: the same screen, with [NewChat] in the place of what a session gives.
    val fresh = if (name.isEmpty()) newChat?.invoke() else null
    // It stays drawn while the chat that it started fades in over it.
    val lastFresh = remember { arrayOfNulls<NewChat>(1) }
    if (fresh != null) lastFresh[0] = fresh
    traceBegin("UiChat:head")
    val p = uiPalette()
    // mttyd has one chat list: that of the attached session. Only ChatListSlot subscribes to live mttyd.chat emissions
    // so streaming tokens never recompose UiSessionTop, UiComposer, or whole-chat scans.
    val attached by mttyd.wanted.collectAsState()
    // The chat in view is read; a chat that slides out is not in view.
    SeenEffect(name.takeIf { attached == name })
    var settledRaw by remember(name) {
        mutableStateOf(
            if (attached == name) mttyd.chat.value.filter { it.id != "live" && it.id != "live-think" }
            else emptyList(),
        )
    }
    LaunchedEffect(mttyd, name, attached) {
        if (attached != name) return@LaunchedEffect
        mttyd.chat.collectLatest { incoming ->
            if (incoming.isEmpty()) kotlinx.coroutines.delay(EMPTY_HOLD_MS)
            val now = incoming.filter { it.id != "live" && it.id != "live-think" }
            val old = settledRaw
            if (now.size != old.size || now.indices.any { now[it] !== old[it] }) settledRaw = now
        }
    }
    val sessions by mttyd.sessions.collectAsState()
    val session = sessions.firstOrNull { it.name == name }
    KeepDraft(state, if (fresh != null) NEW_CHAT_DRAFT else session?.chat)
    // Select Text and Quote of a message. The picked text stays while its sheet slides out.
    var picked by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    // The state of the chat and its rows come in separate messages: the chat counts as idle after a moment, and at once when it opens idle.
    val idleNow = session != null && !session.busy && session.prompt == null
    var idle by remember(name) { mutableStateOf(idleNow) }
    LaunchedEffect(name, idleNow) { if (idleNow) kotlinx.coroutines.delay(IDLE_AFTER_MS); idle = idleNow }
    val helpersNow = session?.helpers ?: 0
    val done = remember(settledRaw, idle && idleNow, helpersNow) { stoppedCalls(settledRaw, idle && idleNow, helpersNow) }
    // [onSwitch] (the main app only; a bubble has its own row of bubbles): go to another open chat. The Boolean is true for the
    // chat before this one, so the push slides back. Shells have no chat: they are not in the order. The order is that of mttyd.
    // The tabs: every open session. A shell tab opens its terminal (the caller of onSwitch).
    val here = sessions.indexOfFirst { it.name == name }
    // The draft, the files, the scroll place and the open subagent live in the session state: a re-host keeps them.
    var subagentOpen by state::subagentOpen
    fun switchTo(target: Session) { if (target.name != name) onSwitch?.invoke(target.name, sessions.indexOf(target) < here) }
    // A move to another agent (the chat sheet): the new chat starts with this chat as its first message.
    val moveContext = androidx.compose.ui.platform.LocalContext.current
    val moveLaunch = remember { LaunchPrefs(moveContext.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)) }
    fun moveTo(harness: String, items: List<ChatItem>) {
        val s = session ?: return
        onStarted()
        mttyd.send(
            "new", "cwd" to s.path, "harness" to harness, "text" to handoffPrompt(agentLabel(s.window), items),
            *(if (moveLaunch.headlessFor(harness)) arrayOf("headless" to true) else emptyArray()),
        )
    }
    // New Chat from Here: the same agent, model, effort and permission mode, with the chat up to that message. This chat stays.
    fun startHere(id: String) {
        val s = session ?: return
        val currentItems = if (attached == name && mttyd.chat.value.isNotEmpty()) mttyd.chat.value else done
        val part = chatUpTo(currentItems, id) ?: return
        val u = mttyd.usage.value.takeIf { attached == name }
        onStarted()
        mttyd.send(
            "new", "cwd" to s.path, "harness" to s.window, "text" to handoffPrompt(agentLabel(s.window), part), "model" to u?.modelId, "effort" to u?.effort,
            *(s.mode?.let { arrayOf("mode" to it, "bypass" to (it == "bypassPermissions")) } ?: emptyArray()),
            *(if (s.headless) arrayOf("headless" to true) else emptyArray()),
        )
    }
    // One object: a static local with a new value composes the whole chat again.
    val onStartHere by androidx.compose.runtime.rememberUpdatedState<(String) -> Unit> { startHere(it) }
    val textActions = remember(state) {
        ChatTextActions(
            { picked = it; picking = true }, { state.draft = joinDraft(state.draft, quoted(it)); picking = false }, { onStartHere(it) },
            { id -> mttyd.rewind.marks.value?.takeIf { it.first == name }?.second?.get(id)?.let { mttyd.rewind.ask(name, it) } },
        )
    }
    val looking by mttyd.rewind.look.collectAsState()
    looking?.takeIf { it.session == name }?.let { l -> RewindDialog(l, { mttyd.rewind.rewind(l) }) { mttyd.rewind.look.value = null } }
    val rewound by mttyd.rewind.done.collectAsState()
    val snackScope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(rewound) {
        val r = rewound?.takeIf { it.session == name } ?: return@LaunchedEffect
        mttyd.rewind.done.value = null
        // Its own job: this effect ends with the answer.
        snackScope.launch {
            val undo = r.undo.takeIf { r.count > 0 }
            val tap = snackbar?.showSnackbar(r.error ?: "${files(r.count)} set back", actionLabel = undo?.let { "Undo" }, duration = if (undo != null) androidx.compose.material3.SnackbarDuration.Long else androidx.compose.material3.SnackbarDuration.Short)
            if (undo != null && tap == androidx.compose.material3.SnackbarResult.ActionPerformed) mttyd.rewind.undo(name, undo)
        }
    }
    // These are of the attached session: a new chat has none of them.
    val working = mttyd.working.collectAsState().value.takeIf { fresh == null }
    val list = state.uiScroll.list
    val haze = LocalGlassHaze.current
    val commands = mttyd.commands.collectAsState().value.takeIf { fresh == null }.orEmpty()
    val usage = mttyd.usage.collectAsState().value.takeIf { fresh == null }
    val models by mttyd.models.collectAsState()
    var modelOpen by remember { mutableStateOf(false) }
    // The row that the sheet opens with: "model" from the model text over the message box (a short sheet: model and effort only), none from the title.
    var modelFocus by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember(name) { mutableStateOf(false) }
    var renaming by remember(name) { mutableStateOf(false) }
    val attachments = state.attachments
    val context = androidx.compose.ui.platform.LocalContext.current
    val dictation = remember { Dictation(context) }
    androidx.compose.runtime.DisposableEffect(dictation) { onDispose { dictation.destroy() } }
    val voiceMode = remember(mttyd) { VoiceModeController(context, mttyd, dictation) }
    androidx.compose.runtime.DisposableEffect(voiceMode) { onDispose { voiceMode.destroy() } }
    val voiceState by voiceMode.state.collectAsState()
    val voicePartial by voiceMode.partial.collectAsState()
    val voiceStats by voiceMode.stats.collectAsState()
    val voiceLevel by voiceMode.player.level.collectAsState()
    val micLevel by dictation.level.collectAsState()
    val voicePerm = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) voiceMode.start() }
    val toggleVoice = {
        android.util.Log.i("doosha-voice", "toggleVoice tapped, state=${voiceMode.state.value}")
        if (voiceMode.state.value != VoiceState.OFF) voiceMode.stop()
        else if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) voiceMode.start()
        else voicePerm.launch(android.Manifest.permission.RECORD_AUDIO)
    }
    // The shells that Claude Code left in the background (the footer count; chat only names them by call id).
    var shellsOpen by remember { mutableStateOf(false) }
    var limitSheetOpen by remember(name) { mutableStateOf(false) }
    // A tap on an image opens the viewer on every image of the chat.
    var viewing by remember { mutableStateOf<String?>(null) }
    // A send pins the chat: it follows the end again (UiChatRows).
    var pinned by state.uiScroll::pinned
    // The bars float over the list. Their measured heights pad the list, so the first and last rows are not under them.
    val density = androidx.compose.ui.platform.LocalDensity.current
    // The first guess is the last measured height: a wrong guess composes the whole chat a second time while it slides in.
    var topBar by remember { mutableStateOf(BarHeights.top) }
    var bottomBar by remember { mutableStateOf(BarHeights.bottom) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { BarHeights.top = topBar; BarHeights.bottom = bottomBar } }
    val scrollScope = androidx.compose.runtime.rememberCoroutineScope()
    var usageOpen by remember { mutableStateOf(false) }
    // A send to a large chat whose prompt cache expired asks first (ColdCacheDialog). The answer holds for this expiry.
    var coldResume by remember { mutableStateOf<ColdResume?>(null) }
    var coldAsked by remember(name) { mutableStateOf<Long?>(null) }
    // The plan usage comes from mttyd's poll: ask for a fresh answer when the screen opens.
    LaunchedEffect(usageOpen) { if (usageOpen) { mttyd.send("usage-refresh"); mttyd.send("usage-history", "days" to USAGE_HISTORY_DAYS) } }

    val reducedMotion = Motion.reduced()
    // LocalOpenImage and LocalUriHandler are static locals: a new value composes all of the content again. Both stay one object.
    val openImage = remember { { src: String -> viewing = src } }
    val openHelper = remember(state) { { t: ChatItem.Tool -> state.subagentOpen = t } }
    val canSummarize = session != null && done.any { it is ChatItem.User || (it is ChatItem.Reply && it.text.isNotBlank()) }
    val summarize: (() -> Unit)? = if (canSummarize) { { moveTo(session.window, done) } } else null
    traceEnd()
    if (subagentOpen != null) CoversBottomBar()
    Box(Modifier.fillMaxSize()) {
    // A path in a reply opens the file viewer (rememberFileLinks).
    CompositionLocalProvider(LocalMttyd provides mttyd, LocalOpenImage provides openImage, LocalOpenHelper provides openHelper, androidx.compose.ui.platform.LocalUriHandler provides rememberFileLinks(mttyd, session?.path)) {
    // The keyboard shrinks the whole screen, so the height of the bars does not change while it opens.
    Box(Modifier.fillMaxSize().background(p.content).imePadding()) {
        // The helpers of this chat: native subagents and the agents of mtty-delegate.
        val delegates by mttyd.delegates.collectAsState()
        val subagents = remember(done, delegates) { sessionSubagents(done, delegates) }
        val helpers = remember(subagents, session?.window) { Helpers(session?.window, subagents) }
        val workingSubagents = remember(subagents) { subagents.count { it.working } }
        var subagentsOpen by remember(name) { mutableStateOf(false) }
        val openHelpers = { if (subagents.size == 1) subagentOpen = subagents.first().tool else subagentsOpen = true }
        // One bar and one composer for every chat: a switch slides only the list. Streaming tokens only recompose ChatListSlot.
        ChatListSlot(
            mttyd = mttyd, state = state, name = name, attached = attached,
            sessions = sessions, stoppedSettled = done, working = working,
            topBar = topBar, bottomBar = bottomBar,
            workingSubagents = workingSubagents, subagentsNotEmpty = subagents.isNotEmpty(),
            onOpenSubagents = openHelpers, helpers = helpers, textActions = textActions,
            reducedMotion = reducedMotion, fresh = { lastFresh[0]?.body?.invoke(topBar, bottomBar) },
            modifier = Modifier.fillMaxSize().let { m -> if (haze != null) m.hazeSource(haze) else m },
        )
        // Scrolled up: a button above the composer goes back to the newest message and pins the chat again.
        val canScrollForward by remember(list) { androidx.compose.runtime.derivedStateOf { list.canScrollForward } }
        AnimatedVisibility(
            !pinned && canScrollForward, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomBar + 8.dp),
            enter = fadeIn(UiMotion.fade()) + androidx.compose.animation.scaleIn(UiMotion.settle(), 0.6f),
            exit = fadeOut(UiMotion.fade()) + androidx.compose.animation.scaleOut(UiMotion.fade(), 0.6f),
        ) {
            UiIconButton(Icons.Rounded.ArrowDownward, "Back to the newest message", { pinned = true; scrollScope.launch { list.animateScrollToItem(Int.MAX_VALUE) } })
        }
        // The text that scrolls away fades under the bar and the message box.
        val topFade = remember(p.content) { Brush.verticalGradient(0f to p.content, 0.8f to p.content, 1f to p.content.copy(alpha = 0f)) }
        val bottomFade = remember(p.content) { Brush.verticalGradient(listOf(p.content.copy(alpha = 0f), p.content.copy(alpha = 0.85f))) }
        Box(Modifier.fillMaxWidth().height(topBar + UiTokens.gap).align(Alignment.TopCenter).background(topFade))
        Box(Modifier.fillMaxWidth().height(bottomBar + UiTokens.gap).align(Alignment.BottomCenter).background(bottomFade))
        // Local servers: ports of this chat and registered services that answer now. Fed settled items so streaming never re-scans.
        val localServers = rememberLocalServers(done)
        val liveServers = remember(localServers) { localServers.filter { it.running } }
        var longTick by remember { mutableStateOf(0) }
        LaunchedEffect(done, session, longTick) {
            val at = nextLongToolAt(done, session) ?: return@LaunchedEffect
            kotlinx.coroutines.delay((at - System.currentTimeMillis()).coerceAtLeast(0L))
            longTick++
        }
        val shells = remember(done, session, longTick) { backgroundTasks(done, session) }
        var serversOpen by remember { mutableStateOf(false) }
        val serversContext = androidx.compose.ui.platform.LocalContext.current
        // The top: the sessions button, the title in a glass capsule, the buttons. The terminal draws the same bar (UiSessionTop).
        run {
            // The title of the chat, then the agent mark and the folder. The model and the effort are in the chip over the message
            // box, where they change. The state of the chat comes before the folder, in its colour.
            val status = session?.let { chatStatus(it, false) } ?: ChatStatus.Idle
            traceBegin("UiChat:top")
            UiSessionTop(
                title = if (fresh != null) "New Chat" else chatTitle(session?.title),
                sub = fresh?.folder ?: chatSubtitle(folderName(session?.path), session?.let { statusWords(it, status) }),
                subColor = statusColor(status), brand = if (fresh != null) fresh.brand else brandOfHarness(session?.window ?: ""),
                titleLabel = if (fresh != null) "Change folder" else "Chat options", onTitle = fresh?.onFolder ?: { modelFocus = null; modelOpen = true },
                tabs = sessions, current = name, onTab = if (onSwitch != null) ::switchTo else null, active = fresh != null || attached == name,
                // A bubble window floats under the system's own frame: no status bar inset there (onSwitch is null in a bubble).
                modifier = Modifier.onSizeChanged { topBar = with(density) { it.height.toDp() } }.then(if (onSwitch != null) Modifier.statusBarsPadding() else Modifier),
            ) {
                // A bubble: the cat opens the app on this chat, before the usage ring (the user asked). Then the usage ring, then
                // More: the actions with no button of their own.
                if (onOpenApp != null) UiOpenAppButton(onOpenApp)
                if (fresh == null) UiUsageButton(usage, onClick = { usageOpen = true })
                if (fresh == null) Box {
                    UiIconButton(Icons.Rounded.MoreVert, "More", { menuOpen = true })
                    // A green dot: a server of this chat answers now.
                    if (liveServers.isNotEmpty()) Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(Space.sm).clip(androidx.compose.foundation.shape.CircleShape).background(p.green))
                    UiDropdownMenu(menuOpen, { menuOpen = false }) {
                        val pick = { go: () -> Unit -> { menuOpen = false; go() } }
                        val app = context.applicationContext as App
                        val pins by app.pins.keys.collectAsState()
                        Text(chatTitle(session?.title), Modifier.widthIn(max = UiTokens.menuTitle).padding(horizontal = UiTokens.chatMargin, vertical = Space.sm), style = UiTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (session != null) UiMenuItem(if (Pins.of(session) in pins) "Unpin" else "Pin", Icons.Rounded.PushPin, onClick = pick { app.pins.toggle(Pins.of(session)) })
                        if (session?.chat != null) UiMenuItem("Rename", UiIcons.Pen, onClick = pick { renaming = true })
                        if (localServers.isNotEmpty()) UiMenuItem("Servers", UiIcons.Servers, trailing = { Text("${liveServers.size}", style = UiTokens.subhead, color = if (liveServers.isEmpty()) p.secondary else p.green) }, onClick = pick { serversOpen = true })
                        if (session != null && canOpenTerminal(session)) UiMenuItem("Terminal Here", UiIcons.Terminal, onClick = pick(onTerminal))
                        summarize?.let { UiMenuItem("Summarize into New Chat", Icons.Rounded.AutoAwesome, onClick = pick(it)) }
                        UiMenuItem("Agent and Account", UiIcons.Helper, onClick = pick { modelFocus = null; modelOpen = true })
                        Box(Modifier.fillMaxWidth().padding(horizontal = UiTokens.chatMargin, vertical = Space.xs).height(UiTokens.hairline).background(p.separator))
                        UiMenuItem("Put to Sleep", UiIcons.Sleep, onClick = pick { mttyd.kill(name); onClosed() })
                    }
                }
                else LocalSessionNav.current?.let { nav -> UiIconButton(UiIcons.Terminal, "New terminal", { nav.newShell() }) }
            }
            traceEnd()
        }
        AnimatedVisibility(
            subagents.isNotEmpty(), Modifier.align(Alignment.TopEnd).padding(top = topBar, end = UiTokens.margin),
            enter = fadeIn(UiMotion.fade()) + androidx.compose.animation.scaleIn(UiMotion.settle(), 0.6f), exit = fadeOut(UiMotion.fade()) + androidx.compose.animation.scaleOut(UiMotion.fade(), 0.6f),
        ) {
            val first = subagents.firstOrNull() ?: return@AnimatedVisibility
            Box(
                Modifier.pressScale().size(UiTokens.hit).clip(androidx.compose.foundation.shape.CircleShape).background(p.menu)
                    .clickable(role = Role.Button, onClick = openHelpers)
                    .semantics { contentDescription = if (workingSubagents > 0) "Helpers: $workingSubagents working" else "Helpers: ${subagents.size} done" },
                contentAlignment = Alignment.Center,
            ) { StatusRing(helperStatus(first), UiTokens.hit) { SubagentMark(first.tool.harness, p.label, UiTokens.compactMark) } }
            if (subagents.size > 1) Box(Modifier.size(UiTokens.hit)) { UiCountBadge(if (workingSubagents > 0) workingSubagents else subagents.size) }
        }
        if (renaming && session?.chat != null) RenameDialog(session.title, { mttyd.rename(session.chat, it) }) { renaming = false }
        if (serversOpen) LocalServersDialog(localServers, onKeep = { s -> pinned = true; keepRequest(s.port).let { mttyd.sendMessage(it, emptyList(), it) } }) { serversOpen = false }
        // One subagent opens at once; with more, a small glass list showing working/done state.
        if (subagentsOpen) SubagentsDialog(subagents, onPick = { subagentOpen = it }) { subagentsOpen = false }
        // The bottom: the permission card (when the agent asks) over the composer. Both are glass: they are controls.
        traceBegin("UiChat:bottom")
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { bottomBar = with(density) { it.height.toDp() } }
                .navigationBarsPadding()
                .padding(bottom = bottomBarHeight).padding(horizontal = UiTokens.margin, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(UiTokens.gap),
        ) {
            // The sign-in of the agent (the Claude Code login screen, or an ACP agent over ACP): the sign-in sheet opens by itself.
            ChatSignInSheet(mttyd, session)
            // A newer agent (chat only: the terminal asks on its own screen). Update runs the install of the agent; the
            // chat goes on with the old version until it starts again. Not Now hides it until the next version.
            val update = session?.update
            var updateHidden by remember(update?.version) { mutableStateOf(false) }
            val agents by mttyd.agentSetup.agents.collectAsState()
            val updating = update != null && agents.firstOrNull { it.id == update.agent }?.busy != null
            // No internet: the agents that use a cloud service cannot reach it. Without this line the chat only waits.
            val online by (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).network.online.collectAsState()
            val cardShape = RoundedCornerShape(UiTokens.groupRadius)
            val cardBorder = p.edge
            UiReveal(!online) {
                Row(Modifier.fillMaxWidth().clip(cardShape).background(p.group, cardShape).border(1.dp, cardBorder, cardShape).padding(UiTokens.margin), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                    Icon(Icons.Rounded.CloudOff, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                    Text("No internet. Agents that use a cloud service wait until the phone is online again.", style = UiTokens.footnote, color = p.label)
                }
            }
            // The last update stays drawn while the banner closes (the update is gone, or Not Now).
            var shownUpdate by remember { mutableStateOf(update) }
            if (update != null) shownUpdate = update
            UiReveal(update != null && !updateHidden) { shownUpdate?.let { update -> Column(Modifier.fillMaxWidth().clip(cardShape).background(p.group, cardShape).border(1.dp, cardBorder, cardShape).padding(UiTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${update.name} ${update.version} Is Ready", style = UiTokens.headline, color = p.label)
                Text(
                    if (updating) "Updating. The next chat uses the new version." else "This chat runs ${update.have}. The update applies to the next chat.",
                    style = UiTokens.footnote, color = p.secondary,
                )
                if (!updating) Row(horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                    UiButton("Update", Modifier.weight(1f), prominent = true) { mttyd.agentSetup.install(update.agent) }
                    UiButton("Not Now", Modifier.weight(1f)) { updateHidden = true }
                }
            } } }
            // The step limit stopped the turn: Go On sends a message, and a tap counts once.
            val paused = session?.paused ?: 0
            var wentOn by remember(name, paused) { mutableStateOf(false) }
            var shownPaused by remember { mutableStateOf(paused) }
            if (paused > 0) shownPaused = paused
            UiReveal(paused > 0 && session?.busy != true && !wentOn) {
                Row(Modifier.fillMaxWidth().clip(cardShape).background(p.group, cardShape).border(1.dp, cardBorder, cardShape).padding(UiTokens.margin), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                    Text("Paused after $shownPaused steps", Modifier.weight(1f), style = UiTokens.subhead, color = p.label)
                    UiButton("Go On", prominent = true, small = true) { wentOn = true; pinned = true; mttyd.sendMessage(GO_ON, emptyList(), GO_ON) }
                }
            }
            // The card keeps its last content while it slides out.
            var lastPrompt by remember { mutableStateOf<Prompt?>(null) }
            if (session?.prompt != null) lastPrompt = session.prompt
            AnimatedVisibility(
                session?.prompt != null,
                enter = slideInVertically(UiMotion.settle()) { it / 2 } + fadeIn(UiMotion.fade()),
                exit = slideOutVertically(UiMotion.fade(Motion.SCREEN)) { it / 2 } + fadeOut(UiMotion.fade()),
            ) { lastPrompt?.let { PermissionCard(it, mttyd, agentLabel(session?.window.orEmpty()), onTerminal) } }
            // The status pills (usage limit, background shells) sit above the composer in a flat strip matching the banners.
            val limit = session?.limit
            val showLimit = limit != null && session.busy != true
            val pillShape = Corners.pill
            val pill = Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.chip).clip(pillShape).background(p.group, pillShape).border(1.dp, cardBorder, pillShape)
            val warn = p.accent
            val limitPill = Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.chip).clip(pillShape)
                .background(p.group, pillShape).background(warn.copy(alpha = 0.10f), pillShape)
                .border(1.dp, warn.copy(alpha = 0.38f), pillShape)
            UiReveal(voiceState != VoiceState.OFF) {
                val lvl = if (voiceState == VoiceState.SPEAKING) voiceLevel else micLevel
                val orbColor = when (voiceState) {
                    VoiceState.LISTENING -> p.accent
                    VoiceState.SPEAKING -> androidx.compose.ui.graphics.Color(0xFFFF6B9D)
                    else -> p.secondary
                }
                val label = when (voiceState) {
                    VoiceState.LOADING -> "Loading Doosha 48 kHz…"
                    VoiceState.LISTENING -> if (voicePartial.isNotBlank()) voicePartial else "Listening…"
                    VoiceState.THINKING -> "Thinking…"
                    VoiceState.SPEAKING -> "Speaking · 48 kHz (talk to interrupt)"
                    VoiceState.OFF -> ""
                }
                val meta = buildList {
                    if (voiceStats.llmMs > 0) add("LLM ${voiceStats.llmMs}ms")
                    if (voiceStats.ttsMs > 0) add("Doosha ${voiceStats.ttsMs}ms")
                    if (voiceStats.note.isNotBlank()) add(voiceStats.note)
                }.joinToString(" · ")
                Row(
                    Modifier.fillMaxWidth().clip(cardShape).background(p.group, cardShape).border(1.dp, orbColor.copy(alpha = 0.5f), cardShape).padding(horizontal = Space.md, vertical = Space.sm),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm),
                ) {
                    Box(Modifier.size((14 + (lvl * 10f).toInt()).dp).clip(Corners.pill).background(orbColor))
                    Column(Modifier.weight(1f)) {
                        Text(label, style = UiTokens.subhead, color = p.label, maxLines = 2)
                        if (meta.isNotBlank()) Text(meta, style = UiTokens.footnote, color = p.secondary, maxLines = 1)
                    }
                    if (voiceState == VoiceState.SPEAKING || voiceState == VoiceState.THINKING) {
                        UiButton("Interrupt", small = true) { voiceMode.interrupt() }
                    }
                    UiButton("End", small = true) { voiceMode.stop() }
                }
            }
            if (fresh != null) fresh.pills() else UiReveal(true) {
                Row(Modifier.horizontalScroll(rememberScrollState()).animateContentSize(UiMotion.settle()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        pill.clickable(role = Role.Button, onClickLabel = "Toggle Doosha voice mode") { toggleVoice() }.padding(horizontal = Space.md),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        Icon(Icons.Rounded.GraphicEq, null, Modifier.size(16.dp), tint = if (voiceState != VoiceState.OFF) androidx.compose.ui.graphics.Color(0xFFFF6B9D) else p.label)
                        Text(if (voiceState != VoiceState.OFF) "Voice On" else "Voice Mode", style = UiTokens.footnote, color = p.label, maxLines = 1)
                    }
                    if (showLimit) limit?.let { l ->
                        Row(
                            limitPill.clickable(role = Role.Button, onClickLabel = "Usage limit options") { limitSheetOpen = true }.padding(horizontal = Space.md),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
                        ) {
                            Icon(UiIcons.Clock, null, Modifier.size(16.dp), tint = warn)
                            UiLimitPillText(l, p)
                            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(16.dp), tint = p.secondary)
                        }
                    }
                    if (shells.isNotEmpty()) Row(
                        pill.clickable(role = Role.Button, onClickLabel = "Show the background tasks") { shellsOpen = true }.padding(horizontal = Space.md),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        val kinds = shells.map { taskIcon(it) }.distinct()
                        Icon(kinds.singleOrNull() ?: Icons.Rounded.PendingActions, null, Modifier.size(16.dp), tint = p.label)
                        val countLabel = if (shells.all { isMonitorTool(it) }) "${shells.size} monitors" else "${shells.size} tasks"
                        Text(if (shells.size == 1) taskTitle(shells.first()).take(SESSION_TAB_MAX) else countLabel, style = UiTokens.footnote, color = p.label, maxLines = 1)
                        // One task: its timer next to its name (how long it runs, or when a scheduled job runs next). With more,
                        // the count alone keeps the pill short; the sheet has the timer of each.
                        if (shells.size == 1) UiTaskClock(shells.first(), p)
                    }
                }
            }
            UiComposer(
                mttyd = mttyd, state = state, session = session, working = working,
                commands = commands, usage = usage, models = models, dictation = dictation, p = p,
                fresh = fresh?.box,
                onOpenModel = fresh?.onModel ?: { modelFocus = "model"; modelOpen = true },
                onOpenImage = { viewing = it },
                onSent = { pinned = true },
                beforeSend = { text, files, send ->
                    val cold = coldCacheTokens(usage, System.currentTimeMillis() / 1000)
                    if (cold != null && usage?.cache?.expiresAt != coldAsked) coldResume = ColdResume(cold, text, files, send) else send()
                },
            )
        }
        // The errors of the agent show over the composer.
        snackbar?.let { UiSnackbarHost(it, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomBar)) }
        fresh?.sheets?.invoke()
        subagentOpen?.let { t -> SubagentScreen(t) { subagentOpen = null } }
        coldResume?.let { c ->
            ColdCacheDialog(
                c.tokens,
                onFresh = {
                    coldResume = null
                    val s = session ?: return@ColdCacheDialog
                    val text = (listOf(c.text) + c.files.map { "@$it" }).filter { it.isNotBlank() }.joinToString(" ")
                    onStarted()
                    mttyd.send("new", "cwd" to s.path, "harness" to s.window, "text" to text, *(if (moveLaunch.headlessFor(s.window)) arrayOf("headless" to true) else emptyArray()))
                    state.draft = ""; attachments.clear()
                },
                onResume = { coldAsked = usage?.cache?.expiresAt; coldResume = null; c.send() },
                onDismiss = { coldResume = null },
            )
        }
        LaunchedEffect(session?.limit == null) { if (session?.limit == null) limitSheetOpen = false }
        UiSheet(limitSheetOpen && session?.limit != null, onDismiss = { limitSheetOpen = false }) { _ ->
            val s = session ?: return@UiSheet
            val l = s.limit ?: return@UiSheet
            LimitSheet(l, s, mttyd) { limitSheetOpen = false }
        }
        UiSheet(picking, onDismiss = { picking = false }) { _ -> PickTextSheet(picked, textActions.quote) }
        UiSheet(shellsOpen, onDismiss = { shellsOpen = false }) { _ -> UiShells(shells) }
        UiSheet(modelOpen, onDismiss = { modelOpen = false }) { _ ->
            UiModels(
                mttyd, session?.window.orEmpty(), usage, modelsFor(models, session?.window), sessionEfforts(session?.window, session?.caps, usage?.modelId, models), session?.mode,
                onAccounts = onAccounts?.let { go -> { modelOpen = false; go() } },
                session = session,
                agents = mttyd.agentSetup.agents.collectAsState().value, onMove = { h -> modelOpen = false; moveTo(h, done) },
                focus = modelFocus,
                onRestart = session?.takeIf { !it.external && shellBroken(done) }?.let { s -> s.chat?.let { chat ->
                    { modelOpen = false; restartAgent(context.applicationContext as App, mttyd, s, chat) }
                } },
            ) { modelOpen = false }
        }
        // The usage lies over the chat, as every quick look: the chat stays where it is.
        UiSheet(usageOpen, onDismiss = { usageOpen = false }) { _ ->
            UiUsage(
                usage, session?.title?.ifBlank { null } ?: name, window = session?.window,
                history = mttyd.usageHistory.collectAsState().value,
                sheet = true,
            )
        }
        traceEnd()
    }
    viewing?.let { src ->
        // A queued picture is in neither list: the viewer adds it.
        val sources = (imageSources(done) + attachments.filter { GLASS_IMAGE.containsMatchIn(it) } + src).distinct()
        ImageViewer(sources, sources.indexOf(src)) { viewing = null }
    }
    }
    }
}

/**
 * Isolated message-list slot for [UiChat]: collects live [Mttyd.chat] emissions here so streaming tokens only recompose
 * the message list, never [UiSessionTop] or [UiComposer]. Merges the live streaming tail onto [stoppedSettled].
 */
@Composable
private fun ChatListSlot(
    mttyd: Mttyd, state: SessionScreenState, name: String, attached: String?,
    sessions: List<Session>, stoppedSettled: List<ChatItem>, working: com.spizganed.mtty.daemon.Working?,
    topBar: androidx.compose.ui.unit.Dp, bottomBar: androidx.compose.ui.unit.Dp,
    workingSubagents: Int, subagentsNotEmpty: Boolean, onOpenSubagents: () -> Unit,
    helpers: Helpers, textActions: ChatTextActions, reducedMotion: Boolean,
    /** The rows of the chat with no name ([NewChat.body]). */
    fresh: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val live by mttyd.chat.collectAsState()
    var kept by remember(name) { mutableStateOf(live) }
    if (attached == name) SideEffect { kept = live }
    val rows = androidx.compose.runtime.key(name) { steadyItems(if (attached == name) live else kept) }
    val items = remember(rows, stoppedSettled) {
        val settledCount = rows.count { it.id != "live" && it.id != "live-think" }
        if (settledCount != stoppedSettled.size) rows
        else {
            val liveTail = rows.filter { it.id == "live" || it.id == "live-think" }
            if (liveTail.isEmpty()) stoppedSettled else stoppedSettled + liveTail
        }
    }
    val order = sessions.map { it.name }
    val menu = LocalSideMenu.current
    androidx.compose.animation.AnimatedContent(
        state, modifier,
        transitionSpec = {
            // The page comes back from the menu with the new chat on it: one motion. A new chat turns into its chat in place.
            if (menu?.shown == true) androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
            else if (initialState.name.isEmpty() || targetState.name.isEmpty()) UiMotion.morph()
            else UiMotion.switch(order.indexOf(targetState.name) >= order.indexOf(initialState.name), reducedMotion)
        },
        contentKey = { it.name }, label = "chatSwitch",
    ) { shown ->
        if (shown.name.isEmpty()) { fresh(); return@AnimatedContent }
        val shownSession = sessions.firstOrNull { it.name == shown.name }
        val outer = LocalSliding.current
        val sliding = remember(outer) { { outer() || transition.currentState == androidx.compose.animation.EnterExitState.PreEnter } }
        CompositionLocalProvider(LocalHelpers provides helpers, LocalSliding provides sliding, LocalChatText provides textActions) {
            UiChatRows(
                mttyd, shown, attached, items, current = attached == shown.name && shown.name == name,
                working.takeIf { attached == shown.name }, shownSession?.busy == true,
                topBar, bottomBar, shownSession?.window,
                pendingApproval = shownSession?.prompt != null,
                workingSubagents = if (attached == shown.name) workingSubagents else 0,
                onOpenSubagents = onOpenSubagents.takeIf { attached == shown.name && subagentsNotEmpty },
            )
        }
    }
}

/**
 * The timer of one background task ([taskClock]). The 1 s tick recomposes only this text. Its height is one footnote line, so a
 * tick never changes the height of the composer column (bottomBar) and never moves the chat list.
 */
@Composable
internal fun UiTaskClock(task: ChatItem.Tool, p: UiTokens.Palette) {
    val now by rememberNow(true)
    val line = with(androidx.compose.ui.platform.LocalDensity.current) { UiTokens.footnote.lineHeight.toDp() }
    taskClock(task, now * 1000)?.let { Text(it, Modifier.height(line), style = UiTokens.footnote.copy(fontFeatureSettings = "tnum"), color = p.secondary, maxLines = 1) }
}

/** Live status text inside the compact usage-limit pill above the composer. */
@Composable
private fun UiLimitPillText(limit: UsageLimit, p: UiTokens.Palette) {
    val at = limit.at ?: limit.resetsAt
    val now by rememberNow(limit.wait && at != null)
    val text = when {
        limit.wait && at != null -> {
            val left = at - now
            val short = if (left in 1 until 3600) limitCountdown(at, now) else null
            if (limit.willHandOff) {
                if (short != null) "Limit · new chat in $short" else "Limit · new chat at ${limitTime(at)}"
            } else {
                if (short != null) "Limit · resumes in $short" else "Limit · resumes at ${limitTime(at)}"
            }
        }
        limit.wait -> if (limit.willHandOff) "Limit · new chat" else "Limit · auto-resume"
        limit.resetsAt != null -> "Limit until ${limitTime(limit.resetsAt)} · paused"
        else -> "Usage limit · paused"
    }
    Text(text, style = UiTokens.footnote.copy(fontFeatureSettings = "tnum"), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Gives a chat a name of the user. An empty field brings the title of the agent back. */
@Composable
private fun RenameDialog(title: String, onName: (String) -> Unit, onClose: () -> Unit) {
    var name by remember { mutableStateOf(title) }
    UiAlert(
        onDismiss = onClose, title = { Text("Rename Chat") },
        text = { UiField(name, { name = it.take(120) }, Modifier.fillMaxWidth(), placeholder = { Text("Name from the agent") }, singleLine = true) },
        confirm = { UiAlertButton("Save", main = true) { onName(name); onClose() } }, dismiss = { UiAlertButton("Cancel", onClick = onClose) },
    )
}

/** The cat button of a bubble: it opens the app on this session. The Glass chat and the Glass terminal bar show it. */
@Composable
internal fun UiOpenAppButton(onOpenApp: () -> Unit) {
    val p = uiPalette()
    val shape = RoundedCornerShape(UiTokens.buttonRadius)
    Box(
        Modifier.pressScale().size(UiTokens.hit).clip(shape)
            .clickable(role = Role.Button, onClickLabel = "Open mtty", onClick = onOpenApp)
            .semantics { contentDescription = "Open mtty" },
        contentAlignment = Alignment.Center,
    ) { LogoHead(20, p.label) }
}

/** The colors of the Glass style for the current system look. */
@Composable
internal fun uiPalette() = uiPaletteOf()
