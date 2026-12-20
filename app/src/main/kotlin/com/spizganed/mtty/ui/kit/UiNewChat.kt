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

import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.ui.unit.Dp
import androidx.compose.material.icons.rounded.Folder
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
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Terminal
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
 * with the choices of the last chat. [onStart] runs after the message is sent. The Folder group also clones a repo, finds repos, and
 * (hold a folder) moves it to the trash or takes a saved folder off the list. A Go plan model of OpenCode asks for the Go key first.
 */
@Composable
fun UiNewChat(
    mttyd: Mttyd, launch: LaunchPrefs, busyPaths: Set<String>, onCancel: () -> Unit,
    bottomBarHeight: Dp = 0.dp,
    onDetailsChange: (Boolean) -> Unit = {},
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
    var project by remember { mutableStateOf(launch.lastProject) }
    var other by remember { mutableStateOf(false) }
    var otherPath by remember { mutableStateOf("/root") }
    // Every folder a chat can open in: the projects and the other repos of each group.
    val choices = remember(projects) { projects.flatMap { listOf(it) + it.repos } }
    LaunchedEffect(projects) {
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
    val cwd = if (other) otherPath.trim().takeIf { it.startsWith("/") } else project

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
    // and the model. "All Options" opens the full form below. [sheet]: the short picker that is open.
    var details by remember { mutableStateOf(false) }
    LaunchedEffect(details) { onDetailsChange(details) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onDetailsChange(false) } }
    var sheet by remember { mutableStateOf<String?>(null) }
    var firstText by remember { mutableStateOf("") }
    // The files of the first message: paths from `uploaded` (tagged "new", so no open chat takes them). [uploading]: files on
    // their way; Start waits for them, so no file is left out of the `new`.
    val firstFiles = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    var uploading by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        mttyd.events.collect { e ->
            when {
                e is Event.Uploaded && e.to == NEW_UPLOAD -> { firstFiles += e.path; uploading = maxOf(0, uploading - 1) }
                // A failed request is the answer of an upload too: mttyd answers each request once.
                e is Event.Failed && uploading > 0 -> uploading--
                else -> {}
            }
        }
    }
    val pick = rememberAttachPicker(mttyd, NEW_UPLOAD) { uploading = maxOf(0, uploading + it) }
    // One greeting for each visit of the screen.
    val greeting = remember { homeGreeting(java.time.LocalTime.now().hour, kotlin.random.Random.Default) }
    // After Start the home screen turns into the chat: the first message moves up as a bubble and the working mark shows, until
    // the session opens with a cross fade into the chat in the same place (the user asked: no jump to another screen).
    var starting by remember { mutableStateOf<String?>(null) }
    var startingImages by remember { mutableStateOf(emptyList<String>()) }
    val connected by mttyd.connected.collectAsState()
    // If starting a chat fails or mttyd disconnects/restarts, leave StartingChat and restore the typed text instead of getting stuck.
    LaunchedEffect(Unit) {
        mttyd.events.collect { e ->
            if (e is Event.Failed && starting != null) {
                val restore = starting.orEmpty()
                starting = null; startingImages = emptyList()
                if (firstText.isBlank() && restore.isNotBlank()) firstText = restore
                if (mttyd.firstMessage?.session == null) mttyd.firstMessage = null
            }
        }
    }
    LaunchedEffect(connected) {
        if (!connected && starting != null) {
            val restore = starting.orEmpty()
            starting = null; startingImages = emptyList()
            if (firstText.isBlank() && restore.isNotBlank()) firstText = restore
            if (mttyd.firstMessage?.session == null) mttyd.firstMessage = null
        }
    }
    fun startChat(at: String?) {
        Haptic.confirm(view)
        launch.saveLast(project, harness, choice.model, choice.effort, choice.modelSource)
        if (harness == "claude") launch.saveAccount(choice.account)
        // Claude models run on the account that the pick names. The Go and OpenRouter sources have their own login.
        val source = choice.modelSource ?: realHarness(harness, choice.model, models)
        val real = if (source == "claude") choice.account else source
        val level = choice.effort?.takeIf { it in effortsFor(real, choice.model, models) }
        // The folder of the pick, not a worktree that a branch made: the preset starts in the project.
        cwd?.let { launch.savePreset(Preset(real, it, choice.model, source, level)) }
        val text = firstText.trim()
        val files = firstFiles.toList()
        val fields = arrayOf<Pair<String, Any?>>(
            "cwd" to at, "harness" to real, "model" to choice.model, "effort" to level, *launch.fields(),
            *(if (launch.headlessFor(real)) arrayOf("headless" to true) else emptyArray()),
            // The first message of the home screen goes in with the start (the same field as Continue With Another Agent),
            // with its files: mttyd sends both as one message when the agent is ready.
            *(text.takeIf { it.isNotEmpty() }?.let { arrayOf("text" to it) } ?: emptyArray()),
            *(if (files.isNotEmpty()) arrayOf("files" to org.json.JSONArray(files)) else emptyArray()),
        )
        // A Go plan model of OpenCode needs the Go key before the first chat: ask for it, then start.
        mttyd.send("new", *fields)
        // The bubble as the chat shows a sent message (UiComposer): the words, "@path" for each file that is no image, the pictures.
        val images = files.filter { GLASS_IMAGE.containsMatchIn(it) }
        val shown = (listOf(text) + files.filterNot { GLASS_IMAGE.containsMatchIn(it) }.map { "@$it" }).filter { it.isNotBlank() }.joinToString(" ")
        starting = shown; startingImages = images; firstText = ""; firstFiles.clear(); details = false
        mttyd.firstMessage = if (shown.isNotEmpty() || images.isNotEmpty()) Mttyd.FirstMessage(shown, images) else null
        onStart()
    }
    // A preset chip: the chat starts at once with its agent, folder, model and effort.
    fun startPreset(pr: Preset) {
        Haptic.confirm(view)
        launch.saveLast(pr.cwd, if (pr.harness.startsWith("claude")) "claude" else pr.harness, pr.model, pr.effort, pr.source)
        val fields = arrayOf<Pair<String, Any?>>(
            "cwd" to pr.cwd, "harness" to pr.harness, "model" to pr.model, "effort" to pr.effort, *launch.fields(),
            *(if (launch.headlessFor(pr.harness)) arrayOf("headless" to true) else emptyArray()),
        )
        mttyd.send("new", *fields)
        starting = ""; details = false
        onStart()
    }
    fun useBranch(how: String) {
        waitBranch = true
        mttyd.send("branch-use", "path" to project, "branch" to branchPick, "mode" to how)
    }
    // The collector lives on: it must call the newest startChat, with the agent that is picked now.
    val start by androidx.compose.runtime.rememberUpdatedState({ at: String? -> startChat(at) })
    LaunchedEffect(Unit) { mttyd.branchReady.collect { path -> if (waitBranch) { waitBranch = false; start(path) } } }

    androidx.activity.compose.BackHandler(details) { details = false }
    val fadeSpec = UiMotion.fade<Float>()
    val slideSpec = UiMotion.settle<androidx.compose.ui.unit.IntOffset>()
    androidx.compose.animation.AnimatedContent(
        details, label = "newChatMode",
        transitionSpec = {
            if (targetState) (fadeIn(fadeSpec) + androidx.compose.animation.slideInHorizontally(slideSpec) { it / 4 }) togetherWith (fadeOut(fadeSpec) + androidx.compose.animation.slideOutHorizontally(slideSpec) { -it / 4 })
            else (fadeIn(fadeSpec) + androidx.compose.animation.slideInHorizontally(slideSpec) { -it / 4 }) togetherWith (fadeOut(fadeSpec) + androidx.compose.animation.slideOutHorizontally(slideSpec) { it / 4 })
        },
    ) { isDetails ->
    if (!isDetails) {
        val quick = presets.filter { pr -> projects.isEmpty() || pr.cwd == "/" || pr.cwd == "/sdcard" || choices.any { it.path == pr.cwd } }.take(HOME_QUICK)
        val ready = cwd != null && harness in chips && starting == null && uploading == 0
        Column(Modifier.fillMaxSize().background(p.content).statusBarsPadding().imePadding()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = UiTokens.margin, end = UiTokens.margin, top = MENU_TOP - (52.dp - UiTokens.hit) / 2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val sessions by mttyd.sessions.collectAsState()
                UiMenuIconButton("Open menu", unreadCount(sessions, null), onCancel)
                Spacer(Modifier.weight(1f))
                UiButton("All Options", icon = Icons.Rounded.Tune, small = true) { details = true }
            }
            val fade = UiMotion.fade<Float>()
            val rise = UiMotion.settle<androidx.compose.ui.unit.IntOffset>()
            androidx.compose.animation.AnimatedContent(
                starting, Modifier.weight(1f).fillMaxWidth(), label = "homeStart",
                transitionSpec = { (fadeIn(fade) + androidx.compose.animation.slideInVertically(rise) { it / 8 }) togetherWith fadeOut(fade) },
            ) { sent ->
            if (sent != null) StartingChat(sent, startingImages, harness, mttyd, p)
            else Column(Modifier.fillMaxSize().padding(horizontal = UiTokens.margin), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                val brand = brandOfHarness(harness)
                if (brand != null && hasBrandIcon(brand)) BrandIcon(brand, p.accent, HOME_MARK) else LogoHead(HOME_MARK.value.toInt(), p.accent)
                Spacer(Modifier.height(8.dp))
                Text(greeting, style = UiTokens.title2, color = p.label, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                if (quick.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        quick.forEach { pr ->
                            val what = pr.model?.let(::modelName) ?: harnessLabel(pr.harness)
                            val dirLabel = if (pr.cwd == "/sdcard") "Phone Storage" else folderName(pr.cwd) ?: "/"
                            UiChip("$dirLabel · $what", false, brandOfHarness(pr.harness), null) { startPreset(pr) }
                        }
                    }
                }
            }
            }
            // The message box: the first message (it may stay empty), then the pills and Start.
            val focusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = bottomBarHeight).padding(horizontal = UiTokens.margin, vertical = 6.dp).glass(RoundedCornerShape(UiTokens.groupRadius)).padding(4.dp)) {
                UiReveal(firstFiles.isNotEmpty()) {
                    Box(Modifier.padding(horizontal = UiTokens.gap, vertical = 6.dp)) { UiAttachmentChips(firstFiles.toList(), mttyd, null) { firstFiles.remove(it) } }
                }
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp)
                        .clickable(remember { MutableInteractionSource() }, null) { focusRequester.requestFocus() }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (firstText.isEmpty()) Text("Ask an agent...", style = UiTokens.body, color = p.secondary, maxLines = 1)
                    androidx.compose.foundation.text.BasicTextField(
                        firstText, { firstText = it },
                        Modifier.fillMaxWidth().focusRequester(focusRequester).semantics { contentDescription = "First message" },
                        textStyle = UiTokens.body.copy(color = p.label), cursorBrush = androidx.compose.ui.graphics.SolidColor(p.accent), maxLines = 6,
                    )
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Direct 1-tap universal file upload; shows a spinner while files are uploading.
                    Box(
                        Modifier.pressScale().size(HOME_BUTTON).clip(CircleShape)
                            .clickable(enabled = starting == null && uploading == 0, role = Role.Button) { pick() }
                            .semantics { contentDescription = if (uploading > 0) "Attaching files" else "Attach Photos & Files" },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (uploading > 0) WorkingSpinner(18)
                        else Icon(Icons.Rounded.Add, null, Modifier.size(20.dp), tint = p.secondary)
                    }
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val pickedIcon = projects.firstOrNull { pr -> !other && (pr.path == project || pr.repos.any { it.path == project }) }?.icon
                        val folderLabel = when (cwd) {
                            "/" -> "Linux System"
                            "/sdcard" -> "Phone Storage"
                            else -> folderName(cwd) ?: "Folder"
                        }
                        val folderIcon = when (cwd) {
                            "/" -> Icons.Rounded.Terminal
                            "/sdcard" -> Icons.Rounded.PhoneAndroid
                            else -> Icons.Rounded.Folder
                        }
                        HomePill(folderIcon, null, folderLabel, pickedIcon) { sheet = "folder" }
                        ModelAgentPill(harness, choice.model?.let(::modelName) ?: harnessLabel(harness), choice.effort, "Change agent, model or effort") { sheet = "model" }
                    }
                    Box(
                        Modifier.padding(1.dp).pressScale().size(36.dp).uiButtonSurface(CircleShape, accent = true, enabled = ready)
                            .clickable(enabled = ready, role = Role.Button) { startChat(cwd) }.semantics { contentDescription = "Start Chat" },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.ArrowUpward, null, Modifier.size(20.dp), tint = if (ready) p.accentText else p.secondary) }
                }
            }
        }
        // The short pickers. A long list or the rest of the options is on the full form.
        UiSheet(sheet == "folder", onDismiss = { sheet = null }) { _ ->
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp).padding(bottom = UiTokens.margin)) {
                UiGroup(header = "Folder") {
                    projects.take(HOME_FOLDERS).forEach { pr -> row { PickRow(pr.name, lastChatOf(pr, lastChat)?.let { ago(it) } ?: pr.branch, !other && (pr.path == project || pr.repos.any { it.path == project }), null) { project = pr.path; other = false; sheet = null } } }
                    row { PickRow("Phone Storage", "Android shared storage, /sdcard", !other && project == "/sdcard", null, icon = Icons.Rounded.PhoneAndroid) { project = "/sdcard"; other = false; sheet = null } }
                    row { PickRow("Linux System", "The whole system, from /", !other && project == "/", null, icon = Icons.Rounded.Terminal) { project = "/"; other = false; sheet = null } }
                    row { UiRow("All Folders and New Project", icon = Icons.Rounded.Tune, chevron = true) { sheet = null; details = true } }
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
                ModelSection(choice, harness, models, hidden, launch, expanded = true)
                if (harness == "claude" || harness == "antigravity" || harness == "opencode") UiGroup(header = "Permission mode", footer = PERMISSION_HELP[mode]) {
                    PERMISSION_MODES.filter { harness != "antigravity" || it.first != "auto" }.forEach { (id, label) -> row { PickRow(label, null, mode == id, null) { launch.setMode(id); if (id == "bypassPermissions") launch.setBypass(true) } } }
                }
            }
        }
    } else
    // The full form: every option. The back arrow goes back to the home screen.
    Box(Modifier.fillMaxSize()) {
    UiFrame("All Options", onBack = { details = false }) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin)) {
            // Quick Start: the newest starts of this screen, one tap each. Only the ones whose folder still exists.
            val quick = presets.filter { pr -> projects.isEmpty() || pr.cwd == "/" || pr.cwd == "/sdcard" || choices.any { it.path == pr.cwd } }
            if (quick.isNotEmpty()) {
                Text("Quick Start", Modifier.padding(start = UiTokens.margin, top = UiTokens.gap, bottom = 8.dp), style = UiTokens.footnote, color = p.secondary)
                androidx.compose.foundation.lazy.LazyRow(Modifier.fillMaxWidth().padding(bottom = UiTokens.margin), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(quick.size) { i ->
                        val pr = quick[i]
                        // The label names the agent or the model: two starts in one folder must not read the same (the icon alone is not enough).
                        val what = pr.model?.let(::modelName) ?: harnessLabel(pr.harness)
                        val dirLabel = if (pr.cwd == "/sdcard") "Phone Storage" else folderName(pr.cwd) ?: "/"
                        UiChip("$dirLabel · $what", false, brandOfHarness(pr.harness), null) { startPreset(pr) }
                    }
                }
            }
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
                            if (branchPill != null) null else shown.branch ?: "folder, no git",
                            shown.changed.takeIf { it > 0 }?.let { "$it changed" },
                            lastChatOf(pr, lastChat)?.let { ago(it) },
                        ).joinToString(" · ")
                        FolderRow(
                            shown.name, detail, on, branchPill, pr.repos.size,
                            onBranch = { branchOpen = true },
                            onRepos = if (pr.repos.isEmpty()) null else ({ reposOf = pr }),
                            onLongClick = { Haptic.confirm(view); held = pr }, icon = pr.icon,
                        ) { if (!on) { project = pr.path; other = false } }
                    }
                }
                if (projects.size > FOLDERS_SHORT + 1) row {
                    UiActionRow(if (allFolders) "Show Fewer" else "Show All ${projects.size} Folders", icon = if (allFolders) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore) { allFolders = !allFolders }
                }
                row { PickRow("Phone Storage", "Android shared storage, /sdcard", !other && project == "/sdcard", null, icon = Icons.Rounded.PhoneAndroid) { project = "/sdcard"; other = false } }
                row { PickRow("Linux System", "The whole system, from /", !other && project == "/", null, icon = Icons.Rounded.Terminal) { project = "/"; other = false } }
                row { PickRow("Other Folder", "Any folder of the Linux system", other, null, icon = Icons.Rounded.FolderOpen) { other = true } }
            }
            AnimatedVisibility(other, enter = fadeIn(UiMotion.fade()) + expandVertically(UiMotion.settle()), exit = fadeOut(UiMotion.fade()) + shrinkVertically(UiMotion.settle())) {
                Column(Modifier.padding(bottom = UiTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    UiField(otherPath, { otherPath = it }, Modifier.fillMaxWidth(), placeholder = { Text("Folder path") }, singleLine = true, isError = cwd == null)
                    UiButton("Save as Workspace", enabled = cwd != null) { mttyd.send("workspace-add", "path" to cwd); mttyd.send("projects") }
                }
            }
            // The ways to get a new folder: one line of buttons, not three rows in the list.
            @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
            androidx.compose.foundation.layout.FlowRow(
                Modifier.fillMaxWidth().padding(bottom = UiTokens.margin),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                UiButton("New Project", icon = Icons.Rounded.CreateNewFolder, small = true) { creating = !creating }
                UiButton("Clone", icon = androidx.compose.material.icons.Icons.Rounded.CloudDownload, small = true) { cloning = true }
                UiButton("Find Repos", icon = androidx.compose.material.icons.Icons.Rounded.Search, small = true) { finding = true; mttyd.foundRepos.value = null; mttyd.send("workspace-find") }
            }
            AnimatedVisibility(creating, enter = fadeIn(UiMotion.fade()) + expandVertically(UiMotion.settle()), exit = fadeOut(UiMotion.fade()) + shrinkVertically(UiMotion.settle())) {
                Row(Modifier.padding(bottom = UiTokens.margin), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    UiField(newName, { newName = it.trim() }, Modifier.weight(1f), placeholder = { Text("New project name") }, singleLine = true)
                    UiButton("Create", prominent = true, enabled = newName.isNotEmpty()) { mttyd.send("project-new", "name" to newName); newName = ""; creating = false }
                }
            }
            // Apple: one pick from a list is a grouped list with a checkmark. The accent stays for the Start button.
            UiGroup(header = "Agent", footer = if (noAgent) "No agent is installed yet. Install one in Settings, Agents. New Shell in the menu needs no agent." else harnessHint(harness)) {
                chips.forEach { c -> row { PickRow(harnessLabel(c), null, c == harness, c) { choice.pickAgent(c) } } }
            }
            if (harness == "claude" && claudeAccounts.size > 1) {
                UiGroup(header = "Account", footer = "Each account has its own Claude sign-in. Add more in Settings, Agents.") {
                    claudeAccounts.forEach { a ->
                        row { PickRow(a.name, if (a.signedIn) null else "Signs in at the first chat", a.harness == choice.account, null) { choice.account = a.harness } }
                    }
                }
            }
            ModelSection(choice, harness, models, hidden, launch)
            if (harness == "claude" || harness == "antigravity" || harness == "opencode") {
                UiGroup(header = "Permission mode", footer = PERMISSION_HELP[mode]) {
                    PERMISSION_MODES.filter { harness != "antigravity" || it.first != "auto" }.forEach { (id, label) ->
                        row { PickRow(label, null, mode == id, null) { launch.setMode(id); if (id == "bypassPermissions") launch.setBypass(true) } }
                    }
                }
            }
        }
        val ready = cwd != null && harness in chips
        // The button names the folder: the picked row can be far up the list.
        val where = when (cwd) {
            "/" -> " in the Linux System"
            "/sdcard" -> " in Phone Storage"
            else -> folderName(cwd)?.let { " in $it" }.orEmpty()
        }
        val on = branchPick?.takeIf { branches != null && it != branches.current }?.let { " on $it" }.orEmpty()
        UiButton(
            "Start Chat" + where + on, Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = UiTokens.margin, vertical = UiTokens.gap),
            prominent = true, enabled = ready, copy = false,
        ) {
            val pick = branchPick
            when {
                pick == null || branches == null || pick == branches.current -> startChat(cwd)
                project in busyPaths -> useBranch("worktree")
                branches.dirty -> askDirty = true
                else -> useBranch("checkout")
            }
        }
    }
    UiIconButton(
        Icons.AutoMirrored.Rounded.ArrowBack,
        "Back",
        { details = false },
        Modifier.align(Alignment.TopStart).statusBarsPadding().padding(start = UiTokens.margin, top = MENU_TOP),
    )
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
                        UiRow(r.name, r.branch ?: "folder, no git", copy = false, leading = (r.icon ?: pr.icon)?.let { i -> { ProjectIcon(i, UiTokens.rowIcon) } }, trailing = { if (!other && r.path == project) Icon(Icons.Rounded.Check, "Picked", Modifier.size(UiTokens.rowChevron), tint = p.accent) }) {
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
            onDismiss = { askDirty = false }, title = { Text("This workspace has changes") },
            text = { Text("Switch here: the changes stay in the files if they do not clash with $branchPick. Worktree: this chat gets its own folder and the changes stay on ${branches?.current}.") },
            confirm = { UiAlertButton("Switch here", main = true) { askDirty = false; useBranch("checkout") } },
            dismiss = { UiAlertButton("Use a worktree") { askDirty = false; useBranch("worktree") } },
        )
    }
    // Hold a folder: a saved folder (outside ~/projects) leaves the list; a project folder moves to the trash. Nothing is deleted.
    held?.let { pr ->
        val busy = pr.path in busyPaths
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
            onDismiss = { finding = false }, title = { Text("Find Repos") },
            text = {
                val list = foundRepos
                when {
                    list == null -> Text("Looking for git repos…")
                    list.isEmpty() -> Text("No new repos found.")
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
internal fun homeGreeting(hour: Int, random: kotlin.random.Random): String {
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
    "Spin up a subagent",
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

/** A pill in the message box of the New Chat home: an icon or a brand mark, and the pick. A tap opens its short picker. */
@Composable
private fun HomePill(icon: androidx.compose.ui.graphics.vector.ImageVector?, brand: String?, text: String, picture: String? = null, onClick: () -> Unit) {
    val p = uiPaletteOf()
    UiPickPill(text, trailing = null, leading = {
        if (brand != null && hasBrandIcon(brand)) BrandIcon(brand, p.label, UiTokens.pillIcon)
        else ProjectIcon(picture, UiTokens.pillIcon) { icon?.let { Icon(it, null, Modifier.size(UiTokens.pillIcon), tint = p.secondary) } }
    }, onClick = onClick)
}

/** Ours: the Quick Start chips and the folders of the home screen, and the size of its mark. */
private const val HOME_QUICK = 4
private const val HOME_FOLDERS = 8
private val HOME_MARK = 44.dp
/** Ours: the round Attach button in the message box of the home screen (the size of the one in the chat box). */
private val HOME_BUTTON = 38.dp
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
        leading = icon?.let { { ProjectIcon(it, FOLDER_ICON) } },
        trailing = {
            if (onRepos != null) FolderPill(Icons.Rounded.FolderOpen, "$repos", "Other repos in $title", onRepos)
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

/** The model list (inline when [expanded], collapsible otherwise), the effort and the default of the agent. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.ModelSection(choice: AgentChoice, harness: String, models: Map<String, Models>, hidden: Map<String, Set<String>>, launch: LaunchPrefs, expanded: Boolean = false) {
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
    var open by remember { mutableStateOf(false) }
    // Back closes the open list first.
    androidx.activity.compose.BackHandler(!expanded && open) { open = false }
    var query by remember { mutableStateOf("") }
    if (picks.isNotEmpty()) {
        val pickedSource = (picks.firstOrNull { it.second.id == model && it.first == choice.modelSource } ?: picks.firstOrNull { it.second.id == model })?.first
        val picked = picks.firstOrNull { it.second.id == model && it.first == pickedSource }?.second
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
        val list: @Composable () -> Unit = {
            Column {
                if (picks.size > 10) {
                    UiField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search models") }, singleLine = true)
                    Spacer(Modifier.height(UiTokens.gap))
                }
                val found = picks.filter { (_, m) -> query.isBlank() || m.id == model || m.name.contains(query, true) || m.id.contains(query, true) }
                UiGroup {
                    row { PickRow("Default", "The model the agent picks", model == null, null) { choice.pickModel(null, null); open = false } }
                    val multi = found.map { (h, m) -> sourceLabel(h, m) }.distinct().size > 1
                    found.forEach { (h, m) ->
                        row {
                            PickRow(modelName(m.name), if (multi) sourceLabel(h, m) else null, m.id == model && h == pickedSource, null) { choice.pickModel(m.id, h); open = false }
                        }
                    }
                }
            }
        }
        if (expanded) {
            list()
        } else {
            UiGroup {
                row { UiRow(picked?.name?.let(::modelName) ?: "Default", copy = false, chevron = true) { open = !open } }
            }
            AnimatedVisibility(open, enter = fadeIn(UiMotion.fade()) + expandVertically(UiMotion.settle()), exit = fadeOut(UiMotion.fade()) + shrinkVertically(UiMotion.settle())) {
                list()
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
private fun StartingChat(text: String, images: List<String>, harness: String, mttyd: Mttyd, p: UiTokens.Palette) {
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
                text, Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(UiTokens.groupRadius)).background(p.accent.copy(alpha = UiTokens.FILL))
                    .padding(horizontal = UiTokens.margin, vertical = 10.dp),
                style = UiTokens.subhead, color = p.label, maxLines = 8, overflow = TextOverflow.Ellipsis,
            )
        }
        Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "Starting ${harnessLabel(harness)}" }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WorkingMark(22.dp)
            ShimmerText("Starting ${harnessLabel(harness)}", style = UiTokens.subhead, color = p.secondary)
        }
    }
}

/** Ours: a picture of the first message while the agent starts. */
private val STARTING_IMAGE = 56.dp
