package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import android.content.Context
import android.content.Intent
import java.io.File
import java.util.Locale
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Mic
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import androidx.compose.material.icons.rounded.Save
import androidx.compose.runtime.rememberCoroutineScope
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.AccountTree
import android.os.Build
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Adb
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** The screens of the app. Main is the terminal screen; Glass is the home (the tab shell). */
/**
 * The screens of the app. [depth] gives the direction of a push: a deeper screen slides in from the right, a shallower one comes
 * back from the left. The terminal of a session (Main) opens from Chats or the drawer, so it is deeper than the Glass home.
 * Was: Main was 0 (the terminal was the home), and a terminal opened from Chats slid in from the left, as a Back.
 */
enum class Screen(val depth: Int) { Glass(1), Main(2), Viewer(3), About(4), Keys(4), Services(4) }

/** A screen: black, inside the safe area, with the bar on top and the content below. */
@Composable
internal fun ScreenFrame(title: String, onBack: () -> Unit, action: (@Composable () -> Unit)? = null, icon: ImageVector? = null, menu: (() -> Unit)? = null, copy: Boolean = true, fade: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    // Glass: a large title under a bar with a back arrow ([onBack]), or the menu button on a top page of the home.
    UiFrame(title, copy = copy, actions = action?.let { a -> { a() } }, menu = menu, onBack = onBack, fade = fade) { content() }
}

@Composable
internal fun SectionTitle(text: String) {
    // A group header of Apple, small and grey, over its group.
    Text(uiTitle(text), Modifier.padding(start = UiTokens.margin, top = Space.xl, bottom = Space.sm), style = UiTokens.footnote, color = uiPaletteOf().secondary)
}

/** Alerts and chat bubbles. Android must allow bubbles for the app too: the page says so and opens the system page. */
@Composable
private fun NotificationSettings(launch: LaunchPrefs, mttyd: Mttyd) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val nm = remember { context.getSystemService(android.app.NotificationManager::class.java) }
    val bubblesOn by launch.bubbles.collectAsState()
    // Phone access writes the same pref on its own.
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { launch.bubbles.value = ctx.getSharedPreferences("mtty", Context.MODE_PRIVATE).getBoolean(Notify.BUBBLES, Notify.BUBBLES_DEFAULT) }
    var allowed by remember { mutableStateOf(android.os.Build.VERSION.SDK_INT < 29 || nm.areBubblesAllowed()) }
    // The answer comes from a system screen: read it again when the app comes back.
    ResumeCheck { allowed = android.os.Build.VERSION.SDK_INT < 29 || nm.areBubblesAllowed() }
    fun openSystem(bubbles: Boolean) {
        val action = if (bubbles && android.os.Build.VERSION.SDK_INT >= 29) android.provider.Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS
        else android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
        context.startActivity(
            android.content.Intent(action).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
    var notify by remember { mutableStateOf(nm.areNotificationsEnabled()) }
    ResumeCheck { notify = nm.areNotificationsEnabled() }
    val I = androidx.compose.material.icons.Icons.Rounded
    UiGroup(header = "Alerts", footer = "An alert shows when an agent finishes or asks you something, also with the screen off.") {
        row {
            UiRow("Notifications", icon = I.Notifications, value = if (notify) "Allowed" else "Blocked", destructive = !notify,
                detail = if (notify) null else "Allow them, or you miss the end of a long job.", chevron = true, detailLines = 1) { openSystem(false) }
        }
    }
    UiGroup(header = "Bubbles", footer = if (bubblesOn && !allowed) "Android blocks bubbles for mtty. Allow them, or turn chat bubbles off." else "Tap an alert to open the chat as a floating window over other apps.") {
        row { UiToggleRow("Chat bubbles", "An alert can open as a floating chat.", bubblesOn, icon = UiIcons.Chat) { launch.setBubbles(it); if (it && !allowed) openSystem(true) } }
        if (bubblesOn && !allowed) row { UiActionRow("Allow Bubbles in Android", icon = androidx.compose.material.icons.Icons.AutoMirrored.Rounded.OpenInNew) { openSystem(true) } }
    }
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    var timeoutMins by remember { mutableStateOf(prefs.getInt("subagent_perm_timeout_mins", 0)) }
    val timeoutOptions = listOf(0 to "Off", 2 to "2 min", 5 to "5 min", 10 to "10 min")
    val selectedTimeout = timeoutOptions.firstOrNull { it.first == timeoutMins }?.second ?: "Off"
    UiGroup(header = "Subagents") {
        row {
            UiChoiceRow(
                "Auto-deny waiting subagents",
                UiIcons.Clock,
                timeoutOptions.map { it.second },
                selectedTimeout,
                detail = "Denies a subagent waiting for your answer after this time.",
            ) { label ->
                val mins = timeoutOptions.firstOrNull { it.second == label }?.first ?: 0
                timeoutMins = mins
                prefs.edit().putInt("subagent_perm_timeout_mins", mins).apply()
                mttyd.setSubagentTimeout(mins)
            }
        }
    }
}

private val STEP_LIMITS = listOf(0 to "Off", 50 to "50", 100 to "100", 200 to "200")

/** The rules that mttyd keeps for every chat: the protected folders, the file checkpoints and the step limit. */
@Composable
private fun ChatSafetyRows(mttyd: Mttyd) {
    val prefs by mttyd.rewind.prefs.collectAsState()
    LaunchedEffect(Unit) { mttyd.rewind.askPrefs() }
    val now = prefs ?: return
    UiGroup(header = "While an agent works", footer = "Checkpoints work in git folders and stay for 14 days. Folder protection starts on the next chat. It stops accidents, not an agent that means harm.") {
        row { UiToggleRow("Protect other folders", "An agent changes only its own folder, not your other folders or phone storage. It can still read them.", now.guard, icon = UiIcons.Lock) { mttyd.rewind.setGuard(it) } }
        row { UiToggleRow("File checkpoints", "Keeps the files as they were before each message, so you can set them back.", now.checkpoints, icon = UiIcons.Rewind) { mttyd.rewind.setCheckpoints(it) } }
        row {
            UiChoiceRow("Pause after many steps", UiIcons.Clock, STEP_LIMITS.map { it.second }, STEP_LIMITS.firstOrNull { it.first == now.stepLimit }?.second,
                detail = "One turn stops after this many steps and waits for you.") { label -> mttyd.rewind.setStepLimit(STEP_LIMITS.first { it.second == label }.first) }
        }
    }
}

/** The pages of Settings. The first screen lists them; a row opens one. */
private enum class SettingsPage(val title: String, val icon: ImageVector) {
    Appearance("Look", UiIcons.Look), Voice("Voice", Icons.Rounded.GraphicEq), Agents("Agents and accounts", UiIcons.Helper),
    Claude("Claude Code accounts", Icons.Rounded.Key), OpenCode("OpenCode accounts", Icons.Rounded.Key), Windows("Terminal", UiIcons.Terminal),
    Notifications("Alerts and bubbles", Icons.Rounded.Notifications), Models("Models", Icons.Rounded.AutoAwesome),
    Backup("Backup and restore", Icons.Rounded.Save), OldBackup("Old backup", Icons.Rounded.Save),
    Tunnel("Tunnel", UiIcons.Tunnel), Browser("mtty on your PC", UiIcons.Desktop), Desktop("Desktop", UiIcons.Desktop), Tools("Developer tools", UiIcons.Tools),
    Linux("Linux System", UiIcons.Layers), Permissions("Phone access", UiIcons.Lock), Guide("Setup guide", Icons.Rounded.Checklist),
    ChildLimit("Child process limit", Icons.Rounded.AccountTree), Schedules("Scheduled chats", UiIcons.Clock),
    Adb("Always-on ADB", Icons.Rounded.Adb), Pp("agentADB", Icons.Rounded.TouchApp), AllAccounts("Accounts", Icons.Rounded.Key), Agent("Agent", UiIcons.Helper),
    Skills("Skills", Icons.Rounded.AutoAwesome), Skill("Skill", Icons.Rounded.AutoAwesome), ErrorLogs("Errors and logs", UiIcons.Warning), SelfCheck("Check mtty", Icons.Rounded.CheckCircle),
    Mcp("MCP servers", UiIcons.Servers), McpServer("MCP server", UiIcons.Servers), AgentConfig("CLI settings", UiIcons.Settings),
    ChatsHub("Chats and alerts", UiIcons.Chats), FilesHub("Files and backup", UiIcons.Folder), RemoteHub("Servers and remote access", UiIcons.Servers),
    Advanced("Advanced", UiIcons.Tools), Space("Free up space", Icons.Rounded.DeleteSweep),
}

/** One setting that a group page lists and the search finds. [words]: what else a person may type for it. */
private class SettingsEntry(val group: SettingsPage, val title: String, val detail: String, val icon: ImageVector, val words: String, val value: String? = null, val open: () -> Unit)

/** Starts a hung mttyd again. The sessions stay: they live in tmux and the PTY host, not in mttyd. */
@Composable
private fun RestartMttydRow() {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as App
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var state by remember { mutableStateOf<String?>(null) }
    UiRow("Restart the engine", detail = "Helps when chats stop answering. Your chats keep running.", icon = Icons.Rounded.Refresh, value = state, detailLines = 1) {
        if (state == "Restarting…") return@UiRow
        state = "Restarting…"
        scope.launch {
            val token = app.userland.restartMttyd()
            if (token != null) app.mttyd.open(token)
            state = if (token != null) "Done" else "Did not start: see Errors and logs"
        }
    }
}

/** The confirm of "Quit mtty" (Settings, the drawer shortcut): Cancel first, then the destructive Quit. */
@Composable
internal fun QuitDialog(onDismiss: () -> Unit) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as App
    UiAlert(
        onDismiss = onDismiss,
        title = { Text("Quit mtty?") },
        text = { Text("Ends all chats, servers and the Linux system, then quits mtty.") },
        confirm = { UiAlertButton("Quit", destructive = true) { onDismiss(); LinkService.quit(app) } },
        dismiss = { UiAlertButton("Cancel", main = true, onClick = onDismiss) },
    )
}

/**
 * Settings: a list of pages (accounts, terminal and windows, models, cloud providers, guides, about).
 * A tap opens the page; Back goes to the list.
 */
@Composable
fun SettingsScreen(
    mttyd: Mttyd,
    startPage: String?,
    launch: LaunchPrefs,
    shells: List<String>,
    models: Map<String, Models>,
    hidden: Map<String, Set<String>>,
    onToggle: (String, String) -> Unit,
    onAbout: () -> Unit,
    onServices: () -> Unit,
    onKeys: () -> Unit,
    onBack: () -> Unit,
    listScroll: androidx.compose.foundation.ScrollState = rememberScrollState(),
    onMenu: (() -> Unit)? = null,
    onStartUsed: () -> Unit = {},
    /** Back from a page that another tab opened ([startPage]): the caller goes back to that tab. */
    onExternalBack: () -> Unit = {},
) {
    fun pageOf(start: String?) = when (start) { "accounts", "opencode" -> SettingsPage.AllAccounts; "agents" -> SettingsPage.Agents; else -> SettingsPage.entries.firstOrNull { it.name == start } }
    var page by rememberSaveable { mutableStateOf(pageOf(startPage)) }
    // A page opened from another page (an agent's accounts from Agents) goes back to that page.
    // A stack: Agents, an agent, its accounts goes back one page at a time.
    var from by rememberSaveable { mutableStateOf(emptyList<SettingsPage>()) }
    // Glass keeps Settings open as a tab: a later start page (Desktop from the drawer) opens over it.
    // A page that another tab opened: Back goes to that tab, not to the Settings list.
    var external by rememberSaveable { mutableStateOf(false) }
    // The scroll place of each page on the stack: Back shows the page where the user left it. A page that Back leaves forgets it,
    // so the next open starts at its top.
    val pageScrolls = remember { androidx.compose.runtime.mutableStateMapOf<SettingsPage, androidx.compose.foundation.ScrollState>() }
    LaunchedEffect(startPage) { if (startPage != null) { pageOf(startPage)?.let { page = it; from = emptyList(); external = true; pageScrolls.clear() }; onStartUsed() } }
    var forward by remember { mutableStateOf(true) }
    // The agent whose page shows (SettingsPage.Agent).
    var agentId by rememberSaveable { mutableStateOf<String?>(null) }
    var skillPath by rememberSaveable { mutableStateOf<String?>(null) } // the SKILL.md of the Skill page
    var mcpName by rememberSaveable { mutableStateOf("") } // the MCP server of the McpServer page; "" adds one
    // The Models page from an agent page shows only the models of that agent. From Settings it shows all agents.
    var modelsOf by rememberSaveable { mutableStateOf<String?>(null) }
    fun back() {
        FormGuard.ask?.let { it(); return }
        forward = false
        page?.let { pageScrolls.remove(it) }
        if (from.isEmpty() && external) { external = false; page = null; onExternalBack(); return }
        page = from.lastOrNull(); from = from.dropLast(1)
    }
    fun openFrom(parent: SettingsPage, p: SettingsPage) { forward = true; from = from + parent; page = p }
    val pageBack = rememberBackPreview(page != null, page) { back() }
    val reduced = Motion.reduced()
    val claudeAccounts by mttyd.accountSetup.claudeAccounts.collectAsState()
    val agents by mttyd.agentSetup.agents.collectAsState()
    LaunchedEffect(Unit) { mttyd.agentSetup.refreshAgents(); mttyd.accountSetup.refreshClaude() }
    var query by rememberSaveable { mutableStateOf("") }
    // Each setting once: its group page, the line under the group and the search all read this list.
    val app = LocalContext.current.applicationContext as App
    val system = app.userland.installed.collectAsState().value
    val lastBackup = remember(page) { app.getSharedPreferences("mtty", Context.MODE_PRIVATE).getLong("phoneBackup.last", 0L) }
    fun entry(group: SettingsPage, to: SettingsPage, title: String, detail: String, words: String, value: String? = null) =
        SettingsEntry(group, title, detail, to.icon, words, value) { if (page == group) openFrom(group, to) else { forward = true; page = to } }
    val entries = buildList {
        add(entry(SettingsPage.Appearance, SettingsPage.Appearance, "Look", "Theme, colors, text size, detail level", "appearance theme dark oled black light accent corners font blur motion simple detailed bottom bar effort bubbles colours"))
        add(entry(SettingsPage.Voice, SettingsPage.Voice, "Voice", "Talk with your agents", "doosha parakeet speech microphone dictate speak volume pause interrupt sensitivity model"))
        add(entry(SettingsPage.Agents, SettingsPage.Agents, "Agents and accounts", "Install, sign in, models, tools", "claude codex opencode pi hermes antigravity cursor grok deepseek account key login model skills mcp helper"))
        add(entry(SettingsPage.ChatsHub, SettingsPage.Notifications, "Alerts and bubbles", "When mtty calls you, and chats that float", "notification sound bubble"))
        add(entry(SettingsPage.ChatsHub, SettingsPage.Schedules, "Scheduled chats", "Chats that start by themselves", "cron daily timer repeat"))
        add(entry(SettingsPage.FilesHub, SettingsPage.Backup, "Backup and restore", "Your chats, settings and files in one locked file", "export import cloud nightly", if (lastBackup > 0) backupTime(lastBackup) else "Never"))
        add(entry(SettingsPage.FilesHub, SettingsPage.Space, "Free up space", "What is safe to clean", "storage cache clean delete disk memory"))
        add(entry(SettingsPage.Permissions, SettingsPage.Permissions, "Phone access", "Permissions, battery, setup guide", "permission battery background storage guide first start"))
        add(SettingsEntry(SettingsPage.RemoteHub, "Servers", "Websites and programs that keep running", UiIcons.Servers, "service web port log autostart", open = onServices))
        add(entry(SettingsPage.RemoteHub, SettingsPage.Browser, "mtty on your PC", "Your chats and the terminal in its browser", "web page computer laptop windows mac linux pair code remote"))
        add(entry(SettingsPage.RemoteHub, SettingsPage.Tunnel, "Remote access", "Reach this phone from your other devices", "tunnel tailscale wireguard vpn ssh cloudflare"))
        add(entry(SettingsPage.Advanced, SettingsPage.Windows, "Terminal", "Shell, keys and font", "fish bash keyboard"))
        add(entry(SettingsPage.Advanced, SettingsPage.Desktop, "Desktop", "A Linux desktop on this phone", "kde plasma window"))
        add(entry(SettingsPage.Advanced, SettingsPage.Linux, "Linux System", "The system behind the agents", "ubuntu debian fedora arch distro", system?.label?.substringBefore(' ')))
        add(entry(SettingsPage.Advanced, SettingsPage.Tools, "Developer tools", "Build and test Android apps", "sdk module"))
        add(entry(SettingsPage.Advanced, SettingsPage.Pp, "agentADB", "Agents test Android apps on a hidden screen", "pp adb tap virtual display app test limits allow"))
        add(entry(SettingsPage.Advanced, SettingsPage.Adb, "Always-on ADB", "Agents can install and test apps here", "debug wireless agentadb pp"))
        add(entry(SettingsPage.Advanced, SettingsPage.SelfCheck, "Check mtty", "One tap finds what is wrong", "doctor health test repair broken slow problem"))
        add(entry(SettingsPage.Advanced, SettingsPage.ErrorLogs, "Errors and logs", "Something wrong? Look here, or send a report", "crash bug report problem"))
    }
    // Settings that sit on the Chats and alerts page itself ([ChatSafetyRows], [AgentExtraRows]): the search finds them.
    val safety = listOf("Protect other folders" to "guard safety delete protect sandbox project", "File checkpoints" to "undo rewind restore files git", "Pause after many steps" to "limit stop turn tool calls",
        "Quick reactions" to "emoji react short", "Linux sound" to "audio play music", "Agents offer project icons" to "logo picture").map { (title, words) ->
        SettingsEntry(SettingsPage.ChatsHub, title, "In Chats and alerts", SettingsPage.ChatsHub.icon, words) { forward = true; page = SettingsPage.ChatsHub }
    }
    val entryRows: @Composable (SettingsPage) -> Unit = { g ->
        UiGroup { entries.filter { it.group == g }.forEach { e -> row { UiRow(e.title, e.detail, icon = e.icon, value = e.value, chevron = true, detailLines = 1, onClick = e.open) } } }
    }
    val advancedRows: @Composable () -> Unit = {
        entryRows(SettingsPage.Advanced)
        var askQuit by remember { mutableStateOf(false) }
        if (askQuit) QuitDialog { askQuit = false }
        UiGroup {
            row { RestartMttydRow() }
            row { UiRow("Quit mtty", "Stops every chat and server, then closes the app", icon = UiIcons.Quit, destructive = true, detailLines = 2) { askQuit = true } }
        }
    }
    // The list keeps its place while a page shows, also across About and the other screens ([listScroll] lives in Main).
    // Each page starts at its top. A page slides in from the right; Back slides it out.
    androidx.compose.animation.AnimatedContent(
        page,
        transitionSpec = {
            val fwd = targetState != null && (initialState == null || forward)
            UiMotion.push(fwd, reduced)
        },
        label = "settings-page",
    ) { shown ->
    Box(Modifier.backPreview(pageBack, shown)) {
    val skillName = mttyd.skills.collectAsState().value?.list?.firstOrNull { it.path == skillPath }?.name
    if (shown == SettingsPage.ErrorLogs) LogsScreen(onBack = { back() })
    else if (shown == SettingsPage.Guide) FirstStartGuide(mttyd) { back() }
    else ScreenFrame(when (shown) {
        SettingsPage.Agent -> agents.firstOrNull { it.id == agentId }?.name ?: "Agent"
        SettingsPage.Skills -> "${agents.firstOrNull { it.id == agentId }?.name ?: "Agent"} Skills"
        SettingsPage.Skill -> skillName ?: "Skill"
        SettingsPage.Mcp -> "${agents.firstOrNull { it.id == agentId }?.name ?: "Agent"} MCP"
        SettingsPage.McpServer -> mcpName.ifEmpty { "Add Server" }
        SettingsPage.AgentConfig -> "${agents.firstOrNull { it.id == agentId }?.name ?: "Agent"} Settings"
        else -> shown?.title ?: "Settings"
    }, { if (shown != null) back() else onBack() }, icon = shown?.icon ?: UiIcons.Settings, menu = onMenu.takeIf { shown == null },
        copy = shown != SettingsPage.Skill && shown != SettingsPage.McpServer, fade = shown != SettingsPage.Appearance) { // a skill or server name stays as it is written
        if (shown == SettingsPage.Appearance) LookPage(mttyd, pageScrolls.getOrPut(shown) { androidx.compose.foundation.ScrollState(0) })
        else Column(Modifier.padding(horizontal = UiTokens.margin).scrollFaded(if (shown == null) listScroll else pageScrolls.getOrPut(shown) { androidx.compose.foundation.ScrollState(0) }).padding(bottom = Space.xxl)) {
            when (shown) {
                null -> {
                    UiSearchField(query, { query = it }, Modifier.padding(top = 8.dp, bottom = UiTokens.gap), placeholder = "Search settings")
                    val found = query.trim().takeIf { it.isNotEmpty() }?.let { q -> (entries + safety).filter { e -> listOf(e.title, e.detail, e.words, e.group.title).any { it.contains(q, ignoreCase = true) } } }
                    if (found != null) {
                        if (found.isEmpty()) UiNote("No setting matches.")
                        else UiGroup { found.forEach { e -> row { UiRow(e.title, e.detail, icon = e.icon, value = e.value, chevron = true, detailLines = 1, onClick = e.open) } } }
                    } else {
                        fun group(p: SettingsPage) = entries.filter { it.group == p }.joinToString(", ") { it.title }
                        UiGroup {
                            row { UiRow("Look", "Theme, colors, text size, detail level", icon = UiIcons.Look, value = AppTheme.mode.label, chevron = true, detailLines = 1) { page = SettingsPage.Appearance } }
                            row { UiRow("Voice", "Talk with your agents", icon = Icons.Rounded.GraphicEq, chevron = true, detailLines = 1) { page = SettingsPage.Voice } }
                            row { UiRow("Agents and accounts", "Install, sign in, models, tools", icon = UiIcons.Helper, value = agents.count { it.installed }.takeIf { it > 0 }?.toString(), chevron = true, detailLines = 1) { page = SettingsPage.Agents } }
                            row { UiRow("Chats and alerts", group(SettingsPage.ChatsHub), icon = UiIcons.Chats, chevron = true, detailLines = 1) { page = SettingsPage.ChatsHub } }
                        }
                        UiGroup {
                            row { UiRow("Files and backup", group(SettingsPage.FilesHub), icon = UiIcons.Folder, chevron = true, detailLines = 1) { page = SettingsPage.FilesHub } }
                            row { UiRow("Phone access", "Permissions, battery, setup guide", icon = UiIcons.Lock, chevron = true, detailLines = 1) { page = SettingsPage.Permissions } }
                            row { UiRow("Servers and remote access", group(SettingsPage.RemoteHub), icon = UiIcons.Servers, chevron = true, detailLines = 1) { page = SettingsPage.RemoteHub } }
                        }
                        // Detailed shows the advanced rows at once.
                        if (AppTheme.detail == DetailLevel.Detailed) { advancedRows() }
                        UiGroup {
                            if (AppTheme.detail != DetailLevel.Detailed) row { UiRow("Advanced", group(SettingsPage.Advanced), icon = UiIcons.Tools, chevron = true, detailLines = 1) { page = SettingsPage.Advanced } }
                            row { UiRow("About mtty", icon = UiIcons.Info, chevron = true, onClick = onAbout) }
                        }
                    }
                }
                SettingsPage.ChatsHub, SettingsPage.RemoteHub -> {
                    entryRows(shown)
                    if (shown == SettingsPage.RemoteHub) AskAgentRows("Tailscale", "SSH in both ways") else { ChatSafetyRows(mttyd); AgentExtraRows() }
                }
                SettingsPage.FilesHub -> {
                    entryRows(shown)
                    var missing by remember { mutableStateOf(false) }
                    val ctx = LocalContext.current
                    UiGroup(header = "Open in Files", footer = if (missing) "No Files app can open it. Install one, or open mtty Linux from the menu of any app that picks files." else null) {
                        row { UiRow("Your projects and notes", icon = Icons.Rounded.Home, chevron = true) { missing = !openSystemFiles(ctx, "home") } }
                        row { UiRow("The whole Linux system", icon = UiIcons.Terminal, chevron = true) { missing = !openSystemFiles(ctx, "linux") } }
                        row { UiRow("Logs of the app", icon = Icons.Rounded.Description, chevron = true) { missing = !openSystemFiles(ctx, "logs") } }
                    }
                }
                SettingsPage.Advanced -> advancedRows()
                SettingsPage.Space -> StorageSpace(mttyd)
                SettingsPage.Appearance -> Unit // LookPage has its own scroll
                SettingsPage.Voice -> VoiceSettings()
                SettingsPage.AllAccounts -> {
                    // Every login in one place. A section shows only when its tool is installed.
                    val installedAgents = agents.filter { it.installed }.map { it.id }.toSet()
                    // A hub, as the chat sheet: one row for each agent or service with its mark and its state; a tap opens its page.
                    val ink = uiPaletteOf().label
                    fun mark(b: String): (@Composable () -> Unit)? = if (hasBrandIcon(b)) ({ BrandIcon(b, ink, 24.dp) }) else null
                    val claudeRow = "claude" in installedAgents || agents.isEmpty()
                    if (claudeRow || "opencode" in installedAgents) UiGroup(header = "Agents", footer = "Each agent keeps its own logins and keys.") {
                        if (claudeRow) row {
                            val on = claudeAccounts.count { it.signedIn }
                            UiRow("Claude Code", copy = false, leading = mark("claude"), chevron = true,
                                detail = if (claudeAccounts.isEmpty()) "No account yet" else "$on of ${claudeAccounts.size} accounts signed in", detailLines = 1) { openFrom(SettingsPage.AllAccounts, SettingsPage.Claude) }
                        }
                        if ("opencode" in installedAgents) row {
                            UiRow("OpenCode", copy = false, leading = mark("opencode"), chevron = true, detail = "Connected services and keys", detailLines = 1) { openFrom(SettingsPage.AllAccounts, SettingsPage.OpenCode) }
                        }
                    }
                }
                SettingsPage.Agents -> AgentsPanel(mttyd, agents) { a -> agentId = a.id; openFrom(SettingsPage.Agents, SettingsPage.Agent) }
                SettingsPage.Agent -> agents.firstOrNull { it.id == agentId }?.let { a ->
                    AgentPage(
                        mttyd, a, launch,
                        onAccounts = when (a.id) {
                            "claude" -> { { openFrom(SettingsPage.Agent, SettingsPage.Claude) } }
                            "opencode" -> { { openFrom(SettingsPage.Agent, SettingsPage.OpenCode) } }
                            else -> null
                        },
                        onModels = { modelsOf = a.id; openFrom(SettingsPage.Agent, SettingsPage.Models) },
                        onSkills = { openFrom(SettingsPage.Agent, SettingsPage.Skills) },
                        onRemoved = { back() },
                        afterSkills = {
                            if (hasAgentConfig(a.id)) {
                                AgentMcpRow(mttyd, a.id) { openFrom(SettingsPage.Agent, SettingsPage.Mcp) }
                                AgentConfigRow(mttyd, a.id) { openFrom(SettingsPage.Agent, SettingsPage.AgentConfig) }
                            }
                        },
                    )
                }
                SettingsPage.Skills -> agentId?.let { id -> SkillsPage(mttyd, id) { k -> skillPath = k.path; openFrom(SettingsPage.Skills, SettingsPage.Skill) } }
                SettingsPage.Skill -> { val id = agentId; val path = skillPath; if (id != null && path != null) SkillPage(mttyd, id, path) }
                SettingsPage.Mcp -> agentId?.let { id -> McpListPage(mttyd, id) { n -> mcpName = n; openFrom(SettingsPage.Mcp, SettingsPage.McpServer) } }
                SettingsPage.McpServer -> agentId?.let { id -> McpEditPage(mttyd, id, mcpName) { back() } }
                SettingsPage.AgentConfig -> agentId?.let { id -> AgentConfigPage(mttyd, id) }
                SettingsPage.Claude -> ClaudeAccountsPanel(mttyd, claudeAccounts)
                SettingsPage.OpenCode -> OpenCodeAccounts(mttyd)
                SettingsPage.Windows -> {
                    val shell by launch.shell.collectAsState()
                    if (shells.isNotEmpty()) UiGroup(header = "Shell", footer = "For your own terminal windows. Agents always use bash.") {
                        row {
                            Box(Modifier.padding(UiTokens.gap)) {
                                val ordered = shells.sortedBy { it != Defaults.SHELL }
                                UiSegmented(ordered, shell?.takeIf { it in shells } ?: ordered.first()) { launch.setShell(it) }
                            }
                        }
                    }
                    UiGroup(header = "Keys row", footer = "The keys under the terminal. Tap the row to change them.") {
                        row { UiRow("Edit the keys row", icon = androidx.compose.material.icons.Icons.Rounded.Keyboard, chevron = true, onClick = onKeys) }
                        row { Box(Modifier.padding(UiTokens.gap)) { KeysTray(launch.keys.keys.collectAsState().value) { onKeys() } } }
                    }
                    UiGroup(header = "Font") { row { Box(Modifier.padding(UiTokens.gap)) { TermFontList() } } }
                }
                SettingsPage.Notifications -> NotificationSettings(launch, mttyd)
                SettingsPage.Schedules -> SchedulesSettings(mttyd)
                SettingsPage.Linux -> LinuxSystemsPanel()
                SettingsPage.Permissions -> {
                    // Step 1 of the first-start guide shows the same items.
                    KeepAliveItems(childRow = false)
                    val off = childLimitOff(androidx.compose.ui.platform.LocalContext.current)
                    if (Build.VERSION.SDK_INT >= 31) {
                        UiGroup { row { UiRow("Child process limit", icon = androidx.compose.material.icons.Icons.Rounded.AccountTree, value = if (off) "Off" else "On", chevron = true) { openFrom(SettingsPage.Permissions, SettingsPage.ChildLimit) } } }
                    }
                    UiGroup(header = "Setup") {
                        row { UiRow("Setup guide", "Goes through the first steps again", icon = Icons.Rounded.Checklist, chevron = true, detailLines = 1) { openFrom(SettingsPage.Permissions, SettingsPage.Guide) } }
                    }
                }
                SettingsPage.ChildLimit -> ChildLimitPanel()
                SettingsPage.Guide -> Unit // FirstStartGuide draws its own frame
                SettingsPage.Models -> {
                    // A chat-only agent writes its list when its first chat starts: ask again when the page opens.
                    LaunchedEffect(Unit) { mttyd.harness.value.forEach { mttyd.send("models", "harness" to it) } }
                    var open by remember { mutableStateOf(emptySet<String>()) }
                    models.filter { (h, m) -> m.list.isNotEmpty() && !h.startsWith("claude_") && modelsOf.let { it == null || h in modelSources(it) } }.forEach { (harness, m) ->
                        ModelsGroup(harness, m, hidden[harness].orEmpty(), harness in open, { open = if (harness in open) open - harness else open + harness }) { onToggle(harness, it) }
                    }
                }
                SettingsPage.Backup -> PhoneBackupPage { openFrom(SettingsPage.Backup, SettingsPage.OldBackup) }
                SettingsPage.OldBackup -> BackupSettings()
                SettingsPage.Pp -> PpSettings { openFrom(SettingsPage.Pp, SettingsPage.Adb) }
                SettingsPage.Adb -> { AdbSettings(); AskAgentRows("Always-on ADB") }
                SettingsPage.Tunnel -> TunnelSettings()
                SettingsPage.Browser -> BrowserSettings(mttyd)
                SettingsPage.Desktop -> DesktopSettings()
                SettingsPage.Tools -> ToolsSettings()
                SettingsPage.SelfCheck -> SelfCheckPage(mttyd) { to -> pageOf(to)?.let { openFrom(SettingsPage.SelfCheck, it) } }
                SettingsPage.ErrorLogs -> Unit // LogsScreen draws its own frame
            }
        }
    }
    }
    }
}

/** The version, the date, the commit and the size of the installed build. */
private class BuildInfo(context: Context) {
    private val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
    val version = info?.versionName ?: ""
    val code = info?.longVersionCode ?: 0L
    val date = BuildConfig.BUILD_DATE
    val commit = BuildConfig.COMMIT
    /** The APK, and the split APKs when the install has them. */
    val size = runCatching {
        val dirs = listOfNotNull(info?.applicationInfo?.sourceDir) + (info?.applicationInfo?.splitSourceDirs?.toList() ?: emptyList())
        String.format(Locale.US, "%.1f MB", dirs.sumOf { File(it).length() } / 1048576.0)
    }.getOrDefault("")
}

/** The mark, the name, the version, one line about the app, the links as tiles, the licence and the credits. */
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val p = uiPaletteOf()
    val muted = p.secondary
    val build = remember { BuildInfo(context) }
    var licenses by rememberSaveable { mutableStateOf(false) }
    if (licenses) { LicensesScreen { licenses = false }; return }
    ScreenFrame("About", onBack, icon = UiIcons.Info) {
        Column(Modifier.padding(horizontal = Space.lg).scrollFaded().padding(bottom = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(Space.lg))
            // The mark of the app as on the launcher, with a glow of the accent behind it. It pops in once when the screen opens.
            val reduced = Motion.reduced()
            val pop = remember { androidx.compose.animation.core.Animatable(if (reduced) 1f else 0.6f) }
            val settle = UiMotion.settle<Float>()
            LaunchedEffect(Unit) { pop.animateTo(1f, settle) }
            Box(
                Modifier.size(200.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value }
                    .background(androidx.compose.ui.graphics.Brush.radialGradient(listOf(p.accent.copy(alpha = 0.28f), androidx.compose.ui.graphics.Color.Transparent))),
                contentAlignment = Alignment.Center,
            ) { androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.splash_head), null, Modifier.fillMaxSize()) }
            Text("mtty", style = UiTokens.title2, color = p.label)
            Text("Version ${build.version} (${build.code})", color = muted)
            // A beta says so, with its commit: a bug report then names the exact code.
            if (BuildConfig.CHANNEL == "beta") Text("Beta build of commit ${build.commit}", color = muted)
            Text(
                "A Linux computer in your pocket, with a chat for AI coding agents.",
                Modifier.padding(top = Space.md, start = Space.lg, end = Space.lg), color = p.label,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(Space.xl))
            UiGroup(footer = "Agents belong to their makers: Claude Code, Codex, OpenCode, Oh My Pi, pi, Hermes, Cursor, DeepSeek Harness, Antigravity.\nBuilt ${build.date} · ${build.commit} · ${build.size}") {
                row { UiRow("Source", icon = androidx.compose.material.icons.Icons.Rounded.Code, chevron = true) { links.openUri("https://github.com/spizganed/mtty") } }
                row { UiRow("Ko-fi", icon = androidx.compose.material.icons.Icons.Rounded.Favorite, chevron = true) { links.openUri("https://ko-fi.com/spizganed") } }
                appUpdateRows()
                row { UiRow("Changelog", icon = androidx.compose.material.icons.Icons.Rounded.NewReleases, chevron = true) { links.openUri("https://github.com/spizganed/mtty/releases") } }
                row { UiRow("Licenses", icon = androidx.compose.material.icons.Icons.Rounded.Description, detail = "The work of others that mtty ships.", chevron = true) { licenses = true } }
                row { UiRow("GNU AGPL v3.0 only", icon = androidx.compose.material.icons.Icons.Rounded.Gavel, detail = "Free and open source. Read the full text.", chevron = true) { links.openUri("https://www.gnu.org/licenses/agpl-3.0.txt") } }
            }
        }
    }
}

/** The licence texts of all code of others in the app (assets/licenses.txt, written by tools/licenses.py). About 650 KB: one row for each block. */
@Composable
private fun LicensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val p = uiPaletteOf()
    val blocks by androidx.compose.runtime.produceState<List<String>>(emptyList()) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { context.assets.open("licenses.txt").bufferedReader().readText().split(Regex("\n={20,}\n")).map { it.trim() } }
    }
    androidx.activity.compose.BackHandler(onBack = onBack)
    ScreenFrame("Licenses", onBack) {
        // After the first words the parts alternate: the names of the projects, then the text.
        androidx.compose.foundation.lazy.LazyColumn(Modifier.padding(horizontal = Space.lg)) {
            items(blocks.size) { i ->
                if (i % 2 == 1) Text(blocks[i], Modifier.padding(top = Space.xl), style = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
                else Text(blocks[i], Modifier.padding(top = Space.sm), style = UiTokens.footnote, color = p.secondary)
            }
        }
    }
}

/** Fades the edge of a scroll area that has more content behind it, so no row ends in a hard cut. */
internal fun Modifier.fadeEdges(state: androidx.compose.foundation.ScrollState, horizontal: Boolean, fade: androidx.compose.ui.unit.Dp = 24.dp, start: Boolean = true): Modifier = this
    .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val px = fade.toPx()
        val len = if (horizontal) size.width else size.height
        fun ramp(from: Float, to: Float, opaqueAtTo: Boolean) {
            val colors = listOf(Color.Transparent, Color.Black).let { if (opaqueAtTo) it else it.reversed() }
            val brush = if (horizontal) Brush.horizontalGradient(colors, from, to) else Brush.verticalGradient(colors, from, to)
            val lo = minOf(from, to)
            drawRect(brush, if (horizontal) Offset(lo, 0f) else Offset(0f, lo), if (horizontal) Size(px, size.height) else Size(size.width, px), blendMode = BlendMode.DstIn)
        }
        if (start && state.value > 0) ramp(0f, px, true)
        if (state.value < state.maxValue) ramp(len - px, len, false)
    }

/** A vertical scroll that fades its edges. */
@Composable
internal fun Modifier.scrollFaded(): Modifier = scrollFaded(rememberScrollState())

/** A vertical scroll with faded edges on a state of the caller. */
@Composable
internal fun Modifier.scrollFaded(state: androidx.compose.foundation.ScrollState): Modifier = fadeEdges(state, false).verticalScroll(state)

/** Backup and restore of everything in the app, as one encrypted file ([Backup]), in a folder that the user picks. */

/** A setting with a title, one line about it, and a switch. The whole row toggles. */
@Composable
internal fun SwitchRow(title: String, summary: String, on: Boolean, busy: Boolean = false, change: (Boolean) -> Unit) {
    UiToggleRow(title, summary, on, busy, onChange = change)
}

/** Tailscale in the app's Linux system: install, switch on, sign in, and the address. Programs in the Linux system use it through a proxy. */
@Composable
internal fun TailscaleSettings(embedded: Boolean = false) {
    val context = LocalContext.current
    val userland = remember { (context.applicationContext as App).userland }
    val prefs = remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
    val distro = userland.installed.collectAsState().value
    val scope = rememberCoroutineScope()
    var installedNow by remember { mutableStateOf(userland.tailscaleInstalled()) }
    val app = context.applicationContext as App
    val svcStates by app.services.states.collectAsState()
    val svcReasons by app.services.reasons.collectAsState()
    val tsId = "tailscale"
    val svc = svcStates[tsId]
    // The switch follows the service: this page and the page of the service show the same thing.
    var wanted by remember { mutableStateOf(svc == SvcState.Running || svc == SvcState.Starting) }
    LaunchedEffect(svc) { wanted = svc == SvcState.Running || svc == SvcState.Starting }
    var autoStart by remember { mutableStateOf(prefs.getBoolean("ts", false)) }
    var sshAuto by remember { mutableStateOf(prefs.getBoolean("ts.ssh", false)) }
    var sshBusy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Userland.TsStatus?>(null) }
    var busy by remember { mutableStateOf(false) }
    var line by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var loginUrl by remember { mutableStateOf<String?>(null) }
    val view = androidx.compose.ui.platform.LocalView.current
    fun copy(label: String, text: String) {
        context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
    }
    PollWhileResumed(wanted, installedNow, everyMs = 3000) {
        status = if (wanted && installedNow) userland.tailscaleStatus() else null
        if (status?.state == "Running") loginUrl = null
    }
    val I = androidx.compose.material.icons.Icons.Rounded
    if (distro == null) { UiNote("Install a Linux system first."); return }
    if (!installedNow) {
        UiGroup(footer = "Tailscale puts the Linux system on your tailnet: your other devices reach it, and it reaches them. About 30 MB.") {
            row {
                UiActionRow("Install Tailscale", icon = I.Download, enabled = !busy) {
                    busy = true; failed = false; line = "Installing"
                    scope.launch {
                        val error = userland.installTailscale { line = it }
                        busy = false; failed = error != null
                        line = error ?: "Installed."
                        installedNow = userland.tailscaleInstalled()
                        app.services.refreshFeatures()
                    }
                }
            }
        }
        line?.let { UiNote(it, error = failed) }
        return
    }
    val runState = when {
        svc == SvcState.Failed -> svcReasons[tsId] ?: "Failed. The log on its page says why."
        !wanted -> "Stopped"
        status == null -> "Starting"
        status?.state == "Running" -> "Connected"
        status?.state == "NeedsLogin" -> "Needs sign-in"
        else -> status?.state ?: ""
    }
    val proxyNote = "Programs in the Linux system reach the tailnet through the proxy socks5://127.0.0.1:$TS_SOCKS. Other apps need the Tailscale app."
    // On the page of the service, its state card and its Start with the app row do this: only the note stays.
    if (embedded) UiNote(proxyNote)
    else UiGroup(footer = proxyNote) {
        row {
            UiToggleRow("Run Tailscale", runState, wanted, icon = UiIcons.Tunnel) { on ->
                wanted = on
                if (on) app.services.start(tsId) else { userland.stopTailscaleLogin(); app.services.stop(tsId) }
            }
        }
        row {
            UiToggleRow("Start with the app", "Tailscale starts each time mtty starts.", autoStart, icon = I.RocketLaunch) { on ->
                autoStart = on
                prefs.edit().putBoolean("ts", on).apply()
                app.services.refreshFeatures()
            }
        }
    }
    if (wanted && status?.state == "NeedsLogin") UiGroup(header = "Sign In", footer = "Open the link, sign in, and approve this device.") {
        val url = loginUrl
        if (url == null) row {
            UiActionRow("Sign In", icon = I.Login) {
                failed = false; line = "Waiting for the sign-in link"
                scope.launch {
                    val error = userland.tailscaleLogin { loginUrl = it; line = null }
                    if (error != null) { failed = true; line = error }
                }
            }
        } else {
            row { UiActionRow("Sign In", icon = I.OpenInBrowser) { openLink(context, url) } }
            row { UiRow("Copy Link", icon = I.ContentCopy, detail = url, detailLines = 1) { copy("Sign-in link", url) } }
        }
    }
    status?.takeIf { it.state == "Running" }?.let { st ->
        UiGroup(header = "This Device", footer = "A tap copies.") {
            st.name?.let { n -> row { UiRow("Name", icon = I.Badge, detail = n, detailLines = 1, copy = false) { copy("Name", n) } } }
            st.ip?.let { ip -> row { UiRow("Address", icon = I.Lan, value = ip, copy = false) { copy("Address", ip) } } }
        }
        val host = st.name?.substringBefore('.') ?: BuildConfig.TS_HOSTNAME
        UiGroup(header = "SSH", footer = "Your other devices on the tailnet sign in with no password.") {
            row {
                UiToggleRow("Tailscale SSH", if (st.ssh) "On" else "Off", st.ssh, busy = sshBusy, icon = UiIcons.Terminal) { on ->
                    sshBusy = true
                    scope.launch {
                        userland.tailscaleSsh(on)?.let { failed = true; line = it }
                        status = userland.tailscaleStatus()
                        sshBusy = false
                    }
                }
            }
            row {
                UiToggleRow("Turn on at start", "SSH is on each time Tailscale starts with the app.", sshAuto, icon = I.RocketLaunch) { on ->
                    sshAuto = on
                    prefs.edit().putBoolean("ts.ssh", on).apply()
                }
            }
            row { UiRow("Copy SSH Command", icon = I.ContentCopy, detail = "ssh root@$host", detailLines = 1) { copy("SSH command", "ssh root@$host") } }
        }
    }
    line?.let { UiNote(it, error = failed) }
}

/** The labs that the Curated view of an OpenRouter list keeps (brands of [brandOfModel]). */
private val TOP_LABS = setOf("claude", "openai", "codex", "gemini", "deepseek", "xai", "meta", "qwen", "mistral")

/**
 * Older model lines that a newer line of the same lab replaces. The Curated view hides them when Hide legacy is on.
 * A rough list by id: a model it misses shows in the list.
 */
private val LEGACY = Regex(
    "gpt-3|gpt-4o|gpt-4(-|$|\\.1)|\\bo1(-|$)|claude-(instant|[123])\\b|gemini-(1|2\\.0)\\b|gemini-pro|" +
        "llama-?[23](?![.\\d])|llama-3\\.[0-2]|mixtral|mistral-7b|qwen-?[12](\\.5)?(?![.\\d])|deepseek-(v2|coder)|grok-(1|2|beta)\\b",
    RegexOption.IGNORE_CASE,
)

/** True when [m] is an older model line ([LEGACY]). */
internal fun isLegacyModel(m: Model) = LEGACY.containsMatchIn(m.id.substringAfterLast('/')) || LEGACY.containsMatchIn(m.name)

/**
 * One agent on the Models page: a collapsed head row (the agent mark, the name, how many models are on) that opens the list.
 * Every agent has the same row. pi and Oh My Pi list every OpenRouter model: their open list has a Curated view (the default)
 * with the Top labs and Hide legacy filters, and an All view.
 */
@Composable
private fun ModelsGroup(harness: String, m: Models, hidden: Set<String>, shownAll: Boolean, onOpen: () -> Unit, onToggle: (String) -> Unit) {
    val p = uiPaletteOf()
    val prefs = LocalContext.current.getSharedPreferences("mtty", Context.MODE_PRIVATE)
    val pi = isPiHarness(harness)
    var curated by remember { mutableStateOf(prefs.getBoolean(MODELS_CURATED, true)) }
    var topLabs by remember { mutableStateOf(prefs.getBoolean(MODELS_TOP_LABS, true)) }
    var hideLegacy by remember { mutableStateOf(prefs.getBoolean(MODELS_HIDE_LEGACY, true)) }
    val list = if (!pi || !curated) m.list else m.list.filter { model ->
        (!topLabs || brandOfModel(model.id + " " + model.name) in TOP_LABS) && (!hideLegacy || !isLegacyModel(model))
    }
    val on = m.list.count { it.id !in hidden }
    val footer = listOf(m.info, "Models with a checkmark show in the model sheet.").filter { it.isNotBlank() }.joinToString(" ").takeIf { shownAll }
    UiGroup(footer = footer) {
        row {
            UiRow(
                harnessLabel(harness), copy = false, detail = if (shownAll) "Tap to hide the list" else "Tap to show all ${m.list.size} models", value = "$on on", detailLines = 1,
                leading = brandOfHarness(harness)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, UiTokens.rowIcon) } },
                trailing = { Icon(if (shownAll) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.size(UiTokens.rowChevron), tint = p.secondary) },
                onClick = onOpen,
            )
        }
        if (shownAll && pi) {
            row {
                Box(Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad)) {
                    UiSegmented(listOf("Curated", "All"), if (curated) "Curated" else "All", copy = false) { curated = it == "Curated"; prefs.edit().putBoolean(MODELS_CURATED, curated).apply() }
                }
            }
            if (curated) {
                row { UiToggleRow("Top labs", "Anthropic, OpenAI, Google, DeepSeek, xAI, Meta, Qwen, Mistral", topLabs) { topLabs = it; prefs.edit().putBoolean(MODELS_TOP_LABS, it).apply() } }
                row { UiToggleRow("Hide legacy", "Leave out older model lines", hideLegacy) { hideLegacy = it; prefs.edit().putBoolean(MODELS_HIDE_LEGACY, it).apply() } }
            }
        }
        if (shownAll) list.forEach { model ->
            row {
                val picked = model.id !in hidden
                UiRow(
                    model.name, copy = false, detail = listOf(model.group, model.note, if (model.usable) "" else "OpenCode only").filter { it.isNotEmpty() }.joinToString(" · "), detailLines = 1,
                    enabled = model.usable || picked, onClick = { onToggle(model.id) },
                    trailing = { if (picked) Icon(Icons.Rounded.Check, "In the model sheet", Modifier.size(UiTokens.rowChevron), tint = p.accent) },
                )
            }
        }
    }
}

/** The view of the OpenRouter lists on the Models page (pi, Oh My Pi), kept in the app preferences. */
private const val MODELS_CURATED = "models.curated"
private const val MODELS_TOP_LABS = "models.topLabs"
private const val MODELS_HIDE_LEGACY = "models.hideLegacy"
