package com.spizganed.mtty

import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Add
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Key
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.MaterialTheme

import androidx.compose.animation.animateContentSize

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.mutableStateListOf
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Check
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Difference
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.snapshotFlow
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.material3.Icon
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.chrisbanes.haze.hazeSource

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
    var kept by remember { mutableStateOf(live) }
    if (attached == name) SideEffect { kept = live }
    // The chat in view is read; a chat that slides out is not in view.
    SeenEffect(name.takeIf { attached == name })
    // A short reset with no rows (a new link, a status write) keeps the old rows (steadyItems).
    val items = steadyItems(if (attached == name) live else kept)
    val sessions by mttyd.sessions.collectAsState()
    val session = sessions.firstOrNull { it.name == name }
    // [onSwitch] (the main app only; a bubble has its own row of bubbles): go to another open chat. The Boolean is true for the
    // chat before this one, so the push slides back. Shells have no chat: they are not in the order. The order is that of mttyd.
    val chats = sessions.filter { it.window != "shell" }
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
    var draft by state::draft
    val commands by mttyd.commands.collectAsState()
    val usage by mttyd.usage.collectAsState()
    val models by mttyd.models.collectAsState()
    var modelOpen by remember { mutableStateOf(false) }
    // The row that the sheet opens with: "model" from the model text over the message box (a short sheet: model and effort only), none from the title.
    var modelFocus by remember { mutableStateOf<String?>(null) }
    val attachments = state.attachments
    val context = androidx.compose.ui.platform.LocalContext.current
    // The slash hints and the models come from SessionLinkEffects (the window asks on connect; the link keeps a request while it is down).
    // Uploads and taken-back messages reach the draft through SessionInputEffects (one collector for each window).
    // The picker takes many files: each becomes an attachment chip. mttyd pastes an image as an image.
    val pickScope = androidx.compose.runtime.rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        // The read and the Base64 run off the main thread. A file over the limit of mttyd (20 MB) is not read at all.
        pickScope.launch {
            for (uri in uris) {
                val sent = withContext(Dispatchers.IO) {
                    runCatching {
                        val file = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "file"
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBounded(UPLOAD_MAX + 1) }
                        if (bytes == null || bytes.size > UPLOAD_MAX) null else optimizedAttachment(file, bytes).let { (n, b) -> n to Base64.encodeToString(b, Base64.NO_WRAP) }
                    }.getOrNull()
                }
                if (sent == null) android.widget.Toast.makeText(context, "The file could not be attached (20 MB at most).", android.widget.Toast.LENGTH_SHORT).show()
                else mttyd.send("upload", "name" to sent.first, "data" to sent.second)
            }
        }
    }
    // Voice input (Settings, Appearance): a microphone button in the box. Dictation with no dialog: the words go into the box while
    // the user speaks, after the text already there.
    val voiceOn = rememberPref(remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }, LaunchPrefs.VOICE) { it.getBoolean(LaunchPrefs.VOICE, false) }
    // Settings, Voice: offline dictation with sherpa-onnx in the Linux system, else the speech service of the phone.
    val offlineVoice = rememberPref(remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }, VoicePrefs.OFFLINE) { it.getBoolean(VoicePrefs.OFFLINE, false) }
    val dictation: SpeechInput = remember(offlineVoice) { if (offlineVoice) OfflineDictation(mttyd) else Dictation(context) }
    androidx.compose.runtime.DisposableEffect(dictation) { onDispose { dictation.destroy() } }
    val listening by dictation.listening.collectAsState()
    val voiceLevel by dictation.level.collectAsState()
    fun listen() {
        val before = draft
        dictation.start({ text, _ -> draft = if (before.isBlank()) text else "$before $text" }) {
            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    // Voice mode (VoiceMode.kt): the wave button of the empty box opens it.
    var voiceMode by remember { mutableStateOf(false) }
    LaunchedEffect(voiceMode) { if (voiceMode) mttyd.send("voice-status") }
    var micFor by remember { mutableStateOf("dictation") }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { if (micFor == "voice") voiceMode = true else listen() } else android.widget.Toast.makeText(context, "Voice input needs the microphone permission.", android.widget.Toast.LENGTH_SHORT).show()
    }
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
    val scrollScope = androidx.compose.runtime.rememberCoroutineScope()
    var usageOpen by remember { mutableStateOf(false) }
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
    if (showUsage) GlassUsage(usage, session?.title?.ifBlank { null } ?: name, mttyd.localAi.stats.collectAsState().value, window = session?.window, history = mttyd.usageHistory.collectAsState().value) else
    // A path in a reply opens Files (rememberFileLinks).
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
            GlassChatRows(mttyd, shown, attached, live, working.takeIf { attached == shown.name }, sessions.firstOrNull { it.name == shown.name }?.busy == true, topBar, bottomBar, sessions.firstOrNull { it.name == shown.name }?.window)
        }
        // Scrolled up: a button above the composer goes back to the newest message and pins the chat again.
        androidx.compose.animation.AnimatedVisibility(
            !pinned && list.canScrollForward, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomBar + 8.dp),
            enter = fadeIn(GlassMotion.fade()) + androidx.compose.animation.scaleIn(GlassMotion.settle(), 0.6f),
            exit = fadeOut(GlassMotion.fade()) + androidx.compose.animation.scaleOut(GlassMotion.fade(), 0.6f),
        ) {
            GlassIconButton(Icons.Rounded.ArrowDownward, "Back to the newest message", { pinned = true; scrollScope.launch { list.animateScrollToItem(Int.MAX_VALUE) } })
        }
        // The scroll edge effect under the bars (Apple: instead of a solid color under controls). The top one covers the whole top bar, so no text shows above the title.
        Box(Modifier.fillMaxWidth().height(topBar + GlassTokens.gap).align(Alignment.TopCenter).background(Brush.verticalGradient(listOf(p.content.copy(alpha = 0.92f), p.content.copy(alpha = 0.92f), p.content.copy(alpha = 0f)))))
        Box(Modifier.fillMaxWidth().height(110.dp).align(Alignment.BottomCenter).background(Brush.verticalGradient(listOf(p.content.copy(alpha = 0f), p.content.copy(alpha = 0.85f)))))
        // The running subagents. A background subagent has its result at once (mttyd marks it running): it runs until a notice
        // names its call.
        val subagents = remember(items) {
            val ended = items.mapNotNullTo(HashSet()) { (it as? ChatItem.Notice)?.tool }
            items.filterIsInstance<ChatItem.Tool>().filter { subagentWorking(it, ended) }
        }
        // The changes of the repo of this chat: the More menu has them in each git repo, with the count when files
        // changed. Each turn end looks again.
        val openChanges = LocalOpenChanges.current
        val folder = session?.path
        val gitNow = folder?.let { mttyd.git.status.collectAsState().value[it] }
        LaunchedEffect(folder, session?.busy) { if (folder != null && openChanges != null) mttyd.git.refresh(folder) }
        val changed = gitNow?.takeIf { it.repo }?.files?.size ?: 0
        val changes = openChanges != null && folder != null && gitNow?.repo == true
        // The caps say if this chat has a terminal (canOpenTerminal).
        val terminal = canOpenTerminal(session)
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
                modifier = Modifier.onSizeChanged { topBar = with(density) { it.height.toDp() } }.statusBarsPadding(),
            ) {
                // A bubble: the cat opens the app on this chat, before the usage ring (the user asked). Then the usage ring, then
                // More: the actions with no button of their own.
                if (onOpenApp != null) GlassOpenAppButton(onOpenApp)
                GlassUsageButton(usage, onClick = { usageOpen = true })
                // Two actions share the More menu. One action alone is its own button: a menu with one item is one tap too many.
                val changesLabel = if (changed == 0) "Changes" else "Changes ($changed ${if (changed == 1) "File" else "Files"})"
                if (changes && terminal) GlassMoreButton { close, fromHere ->
                    // Short words; the count of changed files is a grey number at the end (the user asked for short labels).
                    GlassMenuItem("Changes", Icons.Rounded.Difference, trailing = if (changed > 0) ({ Text("$changed", style = GlassTokens.subhead, color = p.secondary) }) else null) { close(); openChanges!!(folder!!, null) }
                    GlassMenuItem("Switch to Terminal", Icons.Rounded.Terminal) { close(); fromHere(); onTerminal() }
                }
                else if (terminal) GlassSwitchButton(Icons.Rounded.Terminal, "Switch to Terminal", onTerminal)
                else if (changes) GlassIconButton(Icons.Rounded.Difference, changesLabel, { openChanges!!(folder!!, null) })
                // The running subagents: the last button of the bar, at the right edge (the user asked). A small count only when more
                // than one runs; a tap opens the list. No subagent runs: no button. It grows in from the side, as a bar button comes.
                androidx.compose.animation.AnimatedVisibility(
                    subagents.isNotEmpty(),
                    enter = androidx.compose.animation.fadeIn(GlassMotion.fade()) + androidx.compose.animation.expandHorizontally(GlassMotion.settle()),
                    exit = androidx.compose.animation.fadeOut(GlassMotion.fade()) + androidx.compose.animation.shrinkHorizontally(GlassMotion.collapse()),
                ) {
                    Box {
                        GlassIconButton(Icons.Rounded.AccountTree, if (subagents.size == 1) "Open the subagent" else "Subagents: ${subagents.size}", { if (subagents.size == 1) subagentOpen = subagents.first() else subagentsOpen = true })
                        if (subagents.size > 1) GlassCountBadge(subagents.size)
                    }
                }
            }
            traceEnd()
        }
        // One subagent opens at once; with more, a small glass list (the user asked: no full screen page for a choice).
        if (subagentsOpen) SubagentsDialog(subagents, onPick = { subagentOpen = it }) { subagentsOpen = false }
        // The bottom: the permission card (when the agent asks) over the composer. Both are glass: they are controls.
        traceBegin("GlassChat:bottom")
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { bottomBar = with(density) { it.height.toDp() } }
                .navigationBarsPadding()
                .padding(horizontal = GlassTokens.margin, vertical = 8.dp),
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
            GlassReveal(!online) {
                Row(Modifier.fillMaxWidth().glass(RoundedCornerShape(GlassTokens.groupRadius)).padding(GlassTokens.margin), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GlassTokens.gap)) {
                    Icon(Icons.Rounded.CloudOff, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                    Text("No internet. Agents that use a cloud service wait until the phone is online again.", style = GlassTokens.footnote, color = p.label)
                }
            }
            // The last update stays drawn while the banner closes (the update is gone, or Not Now).
            var shownUpdate by remember { mutableStateOf(update) }
            if (update != null) shownUpdate = update
            GlassReveal(update != null && !updateHidden) { shownUpdate?.let { update -> Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(GlassTokens.groupRadius)).padding(GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${update.name} ${update.version} Is Ready", style = GlassTokens.headline, color = p.label)
                Text(
                    if (updating) "Updating. The next chat uses the new version." else "This chat runs ${update.have}. The update applies to the next chat.",
                    style = GlassTokens.footnote, color = p.secondary,
                )
                if (!updating) Row(horizontalArrangement = Arrangement.spacedBy(GlassTokens.gap)) {
                    Box(
                        Modifier.pressScale(GlassMotion.PRESS_PILL).weight(1f).heightIn(min = GlassTokens.hit).glassTint(RoundedCornerShape(50))
                            .clickable(role = Role.Button) { mttyd.agentSetup.install(update.agent) },
                        contentAlignment = Alignment.Center,
                    ) { Text("Update", style = GlassTokens.headline, color = p.accentText) }
                    Box(
                        Modifier.pressScale(GlassMotion.PRESS_PILL).weight(1f).heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).clickable(role = Role.Button) { updateHidden = true },
                        contentAlignment = Alignment.Center,
                    ) { Text("Not Now", style = GlassTokens.headline, color = p.label) }
                }
            } } }
            // The agent waits for something this screen has no card for (a sign-in, a dialog of Claude Code): the terminal has it.
            AnimatedVisibility(session?.waiting != null && session.prompt == null, enter = fadeIn(GlassMotion.fade()), exit = fadeOut(GlassMotion.fade())) {
                Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(GlassTokens.groupRadius)).padding(GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This Needs the Terminal", style = GlassTokens.headline, color = p.label)
                    Text(session?.waiting?.message.orEmpty(), style = GlassTokens.footnote, color = p.secondary, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    Box(
                        Modifier.pressScale(GlassMotion.PRESS_PILL).fillMaxWidth().heightIn(min = GlassTokens.hit).glassTint(RoundedCornerShape(50)).clickable(role = Role.Button, onClick = onTerminal),
                        contentAlignment = Alignment.Center,
                    ) { Text("Switch to Terminal", style = GlassTokens.headline, color = p.accentText) }
                    // A report of the screen for a bug: mttyd saves the pane and the state.
                    Box(
                        Modifier.pressScale(GlassMotion.PRESS_PILL).fillMaxWidth().heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).clickable(role = Role.Button) { mttyd.send("report", "session" to name) },
                        contentAlignment = Alignment.Center,
                    ) { Text("Save Report", style = GlassTokens.headline, color = p.label) }
                }
            }
            // The card keeps its last content while it slides out.
            var lastPrompt by remember { mutableStateOf<Prompt?>(null) }
            if (session?.prompt != null) lastPrompt = session.prompt
            AnimatedVisibility(
                session?.prompt != null,
                enter = slideInVertically(GlassMotion.settle()) { it / 2 } + fadeIn(GlassMotion.fade()),
                exit = slideOutVertically(GlassMotion.fade(Motion.SCREEN)) { it / 2 } + fadeOut(GlassMotion.fade()),
            ) { lastPrompt?.let { PermissionCard(it, mttyd, onTerminal) } }
            val shells = backgroundTasks(items, session)
            // The model and the effort of the chat, first in the row: a tap opens the sheet on the model. The effort shows always
            // where the agent has efforts: "default" when none is set (the agent's own default). The level alone, with no word
            // "effort" (the user asked): "Opus 5.5 · medium".
            val effortLabel = usage?.effort
                ?: if (sessionEfforts(session?.window, session?.caps, usage?.modelId, models).isNotEmpty()) "default" else null
            val modelLabel = session?.window?.takeIf { it != "shell" }?.let { w -> listOfNotNull(usage?.model ?: agentName(w), effortLabel).joinToString(" · ") }
            // The model line is a glass pill, so it reads over any bubble (the user asked). The shells pill sits on its right in the
            // same glass.
            val pill = Modifier.pressScale(GlassMotion.PRESS_PILL).heightIn(min = GlassTokens.chip).glass(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
            GlassReveal(shells.isNotEmpty()) {
                Row(Modifier.animateContentSize(GlassMotion.settle()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    GlassReveal(shells.isNotEmpty()) {
                        Row(
                            pill.clickable(role = Role.Button, onClickLabel = "Show the background tasks") { shellsOpen = true }.padding(horizontal = Space.md),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
                        ) {
                            val kinds = shells.map { taskIcon(it) }.distinct()
                            Icon(kinds.singleOrNull() ?: Icons.Rounded.Layers, null, Modifier.size(16.dp), tint = p.label)
                            Text(if (shells.size == 1) taskTitle(shells.first()).take(SESSION_TAB_MAX) else "${shells.size} tasks", style = GlassTokens.footnote, color = p.label, maxLines = 1)
                            // One task: its timer next to its name (how long it runs, or when a scheduled job runs next). With more,
                            // the count alone keeps the pill short; the sheet has the timer of each.
                            if (shells.size == 1) {
                                val now by rememberNow(true)
                                taskClock(shells.first(), now * 1000)?.let { Text(it, style = GlassTokens.footnote.copy(fontFeatureSettings = "tnum"), color = p.secondary, maxLines = 1) }
                            }
                        }
                    }
                }
            }
            // Attachments: one chip each; the cross removes it.
            GlassReveal(attachments.isNotEmpty()) { Row(Modifier.horizontalScroll(rememberScrollState()).animateContentSize(GlassMotion.settle()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                attachments.toList().forEach { path ->
                    if (GLASS_IMAGE.containsMatchIn(path)) { GlassAttachedImage(path, mttyd, { viewing = path }) { attachments.remove(path) }; return@forEach }
                    Row(
                        Modifier.pressScale(GlassMotion.PRESS_PILL).clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.12f)).clickable { attachments.remove(path) }.padding(horizontal = GlassTokens.gap, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        // mttyd adds 6 hex digits before the name so uploads do not collide. The user sees the name only.
                        Text(path.substringAfterLast('/').replace(UPLOAD_PREFIX, ""), style = GlassTokens.caption1, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp))
                        Icon(Icons.Rounded.Close, "Remove the attachment", Modifier.size(14.dp), tint = p.secondary)
                    }
                }
            } }
            // Slash commands: the list narrows as you type.
            val matching = if (draft.startsWith("/") && ' ' !in draft) commands.filter { it.name.startsWith(draft.drop(1), true) }.take(14) else emptyList()
            AnimatedVisibility(matching.isNotEmpty(), enter = fadeIn(GlassMotion.fade()), exit = fadeOut(GlassMotion.fade())) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    matching.forEach { c ->
                        Column(
                            Modifier.pressScale(GlassMotion.PRESS_PILL).clip(Corners.pill).background(p.label.copy(alpha = 0.12f)).clickable { draft = "/${c.name} " }.padding(horizontal = GlassTokens.gap, vertical = 6.dp),
                        ) {
                            Text("/${c.name}", style = GlassTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
                            if (c.description.isNotBlank()) Text(c.description, style = GlassTokens.caption1, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
                        }
                    }
                }
            }
            // The suggestion of Claude Code for the next message: one tap fills the box.
            val suggestion = session?.suggestion
            AnimatedVisibility(draft.isEmpty() && !suggestion.isNullOrBlank() && !(working != null || session?.busy == true), enter = fadeIn(GlassMotion.fade()), exit = fadeOut(GlassMotion.fade())) {
                Text(
                    suggestion.orEmpty(), Modifier.clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.10f)).clickable { draft = suggestion.orEmpty() }.padding(horizontal = GlassTokens.margin, vertical = 8.dp),
                    style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            // The message box, after the Claude app: one glass card. At rest it is one line: + at the start, the field, the mic and
            // the send button at the end. A focus or a draft grows it: the field takes the top, and a row under it holds +, the
            // model pill (model, effort, permission mode) and the buttons. The field never moves in the composition (only its
            // insets change), so it keeps the focus and the keyboard while the card grows.
            val busy = working != null || session?.busy == true
            var boxFocus by remember { mutableStateOf(false) }
            val grown = boxFocus || draft.isNotEmpty() || attachments.isNotEmpty()
            val sendShown = draft.isNotBlank() || attachments.isNotEmpty() || busy
            val waveShown = voiceOn && !sendShown && session?.ready == true
            val ends = (if (voiceOn) 1 else 0) + (if (sendShown || waveShown) 1 else 0)
            val insetStart by androidx.compose.animation.core.animateDpAsState(if (grown) GlassTokens.gap else BOX_BUTTON + Space.xs, GlassMotion.settle(), label = "boxStart")
            val insetEnd by androidx.compose.animation.core.animateDpAsState(if (grown) GlassTokens.gap else (BOX_BUTTON + 2.dp) * ends + Space.xs, GlassMotion.settle(), label = "boxEnd")
            val insetBottom by androidx.compose.animation.core.animateDpAsState(if (grown) BOX_BUTTON + Space.xs else 10.dp, GlassMotion.settle(), label = "boxBottom")
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).glass(RoundedCornerShape(GlassTokens.groupRadius)).padding(4.dp)) {
                Box(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = insetStart, end = insetEnd, top = 10.dp, bottom = insetBottom), contentAlignment = Alignment.CenterStart) {
                    if (draft.isEmpty()) Text(if (session?.external == true) OUTSIDE_LABEL else "Message", style = GlassTokens.body, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BasicTextField(
                        draft, { draft = it }, Modifier.fillMaxWidth().onFocusChanged { boxFocus = it.isFocused }.semantics { contentDescription = "Message" },
                        textStyle = GlassTokens.body.copy(color = p.label), cursorBrush = SolidColor(p.accent), maxLines = 6,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                    )
                }
                Row(Modifier.align(Alignment.BottomStart).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Box(
                    Modifier.pressScale().size(BOX_BUTTON).clip(CircleShape).clickable(role = Role.Button) { pick.launch(arrayOf("*/*")) }.semantics { contentDescription = "Attach a file" },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Add, null, Modifier.size(24.dp), tint = p.secondary) }
                // The model pill shows in the grown box: the model, the effort, then the permission mode in a colour (bypass red).
                // The rest of the row: the pill sits at its start, so a long model name ends in "…" only when the row is full.
                Box(Modifier.weight(1f)) { androidx.compose.animation.AnimatedVisibility(
                    grown && modelLabel != null,
                    enter = fadeIn(GlassMotion.fade()) + scaleIn(GlassMotion.settle(), initialScale = 0.9f), exit = fadeOut(GlassMotion.fade()),
                ) {
                    val modeName = session?.mode?.let { m -> PERMISSION_MODES.firstOrNull { it.first == m }?.second }
                    val modeInk = if (session?.mode == "bypassPermissions") MaterialTheme.colorScheme.error else p.accentText
                    Text(
                        androidx.compose.ui.text.buildAnnotatedString {
                            append(modelLabel.orEmpty())
                            if (modeName != null) { append(" · "); pushStyle(androidx.compose.ui.text.SpanStyle(color = modeInk)); append(modeName); pop() }
                        },
                        Modifier.pressScale(GlassMotion.PRESS_PILL).heightIn(min = GlassTokens.chip).clip(RoundedCornerShape(50)).background(p.label.copy(alpha = GlassTokens.SELECTED))
                            .clickable(role = Role.Button, onClickLabel = "Change the model") { modelFocus = "model"; modelOpen = true }
                            .padding(horizontal = Space.md, vertical = 8.dp),
                        style = GlassTokens.footnote, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                } }
                if (voiceOn) Box(
                    Modifier.pressScale().size(BOX_BUTTON).clip(CircleShape).clickable(role = Role.Button, enabled = session?.ready == true) {
                        when {
                            listening -> dictation.stop()
                            !dictation.available -> android.widget.Toast.makeText(context, "No speech service on this phone", android.widget.Toast.LENGTH_SHORT).show()
                            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED -> listen()
                            else -> { micFor = "dictation"; askMic.launch(android.Manifest.permission.RECORD_AUDIO) }
                        }
                    }.semantics { contentDescription = if (listening) "Stop listening" else "Speak a message" },
                    contentAlignment = Alignment.Center,
                ) {
                    // While it listens: an accent disc behind the mic that grows with the voice.
                    val pulse by androidx.compose.animation.core.animateFloatAsState(if (listening) 0.7f + 0.5f * voiceLevel else 0f, GlassMotion.fade(), label = "voice")
                    if (pulse > 0f) Box(Modifier.size(BOX_BUTTON).graphicsLayer { scaleX = pulse; scaleY = pulse }.clip(CircleShape).background(p.accent.copy(alpha = 0.25f)))
                    Icon(Icons.Rounded.Mic, null, Modifier.size(22.dp), tint = if (listening) p.accent else p.secondary)
                }
                // Voice mode, as the Claude app has it: the wave button sits where Send is while the box is empty.
                AnimatedVisibility(
                    waveShown,
                    enter = scaleIn(GlassMotion.settle(), initialScale = 0.6f) + fadeIn(GlassMotion.fade()) + androidx.compose.animation.expandHorizontally(GlassMotion.settle()),
                    exit = scaleOut(GlassMotion.fade(), targetScale = 0.6f) + fadeOut(GlassMotion.fade()) + androidx.compose.animation.shrinkHorizontally(GlassMotion.settle()),
                ) {
                    Box(
                        Modifier.padding(2.dp).pressScale().size(36.dp).clip(CircleShape).background(p.accent.copy(alpha = GlassTokens.FILL))
                            .clickable(role = Role.Button) {
                                when {
                                    !dictation.available -> android.widget.Toast.makeText(context, "No speech service on this phone", android.widget.Toast.LENGTH_SHORT).show()
                                    androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED -> voiceMode = true
                                    else -> { micFor = "voice"; askMic.launch(android.Manifest.permission.RECORD_AUDIO) }
                                }
                            }.semantics { contentDescription = "Voice mode" },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.GraphicEq, null, Modifier.size(20.dp), tint = p.accentText) }
                }
                AnimatedVisibility(
                    sendShown,
                    enter = scaleIn(GlassMotion.settle(), initialScale = 0.6f) + fadeIn(GlassMotion.fade()) + androidx.compose.animation.expandHorizontally(GlassMotion.settle()),
                    exit = scaleOut(GlassMotion.fade(), targetScale = 0.6f) + fadeOut(GlassMotion.fade()) + androidx.compose.animation.shrinkHorizontally(GlassMotion.settle()),
                ) {
                    // While the agent works and the box is empty the button stops the turn (a square); with text it sends.
                    val stop = draft.isBlank() && attachments.isEmpty() && busy
                    Box(
                        // Send is the accent (act now); Stop is red (it ends the turn). Both are a tint of their colour.
                        Modifier.padding(2.dp).pressScale().size(36.dp).clip(CircleShape).background((if (stop) MaterialTheme.colorScheme.error else p.accent).copy(alpha = GlassTokens.FILL))
                            .clickable(role = Role.Button) {
                                if (stop) mttyd.send("stop") else {
                                    // A message for a working agent waits in the queue; otherwise the bubble shows at once, with its
                                    // pictures in it (the user asked): the image items of the transcript take their place later.
                                    val shown = (listOf(draft.trim()) + attachments.filterNot { GLASS_IMAGE.containsMatchIn(it) }.map { "@$it" }).filter { it.isNotBlank() }.joinToString(" ")
                                    pinned = true
                                    mttyd.sendMessage(draft.trim(), attachments.toList(), shown, attachments.filter { GLASS_IMAGE.containsMatchIn(it) })
                                    draft = ""; attachments.clear()
                                }
                            }.semantics { contentDescription = if (stop) "Stop" else "Send" },
                        contentAlignment = Alignment.Center,
                    ) { Icon(if (stop) Icons.Rounded.Stop else Icons.Rounded.ArrowUpward, null, Modifier.size(20.dp), tint = if (stop) MaterialTheme.colorScheme.error else p.accentText) }
                }
                }
            }
        }
        // The errors of the agent show over the composer.
        snackbar?.let { GlassSnackbarHost(it, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomBar)) }
        subagentOpen?.let { t -> SubagentScreen(t) { subagentOpen = null } }
        if (voiceMode) {
            val prefs = remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
            val newest = items.lastOrNull { it is ChatItem.Reply && it.id != "live" } as ChatItem.Reply?
            // The live microphone, when the voice mode model is installed (Settings, Voice).
            val liveReady = mttyd.voiceStatus.collectAsState().value?.models?.any { it.id == "live" && it.installed } == true
            val live = remember(liveReady) { if (liveReady) LiveVoice(context, mttyd) else null }
            // The status can come after the screen opens: a new answer starts the screen again with the live microphone.
            androidx.compose.runtime.key(liveReady) { VoiceMode(
                dictation, live, busy = working != null || session?.busy == true, reply = newest?.let { it.key to it.text },
                voiceDir = prefs.getString(VoicePrefs.TTS_DIR, "").orEmpty(), speed = prefs.getFloat(VoicePrefs.TTS_SPEED, 1f),
                onSend = { text -> pinned = true; mttyd.sendMessage(text, emptyList(), text) },
            ) { voiceMode = false } }
        }
        GlassSheet(shellsOpen, onDismiss = { shellsOpen = false }) { _ -> GlassShells(backgroundTasks(items, session)) }
        GlassSheet(modelOpen, onDismiss = { modelOpen = false }) { _ ->
            GlassModels(
                mttyd, session?.window.orEmpty(), usage, modelsFor(models, session?.window), sessionEfforts(session?.window, session?.caps, usage?.modelId, models), session?.mode,
                onClose = { modelOpen = false; mttyd.kill(name); onClosed() },
                onAccounts = onAccounts?.let { go -> { modelOpen = false; go() } },
                session = session, onUsage = { modelOpen = false; usageOpen = true },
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
 * The rows of one chat in [GlassChat]. GlassChat keeps one bar and one composer for every chat, and a switch slides only this
 * list.
 * mttyd sends only the chat of the attached session: the list that slides out keeps its last rows.
 */
@Composable
private fun GlassChatRows(
    mttyd: Mttyd, state: SessionScreenState, attached: String?, live: List<ChatItem>, working: Working?, busy: Boolean,
    topBar: androidx.compose.ui.unit.Dp, bottomBar: androidx.compose.ui.unit.Dp, window: String? = null,
) {
    val name = state.name
    // The agent of the chat, when mttyd has a sign-in page for it: a "not signed in" error then gets a Sign In button.
    val agents by mttyd.agentSetup.agents.collectAsState()
    val signInAgent = agents.firstOrNull { it.id == window && (it.login || it.key != null) }
    var signingIn by remember { mutableStateOf(false) }
    signInAgent?.let { a ->
        AgentSignInSheet(mttyd, signingIn, a.id, a.name, keyName = a.key, onDone = { mttyd.agentSetup.refreshAgents() }, onDismiss = { signingIn = false })
    }
    val p = glassPalette()
    var kept by remember { mutableStateOf(live) }
    if (attached == name) SideEffect { kept = live }
    // A short reset with no rows (a new link, a status write) keeps the old rows (steadyItems).
    val items = steadyItems(if (attached == name) live else kept)
    MarkDrawn("switch:$name", "first rows drawn (${items.size})", attached == name && items.isNotEmpty())
    val list = state.glassScroll.list
    // Compact tool steps (Settings, Appearance): a run of two or more tool calls in a row shows as one capsule.
    val compact = AppTheme.toolSteps == ToolSteps.Compact
    val runs = remember(items, compact) { toolRuns(items, compact) }
    // Images sent one after another show in one row. The first image of a run holds the whole run. The transcript puts the
    // images of a message right before its line: that run shows with the message, under its bubble ([bubbleImages]), not as a row.
    val (imageRuns, bubbleImages) = remember(items) {
        val runs = mutableMapOf<String, List<String>>()
        val inBubble = mutableMapOf<String, List<String>>()
        var first: String? = null
        for (item in items) {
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
    val reactions = remember(items) {
        val out = mutableMapOf<String, String>()
        var last: ChatItem? = null
        for (item in items) when {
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
    val rows = remember(items, runs, imageRuns, reactions) {
        val hidden = runs.values.flatMap { r -> r.drop(1).map { it.key } }.toSet()
        // imageRuns lists only the runs that show as their own row: the others are in a bubble.
        var after: String? = null // the user message or system line that the next reaction belongs to
        items.filter { item ->
            val placed = item is ChatItem.Reply && after != null && reactions.containsKey(after) && splitReaction(item.text).let { it.first != null && it.second.isBlank() }
            if (item is ChatItem.User || item is ChatItem.Notice) after = item.key else if (item !is ChatItem.Thinking && item !is ChatItem.Tool) after = null
            !placed && item.key !in hidden && (item !is ChatItem.Image || item.key in imageRuns)
        }
    }
    // The chat follows the end while it is pinned. A drag unpins it at once. A scroll of the user that rests at the
    // end pins it again. A send pins it. A scroll of the app does not change the flag.
    var pinned by state.glassScroll::pinned
    LaunchedEffect(list) {
        var dragged = false
        launch { list.interactionSource.interactions.collect { if (it is androidx.compose.foundation.interaction.DragInteraction.Start) { dragged = true; pinned = false } } }
        snapshotFlow { list.isScrollInProgress }.collect { moving -> if (!moving && dragged) { dragged = false; pinned = !list.canScrollForward } }
    }
    // Follow only when the list can scroll forward. A scroll of the user that rests at the end does not jump again.
    LaunchedEffect(list) {
        // Scroll by the gap, not to an item: a jump to an item lays out every row again, and the rows fade in (a flash).
        snapshotFlow { list.canScrollForward && pinned && !list.isScrollInProgress }.collect { if (it) list.scrollBy(1_000_000f) }
    }
    // A new message (yours or the agent's) glides into view; a bulk load (more than 3 rows) jumps.
    var count by remember { mutableStateOf(rows.size) }
    LaunchedEffect(rows.size) {
        val added = rows.size - count
        count = rows.size
        if (pinned && added in 1..3) list.animateScrollToItem(rows.size)
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    // The keyboard opens: the composer rises, and the list rises with it, so the message you answer stays in view.
    var lastBottom by remember { mutableStateOf(bottomBar) }
    LaunchedEffect(bottomBar) {
        val grow = bottomBar - lastBottom
        lastBottom = bottomBar
        if (grow > 0.dp && !pinned) list.scrollBy(with(density) { grow.toPx() })
    }
    traceBegin("GlassChat:list")
    LazyColumn(
        Modifier.fillMaxSize().markInFrame("switch:$name", "rows in a frame (${items.size})", attached == name && items.isNotEmpty()), list,
        contentPadding = PaddingValues(start = GlassTokens.margin, end = GlassTokens.margin, top = topBar + GlassTokens.gap, bottom = bottomBar + GlassTokens.gap),
        verticalArrangement = Arrangement.spacedBy(GlassTokens.gap),
    ) {
        items(rows, key = { it.key }) { item ->
            // A tool call and a run of calls share this slot: the size glides and the content cross-fades, so a pill never jumps.
            Box(Modifier.animateItem(fadeInSpec = GlassMotion.fade(Motion.SCREEN), placementSpec = GlassMotion.settle(), fadeOutSpec = GlassMotion.fade()).animateContentSize(GlassMotion.settle())) {
                // The Chat text setting (Appearance) scales the rows,.
                traceBegin("GlassChat:row")
                ChatTextScale {
                val run = runs[item.key]
                val popped = item.id == items.lastOrNull()?.id
                if (item is ChatItem.Image) GlassUserImages(imageRuns[item.key].orEmpty(), mttyd)
                else if (item is ChatItem.Tool) {
                    // The cross-fade runs only between one call and a run of calls. A new step or a result changes the run, not the key:
                    // The pill updates in place.
                    val lastRun = remember { arrayOfNulls<List<ChatItem.Tool>>(1) }
                    if (run != null) lastRun[0] = run
                    androidx.compose.animation.Crossfade(run != null, animationSpec = GlassMotion.fade(), label = "toolRun") { isRun ->
                        if (isRun) GlassToolRun(run ?: lastRun[0].orEmpty(), p) else GlassChatItem(item, p, mttyd, popped = popped)
                    }
                } else if (item is ChatItem.Failure && signInAgent != null && needsSignIn(item.text)) {
                    Column(verticalArrangement = Arrangement.spacedBy(GlassTokens.gap)) {
                        GlassChatItem(item, p, mttyd, popped = popped)
                        GlassButton("Sign In", icon = androidx.compose.material.icons.Icons.AutoMirrored.Rounded.Login, prominent = true) { signingIn = true }
                    }
                } else GlassChatItem(item, p, mttyd, popped = popped, reaction = reactions[item.key], images = bubbleImages[item.key].orEmpty())
                }
                traceEnd()
            }
        }
        // The agent works and no tool call of this turn spins: "Thinking" with a spinner below the last row, or the reason when the
        // agent waits. A running tool call shows its own spinner, so the chat never shows two (the user asked). A queued message
        // (a pending User row) does not start a turn.
        val toolSpins = items.asReversed().takeWhile { it !is ChatItem.User || it.id.startsWith(PENDING) }
            .any { it is ChatItem.Tool && it.result == null }
        item(key = "working") {
            androidx.compose.animation.AnimatedVisibility(
                (working != null || busy) && (!toolSpins || working?.detail != null),
                enter = fadeIn(GlassMotion.fade()) + androidx.compose.animation.expandVertically(GlassMotion.settle()),
                exit = fadeOut(GlassMotion.fade()) + androidx.compose.animation.shrinkVertically(GlassMotion.settle()),
            ) {
                Row(Modifier.padding(vertical = 4.dp).semantics(mergeDescendants = true) { contentDescription = "Working" }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WorkingSpinner(22)
                    // Why the agent waits: a failed request that goes again, with its cause and the time to the next try. An agent
                    // that reports no retries (Antigravity, Cursor, Hermes, DeepSeek) still gets a cause while the phone is offline.
                    val online by (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).syncNetwork.online.collectAsState()
                    val why = working?.detail ?: if (!online) "No internet. The agent waits for the network." else null
                    androidx.compose.animation.Crossfade(why, Modifier.weight(1f), animationSpec = GlassMotion.fade(), label = "workingWhy") { w ->
                        if (w != null) Text(w, style = GlassTokens.footnote, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        else ShimmerText("Thinking", style = GlassTokens.subhead, color = p.secondary)
                    }
                }
            }
        }
    }
    traceEnd()
}

/** The cat button of a bubble: it opens the app on this session. The Glass chat and the Glass terminal bar show it. */
@Composable
internal fun GlassOpenAppButton(onOpenApp: () -> Unit) {
    Box(
        Modifier.pressScale().size(GlassTokens.hit).glass(CircleShape).clickable(role = Role.Button, onClickLabel = "Open mtty", onClick = onOpenApp)
            .semantics { contentDescription = "Open mtty" },
        contentAlignment = Alignment.Center,
    ) { LogoHead(20, glassPalette().label) }
}

/** The colors of the Glass style for the current system look. */
@Composable
internal fun glassPalette() = glassPaletteOf()

/** How far the reaction mark hangs below the bubble. The mark is about 26 dp high: it overlaps the 10 dp edge padding by 8 dp. */
private val REACTION_DROP = 18.dp

@Composable
internal fun GlassChatItem(item: ChatItem, p: GlassTokens.Palette, mttyd: Mttyd, popped: Boolean = false, reaction: String? = null, images: List<String> = emptyList()) {
    CountRedraws("GlassChatItem")
    when (item) {
        // Mine: the accent, with dark text (contrast above 7:1). Yours: grey. The bubble is how a person sees whose turn it is.
        is ChatItem.User -> {
            // A message that waits for the running turn: its bubble says "Queued", and a tap takes it back to the box.
            val queuedNow = mttyd.queue.collectAsState().value.let { mttyd.queuedOf(item) }
            val failed = item.send == Send.Failed
            Column(
                Modifier.fillMaxWidth().let { m ->
                    when {
                        failed -> m.clickable(role = Role.Button, onClickLabel = "Send again") { mttyd.retry(item) }
                        queuedNow != null -> m.clickable(role = Role.Button, onClickLabel = "Edit the queued message") { mttyd.takeBack(queuedNow) }
                        else -> m
                    }
                },
                horizontalAlignment = Alignment.End,
            ) {
            // The pictures show under the bubble, with no bubble around them (the user asked): those of the transcript, else those of
            // a message on its way or queued.
            val pics = images.ifEmpty { item.images }
            val text = remember(item.text) { cleanPaste(item.text) }
            // On the accent tint the default accent wash of a selection would vanish: a wash of the label colour shows.
            androidx.compose.runtime.CompositionLocalProvider(LocalTextSelectionColors provides TextSelectionColors(p.label, p.label.copy(alpha = 0.3f))) {
                // The reaction of the agent hangs from the lower edge of the bubble, near its right corner, as WhatsApp and Slack
                // show it. It covers only the edge padding of the bubble, never the text, also on a bubble of one short word.
                if (text.isNotBlank()) Box(Modifier.padding(bottom = if (reaction != null) REACTION_DROP else 0.dp)) {
                    Box(Modifier.widthIn(max = 300.dp).popIn(popped).clip20().background(p.accent.copy(alpha = GlassTokens.FILL)).animateContentSize(GlassMotion.settle())) {
                        SelectionContainer {
                            Text(
                                text, Modifier.padding(horizontal = GlassTokens.margin, vertical = 10.dp),
                                style = GlassTokens.subhead, color = p.label, // the size of a reply
                            )
                        }
                    }
                    if (reaction != null) ReactionMark(reaction, p)
                }
                // The text first, the pictures under it (the user asked).
                if (pics.isNotEmpty()) Box(Modifier.padding(top = if (text.isNotBlank()) 6.dp else 0.dp).popIn(popped)) { GlassImageRow(pics, mttyd) }
            }
            // A clock while the message is on its way, a check when the window or its queue has it, then the time.
            // A failed message is red and a tap sends it again.
            val sending = item.send == Send.Sending || (item.send == null && item.id.startsWith(PENDING))
            val error = MaterialTheme.colorScheme.error
            Row(Modifier.padding(top = 2.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(
                    when { failed -> Icons.Rounded.ErrorOutline; sending -> Icons.Rounded.Schedule; else -> Icons.Rounded.Done },
                    null, Modifier.size(12.dp), tint = if (failed) error else p.secondary,
                )
                Text(
                    when {
                        failed -> "Not sent · tap to send again" + (item.error?.let { " · $it" } ?: "")
                        queuedNow != null -> "Queued · tap to edit"
                        sending -> "Sending"
                        item.send == Send.Sent -> "Sent"
                        else -> item.ts?.let { formatTime(it) } ?: "Delivered"
                    },
                    style = GlassTokens.caption1, color = when { failed -> error; queuedNow != null -> p.accentText; else -> p.secondary },
                )
            }
            }
        }
        is ChatItem.Reply -> splitReaction(item.text).takeIf { it.first != null && it.second.isBlank() }?.let { (r, _) ->
            // A quick reaction of the agent: a small pill under your bubble, on its side.
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Text(r!!, Modifier.popIn(popped).clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.10f)).padding(horizontal = GlassTokens.gap, vertical = 4.dp), style = GlassTokens.body)
            }
        } ?: Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // A quick reaction before the text sits on your message, not in this bubble.
            val body = splitReaction(item.text).second
            // A streaming reply shows at a steady pace (smoothReveal), for every agent; the final reply finishes it.
            val shown = smoothReveal(item.key, body, item.id == "live")
            val live = item.id == "live" || shown.length < body.length
            // The text of a reply sits on the ground with no bubble (the user asked, after the Claude app): only your messages and
            // the thinking text have bubbles. Images go in their own row between the text parts.
            val parts = remember(shown) { replyParts(shown) }
            parts.forEachIndexed { i, part -> when (part) {
                is ReplyPart.Pictures -> Box(Modifier.popIn(popped)) { GlassImageRow(part.srcs, mttyd, start = true) }
                is ReplyPart.Text -> Box(Modifier.fillMaxWidth().popIn(popped).padding(horizontal = REPLY_INSET)) {
                    // Inline code, file names and links take the accent,. The Glass theme keeps `primary` neutral for controls.
                    // Remember the scheme: a new one on each recomposition rebuilt every reply on each key, keyboard frame and tool call.
                    // One scheme while the theme and accent stay.
                    val base = MaterialTheme.colorScheme
                    val scheme = remember(base, p.accentText) { base.copy(primary = p.accentText) }
                    // MaterialTheme sets the selection colours from `primary`: keep the neutral selection of the app theme.
                    val selection = androidx.compose.foundation.text.selection.LocalTextSelectionColors.current
                    MaterialTheme(colorScheme = scheme) {
                        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.text.selection.LocalTextSelectionColors provides selection) {
                            SelectionContainer { Markdown(part.md, live = live && i == parts.lastIndex, selectable = false) }
                        }
                    }
                }
            } }
            // The copy button and the time, under a finished reply.
            if (item.id != "live") Row(Modifier.offset(x = REPLY_INSET - REPLY_ACTION_PAD), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                GlassCopy(body, p)
                GlassReadAloud(item.key, body, p)
                item.ts?.let { Text(formatTime(it), style = GlassTokens.caption1, color = p.secondary) }
            }
        }
        // What the agent writes between tool calls: shown whole, as a response, in the grey of the agent bubble (dimmer text: it is not the answer).
        is ChatItem.Thinking -> Box(Modifier.fillMaxWidth(0.94f)) { Box(Modifier.popIn(popped).clip20().background(p.label.copy(alpha = 0.10f)).padding(horizontal = GlassTokens.margin, vertical = 10.dp)) {
            // Trimmed: the thinking text can end in blank lines.
            SelectionContainer { Text(item.text.trim().ifBlank { "Thinking" }, style = GlassTokens.subhead, color = p.secondary) }
        } }
        // A new call pops in, as a new bubble does.
        is ChatItem.Tool -> Box(Modifier.popIn(popped)) { planSteps(item)?.let { GlassPlanCard(it, p) } ?: GlassToolCapsule(item, p) }
        is ChatItem.Failure -> Text(item.text, style = GlassTokens.subhead, color = Color(0xFFFF453A))
        // A system line (a recap, a finished task, a scheduled prompt): a full message, in grey text, so it reads whole.
        // A short line (a finished task) is a small grey caption, not a bubble. A recap or a long text reads whole, as below.
        // A reaction of the agent to the line hangs from its lower edge, as on your bubble.
        is ChatItem.Notice -> Box(Modifier.padding(bottom = if (reaction != null) REACTION_DROP else 0.dp)) {
            if (item.task) GlassTaskNotice(item, Modifier.popIn(popped), p)
            else if (item.text.length <= 110) Text(item.text, Modifier.popIn(popped).padding(horizontal = 4.dp, vertical = if (reaction != null) 4.dp else 0.dp), style = GlassTokens.caption1, color = p.secondary, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            else Box(Modifier.fillMaxWidth(0.94f)) { Box(Modifier.popIn(popped).clip20().background(p.label.copy(alpha = 0.06f)).padding(horizontal = GlassTokens.margin, vertical = 10.dp)) {
                Text(item.text, style = GlassTokens.subhead, color = p.secondary)
            } }
            if (reaction != null) ReactionMark(reaction, p)
        }
        is ChatItem.Image -> GlassUserImages(listOf(item.src), mttyd)
    }
}

/**
 * A task notification: a background task ended, or a monitor saw an event. Its own row, not a bubble: an icon that says how
 * (green done, red failed, grey stopped, a bell for an event), the summary, and the event text in a code box.
 */
@Composable
private fun GlassTaskNotice(item: ChatItem.Notice, modifier: Modifier, p: GlassTokens.Palette) {
    val (icon, tint, said) = when (item.status) {
        null, "" -> Triple(Icons.Rounded.Notifications, p.accent, "Event")
        "completed" -> Triple(Icons.Rounded.CheckCircle, p.green, "Done")
        "failed" -> Triple(Icons.Rounded.ErrorOutline, MaterialTheme.colorScheme.error, "Failed")
        else -> Triple(Icons.Rounded.Stop, p.secondary, "Stopped")
    }
    Row(
        modifier.fillMaxWidth(0.94f).clip(RoundedCornerShape(GlassTokens.fieldRadius)).background(p.label.copy(alpha = 0.06f))
            .semantics(mergeDescendants = true) {}.padding(horizontal = GlassTokens.gap, vertical = Space.sm),
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        Icon(icon, said, Modifier.padding(top = 2.dp).size(16.dp), tint = tint)
        Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Text(item.text, style = GlassTokens.footnote, color = p.secondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
            item.event?.let {
                Text(
                    it, Modifier.clip(RoundedCornerShape(Space.xs)).background(p.label.copy(alpha = 0.06f)).padding(horizontal = Space.sm, vertical = Space.xxs),
                    style = GlassTokens.footnote.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace), color = p.label, maxLines = 6, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The reaction of the agent on a bubble: a small pill at the lower edge, near the right corner. Call it in the Box of the bubble. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.ReactionMark(reaction: String, p: GlassTokens.Palette) {
    Text(
        reaction,
        Modifier.align(Alignment.BottomEnd).offset(x = -GlassTokens.margin, y = REACTION_DROP).popIn(true).clip(RoundedCornerShape(50))
            .background(p.group).border(1.dp, p.content, RoundedCornerShape(50)).padding(horizontal = 6.dp, vertical = 2.dp)
            .semantics { contentDescription = "The agent reacted $reaction" },
        style = GlassTokens.subhead,
    )
}

/** Read Aloud under a reply, when Settings, Voice has a voice folder: mttyd speaks it offline; a second tap stops it. */
@Composable
private fun GlassReadAloud(key: String, text: String, p: GlassTokens.Palette) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
    val dir = rememberPref(prefs, VoicePrefs.TTS_DIR) { it.getString(VoicePrefs.TTS_DIR, "").orEmpty() }
    if (!dir.startsWith("/")) return
    val speaker = (context.applicationContext as App).speaker
    val playing = speaker.speaking.collectAsState().value == key
    val label = if (playing) "Stop reading" else "Read aloud"
    Box(
        Modifier.pressScale().size(32.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = label) {
            if (playing) speaker.stop() else speaker.say(key, text, dir, prefs.getFloat(VoicePrefs.TTS_SPEED, 1f))
        }.semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.animation.Crossfade(playing, label = "readAloud") { on ->
            Icon(if (on) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp, null, Modifier.size(16.dp), tint = p.secondary)
        }
    }
}

/** A small copy button under a reply: it puts the text on the clipboard. */
@Composable
private fun GlassCopy(text: String, p: GlassTokens.Palette) {
    val view = androidx.compose.ui.platform.LocalView.current
    Box(
        Modifier.pressScale().size(32.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = "Copy the reply") {
            view.context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Reply", text))
            view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
        }.semantics { contentDescription = "Copy the reply" },
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp), tint = p.secondary) }
}

/** A new bubble grows in from 92 % with a small overshoot (a spring). With Reduce Motion it just appears. */
@Composable
private fun Modifier.popIn(newest: Boolean): Modifier {
    val reduced = Motion.reduced()
    val scale = remember { androidx.compose.animation.core.Animatable(if (newest && !reduced) 0.92f else 1f) }
    LaunchedEffect(Unit) { if (scale.value != 1f) scale.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 500f)) }
    return this.graphicsLayer { scaleX = scale.value; scaleY = scale.value; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f) }
}

private fun Modifier.clip20() = this.then(Modifier.clip(RoundedCornerShape(GlassTokens.groupRadius)))

/**
 * The agent asks for permission (Apple: an alert gives critical information needed now; at most 3 buttons; the first choice is the
 * prominent one; no "OK"). A form of questions needs the terminal: this card says so.
 */
/** "18:00" today, "Mon 18:00" on another day. [at]: seconds since 1970. */
private fun limitTime(at: Long): String {
    val ms = at * 1000
    val sameDay = android.text.format.DateUtils.isToday(ms)
    return java.text.SimpleDateFormat(if (sameDay) "HH:mm" else "EEE HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ms))
}

/**
 * An agent hit a usage limit. The card says when the chat continues by itself (every limit waits), with Don't Continue.
 * A Claude Code chat also gets each other account: its last seen use, or its own reset when it is at a limit too.
 */
@Composable
private fun LimitCard(limit: UsageLimit, session: Session, mttyd: Mttyd, onHide: () -> Unit) {
    val p = glassPaletteOf()
    val claude = session.window.startsWith("claude")
    val here = if (claude) ClaudeAccountNames.byHarness[session.window] ?: if (session.window == "claude") "Main" else session.window.removePrefix("claude_") else agentLabel(session.window)
    val at = limit.at ?: limit.resetsAt
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(GlassTokens.groupRadius)).padding(GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Usage Limit Reached", style = GlassTokens.headline, color = p.label)
        // Every limit waits by itself: the last message goes again a minute after the reset, or every 15 minutes when no reset is known.
        Text(
            when {
                limit.wait && at != null && limit.retry -> "$here named no reset time. Continues automatically: the next try is at ${limitTime(at)}."
                limit.wait && at != null -> "Continues automatically at ${limitTime(at)}, when $here can work again."
                limit.resetsAt != null -> "$here can work again at ${limitTime(limit.resetsAt)}."
                else -> "$here is at its usage limit."
            },
            style = GlassTokens.footnote, color = p.secondary,
        )
        if (claude && limit.accounts.isEmpty()) {
            Text("Add a second account in Settings, Claude Code accounts, to go on with this chat now.", style = GlassTokens.footnote, color = p.secondary)
        }
        // A restart ends the shells and subagents that run in the background.
        if (session.shells > 0 && limit.accounts.isNotEmpty()) Text("A switch stops the shells that run in the background.", style = GlassTokens.footnote, color = p.secondary)
        limit.accounts.forEach { a ->
            val blocked = a.resetsAt != null
            val note = when {
                blocked -> "At its limit until ${limitTime(a.resetsAt!!)}"
                !a.signedIn -> "Not signed in yet"
                a.used == null -> "Usage unknown"
                else -> "${a.used} % used"
            }
            Column(
                Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit).glassTint(RoundedCornerShape(GlassTokens.groupRadius), !blocked)
                    .then(if (blocked) Modifier else Modifier.clickable(role = Role.Button) { mttyd.send("account", "session" to session.name, "to" to a.harness, "retry" to true) })
                    .padding(horizontal = GlassTokens.margin, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Text("Continue on ${a.name}", style = GlassTokens.headline, color = if (blocked) p.secondary else p.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(note, style = GlassTokens.footnote, color = p.secondary, maxLines = 1)
            }
        }
        if (limit.wait) {
            GlassButton("Don't Continue", Modifier.fillMaxWidth(), icon = Icons.Rounded.Close) {
                mttyd.send("limit-wait", "session" to session.name, "on" to false)
            }
            Text("A new message of yours also ends the wait.", style = GlassTokens.footnote, color = p.secondary)
        } else {
            val next = limit.resetsAt ?: (System.currentTimeMillis() / 1000 + 15 * 60)
            GlassButton("Continue at ${limitTime(next)}", Modifier.fillMaxWidth(), icon = Icons.Rounded.Schedule) {
                mttyd.send("limit-wait", "session" to session.name, "resetsAt" to next, "on" to true)
            }
        }
        Box(
            Modifier.pressScale(GlassMotion.PRESS_PILL).fillMaxWidth().heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).clickable(role = Role.Button, onClick = onHide),
            contentAlignment = Alignment.Center,
        ) { Text("Hide", style = GlassTokens.headline, color = p.label) }
    }
}

@Composable
private fun PermissionCard(prompt: Prompt, mttyd: Mttyd, onTerminal: () -> Unit) {
    val p = glassPalette()
    // A text option ("Type something") opens a field; its text goes in with the answer.
    var typing by remember(prompt) { mutableStateOf<Int?>(null) }
    var text by remember(prompt) { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(GlassTokens.groupRadius)).padding(GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (prompt.question.isNotBlank()) Text(prompt.question, style = GlassTokens.headline, color = p.label, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (prompt.detail.isNotBlank()) Text(prompt.detail, style = GlassTokens.footnote, color = p.secondary, maxLines = 4, overflow = TextOverflow.Ellipsis)
        if (prompt.kind == "form") { GlassForm(prompt, mttyd); return@Column }
        fun pick(i: Int, label: String) { if (isTypedOption(label)) typing = i else mttyd.send("answer", "index" to i) }
        val (buttons, rest) = promptLayout(prompt.options)
        buttons.forEach { (i, label) ->
            Box(
                Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50))
                    .background(if (i == 0) p.accent.copy(alpha = GlassTokens.FILL) else p.label.copy(alpha = 0.10f))
                    .clickable(role = Role.Button) { pick(i, label) },
                contentAlignment = Alignment.Center,
            ) { Text(if (isTypedOption(label)) "Type Something" else label, style = GlassTokens.headline, color = if (i == 0) p.accentText else p.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = GlassTokens.margin)) }
        }
        // The other choices ("always allow" rules, a long list read from the screen) as small rows in a list that scrolls.
        if (rest.isNotEmpty()) Column(Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
            rest.forEach { (i, label) ->
                Box(
                    Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(GlassTokens.fieldRadius))
                        .clickable(role = Role.Button) { pick(i, label) }.padding(horizontal = GlassTokens.gap),
                    contentAlignment = Alignment.CenterStart,
                ) { Text(if (isTypedOption(label)) "Type something" else label, style = GlassTokens.subhead, color = p.label, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        }
        typing?.let { i ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, Modifier.weight(1f), placeholder = { Text("Your answer") }, singleLine = true)
                GlassButton("Send", prominent = true, enabled = text.isNotBlank()) { mttyd.send("answer", "index" to i, "text" to text.trim()) }
            }
        }
        // A choice read from the screen can be a picker the app does not know: the terminal shows it whole.
        if (prompt.kind != "permission") Box(
            Modifier.pressScale(GlassMotion.PRESS_PILL).fillMaxWidth().heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).clickable(role = Role.Button, onClick = onTerminal),
            contentAlignment = Alignment.Center,
        ) { Text("Switch to Terminal", style = GlassTokens.subhead, color = p.secondary) }
    }
}

/** "Type something" (Claude Code): the option takes a text answer. */
internal fun isTypedOption(label: String) = label.startsWith("Type something", ignoreCase = true)

/**
 * The buttons and the small rows of a prompt. At most 3 buttons (Apple: an alert has up to 3): with more choices, the first, the
 * second and the last (the way to say no) are buttons, and the others are rows. Every choice stays in reach.
 */
internal fun promptLayout(options: List<String>): Pair<List<Pair<Int, String>>, List<Pair<Int, String>>> {
    val all = options.mapIndexed { i, l -> i to l }
    if (options.size <= 3) return all to emptyList()
    val buttons = listOf(all[0], all[1], all.last())
    return buttons to all.filter { it !in buttons }
}

/** The pictures of a message with no words, at the right, with no bubble around them. */
@Composable
private fun GlassUserImages(srcs: List<String>, mttyd: Mttyd) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        GlassImageRow(srcs, mttyd)
    }
}

/**
 * The images of one message. One image fits in a box of [Sizes.image] on each side and keeps its shape. Two or more are square
 * thumbnails ([Sizes.thumbnail]) in one row, as many as fit the width; when more are left, the last thumbnail shows "+N" for the
 * rest. A tap opens the viewer (zoom and drag), which holds every image of the chat, so the rest are a swipe away there.
 * [start]: at the left, for the images of an agent reply; else at the right.
 */
@Composable
private fun GlassImageRow(srcs: List<String>, mttyd: Mttyd, start: Boolean = false) {
    val open = LocalOpenImage.current
    val p = glassPalette()
    val corner = RoundedCornerShape(GlassTokens.groupRadius)
    val gap = 6.dp
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = if (start) Alignment.CenterStart else Alignment.CenterEnd) {
        val fit = ((maxWidth + gap) / (Sizes.thumbnail + gap)).toInt().coerceAtLeast(1)
        val shown = if (srcs.size > fit) srcs.take(fit) else srcs
        val rest = srcs.size - shown.size
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            shown.forEachIndexed { i, src ->
                LaunchedEffect(src) { mttyd.image(src) }
                val thumb = srcs.size > 1
                val more = if (i == shown.lastIndex && rest > 0) rest + 1 else 0
                val label = when { more > 0 -> "Open the images, $more more"; start -> "Image from the agent"; else -> "Image you sent" }
                val tap = Modifier.clip(corner).clickable(role = Role.Button, onClickLabel = "Open the image") { open(src) }.semantics { contentDescription = label }
                Box(if (thumb) Modifier.size(Sizes.thumbnail) else Modifier.sizeIn(maxWidth = Sizes.image, maxHeight = Sizes.image), contentAlignment = Alignment.Center) {
                    when (val pic = mttyd.images[src] ?: Pic.Loading) {
                        Pic.Loading -> Box((if (thumb) Modifier.fillMaxSize() else Modifier.size(Sizes.image)).clip(corner).background(p.label.copy(alpha = 0.08f)))
                        is Pic.Failed -> Text("Cannot show the image", style = GlassTokens.footnote, color = p.secondary)
                        is Pic.Ready -> androidx.compose.foundation.Image(
                            pic.bitmap, null, (if (thumb) Modifier.fillMaxSize() else Modifier).then(tap),
                            contentScale = if (thumb) androidx.compose.ui.layout.ContentScale.Crop else androidx.compose.ui.layout.ContentScale.Fit,
                        )
                    }
                    if (more > 0) Box(Modifier.matchParentSize().clip(corner).background(GlassTokens.scrim), contentAlignment = Alignment.Center) {
                        Text("+$more", style = GlassTokens.title2, color = GlassTokens.onScrim)
                    }
                }
            }
        }
    }
}

/** An image in the composer: a small square thumbnail. A tap opens it; the X removes it. */
@Composable
private fun GlassAttachedImage(path: String, mttyd: Mttyd, onOpen: () -> Unit, onRemove: () -> Unit) {
    val p = glassPalette()
    LaunchedEffect(path) { mttyd.image(path) }
    val pic = mttyd.images[path]
    Box(Modifier.padding(top = 6.dp, end = 6.dp)) {
        Box(Modifier.size(56.dp).clip(Corners.medium).background(p.label.copy(alpha = 0.12f)).clickable(role = Role.Button, onClickLabel = "Open the image", onClick = onOpen)) {
            if (pic is Pic.Ready) androidx.compose.foundation.Image(pic.bitmap, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        }
        Box(
            Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-6).dp).size(22.dp).clip(CircleShape).background(p.content)
                .clickable(role = Role.Button, onClickLabel = "Remove the image", onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Close, "Remove the image", Modifier.size(12.dp), tint = p.label) }
    }
}

/**
 * The questions of a form (Claude Code asks several things at once). Each question has its options as capsules; one pick, or many for a
 * multi-select question. "Send" is prominent and needs an answer for every question. "Skip" closes the form with no answer.
 */
@Composable
private fun GlassForm(prompt: Prompt, mttyd: Mttyd) {
    val p = glassPalette()
    var picks by remember(prompt.question) { mutableStateOf<Map<String, Set<String>>>(emptyMap()) }
    val ready = prompt.form.all { picks[it.question].orEmpty().isNotEmpty() }
    Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(GlassTokens.gap)) {
        prompt.form.forEach { q ->
            Text(q.question, style = GlassTokens.headline, color = p.label)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                q.options.forEach { o ->
                    val on = o.label in picks[q.question].orEmpty()
                    val bg by androidx.compose.animation.animateColorAsState(if (on) p.accent.copy(alpha = GlassTokens.FILL) else p.label.copy(alpha = 0.10f), GlassMotion.fade(), label = "formOption")
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit).clip(Corners.medium).background(bg)
                            .clickable(role = Role.Checkbox) {
                                val now = picks[q.question].orEmpty()
                                picks = picks + (q.question to if (q.multi) (if (on) now - o.label else now + o.label) else setOf(o.label))
                            }.padding(horizontal = GlassTokens.margin, vertical = 10.dp),
                    ) {
                        Text(o.label, style = GlassTokens.body, color = if (on) p.accentText else p.label)
                        if (o.description.isNotBlank()) Text(o.description, style = GlassTokens.footnote, color = p.secondary)
                    }
                }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier.weight(1f).heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.10f))
                .clickable(role = Role.Button) { mttyd.send("answer", "index" to -1) },
            contentAlignment = Alignment.Center,
        ) { Text("Skip", style = GlassTokens.headline, color = p.label) }
        Box(
            Modifier.pressScale(GlassMotion.PRESS_PILL).weight(1f).heightIn(min = GlassTokens.hit).glassTint(RoundedCornerShape(50), ready)
                .clickable(enabled = ready, role = Role.Button) {
                    mttyd.send("answer", "index" to -1, "answers" to org.json.JSONObject(picks.mapValues { it.value.joinToString(", ") }))
                },
            contentAlignment = Alignment.Center,
        ) { Text("Send", style = GlassTokens.headline, color = if (ready) p.accentText else p.secondary) }
    }
}

/**
 * The head of the chat sheet: the agent mark, the full title and the folder; up to 3 usage tiles in the order of the Usage page
 * (a tap opens it). The tiles show the limits while the user picks a model or an account below. The sheet has no Usage or
 * Terminal button: the bar over the chat has both (the usage ring, the terminal button), and the sheet only changes the chat.
 */
@Composable
private fun ChatSheetHead(s: Session, usage: Usage?, onUsage: (() -> Unit)?) {
    val p = glassPalette()
    val now by rememberNow(usage?.cache != null)
    val tiles = usage?.let { u -> UsageOrder.sort(usageBars(u, now).filter { it.key != "memory" && (it.key != "context" || u.context != null) }, rememberUsageOrder()).take(3) }.orEmpty()
    GlassGroup {
        row {
            Column(Modifier.padding(GlassTokens.margin)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    brandOfHarness(s.window)?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, p.label, 36.dp); Spacer(Modifier.width(GlassTokens.gap)) }
                    Column(Modifier.weight(1f)) {
                        Text(s.title.ifBlank { s.name }, style = GlassTokens.headline, color = p.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(agentLabel(s.window), s.path.substringAfterLast('/').ifEmpty { "root" }, if (s.headless) "Chat only" else null).joinToString(" · "),
                            style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (tiles.isNotEmpty()) {
                    Spacer(Modifier.height(GlassTokens.margin))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        tiles.forEach { b ->
                            val high = b.warm == null && b.percent >= 90f
                            val ink = if (high) MaterialTheme.colorScheme.error else p.label
                            Column(
                                Modifier.weight(1f).clip(RoundedCornerShape(GlassTokens.gap)).background(p.separator)
                                    .let { m -> if (onUsage != null) m.clickable(role = Role.Button, onClickLabel = "Open usage", onClick = onUsage) else m }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(usageIcon(b.key), null, Modifier.size(14.dp), tint = p.secondary)
                                    Spacer(Modifier.width(4.dp))
                                    Text(glassTitle(b.label), style = GlassTokens.caption1, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(b.value ?: "${b.percent.toInt()} %", style = GlassTokens.headline, color = ink, maxLines = 1)
                                Spacer(Modifier.height(4.dp))
                                GlassBar(b.percent / 100f, color = ink)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Two sheets of the chat. [focus] "model" (the model text over the message box): the model and the effort only. Hidden models stay
 * out, a long list gets a search field, effort shows only where the harness has it. Else the chat options: the head, the account,
 * the permission mode and the chat actions (the open chats are in the menu drawer); the model and the effort stay in their own sheet (the user asked).
 */
@Composable
private fun GlassModels(
    mttyd: Mttyd, window: String, usage: Usage?, models: Models?, levels: List<String>, mode: String?,
    onClose: () -> Unit, onAccounts: (() -> Unit)? = null,
    session: Session? = null, onUsage: (() -> Unit)? = null,
    agents: List<Agent> = emptyList(), onMove: ((String) -> Unit)? = null, focus: String? = null, onDone: () -> Unit,
) {
    val p = glassPalette()
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
    val hidden by remember { HiddenModels(prefs) }.map.collectAsState()
    val bypassAllowed by remember { LaunchPrefs(prefs) }.bypass.collectAsState()
    var query by remember { mutableStateOf("") }
    // The model text over the message box opens a short sheet: only the model and the effort (the user asked).
    val quick = focus == "model"
    Column(Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin).padding(bottom = Space.lg).verticalScroll(rememberScrollState())) {
        if (!quick) session?.let { ChatSheetHead(it, usage, onUsage) }
        if (quick && models == null) { GlassNote("Loading"); return@Column }
        val choices = models?.list.orEmpty().filter { it.usable && (it.id !in hidden[window].orEmpty() || selected(it, usage?.modelId)) }
        val shown = choices.filter { query.isBlank() || selected(it, usage?.modelId) || it.name.contains(query, true) || it.id.contains(query, true) }
        val pi = isPiHarness(window)
        val hasEffort = quick && levels.isNotEmpty()
        // No effort set: the agent uses its own default, as the bar says ("default").
        val effort = usage?.effort ?: "default"
        // One row open at a time: closed rows show the value in use, so the sheet stays short and Close Chat shows without a scroll.
        // Every row starts closed, also the model row of the short sheet (the user asked).
        var part by remember(focus) { mutableStateOf<String?>(null) }
        fun toggle(k: String) { part = if (part == k) null else k }
        val footer = listOfNotNull(
            "Claude Code also saves the model as the default for new chats.".takeIf { part == "model" && !pi && window != "opencode" && window != "codex" },
            "Bypass is off for this chat. Pick Bypass in New chat to use it in the next one.".takeIf { part == "mode" && !bypassAllowed },
            "The chat goes on with its history under the other account. It waits until the answer ends.".takeIf { part == "account" },
        ).joinToString(" ").ifEmpty { null }
        val accounts by mttyd.accountSetup.claudeAccounts.collectAsState()
        val claude = window == "claude" || window.startsWith("claude_")
        if (claude) LaunchedEffect(Unit) { mttyd.accountSetup.refreshClaude() }
        val showAccount = claude && accounts.size > 1 && !quick
        val showMode = mode != null && !quick
        if (quick || showAccount || showMode) GlassGroup(header = if (quick) null else "This chat", footer = footer) {
            if (quick) row {
                GlassExpandRow("Model", choices.firstOrNull { selected(it, usage?.modelId) }?.name ?: usage?.model, part == "model", { toggle("model") }, Icons.Rounded.Psychology) {
                    // A long list (pi lists every OpenRouter model) gets a search field. The model in use stays in the list.
                    if (choices.size > 10) GlassTheme {
                        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin), label = { Text("Search models") }, singleLine = true)
                    }
                    shown.forEach { m ->
                        val on = selected(m, usage?.modelId)
                        GlassRow(m.name, detail = m.note.ifBlank { null }, copy = false, trailing = { if (on) Icon(Icons.Rounded.Check, "In use", Modifier.size(22.dp), tint = p.accent) }) {
                            if (!on) { mttyd.send("model", "model" to m.id); onDone() }
                        }
                    }
                }
            }
            if (hasEffort) row {
                GlassExpandRow(if (pi) "Thinking" else "Effort", effort, part == "effort", { toggle("effort") }, Icons.Rounded.Speed) {
                    Box(Modifier.padding(horizontal = GlassTokens.margin).padding(bottom = GlassTokens.gap)) {
                        GlassSegmented(levels, effort, copy = false) { mttyd.send("effort", "level" to it) }
                    }
                }
            }
            // Claude Code with more than one account: the same chat goes on under another account (mttyd switchAccount).
            if (showAccount) row {
                GlassExpandRow("Account", accounts.firstOrNull { it.harness == window }?.name, part == "account", { toggle("account") }, Icons.Rounded.Person) {
                    accounts.forEach { a ->
                        val on = a.harness == window
                        GlassRow(a.name, detail = if (a.signedIn) null else "Not signed in yet", copy = false, trailing = { if (on) Icon(Icons.Rounded.Check, "In use", Modifier.size(22.dp), tint = p.accent) }) {
                            if (!on) { mttyd.send("account", "to" to a.harness); onDone() }
                        }
                    }
                }
            }
            if (showMode) row {
                GlassExpandRow("Permission mode", PERMISSION_MODES.firstOrNull { it.first == mode }?.second ?: mode, part == "mode", { toggle("mode") }, Icons.Rounded.Shield) {
                    PERMISSION_MODES.filter { it.first != "bypassPermissions" || bypassAllowed || mode == it.first }.forEach { (id, name) ->
                        GlassRow(name, detail = PERMISSION_HELP[id], trailing = { if (id == mode) Icon(Icons.Rounded.Check, "In use", Modifier.size(22.dp), tint = p.accent) }) {
                            if (id != mode) { mttyd.send("mode", "mode" to id); onDone() }
                        }
                    }
                }
            }
        }
        // Go on with another installed agent: the new chat gets this chat as its first message (Handoff.kt).
        if (quick) return@Column
        val others = agents.filter { it.installed && it.caps?.has("chat") != false && brandOfHarness(it.id) != brandOfHarness(window) }
        if (onMove != null && others.isNotEmpty()) {
            LaunchedEffect(Unit) { mttyd.agentSetup.refreshAgents() }
            GlassGroup(footer = "A new chat starts in this folder with the messages of this one. This chat stays open.".takeIf { part == "move" }) {
                row {
                    GlassExpandRow("Continue With Another Agent", null, part == "move", { toggle("move") }, Icons.Rounded.SwapHoriz) {
                        others.forEach { a ->
                            GlassRow(a.name, copy = false, leading = brandOfHarness(a.id)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, 22.dp) } }) { onMove(a.id) }
                        }
                    }
                }
            }
        } else if (onMove != null) LaunchedEffect(Unit) { mttyd.agentSetup.refreshAgents() }
        // OpenCode lists the models of the accounts that are connected: its chats get a way to the accounts page.
        if (window == "opencode" && onAccounts != null) GlassGroup(footer = "OpenCode lists the models of the connected accounts.") {
            row { GlassRow("OpenCode Accounts", icon = androidx.compose.material.icons.Icons.Rounded.Key, chevron = true, onClick = onAccounts) }
        }
        // The same action as the long press in Chats (Apple: a context menu item also exists in the main interface).
        GlassGroup(footer = "Ends the agent. The chat stays in History.") { row { GlassActionRow("Close Chat", icon = androidx.compose.material.icons.Icons.Rounded.Close, destructive = true, onClick = onClose) } }
    }
}

/**
 * A tool call: a capsule with the icon of the tool, its name and first argument, and its state at the end (a spinner while it
 * runs, a green check when done, a red mark on an error) with a chevron. A tap opens it in place and shows every argument and
 * the result, each in an inset box. A second tap closes it. The height change is animated.
 */
@Composable
internal fun GlassToolCapsule(item: ChatItem.Tool, p: GlassTokens.Palette) {
    val pic = pictureOf(item)
    // A Read of a picture starts open, so the picture shows at once (the user asked); closed, a thumbnail stays.
    var open by remember(item.id) { mutableStateOf(pic != null) }
    var steps by remember(item.id) { mutableStateOf(false) }
    if (steps) SubagentScreen(item) { steps = false }
    val error = MaterialTheme.colorScheme.error
    Column(
        Modifier.pressScale(if (open) GlassMotion.PRESS_CARD else GlassMotion.PRESS_PILL).animateContentSize(if (open) GlassMotion.settle() else GlassMotion.collapse()).clip(RoundedCornerShape(if (open) GlassTokens.groupRadius else 50.dp)).background(p.label.copy(alpha = 0.08f))
            .clickable(role = Role.Button, onClickLabel = if (open) "Close the tool call" else "Open the tool call") { open = !open }
            .heightIn(min = 40.dp).padding(horizontal = GlassTokens.margin, vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToolBadge(toolIcon(item.name), p)
            Text(item.name, style = GlassTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
            if (!open) Text(summary(item, null), Modifier.weight(1f, fill = false), style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!open && pic != null) ToolThumb(pic, p)
            if (!open) editTexts(item)?.let { (a, b) ->
                val d = remember(a, b) { DiffText.lineDiff(if (a.isEmpty()) emptyList() else DiffText.lines(a), DiffText.lines(b)) }
                Text("+${d.count { it.k == '+' }}", style = GlassTokens.footnote, color = p.green)
                Text("−${d.count { it.k == '-' }}", style = GlassTokens.footnote, color = error)
            }
            ToolState(toolRunning(item), item.error, open, p)
        }
        if (open) {
            val mono = GlassTokens.footnote.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            // An edit shows its change as a diff; the other fields stay as text.
            val edit = editTexts(item)
            item.input.forEach { (k, v) ->
                if (edit != null && k in EDIT_FIELDS) return@forEach
                Text(k, Modifier.padding(top = 8.dp, bottom = 4.dp), style = GlassTokens.caption1, color = p.secondary)
                ToolInset(v.take(TOOL_TEXT_MAX), mono, p.label, p)
            }
            if (edit != null) EditDiff(edit.first, edit.second, item.input["file_path"].orEmpty())
            // A Read of a picture shows the picture (tools.js gives every agent the Claude Code names), so a screenshot the
            // agent looked at is in the chat, not only its path.
            val mttyd = LocalMttyd.current
            if (pic != null && mttyd != null) Box(Modifier.padding(top = 8.dp)) { GlassImageRow(listOf(pic), mttyd, start = true) }
            Text("Result", Modifier.padding(top = 8.dp, bottom = 4.dp), style = GlassTokens.caption1, color = p.secondary)
            Box(Modifier.padding(bottom = 4.dp)) {
                ToolInset(item.result?.take(TOOL_TEXT_MAX)?.ifBlank { "No output" } ?: "Running", mono, if (item.error) error else p.label, p)
            }
            // A subagent has its own steps: they open as a chat of their own.
            if (item.subagent) GlassButton("Show Steps", Modifier.padding(top = 8.dp, bottom = 4.dp)) { steps = true }
        }
    }
}

/** The icon of a tool call in a round tint of the label colour (the tool kind, not its state). */
@Composable
private fun ToolBadge(icon: androidx.compose.ui.graphics.vector.ImageVector, p: GlassTokens.Palette) {
    Box(Modifier.size(GlassTokens.toolBadge).clip(CircleShape).background(p.label.copy(alpha = GlassTokens.TINT)), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(GlassTokens.toolIcon), tint = p.label)
    }
}

/**
 * The state of a tool call or a run, at the end of its capsule: a spinner while it runs, a green check when done, a red mark on
 * an error (the color rule), then a chevron that turns when it is [open]. The state changes cross-fade.
 */
@Composable
private fun ToolState(running: Boolean, error: Boolean, open: Boolean, p: GlassTokens.Palette) {
    val red = MaterialTheme.colorScheme.error
    val spec = GlassMotion.fade<Float>()
    androidx.compose.animation.Crossfade(when { error -> 2; running -> 0; else -> 1 }, animationSpec = spec, label = "toolState") { st ->
        when (st) {
            0 -> GlassSpinner(GlassTokens.toolIcon)
            1 -> Icon(Icons.Rounded.Check, "Done", Modifier.size(GlassTokens.toolIcon), tint = p.green)
            else -> Icon(Icons.Rounded.ErrorOutline, "Failed", Modifier.size(GlassTokens.toolIcon), tint = red)
        }
    }
    val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, GlassMotion.settle(), label = "toolChevron")
    Icon(Icons.Rounded.ExpandMore, null, Modifier.size(GlassTokens.toolIcon).graphicsLayer { rotationZ = turn }, tint = p.secondary)
}

/** An argument or the result of an open tool call: monospace text in an inset box, darker than the capsule. */
@Composable
private fun ToolInset(text: String, style: androidx.compose.ui.text.TextStyle, color: Color, p: GlassTokens.Palette) {
    Text(text, Modifier.fillMaxWidth().clip(Corners.medium).background(p.content.copy(alpha = GlassTokens.INSET)).padding(horizontal = 10.dp, vertical = 8.dp), style = style, color = color)
}

/** The picture that a tool call reads, or null: a Read of an image file (tools.js gives every agent the Read name and file_path). */
internal fun pictureOf(t: ChatItem.Tool): String? = t.input["file_path"]?.takeIf { t.name == "Read" && GLASS_IMAGE.containsMatchIn(it) }

/** Ours: a round button in the message box. */
private val BOX_BUTTON = 40.dp

/** Ours: the side inset of reply text, which has no bubble. */
private val REPLY_INSET = 4.dp
/** Ours: the space from the edge of a 32 dp action button to its icon, so the first action under a reply lines up with the text. */
private val REPLY_ACTION_PAD = 8.dp

/** Ours: the most thumbnails in the pill of a run of steps. */
private const val RUN_THUMBS = 3

/** A small picture in a tool capsule: a tap opens it in the image viewer. Grey while it loads; nothing when it cannot load. */
@Composable
private fun ToolThumb(src: String, p: GlassTokens.Palette) {
    val mttyd = LocalMttyd.current ?: return
    val open = LocalOpenImage.current
    LaunchedEffect(src) { mttyd.image(src) }
    val shape = Corners.small
    when (val pic = mttyd.images[src] ?: Pic.Loading) {
        Pic.Loading -> Box(Modifier.size(GlassTokens.toolThumb).clip(shape).background(p.label.copy(alpha = GlassTokens.TINT)))
        is Pic.Failed -> {}
        is Pic.Ready -> androidx.compose.foundation.Image(
            pic.bitmap, "Picture the agent read",
            Modifier.pressScale().size(GlassTokens.toolThumb).clip(shape).clickable(role = Role.Button, onClickLabel = "Open the image") { open(src) },
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        )
    }
}

/** The icon of a tool by its name (tools.js maps every agent to the Claude Code names). */
internal fun toolIcon(name: String) = when (name) {
    "Bash", "BashOutput", "KillShell", "KillBash" -> Icons.Rounded.Terminal
    "Read" -> Icons.Rounded.Description
    "Edit", "MultiEdit", "NotebookEdit" -> Icons.Rounded.Edit
    "Write" -> Icons.Rounded.NoteAdd
    "Grep", "Glob", "ToolSearch" -> Icons.Rounded.Search
    "WebFetch", "WebSearch" -> Icons.Rounded.Language
    "Task", "Agent", "SendMessage" -> Icons.Rounded.SmartToy
    "TodoWrite" -> Icons.Rounded.Checklist
    "Monitor" -> Icons.Rounded.Visibility
    "CronCreate", "CronDelete", "CronList", "ScheduleWakeup" -> Icons.Rounded.Schedule
    "Skill" -> Icons.Rounded.AutoAwesome
    else -> if (name.startsWith("mcp__")) Icons.Rounded.Extension else Icons.Rounded.Build
}

/** The input fields that the diff of an edit card replaces. */
private val EDIT_FIELDS = setOf("old_string", "new_string", "content")

/** The old and new text of an Edit or Write call (the Claude Code field names; tools.js maps the other agents to them). */
internal fun editTexts(t: ChatItem.Tool): Pair<String, String>? = when (t.name) {
    "Edit" -> t.input["new_string"]?.let { (t.input["old_string"] ?: "") to it }
    "Write" -> t.input["content"]?.let { "" to it }
    else -> null
}

/** Ours: the most lines that the diff of an edit card shows. The Changes screen shows the rest. */
private const val EDIT_LINES = 60

/** The change of an edit card: removed lines red, added lines green, with word marks. A button opens the file in Changes. */
@Composable
private fun EditDiff(old: String, new: String, file: String) {
    val p = glassPaletteOf()
    val app = LocalAppColors.current
    val colors = syntaxColors()
    val ext = file.substringAfterLast('.', "").lowercase()
    val lines = remember(old, new) { DiffText.lineDiff(if (old.isEmpty()) emptyList() else DiffText.lines(old), DiffText.lines(new)) }
    val marks = remember(lines) { DiffText.hunkMarks(lines) }
    val style = CodeStyle
    Column(Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(GlassTokens.fieldRadius))) {
        lines.take(EDIT_LINES).forEachIndexed { i, l ->
            val ground = when (l.k) { '+' -> app.diffAdd; '-' -> app.diffRemove; else -> Color.Transparent }
            val mark = if (l.k == '+') p.green.copy(alpha = 0.35f) else MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
            val text = remember(l, colors) {
                val base = highlight(l.t, ext, colors)
                marks[i]?.let { ms -> androidx.compose.ui.text.buildAnnotatedString { append(base); ms.forEach { r -> addStyle(androidx.compose.ui.text.SpanStyle(background = mark), r.first, minOf(r.last + 1, l.t.length)) } } } ?: base
            }
            Row(Modifier.fillMaxWidth().background(ground).padding(horizontal = 6.dp)) {
                Text(if (l.k == ' ') " " else l.k.toString(), Modifier.width(14.dp), style = style, color = when (l.k) { '+' -> p.green; '-' -> MaterialTheme.colorScheme.error; else -> p.secondary })
                Text(if (text.isEmpty()) androidx.compose.ui.text.AnnotatedString(" ") else text, style = style, color = p.label)
            }
        }
        if (lines.size > EDIT_LINES) Text("${lines.size - EDIT_LINES} more lines", Modifier.padding(6.dp), style = GlassTokens.caption1, color = p.secondary)
    }
    val openChanges = LocalOpenChanges.current
    if (openChanges != null && file.startsWith("/")) GlassButton("Show in Changes", Modifier.padding(top = 8.dp), icon = Icons.Rounded.Difference) {
        openChanges(file.substringBeforeLast('/').ifEmpty { "/" }, file)
    }
}

/** Ours: the most letters of a tab title (an open chat, a running subagent). */

/** Ours: the most text one argument or result shows in an open tool call. A longer text is cut. */
private const val TOOL_TEXT_MAX = 4000

/** Reads at most [max] bytes (readNBytes needs Android 13). */
private fun java.io.InputStream.readBounded(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (out.size() < max) {
        val n = read(buf, 0, minOf(buf.size, max - out.size())).takeIf { it >= 0 } ?: break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** The largest file that mttyd takes in one upload (server.js MAX_UPLOAD). */
private const val UPLOAD_MAX = 20 * 1024 * 1024

/** The prefix that mttyd puts before an uploaded file name (server.js, `upload`). */
private val UPLOAD_PREFIX = Regex("^[0-9a-f]{6}-")

/** A file name that mttyd pastes as an image. */
private val GLASS_IMAGE = Regex("""\.(png|jpe?g|gif|webp)$""", RegexOption.IGNORE_CASE)

/** A run of tool calls in Compact mode: one capsule with the count. A tap opens it and shows each call; each opens on its own. */
@Composable
internal fun GlassToolRun(run: List<ChatItem.Tool>, p: GlassTokens.Palette) {
    var open by remember(run.first().id) { mutableStateOf(false) }
    val names = run.map { it.name }.distinct().take(3).joinToString(", ")
    val fadeSpec = GlassMotion.fade<Float>()
    // It opens with the settle spring and closes faster, with no overshoot.
    Column(Modifier.animateContentSize(if (open) GlassMotion.settle() else GlassMotion.collapse()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // The pill grows and shrinks with its text (a new step, a new name); the count cross-fades.
        Row(
            Modifier.pressScale(GlassMotion.PRESS_PILL).animateContentSize(GlassMotion.settle()).clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.08f))
                .clickable(role = Role.Button, onClickLabel = if (open) "Close the tool calls" else "Open the tool calls") { open = !open }
                .heightIn(min = 40.dp).padding(horizontal = GlassTokens.margin, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ToolBadge(Icons.Rounded.Layers, p)
            androidx.compose.animation.AnimatedContent(run.size, transitionSpec = { fadeIn(fadeSpec) togetherWith fadeOut(fadeSpec) }, label = "runCount") { n ->
                Text("$n steps", style = GlassTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
            }
            Text(names, Modifier.weight(1f, fill = false), style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // The pictures that the steps read, as thumbnails: they show without a tap.
            if (!open) run.mapNotNull(::pictureOf).take(RUN_THUMBS).forEach { ToolThumb(it, p) }
            ToolState(run.any(::toolRunning), run.any { it.error }, open, p)
        }
        if (open) run.forEach { GlassToolCapsule(it, p) }
    }
}


/** The name of a Bash tool in one line, for the chip and the sheet: its description, else its command without a leading `cd`. */
internal fun shellName(t: ChatItem.Tool) =
    (t.input["description"] ?: shellParts(t.input["command"].orEmpty()).second).lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "Bash" }

private val LEADING_CD = Regex("""^\s*cd\s+("[^"]+"|'[^']+'|[^\s;&]+)\s*(?:;|&&)\s*""")

/** A shell command split into the folder of a leading `cd DIR;` or `cd DIR &&` (null when it has none) and the rest. */
internal fun shellParts(command: String): Pair<String?, String> {
    val m = LEADING_CD.find(command) ?: return null to command.trim()
    return m.groupValues[1].trim('"', '\'') to command.substring(m.range.last + 1).trim()
}

/** The output file that Claude Code names in the result of a background command, or null for any other result. */
internal fun shellOutputFile(result: String?): String? =
    result?.let { Regex("""Output is being written to: (\S+?)\.?(?:\s|$)""").find(it)?.groupValues?.get(1) }

/**
 * The background tasks that run now: shells (Bash with run_in_background), monitors (Monitor) and scheduled jobs (CronCreate).
 * Chat only: mttyd names the calls ([Session.shellTools], [Session.cronTools]). A terminal: [Session.shells] is the count of the
 * Claude Code footer; the newest calls that no notice ended are the ones that run. A scheduled job runs until a CronDelete.
 */
internal fun backgroundTasks(items: List<ChatItem>, session: Session?): List<ChatItem.Tool> {
    val tools = items.filterIsInstance<ChatItem.Tool>()
    if (session?.headless == true) {
        val ids = session.shellTools.toSet() + session.cronTools
        return tools.filter { it.id in ids }
    }
    val running = session?.shells ?: 0
    val ended = items.mapNotNullTo(HashSet()) { (it as? ChatItem.Notice)?.tool }
    val shells = if (running == 0) emptyList() else tools.filter {
        it.id !in ended && ((it.name == "Bash" && it.input["run_in_background"] == "true") || (it.name == "Monitor" && it.result != null && !it.error))
    }.takeLast(running)
    val deleted = tools.filter { it.name == "CronDelete" }.mapNotNullTo(HashSet()) { it.input["id"] }
    val crons = tools.filter { t -> t.name == "CronCreate" && !t.error && cronJob(t.result)?.let { it.second && it.first !in deleted } == true }
    return shells + crons
}

/** The job id of a CronCreate result and whether it repeats, or null for any other text. */
internal fun cronJob(result: String?): Pair<String, Boolean>? =
    result?.let { Regex("""Scheduled (recurring |one-shot )?job (\w+)""").find(it) }?.let { it.groupValues[2] to (it.groupValues[1] == "recurring ") }

/** The schedule that Claude Code names in a CronCreate result ("Every hour at :07"), else the cron expression of the call. */
private fun cronSchedule(t: ChatItem.Tool) =
    t.result?.let { Regex("""job \w+ \(([^)]*)\)""").find(it)?.groupValues?.get(1) } ?: t.input["cron"].orEmpty()

/** The name of a background task in one line, for the chip and the sheet. */
internal fun taskTitle(t: ChatItem.Tool) = when (t.name) {
    "Monitor" -> t.input["description"]?.lineSequence()?.firstOrNull()?.trim()?.ifBlank { null } ?: "Monitor"
    "CronCreate" -> cronSchedule(t).ifBlank { "Scheduled job" }
    else -> shellName(t)
}

private fun taskIcon(t: ChatItem.Tool) = when (t.name) {
    "Monitor" -> Icons.Rounded.Visibility
    "CronCreate" -> Icons.Rounded.Schedule
    else -> Icons.Rounded.Terminal
}

/**
 * The background tasks, in a sheet, each on its own card. Each one: its icon badge, name, what it is, its timer ([taskClock]), a
 * spinner and a chevron, and the command (a shell without the leading `cd`, a monitor) or the prompt (a scheduled job) in an
 * inset box. A tap opens the whole text and the facts.
 * The note of Claude Code ("Command running in background with ID ...") does not show: the output file is the part of it that helps.
 */
@Composable
private fun GlassShells(shells: List<ChatItem.Tool>) {
    val p = glassPalette()
    val mono = GlassTokens.footnote.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
    val now by rememberNow(shells.isNotEmpty())
    Column(Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin).padding(bottom = Space.lg).verticalScroll(rememberScrollState())) {
        Text("In the Background", style = GlassTokens.headline, color = p.label)
        Text(
            if (shells.size == 1) "1 task runs now. Tap it for the whole text." else "${shells.size} tasks run now. Tap one for the whole text.",
            Modifier.padding(top = Space.xxs, bottom = GlassTokens.gap), style = GlassTokens.footnote, color = p.secondary,
        )
        if (shells.isEmpty()) GlassNote("No task runs in the background.")
        else GlassGroup(separate = true) {
            shells.forEach { t ->
                row {
                    var open by remember(t.id) { mutableStateOf(false) }
                    val cron = t.name == "CronCreate"
                    val (dir, command) = if (cron) null to t.input["prompt"].orEmpty() else shellParts(t.input["command"].orEmpty())
                    val file = if (cron) null else shellOutputFile(t.result)
                    val output = t.result?.takeIf { t.name == "Bash" && file == null && it.isNotBlank() }
                    val what = when (t.name) {
                        "Monitor" -> "Monitor · watches the output"
                        "CronCreate" -> if (cronJob(t.result)?.second == false) "Scheduled once" else "Scheduled job · repeats"
                        else -> listOfNotNull(dir?.trimEnd('/')?.substringAfterLast('/')?.ifEmpty { dir }, "Shell · running").joinToString(" · ")
                    }
                    Column(
                        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (open) "Show less" else "Show the whole text") { open = !open }
                            .animateContentSize(GlassMotion.settle()).padding(GlassTokens.margin),
                        verticalArrangement = Arrangement.spacedBy(Space.sm),
                    ) {
                        // The head keeps one shape open or closed: the badge, two lines of title, the kind, the timer and the state.
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                            ToolBadge(taskIcon(t), p)
                            Column(Modifier.weight(1f)) {
                                Text(taskTitle(t), style = GlassTokens.body.copy(fontWeight = FontWeight.SemiBold), color = p.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(what, style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            // The timer: how long it runs, or the next run of a scheduled job. Tabular digits, so it does not jitter.
                            taskClock(t, now * 1000)?.let { Text(it, style = GlassTokens.footnote.copy(fontFeatureSettings = "tnum"), color = p.secondary, maxLines = 1) }
                            ToolState(running = true, error = false, open = open, p = p)
                        }
                        // Every text is in the same inset box; open, each one is selectable and wraps in its box.
                        if (command.isNotBlank()) {
                            if (open) ShellFact(if (cron) "Prompt" else "Command", command, if (cron) GlassTokens.footnote else mono, p)
                            else Text(
                                command, Modifier.fillMaxWidth().clip(Corners.medium).background(p.content.copy(alpha = GlassTokens.INSET)).padding(horizontal = 10.dp, vertical = 8.dp),
                                style = if (cron) GlassTokens.footnote else mono, color = p.label, maxLines = 3, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (open) {
                            dir?.let { ShellFact("Folder", it, mono, p) }
                            file?.let { ShellFact("Output file", it, mono, p) }
                            cronJob(t.result)?.let { ShellFact("Job", it.first, mono, p) }
                            output?.let { ShellFact("Output", it.lines().takeLast(12).joinToString("\n"), mono, p) }
                        } else output?.let { Text(it.lines().last { l -> l.isNotBlank() }, style = mono, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
    }
}

/** A labeled fact of a background task (command, folder, output file, output): selectable, in the inset box of a tool call. */
@Composable
private fun ShellFact(label: String, value: String, style: androidx.compose.ui.text.TextStyle, p: GlassTokens.Palette) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text(label, style = GlassTokens.caption1, color = p.secondary)
        SelectionContainer { ToolInset(value, style, p.label, p) }
    }
}

/** A tool call runs: it has no result yet, or its result is the live output of a command that runs now (not a subagent). */
internal fun toolRunning(t: ChatItem.Tool) = t.result == null || (t.running && !t.subagent)

/** One step of the checklist of an agent: [status] is pending, in_progress or completed. */
internal data class PlanStep(val text: String, val status: String)

/**
 * The steps of a checklist call, or null for any other call. Claude Code and OpenCode write TodoWrite with `todos`
 * ([{ content, status }]); mttyd gives the checklists of Codex (update_plan) and the ACP agents (plan) the same shape.
 */
internal fun planSteps(item: ChatItem.Tool): List<PlanStep>? {
    if (item.name != "TodoWrite") return null
    val list = runCatching { org.json.JSONArray(item.input["todos"] ?: return null) }.getOrNull() ?: return null
    return (0 until list.length()).mapNotNull { i -> list.optJSONObject(i)?.let { o -> o.optString("content").takeIf { it.isNotBlank() }?.let { PlanStep(it, o.optString("status", "pending")) } } }
}

/**
 * The checklist of an agent: a card that stays open, with the count of done steps. Green is done, the accent is the step that
 * runs now, grey is still to do (the color rule). An update of the plan changes the card in place (same call id).
 */
@Composable
private fun GlassPlanCard(steps: List<PlanStep>, p: GlassTokens.Palette) {
    val done = steps.count { it.status == "completed" }
    Column(
        Modifier.animateContentSize(GlassMotion.settle()).clip(RoundedCornerShape(GlassTokens.groupRadius)).background(p.label.copy(alpha = 0.08f))
            .semantics(mergeDescendants = true) {}.padding(horizontal = GlassTokens.margin, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(androidx.compose.material.icons.Icons.Rounded.Checklist, null, Modifier.size(18.dp), tint = p.secondary)
            Text("Plan", style = GlassTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
            Text("$done of ${steps.size} done", style = GlassTokens.footnote, color = p.secondary)
        }
        steps.forEach { step ->
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val (icon, tint, label) = when (step.status) {
                    "completed" -> Triple(androidx.compose.material.icons.Icons.Rounded.CheckCircle, p.green, "Done")
                    "in_progress" -> Triple(androidx.compose.material.icons.Icons.Rounded.RadioButtonChecked, p.accent, "Running")
                    else -> Triple(androidx.compose.material.icons.Icons.Rounded.RadioButtonUnchecked, p.secondary, "To do")
                }
                Icon(icon, label, Modifier.size(18.dp).padding(top = 1.dp), tint = tint)
                Text(step.text, style = GlassTokens.footnote, color = if (step.status == "completed") p.secondary else p.label)
            }
        }
    }
}

/**
 * Compact tool steps: each run of 2 or more tool calls in a row, by the key of its first call. The chat and the subagent steps
 * show a run as one capsule ([GlassToolRun]). A checklist (TodoWrite) and any other item end a run.
 */
internal fun toolRuns(items: List<ChatItem>, compact: Boolean): Map<String, List<ChatItem.Tool>> {
    val out = mutableMapOf<String, List<ChatItem.Tool>>()
    if (!compact) return out
    var run = mutableListOf<ChatItem.Tool>()
    fun close() { if (run.size >= 2) out[run.first().key] = run; run = mutableListOf() }
    for (item in items) if (item is ChatItem.Tool && planSteps(item) == null) run += item else close()
    close()
    return out
}

/** The rows of a list with [runs]: the first call of a run stands for the whole run, the other calls of it go. */
internal fun withoutRunMembers(items: List<ChatItem>, runs: Map<String, List<ChatItem.Tool>>): List<ChatItem> {
    val hidden = runs.values.flatMap { r -> r.drop(1).map { it.key } }.toSet()
    return items.filter { it.key !in hidden }
}

