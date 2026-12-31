package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import android.content.ClipboardManager
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material3.Icon
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The name of the model [id] in [list] (the model list of the agent), or null. An id with a provider in front ("custom:x",
 * as Hermes reports it) matches the model "x" too.
 */
internal fun modelShownName(id: String?, list: List<Model>?): String? {
    if (id == null || list == null) return null
    return (list.firstOrNull { selected(it, id) } ?: list.firstOrNull { selected(it, id.substringAfter(':')) })?.name
}

/** True when [id] from the status line is the model [m]. Claude Code aliases ("opus") match their full id. */
internal fun selected(m: Model, id: String?) = id != null && (id == m.id || id.startsWith("claude-${m.id}-") || m.id.endsWith("/$id")) // pi lists "provider/model" and reports "model"

/** The models the user hides from the model dialog, by harness. Kept in the app preferences. */
class HiddenModels(private val prefs: SharedPreferences) {
    val map = MutableStateFlow(
        prefs.all.filterKeys { it.startsWith(PREFIX) }
            .mapNotNull { (k, v) -> (v as? Set<*>)?.let { k.removePrefix(PREFIX) to it.filterIsInstance<String>().toSet() } }
            .toMap(),
    )

    fun toggle(harness: String, id: String) {
        val set = map.value[harness].orEmpty().let { if (id in it) it - id else it + id }
        map.value += harness to set
        prefs.edit().putStringSet(PREFIX + harness, set).apply()
    }

    private companion object {
        const val PREFIX = "hidden."
    }
}

/** See [LaunchPrefs.modeOf]. */
internal fun startMode(agent: String, list: List<AgentMode>, picked: String?, claude: String?): String? = when {
    agent == "claude" -> claude
    list.any { it.id == picked } -> picked
    claude == "bypassPermissions" -> list.firstOrNull { it.kind == "full" }?.id
    else -> null
}

/** What an agent ran with last: the model, the source (the harness that serves it) and the effort. Null: the agent picks. */
data class LastPick(val model: String?, val source: String?, val effort: String?)

/** A new install asks when it is risky. An install from before this rule keeps what it had: no question. Runs at each start, writes once. */
internal fun seedMode(prefs: SharedPreferences, newInstall: Boolean) {
    if (!prefs.contains(LaunchPrefs.MODE)) prefs.edit().putString(LaunchPrefs.MODE, if (newInstall) "auto" else "bypassPermissions").apply()
}

/** How new Claude Code windows start: the permission mode, and if bypass permissions is in the Shift+Tab cycle. */
class LaunchPrefs(private val prefs: SharedPreferences) {
    init {
        // Before 4.0.0 there was one last pick for all agents: it goes to the agent that it was for.
        if (prefs.contains("last.model") || prefs.contains("last.effort")) {
            val h = lastHarness ?: "claude"
            if (lastPick(h) == LastPick(null, null, null)) savePick(h, LastPick(prefs.getString("last.model", null), prefs.getString("last.source", null), prefs.getString("last.effort", null)))
            prefs.edit().remove("last.model").remove("last.source").remove("last.effort").apply()
        }
    }

    /** The keys row of the terminal tab. */
    val keys = KeysPrefs(prefs)

    /** The permission mode of new chats of Claude Code ([seedMode] sets it once). Null: its own. The other agents: [modeOf]. */
    val mode = sharedMode ?: MutableStateFlow(prefs.getString(MODE, "bypassPermissions")).also { sharedMode = it }
    /** Bypass stays in the Shift+Tab cycle, so a window can go back to it after another mode. */
    val bypass = sharedBypass ?: MutableStateFlow(prefs.getBoolean(BYPASS, true)).also { sharedBypass = it }
    /** The program of the shell harness. Null: mttyd uses its own default. */
    val shell = MutableStateFlow(prefs.getString(SHELL, null))

    /** The capabilities of an agent from mttyd (agents.js). The screens that own a link set it. Null result: an old mttyd. */
    var agentCaps: (String) -> Caps? = { null }

    /** A resumed or new chat of this harness starts chat only when the agent has a chat. */
    fun headlessFor(harness: String) = startsChatOnly(harness, agentCaps(harness))

    /** An alert opens as a floating bubble. Off by default. */
    val bubbles = MutableStateFlow(prefs.getBoolean(Notify.BUBBLES, Notify.BUBBLES_DEFAULT))

    fun setBubbles(on: Boolean) {
        bubbles.value = on
        prefs.edit().putBoolean(Notify.BUBBLES, on).apply()
    }

    /** The choices of the last session started: the New session screen opens with them. Null: no choice yet. */
    val lastProject: String? get() = prefs.getString(LAST_PROJECT, null)
    val lastHarness: String? get() = prefs.getString(LAST_HARNESS, null)
    /** The Claude Code account of the last session: its harness ("claude", "claude_<id>"). The New session screen opens with it. */
    val lastAccount: String? get() = prefs.getString(LAST_ACCOUNT, null)

    fun saveAccount(harness: String) { prefs.edit().putString(LAST_ACCOUNT, harness).apply() }

    /** The session in front when the app closed: the app opens it again. */
    val lastSession: String? get() = prefs.getString(LAST_SESSION, null)

    fun saveSession(name: String) { prefs.edit().putString(LAST_SESSION, name).apply() }

    fun saveLast(project: String?, harness: String, pick: LastPick) {
        prefs.edit().putString(LAST_PROJECT, project).putString(LAST_HARNESS, harness).apply()
        savePick(harness, pick)
    }

    /** What [harness] ran with last: its next new chat starts with it. The keys say "default" from the time when a button set them. */
    fun lastPick(harness: String): LastPick {
        fun at(k: String) = prefs.getString("default.$harness.$k", null)
        return LastPick(at("model"), at("source"), at("effort"))
    }

    private fun savePick(harness: String, d: LastPick) {
        prefs.edit().putString("default.$harness.model", d.model).putString("default.$harness.source", d.source).putString("default.$harness.effort", d.effort).apply()
    }

    /** A change of the model or the effort in an open chat of [window] counts as used too. [window]: the harness that serves it, or an account of Claude Code. */
    fun usedInChat(window: String, model: String? = null, effort: String? = null) {
        val source = if (window.startsWith("claude_")) "claude" else window
        val agent = if (source in modelSources("claude")) "claude" else source
        val last = lastPick(agent)
        savePick(agent, LastPick(model ?: last.model, if (model != null) source else last.source, if (effort != null) effort.takeIf { it != "default" } else last.effort))
    }

    fun setShell(s: String) {
        shell.value = s
        prefs.edit().putString(SHELL, s).apply()
    }

    /** The modes picked for the other agents, by agent. */
    private val modes = sharedModes ?: MutableStateFlow(emptyMap<String, String>()).also { sharedModes = it }

    /** The mode that a new chat of [agent] starts in, one of [list]: the last pick, else for Claude Code its setting. Another agent with no pick runs in its full access when that is how Claude Code runs, else null: as it starts by itself. */
    @Composable
    fun modeOf(agent: String, list: List<AgentMode>): String? {
        val picked = modes.collectAsState().value[agent]
        val claude = mode.collectAsState().value
        return startMode(agent, list, picked ?: prefs.getString("$MODE.$agent", null), claude)
    }

    /**
     * The fields of a `new` message that starts [to] from another place than New Chat (a move to another agent, a fresh chat for an
     * old one): the model, the effort and the permission mode that this agent had last, as New Chat has them.
     */
    fun startAs(mttyd: Mttyd, to: String): Array<Pair<String, Any?>> {
        val agent = if (to.startsWith("claude_")) "claude" else to
        val last = lastPick(agent)
        val models = mttyd.models.value
        val account = if (to != "claude") to else lastAccount?.takeIf { a -> mttyd.accountSetup.claudeAccounts.value.any { it.harness == a } } ?: to
        val real = AgentChoice(agent, account, last.model, last.source, last.effort).real(models)
        // With no model list yet the last level holds: it was picked for this model.
        val levels = effortsFor(real, last.model, models)
        val list = mttyd.agentSetup.agents.value.firstOrNull { it.id == agent }?.modes.orEmpty()
        val start = startMode(agent, list, modes.value[agent] ?: prefs.getString("$MODE.$agent", null), mode.value)
        return arrayOf(
            "harness" to real, "model" to last.model, "effort" to last.effort?.takeIf { levels.isEmpty() || it in levels }, *fields(start),
            *(if (headlessFor(real)) arrayOf<Pair<String, Any?>>("headless" to true) else emptyArray()),
        )
    }

    fun setMode(agent: String, m: String) {
        if (agent == "claude") { mode.value = m; prefs.edit().putString(MODE, m).apply(); return }
        modes.value += agent to m
        prefs.edit().putString("$MODE.$agent", m).apply()
    }

    fun setBypass(on: Boolean) {
        bypass.value = on
        prefs.edit().putBoolean(BYPASS, on).apply()
    }

    /** The fields for the mttyd `new` and `window` messages. */
    fun fields(mode: String?): Array<Pair<String, Any?>> = arrayOf("mode" to mode, "bypass" to bypass.value, "shell" to shell.value)

    companion object {
        /** One for the app: the guide, a bubble and the home each have their own [LaunchPrefs]. */
        private var sharedMode: MutableStateFlow<String?>? = null
        private var sharedModes: MutableStateFlow<Map<String, String>>? = null
        private var sharedBypass: MutableStateFlow<Boolean>? = null
        const val MODE = "launch.mode"
        private const val BYPASS = "launch.bypass"
        private const val SHELL = "launch.shell"
        /** The microphone button of the message box (Settings, Voice; on by default). The Glass chat reads it from the prefs. */
        const val VOICE = "voice"
        const val VOICE_MODE = "voice_mode"
        private const val LAST_PROJECT = "last.project"
        private const val LAST_HARNESS = "last.harness"
        private const val LAST_ACCOUNT = "last.account"
        private const val LAST_SESSION = "last.session"

    }
}


/**
 * True: a new or resumed chat of [harness] starts chat only. With [caps] from mttyd: an agent with a chat does. A terminal is a
 * plain terminal of its own. Without caps (an old mttyd, or a Claude Code account): the list of names.
 */
internal fun startsChatOnly(harness: String, caps: Caps?): Boolean {
    if (caps != null) return caps.has("chat")
    return harness.startsWith("claude") || harness in setOf("codex", "opencode", "antigravity", "hermes", "cursor", "grok", "deepseek", "pi", "pimono")
}

/** The agents that a chat can start with: only installed ones; before mttyd answers, all. It asks mttyd for them, their accounts and models. */
@Composable
internal fun agentChips(mttyd: Mttyd): List<String> {
    val agents by mttyd.agentSetup.agents.collectAsState()
    val harnesses by mttyd.harness.collectAsState()
    LaunchedEffect(Unit) { mttyd.agentSetup.refreshAgents(); mttyd.accountSetup.refreshClaude() }
    LaunchedEffect(harnesses) { harnesses.forEach { mttyd.send("models", "harness" to it) } }
    // The shell is no agent.
    return listOf("claude", "opencode", "pi", "pimono", "codex", "hermes", "antigravity", "cursor", "grok", "deepseek").filter { c ->
        (agents.isEmpty() || agents.firstOrNull { it.id == c }?.installed == true) && c in harnesses
    }
}

/** The dialog body for the agent, the Claude Code account, the model and the effort. */
@Composable
internal fun androidx.compose.foundation.layout.ColumnScope.AgentPicker(mttyd: Mttyd, choice: AgentChoice, chips: List<String>, launch: LaunchPrefs) {
    val p = uiPaletteOf()
    val context = androidx.compose.ui.platform.LocalContext.current
    val hidden by remember { HiddenModels(context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)) }.map.collectAsState()
    val agents by mttyd.agentSetup.agents.collectAsState()
    val models by mttyd.models.collectAsState()
    val claudeAccounts by mttyd.accountSetup.claudeAccounts.collectAsState()
    val harness = choice.harness
    // No agent installed (mttyd has answered).
    if (agents.isNotEmpty() && chips.isEmpty()) UiNote("No agent installed. Add one in Settings.")
    else AgentStrip(chips.map { AgentChipItem(it, harnessLabel(it)) }, harness, Modifier.padding(bottom = UiTokens.gap)) { choice.pickAgent(it, launch.lastPick(it)) }
    if (harness == "claude" && claudeAccounts.size > 1) {
        UiGroup(header = "Account") {
            claudeAccounts.forEach { a ->
                row { PickRow(a.name, if (a.signedIn) null else "Signs in at the first chat", a.harness == choice.account, null) { choice.account = a.harness } }
            }
        }
    }
    AgentAccountPick(mttyd, harness)
    ModelSection(choice, harness, models, hidden, launch)
}

/** The projects with the ones of the newest chat first, and the time of the last chat in each folder. It asks mttyd for both. */
@Composable
internal fun folderChoices(mttyd: Mttyd): Pair<List<Project>, Map<String, Long>> {
    val history by mttyd.history.collectAsState()
    val folders by mttyd.projects.collectAsState()
    LaunchedEffect(Unit) { mttyd.send("projects"); if (mttyd.history.value == null) mttyd.send("history") }
    // The last chat in each folder: the projects you worked in last come first, and each row says when (the user asked).
    val lastChat = remember(history) { history.orEmpty().groupBy { it.cwd }.mapValues { g -> g.value.maxOf { it.modified } } }
    return remember(folders, lastChat) { sortByLastChat(folders, lastChat) } to lastChat
}

/** The name of a folder that a chat can start in. */
internal fun folderTitle(cwd: String?): String = when (cwd) {
    "/" -> "Ubuntu"
    "/sdcard" -> "Phone Storage"
    "/root" -> "Home Folder"
    else -> folderName(cwd) ?: "Folder"
}

internal fun folderMark(cwd: String?) = when (cwd) {
    "/" -> UiIcons.Terminal
    "/sdcard" -> Icons.Rounded.PhoneAndroid
    else -> UiIcons.Folder
}

/**
 * The folder list of a dialog. One row for each project: the branch and the other repos of a group are pills in the row, not rows of
 * their own (the user asked). The newest projects show; the rest are one tap away. [picked]: the folder in use; [other]: it is
 * none of the list. [branch]: the pill of the picked row. [onHold]: a hold on a project.
 */
@Composable
internal fun FolderList(
    projects: List<Project>, lastChat: Map<String, Long>, picked: String?, other: Boolean, all: androidx.compose.runtime.MutableState<Boolean>,
    onPick: (String) -> Unit, onOther: () -> Unit, onRepos: (Project) -> Unit,
    footer: String? = null, branch: String? = null, onBranch: () -> Unit = {}, onHold: ((Project) -> Unit)? = null,
    showPlaces: Boolean = true,
) {
    val view = androidx.compose.ui.platform.LocalView.current
    val pickedProject = projects.firstOrNull { pr -> !other && (pr.path == picked || pr.repos.any { it.path == picked }) }
    val shortList = !all.value && projects.size > FOLDERS_SHORT + 1
    val listed = if (shortList) (projects.take(FOLDERS_SHORT) + listOfNotNull(pickedProject)).distinct() else projects
    UiGroup(footer = footer) {
        listed.forEach { pr ->
            row {
                val repo = pr.repos.firstOrNull { !other && it.path == picked }
                val shown = repo ?: pr
                val on = pr == pickedProject
                // The branch pill: only on the picked row.
                val branchPill = branch.takeIf { on }
                val detail = listOfNotNull(
                    repo?.let { "in ${pr.name}" },
                    if (branchPill != null) null else shown.branch,
                    shown.changed.takeIf { it > 0 }?.let { "$it changed" },
                    lastChatOf(pr, lastChat)?.let { ago(it) },
                ).joinToString(" · ")
                FolderRow(
                    shown.name, detail, on, branchPill, pr.repos.size,
                    onBranch = onBranch,
                    onRepos = if (pr.repos.isEmpty()) null else ({ onRepos(pr) }),
                    onLongClick = onHold?.let { hold -> { Haptic.confirm(view); hold(pr) } }, icon = pr.icon,
                ) { onPick(if (on) shown.path else pr.path) }
            }
        }
        if (projects.size > FOLDERS_SHORT + 1) row {
            UiActionRow(if (all.value) "Show Less" else "Show All ${projects.size} Folders", icon = if (all.value) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore) { all.value = !all.value }
        }
        if (showPlaces) {
            row { PickRow("Phone Storage", null, !other && picked == "/sdcard", null, icon = Icons.Rounded.PhoneAndroid) { onPick("/sdcard") } }
            row { PickRow("Ubuntu", null, !other && picked == "/", null, icon = UiIcons.Terminal) { onPick("/") } }
            row { PickRow("Other Folder", null, other, null, icon = UiIcons.Folder, onClick = onOther) }
        }
    }
}

/** The repos of the group [pr]. */
@Composable
internal fun ReposAlert(pr: Project, picked: String?, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val p = uiPaletteOf()
    UiAlert(
        onDismiss = onDismiss, title = { Text("Repos in ${pr.name}") },
        text = {
            UiGroup {
                (listOf(pr) + pr.repos).forEach { r ->
                    row { UiRow(r.name, r.branch, copy = false, leading = (r.icon ?: pr.icon)?.let { i -> { ProjectIcon(i, UiTokens.rowIcon) } }, trailing = { if (r.path == picked) Icon(Icons.Rounded.Check, "Picked", Modifier.size(UiTokens.rowChevron), tint = p.accent) }) {
                        onPick(r.path)
                    } }
                }
            }
        },
        confirm = { UiAlertButton("Cancel") { onDismiss() } }, dismiss = null, wide = true,
    )
}

/** The file of the phone that holds the Linux folder [path]: /sdcard is the storage of the phone, the rest is in the rootfs. */
internal fun hostFile(rootfs: java.io.File, sdcard: java.io.File, path: String): java.io.File? =
    if (path == "/sdcard" || path.startsWith("/sdcard/")) resolveInRoot(sdcard, path.removePrefix("/sdcard")) else resolveInRoot(rootfs, path)

/** Walks the folders from [start] and picks one, so no path is typed. It reads the files itself: they are the app's own. */
@Composable
internal fun FolderBrowser(start: String, onPick: (String) -> Unit, onSave: ((String) -> Unit)? = null) {
    val p = uiPaletteOf()
    val userland = (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).userland
    val distro by userland.installed.collectAsState()
    var at by remember { mutableStateOf(start) }
    // The folder that [dirs] belongs to comes with it: rows of the folder before must not show under the new one.
    val read by androidx.compose.runtime.produceState<Pair<String, List<String>?>?>(null, at, distro) {
        val dir = at
        value = dir to kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val rootfs = distro?.let(userland::root) ?: return@withContext null
            val sdcard = android.os.Environment.getExternalStorageDirectory()
            hostFile(rootfs, sdcard, dir)?.list()?.filter { hostFile(rootfs, sdcard, "${dir.trimEnd('/')}/$it")?.isDirectory == true }
                ?.sortedWith(compareBy<String> { it.startsWith(".") }.thenBy { it.lowercase() })
        }
    }
    Text(shortPath(at), Modifier.padding(start = UiTokens.margin, top = UiTokens.gap, bottom = 8.dp), style = UiTokens.footnote, color = p.secondary)
    UiButton("Use This Folder", Modifier.fillMaxWidth().padding(bottom = UiTokens.gap), prominent = true) { onPick(at) }
    onSave?.let { save -> UiButton("Save to List", Modifier.fillMaxWidth().padding(bottom = UiTokens.gap), icon = Icons.Rounded.BookmarkAdd) { save(at) } }
    val now = read?.takeIf { it.first == at } ?: return
    UiGroup {
        if (at != "/") row { UiRow("Up", icon = Icons.AutoMirrored.Rounded.ArrowBack, copy = false) { at = at.substringBeforeLast('/').ifEmpty { "/" } } }
        now.second?.forEach { name -> row { UiRow(name, icon = UiIcons.Folder, copy = false) { at = "${at.trimEnd('/')}/$name" } } }
    }
    if (now.second == null) UiNote("Cannot open this folder.", error = true)
}

/**
 * One project in the Folder group: its name and a detail line (the branch, the changed files), and at the end the pills: the other
 * repos of a group ([repos], a tap opens their list) and the branch of the picked row ([branch], a tap opens the branches).
 */
@Composable
private fun FolderRow(
    title: String, detail: String, on: Boolean, branch: String?, repos: Int,
    onBranch: () -> Unit, onRepos: (() -> Unit)?, onLongClick: (() -> Unit)?, icon: String? = null, onClick: () -> Unit,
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
internal fun PickRow(
    title: String, detail: String?, on: Boolean, brand: String?,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onLongClick: (() -> Unit)? = null, hue: Hue? = null, onClick: () -> Unit,
) {
    val p = uiPaletteOf()
    UiRow(
        title, detail, icon = icon, iconTint = hue?.ink(), copy = false, onLongClick = onLongClick,
        leading = brand?.let { brandOfHarness(it) ?: it }?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, 22.dp) } },
        trailing = { androidx.compose.animation.AnimatedVisibility(on, enter = fadeIn(UiMotion.fade()), exit = fadeOut(UiMotion.fade())) { Icon(Icons.Rounded.Check, "Picked", Modifier.size(UiTokens.rowChevron), tint = p.accent) } },
        onClick = onClick,
    )
}

/** An effort level as a choice words it. The value that goes to the agent stays as the agent names it. */
internal fun effortChoice(level: String): String = effortText(level) ?: "Default"

/** The model list and the effort of the agent. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.ModelSection(choice: AgentChoice, harness: String, models: Map<String, Models>, hidden: Map<String, Set<String>>, launch: LaunchPrefs) {
    val p = uiPaletteOf()
    val sources = modelSources(harness)
    // The same id can sit in two sources: both show, each under its own source, so a tap says which harness serves it.
    val picks = sources.flatMap { h -> models[h]?.list.orEmpty().filter { it.usable && it.id !in hidden[h].orEmpty() }.map { h to it } }
    if (harness == "pi" && models["pi"]?.list.orEmpty().isEmpty()) {
        UiNote("No model yet. Add a provider key in Settings.")
    }
    val model = choice.model
    var query by remember { mutableStateOf("") }
    var allModels by remember(harness) { mutableStateOf(false) }
    if (picks.isNotEmpty()) {
        val pickedSource = (picks.firstOrNull { it.second.id == model && it.first == choice.modelSource } ?: picks.firstOrNull { it.second.id == model })?.first
        // Folded, as in an open chat: the dialog stays short with any number of models.
        var open by remember(harness) { mutableStateOf(false) }
        fun pick(id: String?, source: String?) { choice.pickModel(id, source); open = false; query = "" }
        val current = picks.firstOrNull { it.second.id == model && it.first == pickedSource }?.second?.let { modelName(it.name) } ?: model?.let(::modelName) ?: "Default"
        UiGroup {
            row {
                UiExpandRow("Model", current, open, { open = !open }, Icons.Rounded.AutoAwesome) {
                    if (picks.size > 10) UiSearchField(query, { query = it }, Modifier.padding(horizontal = UiTokens.margin, vertical = Space.xs), placeholder = "Search models")
                    val found = picks.filter { (_, m) -> query.isBlank() || m.id == model || m.name.contains(query, true) || m.id.contains(query, true) }
                    PickRow("Default", "The model the agent picks", model == null, null) { pick(null, null) }
                    val multi = found.map { (h, m) -> sourceLabel(h, m) }.distinct().size > 1
                    // Hundreds of models (OpenRouter) open slowly: the first ones, the picked one, then all on a tap or a search.
                    val short = if (allModels || query.isNotBlank() || found.size <= MODELS_SHORT + 1) found else found.filterIndexed { i, (_, m) -> i < MODELS_SHORT || m.id == model }
                    short.forEach { (h, m) -> PickRow(modelName(m.name), if (multi) sourceLabel(h, m) else null, m.id == model && h == pickedSource, null) { pick(m.id, h) } }
                    if (short.size < found.size) UiActionRow("Show All ${found.size} Models", icon = Icons.Rounded.ExpandMore) { allModels = true }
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
            uiTitle(if (isPiHarness(owner)) "Thinking" else if (owner == "opencode" || owner == "codex") "Reasoning" else "Effort"),
            Modifier.padding(start = UiTokens.margin, top = UiTokens.gap, bottom = 8.dp), style = UiTokens.footnote, color = p.secondary,
        )
        // "Default" only when nobody can tell which level that is.
        val real = if (owner == "claude") choice.account else owner
        val own = startEffort(real, model, null, models)
        val shown = if (own == null) listOf("default") + levels else levels
        val words = shown.map(::effortChoice)
        UiSegmented(words, effortChoice(startEffort(real, model, choice.effort, models) ?: "default"), copy = false) { word ->
            choice.effort = shown.getOrNull(words.indexOf(word))?.takeIf { it != "default" && it != own }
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

    /** A tap on an agent chip: the model and the effort of the agent before do not carry over, its [default] comes. */
    /** Another agent brings what it ran with last. */
    fun pickAgent(h: String, last: LastPick) {
        harness = h
        model = last.model
        modelSource = last.source
        effort = last.effort
    }

    /** The harness that mttyd starts. Claude models run on the account that the pick names; Go and OpenRouter have their own login. */
    fun real(models: Map<String, Models>): String = (modelSource ?: realHarness(harness, model, models)).let { if (it == "claude") account else it }

    fun pickModel(id: String?, source: String?) {
        model = id
        modelSource = source
    }
}

/** Ours: the project icon at the start of a folder row. */
private val FOLDER_ICON = 28.dp

/** Ours: the projects the Folder group lists before "Show All". */
private const val FOLDERS_SHORT = 5
