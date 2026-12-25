package com.spizganed.mtty.ui.kit
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.ui.unit.Dp
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Search
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * New chat in the Glass style, a full screen (a push over the pages, like a chat). It has these choices:
 * the agent, the Claude Code account, the folder with its branch, the model, the effort and the permission mode. The screen opens
 * with the choices of the last chat. [draft] holds the message box: it stays while another screen shows. [onStart] runs after the message is sent. The Folder group also clones a repo, finds repos, and
 * (hold a folder) moves it to the trash or takes a saved folder off the list. A Go plan model of OpenCode asks for the Go key first.
 */
@Composable
fun UiNewChat(
    mttyd: Mttyd, launch: LaunchPrefs, draft: SessionScreenState, busyPaths: Set<String>, onCancel: () -> Unit,
    bottomBarHeight: Dp = 0.dp,
    onOpen: (String) -> Unit = {},
    onResume: (HistoryEntry) -> Unit = {},
    folder: androidx.compose.runtime.MutableState<String?>,
    onStart: () -> Unit,
) {
    val p = uiPaletteOf()
    val view = androidx.compose.ui.platform.LocalView.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val hidden by remember { HiddenModels(context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)) }.map.collectAsState()
    val agents by mttyd.agentSetup.agents.collectAsState()
    val harnesses by mttyd.harness.collectAsState()
    val history by mttyd.history.collectAsState()
    val presets by launch.presets.collectAsState()
    val folders by mttyd.projects.collectAsState()
    // The last chat in each folder: the projects you worked in last come first, and each row says when (the user asked).
    val lastChat = remember(history) { history.orEmpty().groupBy { it.cwd }.mapValues { g -> g.value.maxOf { it.modified } } }
    val projects = remember(folders, lastChat) { sortByLastChat(folders, lastChat) }
    val models by mttyd.models.collectAsState()
    val claudeAccounts by mttyd.accountSetup.claudeAccounts.collectAsState()
    val branchInfo by mttyd.branchInfo.collectAsState()
    val mode by launch.mode.collectAsState()
    LaunchedEffect(Unit) { mttyd.agentSetup.refreshAgents(); mttyd.accountSetup.refreshClaude(); mttyd.send("projects"); if (mttyd.history.value == null) mttyd.send("history") }
    LaunchedEffect(harnesses) { harnesses.forEach { mttyd.send("models", "harness" to it) } }

    // Agent: only installed agents show. Before mttyd answers, all show. The shell is no agent, but it starts here too.
    val chips = listOf("claude", "opencode", "pi", "pimono", "codex", "hermes", "antigravity", "cursor", "grok", "deepseek").filter { c ->
        (agents.isEmpty() || agents.firstOrNull { it.id == c }?.installed == true) && c in harnesses
    }
    val choice = remember { AgentChoice(launch.lastHarness ?: "claude", launch.lastAccount ?: "claude", launch.lastModel, launch.lastSource, launch.lastEffort) }
    val harness = choice.harness
    // No agent installed (mttyd has answered): no chat can start. A shell starts from New Shell in the menu drawer.
    val noAgent = agents.isNotEmpty() && chips.isEmpty()
    // A pick that is gone (an agent removed, or "shell" from before New Chat lost its Shell row) moves to the first agent.
    LaunchedEffect(chips) { if (chips.isNotEmpty() && harness !in chips) choice.pickAgent(chips.first()) }
    LaunchedEffect(claudeAccounts) { if (claudeAccounts.isNotEmpty() && claudeAccounts.none { it.harness == choice.account }) choice.account = "claude" }
    // A tap on an agent loads its default model. The first pass keeps the choices of the last chat.
    var firstPass by remember { mutableStateOf(true) }
    LaunchedEffect(harness) {
        if (firstPass) { firstPass = false; return@LaunchedEffect }
        launch.agentDefault(harness)?.let { choice.model = it.model; choice.modelSource = it.source; choice.effort = it.effort }
    }

    // Folder. The last folder stays picked while it exists; a folder outside ~/projects shows as "Other Folder".
    var project by remember { mutableStateOf(folder.value ?: launch.lastProject) }
    var other by remember { mutableStateOf(false) }
    // A start from a chat or from a project of the drawer brings its folder ([folder]), also while this screen shows.
    LaunchedEffect(folder.value) { folder.value?.let { project = it; other = false; folder.value = null } }
    var otherPath by remember { mutableStateOf("/root") }
    // Every folder a chat can open in: the projects and the other repos of each group.
    val choices = remember(projects) { projects.flatMap { listOf(it) + it.repos } }
    LaunchedEffect(projects, project) {
        val pr = project
        if (projects.isEmpty()) return@LaunchedEffect
        val known = pr == "/" || pr == "/sdcard" || choices.any { it.path == pr }
        val gone = pr != null && !known && choices.any { it.path.substringBeforeLast('/') == pr.substringBeforeLast('/') }
        when {
            // A group folder opens in its main repo, without a question.
            pr != null && !known && projects.any { it.dir == pr } -> project = projects.first { it.dir == pr }.path
            pr == null || gone -> project = projects.first().path
            !known && !other -> { other = true; otherPath = pr }
        }
    }
    // A new system has no project yet: the chat starts in the home folder.
    val cwd = if (other) otherPath.trim().takeIf { it.startsWith("/") } else project ?: "/root"

    // Branch of the picked workspace. A pick other than the checked-out branch changes the folder when the chat starts.
    var branchPick by remember { mutableStateOf<String?>(null) }
    var branchOpen by remember { mutableStateOf(false) }
    var askDirty by remember { mutableStateOf(false) }
    var waitBranch by remember { mutableStateOf(false) }
    val workspace = if (other) null else choices.firstOrNull { it.path == project }
    // A new list of projects keeps the pick; only another folder clears it.
    LaunchedEffect(project, other) { branchPick = null }
    LaunchedEffect(project, other, projects) {
        if (workspace?.branch != null) mttyd.send("branches", "path" to workspace.path)
    }
    val branches = branchInfo?.takeIf { it.path == project && !other }

    var held by remember { mutableStateOf<Project?>(null) }
    // The group whose repos the repo picker shows, and whether the folder list shows all projects.
    var reposOf by remember { mutableStateOf<Project?>(null) }
    var allFolders by remember { mutableStateOf(false) }
    var cloning by remember { mutableStateOf(false) }
    // A new empty project in ~/projects (mttyd project-new).
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var finding by remember { mutableStateOf(false) }
    val foundRepos by mttyd.foundRepos.collectAsState()

    // The home screen (after the Claude app): a greeting, Quick Start, and a message box with pills for the folder, the agent
    // and the model. [sheet]: the picker that is open.
    var sheet by remember { mutableStateOf<String?>(null) }
    var firstText by draft::draft
    KeepDraft(draft, NEW_CHAT_DRAFT)
    // The files of the first message: paths from `uploaded` (tagged "new", so no open chat takes them). [uploading]: files on
    // their way; Start waits for them, so no file is left out of the `new`.
    val firstFiles = draft.attachments
    var uploading by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        mttyd.events.collect { e ->
            when {
                // The picker counts a failed upload itself.
                e is Event.Uploaded && e.to == NEW_UPLOAD -> { firstFiles += e.path; uploading = maxOf(0, uploading - 1) }
                else -> {}
            }
        }
    }
    val pick = rememberAttachPicker(mttyd, NEW_UPLOAD) { uploading = maxOf(0, uploading + it) }
    // Shared from another app (ShareActivity): it lands in the message box, and waits for the user to send it.
    val shared by Shared.waiting.collectAsState()
    val linked by mttyd.connected.collectAsState()
    LaunchedEffect(shared, linked) {
        val s = shared ?: return@LaunchedEffect
        if (s.files.isNotEmpty() && !linked) return@LaunchedEffect // the upload needs the link
        Shared.waiting.value = null
        if (s.text.isNotBlank()) firstText = joinDraft(firstText, s.text)
        pick.attach(s.files)
    }
    // One greeting for each visit of the screen.
    val greeting = remember { homeGreeting(java.time.LocalTime.now().hour, kotlin.random.Random.Default, plain = AppTheme.detail == DetailLevel.Simple) }
    // After Start the home screen turns into the chat: the first message moves up as a bubble and the working mark shows, until
    // the session opens with a cross fade into the chat in the same place (the user asked: no jump to another screen).
    var starting by remember { mutableStateOf<String?>(null) }
    var startingImages by remember { mutableStateOf(emptyList<String>()) }
    // What the message box held at Start: a failed start puts the words and the files back.
    var startedWith by remember { mutableStateOf("" to emptyList<String>()) }
    fun giveBack() {
        starting = null; startingImages = emptyList()
        if (firstText.isBlank() && firstFiles.isEmpty()) { firstText = startedWith.first; firstFiles += startedWith.second }
        if (mttyd.firstMessage?.session == null) mttyd.firstMessage = null
    }
    val connected by mttyd.connected.collectAsState()
    // If starting a chat fails or mttyd disconnects/restarts, leave StartingChat and restore the typed text instead of getting stuck.
    LaunchedEffect(Unit) {
        mttyd.events.collect { e ->
            if (e is Event.Failed) { waitBranch = false; if (starting != null) giveBack() }
        }
    }
    LaunchedEffect(connected) {
        if (!connected) { waitBranch = false; if (starting != null) giveBack() }
    }
    // Starts the chat with what is in the message box. One start at a time: the buttons stay on screen for a moment after a tap.
    fun start(real: String, vararg fields: Pair<String, Any?>) {
        val text = firstText.trim()
        val files = firstFiles.toList()
        mttyd.send(
            "new", "harness" to real, *fields, *launch.fields(),
            *(if (launch.headlessFor(real)) arrayOf("headless" to true) else emptyArray()),
            // The first message of the home screen goes in with the start (the same field as Continue With Another Agent),
            // with its files: mttyd sends both as one message when the agent is ready.
            *(text.takeIf { it.isNotEmpty() }?.let { arrayOf("text" to it) } ?: emptyArray()),
            *(if (files.isNotEmpty()) arrayOf("files" to org.json.JSONArray(files)) else emptyArray()),
        )
        // The bubble as the chat shows a sent message (UiComposer): the words, "@path" for each file that is no image, the pictures.
        val images = files.filter { GLASS_IMAGE.containsMatchIn(it) }
        val shown = (listOf(text) + files.filterNot { GLASS_IMAGE.containsMatchIn(it) }.map { "@$it" }).filter { it.isNotBlank() }.joinToString(" ")
        startedWith = text to files
        starting = shown; startingImages = images; firstText = ""; firstFiles.clear()
        mttyd.firstMessage = if (shown.isNotEmpty() || images.isNotEmpty()) Mttyd.FirstMessage(shown, images) else null
        onStart()
    }
    fun startChat(at: String?) {
        if (starting != null) return
        Haptic.confirm(view)
        launch.saveLast(if (other) cwd else project, harness, choice.model, choice.effort, choice.modelSource)
        if (harness == "claude") launch.saveAccount(choice.account)
        // Claude models run on the account that the pick names. The Go and OpenRouter sources have their own login.
        val source = choice.modelSource ?: realHarness(harness, choice.model, models)
        val real = if (source == "claude") choice.account else source
        val level = choice.effort?.takeIf { it in effortsFor(real, choice.model, models) }
        // The folder of the pick, not a worktree that a branch made: the preset starts in the project.
        cwd?.let { launch.savePreset(Preset(real, it, choice.model, source, level)) }
        start(real, "cwd" to at, "model" to choice.model, "effort" to level)
    }
    // A preset chip: the chat starts at once with its agent, folder, model and effort. A file on its way must come first.
    fun startPreset(pr: Preset) {
        if (starting != null || uploading > 0) return
        Haptic.confirm(view)
        launch.saveLast(pr.cwd, if (pr.harness.startsWith("claude")) "claude" else pr.harness, pr.model, pr.effort, pr.source)
        start(pr.harness, "cwd" to pr.cwd, "model" to pr.model, "effort" to pr.effort)
    }
    // A chat in a folder below counts too: a branch change or the trash takes the whole folder.
    fun busyIn(dir: String) = busyPaths.any { it == dir || it.startsWith("$dir/") }
    fun useBranch(how: String) {
        waitBranch = true
        mttyd.send("branch-use", "path" to project, "branch" to branchPick, "mode" to how)
    }
    // Another branch than the one in the folder: the folder changes first, or the chat gets a copy of its own.
    fun startPicked() {
        val pick = branchPick
        when {
            pick == null || branches == null || pick == branches.current -> startChat(cwd)
            project?.let(::busyIn) == true -> useBranch("worktree")
            branches.dirty -> askDirty = true
            else -> useBranch("checkout")
        }
    }
    // The collector lives on: it must call the newest startChat, with the agent that is picked now.
    val startIn by androidx.compose.runtime.rememberUpdatedState({ at: String? -> startChat(at) })
    LaunchedEffect(Unit) { mttyd.branchReady.collect { path -> if (waitBranch) { waitBranch = false; startIn(path) } } }

        val quick = presets.filter { pr -> projects.isEmpty() || pr.cwd == "/" || pr.cwd == "/sdcard" || choices.any { it.path == pr.cwd } }.take(HOME_QUICK)
        val ready = cwd != null && harness in chips && starting == null && uploading == 0 && !waitBranch
        val sessions by mttyd.sessions.collectAsState()
        val nav = LocalSessionNav.current
        val pickedIcon = projects.firstOrNull { pr -> !other && (pr.path == project || pr.repos.any { it.path == project }) }?.icon
        val folderLabel = when (cwd) {
            "/" -> "Linux System"
            "/sdcard" -> "Phone Storage"
            "/root" -> "Home folder"
            else -> folderName(cwd) ?: "Folder"
        }
        val folderIcon = when (cwd) {
            "/" -> UiIcons.Terminal
            "/sdcard" -> Icons.Rounded.PhoneAndroid
            else -> UiIcons.Folder
        }
        val branchSuffix = branchPick?.takeIf { branches != null && it != branches.current }?.let { " · $it" }.orEmpty()
        val modelLabel = choice.model?.let(::modelName)
        val agentSummary = listOfNotNull(harnessLabel(harness), modelLabel).joinToString(" · ")
        val brand = brandOfHarness(harness)
        val supportsMode = harness == "claude" || harness == "antigravity" || harness == "opencode"
        Column(Modifier.fillMaxSize().background(p.content).statusBarsPadding().windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing.only(androidx.compose.foundation.layout.WindowInsetsSides.Horizontal)).imePadding()) {
            // Top bar matching UiSessionTop: menu button, clickable folder + agent/model header, quick terminal action.
            Row(
                Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = MENU_TOP),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap),
            ) {
                UiMenuIconButton("Open menu", menuNews(sessions, null), onCancel)
                Row(
                    Modifier.weight(1f).pressScale(UiMotion.PRESS_CARD).heightIn(min = UiTokens.hit)
                        .clip(RoundedCornerShape(UiTokens.buttonRadius))
                        .clickable(role = Role.Button) { sheet = "folder" }
                        .semantics { contentDescription = "Change folder: $folderLabel" }
                        .padding(horizontal = Space.xs, vertical = Space.xxs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        UiSwapText(folderLabel + branchSuffix, UiTokens.headline, p.label)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                            brand?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, p.secondary, UiTokens.detailIcon) }
                            if (pickedIcon != null) ProjectIcon(pickedIcon, UiTokens.detailIcon)
                            UiSwapText(agentSummary, UiTokens.caption1, p.secondary, Modifier.weight(1f, fill = false))
                        }
                    }
                }
                if (nav != null) UiIconButton(UiIcons.Terminal, "New terminal", { nav.newShell() })
            }
            val fade = UiMotion.fade<Float>()
            val rise = UiMotion.settle<androidx.compose.ui.unit.IntOffset>()
            androidx.compose.animation.AnimatedContent(
                starting, Modifier.weight(1f).fillMaxWidth(), label = "homeStart",
                transitionSpec = { (fadeIn(fade) + androidx.compose.animation.slideInVertically(rise) { it / 8 }) togetherWith fadeOut(fade) },
            ) { sent ->
            if (sent != null) StartingChat(sent, startingImages, harness, mttyd, p, onStop = ::giveBack)
            // Centred when it fits; in landscape, with large fonts or with the keyboard up it scrolls.
            else androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) { val slot = maxHeight
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = slot).padding(horizontal = UiTokens.margin), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                // What waits for you or just happened comes first, then the open chats of the picked folder.
                val unread = unreadSessions()
                val news = remember(sessions, unread, cwd) {
                    activeOrder(sessions, unread).filter { chatStatus(it, it.name in unread) != ChatStatus.Idle || (it.window != SHELL && inFolder(it.path, cwd)) }.take(HOME_CHATS)
                }
                val earlier = remember(sessions, history, cwd) { folderChats(sessions, history.orEmpty(), cwd) }
                if (news.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        news.forEach { s -> androidx.compose.runtime.key(s.name) { OpenChatCard(s, chatStatus(s, s.name in unread)) { onOpen(s.name) } } }
                    }
                    Spacer(Modifier.height(Space.xl))
                }
                if (brand != null && hasBrandIcon(brand)) BrandIcon(brand, p.accent, HOME_MARK) else LogoHead(HOME_MARK.value.toInt(), p.accent)
                Spacer(Modifier.height(Space.sm))
                Text(greeting, style = UiTokens.title2, color = p.label, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                // Nothing can start without an agent: say it, with the one thing to do.
                if (noAgent) {
                    Text("Install an agent first. It does the work.", Modifier.padding(top = Space.sm, bottom = UiTokens.margin), style = UiTokens.subhead, color = p.secondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    nav?.settings?.let { go -> UiButton("Pick an Agent", icon = UiIcons.Helper, prominent = true) { go("Agents") } }
                }
                if (!noAgent && earlier.isNotEmpty()) {
                    Spacer(Modifier.height(Space.lg))
                    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                        earlier.forEach { e ->
                            UiChip(e.title.ifBlank { "Chat" }.take(SESSION_TAB_MAX), false, brandOfHarness(e.harness), null, modifier = Modifier.heightIn(min = UiTokens.chip)) { onResume(e) }
                        }
                        Box(
                            Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.chip).clip(Corners.pill)
                                .clickable(role = Role.Button, onClick = onCancel).padding(horizontal = Space.md),
                            contentAlignment = Alignment.Center,
                        ) { Text("All chats", style = UiTokens.footnote, color = p.accentText) }
                    }
                } else if (!noAgent && quick.isNotEmpty()) {
                    Spacer(Modifier.height(Space.md))
                    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                        quick.forEach { pr ->
                            val what = pr.model?.let(::modelName) ?: harnessLabel(pr.harness)
                            val dirLabel = if (pr.cwd == "/sdcard") "Phone Storage" else folderName(pr.cwd) ?: "/"
                            UiChip("$dirLabel · $what", false, brandOfHarness(pr.harness), null, modifier = Modifier.heightIn(min = UiTokens.chip)) { startPreset(pr) }
                        }
                    }
                } else if (!noAgent) {
                    Spacer(Modifier.height(Space.md))
                    HOME_EXAMPLES.forEach { t ->
                        Spacer(Modifier.height(Space.sm))
                        UiChip(t, false, null, null, modifier = Modifier.heightIn(min = UiTokens.chip)) { firstText = t }
                    }
                }
            }
            }
            }
            // Bottom controls matching UiChat: sleek selector pill strip above the floating glass composer.
            val focusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = bottomBarHeight)
                    .padding(horizontal = UiTokens.margin, vertical = Space.xs),
                verticalArrangement = Arrangement.spacedBy(Space.xs),
            ) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Space.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HomePill(folderIcon, null, folderLabel, pickedIcon) { sheet = "folder" }
                    if (branches != null && branches.list.size > 1) {
                        HomePill(Icons.Rounded.AccountTree, null, branchPick ?: branches.current) { branchOpen = true }
                    }
                    if (supportsMode) {
                        PERMISSION_MODES.firstOrNull { it.first == mode }?.second?.let { label ->
                            HomePill(modeIcon(mode.orEmpty()), null, label) { sheet = "model" }
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(UiTokens.composerRadius)).padding(COMPOSER_PAD)) {
                    UiReveal(firstFiles.isNotEmpty()) {
                        Box(Modifier.padding(horizontal = UiTokens.gap, vertical = Space.xs)) { UiAttachmentChips(firstFiles.toList(), mttyd, null) { firstFiles.remove(it) } }
                    }
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = UiTokens.hit)
                            .clickable(remember { MutableInteractionSource() }, null) { focusRequester.requestFocus() }
                            .padding(start = Space.xs, end = Space.xs, top = Space.xs, bottom = Space.md),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (firstText.isEmpty()) Text("Ask an agent...", style = UiTokens.body, color = p.secondary, maxLines = 1)
                        androidx.compose.foundation.text.BasicTextField(
                            firstText, { firstText = it },
                            Modifier.fillMaxWidth().focusRequester(focusRequester).semantics { contentDescription = "First message" },
                            textStyle = UiTokens.body.copy(color = p.label), cursorBrush = androidx.compose.ui.graphics.SolidColor(p.accent), maxLines = 6,
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                        UiAttachButton(pick, enabled = starting == null, busy = uploading > 0)
                        if (supportsMode) {
                            PERMISSION_MODES.firstOrNull { it.first == mode }?.second?.let { label ->
                                ComposerButton("Permission mode: $label", { sheet = "model" }) {
                                    Icon(modeIcon(mode.orEmpty()), null, Modifier.size(UiTokens.compactMark), tint = if (mode == "bypassPermissions") p.accent else p.secondary)
                                }
                            }
                        }
                        Box(Modifier.weight(1f)) {
                            ModelAgentPill(harness, modelLabel ?: harnessLabel(harness), choice.effort, "Change agent, model or effort", maxWidth = Dp.Infinity) { sheet = "model" }
                        }
                        Box(
                            Modifier.pressScale().size(UiTokens.composerButton).uiButtonSurface(Corners.pill, accent = true, enabled = ready)
                                .clickable(enabled = ready, role = Role.Button) { startPicked() }.semantics { contentDescription = "Start Chat" },
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Rounded.ArrowUpward, null, Modifier.size(UiTokens.compactMark), tint = if (ready) p.accentText else p.secondary) }
                    }
                }
            }
        }
        UiSheet(sheet == "folder", onDismiss = { sheet = null }) { _ ->
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp).padding(bottom = UiTokens.margin)) {
            // Folder first: where the chat works is the pick that changes most. One row for each project: the branch and the
            // other repos of a group are pills in the row, not rows of their own (the user asked). The newest projects show;
            // the rest are one tap away.
            val shortList = !allFolders && projects.size > FOLDERS_SHORT + 1
            val pickedProject = projects.firstOrNull { pr -> !other && (pr.path == project || pr.repos.any { it.path == project }) }
            val listed = if (shortList) (projects.take(FOLDERS_SHORT) + listOfNotNull(pickedProject)).distinct() else projects
            UiGroup(header = "Folder", footer = "Hold a folder to move it to the trash, or to take a saved folder off the list.") {
                listed.forEach { pr ->
                    row {
                        val repo = pr.repos.firstOrNull { !other && it.path == project }
                        val shown = repo ?: pr
                        val on = pr == pickedProject
                        // The branch pill: only on the picked row, where mttyd has sent the branches.
                        val branchPill = (branchPick ?: branches?.current).takeIf { on && branches != null && branches.list.size > 1 }
                        val detail = listOfNotNull(
                            repo?.let { "in ${pr.name}" },
                            if (branchPill != null) null else shown.branch,
                            shown.changed.takeIf { it > 0 }?.let { "$it changed" },
                            lastChatOf(pr, lastChat)?.let { ago(it) },
                        ).joinToString(" · ")
                        FolderRow(
                            shown.name, detail, on, branchPill, pr.repos.size,
                            onBranch = { branchOpen = true },
                            onRepos = if (pr.repos.isEmpty()) null else ({ reposOf = pr }),
                            onLongClick = { Haptic.confirm(view); held = pr }, icon = pr.icon,
                        ) { if (!on) { project = pr.path; other = false }; sheet = null }
                    }
                }
                if (projects.size > FOLDERS_SHORT + 1) row {
                    UiActionRow(if (allFolders) "Show Fewer" else "Show All ${projects.size} Folders", icon = if (allFolders) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore) { allFolders = !allFolders }
                }
                row { PickRow("Phone Storage", "Android shared storage, /sdcard", !other && project == "/sdcard", null, icon = Icons.Rounded.PhoneAndroid) { project = "/sdcard"; other = false; sheet = null } }
                row { PickRow("Linux System", "The whole system, from /", !other && project == "/", null, icon = UiIcons.Terminal) { project = "/"; other = false; sheet = null } }
                row { PickRow("Other Folder", "Any folder of the Linux system", other, null, icon = UiIcons.Folder) { other = true } }
            }
            AnimatedVisibility(other, enter = fadeIn(UiMotion.fade()) + expandVertically(UiMotion.settle()), exit = fadeOut(UiMotion.fade()) + shrinkVertically(UiMotion.settle())) {
                Column(Modifier.padding(bottom = UiTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    UiField(otherPath, { otherPath = it }, Modifier.fillMaxWidth(), placeholder = { Text("Folder path") }, singleLine = true, isError = cwd == null)
                    UiButton("Keep in the List", enabled = cwd != null) { mttyd.send("workspace-add", "path" to cwd); mttyd.send("projects") }
                }
            }
            // The ways to get a new folder: one line of buttons, not three rows in the list.
            @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
            androidx.compose.foundation.layout.FlowRow(
                Modifier.fillMaxWidth().padding(bottom = UiTokens.margin),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                UiButton("New Project", icon = Icons.Rounded.CreateNewFolder, small = true) { creating = !creating }
                UiButton("Get from GitHub", icon = androidx.compose.material.icons.Icons.Rounded.CloudDownload, small = true) { cloning = true }
                UiButton("Find Projects", icon = androidx.compose.material.icons.Icons.Rounded.Search, small = true) { finding = true; mttyd.foundRepos.value = null; mttyd.send("workspace-find") }
            }
            AnimatedVisibility(creating, enter = fadeIn(UiMotion.fade()) + expandVertically(UiMotion.settle()), exit = fadeOut(UiMotion.fade()) + shrinkVertically(UiMotion.settle())) {
                Row(Modifier.padding(bottom = UiTokens.margin), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    UiField(newName, { newName = it.trim() }, Modifier.weight(1f), placeholder = { Text("New project name") }, singleLine = true)
                    UiButton("Create", prominent = true, enabled = newName.isNotEmpty()) { mttyd.send("project-new", "name" to newName); newName = ""; creating = false }
                }
            }
            }
        }
        UiSheet(sheet == "model", onDismiss = { sheet = null }) { _ ->
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp).padding(bottom = UiTokens.margin)) {
                Text(uiTitle("Agent"), Modifier.padding(start = UiTokens.margin, top = UiTokens.gap, bottom = 8.dp), style = UiTokens.footnote, color = p.secondary)
                if (noAgent) UiNote("No agent is installed yet. Install one in Settings, Agents.")
                else AgentStrip(chips.map { AgentChipItem(it, harnessLabel(it)) }, harness, Modifier.padding(bottom = UiTokens.gap)) { choice.pickAgent(it) }
                if (harness == "claude" && claudeAccounts.size > 1) {
                    UiGroup(header = "Account", footer = "Each account has its own Claude sign-in. Add more in Settings, Agents.") {
                        claudeAccounts.forEach { a ->
                            row { PickRow(a.name, if (a.signedIn) null else "Signs in at the first chat", a.harness == choice.account, null) { choice.account = a.harness } }
                        }
                    }
                }
                ModelSection(choice, harness, models, hidden, launch)
                if (harness == "claude" || harness == "antigravity" || harness == "opencode") UiGroup(header = "Permission mode", footer = PERMISSION_HELP[mode]) {
                    PERMISSION_MODES.filter { harness != "antigravity" || it.first != "auto" }.forEach { (id, label) -> row { PickRow(label, null, mode == id, null) { launch.setMode(id); if (id == "bypassPermissions") launch.setBypass(true) } } }
                }
            }
        }
    if (branchOpen && branches != null) {
        UiAlert(
            onDismiss = { branchOpen = false }, title = { Text("Branch") },
            text = {
                Column {
                    branches.list.forEach { b ->
                        UiRow(b + if (b == branches.current) " (now)" else "", copy = false, trailing = { if (b == (branchPick ?: branches.current)) Icon(Icons.Rounded.Check, "Picked", Modifier.size(UiTokens.rowChevron), tint = p.accent) }) {
                            branchPick = b; branchOpen = false
                        }
                    }
                }
            },
            confirm = { UiAlertButton("Cancel") { branchOpen = false } }, dismiss = null,
        )
    }
    reposOf?.let { pr ->
        UiAlert(
            onDismiss = { reposOf = null }, title = { Text("Repos in ${pr.name}") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    (listOf(pr) + pr.repos).forEach { r ->
                        UiRow(r.name, r.branch, copy = false, leading = (r.icon ?: pr.icon)?.let { i -> { ProjectIcon(i, UiTokens.rowIcon) } }, trailing = { if (!other && r.path == project) Icon(Icons.Rounded.Check, "Picked", Modifier.size(UiTokens.rowChevron), tint = p.accent) }) {
                            project = r.path; other = false; reposOf = null
                        }
                    }
                }
            },
            confirm = { UiAlertButton("Cancel") { reposOf = null } }, dismiss = null,
        )
    }
    if (askDirty) {
        UiAlert(
            onDismiss = { askDirty = false }, title = { Text("This folder has unsaved changes") },
            text = { Text("Switch here: the changes stay in the files if they do not clash with $branchPick. Separate copy: this chat gets its own folder and the changes stay on ${branches?.current}.") },
            confirm = { UiAlertButton("Switch here", main = true) { askDirty = false; useBranch("checkout") } },
            dismiss = { UiAlertButton("Separate copy") { askDirty = false; useBranch("worktree") } },
        )
    }
    // Hold a folder: a saved folder (outside ~/projects) leaves the list; a project folder moves to the trash. Nothing is deleted.
    held?.let { pr ->
        val busy = busyIn(pr.dir ?: pr.path)
        UiAlert(
            onDismiss = { held = null },
            title = { Text(if (pr.saved) "Remove ${pr.name} from the list?" else "Move ${pr.name} to the trash?") },
            text = {
                Text(
                    when {
                        pr.saved -> "The folder stays where it is. Only the list forgets it."
                        busy -> "A chat runs in this folder. Close the chat first."
                        else -> "The folder moves to ~/.local/share/mtty/trash. Nothing is deleted. You can move it back from there."
                    },
                )
            },
            confirm = {
                if (pr.saved || !busy) UiAlertButton(if (pr.saved) "Remove" else "Move to Trash", destructive = true) {
                    if (pr.saved) mttyd.send("workspace-remove", "path" to pr.path) else mttyd.send("project-trash", "name" to pr.name)
                    held = null
                }
                else UiAlertButton("Close") { held = null }
            },
            dismiss = if (pr.saved || !busy) ({ UiAlertButton("Cancel") { held = null } }) else null,
        )
    }
    if (finding) {
        UiAlert(
            onDismiss = { finding = false }, title = { Text("Find Projects") },
            text = {
                val list = foundRepos
                when {
                    list == null -> Text("Looking for projects on this phone…")
                    list.isEmpty() -> Text("No new project found.")
                    else -> Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                        list.forEach { path ->
                            UiRow(path.removePrefix("/root/"), copy = false, trailing = { Icon(Icons.Rounded.Add, "Add ${path.substringAfterLast('/')}", Modifier.size(22.dp), tint = p.label) }) {
                                mttyd.send("workspace-add", "path" to path); mttyd.foundRepos.value = list - path
                            }
                        }
                    }
                }
            },
            confirm = { UiAlertButton("Done", main = true) { finding = false } }, dismiss = null,
        )
    }
    if (cloning) RepoSheet(mttyd, projects.map { it.name }.toSet()) { cloning = false }
}

/** The last chat in [pr]: in its folder, its group folder or one of its repos. Null: no chat there yet. */
internal fun lastChatOf(pr: Project, lastChat: Map<String, Long>): Long? =
    (listOfNotNull(pr.path, pr.dir) + pr.repos.map { it.path }).mapNotNull { lastChat[it] }.maxOrNull()

/** [projects] with the ones of the newest chat first; projects with no chat keep the order of mttyd (newest folder) after them. */
internal fun sortByLastChat(projects: List<Project>, lastChat: Map<String, Long>): List<Project> =
    projects.withIndex().sortedWith(compareByDescending<IndexedValue<Project>> { lastChatOf(it.value, lastChat) ?: Long.MIN_VALUE }.thenBy { it.index }).map { it.value }

/**
 * A greeting for the home screen of New Chat (`local/UI-COPY-SPEC.md`, section 2): 95 percent from the pool of the [hour]
 * together with the Anytime pool, 5 percent from the rare pool.
 */
internal fun homeGreeting(hour: Int, random: kotlin.random.Random, plain: Boolean = false): String {
    if (plain) return (GREET_PLAIN + when (hour) { in 5..11 -> "Good morning"; in 12..17 -> "Good afternoon"; in 18..22 -> "Good evening"; else -> "Still up?" }).random(random)
    if (random.nextInt(100) < GREET_RARE_PERCENT) return GREET_RARE.random(random)
    val pool = when (hour) {
        in 5..11 -> GREET_MORNING
        in 12..17 -> GREET_AFTERNOON
        in 18..22 -> GREET_EVENING
        else -> GREET_NIGHT
    }
    return (pool + GREET_ANYTIME).random(random)
}

private const val GREET_RARE_PERCENT = 5

/** Greetings that need no coding words: Simple shows only these. */
private val GREET_PLAIN = listOf("What are we making?", "What do you need?", "Got an idea?", "Ready when you are", "What's first?", "Let's make something")

/** Greetings for 05:00 to 11:59. */
internal val GREET_MORNING = listOf(
    "Good morning",
    "Fresh build today?",
    "Ready to ship",
    "What's on the board?",
    "Coffee first, then code",
    "Clean slate",
    "Early commit energy",
    "Morning, builder",
    "Start small, ship fast",
    "What are we fixing first?",
    "New day, clean diff",
    "Booting up",
    "Let's break something",
    "Warm up the compiler",
    "First prompt of the day",
    "Zero warnings today",
    "Fresh terminal",
    "Ready when you are",
    "Morning sprint",
    "Let's make it clean",
)

/** Greetings for 12:00 to 17:59. */
internal val GREET_AFTERNOON = listOf(
    "What are we building?",
    "Pick a repo",
    "Back to it",
    "Midday refactor?",
    "Ship something real",
    "Next on the list",
    "Keep the momentum",
    "Time to build",
    "Where did we leave off?",
    "Drop a prompt",
    "Let's clean this up",
    "Agents standing by",
    "Quick fix or deep dive?",
    "Show me the bug",
    "One task at a time",
    "Let's test a theory",
    "Back in the shell",
    "Steady progress",
    "Trim the bloat",
    "What's broken now?",
)

/** Greetings for 18:00 to 22:59. */
internal val GREET_EVENING = listOf(
    "Good evening",
    "One more commit?",
    "Evening build",
    "What's next?",
    "Wrapping up or starting?",
    "Night shift incoming",
    "Polish before bed",
    "Evening sprint",
    "Quick evening fix",
    "Ship it tonight",
    "Last push of the day?",
    "Dim screens, sharp code",
    "Still got energy",
    "Golden hour coding",
    "One clean PR",
    "Let's land this",
    "Evening refactor",
    "Finish strong",
    "Just one quick change",
    "Make it green",
)

/** Greetings for 23:00 to 04:59. */
internal val GREET_NIGHT = listOf(
    "Hello, night owl",
    "Burning the midnight oil",
    "Late-night refactor?",
    "Quiet hours, clean code",
    "Still awake?",
    "3 AM commits hit different",
    "OLED hours",
    "Sleep is optional",
    "Just one more bug",
    "After-hours build",
    "No distractions now",
    "Night mode engaged",
    "Midnight debugging",
    "The quietest terminal",
    "Late shift",
    "Don't force-push at 3 AM",
    "One last test run",
    "Brain still compiling",
    "Peak focus hours",
    "Nightly build",
)

/** Greetings for any hour. */
internal val GREET_ANYTIME = listOf(
    "Linux in your pocket",
    "All agents ready",
    "Point me at a repo",
    "Less bloat, more speed",
    "Code is the truth",
    "Bring in a helper",
    "Ready to delegate",
    "Small diff, big win",
    "Zero boilerplate",
    "Terminal's warm",
    "Let's hunt a bug",
    "Cargo check awaits",
    "Read the code first",
    "Keep it minimal",
    "Your move",
)

/** Greetings for the rare ones (5 percent). */
internal val GREET_RARE = listOf(
    "Meow. Ready to code.",
    "Purring on aarch64",
    "The cat approves this diff",
    "No root, no problem",
    "rm -rf? Let's talk first.",
    "Cache is warm, move fast",
    "It compiled on the first try?!",
    "Works on my phone",
    "sudo make me a sandwich",
    "Zero electron, zero regrets",
    "Pocket mainframe online",
    "Trust the compiler",
    "Definitely not a quick fix",
    "git blame says it was you",
    "99 little bugs in the code...",
)

/** A sleek selector pill above the composer of the New Chat screen: an icon or brand mark and the current pick. */
@Composable
private fun HomePill(icon: androidx.compose.ui.graphics.vector.ImageVector?, brand: String?, text: String, picture: String? = null, onClick: () -> Unit) {
    val p = uiPaletteOf()
    UiPickPill(text, trailing = null, leading = {
        if (brand != null && hasBrandIcon(brand)) BrandIcon(brand, p.label, UiTokens.pillIcon)
        else ProjectIcon(picture, UiTokens.pillIcon) { icon?.let { Icon(it, null, Modifier.size(UiTokens.pillIcon), tint = p.secondary) } }
    }, height = UiTokens.chip, onClick = onClick)
}

/** Ours: the Quick Start chips and the folders of the home screen, and the size of its mark. */
/** Ours: after this time a start offers a way out. */
private const val SLOW_START_MS = 25_000L
/** Ours: the models of a list before "Show All". */
internal const val MODELS_SHORT = 30
private const val HOME_QUICK = 4
private const val HOME_CHATS = 3

/** True when [path] is the folder [cwd] or under it. The home folder holds every project, so only itself counts. */
internal fun inFolder(path: String, cwd: String?) = cwd != null && (path == cwd || (cwd != "/root" && path.startsWith("$cwd/")))

/** The newest [HOME_CHATS] sleeping chats of the folder [cwd]: no open chat, no failed run, no chat that runs outside mtty. */
internal fun folderChats(sessions: List<Session>, history: List<HistoryEntry>, cwd: String?): List<HistoryEntry> {
    val open = sessions.mapNotNullTo(HashSet()) { it.chat }
    return history.filter { it.id !in open && it.failed == null && !it.external && inFolder(it.cwd, cwd) }.sortedByDescending { it.modified }.take(HOME_CHATS)
}
/** What a new user can tap when no chat was started yet: it goes into the message box. */
private val HOME_EXAMPLES = listOf("Explain what this project does", "Make a small web page about my cat")
private val HOME_MARK = 44.dp
/** The `to` tag of an upload for the first message: SessionInputEffects leaves these to New Chat. */
private const val NEW_UPLOAD = "new"
/** Ours: the project icon at the start of a folder row. */
private val FOLDER_ICON = 28.dp

/** Ours: the projects the Folder group lists before "Show All". */
private const val FOLDERS_SHORT = 5

/**
 * One project in the Folder group: its name and a detail line (the branch, the changed files), and at the end the pills: the other
 * repos of a group ([repos], a tap opens their list) and the branch of the picked row ([branch], a tap opens the branches).
 */
@Composable
private fun FolderRow(
    title: String, detail: String, on: Boolean, branch: String?, repos: Int,
    onBranch: () -> Unit, onRepos: (() -> Unit)?, onLongClick: () -> Unit, icon: String? = null, onClick: () -> Unit,
) {
    val p = uiPaletteOf()
    UiRow(
        title, detail, copy = false, onLongClick = onLongClick, onClick = onClick,
        leading = { ProjectIcon(icon, FOLDER_ICON) { Icon(UiIcons.Folder, null, Modifier.size(FOLDER_ICON), tint = p.secondary) } },
        trailing = {
            if (onRepos != null) FolderPill(UiIcons.Folder, "$repos", "Other repos in $title", onRepos)
            if (branch != null) FolderPill(Icons.Rounded.AccountTree, branch, "Branch $branch", onBranch)
            androidx.compose.animation.AnimatedVisibility(on, enter = fadeIn(UiMotion.fade()), exit = fadeOut(UiMotion.fade())) { Icon(Icons.Rounded.Check, "Picked", Modifier.size(UiTokens.rowChevron), tint = p.label) }
        },
    )
}

/** A pick pill in a row (an icon and a short text) that opens a choice. */
@Composable
private fun FolderPill(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, label: String, onClick: () -> Unit) {
    val p = uiPaletteOf()
    UiPickPill(text, label, leading = { Icon(icon, null, Modifier.size(UiTokens.pillIcon), tint = p.secondary) }, onClick = onClick)
}

/** One pick row in a group: it adds the row padding, so the group draws only the separators. */
@Composable
private fun PickRow(
    title: String, detail: String?, on: Boolean, brand: String?,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onLongClick: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val p = uiPaletteOf()
    UiRow(
        title, detail, icon = icon, copy = false, onLongClick = onLongClick,
        leading = brand?.let { brandOfHarness(it) ?: it }?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, 22.dp) } },
        trailing = { androidx.compose.animation.AnimatedVisibility(on, enter = fadeIn(UiMotion.fade()), exit = fadeOut(UiMotion.fade())) { Icon(Icons.Rounded.Check, "Picked", Modifier.size(UiTokens.rowChevron), tint = p.accent) } },
        onClick = onClick,
    )
}

/** The model list, the effort and the default of the agent. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.ModelSection(choice: AgentChoice, harness: String, models: Map<String, Models>, hidden: Map<String, Set<String>>, launch: LaunchPrefs) {
    val p = uiPaletteOf()
    val sources = modelSources(harness)
    // The same id can sit in two sources: both show, each under its own source, so a tap says which harness serves it.
    val picks = sources.flatMap { h -> models[h]?.list.orEmpty().filter { it.usable && it.id !in hidden[h].orEmpty() }.map { h to it } }
    if (harness == "pi" && models["pi"]?.list.orEmpty().isEmpty()) {
        UiNote("No model yet. Set a provider key in Settings, Cloud providers.")
    }
    val model = choice.model
    // The default of the agent: "Reset default" at the end of the Model header while the pick is the default; else a row
    // under the section makes it the default.
    val changes by launch.defaultsChanged.collectAsState()
    val saved = remember(harness, changes) { launch.agentDefault(harness) }
    val isDefault = model != null && saved != null && saved.model == model && saved.source == choice.modelSource && saved.effort == choice.effort
    var query by remember { mutableStateOf("") }
    var allModels by remember(harness) { mutableStateOf(false) }
    if (picks.isNotEmpty()) {
        val pickedSource = (picks.firstOrNull { it.second.id == model && it.first == choice.modelSource } ?: picks.firstOrNull { it.second.id == model })?.first
        Row(Modifier.fillMaxWidth().padding(start = UiTokens.margin), verticalAlignment = Alignment.Bottom) {
            Text(uiTitle("Model"), Modifier.weight(1f).padding(top = UiTokens.gap, bottom = 8.dp), style = UiTokens.footnote, color = p.secondary)
            if (isDefault) Text(
                "Reset default",
                Modifier.clip(Corners.pill).clickable(role = Role.Button) { launch.setAgentDefault(harness, null) }
                    // The same padding as the title, so the header keeps its height when the reset shows or goes.
                    .padding(start = UiTokens.margin, end = UiTokens.margin, top = UiTokens.gap, bottom = 8.dp),
                style = UiTokens.footnote, color = p.accentText,
            )
        }
        Column {
            if (picks.size > 10) {
                UiField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search models") }, singleLine = true)
                Spacer(Modifier.height(UiTokens.gap))
            }
            val found = picks.filter { (_, m) -> query.isBlank() || m.id == model || m.name.contains(query, true) || m.id.contains(query, true) }
            UiGroup {
                row { PickRow("Default", "The model the agent picks", model == null, null) { choice.pickModel(null, null) } }
                val multi = found.map { (h, m) -> sourceLabel(h, m) }.distinct().size > 1
                // Hundreds of models (OpenRouter) made the sheet open slowly: the first ones, the picked one, then all on a tap or a search.
                val short = if (allModels || query.isNotBlank() || found.size <= MODELS_SHORT + 1) found else found.filterIndexed { i, (_, m) -> i < MODELS_SHORT || m.id == model }
                short.forEach { (h, m) ->
                    row {
                        PickRow(modelName(m.name), if (multi) sourceLabel(h, m) else null, m.id == model && h == pickedSource, null) { choice.pickModel(m.id, h) }
                    }
                }
                if (short.size < found.size) row { UiActionRow("Show All ${found.size} Models", icon = Icons.Rounded.ExpandMore) { allModels = true } }
            }
        }
    }
    // Each harness has its own levels: Claude effort, pi thinking, OpenCode variants, Codex reasoning.
    // The source of the tap decides when two sources list the same model.
    val owner = (picks.firstOrNull { it.second.id == model && it.first == choice.modelSource } ?: picks.firstOrNull { it.second.id == model })?.first ?: sources.first()
    val levels = newChatEfforts(owner, model, models)
    if (levels.isNotEmpty()) {
        Text(
            uiTitle(if (isPiHarness(owner)) "Thinking" else if (owner == "opencode" || owner == "codex") "Reasoning" else "Effort"),
            Modifier.padding(start = UiTokens.margin, top = UiTokens.gap, bottom = 8.dp), style = UiTokens.footnote, color = p.secondary,
        )
        UiSegmented(listOf("Default") + levels, choice.effort ?: "Default", copy = false) { choice.effort = it.takeIf { l -> l != "Default" } }
        Spacer(Modifier.height(UiTokens.margin + UiTokens.gap))
    }
    // No Model header (no model list): the reset stays a row here.
    if (model != null && (!isDefault || picks.isEmpty())) UiGroup {
        row {
            UiActionRow(if (isDefault) "Reset default" else "Make this the default of ${harnessLabel(harness)}") {
                launch.setAgentDefault(harness, if (isDefault) null else AgentDefault(model, choice.modelSource, choice.effort))
            }
        }
    }
}

/**
 * What the user picked for the new chat: the agent, the Claude Code account, the model with its source, and the effort.
 * One holder, so the screen and its model row read and change the same choice. Each field is Compose state.
 */
internal class AgentChoice(harness: String, account: String, model: String?, modelSource: String?, effort: String?) {
    var harness by androidx.compose.runtime.mutableStateOf(harness)
    var account by androidx.compose.runtime.mutableStateOf(account)
    var model by androidx.compose.runtime.mutableStateOf(model)
    /** The source of the picked model: the same id can belong to two harnesses, and the tap says which one. */
    var modelSource by androidx.compose.runtime.mutableStateOf(modelSource)
    var effort by androidx.compose.runtime.mutableStateOf(effort)

    /** A tap on an agent chip: the model and the effort of the agent before do not carry over. */
    fun pickAgent(h: String) {
        harness = h
        model = null
        modelSource = null
        effort = null
    }

    fun pickModel(id: String?, source: String?) {
        model = id
        modelSource = source
    }
}

/**
 * The home screen after Start, while the agent starts: the first message as the chat shows it (a bubble at the end side) and
 * the working mark with "Starting", at the bottom over the message box. The chat then fades in with the same rows in place.
 */
@Composable
private fun StartingChat(text: String, images: List<String>, harness: String, mttyd: Mttyd, p: UiTokens.Palette, onStop: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = UiTokens.margin, vertical = UiTokens.gap), verticalArrangement = Arrangement.spacedBy(Space.md, Alignment.Bottom)) {
        if (images.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
            images.forEach { path ->
                val pic = rememberPic(mttyd, path)
                Box(Modifier.size(STARTING_IMAGE).clip(Corners.medium).background(p.label.copy(alpha = UiTokens.FILL))) {
                    if (pic is Pic.Ready) androidx.compose.foundation.Image(pic.bitmap, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                }
            }
        }
        if (text.isNotEmpty()) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Text(
                text, Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(UiTokens.groupRadius)).background(p.bubble)
                    .padding(horizontal = UiTokens.margin, vertical = 10.dp),
                style = UiTokens.subhead, color = p.label, maxLines = 8, overflow = TextOverflow.Ellipsis,
            )
        }
        Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "Starting ${harnessLabel(harness)}" }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WorkingMark(22.dp)
            ShimmerText("Starting ${harnessLabel(harness)}", style = UiTokens.subhead, color = p.secondary)
        }
        // A start takes seconds. One that hangs gets a way out, and the message stays.
        var slow by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { kotlinx.coroutines.delay(SLOW_START_MS); slow = true }
        UiReveal(slow) {
            val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as App
            val nav = LocalSessionNav.current
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("This takes longer than usual. Your message is safe.", style = UiTokens.footnote, color = p.secondary)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    UiButton("Stop Waiting", small = true) { onStop() }
                    UiButton("Restart the Engine", small = true) { app.scope.launch { app.userland.restartMttyd()?.let { mttyd.open(it) } } }
                    nav?.settings?.let { go -> UiButton("Check mtty", small = true) { go("SelfCheck") } }
                }
            }
        }
    }
}

/** Ours: a picture of the first message while the agent starts. */
private val STARTING_IMAGE = 56.dp
