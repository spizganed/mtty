package com.spizganed.mtty

import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Search
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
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
fun GlassNewChat(mttyd: Mttyd, launch: LaunchPrefs, busyPaths: Set<String>, onCancel: () -> Unit, onStart: () -> Unit) {
    val p = glassPaletteOf()
    val view = androidx.compose.ui.platform.LocalView.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val hidden by remember { HiddenModels(context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)) }.map.collectAsState()
    val agents by mttyd.agentSetup.agents.collectAsState()
    val harnesses by mttyd.harness.collectAsState()
    val projects by mttyd.projects.collectAsState()
    val models by mttyd.models.collectAsState()
    val claudeAccounts by mttyd.accountSetup.claudeAccounts.collectAsState()
    val branchInfo by mttyd.branchInfo.collectAsState()
    val mode by launch.mode.collectAsState()
    LaunchedEffect(Unit) { mttyd.agentSetup.refreshAgents(); mttyd.accountSetup.refreshClaude(); mttyd.send("projects") }
    LaunchedEffect(harnesses) { harnesses.forEach { mttyd.send("models", "harness" to it) } }

    // Agent: only installed agents show. Before mttyd answers, all show. The shell is no agent, but it starts here too.
    val chips = listOf("claude", "opencode", "pi", "pimono", "codex", "hermes", "antigravity", "cursor", "grok", "deepseek").filter { c ->
        (agents.isEmpty() || agents.firstOrNull { it.id == c }?.installed == true) && c in harnesses
    }
    val choice = remember { AgentChoice(launch.lastHarness ?: "claude", launch.lastAccount ?: "claude", launch.lastModel, launch.lastSource, launch.lastEffort) }
    val harness = choice.harness
    val isShell = harness == SHELL
    // No agent installed (mttyd has answered): the shell is the only choice.
    val noAgent = agents.isNotEmpty() && chips.isEmpty()
    LaunchedEffect(chips, noAgent) {
        if (chips.isNotEmpty() && harness != SHELL && harness !in chips) choice.pickAgent(chips.first())
        if (noAgent && harness != SHELL) choice.pickAgent(SHELL)
    }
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
    LaunchedEffect(projects) {
        val pr = project
        if (projects.isEmpty()) return@LaunchedEffect
        val known = pr == "/" || projects.any { it.path == pr }
        val gone = pr != null && !known && projects.any { it.path.substringBeforeLast('/') == pr.substringBeforeLast('/') }
        when {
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
    val workspace = if (other) null else projects.firstOrNull { it.path == project }
    // A new list of projects keeps the pick; only another folder clears it.
    LaunchedEffect(project, other) { branchPick = null }
    LaunchedEffect(project, other, projects) {
        if (workspace?.branch != null) mttyd.send("branches", "path" to workspace.path)
    }
    val branches = branchInfo?.takeIf { it.path == project && !other }

    var held by remember { mutableStateOf<Project?>(null) }
    var cloning by remember { mutableStateOf(false) }
    // A new empty project in ~/projects (mttyd project-new).
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var finding by remember { mutableStateOf(false) }
    val foundRepos by mttyd.foundRepos.collectAsState()
    var goKeyFor by remember { mutableStateOf<Array<Pair<String, Any?>>?>(null) }

    fun startChat(at: String?) {
        Haptic.confirm(view)
        if (isShell) {
            mttyd.send("new", "harness" to SHELL, "cwd" to at, *launch.fields())
            onStart()
            return
        }
        launch.saveLast(project, harness, choice.model, choice.effort, choice.modelSource)
        if (harness == "claude") launch.saveAccount(choice.account)
        // Claude models run on the account that the pick names. The Go and OpenRouter sources have their own login.
        val source = choice.modelSource ?: realHarness(harness, choice.model, models)
        val real = if (source == "claude") choice.account else source
        val level = choice.effort?.takeIf { it in effortsFor(real, choice.model, models) }
        val fields = arrayOf<Pair<String, Any?>>(
            "cwd" to at, "harness" to real, "model" to choice.model, "effort" to level, *launch.fields(),
            *(if (launch.headlessFor(real)) arrayOf("headless" to true) else emptyArray()),
        )
        // A Go plan model of OpenCode needs the Go key before the first chat: ask for it, then start.
        if (needsGoKey(real, choice.model, models)) { goKeyFor = fields; return }
        mttyd.send("new", *fields)
        onStart()
    }
    fun useBranch(how: String) {
        waitBranch = true
        mttyd.send("branch-use", "path" to project, "branch" to branchPick, "mode" to how)
    }
    // The collector lives on: it must call the newest startChat, with the agent that is picked now.
    val start by androidx.compose.runtime.rememberUpdatedState({ at: String? -> startChat(at) })
    LaunchedEffect(Unit) { mttyd.branchReady.collect { path -> if (waitBranch) { waitBranch = false; start(path) } } }

    GlassFrame(
        "New Chat",
        actions = {
            Box(
                Modifier.heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.10f))
                    .clickable(role = Role.Button, onClick = onCancel).padding(horizontal = GlassTokens.margin), contentAlignment = Alignment.Center,
            ) { Text("Cancel", style = GlassTokens.body, color = p.label) }
        },
    ) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = GlassTokens.margin)) {
            // Apple: one pick from a list is a grouped list with a checkmark. The accent stays for the Start button.
            GlassGroup(header = "Agent", footer = if (noAgent) "No agent is installed yet. Install one in Settings, Agents. A shell needs no agent." else if (isShell) "A terminal, no agent." else harnessHint(harness)) {
                chips.forEach { c -> row { PickRow(harnessLabel(c), null, c == harness, c) { choice.pickAgent(c) } } }
                row { PickRow("Shell", "A terminal, no agent", isShell, SHELL) { choice.pickAgent(SHELL) } }
            }
            if (harness == "claude" && claudeAccounts.size > 1) {
                GlassGroup(header = "Account", footer = "Each account has its own Claude sign-in. Add more in Settings, Agents.") {
                    claudeAccounts.forEach { a ->
                        row { PickRow(a.name, if (a.signedIn) null else "Signs in at the first chat", a.harness == choice.account, null) { choice.account = a.harness } }
                    }
                }
            }
            GlassGroup(header = "Folder", footer = "Hold a folder to move it to the trash, or to take a saved folder off the list.") {
                projects.forEach { pr ->
                    row {
                        PickRow(pr.name, pr.branch ?: "folder, no git", !other && pr.path == project, null, onLongClick = { Haptic.confirm(view); held = pr }) {
                            project = pr.path; other = false
                        }
                    }
                }
                row { PickRow("Linux System", "The whole system, from /", !other && project == "/", null) { project = "/"; other = false } }
                row { PickRow("Other Folder", "Any folder of the Linux system", other, null) { other = true } }
                row { GlassActionRow("New Project", icon = androidx.compose.material.icons.Icons.Rounded.CreateNewFolder) { creating = !creating } }
                row { GlassActionRow("Clone from GitHub", icon = androidx.compose.material.icons.Icons.Rounded.CloudDownload) { cloning = true } }
                row { GlassActionRow("Find Repos", icon = androidx.compose.material.icons.Icons.Rounded.Search) { finding = true; mttyd.foundRepos.value = null; mttyd.send("workspace-find") } }
            }
            AnimatedVisibility(creating, enter = fadeIn(GlassMotion.fade()) + expandVertically(GlassMotion.settle()), exit = fadeOut(GlassMotion.fade()) + shrinkVertically(GlassMotion.settle())) {
                Row(Modifier.padding(bottom = GlassTokens.margin), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(newName, { newName = it.trim() }, Modifier.weight(1f), placeholder = { Text("New project name") }, singleLine = true)
                    GlassButton("Create", prominent = true, enabled = newName.isNotEmpty()) { mttyd.send("project-new", "name" to newName); newName = ""; creating = false }
                }
            }
            AnimatedVisibility(other, enter = fadeIn(GlassMotion.fade()) + expandVertically(GlassMotion.settle()), exit = fadeOut(GlassMotion.fade()) + shrinkVertically(GlassMotion.settle())) {
                Column(Modifier.padding(bottom = GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(otherPath, { otherPath = it }, Modifier.fillMaxWidth(), placeholder = { Text("Folder path") }, singleLine = true, isError = cwd == null)
                    GlassButton("Save as Workspace", enabled = cwd != null) { mttyd.send("workspace-add", "path" to cwd); mttyd.send("projects") }
                }
            }
            if (branches != null && !isShell && branches.list.size > 1) {
                GlassGroup(footer = "A branch other than the current one changes the folder when the chat starts.") {
                    row { GlassRow("Branch", value = branchPick ?: branches.current, copy = false, chevron = true) { branchOpen = true } }
                }
            }
            if (!isShell) ModelSection(choice, harness, models, hidden, launch)
            if (harness == "claude") {
                GlassGroup(header = "Permission mode", footer = PERMISSION_HELP[mode]) {
                    PERMISSION_MODES.forEach { (id, label) ->
                        row { PickRow(label, null, mode == id, null) { launch.setMode(id); if (id == "bypassPermissions") launch.setBypass(true) } }
                    }
                }
            }
        }
        val ready = cwd != null
        val startAlpha by animateFloatAsState(if (ready) 1f else 0.4f, GlassMotion.fade(), label = "start")
        Box(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap).heightIn(min = 52.dp)
                .clip(RoundedCornerShape(50)).background(p.accent.copy(alpha = 0.9f * startAlpha))
                .clickable(enabled = ready, role = Role.Button) {
                    val pick = branchPick
                    when {
                        isShell || pick == null || branches == null || pick == branches.current -> startChat(cwd)
                        project in busyPaths -> useBranch("worktree")
                        branches.dirty -> askDirty = true
                        else -> useBranch("checkout")
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            // The button names the folder: the picked row can be far up the list.
            val where = folderName(cwd)?.let { if (it == "/") " in the Linux System" else " in $it" }.orEmpty()
            Text((if (isShell) "Start Shell" else "Start Chat") + where, Modifier.padding(horizontal = GlassTokens.margin), style = GlassTokens.headline, color = Color.Black.copy(alpha = startAlpha), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }

    if (branchOpen && branches != null) {
        GlassAlert(
            onDismiss = { branchOpen = false }, title = { Text("Branch") },
            text = {
                Column {
                    branches.list.forEach { b ->
                        GlassRow(b + if (b == branches.current) " (now)" else "", copy = false, trailing = { if (b == (branchPick ?: branches.current)) Icon(Icons.Rounded.Check, "Picked", Modifier.size(22.dp), tint = p.label) }) {
                            branchPick = b; branchOpen = false
                        }
                    }
                }
            },
            confirm = { androidx.compose.material3.TextButton({ branchOpen = false }) { Text("Cancel", color = p.label) } }, dismiss = null,
        )
    }
    if (askDirty) {
        GlassAlert(
            onDismiss = { askDirty = false }, title = { Text("This workspace has changes") },
            text = { Text("Switch here: the changes stay in the files if they do not clash with $branchPick. Worktree: this chat gets its own folder and the changes stay on ${branches?.current}.") },
            confirm = { androidx.compose.material3.TextButton({ askDirty = false; useBranch("checkout") }) { Text("Switch here", color = p.label) } },
            dismiss = { androidx.compose.material3.TextButton({ askDirty = false; useBranch("worktree") }) { Text("Use a worktree", color = p.label) } },
        )
    }
    // Hold a folder: a saved folder (outside ~/projects) leaves the list; a project folder moves to the trash. Nothing is deleted.
    held?.let { pr ->
        val busy = pr.path in busyPaths
        GlassAlert(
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
                if (pr.saved || !busy) androidx.compose.material3.TextButton({
                    if (pr.saved) mttyd.send("workspace-remove", "path" to pr.path) else mttyd.send("project-trash", "name" to pr.name)
                    held = null
                }) { Text(if (pr.saved) "Remove" else "Move to Trash", color = MaterialTheme.colorScheme.error) }
                else androidx.compose.material3.TextButton({ held = null }) { Text("Close", color = p.label) }
            },
            dismiss = if (pr.saved || !busy) ({ androidx.compose.material3.TextButton({ held = null }) { Text("Cancel", color = p.label) } }) else null,
        )
    }
    if (finding) {
        GlassAlert(
            onDismiss = { finding = false }, title = { Text("Find Repos") },
            text = {
                val list = foundRepos
                when {
                    list == null -> Text("Looking for git repos…")
                    list.isEmpty() -> Text("No new repos found.")
                    else -> Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                        list.forEach { path ->
                            GlassRow(path.removePrefix("/root/"), copy = false, trailing = { Icon(Icons.Rounded.Add, "Add ${path.substringAfterLast('/')}", Modifier.size(22.dp), tint = p.label) }) {
                                mttyd.send("workspace-add", "path" to path); mttyd.foundRepos.value = list - path
                            }
                        }
                    }
                }
            },
            confirm = { androidx.compose.material3.TextButton({ finding = false }) { Text("Done", color = p.label) } }, dismiss = null,
        )
    }
    if (cloning) RepoSheet(mttyd, projects.map { it.name }.toSet()) { cloning = false }
    goKeyFor?.let { fields ->
        GoKeySheet(onSave = {
            mttyd.send("go-key", "key" to it)
            mttyd.send("new", *fields)
            goKeyFor = null
            onStart()
        }, onDismiss = { goKeyFor = null })
    }
}

/** One pick row in a group: it adds the row padding, so the group draws only the separators. */
@Composable
private fun PickRow(title: String, detail: String?, on: Boolean, brand: String?, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val p = glassPaletteOf()
    GlassRow(
        title, detail, copy = false, onLongClick = onLongClick,
        leading = brand?.let { brandOfHarness(it) }?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, 22.dp) } },
        trailing = { androidx.compose.animation.AnimatedVisibility(on, enter = fadeIn(GlassMotion.fade()), exit = fadeOut(GlassMotion.fade())) { Icon(Icons.Rounded.Check, "Picked", Modifier.size(22.dp), tint = p.label) } },
        onClick = onClick,
    )
}

/** The model row (a tap opens the list), the effort and the default of the agent. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.ModelSection(choice: AgentChoice, harness: String, models: Map<String, Models>, hidden: Map<String, Set<String>>, launch: LaunchPrefs) {
    val p = glassPaletteOf()
    val sources = modelSources(harness)
    // The same id can sit in two sources: both show, each under its own source, so a tap says which harness serves it.
    val picks = sources.flatMap { h -> models[h]?.list.orEmpty().filter { it.usable && it.id !in hidden[h].orEmpty() }.map { h to it } }
    if (harness == "pi" && listOf("pi", "local").none { models[it]?.list.orEmpty().isNotEmpty() }) {
        GlassNote("No model yet. Set a provider key in Settings, Cloud providers, or install a model in Settings, Local AI.")
    }
    val model = choice.model
    var open by remember { mutableStateOf(false) }
    // Back closes the open list first.
    androidx.activity.compose.BackHandler(open) { open = false }
    var query by remember { mutableStateOf("") }
    if (picks.isNotEmpty()) {
        val pickedSource = (picks.firstOrNull { it.second.id == model && it.first == choice.modelSource } ?: picks.firstOrNull { it.second.id == model })?.first
        val picked = picks.firstOrNull { it.second.id == model && it.first == pickedSource }?.second
        GlassGroup(header = "Model") {
            row { GlassRow(picked?.name ?: "Default", copy = false, chevron = true, leading = picked?.let { brandOfModel(it.id + " " + it.name) }?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, 22.dp) } }) { open = !open } }
        }
        AnimatedVisibility(open, enter = fadeIn(GlassMotion.fade()) + expandVertically(GlassMotion.settle()), exit = fadeOut(GlassMotion.fade()) + shrinkVertically(GlassMotion.settle())) {
            Column {
                if (picks.size > 10) {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search models") }, singleLine = true)
                    Spacer(Modifier.height(GlassTokens.gap))
                }
                val found = picks.filter { (_, m) -> query.isBlank() || m.id == model || m.name.contains(query, true) || m.id.contains(query, true) }
                GlassGroup {
                    row { PickRow("Default", "The model the agent picks", model == null, null) { choice.pickModel(null, null); open = false } }
                    val multi = found.map { (h, m) -> sourceLabel(h, m) }.distinct().size > 1
                    found.forEach { (h, m) ->
                        row {
                            PickRow(m.name, if (multi) sourceLabel(h, m) else null, m.id == model && h == pickedSource, null) { choice.pickModel(m.id, h); open = false }
                        }
                    }
                }
            }
        }
    }
    // Each harness has its own levels: Claude effort, pi thinking, OpenCode variants, Codex reasoning.
    // The source of the tap decides when two sources list the same model.
    val owner = (picks.firstOrNull { it.second.id == model && it.first == choice.modelSource } ?: picks.firstOrNull { it.second.id == model })?.first ?: sources.first()
    val levels = newChatEfforts(owner, model, models)
    if (levels.isNotEmpty()) {
        Text(
            glassTitle(if (isPiHarness(owner)) "Thinking" else if (owner == "opencode" || owner == "codex") "Reasoning" else "Effort"),
            Modifier.padding(start = GlassTokens.margin, top = GlassTokens.gap, bottom = 8.dp), style = GlassTokens.footnote, color = p.secondary,
        )
        GlassSegmented(listOf("Default") + levels, choice.effort ?: "Default", copy = false) { choice.effort = it.takeIf { l -> l != "Default" } }
        Spacer(Modifier.height(GlassTokens.margin + GlassTokens.gap))
    }
    model?.let { m ->
        val changes by launch.defaultsChanged.collectAsState()
        val saved = remember(harness, changes) { launch.agentDefault(harness) }
        val isDefault = saved != null && saved.model == m && saved.source == choice.modelSource && saved.effort == choice.effort
        GlassGroup {
            row {
                GlassActionRow(if (isDefault) "Default of ${harnessLabel(harness)}: remove" else "Make this the default of ${harnessLabel(harness)}") {
                    launch.setAgentDefault(harness, if (isDefault) null else AgentDefault(m, choice.modelSource, choice.effort))
                }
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
