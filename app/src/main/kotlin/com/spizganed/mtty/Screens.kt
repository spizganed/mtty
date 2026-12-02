package com.spizganed.mtty

import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.ChatBubble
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
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.VpnLock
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
import androidx.compose.material.icons.rounded.Warning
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
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.AccountTree
import android.os.Build
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Adb
import androidx.compose.material.icons.rounded.Build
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
enum class Screen(val depth: Int) { Glass(1), Main(2), Files(3), Changes(4), About(4), Keys(4), Guides(4), Services(4) }

/** A screen: black, inside the safe area, with the bar on top and the content below. */
@Composable
internal fun ScreenFrame(title: String, onBack: () -> Unit, action: (@Composable () -> Unit)? = null, icon: ImageVector? = null, menu: (() -> Unit)? = null, copy: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    // Glass: a large title under a bar with a back arrow ([onBack]), or the menu button on a top page of the home.
    GlassFrame(title, copy = copy, actions = action?.let { a -> { a() } }, menu = menu, onBack = onBack) { content() }
}

@Composable
internal fun SectionTitle(text: String) {
    // A group header of Apple, small and grey, over its group.
    Text(glassTitle(text), Modifier.padding(start = GlassTokens.margin, top = Space.xl, bottom = Space.sm), style = GlassTokens.footnote, color = glassPaletteOf().secondary)
}

/** Alerts and chat bubbles. Android must allow bubbles for the app too: the page says so and opens the system page. */
@Composable
private fun NotificationSettings(launch: LaunchPrefs) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val nm = remember { context.getSystemService(android.app.NotificationManager::class.java) }
    val bubblesOn by launch.bubbles.collectAsState()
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
    GlassGroup(header = "Alerts", footer = "An alert shows when an agent finishes or asks you something, also with the screen off.") {
        row {
            GlassRow("Notifications", icon = I.Notifications, value = if (notify) "Allowed" else "Blocked", destructive = !notify,
                detail = if (notify) null else "Allow them, or you miss the end of a long job.", chevron = true) { openSystem(false) }
        }
    }
    GlassGroup(header = "Bubbles", footer = if (bubblesOn && !allowed) "Android blocks bubbles for mtty. Allow them, or turn chat bubbles off." else "Tap an alert to open the chat as a floating window over other apps.") {
        row { GlassToggleRow("Chat bubbles", "An alert can open as a floating chat.", bubblesOn, icon = I.ChatBubble) { launch.setBubbles(it); if (it && !allowed) openSystem(true) } }
        if (bubblesOn && !allowed) row { GlassActionRow("Allow Bubbles in Android", icon = androidx.compose.material.icons.Icons.AutoMirrored.Rounded.OpenInNew) { openSystem(true) } }
    }
}

/** How a chat runs: chat only (the default), or the old way, a terminal that the app reads into a chat view. */
@Composable
private fun InterfaceSettings(launch: LaunchPrefs) {
    val on by launch.terminalView.collectAsState()
    GlassToggleRow(
        "Chat View of Terminals (Old Way)",
        if (on) "On: a chat runs in a terminal, and the app reads the screen into the chat. A switch to the terminal is instant, but the chat can miss or mix up parts."
        else "Off: a chat runs in chat only, and the Terminal button restarts the agent in a real terminal. Robust, but a switch takes 5 to 10 s. On a subscription, Anthropic counts chat only faster against the 5-hour limit.",
        on, icon = androidx.compose.material.icons.Icons.Rounded.Forum,
    ) { launch.setTerminalView(it) }
}

/** The way to the Voice page: voice mode, dictation and the voice that reads aloud. */
private fun GlassGroupScope.voiceRows(launch: LaunchPrefs, onOpen: () -> Unit) {
    row { GlassRow("Voice", detail = "Voice mode, dictation and the Doosha voice.", icon = Icons.Rounded.RecordVoiceOver, chevron = true, onClick = onOpen) }
}

/** The pages of Settings. The first screen lists them; a row opens one. */
private enum class SettingsPage(val title: String, val icon: ImageVector) {
    Appearance("Appearance", Icons.Rounded.Palette), Agents("Agents", Icons.Rounded.SmartToy), Accounts("GitHub and GitLab", Icons.Rounded.Key),
    Claude("Claude Code accounts", Icons.Rounded.Key), OpenCode("OpenCode accounts", Icons.Rounded.Key), Windows("Terminal", Icons.Rounded.Terminal),
    Notifications("Alerts and bubbles", Icons.Rounded.Notifications), Models("Models", Icons.Rounded.AutoAwesome), Local("Local AI", Icons.Rounded.Memory),
    Providers("Cloud providers", Icons.Rounded.Cloud), Backup("Backup and restore", Icons.Rounded.Save), Sync("Syncthing", Icons.Rounded.Sync),
    Tunnel("Tunnel", Icons.Rounded.VpnLock), Desktop("Desktop", Icons.Rounded.DesktopWindows), Tools("Developer tools", Icons.Rounded.Build),
    Linux("Linux systems", Icons.Rounded.Layers), Permissions("Permissions", Icons.Rounded.Lock), Guide("Setup guide", Icons.Rounded.Checklist),
    ChildLimit("Child process limit", Icons.Rounded.AccountTree), Schedules("Scheduled chats", Icons.Rounded.Schedule),
    MttySync("mtty sync", Icons.Rounded.Sync), Adb("Always-on ADB", Icons.Rounded.Adb), Pi("Pi providers", Icons.Rounded.Key), Chat("Chat", Icons.Rounded.Forum), AllAccounts("Accounts", Icons.Rounded.Key), Agent("Agent", Icons.Rounded.SmartToy), Voice("Voice", Icons.Rounded.RecordVoiceOver),
    Skills("Skills", Icons.Rounded.AutoAwesome), Skill("Skill", Icons.Rounded.AutoAwesome), ErrorLogs("Errors and logs", Icons.Rounded.Warning),
    Mcp("MCP servers", Icons.Rounded.Dns), McpServer("MCP server", Icons.Rounded.Dns), AgentConfig("CLI settings", Icons.Rounded.Settings),
}

/** Starts a hung mttyd again. The sessions stay: they live in tmux and the PTY host, not in mttyd. */
@Composable
private fun RestartMttydRow() {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as App
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var state by remember { mutableStateOf<String?>(null) }
    GlassRow("Restart the Chat Service", detail = "mttyd, the service behind every chat. The sessions keep running.", icon = Icons.Rounded.Refresh, value = state) {
        if (state == "Restarting…") return@GlassRow
        state = "Restarting…"
        scope.launch {
            val token = app.userland.restartMttyd()
            if (token != null) app.mttyd.open(token)
            state = if (token != null) "Done" else "Did not start: see Errors"
        }
    }
}

/**
 * Settings: a list of pages (accounts, terminal and windows, models, Local AI, cloud providers, guides, about).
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
    local: Map<String, LocalAi>,
    onLocalInstall: (String) -> Unit,
    localStats: Map<String, LocalStats>,
    onPollLocalStats: () -> Unit,
    pi: PiProviders?,
    onPiInstall: () -> Unit,
    onPiKey: (String, String) -> Unit,
    onOpenRouterKey: (String) -> Unit,
    onAbout: () -> Unit,
    onServices: () -> Unit,
    onStorage: () -> Unit,
    onKeys: () -> Unit,
    onGuides: () -> Unit,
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
    // Glass keeps Settings open as a tab: a later start page (Desktop from Tools) opens over it.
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
        forward = false
        page?.let { pageScrolls.remove(it) }
        if (from.isEmpty() && external) { external = false; page = null; onExternalBack(); return }
        page = from.lastOrNull(); from = from.dropLast(1)
    }
    fun openFrom(parent: SettingsPage, p: SettingsPage) { forward = true; from = from + parent; page = p }
    val pageBack = rememberBackPreview(page != null, page) { back() }
    val reduced = Motion.reduced()
    val accounts by mttyd.accountSetup.accounts.collectAsState()
    val claudeAccounts by mttyd.accountSetup.claudeAccounts.collectAsState()
    val agents by mttyd.agentSetup.agents.collectAsState()
    LaunchedEffect(Unit) { mttyd.accountSetup.refresh(); mttyd.agentSetup.refreshAgents(); mttyd.accountSetup.refreshClaude() }
    // The list keeps its place while a page shows, also across About and the other screens ([listScroll] lives in Main).
    // Each page starts at its top. A page slides in from the right; Back slides it out.
    androidx.compose.animation.AnimatedContent(
        page,
        transitionSpec = {
            val fwd = targetState != null && (initialState == null || forward)
            GlassMotion.push(fwd, reduced)
        },
        label = "settings-page",
    ) { shown ->
    Box(Modifier.backPreview(pageBack, shown)) {
    val skillName = mttyd.skills.collectAsState().value?.list?.firstOrNull { it.path == skillPath }?.name
    if (shown == SettingsPage.ErrorLogs) LogsScreen(onBack = { back() }) else ScreenFrame(when (shown) {
        SettingsPage.Agent -> agents.firstOrNull { it.id == agentId }?.name ?: "Agent"
        SettingsPage.Skills -> "${agents.firstOrNull { it.id == agentId }?.name ?: "Agent"} Skills"
        SettingsPage.Skill -> skillName ?: "Skill"
        SettingsPage.Mcp -> "${agents.firstOrNull { it.id == agentId }?.name ?: "Agent"} MCP"
        SettingsPage.McpServer -> mcpName.ifEmpty { "Add Server" }
        SettingsPage.AgentConfig -> "${agents.firstOrNull { it.id == agentId }?.name ?: "Agent"} Settings"
        else -> shown?.title ?: "Settings"
    }, { if (shown != null) back() else onBack() }, icon = shown?.icon ?: Icons.Rounded.Settings, menu = onMenu.takeIf { shown == null },
        copy = shown != SettingsPage.Skill && shown != SettingsPage.McpServer) { // a skill or server name stays as it is written
        Column(Modifier.padding(horizontal = GlassTokens.margin).scrollFaded(if (shown == null) listScroll else pageScrolls.getOrPut(shown) { androidx.compose.foundation.ScrollState(0) }).padding(bottom = Space.xxl)) {
            when (shown) {
                null -> {
                    val have = agents.filter { it.installed }.size
                    GlassGroup {
                        row { GlassRow("Appearance", icon = Icons.Rounded.Palette, value = AppTheme.mode.label, chevron = true) { page = SettingsPage.Appearance } }
                        row { GlassRow("Terminal", icon = Icons.Rounded.Terminal, chevron = true) { page = SettingsPage.Windows } }
                        row { GlassRow("Alerts and bubbles", icon = Icons.Rounded.Notifications, chevron = true) { page = SettingsPage.Notifications } }
                    }
                    GlassGroup {
                        row { GlassRow("Agents", icon = Icons.Rounded.SmartToy, value = if (have > 0) "$have" else null, chevron = true) { page = SettingsPage.Agents } }
                        row { GlassRow("Accounts", icon = Icons.Rounded.Key, chevron = true) { page = SettingsPage.AllAccounts } }
                        row { GlassRow("Models", icon = Icons.Rounded.AutoAwesome, chevron = true) { modelsOf = null; page = SettingsPage.Models } }
                        row { GlassRow("Scheduled chats", icon = Icons.Rounded.Schedule, chevron = true) { page = SettingsPage.Schedules } }
                        row { GlassRow("Voice", icon = Icons.Rounded.RecordVoiceOver, chevron = true) { page = SettingsPage.Voice } }
                    }
                    // Each row shows the state in use, as the Usage page: the theme, the system, the last backup.
                    val ctx = LocalContext.current
                    val userlandNow = (ctx.applicationContext as App).userland.installed.collectAsState().value
                    val lastBackup = remember(page) { ctx.getSharedPreferences("mtty", Context.MODE_PRIVATE).getLong("lastFullBackup", 0L) }
                    // Only with the agentADB module: ADB is for pp, and the module install opens its page.
                    val adbModule = remember(page) { MODULES.firstOrNull { it.id == "agentadb" }?.let { (ctx.applicationContext as App).userland.moduleInstalled(it) } == true }
                    GlassGroup {
                        row { GlassRow("Linux systems", icon = Icons.Rounded.Layers, value = userlandNow?.label?.substringBefore(' '), chevron = true) { page = SettingsPage.Linux } }
                        row { GlassRow("Permissions", icon = Icons.Rounded.Lock, chevron = true) { page = SettingsPage.Permissions } }
                        if (adbModule) row { GlassRow("Always-on ADB", icon = Icons.Rounded.Adb, chevron = true) { page = SettingsPage.Adb } }
                        row { GlassRow("Servers", icon = Icons.Rounded.Dns, chevron = true, onClick = onServices) }
                        row { GlassRow("Tunnel", icon = Icons.Rounded.VpnLock, chevron = true) { page = SettingsPage.Tunnel } }
                        row { GlassRow("Desktop", icon = Icons.Rounded.DesktopWindows, chevron = true) { page = SettingsPage.Desktop } }
                        row { GlassRow("Developer tools", icon = Icons.Rounded.Build, chevron = true) { page = SettingsPage.Tools } }
                    }
                    GlassGroup {
                        row { GlassRow("mtty sync", icon = Icons.Rounded.Sync, chevron = true) { page = SettingsPage.MttySync } }
                        row { GlassRow("Backup and restore", icon = Icons.Rounded.Save, value = if (lastBackup > 0) backupTime(lastBackup) else "Never", chevron = true) { page = SettingsPage.Backup } }
                    }
                    GlassGroup {
                        row { GlassRow("Errors and logs", icon = Icons.Rounded.Warning, chevron = true) { page = SettingsPage.ErrorLogs } }
                        row { RestartMttydRow() }
                    }
                    GlassGroup {
                        row { GlassRow("Setup guide", icon = Icons.Rounded.Checklist, chevron = true) { page = SettingsPage.Guide } }
                        row { GlassRow("About mtty", icon = Icons.Rounded.Info, chevron = true, onClick = onAbout) }
                    }
                }
                SettingsPage.Appearance -> {
                    AppearancePanel { row { InterfaceSettings(launch) } }
                }
                SettingsPage.AllAccounts -> {
                    // Every login in one place. A section shows only when its tool is installed.
                    val installedAgents = agents.filter { it.installed }.map { it.id }.toSet()
                    // A hub, as the chat sheet: one row for each agent or service with its mark and its state; a tap opens its page.
                    val ink = glassPaletteOf().label
                    fun mark(b: String): (@Composable () -> Unit)? = if (hasBrandIcon(b)) ({ BrandIcon(b, ink, 24.dp) }) else null
                    val claudeRow = "claude" in installedAgents || agents.isEmpty()
                    val piRow = "pi" in installedAgents || "pimono" in installedAgents
                    if (claudeRow || "opencode" in installedAgents || piRow) GlassGroup(header = "Agents", footer = "Each agent keeps its own logins and keys.") {
                        if (claudeRow) row {
                            val on = claudeAccounts.count { it.signedIn }
                            GlassRow("Claude Code", copy = false, leading = mark("claude"), chevron = true,
                                detail = if (claudeAccounts.isEmpty()) "No account yet" else "$on of ${claudeAccounts.size} accounts signed in") { openFrom(SettingsPage.AllAccounts, SettingsPage.Claude) }
                        }
                        if ("opencode" in installedAgents) row {
                            GlassRow("OpenCode", copy = false, leading = mark("opencode"), chevron = true, detail = "Connected services and keys") { openFrom(SettingsPage.AllAccounts, SettingsPage.OpenCode) }
                        }
                        if (piRow) row {
                            GlassRow("Pi Providers", leading = mark("pimono"), chevron = true, detail = "API keys for pi and Oh My Pi") { openFrom(SettingsPage.AllAccounts, SettingsPage.Pi) }
                        }
                    }
                    val git = accounts.filter { it.installed }
                    if (git.isNotEmpty()) GlassGroup(header = "Code Hosting", footer = "Agents use these logins to clone, push and open pull requests.") {
                        row {
                            val users = git.filter { it.user != null }.joinToString(" · ") { "${it.name}: ${it.user}" }
                            GlassRow("GitHub and GitLab", leading = mark("github"), chevron = true, detail = users.ifEmpty { "Not signed in" }) { openFrom(SettingsPage.AllAccounts, SettingsPage.Accounts) }
                        }
                    }
                    SectionTitle("Model Providers")
                    OpenRouterSettings(models["openrouter"]?.ready == true, onOpenRouterKey)
                }
                SettingsPage.Agents -> AgentsPanel(mttyd, agents) { a -> agentId = a.id; openFrom(SettingsPage.Agents, SettingsPage.Agent) }
                SettingsPage.Agent -> agents.firstOrNull { it.id == agentId }?.let { a ->
                    AgentPage(
                        mttyd, a, launch,
                        onAccounts = when (a.id) {
                            "claude" -> { { openFrom(SettingsPage.Agent, SettingsPage.Claude) } }
                            "opencode" -> { { openFrom(SettingsPage.Agent, SettingsPage.OpenCode) } }
                            "pi", "pimono" -> { { openFrom(SettingsPage.Agent, SettingsPage.Pi) } }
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
                SettingsPage.Pi -> PiProvidersSettings(pi, onPiInstall, onPiKey)
                SettingsPage.Accounts -> AccountsPanel(mttyd, accounts)
                SettingsPage.Claude -> ClaudeAccountsPanel(mttyd, claudeAccounts)
                SettingsPage.OpenCode -> OpenCodeAccounts(mttyd)
                SettingsPage.Windows -> {
                    val shell by launch.shell.collectAsState()
                    if (shells.isNotEmpty()) GlassGroup(header = "Shell", footer = "For your own terminal windows. Agents always use bash.") {
                        row {
                            Box(Modifier.padding(GlassTokens.gap)) {
                                val ordered = shells.sortedBy { it != Defaults.SHELL }
                                GlassSegmented(ordered, shell?.takeIf { it in shells } ?: ordered.first()) { launch.setShell(it) }
                            }
                        }
                    }
                    GlassGroup(header = "Keys row", footer = "The keys under the terminal. Tap the row to change them.") {
                        row { GlassRow("Edit the keys row", icon = androidx.compose.material.icons.Icons.Rounded.Keyboard, chevron = true, onClick = onKeys) }
                        row { Box(Modifier.padding(GlassTokens.gap)) { KeysTray(launch.keys.keys.collectAsState().value) { onKeys() } } }
                    }
                    GlassGroup(header = "Font", footer = "The font of the terminal.") { row { Box(Modifier.padding(GlassTokens.gap)) { TermFontList() } } }
                }
                SettingsPage.Notifications -> NotificationSettings(launch)
                SettingsPage.Schedules -> SchedulesSettings(mttyd)
                SettingsPage.Voice -> VoiceSettingsPage(mttyd)
                SettingsPage.Chat -> GlassGroup { row { InterfaceSettings(launch) }; voiceRows(launch) { page = SettingsPage.Voice } }
                SettingsPage.Linux -> LinuxSystemsPanel()
                SettingsPage.Permissions -> {
                    // The same items as the setup guide.
                    KeepAliveItems(childRow = false)
                    val off = childLimitOff(androidx.compose.ui.platform.LocalContext.current)
                    if (Build.VERSION.SDK_INT >= 31) {
                        GlassGroup { row { GlassRow("Child process limit", icon = androidx.compose.material.icons.Icons.Rounded.AccountTree, value = if (off) "Off" else "On", chevron = true) { openFrom(SettingsPage.Permissions, SettingsPage.ChildLimit) } } }
                    }
                }
                SettingsPage.ChildLimit -> ChildLimitPanel()
                SettingsPage.Guide -> { SetupGuidePanel { openFrom(SettingsPage.Guide, SettingsPage.Linux) }; GlassGroup { row { GlassRow("More guides", icon = Icons.Rounded.MenuBook, chevron = true, onClick = onGuides) } } }
                SettingsPage.Models -> {
                    // A chat-only agent writes its list when its first chat starts: ask again when the page opens.
                    LaunchedEffect(Unit) { mttyd.harness.value.forEach { mttyd.send("models", "harness" to it) } }
                    GlassGroup { row { GlassRow("Local AI", icon = Icons.Rounded.Memory, chevron = true) { openFrom(SettingsPage.Models, SettingsPage.Local) } } }
                    var open by remember { mutableStateOf(emptySet<String>()) }
                    models.filter { (h, m) -> m.list.isNotEmpty() && !h.startsWith("claude_") && modelsOf.let { it == null || h in modelSources(it) } }.forEach { (harness, m) ->
                        val long = m.list.size > 8
                        val shownAll = !long || harness in open
                        val on = m.list.count { it.id !in hidden[harness].orEmpty() }
                        GlassGroup(header = if (long) null else harnessLabel(harness), footer = listOf(m.info, "Models with a checkmark show in the model sheet.").filter { it.isNotBlank() }.joinToString(" ")) {
                            // The head row of a long list: the mark of the agent, how many models are on, and a tap that opens or closes the list.
                            if (long) row {
                                val ink = glassPaletteOf().label
                                GlassRow(
                                    harnessLabel(harness), copy = false, detail = if (shownAll) "Tap to hide the list" else "Tap to show all ${m.list.size} models", value = "$on on",
                                    leading = brandOfHarness(harness)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, ink, 24.dp) } },
                                    trailing = { Icon(if (shownAll) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.size(22.dp), tint = glassPaletteOf().secondary) },
                                ) { open = if (harness in open) open - harness else open + harness }
                            }
                            if (shownAll) m.list.forEach { model ->
                                row {
                                    val picked = model.id !in hidden[harness].orEmpty()
                                    GlassRow(
                                        model.name, copy = false, detail = listOf(model.group, model.note, if (model.usable) "" else "OpenCode harness only").filter { it.isNotEmpty() }.joinToString(" · "),
                                        enabled = model.usable || picked, onClick = { onToggle(harness, model.id) },
                                        trailing = { if (picked) Icon(Icons.Rounded.Check, "In the model sheet", Modifier.size(22.dp), tint = glassPaletteOf().label) },
                                    )
                                }
                            }
                        }
                    }
                }
                SettingsPage.Local -> LocalAiSettings(mttyd, local, onLocalInstall, localStats, onPollLocalStats)
                SettingsPage.Providers -> {
                    SectionTitle("Model Providers")
                    OpenRouterSettings(models["openrouter"]?.ready == true, onOpenRouterKey)

                    SectionTitle("Pi providers")
                    PiProvidersSettings(pi, onPiInstall, onPiKey)
                }
                SettingsPage.Backup -> BackupSettings()
                SettingsPage.Sync -> SyncSettings()
                SettingsPage.MttySync -> MttySyncSettings()
                SettingsPage.Adb -> AdbSettings()
                SettingsPage.Tunnel -> TunnelSettings()
                SettingsPage.Desktop -> DesktopSettings()
                SettingsPage.Tools -> ToolsSettings()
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
    val p = glassPaletteOf()
    val muted = p.secondary
    val build = remember { BuildInfo(context) }
    ScreenFrame("About", onBack, icon = Icons.Rounded.Info) {
        Column(Modifier.padding(horizontal = Space.lg).scrollFaded().padding(bottom = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(Space.lg))
            // The mark of the app as on the launcher: the black head on an orange disc. It pops in once when the screen opens.
            val reduced = Motion.reduced()
            val pop = remember { androidx.compose.animation.core.Animatable(if (reduced) 1f else 0.6f) }
            val settle = GlassMotion.settle<Float>()
            LaunchedEffect(Unit) { pop.animateTo(1f, settle) }
            Box(
                Modifier.size(120.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value }.clip(androidx.compose.foundation.shape.CircleShape).background(androidx.compose.ui.res.colorResource(R.color.cat_orange)),
                contentAlignment = Alignment.Center,
            ) { LogoHead(58, androidx.compose.ui.res.colorResource(R.color.cat_black)) }
            Text("mtty", Modifier.padding(top = Space.md), style = GlassTokens.title2, color = p.label)
            Text("Version ${build.version} (${build.code})", color = muted)
            // A beta says so, with its commit: a bug report then names the exact code.
            if (BuildConfig.CHANNEL == "beta") Text("Beta build of commit ${build.commit}", color = muted)
            Text(
                "A Linux computer in your pocket, with a chat for AI coding agents.",
                Modifier.padding(top = Space.md, start = Space.lg, end = Space.lg), color = p.label,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(Space.xl))
            GlassGroup(footer = "Agents belong to their makers: Claude Code, Codex, OpenCode, Oh My Pi, pi, Hermes, Cursor, DeepSeek Harness, Antigravity.\nBuilt ${build.date} · ${build.commit} · ${build.size}") {
                row { GlassRow("Source", icon = androidx.compose.material.icons.Icons.Rounded.Code, chevron = true) { links.openUri("https://github.com/spizganed/mtty") } }
                row { GlassRow("Ko-fi", icon = androidx.compose.material.icons.Icons.Rounded.Favorite, chevron = true) { links.openUri("https://ko-fi.com/spizganed") } }
                appUpdateRows()
                row { GlassRow("Changelog", icon = androidx.compose.material.icons.Icons.Rounded.NewReleases, chevron = true) { links.openUri("https://github.com/spizganed/mtty/releases") } }
                row { GlassRow("GNU AGPL v3.0 only", icon = androidx.compose.material.icons.Icons.Rounded.Gavel, detail = "Free and open source. Read the full text.", chevron = true) { links.openUri("https://www.gnu.org/licenses/agpl-3.0.txt") } }
            }
        }
    }
}

/** The pi harness for cloud providers: install pi once, then set a key for each provider. The key stays on the phone, in the pi settings. */
@Composable
private fun PiProvidersSettings(pi: PiProviders?, onInstall: () -> Unit, onKey: (String, String) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var keyFor by remember { mutableStateOf<PiProvider?>(null) }
    GlassGroup(footer = "Add an API key to use the models of a provider in Oh My Pi and pi. Tap a provider to set its key.") {
        when {
            pi == null -> row { GlassRow("Waiting for mttyd", enabled = false) }
            pi.installing -> row { GlassRow("Installing Oh My Pi", detail = pi.line, trailing = { WorkingSpinner() }) }
            !pi.installed -> row { GlassActionRow("Install Oh My Pi", onClick = onInstall) }
            else -> pi.list.forEach { p ->
                row {
                    GlassRow(
                        p.name, copy = false, leading = brandMark(p.name), detail = if (p.hasKey) "Key set" else "No key", onLongClick = if (p.hasKey) ({ onKey(p.id, "") }) else null,
                        trailing = { if (p.hasKey) GlassButton("Remove", icon = androidx.compose.material.icons.Icons.Rounded.Delete) { onKey(p.id, "") } },
                        chevron = true,
                    ) { keyFor = p }
                }
            }
        }
    }
    keyFor?.let { p ->
        var key by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { keyFor = null },
            title = { Text("${p.name} key") },
            text = {
                GlassField(
                    key, { key = it.trim() }, Modifier.fillMaxWidth(),
                    label = { Text("Key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                )
            },
            confirmButton = { GlassAlertButton("Save", main = true, enabled = key.length >= 8) { onKey(p.id, key); keyFor = null } },
            dismissButton = { GlassAlertButton("Cancel") { keyFor = null } },
        )
    }
}

/** The optional Local AI models. Nothing is in the app: a button downloads the model and builds llama.cpp, once. */
/** The Local AI models that run well on a mid-range phone: good answers at a usable speed. */
private val RECOMMENDED_LOCAL = setOf("qwen3.5-4b", "lfm3")

@Composable
private fun LocalAiSettings(
    mttyd: Mttyd,
    local: Map<String, LocalAi>,
    onInstall: (String) -> Unit,
    stats: Map<String, LocalStats>,
    onPoll: () -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    // Live stats: ask mttyd every 2 s while Settings is open.
    LaunchedEffect(Unit) { while (true) { onPoll(); delay(2000) } }
    HuggingFaceSearch(mttyd)
    var removing by remember { mutableStateOf<String?>(null) }
    removing?.let { id ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${local[id]?.name ?: id}?") },
            text = { Text(if (local[id]?.custom == true) "The model file is deleted and the model leaves the list." else "The model file is deleted. You can install it again.") },
            confirmButton = { GlassAlertButton("Remove", destructive = true) { mttyd.localAi.remove(id); removing = null } },
            dismissButton = { GlassAlertButton("Cancel") { removing = null } },
        )
    }
    GlassGroup(header = "Models", footer = "Models that run on this phone, with Oh My Pi. Up to 4B runs well on a mid-range phone. Low-end phones can be too slow for any model. Flagship phones run larger ones.") {
        local.entries.sortedBy { it.key !in RECOMMENDED_LOCAL }.forEach { (id, m) ->
            row {
                val brand = brandOfModel("${m.name} $id")
                val state = when (m.state) {
                    "ready" -> stats[id]?.takeIf { it.running }?.let { "Running" + (if (it.genTps > 0) " · read ${"%.0f".format(it.promptTps)} · write ${"%.1f".format(it.genTps)} tokens/s" else "") } ?: "Installed"
                    "installing" -> m.line
                    "failed" -> "Failed: ${m.line}"
                    else -> "Not installed"
                }
                GlassRow(
                    m.name, copy = false, destructive = false,
                    detail = listOfNotNull(if (id in RECOMMENDED_LOCAL) "Recommended" else null, m.size, state).joinToString(" · "),
                    leading = { if (hasBrandIcon(brand)) BrandIcon(brand!!, glassPaletteOf().secondary, 22.dp) else Icon(Icons.Rounded.Memory, null, Modifier.size(22.dp), tint = glassPaletteOf().secondary) },
                    trailing = {
                        androidx.compose.animation.Crossfade(m.state, animationSpec = GlassMotion.fade(), label = "localState") { st ->
                            when (st) {
                                "ready" -> GlassButton("Remove", icon = androidx.compose.material.icons.Icons.Rounded.Delete) { removing = id }
                                "installing" -> GlassSpinner()
                                else -> GlassButton(if (st == "failed") "Try again" else "Install") { onInstall(id) }
                            }
                        }
                    },
                )
            }
        }
    }
}

/**
 * Search Hugging Face for GGUF models, or paste a link. A result shows its files with their sizes; a tap on a file
 * downloads it and adds it to the list below. A file bigger than half the memory of the phone is marked.
 */
@Composable
private fun HuggingFaceSearch(mttyd: Mttyd) {
    val results by mttyd.hf.results.collectAsState()
    val files by mttyd.hf.files.collectAsState()
    val error by mttyd.hf.error.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(results, files, error) { searching = false }
    DisposableEffect(Unit) { onDispose { mttyd.hf.clear() } }
    SectionTitle("Add from Hugging Face")
    GlassField(
        query, { query = it }, Modifier.fillMaxWidth(),
        placeholder = { Text("Search, or paste a link") }, singleLine = true,
        trailingIcon = {
            androidx.compose.animation.Crossfade(searching, animationSpec = GlassMotion.fade(), label = "hfSearch") { busy ->
                if (busy) GlassSpinner() else GlassIconButton(Icons.Rounded.Search, "Search", { if (query.isNotBlank()) { searching = true; mttyd.hf.search(query) } })
            }
        },
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = {
            if (query.isNotBlank()) { searching = true; mttyd.hf.search(query) }
        }),
    )
    val errorText = rememberKept(error)
    GlassReveal(error != null) { Column { Spacer(Modifier.height(Space.sm)); GlassNote(errorText, error = true) } }
    Spacer(Modifier.height(GlassTokens.gap))
    // The files of a repo and the results swap with a cross fade; the exiting side keeps its own values.
    androidx.compose.animation.Crossfade(files to results, animationSpec = GlassMotion.fade(), label = "hfPage") { (f, results) ->
    if (f != null) GlassGroup(header = f.repo, footer = if (f.files.isEmpty()) "This repo has no GGUF file." else "A Q4 file is the usual pick: small and still good.") {
        row { GlassActionRow("Back to Results") { mttyd.hf.closeFiles() } }
        f.files.forEach { file ->
            val big = f.ram > 0 && file.size > f.ram / 2
            row {
                GlassRow(
                    file.name.substringAfterLast('/'), copy = false, detail = "%.1f GB".format(file.size / 1e9) + if (big) " · too big for this phone" else "",
                    trailing = { Icon(Icons.Rounded.Download, "Download ${file.name}", tint = glassPaletteOf().label) },
                ) { mttyd.hf.add(f.repo, file.name, file.size) }
            }
        }
    } else results?.let { list ->
        GlassGroup(header = "Results", footer = if (list.isEmpty()) "No GGUF model found." else null) {
            list.forEach { res ->
                row {
                    val brand = brandOfModel(res.repo)
                    GlassRow(
                        res.repo.substringAfter('/'), copy = false, detail = "${res.repo.substringBefore('/')} · ${compactCount(res.downloads)} downloads", chevron = true,
                        leading = { if (hasBrandIcon(brand)) BrandIcon(brand!!, glassPaletteOf().secondary, 20.dp) else Icon(Icons.Rounded.Memory, null, Modifier.size(20.dp), tint = glassPaletteOf().secondary) },
                    ) { searching = true; mttyd.hf.listFiles(res.repo) }
                }
            }
        }
    }
    }
}

private fun compactCount(n: Long) = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1e6)
    n >= 1_000 -> "${n / 1000}k"
    else -> "$n"
}

/** One box for the OpenRouter key. It unlocks the free OpenRouter models in Claude Code and the OpenRouter provider in pi. */
@Composable
private fun OpenRouterSettings(hasKey: Boolean, onKey: (String) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var asking by remember { mutableStateOf(false) }
    GlassGroup(footer = "One key for many models, free ones too (openrouter.ai).") {
        row {
            val ink = glassPaletteOf().label
            GlassRow("OpenRouter", copy = false, value = if (hasKey) "Key set" else "No key", leading = if (hasBrandIcon("openrouter")) ({ BrandIcon("openrouter", ink, 24.dp) }) else null)
        }
        row { GlassActionRow(if (hasKey) "Change the Key" else "Add a Key", icon = androidx.compose.material.icons.Icons.Rounded.Key) { asking = true } }
        if (hasKey) row { GlassActionRow("Remove the key", icon = androidx.compose.material.icons.Icons.Rounded.Delete, destructive = true) { onKey("") } }
    }
    if (asking) {
        var key by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("OpenRouter key") },
            text = {
                val clipboard = LocalContext.current.getSystemService(android.content.ClipboardManager::class.java)
                Column {
                    GlassField(
                        key, { key = it.trim() }, Modifier.fillMaxWidth(),
                        label = { Text("Key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    )
                    GlassButton("Paste", Modifier.padding(top = Space.sm), icon = androidx.compose.material.icons.Icons.Rounded.ContentPaste) { key = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty() }
                }
            },
            confirmButton = { GlassAlertButton("Save", main = true, enabled = key.length >= 10) { onKey(key); asking = false } },
            dismissButton = { GlassAlertButton("Cancel") { asking = false } },
        )
    }
}


/** Fades the edge of a scroll area that has more content behind it, so no row ends in a hard cut. */
internal fun Modifier.fadeEdges(state: androidx.compose.foundation.ScrollState, horizontal: Boolean, fade: androidx.compose.ui.unit.Dp = 24.dp): Modifier = this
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
        if (state.value > 0) ramp(0f, px, true)
        if (state.value < state.maxValue) ramp(len - px, len, false)
    }

/** A vertical scroll that fades its edges. */
@Composable
internal fun Modifier.scrollFaded(): Modifier = scrollFaded(rememberScrollState())

/** A vertical scroll with faded edges on a state of the caller. */
@Composable
internal fun Modifier.scrollFaded(state: androidx.compose.foundation.ScrollState): Modifier = fadeEdges(state, false).verticalScroll(state)

/** Backup and restore of everything in the app, as one encrypted file ([Backup]), in a folder that the user picks. */

/** Syncthing in the app's Linux system: install, start and stop, the device ID, and a link to its web page. A stop-gap until mtty has its own sync. */
@Composable
internal fun SyncSettings(embedded: Boolean = false) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val userland = app.userland
    val prefs = remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
    val distro = userland.installed.collectAsState().value
    val scope = rememberCoroutineScope()
    var installedNow by remember { mutableStateOf(userland.syncthingInstalled()) }
    val svcStates by app.services.states.collectAsState()
    val svcReasons by app.services.reasons.collectAsState()
    var wanted by remember { mutableStateOf(prefs.getBoolean("sync", false)) }
    // The switch follows the service: the page of the service and this page show the same thing.
    LaunchedEffect(svcStates["syncthing"]) { wanted = svcStates["syncthing"] == SvcState.Running || svcStates["syncthing"] == SvcState.Starting }
    var id by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var line by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    // While the page is open, ask Syncthing for its ID every 2 s: it answers when it runs.
    LaunchedEffect(wanted, installedNow) {
        while (true) {
            id = if (wanted && installedNow) userland.syncthingId() else null
            kotlinx.coroutines.delay(2000)
        }
    }
    if (distro == null) { GlassNote("Install a Linux system first."); return }
    if (!installedNow) {
        GlassGroup(footer = "Syncthing keeps folders the same on this phone and your computers, with no cloud. About 25 MB.") {
            row {
                GlassActionRow("Install Syncthing", icon = androidx.compose.material.icons.Icons.Rounded.Download, enabled = !busy) {
                    busy = true; failed = false; line = "Installing"
                    scope.launch {
                        val error = userland.installSyncthing { line = it }
                        busy = false; failed = error != null
                        line = error ?: "Installed."
                        installedNow = userland.syncthingInstalled()
                        app.services.refreshFeatures()
                    }
                }
            }
        }
    } else {
        if (!embedded) GlassGroup(footer = "Keeps folders the same on this phone and your computers.") {
            row {
                val runState = when {
                    svcStates["syncthing"] == SvcState.Failed -> svcReasons["syncthing"] ?: "Failed. The log on its page says why."
                    id != null -> "Running"
                    wanted -> "Starting"
                    else -> "Stopped"
                }
                GlassToggleRow("Run Syncthing", runState, wanted, icon = androidx.compose.material.icons.Icons.Rounded.Sync) { on ->
                    wanted = on
                    prefs.edit().putBoolean("sync", on).apply()
                    if (on) app.services.start("syncthing") else app.services.stop("syncthing")
                }
            }
        }
        MobileDataRow()
        if (id != null) {
            val api = remember(distro) { SyncApi(java.io.File(userland.root(distro), "root/.config/syncthing/config.xml")) }
            SyncPanel(api)
            // The page of the service has Open in Browser already.
            if (!embedded) GlassGroup(footer = "The full settings of Syncthing, in the browser.") {
                row { GlassActionRow("Open Web Page", icon = androidx.compose.material.icons.Icons.Rounded.OpenInBrowser) { openLink(context, "http://127.0.0.1:$SYNC_PORT") } }
            }
        } else if (wanted) GlassNote("Connecting to Syncthing.")
        else GlassNote("Start Syncthing to see its folders and computers.")
    }
    line?.let { GlassNote(it, error = failed) }
}

/** A setting with a title, one line about it, and a switch. The whole row toggles. */
@Composable
internal fun SwitchRow(title: String, summary: String, on: Boolean, busy: Boolean = false, change: (Boolean) -> Unit) {
    GlassToggleRow(title, summary, on, busy, onChange = change)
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
    LaunchedEffect(wanted, installedNow) {
        while (true) {
            status = if (wanted && installedNow) userland.tailscaleStatus() else null
            if (status?.state == "Running") loginUrl = null
            kotlinx.coroutines.delay(3000)
        }
    }
    val I = androidx.compose.material.icons.Icons.Rounded
    if (distro == null) { GlassNote("Install a Linux system first."); return }
    if (!installedNow) {
        GlassGroup(footer = "Tailscale puts the Linux system on your tailnet: your other devices reach it, and it reaches them. About 30 MB.") {
            row {
                GlassActionRow("Install Tailscale", icon = I.Download, enabled = !busy) {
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
        line?.let { GlassNote(it, error = failed) }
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
    if (embedded) GlassNote(proxyNote)
    else GlassGroup(footer = proxyNote) {
        row {
            GlassToggleRow("Run Tailscale", runState, wanted, icon = I.VpnLock) { on ->
                wanted = on
                if (on) app.services.start(tsId) else { userland.stopTailscaleLogin(); app.services.stop(tsId) }
            }
        }
        row {
            GlassToggleRow("Start with the app", "Tailscale starts each time mtty starts.", autoStart, icon = I.RocketLaunch) { on ->
                autoStart = on
                prefs.edit().putBoolean("ts", on).apply()
                app.services.refreshFeatures()
            }
        }
    }
    if (wanted && status?.state == "NeedsLogin") GlassGroup(header = "Sign In", footer = "Open the link, sign in, and approve this device.") {
        val url = loginUrl
        if (url == null) row {
            GlassActionRow("Sign In", icon = I.Login) {
                failed = false; line = "Waiting for the sign-in link"
                scope.launch {
                    val error = userland.tailscaleLogin { loginUrl = it; line = null }
                    if (error != null) { failed = true; line = error }
                }
            }
        } else {
            row { GlassActionRow("Sign In", icon = I.OpenInBrowser) { openLink(context, url) } }
            row { GlassRow("Copy the Link", icon = I.ContentCopy, detail = url) { copy("Sign-in link", url) } }
        }
    }
    status?.takeIf { it.state == "Running" }?.let { st ->
        GlassGroup(header = "This Device", footer = "A tap copies.") {
            st.name?.let { n -> row { GlassRow("Name", icon = I.Badge, detail = n, copy = false) { copy("Name", n) } } }
            st.ip?.let { ip -> row { GlassRow("Address", icon = I.Lan, value = ip, copy = false) { copy("Address", ip) } } }
        }
        val host = st.name?.substringBefore('.') ?: BuildConfig.TS_HOSTNAME
        GlassGroup(header = "SSH", footer = "Your other devices on the tailnet log in with no password.") {
            row {
                GlassToggleRow("Tailscale SSH", if (st.ssh) "On" else "Off", st.ssh, busy = sshBusy, icon = I.Terminal) { on ->
                    sshBusy = true
                    scope.launch {
                        userland.tailscaleSsh(on)?.let { failed = true; line = it }
                        status = userland.tailscaleStatus()
                        sshBusy = false
                    }
                }
            }
            row {
                GlassToggleRow("Turn on at start", "SSH is on each time Tailscale starts with the app.", sshAuto, icon = I.RocketLaunch) { on ->
                    sshAuto = on
                    prefs.edit().putBoolean("ts.ssh", on).apply()
                }
            }
            row { GlassRow("Copy the SSH Command", icon = I.ContentCopy, detail = "ssh root@$host") { copy("SSH command", "ssh root@$host") } }
        }
    }
    line?.let { GlassNote(it, error = failed) }
}
