package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.PushPin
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
            val old = settledRaw
            var same = true
            var idx = 0
            for (item in incoming) {
                if (item.id == "live" || item.id == "live-think") continue
                if (idx >= old.size || old[idx] !== item) { same = false; break }
                idx++
            }
            if (!same || idx != old.size) {
                settledRaw = incoming.filter { it.id != "live" && it.id != "live-think" }
            }
        }
    }
    val sessions by mttyd.sessions.collectAsState()
    val session = sessions.firstOrNull { it.name == name }
    KeepDraft(state, if (fresh != null) NEW_CHAT_DRAFT else session?.chat)
    // Select Text and Quote of a message. The picked text stays while its dialog slides out.
    var picked by remember(name) { mutableStateOf("") }
    var picking by remember(name) { mutableStateOf(false) }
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
    // A move to another agent (the chat dialog): the new chat starts with this chat as its first message.
    val moveContext = androidx.compose.ui.platform.LocalContext.current
    val moveLaunch = remember { LaunchPrefs(moveContext.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)) }
    fun moveTo(harness: String, items: List<ChatItem>) {
        val s = session ?: return
        onStarted()
        mttyd.send(
            "new", "cwd" to s.path, "text" to handoffPrompt(agentLabel(s.window), items), *moveLaunch.startAs(mttyd, harness),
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
    val onRunAgain by androidx.compose.runtime.rememberUpdatedState<(String) -> Unit> { cmd ->
        state.uiScroll.pinned = true
        val msg = runAgainPrompt(cmd)
        mttyd.sendMessage(msg, emptyList(), msg)
    }
    val textActions = remember(state) {
        ChatTextActions(
            { picked = it; picking = true }, { state.draft = joinDraft(state.draft, quoted(it)); picking = false }, { onStartHere(it) },
            { id -> mttyd.rewind.ask(name, id) },
            runAgain = { onRunAgain(it) },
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
    val commands = mttyd.commands.collectAsState().value.takeIf { fresh == null }.orEmpty()
    val usage = mttyd.usage.collectAsState().value.takeIf { fresh == null }
    val models by mttyd.models.collectAsState()
    var modelOpen by remember(name) { mutableStateOf(false) }
    var menuOpen by remember(name) { mutableStateOf(false) }
    var renaming by remember(name) { mutableStateOf(false) }
    val attachments = state.attachments
    val context = androidx.compose.ui.platform.LocalContext.current
    val dictation = remember { Dictation(context) }
    val dictating by dictation.listening.collectAsState()
    androidx.compose.runtime.DisposableEffect(dictation) { onDispose { dictation.destroy() } }
    val voice = remember(mttyd) { com.spizganed.mtty.platform.VoiceMode(context, mttyd) }
    androidx.compose.runtime.DisposableEffect(voice) { onDispose { voice.destroy() } }
    // The screen left the front (Home, a folded bubble, the screen off): the microphone closes. A permission dialog only pauses the screen.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { voice.stop(); dictation.destroy() }
    val voiceState by voice.state.collectAsState()
    val talking = voiceState != VoiceState.OFF && fresh == null
    // It belongs to one chat: another chat on screen ends it.
    androidx.compose.runtime.DisposableEffect(voice, name) { onDispose { voice.stop() } }
    // The screen stays on while the user talks with the agent.
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(talking || dictating) { view.keepScreenOn = talking || dictating; onDispose { view.keepScreenOn = false } }
    val askVoice = rememberPermissionAsk(android.Manifest.permission.RECORD_AUDIO) { ok ->
        if (ok) voice.start(name) else android.widget.Toast.makeText(context, "Voice mode needs the microphone permission.", android.widget.Toast.LENGTH_SHORT).show()
    }
    val startVoice = {
        dictation.destroy()
        if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) voice.start(name) else askVoice()
    }
    // Voice mode from a new chat: the chat starts with no message, then the voice starts in it.
    LaunchedEffect(name, session?.ready) { if (fresh == null && session?.ready == true && VoiceFirst.take()) startVoice() }
    // Voice on the home screen widget: the new chat starts as with the voice button here, when its folder and agent have settled. Words that wait in the message box stay for the user.
    val voiceWanted by VoiceFirst.wanted.collectAsState()
    val freshBox by androidx.compose.runtime.rememberUpdatedState(fresh?.box)
    LaunchedEffect(voiceWanted, fresh?.box?.ready) {
        if (voiceWanted == 0L || fresh?.box?.ready != true) return@LaunchedEffect
        kotlinx.coroutines.delay(300)
        val box = freshBox?.takeIf { it.ready } ?: return@LaunchedEffect
        if (VoiceFirst.takeWanted() && state.draft.isBlank() && attachments.isEmpty()) { VoiceFirst.ask(); box.start() }
    }
    // The shells that Claude Code left in the background (the footer count; chat only names them by call id).
    var shellsOpen by remember(name) { mutableStateOf(false) }
    var limitSheetOpen by remember(name) { mutableStateOf(false) }
    // A tap on an image opens the viewer on every image of the chat.
    // One state for all chats: [openImage] keeps it, so with a state for each chat a tap after a switch opened nothing.
    var viewing by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(name) { viewing = null }
    // A send pins the chat: it follows the end again (UiChatRows).
    var pinned by state.uiScroll::pinned
    SideEffect { voice.onSent = { pinned = true } }
    // The bars float over the list. Their measured heights pad the list, so the first and last rows are not under them.
    val density = androidx.compose.ui.platform.LocalDensity.current
    // The first guess is the last measured height: a wrong guess composes the whole chat a second time while it slides in.
    var topBar by remember { mutableStateOf(BarHeights.top) }
    var bottomBar by remember { mutableStateOf(BarHeights.bottom) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { BarHeights.top = topBar; BarHeights.bottom = bottomBar } }
    val scrollScope = androidx.compose.runtime.rememberCoroutineScope()
    var usageOpen by remember(name) { mutableStateOf(false) }
    // A send to a large chat whose prompt cache expired asks first (ColdCacheDialog). The answer holds for this expiry.
    var coldResume by remember(name) { mutableStateOf<ColdResume?>(null) }
    var coldAsked by remember(name) { mutableStateOf<Long?>(null) }
    // The plan usage comes from mttyd's poll: ask for a fresh answer when the screen opens.
    LaunchedEffect(usageOpen) { if (usageOpen) { mttyd.send("usage-refresh") } }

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
    CompositionLocalProvider(LocalDialogSpots provides remember { DialogSpots() }, LocalMttyd provides mttyd, LocalOpenImage provides openImage, LocalOpenHelper provides openHelper, androidx.compose.ui.platform.LocalUriHandler provides rememberFileLinks(mttyd, session?.path)) {
    // The keyboard shrinks the whole screen, so the height of the bars does not change while it opens.
    Box(Modifier.fillMaxSize().background(p.content).imePadding()) {
        // The helpers of this chat: native subagents and the agents of mtty-delegate.
        val delegates by mttyd.delegates.collectAsState()
        val waitingTools = remember(session?.waitingHelpers) { session?.waitingHelpers.orEmpty().toSet() }
        val runningTools = remember(session?.runningHelpers) { session?.runningHelpers.orEmpty().toSet() }
        val subagents = remember(done, delegates, session?.window, waitingTools, runningTools) {
            sessionSubagents(done, delegates, session?.window, waitingTools, runningTools)
        }
        val helpers = remember(subagents, session?.window, done) { Helpers(session?.window, subagents, done) }
        val workingSubagents = remember(subagents) { subagents.count { it.working } }
        var subagentsOpen by remember(name) { mutableStateOf(false) }
        val openHelpers = { if (subagents.size == 1 && !subagents.first().gone) subagentOpen = subagents.first().tool else subagentsOpen = true }
        // One bar and one composer for every chat: a switch slides only the list. Streaming tokens only recompose ChatListSlot.
        ChatListSlot(
            mttyd = mttyd, state = state, name = name, attached = attached,
            sessions = sessions, stoppedSettled = done, working = working,
            topBar = topBar, bottomBar = bottomBar,
            workingSubagents = workingSubagents, subagentsNotEmpty = subagents.isNotEmpty(),
            onOpenSubagents = openHelpers, helpers = helpers, textActions = textActions,
            reducedMotion = reducedMotion, fresh = { lastFresh[0]?.body?.invoke(topBar, bottomBar) },
            onStarted = onStarted,
        )
        // Scrolled up: a button above the composer goes back to the newest message and pins the chat again.
        val canScrollForward by remember(list) { androidx.compose.runtime.derivedStateOf { list.canScrollForward } }
        ScrollToNewest(!pinned && canScrollForward, bottomBar) { pinned = true; scrollScope.launch { list.animateScrollToItem(Int.MAX_VALUE) } }
        ChatEdges(topBar, bottomBar)
        // Under the message box is the bottom bar: no text of the chat shows between them.
        if (bottomBarHeight > 0.dp) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsBottomHeight(WindowInsets.navigationBars.add(WindowInsets(bottom = bottomBarHeight + 6.dp))).background(p.content))
        // Local servers: ports of this chat and registered services that answer now. Fed settled items so streaming never re-scans.
        val localServers = rememberLocalServers(done)
        val liveServers = remember(localServers) { localServers.filter { it.running } }
        var longTick by remember { mutableStateOf(0) }
        LaunchedEffect(done, longTick) {
            val at = nextWakeupAt(done) ?: return@LaunchedEffect
            kotlinx.coroutines.delay((at - System.currentTimeMillis()).coerceAtLeast(0L))
            longTick++
        }
        val shells = remember(done, session, longTick) { backgroundTasks(done, session) }
        var serversOpen by remember(name) { mutableStateOf(false) }
        val serversContext = androidx.compose.ui.platform.LocalContext.current
        // The top: the sessions button, the title in a glass capsule, the buttons. The terminal draws the same bar (UiSessionTop).
        run {
            // The title of the chat, then the icon of the project and the folder. The agent, the model and the effort are in the chip over the message
            // box, where they change. The state of the chat comes before the folder, in its colour.
            val status = session?.let { chatStatus(it, false) } ?: ChatStatus.Idle
            traceBegin("UiChat:top")
            val strip = onSwitch != null && sessions.any { it.name != name } && rememberPref(remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }, SwitchWays.STRIP) { SwitchWays.on(it, SwitchWays.STRIP) }
            // A bubble window floats under the system's own frame: no status bar inset there (onSwitch is null in a bubble).
            Column(Modifier.onSizeChanged { topBar = with(density) { it.height.toDp() } }.then(if (onSwitch != null) Modifier.statusBarsPadding() else Modifier)) {
            UiSessionTop(
                title = if (fresh != null) "New Chat" else chatTitle(session?.title),
                sub = fresh?.folder ?: chatSubtitle(folderName(session?.path), session?.let { statusWords(it, status) }),
                subColor = statusColor(status),
                titleLabel = if (fresh != null) "Change folder" else "Chat options", onTitle = fresh?.onFolder ?: { menuOpen = true },
                // Everything to do with this chat. The model, the effort and another agent are in the dialog at the message box.
                menu = {
                    UiDropdownMenu(menuOpen, { menuOpen = false }) {
                        val pick = { go: () -> Unit -> { menuOpen = false; go() } }
                        val app = context.applicationContext as App
                        val pins by app.pins.keys.collectAsState()
                        val accounts by mttyd.accountSetup.claudeAccounts.collectAsState()
                        val claude = session?.window?.let { it == "claude" || it.startsWith("claude_") } == true
                        if (claude) LaunchedEffect(Unit) { mttyd.accountSetup.refreshClaude() }
                        // The commands of the agent no longer start: a restart fixes that and keeps the chat.
                        session?.takeIf { !it.external && shellBroken(done) }?.let { s -> s.chat?.let { chat -> UiMenuItem("Restart Agent", Icons.Rounded.Refresh, onClick = pick { restartAgent(app, mttyd, s, chat) }) } }
                        if (session != null) UiMenuItem(if (Pins.of(session) in pins) "Unpin" else "Pin", Icons.Rounded.PushPin, onClick = pick { app.pins.toggle(Pins.of(session)) })
                        if (session?.chat != null) UiMenuItem("Rename", UiIcons.Pen, onClick = pick { renaming = true })
                        if (localServers.isNotEmpty()) UiMenuItem("Servers", UiIcons.Servers, trailing = { Text("${liveServers.size}", style = UiTokens.subhead, color = if (liveServers.isEmpty()) p.secondary else p.green) }, onClick = pick { serversOpen = true })
                        if (session != null && canOpenTerminal(session)) UiMenuItem("Terminal Here", UiIcons.Terminal, onClick = pick(onTerminal))
                        summarize?.let { UiMenuItem("Summarize into New Chat", Icons.Rounded.AutoAwesome, onClick = pick(it)) }
                        // The same chat goes on under another account of Claude Code (mttyd switchAccount).
                        if (claude) accounts.filter { it.harness != session?.window && it.signedIn }.forEach { a -> UiMenuItem("Switch to ${a.name}", Icons.Rounded.Person, onClick = pick { mttyd.send("account", "to" to a.harness) }) }
                        AgentSwitchItems(mttyd, session?.takeIf { !it.external }?.window, pick)
                        if (session?.window == "opencode") onAccounts?.let { UiMenuItem("OpenCode Accounts", Icons.Rounded.Key, onClick = pick(it)) }
                        MenuLine()
                        UiMenuItem("Close Chat", UiIcons.Close, destructive = true, onClick = pick { mttyd.kill(name); onClosed() })
                    }
                },
                // A green dot: a server of this chat answers now.
                subMark = if (liveServers.isEmpty()) null else ({ Box(Modifier.size(6.dp).clip(androidx.compose.foundation.shape.CircleShape).background(p.accent)) }),
                tabs = sessions, current = name, onTab = if (onSwitch != null) ::switchTo else null, active = fresh != null || attached == name,
                context = if (fresh == null) contextWords(usage) else null,
            ) {
                // A bubble: the cat opens the app on this chat, before the usage ring (the user asked). Every other action is in the menu of the title.
                if (onOpenApp != null) UiOpenAppButton(onOpenApp)
                if (fresh == null) UiUsageButton(usage, onClick = { usageOpen = true })
                if (fresh != null) LocalSessionNav.current?.let { nav -> UiIconButton(UiIcons.Terminal, "New Terminal", { nav.newShell() }) }
            }
            if (strip) ChatStrip(sessions, name, ::switchTo)
            }
            traceEnd()
        }
        if (fresh == null) Column(Modifier.align(Alignment.TopStart).padding(top = topBar, start = UiTokens.margin, end = UiTokens.margin), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
            RunningPill(shells, { shellsOpen = true })
            RamWarning()
        }
        if (fresh == null) SideDock(topBar, bottomBar) {
            AnimatedVisibility(subagents.isNotEmpty(), enter = UiMotion.dockIn(), exit = UiMotion.dockOut()) {
                val first = subagents.firstOrNull() ?: return@AnimatedVisibility
                DockButton(
                    if (workingSubagents > 0) "Subagents: $workingSubagents working" else "Subagents: ${subagents.size} done", helperStatus(first), openHelpers,
                    count = (if (workingSubagents > 0) workingSubagents else subagents.size).takeIf { subagents.size > 1 },
                ) { SubagentMark(first.tool.harness, p.label, UiTokens.rowIcon) }
            }
            ScreenButton(mttyd, name)
        }
        if (renaming && session?.chat != null) RenameDialog(session.title, { mttyd.rename(session.chat, it) }) { renaming = false }
        // The bottom: the permission card (when the agent asks) over the composer. Both are glass: they are controls.
        traceBegin("UiChat:bottom")
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .then(if (talking) Modifier.background(p.content) else Modifier)
                .onSizeChanged { bottomBar = with(density) { it.height.toDp() } }
                // Over the bottom bar, or over the keyboard when that is higher: the box follows the keyboard with no jump.
                .windowInsetsPadding(WindowInsets.navigationBars.add(WindowInsets(bottom = bottomBarHeight))).padding(horizontal = UiTokens.margin, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(UiTokens.gap),
        ) {
            // The sign-in of the agent (the Claude Code login screen, or an ACP agent over ACP): the sign-in dialog opens by itself.
            ChatSignInDialog(mttyd, session)
            // A newer agent (chat only: the terminal asks on its own screen). Update runs the install of the agent; the
            // chat goes on with the old version until it starts again. Not Now hides it until the next version.
            val update = session?.update
            var updateHidden by remember(update?.version) { mutableStateOf(false) }
            val agents by mttyd.agentSetup.agents.collectAsState()
            val updating = update != null && agents.firstOrNull { it.id == update.agent }?.busy != null
            // No internet: the agents that use a cloud service cannot reach it. Without this line the chat only waits.
            val online by (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).network.online.collectAsState()
            UiReveal(!online) {
                Row(Modifier.fillMaxWidth().glass().padding(UiTokens.margin), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                    Icon(Icons.Rounded.CloudOff, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                    Text("No internet. Cloud agents wait until you are back online.", style = UiTokens.footnote, color = p.label)
                }
            }
            // The last update stays drawn while the banner closes (the update is gone, or Not Now).
            var shownUpdate by remember { mutableStateOf(update) }
            if (update != null) shownUpdate = update
            UiReveal(update != null && !updateHidden) { shownUpdate?.let { update -> Column(Modifier.fillMaxWidth().glass().padding(UiTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${update.name} ${update.version} Ready", style = UiTokens.headline, color = p.label)
                Text(
                    if (updating) "Updating. The next chat uses the new version." else "Running ${update.have}. Next chat uses the update.",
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
                Row(Modifier.fillMaxWidth().glass().padding(UiTokens.margin), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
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
            if (fresh == null) KeyCards(name)
            // The pill of the usage limit sits above the composer, flat as the banners.
            val limit = session?.limit
            val showLimit = limit != null && session.busy != true
            val warn = p.accent
            val limitPill = Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.chip)
                .glass(Corners.pill, tint = warn.copy(alpha = 0.10f), line = warn.copy(alpha = 0.38f))
            if (fresh != null) fresh.pills() else UiReveal(showLimit) {
                Row(Modifier.horizontalScroll(rememberScrollState()).animateContentSize(UiMotion.settle()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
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
                }
            }
            if (fresh == null) SoundBar(name)
            if (talking) VoicePanel(voice) else CompositionLocalProvider(LocalMotionSpeed provides AppTheme.chatSpeed) { UiComposer(
                mttyd = mttyd, state = state, session = session, working = working,
                commands = commands, usage = usage, models = models, dictation = dictation, p = p,
                fresh = fresh?.box, onVoice = if (fresh != null) ({ VoiceFirst.ask(); fresh.box.start() }).takeIf { fresh.box.ready } else startVoice.takeIf { session?.ready == true && session.window != SHELL },
                onOpenModel = fresh?.onModel ?: { modelOpen = true },
                onOpenImage = { viewing = it },
                onSent = { pinned = true },
                beforeSend = { text, files, send ->
                    val cold = coldCacheTokens(usage, System.currentTimeMillis() / 1000)
                    if (cold != null && usage?.cache?.expiresAt != coldAsked) coldResume = ColdResume(cold, text, files, send) else send()
                },
            ) }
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
                    mttyd.send(
                        "new", "cwd" to s.path, "harness" to s.window, "text" to text, "model" to usage?.modelId, "effort" to usage?.effort,
                        *(s.mode?.let { arrayOf("mode" to it, "bypass" to (it == "bypassPermissions")) } ?: emptyArray()),
                        *(if (moveLaunch.headlessFor(s.window)) arrayOf("headless" to true) else emptyArray()),
                    )
                    state.draft = ""; attachments.clear()
                },
                onResume = { coldAsked = usage?.cache?.expiresAt; coldResume = null; c.send() },
                onDismiss = { coldResume = null },
            )
        }
        LaunchedEffect(session?.limit == null) { if (session?.limit == null) limitSheetOpen = false }
        UiDialog(limitSheetOpen && session?.limit != null, onDismiss = { limitSheetOpen = false }, at = DialogAt.Box) {
            val s = session ?: return@UiDialog
            val l = s.limit ?: return@UiDialog
            LimitDialog(l, s, mttyd) { limitSheetOpen = false }
        }
        UiCover(picking, "Select Text", onDismiss = { picking = false }) { PickText(picked, textActions.quote) }
        LocalServersDialog(serversOpen, localServers, onKeep = { s -> pinned = true; keepRequest(s.port).let { mttyd.sendMessage(it, emptyList(), it) } }) { serversOpen = false }
        // One subagent opens at once; with more, a small glass list showing working/done state.
        SubagentsDialog(subagentsOpen, subagents, onPick = { subagentOpen = it }) { subagentsOpen = false }
        UiDialog(shellsOpen, onDismiss = { shellsOpen = false }, at = DialogAt.Bar) { UiShells(shells) }
        UiDialog(modelOpen, onDismiss = { modelOpen = false }, at = DialogAt.Box) {
            UiModels(
                mttyd, session?.window.orEmpty(), usage, modelsFor(models, session?.window), sessionEfforts(session?.window, session?.caps, usage?.modelId, models, usage?.efforts),
                agents = mttyd.agentSetup.agents.collectAsState().value, onMove = { h -> modelOpen = false; moveTo(h, done) },
            ) { modelOpen = false }
        }
        // The usage lies over the chat, as every quick look: the chat stays where it is.
        UiDialog(usageOpen, onDismiss = { usageOpen = false }, at = DialogAt.Bar) {
            UiUsage(
                usage, window = session?.window,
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

/** The text that scrolls away fades under the bar and what lies at the bottom. The chat and the page of a helper share it. */
@Composable
internal fun BoxScope.ChatEdges(topBar: androidx.compose.ui.unit.Dp, bottomBar: androidx.compose.ui.unit.Dp) {
    val p = uiPaletteOf()
    val topFade = remember(p.content) { Brush.verticalGradient(0f to p.content, 0.8f to p.content, 1f to p.content.copy(alpha = 0f)) }
    val bottomFade = remember(p.content) { Brush.verticalGradient(listOf(p.content.copy(alpha = 0f), p.content.copy(alpha = 0.85f))) }
    Box(Modifier.fillMaxWidth().height(topBar + UiTokens.gap).align(Alignment.TopCenter).background(topFade))
    Box(Modifier.fillMaxWidth().height(bottomBar + UiTokens.gap).align(Alignment.BottomCenter).background(bottomFade))
}

/** The button back to the newest message, above what lies at the bottom. */
@Composable
internal fun BoxScope.ScrollToNewest(visible: Boolean, bottomBar: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    AnimatedVisibility(
        visible, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomBar + 8.dp),
        enter = fadeIn(UiMotion.fade()) + androidx.compose.animation.scaleIn(UiMotion.settle(), 0.6f),
        exit = fadeOut(UiMotion.fade()) + androidx.compose.animation.scaleOut(UiMotion.fade(), 0.6f),
    ) {
        // It stands on the text: it needs a ground.
        Box(Modifier.glass(Corners.pill)) { UiIconButton(Icons.Rounded.ArrowDownward, "Latest", onClick) }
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
    onStarted: () -> Unit,
) {
    val live by mttyd.chat.collectAsState()
    var kept by remember(name) { mutableStateOf(live) }
    if (attached == name) SideEffect { kept = live }
    val rows = androidx.compose.runtime.key(name) { steadyItems(if (attached == name) live else kept) }
    val items = remember(rows, stoppedSettled) {
        var settledCount = 0
        var hasLive = false
        for (item in rows) {
            if (item.id == "live" || item.id == "live-think") hasLive = true else settledCount++
        }
        if (settledCount != stoppedSettled.size) rows
        else if (!hasLive) stoppedSettled
        else {
            val tail = liveTailAtEnd(rows, settledCount)
            if (tail != null) stoppedSettled + tail
            else stoppedSettled + rows.filter { it.id == "live" || it.id == "live-think" }
        }
    }
    val order = sessions.map { it.name }
    val menu = LocalSideMenu.current
    androidx.compose.animation.AnimatedContent(
        state, Modifier.fillMaxSize(),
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
                onStarted = onStarted,
                cwd = shownSession?.path,
                skippable = working?.skippable.takeIf { attached == shown.name }.orEmpty(),
            )
        }
    }
}

/**
 * The timer of one background task ([taskClock]). The 1 s tick recomposes only this text. Its height is one footnote line, so a
 * tick never changes the height of the composer column (bottomBar) and never moves the chat list.
 */
@Composable
internal fun UiTaskClock(task: ChatItem.Tool, p: UiTokens.Palette, nowSec: Long? = null) {
    val now = nowSec ?: rememberNow(true).value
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
    val shape = Corners.row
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

/** The new chat that starts now was asked for with the voice button. It holds for a moment only, so a start that failed talks to nobody later. */
internal object VoiceFirst {
    private var at = 0L
    /** When the widget asked for a new chat with voice mode, 0: it did not. The new chat screen takes it. */
    val wanted = kotlinx.coroutines.flow.MutableStateFlow(0L)
    fun want() { wanted.value = android.os.SystemClock.elapsedRealtime() }
    fun takeWanted(): Boolean = (android.os.SystemClock.elapsedRealtime() - wanted.value < WAIT_MS).also { wanted.value = 0 }
    fun ask() { at = android.os.SystemClock.elapsedRealtime() }
    fun take(): Boolean = (at > 0 && android.os.SystemClock.elapsedRealtime() - at < WAIT_MS).also { at = 0 }
    private const val WAIT_MS = 60_000L
}

/**
 * What works for this chat beside it (its subagents, the screen it tests on). It floats over the chat, so it is of the same glass as the message
 * box. Drag it anywhere: it goes to the side that is nearer and stays there, in every chat. [top], [bottom]: the bars that it keeps clear of.
 */
@Composable
internal fun SideDock(top: androidx.compose.ui.unit.Dp, bottom: androidx.compose.ui.unit.Dp, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val view = androidx.compose.ui.platform.LocalView.current
    var dock by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    // The place: the side (0 the start, 1 the end) and the height, as a share of the room between the bars.
    val side = remember { androidx.compose.animation.core.Animatable(prefs.getFloat(DOCK_SIDE, 1f)) }
    var high by remember { mutableStateOf(prefs.getFloat(DOCK_HIGH, 0f)) }
    val settle = UiMotion.settle<Float>()
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().padding(top = top, bottom = bottom, start = UiTokens.margin, end = UiTokens.margin)) {
        // The keyboard or a turn of the phone changes the room in the middle of a drag: the drag reads the newest.
        val area by androidx.compose.runtime.rememberUpdatedState(constraints)
        fun roomX() = (area.maxWidth - dock.width).coerceAtLeast(1).toFloat()
        fun roomY() = (area.maxHeight - dock.height).coerceAtLeast(1).toFloat()
        Column(
            Modifier.offset { androidx.compose.ui.unit.IntOffset((side.value * roomX()).toInt(), (high * roomY()).toInt()) }
                .onSizeChanged { dock = it }
                .pointerInput(Unit) {
                    fun drop() {
                        val to = if (side.value < 0.5f) 0f else 1f
                        prefs.edit().putFloat(DOCK_SIDE, to).putFloat(DOCK_HIGH, high).apply()
                        scope.launch { side.animateTo(to, settle) }
                    }
                    detectDragGestures(onDragStart = { Haptic.threshold(view) }, onDragEnd = ::drop, onDragCancel = ::drop) { c, d ->
                        c.consume()
                        high = (high + d.y / roomY()).coerceIn(0f, 1f)
                        scope.launch { side.snapTo((side.value + d.x / roomX()).coerceIn(0f, 1f)) }
                    }
                }
                .then(if (dock.height == 0) Modifier else Modifier.glass(Corners.pill)),
            content = content,
        )
    }
}

private const val DOCK_SIDE = "dock.side"
private const val DOCK_HIGH = "dock.high"

/** One thing in the [SideDock]: its mark in a ring of its status, which turns while it works, and a number when there are more. */
@Composable
internal fun DockButton(label: String, status: ChatStatus, onClick: () -> Unit, count: Int? = null, mark: @Composable () -> Unit) {
    val p = uiPaletteOf()
    Box(Modifier.pressScale().size(UiTokens.dockButton).clickable(remember { MutableInteractionSource() }, null, role = Role.Button, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        StatusRing(status, UiTokens.hit) { mark() }
        if (count != null) Text(
            // Inside the round edge of the dock: in the corner it was cut.
            "$count", Modifier.align(Alignment.Center).offset(Space.md, Space.md).background(p.content, Corners.pill).pillLine(statusColor(status)).widthIn(min = UiTokens.compactMark).padding(horizontal = Space.xs),
            style = UiTokens.caption1.copy(fontWeight = FontWeight.SemiBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center), color = p.label,
        )
    }
}
