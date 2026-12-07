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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.SmartToy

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

/**
 * The chat screen of the Glass style. Layout from the Apple guidelines (`docs/APPLE-HIG.md`): the chat is the content layer on
 * solid black and runs under the glass bars. The agent writes plain text with no bubble; the user's message is a quiet bubble;
 * a tool step is a small capsule. Glass is for the bars only: the back button, the title, the permission card and the composer.
 */
@Composable
fun GlassChat(
    mttyd: Mttyd, state: SessionScreenState, snackbar: androidx.compose.material3.SnackbarHostState? = null,
    onTerminal: () -> Unit = {}, onOpenApp: (() -> Unit)? = null, onClosed: () -> Unit = {},
    onSwitch: ((String, Boolean) -> Unit)? = null, onAccounts: (() -> Unit)? = null,
) {
    val name = state.name
    traceBegin("GlassChat:head")
    val p = glassPalette()
    // mttyd has one chat list: that of the attached session. A switch to another chat changes it while this screen
    // still slides out, so this screen keeps its last list when it is not the attached session.
    val live by mttyd.chat.collectAsState()
    val attached by mttyd.wanted.collectAsState()
    var kept by remember(name) { mutableStateOf(live) }
    if (attached == name) SideEffect { kept = live }
    // The chat in view is read; a chat that slides out is not in view.
    SeenEffect(name.takeIf { attached == name })
    // A short reset with no rows (a new link, a status write) keeps the old rows (steadyItems). Keyed by the chat: a switch
    // never holds the rows of the chat before. GlassChatRows shows these rows for the chat in front.
    val items = androidx.compose.runtime.key(name) { steadyItems(if (attached == name) live else kept) }
    val sessions by mttyd.sessions.collectAsState()
    val session = sessions.firstOrNull { it.name == name }
    // [onSwitch] (the main app only; a bubble has its own row of bubbles): go to another open chat. The Boolean is true for the
    // chat before this one, so the push slides back. Shells have no chat: they are not in the order. The order is that of mttyd.
    // The tabs: every open session. A shell tab opens its terminal (the caller of onSwitch).
    val here = sessions.indexOfFirst { it.name == name }
    // The draft, the files, the scroll place and the open subagent live in the session state: a re-host keeps them.
    var subagentOpen by state::subagentOpen
    fun switchTo(target: Session) { if (target.name != name) onSwitch?.invoke(target.name, sessions.indexOf(target) < here) }
    // A move to another agent (the chat sheet): the new chat starts with this chat as its first message. When it shows in the
    // list, the screen goes to it.
    var movedFrom by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(sessions, movedFrom) {
        val old = movedFrom ?: return@LaunchedEffect
        sessions.firstOrNull { it.name !in old && it.window != "shell" }?.let { movedFrom = null; switchTo(it) }
    }
    val moveContext = androidx.compose.ui.platform.LocalContext.current
    val moveLaunch = remember { LaunchPrefs(moveContext.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)) }
    fun moveTo(harness: String, items: List<ChatItem>) {
        val s = session ?: return
        movedFrom = sessions.map { it.name }.toSet()
        mttyd.send(
            "new", "cwd" to s.path, "harness" to harness, "text" to handoffPrompt(agentLabel(s.window), items),
            *(if (moveLaunch.headlessFor(harness)) arrayOf("headless" to true) else emptyArray()),
        )
    }
    val working by mttyd.working.collectAsState()
    val list = state.glassScroll.list
    val haze = LocalGlassHaze.current
    val commands by mttyd.commands.collectAsState()
    val usage by mttyd.usage.collectAsState()
    val models by mttyd.models.collectAsState()
    var modelOpen by remember { mutableStateOf(false) }
    // The row that the sheet opens with: "model" from the model text over the message box (a short sheet: model and effort only), none from the title.
    var modelFocus by remember { mutableStateOf<String?>(null) }
    val attachments = state.attachments
    val context = androidx.compose.ui.platform.LocalContext.current
    val dictation = remember { Dictation(context) }
    androidx.compose.runtime.DisposableEffect(dictation) { onDispose { dictation.destroy() } }
    // Voice mode (VoiceMode.kt): the wave button of the empty box opens it.
    var voiceMode by remember { mutableStateOf(false) }
    // The status names the voices for Read Aloud and voice mode (a Doosha voice found in the Linux system).
    LaunchedEffect(voiceMode) { if (voiceMode || mttyd.voiceStatus.value == null) mttyd.send("voice-status") }
    // The shells that Claude Code left in the background (the footer count; chat only names them by call id).
    var shellsOpen by remember { mutableStateOf(false) }
    // A tap on an image opens the viewer on every image of the chat.
    var viewing by remember { mutableStateOf<String?>(null) }
    // A send pins the chat: it follows the end again (GlassChatRows).
    var pinned by state.glassScroll::pinned
    // The bars float over the list. Their measured heights pad the list, so the first and last rows are not under them.
    val density = androidx.compose.ui.platform.LocalDensity.current
    var topBar by remember { mutableStateOf(104.dp) }
    var bottomBar by remember { mutableStateOf(168.dp) }
    // The working row floats over the list (GlassWorkingRow): its measured height pads the list too. 0 while it is gone.
    var workingRow by remember { mutableStateOf(0.dp) }
    val scrollScope = androidx.compose.runtime.rememberCoroutineScope()
    var usageOpen by remember { mutableStateOf(false) }
    // A send to a large chat whose prompt cache expired asks first (ColdCacheDialog). The answer holds for this expiry.
    var coldResume by remember { mutableStateOf<ColdResume?>(null) }
    var coldAsked by remember(name) { mutableStateOf<Long?>(null) }
    androidx.activity.compose.BackHandler(enabled = usageOpen) { usageOpen = false }
    // The plan usage comes from mttyd's poll: ask for a fresh answer when the screen opens.
    LaunchedEffect(usageOpen) { if (usageOpen) { mttyd.send("usage-refresh"); mttyd.send("usage-history", "days" to USAGE_HISTORY_DAYS) } }

    // Usage is a screen of its own: a push over the chat, with the same motion as every Glass push.
    val reducedMotion = Motion.reduced()
    // LocalOpenImage and LocalUriHandler are static locals: a new value composes all of the content again. Both stay one object.
    val openImage = remember { { src: String -> viewing = src } }
    // The menu drawer: the sessions button of the bar and a swipe to the right on the chat open it (drawerSwipe). A bubble has no
    // drawer (no session switch), so it has no swipe.
    val drawerOpen = remember { mutableStateOf(false) }
    traceEnd()
    androidx.compose.animation.AnimatedContent(usageOpen, transitionSpec = { GlassMotion.push(forward = targetState, reducedMotion) }, label = "usagePush") { showUsage ->
    if (showUsage) GlassUsage(usage, session?.title?.ifBlank { null } ?: name, window = session?.window, history = mttyd.usageHistory.collectAsState().value) else
    // A path in a reply opens the file viewer (rememberFileLinks).
    CompositionLocalProvider(LocalMttyd provides mttyd, LocalOpenImage provides openImage, androidx.compose.ui.platform.LocalUriHandler provides rememberFileLinks(mttyd, session?.path), LocalDrawerOpen provides drawerOpen) {
    // The keyboard shrinks the whole screen, so the height of the bars does not change while it opens.
    Box(Modifier.fillMaxSize().background(p.content).imePadding().drawerSwipe(enabled = onSwitch != null) { drawerOpen.value = true }) {
        // One bar and one composer for every chat: a switch slides only the list. The order of the tabs gives the side.
        val order = sessions.map { it.name }
        androidx.compose.animation.AnimatedContent(
            state, Modifier.fillMaxSize().let { m -> if (haze != null) m.hazeSource(haze) else m },
            transitionSpec = { GlassMotion.switch(order.indexOf(targetState.name) >= order.indexOf(initialState.name), reducedMotion) },
            contentKey = { it.name }, label = "chatSwitch",
        ) { shown ->
            // The chat in front shares the rows of this screen (one steadyItems); a chat that slides out keeps its last rows.
            GlassChatRows(mttyd, shown, attached, items, current = attached == shown.name && shown.name == name, topBar, bottomBar, workingRow, sessions.firstOrNull { it.name == shown.name }?.window)
        }
        // Scrolled up: a button above the composer goes back to the newest message and pins the chat again.
        val canScrollForward by remember(list) { androidx.compose.runtime.derivedStateOf { list.canScrollForward } }
        AnimatedVisibility(
            !pinned && canScrollForward, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomBar + 8.dp + workingRow),
            enter = fadeIn(GlassMotion.fade()) + androidx.compose.animation.scaleIn(GlassMotion.settle(), 0.6f),
            exit = fadeOut(GlassMotion.fade()) + androidx.compose.animation.scaleOut(GlassMotion.fade(), 0.6f),
        ) {
            GlassIconButton(Icons.Rounded.ArrowDownward, "Back to the newest message", { pinned = true; scrollScope.launch { list.animateScrollToItem(Int.MAX_VALUE) } })
        }
        // The scroll edge effect under the bars (Apple: instead of a solid color under controls). The top one covers the whole top bar, so no text shows above the title.
        val topFade = remember(p.content) { Brush.verticalGradient(listOf(p.content.copy(alpha = 0.92f), p.content.copy(alpha = 0.92f), p.content.copy(alpha = 0f))) }
        val bottomFade = remember(p.content) { Brush.verticalGradient(listOf(p.content.copy(alpha = 0f), p.content.copy(alpha = 0.85f))) }
        Box(Modifier.fillMaxWidth().height(topBar + GlassTokens.gap).align(Alignment.TopCenter).background(topFade))
        Box(Modifier.fillMaxWidth().height(bottomBar + GlassTokens.gap).align(Alignment.BottomCenter).background(bottomFade))
        // "Thinking" above the composer, outside the blur source of the list: its spinner and shimmer redraw only this row.
        GlassWorkingRow(
            items, working.takeIf { attached == name }, sessions.firstOrNull { it.name == name }?.busy == true,
            Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = GlassTokens.margin, end = GlassTokens.margin, bottom = bottomBar + GlassTokens.gap)
                .onSizeChanged { workingRow = with(density) { it.height.toDp() } },
        )
        // All subagents used in this session (native + cross-harness delegates). The button stays visible once any subagent ran;
        // the badge shows only the count of subagents currently working.
        val delegates by mttyd.delegates.collectAsState()
        val subagents = remember(items, delegates) { sessionSubagents(items, delegates) }
        val workingSubagents = remember(subagents) { subagents.count { it.working } }
        // Local servers: ports of this chat and registered services that answer now. The pill shows for one or more live ones.
        val localServers = rememberLocalServers(items)
        val liveServers = remember(localServers) { localServers.filter { it.running } }
        val shells = remember(items, session) { backgroundTasks(items, session) }
        var serversOpen by remember { mutableStateOf(false) }
        val serversContext = androidx.compose.ui.platform.LocalContext.current
        var subagentsOpen by remember { mutableStateOf(false) }
        // The top: the sessions button, the title in a glass capsule, the buttons. The terminal draws the same bar (GlassSessionTop).
        run {
            // The title of the chat, then the agent mark and the folder. The model and the effort are in the chip over the message
            // box, where they change. Only a question for you adds words.
            val waiting = session?.prompt != null
            traceBegin("GlassChat:top")
            GlassSessionTop(
                title = chatTitle(session?.title),
                sub = chatSubtitle(folderName(session?.path), waiting),
                subColor = if (waiting) p.accent else p.secondary, brand = brandOfHarness(session?.window ?: ""),
                titleLabel = "Chat options", onTitle = { modelFocus = null; modelOpen = true },
                tabs = sessions, current = name, onTab = if (onSwitch != null) ::switchTo else null, active = attached == name,
                // A bubble window floats under the system's own frame: no status bar inset there (onSwitch is null in a bubble).
                modifier = Modifier.onSizeChanged { topBar = with(density) { it.height.toDp() } }.then(if (onSwitch != null) Modifier.statusBarsPadding() else Modifier),
            ) {
                // A bubble: the cat opens the app on this chat, before the usage ring (the user asked). Then the usage ring, then
                // More: the actions with no button of their own.
                if (onOpenApp != null) GlassOpenAppButton(onOpenApp)
                GlassUsageButton(usage, onClick = { usageOpen = true })
                // Local servers: one live server and nothing stopped opens at once; a long press or more servers open the list.
                AnimatedVisibility(
                    liveServers.isNotEmpty(),
                    enter = fadeIn(GlassMotion.fade()) + androidx.compose.animation.expandHorizontally(GlassMotion.settle()),
                    exit = fadeOut(GlassMotion.fade()) + androidx.compose.animation.shrinkHorizontally(GlassMotion.collapse()),
                ) {
                    val direct = liveServers.size == 1 && localServers.size == 1
                    Box {
                        GlassServersButton(
                            if (liveServers.size == 1) "Open local server ${liveServers.first().label}" else "Local servers: ${liveServers.size}",
                            onClick = { if (direct) openLink(serversContext, liveServers.first().url) else serversOpen = true },
                            onLongClick = { serversOpen = true },
                        )
                        if (liveServers.size > 1) GlassCountBadge(liveServers.size)
                    }
                }
                // Subagents used in this session: the last button of the bar, at the right edge. Stays visible after they finish so
                // the user can inspect what they did; the badge shows the count only while subagents are working.
                AnimatedVisibility(
                    subagents.isNotEmpty(),
                    enter = fadeIn(GlassMotion.fade()) + androidx.compose.animation.expandHorizontally(GlassMotion.settle()),
                    exit = fadeOut(GlassMotion.fade()) + androidx.compose.animation.shrinkHorizontally(GlassMotion.collapse()),
                ) {
                    val label = when {
                        workingSubagents == 1 -> "1 subagent working"
                        workingSubagents > 1 -> "$workingSubagents subagents working"
                        subagents.size == 1 -> "Open the subagent"
                        else -> "Subagents: ${subagents.size} done"
                    }
                    Box {
                        GlassIconButton(Icons.Rounded.SmartToy, label, { if (subagents.size == 1) subagentOpen = subagents.first().tool else subagentsOpen = true })
                        if (workingSubagents > 0) GlassCountBadge(workingSubagents)
                    }
                }
            }
            traceEnd()
        }
        if (serversOpen) LocalServersDialog(localServers) { serversOpen = false }
        // One subagent opens at once; with more, a small glass list showing working/done state.
        if (subagentsOpen) SubagentsDialog(subagents, onPick = { subagentOpen = it }) { subagentsOpen = false }
        // The bottom: the permission card (when the agent asks) over the composer. Both are glass: they are controls.
        traceBegin("GlassChat:bottom")
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { bottomBar = with(density) { it.height.toDp() } }
                .navigationBarsPadding()
                .padding(horizontal = GlassTokens.margin, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(GlassTokens.gap),
        ) {
            // The sign-in of the agent (the Claude Code login screen, or an ACP agent over ACP): the sign-in sheet opens by itself.
            ChatSignInSheet(mttyd, session)
            // A usage limit of any agent: the chat continues by itself (LimitCard). Hide hides the card until the limit changes.
            val limit = session?.limit
            var limitHidden by remember(limit?.resetsAt, session?.window) { mutableStateOf(false) }
            if (limit != null && !limitHidden && session.busy != true) LimitCard(limit, session, mttyd) { limitHidden = true }
            // A newer agent (chat only: the terminal asks on its own screen). Update runs the install of the agent; the
            // chat goes on with the old version until it starts again. Not Now hides it until the next version.
            val update = session?.update
            var updateHidden by remember(update?.version) { mutableStateOf(false) }
            val agents by mttyd.agentSetup.agents.collectAsState()
            val updating = update != null && agents.firstOrNull { it.id == update.agent }?.busy != null
            // No internet: the agents that use a cloud service cannot reach it. Without this line the chat only waits.
            val online by (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).syncNetwork.online.collectAsState()
            val cardShape = RoundedCornerShape(GlassTokens.groupRadius)
            val cardBorder = if (p.content.red < 0.5f) GlassTokens.sheetBorder else p.separator
            GlassReveal(!online) {
                Row(Modifier.fillMaxWidth().clip(cardShape).background(p.group, cardShape).border(1.dp, cardBorder, cardShape).padding(GlassTokens.margin), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GlassTokens.gap)) {
                    Icon(Icons.Rounded.CloudOff, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                    Text("No internet. Agents that use a cloud service wait until the phone is online again.", style = GlassTokens.footnote, color = p.label)
                }
            }
            // The last update stays drawn while the banner closes (the update is gone, or Not Now).
            var shownUpdate by remember { mutableStateOf(update) }
            if (update != null) shownUpdate = update
            GlassReveal(update != null && !updateHidden) { shownUpdate?.let { update -> Column(Modifier.fillMaxWidth().clip(cardShape).background(p.group, cardShape).border(1.dp, cardBorder, cardShape).padding(GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${update.name} ${update.version} Is Ready", style = GlassTokens.headline, color = p.label)
                Text(
                    if (updating) "Updating. The next chat uses the new version." else "This chat runs ${update.have}. The update applies to the next chat.",
                    style = GlassTokens.footnote, color = p.secondary,
                )
                if (!updating) Row(horizontalArrangement = Arrangement.spacedBy(GlassTokens.gap)) {
                    GlassButton("Update", Modifier.weight(1f), prominent = true) { mttyd.agentSetup.install(update.agent) }
                    GlassButton("Not Now", Modifier.weight(1f)) { updateHidden = true }
                }
            } } }
            // The card keeps its last content while it slides out.
            var lastPrompt by remember { mutableStateOf<Prompt?>(null) }
            if (session?.prompt != null) lastPrompt = session.prompt
            AnimatedVisibility(
                session?.prompt != null,
                enter = slideInVertically(GlassMotion.settle()) { it / 2 } + fadeIn(GlassMotion.fade()),
                exit = slideOutVertically(GlassMotion.fade(Motion.SCREEN)) { it / 2 } + fadeOut(GlassMotion.fade()),
            ) { lastPrompt?.let { PermissionCard(it, mttyd, onTerminal) } }
            // The shells pill sits above the composer in a flat surface matching the banners.
            val pillShape = RoundedCornerShape(50)
            val pill = Modifier.pressScale(GlassMotion.PRESS_PILL).heightIn(min = GlassTokens.chip).clip(pillShape).background(p.group, pillShape).border(1.dp, cardBorder, pillShape)
            GlassReveal(shells.isNotEmpty()) {
                Row(Modifier.animateContentSize(GlassMotion.settle()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        pill.clickable(role = Role.Button, onClickLabel = "Show the background tasks") { shellsOpen = true }.padding(horizontal = Space.md),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        val kinds = shells.map { taskIcon(it) }.distinct()
                        Icon(kinds.singleOrNull() ?: Icons.Rounded.Layers, null, Modifier.size(16.dp), tint = p.label)
                        Text(if (shells.size == 1) taskTitle(shells.first()).take(SESSION_TAB_MAX) else "${shells.size} tasks", style = GlassTokens.footnote, color = p.label, maxLines = 1)
                        // One task: its timer next to its name (how long it runs, or when a scheduled job runs next). With more,
                        // the count alone keeps the pill short; the sheet has the timer of each.
                        if (shells.size == 1) GlassTaskClock(shells.first(), p)
                    }
                }
            }
            GlassComposer(
                mttyd = mttyd, state = state, session = session, working = working,
                commands = commands, usage = usage, models = models, dictation = dictation, p = p,
                onOpenModel = { modelFocus = "model"; modelOpen = true },
                onOpenImage = { viewing = it },
                onVoiceMode = { voiceMode = true },
                onSent = { pinned = true },
                beforeSend = { text, files, send ->
                    val cold = coldCacheTokens(usage, System.currentTimeMillis() / 1000)
                    if (cold != null && usage?.cache?.expiresAt != coldAsked) coldResume = ColdResume(cold, text, files, send) else send()
                },
            )
        }
        // The errors of the agent show over the composer.
        snackbar?.let { GlassSnackbarHost(it, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomBar)) }
        subagentOpen?.let { t -> SubagentScreen(t) { subagentOpen = null } }
        coldResume?.let { c ->
            ColdCacheDialog(
                c.tokens,
                onFresh = {
                    coldResume = null
                    val s = session ?: return@ColdCacheDialog
                    val text = (listOf(c.text) + c.files.map { "@$it" }).filter { it.isNotBlank() }.joinToString(" ")
                    movedFrom = sessions.map { it.name }.toSet()
                    mttyd.send("new", "cwd" to s.path, "harness" to s.window, "text" to text, *(if (moveLaunch.headlessFor(s.window)) arrayOf("headless" to true) else emptyArray()))
                    state.draft = ""; attachments.clear()
                },
                onResume = { coldAsked = usage?.cache?.expiresAt; coldResume = null; c.send() },
                onDismiss = { coldResume = null },
            )
        }
        if (voiceMode) {
            val prefs = remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
            val newest = items.lastOrNull { it is ChatItem.Reply && it.id != "live" } as ChatItem.Reply?
            VoiceMode(
                dictation, busy = working != null || session?.busy == true, reply = newest?.let { it.key to it.text },
                voiceDir = readAloudDir(prefs, mttyd.voiceStatus.value), speed = prefs.getFloat(VoicePrefs.TTS_SPEED, 1f),
                onSend = { text -> pinned = true; mttyd.sendMessage(text, emptyList(), text) },
            ) { voiceMode = false }
        }
        GlassSheet(shellsOpen, onDismiss = { shellsOpen = false }) { _ -> GlassShells(shells) }
        GlassSheet(modelOpen, onDismiss = { modelOpen = false }) { _ ->
            GlassModels(
                mttyd, session?.window.orEmpty(), usage, modelsFor(models, session?.window), sessionEfforts(session?.window, session?.caps, usage?.modelId, models), session?.mode,
                onClose = { modelOpen = false; mttyd.kill(name); onClosed() },
                onAccounts = onAccounts?.let { go -> { modelOpen = false; go() } },
                session = session,
                agents = mttyd.agentSetup.agents.collectAsState().value, onMove = { h -> modelOpen = false; moveTo(h, items) },
                focus = modelFocus,
            ) { modelOpen = false }
        }
        traceEnd()
    }
    viewing?.let { src ->
        // A queued picture is in neither list: the viewer adds it.
        val sources = (imageSources(items) + attachments.filter { GLASS_IMAGE.containsMatchIn(it) } + src).distinct()
        ImageViewer(sources, sources.indexOf(src)) { viewing = null }
    }
    }
    }
}

/**
 * The timer of one background task ([taskClock]). The 1 s tick recomposes only this text. Its height is one footnote line, so a
 * tick never changes the height of the composer column (bottomBar) and never moves the chat list.
 */
@Composable
private fun GlassTaskClock(task: ChatItem.Tool, p: GlassTokens.Palette) {
    val now by rememberNow(true)
    val line = with(androidx.compose.ui.platform.LocalDensity.current) { GlassTokens.footnote.lineHeight.toDp() }
    taskClock(task, now * 1000)?.let { Text(it, Modifier.height(line), style = GlassTokens.footnote.copy(fontFeatureSettings = "tnum"), color = p.secondary, maxLines = 1) }
}

/** The cat button of a bubble: it opens the app on this session. The Glass chat and the Glass terminal bar show it. */
@Composable
internal fun GlassOpenAppButton(onOpenApp: () -> Unit) {
    val p = glassPalette()
    val shape = RoundedCornerShape(12.dp)
    val stroke = if (p.content.red < 0.5f) GlassTokens.sheetBorder else p.separator
    Box(
        Modifier.pressScale().size(GlassTokens.hit).clip(shape).background(p.group, shape).border(1.dp, stroke, shape)
            .clickable(role = Role.Button, onClickLabel = "Open mtty", onClick = onOpenApp)
            .semantics { contentDescription = "Open mtty" },
        contentAlignment = Alignment.Center,
    ) { LogoHead(20, p.label) }
}

/** The colors of the Glass style for the current system look. */
@Composable
internal fun glassPalette() = glassPaletteOf()
