package com.spizganed.mtty.ui.kit
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.only
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.horizontalScroll
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.unit.dp

/** What [UiChat] shows while its chat has no session: the words of the bar, the message box, and the parts of its own. */
internal class NewChat(
    val folder: String, val onFolder: () -> Unit, val onModel: () -> Unit, val box: ChatStart,
    /** In the place of the messages: the greeting, then the first message while the agent starts. */
    val body: @Composable (top: Dp, bottom: Dp) -> Unit,
    /** The folder and the branch, over the message box. */
    val pills: @Composable () -> Unit,
    /** The pickers and the questions. */
    val sheets: @Composable () -> Unit,
)

/**
 * A chat before its first message. [UiChat] draws it with the same bar, list and message box as every chat; this is only what a
 * start needs: the agent, the Claude Code account, the folder with its branch, the model, the effort and the permission mode. It opens
 * with the choices of the last chat. [draft] holds the message box: it stays while another chat shows. [onStart] runs after the message is sent. The Folder group also clones a repo, finds repos, and
 * (hold a folder) moves it to the trash or takes a saved folder off the list. A Go plan model of OpenCode asks for the Go key first.
 */
@Composable
internal fun newChat(
    mttyd: Mttyd, launch: LaunchPrefs, draft: SessionScreenState, busyPaths: Set<String>,
    onOpen: (String) -> Unit,
    folder: androidx.compose.runtime.MutableState<String?>, onStart: () -> Unit,
): NewChat {
    val p = uiPaletteOf()
    val view = androidx.compose.ui.platform.LocalView.current
    val agents by mttyd.agentSetup.agents.collectAsState()
    val (projects, lastChat) = folderChoices(mttyd)
    val models by mttyd.models.collectAsState()
    val claudeAccounts by mttyd.accountSetup.claudeAccounts.collectAsState()
    val branchInfo by mttyd.branchInfo.collectAsState()
    val chips = agentChips(mttyd)
    val choice = remember { (launch.lastHarness ?: "claude").let { h -> launch.lastPick(h).let { AgentChoice(h, launch.lastAccount ?: "claude", it.model, it.source, it.effort) } } }
    val harness = choice.harness
    val modes = agents.firstOrNull { it.id == harness }?.modes.orEmpty()
    val mode = launch.modeOf(harness, modes)
    // No agent installed (mttyd has answered): no chat can start. A shell starts from New Shell in the menu drawer.
    val noAgent = agents.isNotEmpty() && chips.isEmpty()
    // A pick that is gone (an agent removed, or "shell" from before New Chat lost its Shell row) moves to the first agent.
    LaunchedEffect(chips) { if (chips.isNotEmpty() && harness !in chips) choice.pickAgent(chips.first(), launch.lastPick(chips.first())) }
    LaunchedEffect(claudeAccounts) { if (claudeAccounts.isNotEmpty() && claudeAccounts.none { it.harness == choice.account }) choice.account = "claude" }

    // Folder. The last folder stays picked while it exists; a folder outside ~/projects shows as "Other Folder".
    var project by remember { mutableStateOf(folder.value ?: launch.lastProject) }
    // A folder that is not in the list, from the folder browser or from a start elsewhere. Null: [project] counts.
    var otherPath by remember { mutableStateOf<String?>(null) }
    val other = otherPath != null
    var browse by remember { mutableStateOf(false) }
    // A start from a chat or from a project of the drawer brings its folder ([folder]), also while this screen shows.
    LaunchedEffect(folder.value) { folder.value?.let { project = it; otherPath = null; folder.value = null } }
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
            !known && otherPath == null -> otherPath = pr
        }
    }
    // A new system has no project yet: the chat starts in the home folder.
    val cwd = otherPath ?: project ?: "/root"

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
    val allFolders = remember { mutableStateOf(false) }
    var cloning by remember { mutableStateOf(false) }
    // A new empty project in ~/projects (mttyd project-new).
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var folderQuery by remember { mutableStateOf("") }
    var askedFind by remember { mutableStateOf(false) }
    val foundRepos by mttyd.foundRepos.collectAsState()

    // The home screen (after the Claude app): a greeting, Quick Start, and a message box with pills for the folder, the agent
    // and the model. [sheet]: the picker that is open.
    var sheet by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(sheet) { if (sheet != "folder") { folderQuery = ""; askedFind = false } }
    /** Where the folder dialog stands: under the title or on the message box, as it was opened. */
    var folderAt by remember { mutableStateOf(DialogAt.Box) }
    var firstText by draft::draft
    val firstFiles = draft.attachments
    val pick = rememberAttachPicker(mttyd, uploadTo(draft.name)) { draft.uploading = maxOf(0, draft.uploading + it) }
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
    val greeting = remember { homeGreeting(java.time.LocalTime.now().hour, kotlin.random.Random.Default, plain = ChatLook.detail == DetailLevel.Simple) }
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
            "new", "harness" to real, *fields, *launch.fields(mode),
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
    val real = choice.real(models)
    fun startChat(at: String?) {
        if (starting != null) return
        Haptic.confirm(view)
        launch.saveLast(if (other) cwd else project, harness, LastPick(choice.model, choice.modelSource, choice.effort))
        if (harness == "claude") launch.saveAccount(choice.account)
        val level = choice.effort?.takeIf { it in effortsFor(real, choice.model, models) }
        start(real, "cwd" to at, "model" to choice.model, "effort" to level)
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

        val ready = harness in chips && starting == null && !waitBranch
        val sessions by mttyd.sessions.collectAsState()
        val nav = LocalSessionNav.current
        val pickedIcon = projects.firstOrNull { pr -> !other && (pr.path == project || pr.repos.any { it.path == project }) }?.icon
        val branchSuffix = branchPick?.takeIf { branches != null && it != branches.current }?.let { " · $it" }.orEmpty()
        val modelLabel = choice.model?.let { id -> modelShownName(id, modelsFor(models, choice.modelSource ?: realHarness(harness, id, models))?.list) ?: modelName(id) }
        val brand = brandOfHarness(harness)
    val body: @Composable (Dp, Dp) -> Unit = { top, bottom ->
            val fade = UiMotion.fade<Float>()
            val rise = UiMotion.settle<androidx.compose.ui.unit.IntOffset>()
            androidx.compose.animation.AnimatedContent(
                starting, Modifier.fillMaxSize().padding(top = top, bottom = bottom), label = "homeStart",
                transitionSpec = { (fadeIn(fade) + androidx.compose.animation.slideInVertically(rise) { it / 8 }) togetherWith fadeOut(fade) },
            ) { sent ->
            if (sent != null) StartingChat(sent, startingImages, harness, mttyd, p, onStop = ::giveBack)
            // Centred when it fits; in landscape, with large fonts or with the keyboard up it scrolls.
            else androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) { val slot = maxHeight
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = slot).padding(horizontal = UiTokens.margin), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                // What waits for you or just happened comes first. Every other open chat is in the side menu.
                val unread = unreadSessions()
                val news = remember(sessions, unread) {
                    activeOrder(sessions, unread).filter { chatStatus(it, it.name in unread) != ChatStatus.Idle }.take(HOME_CHATS)
                }
                if (news.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        news.forEach { s -> androidx.compose.runtime.key(s.name) { OpenChatRow(s, chatStatus(s, s.name in unread)) { onOpen(s.name) } } }
                    }
                    Spacer(Modifier.height(Space.xl))
                }
                if (brand != null && hasBrandIcon(brand)) BrandIcon(brand, p.accent, HOME_MARK) else LogoHead(HOME_MARK.value.toInt(), p.accent)
                Spacer(Modifier.height(Space.sm))
                Text(greeting, style = UiTokens.title2, color = p.label, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                // Nothing can start without an agent: say it, with the one thing to do.
                if (noAgent) {
                    Text("Install an agent to start.", Modifier.padding(top = Space.sm, bottom = UiTokens.margin), style = UiTokens.subhead, color = p.secondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    nav?.settings?.let { go -> UiButton("Install Agent", icon = UiIcons.Helper, prominent = true) { go("Agents") } }
                }
            }
            }
            }
    }
    val pills: @Composable () -> Unit = {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Space.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HomePill(folderMark(cwd), null, folderTitle(cwd), pickedIcon) { browse = false; folderAt = DialogAt.Box; sheet = "folder" }
                    if (branches != null && branches.list.size > 1) {
                        HomePill(Icons.Rounded.AccountTree, null, branchPick ?: branches.current) { branchOpen = true }
                    }
                }
    }
    val sheets: @Composable () -> Unit = {
        // A folder of the browser: one of the list is picked there, any other one stands for itself.
        fun take(path: String) {
            if (path == "/" || path == "/sdcard" || choices.any { it.path == path }) { project = path; otherPath = null } else otherPath = path
            sheet = null
        }
        UiDialog(sheet == "folder" && !browse, onDismiss = { sheet = null }, at = folderAt) {
            fun askFind() {
                if (!askedFind) {
                    askedFind = true
                    mttyd.foundRepos.value = null
                    mttyd.send("workspace-find")
                }
            }
            UiSearchField(
                folderQuery, { folderQuery = it; if (it.isNotEmpty()) askFind() },
                Modifier.padding(bottom = Space.sm).onFocusChanged { if (it.isFocused) askFind() },
                placeholder = "Find a project",
            )
            val searching = folderQuery.isNotBlank()
            val shownProjects = remember(projects, folderQuery) { filterProjects(projects, folderQuery) }
            val extraRepos = remember(foundRepos, folderQuery) { foundRepos?.let { filterFoundRepos(it, folderQuery) }.orEmpty() }
            if (!searching || shownProjects.isNotEmpty()) {
                // Folder first: where the chat works is the pick that changes most.
                FolderList(
                    shownProjects, lastChat, project, other, if (searching) remember { mutableStateOf(true) } else allFolders,
                    onPick = ::take, onOther = { browse = true },
                    onRepos = { reposOf = it },
                    branch = (branchPick ?: branches?.current).takeIf { branches != null && branches.list.size > 1 }, onBranch = { branchOpen = true },
                    onHold = { held = it },
                    showPlaces = !searching,
                )
            }
            if (extraRepos.isNotEmpty()) {
                UiGroup {
                    extraRepos.forEach { path ->
                        row {
                            UiRow(path.removePrefix("/root/"), copy = false, trailing = { Icon(Icons.Rounded.Add, "Add ${path.substringAfterLast('/')}", Modifier.size(22.dp), tint = p.accent) }) {
                                mttyd.send("workspace-add", "path" to path)
                                mttyd.foundRepos.value = foundRepos.orEmpty() - path
                            }
                        }
                    }
                }
            } else if (searching && shownProjects.isEmpty()) {
                UiNote(if (askedFind && foundRepos == null) "Looking for projects…" else "No matching projects.")
            }
            Row(Modifier.fillMaxWidth().padding(vertical = Space.sm), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UiButton("New", Modifier.weight(1f).semantics { contentDescription = "New project" }, icon = UiIcons.Folder, small = true) { creating = !creating }
                UiButton("Clone", Modifier.weight(1f).semantics { contentDescription = "Clone from GitHub" }, leading = { BrandIcon("github", it, 16.dp, useTint = true) }, small = true) { cloning = true }
            }
            AnimatedVisibility(creating, enter = fadeIn(UiMotion.fade()) + expandVertically(UiMotion.settle()), exit = fadeOut(UiMotion.fade()) + shrinkVertically(UiMotion.settle())) {
                Row(Modifier.padding(bottom = UiTokens.margin), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    UiField(newName, { newName = it.trim() }, Modifier.weight(1f), placeholder = { Text("New project name") }, singleLine = true)
                    UiButton("Create", prominent = true, enabled = newName.isNotEmpty()) { mttyd.send("project-new", "name" to newName); newName = ""; creating = false }
                }
            }
        }
        UiCover(sheet == "folder" && browse, "Choose Folder", onDismiss = { browse = false }) {
            FolderBrowser(cwd, ::take, onSave = { take(it); mttyd.send("workspace-add", "path" to it); mttyd.send("projects") })
        }
        UiDialog(sheet == "model", onDismiss = { sheet = null }, at = DialogAt.Box) {
            AgentPicker(mttyd, choice, chips, launch)
        }
    if (branchOpen && branches != null) {
        UiAlert(
            onDismiss = { branchOpen = false }, title = { Text("Branch") },
            text = {
                UiGroup {
                    branches.list.forEach { b ->
                        row { UiRow(b + if (b == branches.current) " (now)" else "", copy = false, trailing = { if (b == (branchPick ?: branches.current)) Icon(Icons.Rounded.Check, "Picked", Modifier.size(UiTokens.rowChevron), tint = p.accent) }) {
                            branchPick = b; branchOpen = false
                        } }
                    }
                }
            },
            confirm = { UiAlertButton("Cancel") { branchOpen = false } }, dismiss = null, wide = true,
        )
    }
    reposOf?.let { pr -> ReposAlert(pr, project.takeIf { !other }, onPick = { project = it; otherPath = null; reposOf = null }) { reposOf = null } }
    if (askDirty) {
        UiAlert(
            onDismiss = { askDirty = false }, title = { Text("This folder has unsaved changes") },
            text = { Text("Switch here takes the changes along. A copy leaves them.") },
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
                        else -> "Moves to ~/.local/share/mtty/trash. Nothing is deleted."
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
    if (cloning) RepoPage(mttyd, projects.map { it.name }.toSet()) { cloning = false }
    }
    return NewChat(
        folderTitle(cwd) + branchSuffix, onFolder = { browse = false; folderAt = DialogAt.Bar; sheet = "folder" }, onModel = { sheet = "model" },
        box = ChatStart(harness, modelLabel ?: harnessLabel(harness), startEffort(real, choice.model, choice.effort, models), newChatEfforts(real, choice.model, models), mode ?: modes.firstOrNull()?.id, modes, ready, ::startPicked, { launch.setMode(harness, it) }, cwd),
        body = body, pills = pills, sheets = sheets,
    )
}

/** The level that a new chat runs at: the [picked] one when the model has it, else the default that mttyd knows. Null: nobody can tell. */
internal fun startEffort(harness: String, model: String?, picked: String?, models: Map<String, Models>): String? {
    val levels = newChatEfforts(harness, model, models)
    return picked?.takeIf { it in levels } ?: agentEffort(harness, model, models)?.takeIf { it in levels }
}

/** The level of the agent itself, when a chat names none. */
private fun agentEffort(harness: String, model: String?, models: Map<String, Models>): String? =
    modelsFor(models, harness)?.let { m -> m.defaultEffort ?: m.list.firstOrNull { it.id == model }?.defaultEffort }

/** The last chat in [pr]: in its folder, its group folder or one of its repos. Null: no chat there yet. */
internal fun lastChatOf(pr: Project, lastChat: Map<String, Long>): Long? =
    (listOfNotNull(pr.path, pr.dir) + pr.repos.map { it.path }).mapNotNull { lastChat[it] }.maxOrNull()

/** [projects] with the ones of the newest chat first; projects with no chat keep the order of mttyd (newest folder) after them. */
internal fun sortByLastChat(projects: List<Project>, lastChat: Map<String, Long>): List<Project> =
    projects.withIndex().sortedWith(compareByDescending<IndexedValue<Project>> { lastChatOf(it.value, lastChat) ?: Long.MIN_VALUE }.thenBy { it.index }).map { it.value }

/** Projects matching [query] by name, path, or any nested repo's name or path. */
internal fun filterProjects(projects: List<Project>, query: String): List<Project> {
    val q = query.trim()
    if (q.isEmpty()) return projects
    return projects.filter { pr ->
        pr.name.contains(q, ignoreCase = true) || pr.path.contains(q, ignoreCase = true) ||
            pr.repos.any { it.name.contains(q, ignoreCase = true) || it.path.contains(q, ignoreCase = true) }
    }
}

/** Discovered repos matching [query] by path. */
internal fun filterFoundRepos(repos: List<String>, query: String): List<String> {
    val q = query.trim()
    if (q.isEmpty()) return repos
    return repos.filter { it.contains(q, ignoreCase = true) }
}

/**
 * A greeting for the home screen of New Chat (`local/UI-COPY-SPEC.md`, section 2): 95 percent from the pool of the [hour]
 * together with the Anytime pool, 5 percent from the rare pool.
 */
internal fun homeGreeting(hour: Int, random: kotlin.random.Random, plain: Boolean = false): String {
    if (plain) return GREET_PLAIN.random(random)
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
private val GREET_PLAIN = listOf(
    "You opened the app on purpose",
    "Still staring at a phone",
    "Nothing here until you type",
    "Go on, ruin the silence",
    "I have nowhere else to be",
    "Bold of you to start now",
    "We both know you are stalling",
    "Say something, anything",
    "This could have been a nap",
)

/** Greetings for 05:00 to 11:59. */
internal val GREET_MORNING = listOf(
    "Too early for a stack trace",
    "The sun is up, unfortunately",
    "Barely awake, already in bash",
    "Morning, the build is still red",
    "First mistake of the day?",
    "Checking logs before breakfast",
    "Fresh day, same broken repo",
    "Woke up and chose a terminal",
    "Your brain has not booted yet",
    "Start small, break something big",
    "Early enough to regret later",
    "Sunlight hits the screen weird",
    "No thoughts, just git status",
    "Still yesterday in my head",
)

/** Greetings for 12:00 to 17:59. */
internal val GREET_AFTERNOON = listOf(
    "Midday slump, terminal edition",
    "Half the day is already gone",
    "Pretending to work on a phone",
    "Three pm and zero commits",
    "Lunch did not fix the bug",
    "Five minute fix, hour three",
    "The meeting could have been bash",
    "Battery at forty, morale lower",
    "Still avoiding that one ticket",
    "Peak hours for bad decisions",
    "Your thumb is doing real work",
    "Afternoon refactor, bold move",
    "Time is fake until five pm",
    "One more tab will not save you",
)

/** Greetings for 18:00 to 22:59. */
internal val GREET_EVENING = listOf(
    "Should have closed this at six",
    "Dinner can wait, the diff cannot",
    "Still on the clock in spirit",
    "One last fix before you lie",
    "Evening deploy, brave choice",
    "The day ended, the bug did not",
    "Winding down with a segfault",
    "Almost done, said two hours ago",
    "Dark outside, brighter in here",
    "You said just one quick check",
    "Couch coding is still coding",
    "Last commit of the evening, sure",
    "Sunset and a failing test",
    "Your eyes are begging for mercy",
)

/** Greetings for 23:00 to 04:59. */
internal val GREET_NIGHT = listOf(
    "Nothing good compiles at 3 am",
    "Go to bed, the bug will wait",
    "Normal people are asleep",
    "Fixing prod from under a blanket",
    "Sleep is just a background job",
    "Who are you even awake for?",
    "Tomorrow you will hate this diff",
    "One thumb, zero sleep",
    "Midnight is when the logs confess",
    "The phone is warm, so is the CPU",
    "You could be asleep right now",
    "Late night git push, no witnesses",
    "Still up, still debugging",
)

/** Greetings for any hour. */
internal val GREET_ANYTIME = listOf(
    "Type something, I will judge it",
    "A whole Linux box in your pocket",
    "Your thumbs vs a real shell",
    "What broke this time?",
    "Show me the cursed repo",
    "I hope you committed first",
    "Another day, another rebase",
    "Let me guess, permissions again",
    "Blame the cache, it is easier",
    "Do not ask what is in /tmp",
    "It worked five minutes ago",
    "Just one quick grep, allegedly",
    "Your RAM is doing its best",
    "We can pretend this is planned",
    "Nothing a force push cannot ruin",
    "Running Linux on a glass brick",
    "Let us see what catches fire",
    "I am ready to read bad logs",
    "Bold to do this on a tiny screen",
    "Tell me what you broke",
    "No tests, just vibes and stderr",
    "Waiting for a terrible idea",
    "Paste the error and walk away",
)

/** Greetings for the rare ones (5 percent). */
internal val GREET_RARE = listOf(
    "The cat stepped on rm -rf",
    "The cat hates your indentation",
    "Cat on the keyboard, cleaner diff",
    "The cat wants root access",
    "The cat is compiling, be quiet",
    "The cat pushed straight to main",
    "A cat lives in /dev/null",
    "Somewhere, a cron job is crying",
    "Your phone has opinions now",
    "I can hear the fanless CPU",
    "The kernel knows what you did",
    "The cat is the senior engineer",
    "Feed the cat, then fix the build",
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

/** Ours: after this time a start offers a way out. */
private const val SLOW_START_MS = 25_000L
/** Ours: the models of a list before "Show All". */
internal const val MODELS_SHORT = 30
/** Ours: the chats that need you on a new chat, at the most, and the size of the mark. */
private const val HOME_CHATS = 3

private val HOME_MARK = 44.dp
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
                Box(Modifier.size(STARTING_IMAGE).clip(Corners.row).background(p.label.copy(alpha = UiTokens.FILL))) {
                    if (pic is Pic.Ready) androidx.compose.foundation.Image(pic.bitmap, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                }
            }
        }
        if (text.isNotEmpty()) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            if (ChatLook.ownBubble) {
                Box(Modifier.widthIn(max = 300.dp).pillLine(p.accent, Corners.box)) {
                    Text(
                        text, Modifier.padding(horizontal = UiTokens.margin, vertical = 10.dp),
                        style = UiTokens.subhead, color = p.label, maxLines = 8, overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Box(Modifier.widthIn(max = 300.dp).padding(horizontal = Space.sm, vertical = Space.xs)) {
                    Markdown(text, selectable = false, codeColor = p.accent, textColor = p.accent)
                }
            }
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
                    UiButton("Stop", small = true) { onStop() }
                    UiButton("Restart Engine", small = true) { app.scope.launch { app.userland.restartMttyd()?.let { mttyd.open(it) } } }
                    nav?.settings?.let { go -> UiButton("Check mtty", small = true) { go("SelfCheck") } }
                }
            }
        }
    }
}

/** Ours: a picture of the first message while the agent starts. */
private val STARTING_IMAGE = 56.dp
