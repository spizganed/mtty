package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.Swipe
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import android.content.Context
import android.content.Intent
import java.io.File
import java.util.Locale
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Refresh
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.AccountTree
import android.os.Build
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Adb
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
enum class Screen(val depth: Int) { Glass(1), Main(2), Viewer(3), Keys(4), Services(4) }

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
private fun NotificationSettings(launch: LaunchPrefs) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val nm = remember { context.getSystemService(android.app.NotificationManager::class.java) }
    val bubblesOn by launch.bubbles.collectAsState()
    // Permissions & access writes the same pref on its own.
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
    UiGroup {
        row {
            UiRow("Notifications", icon = I.Notifications, value = if (notify) "Allowed" else "Blocked", destructive = !notify,
                detail = null, chevron = true, detailLines = 1) { openSystem(false) }
        }
    }
    UiGroup(header = "Bubbles") {
        row { UiToggleRow("Chat bubbles", null, bubblesOn, icon = UiIcons.Chat) { launch.setBubbles(it); if (it && !allowed) openSystem(true) } }
        if (bubblesOn && !allowed) row { UiActionRow("Allow Bubbles in Android", icon = androidx.compose.material.icons.Icons.AutoMirrored.Rounded.OpenInNew) { openSystem(true) } }
    }
}

private val STEP_LIMITS = listOf(0 to "Off", 50 to "50", 100 to "100", 200 to "200")
private val SUBAGENT_TIMEOUTS = listOf(0 to "Off", 2 to "2 min", 5 to "5 min", 10 to "10 min")

/** The rules that mttyd keeps for every chat: the protected folders, the file checkpoints and the step limit. */
@Composable
private fun SafetyPage(mttyd: Mttyd) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    var timeoutMins by remember { mutableStateOf(prefs.getInt("subagent_perm_timeout_mins", 0)) }
    val selectedTimeout = SUBAGENT_TIMEOUTS.firstOrNull { it.first == timeoutMins }?.second ?: "Off"
    val rewindPrefs by mttyd.rewind.prefs.collectAsState()
    LaunchedEffect(Unit) { mttyd.rewind.askPrefs() }
    UiGroup {
        rewindPrefs?.let { now ->
            row { UiToggleRow("Protect other folders", null, now.guard, icon = UiIcons.Lock, info = "In new chats the agent can change its own project, but not your other folders or phone storage. It stops accidents, not a program that tries to get out.") { mttyd.rewind.setGuard(it) } }
            row { UiToggleRow("File checkpoints", null, now.checkpoints, icon = UiIcons.Rewind, info = "mtty keeps copies of your files during a chat, so a rewind can bring them back. It works only in git folders, and copies stay for 14 days.") { mttyd.rewind.setCheckpoints(it) } }
            row {
                UiChoiceRow("Step limit", UiIcons.Clock, STEP_LIMITS.map { it.second }, STEP_LIMITS.firstOrNull { it.first == now.stepLimit }?.second,
                    detail = "Not in terminal chats.".takeIf { now.stepLimit > 0 }) { label -> mttyd.rewind.setStepLimit(STEP_LIMITS.first { it.second == label }.first) }
            }
        }
        row {
            UiChoiceRow("Auto-deny subagent requests", UiIcons.Clock, SUBAGENT_TIMEOUTS.map { it.second }, selectedTimeout, detail = null) { label ->
                val mins = SUBAGENT_TIMEOUTS.firstOrNull { it.second == label }?.first ?: 0
                timeoutMins = mins
                prefs.edit().putInt("subagent_perm_timeout_mins", mins).apply()
                mttyd.setSubagentTimeout(mins)
            }
        }
    }
}

/** The pages of Settings. The first page lists the main ones; the others open from a page. A name is also a start page ([SettingsScreen]). */
private enum class SettingsPage(val title: String, val icon: ImageVector) {
    Appearance("Look", UiIcons.Look), Navigation("Navigation", Icons.Rounded.Swipe), Agents("Agents", UiIcons.Helper), AgentTools("Agent tools", Icons.Rounded.Extension), Voice("Voice", UiIcons.Voice),
    Alerts("Alerts", Icons.Rounded.Notifications), Schedules("Scheduled chats", UiIcons.Clock),
    Browser("mtty Remote", UiIcons.Laptop), Servers("Servers", UiIcons.Servers), Tunnel("Tunnels", UiIcons.Tunnel), Hermes("Hermes gateway", UiIcons.Chats),
    Files("Files", UiIcons.Folder), Space("Cleanup", Icons.Rounded.DeleteSweep), Backup("Backup", Icons.Rounded.Save), Keys("Keys", Icons.Rounded.Key),
    Permissions("Permissions & access", UiIcons.Lock), Safety("Safety", UiIcons.Ask), LinuxTools("Linux & Terminal", UiIcons.Terminal),
    Updates("Update mtty", Icons.Rounded.Update), SelfCheck("Check & logs", Icons.Rounded.CheckCircle), About("About", UiIcons.Info),

    Windows("Terminal", UiIcons.Terminal), Desktop("KDE Plasma", UiIcons.Desktop), Linux("Update Ubuntu", UiIcons.Layers),
    Adb("Always-on ADB", Icons.Rounded.Adb), Pp("agentADB", Icons.Rounded.TouchApp), Tools("Android builds", UiIcons.Tools),
    Claude("Claude Code accounts", Icons.Rounded.Key), OpenCode("OpenCode accounts", Icons.Rounded.Key), AllAccounts("Accounts", Icons.Rounded.Key),
    Agent("Agent", UiIcons.Helper), Models("Models", Icons.Rounded.AutoAwesome), Skills("Skills", Icons.Rounded.AutoAwesome), Skill("Skill", Icons.Rounded.AutoAwesome),
    Mcp("MCP servers", UiIcons.Servers), McpServer("MCP server", UiIcons.Servers), AgentConfig("CLI settings", UiIcons.Settings),
    Hub("MCP & Skills", Icons.Rounded.Extension), HubServer("MCP server", UiIcons.Servers), HubServerEdit("MCP server", UiIcons.Servers), HubSkill("Skill", Icons.Rounded.AutoAwesome), HubSkillAdd("Add skill", Icons.Rounded.AutoAwesome),
    OldBackup("Old backup", Icons.Rounded.Save), Guide("Setup guide", Icons.Rounded.Checklist), ChildLimit("Child process limit", Icons.Rounded.AccountTree),
    ErrorLogs("Logs", Icons.Rounded.Description),
}

/** Pages with a name of the user as title: it stays as it is written. */
private val NAMED_PAGES = setOf(SettingsPage.Skill, SettingsPage.McpServer, SettingsPage.HubServer, SettingsPage.HubServerEdit, SettingsPage.HubSkill)

/** One row of a list of settings, which the search finds too. [words]: what else a person may type for it, also its old names. */
private class SettingsEntry(val title: String, val detail: String?, val page: SettingsPage, val words: String, val value: String? = null, val open: () -> Unit)

/** Starts a hung mttyd again. The sessions stay: they live in tmux and the PTY host, not in mttyd. */
@Composable
private fun RestartMttydRow() {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as App
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var state by remember { mutableStateOf<String?>(null) }
    var log by remember { mutableStateOf<List<String>?>(null) }
    fun restart() {
        if (state == RESTARTING) return
        state = RESTARTING; log = null
        scope.launch {
            val token = app.userland.restartMttyd()
            if (token != null) app.mttyd.open(token)
            else log = withContext(Dispatchers.IO) { Logs.redact(tailOf(Logs.file(app, "mttyd.log"))).lines().takeLast(ENGINE_LOG_LINES) }
            state = if (token != null) "Done" else null
        }
    }
    val failed = log
    if (failed != null) UiFailedRow("Engine Log", failed, again = "Restart") { restart() }
    else UiRow("Restart engine", detail = null, icon = Icons.Rounded.Refresh, value = state, detailLines = 1) { restart() }
}

private const val RESTARTING = "Restarting…"
private const val ENGINE_LOG_LINES = 200

/** The confirm of "Quit mtty" (Settings): Cancel first, then the destructive Quit. */
@Composable
internal fun QuitDialog(onDismiss: () -> Unit) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as App
    UiAlert(
        onDismiss = onDismiss,
        title = { Text("Quit mtty?") },
        text = { Text("Ends all chats, servers, and Ubuntu.") },
        confirm = { UiAlertButton("Quit", destructive = true) { onDismiss(); LinkService.quit(app) } },
        dismiss = { UiAlertButton("Cancel", main = true, onClick = onDismiss) },
    )
}

/** The small button at the top of Settings that opens the Ko-fi page. */
@Composable
private fun DonateButton() {
    val context = LocalContext.current
    val ink = buttonColors(ButtonKind.Plain).second
    Row(
        Modifier.minimumInteractiveComponentSize().pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.smallButton).uiButtonSurface(ButtonKind.Plain)
            .clickable(role = Role.Button) { openLink(context, "https://ko-fi.com/spizganed") }.padding(horizontal = UiTokens.gap),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        BrandIcon("kofi", ink, UiTokens.toolIcon)
        Text("Donate", style = UiTokens.footnote.copy(fontWeight = FontWeight.SemiBold), color = ink)
    }
}

/** Settings: one flat list of pages in groups, with a search. A tap opens the page; Back goes to the list. */
@Composable
fun SettingsScreen(
    mttyd: Mttyd,
    startPage: String?,
    launch: LaunchPrefs,
    shells: List<String>,
    models: Map<String, Models>,
    hidden: Map<String, Set<String>>,
    onToggle: (String, String) -> Unit,
    onKeys: () -> Unit,
    onBack: () -> Unit,
    listScroll: androidx.compose.foundation.ScrollState = rememberScrollState(),
    onMenu: (() -> Unit)? = null,
    bottomBarHeight: androidx.compose.ui.unit.Dp = 0.dp,
    onSubpageChange: (Boolean) -> Unit = {},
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
    LaunchedEffect(page != null) { onSubpageChange(page != null) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onSubpageChange(false) } }
    LaunchedEffect(startPage) { if (startPage != null) { pageOf(startPage)?.let { page = it; from = emptyList(); external = true; pageScrolls.clear() }; onStartUsed() } }
    var forward by remember { mutableStateOf(true) }
    // The agent whose page shows (SettingsPage.Agent).
    var agentId by rememberSaveable { mutableStateOf<String?>(null) }
    var skillPath by rememberSaveable { mutableStateOf<String?>(null) } // the SKILL.md of the Skill page
    var mcpName by rememberSaveable { mutableStateOf("") } // the MCP server of the McpServer page; "" adds one
    var hubOf by rememberSaveable { mutableStateOf("") } // the server (HubServer.of, with mcpName) or the skill (its path) of the hub pages; "" adds one
    var hubFolder by rememberSaveable { mutableStateOf<String?>(null) } // the folder of a skill to add
    var hubBrowsing by remember { mutableStateOf(false) }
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
    fun go(to: SettingsPage) { val here = page; if (here == null) { forward = true; page = to } else openFrom(here, to) }
    val pageBack = rememberBackPreview(page != null, page) { back() }
    val reduced = Motion.reduced()
    val claudeAccounts by mttyd.accountSetup.claudeAccounts.collectAsState()
    val agents by mttyd.agentSetup.agents.collectAsState()
    LaunchedEffect(Unit) { mttyd.agentSetup.refreshAgents(); mttyd.accountSetup.refreshClaude() }
    var query by rememberSaveable { mutableStateOf("") }
    val app = LocalContext.current.applicationContext as App
    val system = app.userland.installed.collectAsState().value
    val lastBackup = remember(page) { app.getSharedPreferences("mtty", Context.MODE_PRIVATE).getLong("phoneBackup.last", 0L) }
    fun entry(to: SettingsPage, words: String, detail: String? = null, value: String? = null) = SettingsEntry(to.title, detail, to, words, value) { go(to) }
    // The first page, group by group. The search reads the same lists.
    val groups = listOf(
        listOf(
            entry(SettingsPage.Appearance, "appearance theme dark oled black light accent motion animation calm simple detailed effort bubbles colours changed files diff chat speed text size scale replies steps thinking", value = AppTheme.mode.label),
            entry(SettingsPage.Navigation, "bottom bar hold menu button swipe title chat strip change chats tabs"),
            entry(SettingsPage.Agents, "agents & accounts and claude codex opencode pi hermes antigravity cursor grok deepseek account key login sign in model skills mcp helper update install", value = agents.count { it.installed }.takeIf { it > 0 }?.toString()),
            entry(SettingsPage.AgentTools, "mcp phone tools prompt notes clipboard location delegate quick reactions project icons agentadb"),
            entry(SettingsPage.Voice, "doosha parakeet speech microphone dictate speak volume pause noise model"),
            entry(SettingsPage.Alerts, "alerts & bubbles and chats notifications sound bubble"),
            entry(SettingsPage.Schedules, "cron daily timer repeat chats"),
        ),
        listOf(
            entry(SettingsPage.Browser, "mtty on your pc remote access web page browser computer laptop windows mac linux pair code device", "Use mtty in a browser"),
            entry(SettingsPage.Servers, "service web port autostart remote access"),
            entry(SettingsPage.Tunnel, "remote access tailscale wireguard vpn ssh cloudflare", "Tailscale"),
            entry(SettingsPage.Hermes, "telegram discord chat apps remote access server", "Hermes in chat apps"),
        ),
        listOf(
            entry(SettingsPage.Files, "files & storage open in files projects notes linux system folder"),
            entry(SettingsPage.Space, "free up space files & storage cache clean delete disk memory"),
            entry(SettingsPage.Backup, "backup and restore export import cloud nightly google drive password", value = if (lastBackup > 0) backupTime(lastBackup) else "Never"),
            entry(SettingsPage.Keys, "api key token secret ssh signing git github vault password credentials"),
        ),
        listOf(
            entry(SettingsPage.Permissions, "phone access permission battery background storage local network install apps notifications"),
            entry(SettingsPage.Safety, "limits guard protect chats", "Limits for agents"),
            entry(SettingsPage.LinuxTools, "developer advanced"),
        ),
        listOf(
            entry(SettingsPage.Updates, "version channel beta stable release notes changelog new", value = BuildConfig.VERSION_NAME),
            entry(SettingsPage.Linux, "ubuntu linux system distro packages apt upgrade", value = system?.label?.substringAfter(' ', "")?.ifEmpty { null }),
            entry(SettingsPage.SelfCheck, "troubleshooting check mtty doctor health test repair broken slow problem advanced"),
            entry(SettingsPage.About, "version license source github agpl"),
        ),
    )
    val linuxEntries = listOf(
        entry(SettingsPage.Windows, "shell keys row tray fish bash zsh keyboard text size font zoom cursor blink scrollback scroll-back history lines bell vibrate keep screen on awake"),
        entry(SettingsPage.Desktop, "linux desktop environment window menu shortcut scale resolution"),
        entry(SettingsPage.Adb, "debug wireless agentadb pp advanced developer"),
        entry(SettingsPage.Pp, "pp adb tap virtual display app test limits allow advanced developer"),
        entry(SettingsPage.Tools, "android app builds developer tools sdk module gradle jdk build advanced"),
    )
    // Single settings on a page: only the search lists them.
    fun inside(page: SettingsPage, title: String, words: String) = SettingsEntry(title, "In ${page.title}", page, words) { go(page) }
    val inlineEntries = listOf(
        inside(SettingsPage.Appearance, "Review changes", "keep undo accept reject diff hunk changed files"),
        inside(SettingsPage.Safety, "Protect other folders", "guard safety delete protect sandbox project"),
        inside(SettingsPage.Safety, "File checkpoints", "undo rewind restore files git"),
        inside(SettingsPage.Safety, "Step limit", "pause after many steps limit stop turn tool calls"),
        inside(SettingsPage.Safety, "Auto-deny subagent requests", "auto-deny waiting subagents timeout permission"),
        entry(SettingsPage.Hub, "mcp servers skills all agents sync share", "In ${SettingsPage.Agents.title}"),
        inside(SettingsPage.AgentTools, "Quick reactions", "emoji react short"),
        inside(SettingsPage.AgentTools, "Offer project icons", "agents offer project icons logo picture"),
        inside(SettingsPage.LinuxTools, "Linux sound", "audio play music"),
        inside(SettingsPage.Alerts, "Chat bubbles", "bubble floating"),
        inside(SettingsPage.Permissions, "Phone storage", "sdcard all files access"),
        entry(SettingsPage.ChildLimit, "phantom process android stops agents background", "In ${SettingsPage.Permissions.title}"),
        entry(SettingsPage.Guide, "first start help", "In ${SettingsPage.Permissions.title}"),
        inside(SettingsPage.Space, "Auto clean", "temp files tmp"),
        inside(SettingsPage.Updates, "Update channel", "beta stable"),
        entry(SettingsPage.ErrorLogs, "errors & logs errors and logs crash bug report problem advanced", "In ${SettingsPage.SelfCheck.title}"),
        inside(SettingsPage.SelfCheck, "App log files", "files folder logs"),
        inside(SettingsPage.SelfCheck, "Restart engine", "restart the engine mttyd hung advanced"),
        inside(SettingsPage.SelfCheck, "Quit mtty", "exit stop close app advanced"),
    )
    val entryGroup: @Composable (List<SettingsEntry>) -> Unit = { list ->
        UiGroup { list.forEach { e -> row {
            val ubuntu = e.page == SettingsPage.Linux
            UiRow(
                e.title, e.detail, icon = e.page.icon.takeIf { !ubuntu }, value = e.value, chevron = true, detailLines = 1, copy = "mtty" !in e.title, onClick = e.open,
                leading = if (ubuntu) ({ BrandIcon("ubuntu", uiPaletteOf().secondary, 22.dp) }) else null,
            )
        } } }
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
    else if (shown == SettingsPage.Servers) ServicesScreen(app.services, onBack = { back() })
    else if (shown == SettingsPage.About) AboutScreen { back() }
    else if (shown == SettingsPage.Keys) KeysPage(mttyd, pageScrolls.getOrPut(shown) { androidx.compose.foundation.ScrollState(0) }) { back() }
    else ScreenFrame(when (shown) {
        SettingsPage.Agent -> agents.firstOrNull { it.id == agentId }?.name ?: "Agent"
        SettingsPage.Skills -> "${agents.firstOrNull { it.id == agentId }?.name ?: "Agent"} Skills"
        SettingsPage.Skill -> skillName ?: "Skill"
        SettingsPage.Mcp -> "${agents.firstOrNull { it.id == agentId }?.name ?: "Agent"} MCP"
        SettingsPage.McpServer, SettingsPage.HubServer, SettingsPage.HubServerEdit -> mcpName.ifEmpty { "Add Server" }
        SettingsPage.HubSkill -> hubSkillName(mttyd, hubOf) ?: "Skill"
        SettingsPage.AgentConfig -> "${agents.firstOrNull { it.id == agentId }?.name ?: "Agent"} Settings"
        else -> shown?.title ?: "Settings"
    }, { if (shown != null) back() else onBack() }, action = if (shown == null) ({ DonateButton() }) else null, icon = shown?.icon ?: UiIcons.Settings, menu = onMenu.takeIf { shown == null },
        copy = shown !in NAMED_PAGES, fade = shown != SettingsPage.Appearance) { // a skill or server name stays as it is written
        if (shown == SettingsPage.Appearance) LookPage(mttyd, pageScrolls.getOrPut(shown) { androidx.compose.foundation.ScrollState(0) })
        else Column(Modifier.padding(horizontal = UiTokens.margin).scrollFaded(if (shown == null) listScroll else pageScrolls.getOrPut(shown) { androidx.compose.foundation.ScrollState(0) }).padding(bottom = Space.xxl + if (shown == null) bottomBarHeight else 0.dp)) {
            when (shown) {
                null -> {
                    UiSearchField(query, { query = it }, Modifier.padding(top = 8.dp, bottom = UiTokens.gap), placeholder = "Search settings")
                    val found = query.trim().takeIf { it.isNotEmpty() }?.let { q -> (groups.flatten() + linuxEntries + inlineEntries).filter { e -> listOfNotNull(e.title, e.detail, e.words).any { it.contains(q, ignoreCase = true) } } }
                    if (found != null) {
                        if (found.isEmpty()) UiNote("No matches.")
                        else entryGroup(found)
                    } else groups.forEach { entryGroup(it) }
                }
                SettingsPage.Navigation -> NavigationSettings()
                SettingsPage.Safety -> SafetyPage(mttyd)
                SettingsPage.LinuxTools -> {
                    entryGroup(linuxEntries)
                    UiGroup { row { LinuxSoundRow() } }
                }
                SettingsPage.Files -> {
                    var missing by remember { mutableStateOf(false) }
                    UiGroup(header = "Open in the Files App", footer = if (missing) "No Files app found." else null) {
                        row { UiRow("Projects & notes", icon = Icons.Rounded.Home, chevron = true) { missing = !openSystemFiles(app, "home") } }
                        row { UiRow("Ubuntu", icon = UiIcons.Layers, chevron = true) { missing = !openSystemFiles(app, "linux") } }
                    }
                }
                SettingsPage.Space -> StorageSpace(mttyd)
                SettingsPage.Appearance -> Unit // LookPage has its own scroll
                SettingsPage.Voice -> VoiceSettings()
                SettingsPage.AllAccounts -> {
                    // Every login in one place. A section shows only when its tool is installed.
                    val installedAgents = agents.filter { it.installed }.map { it.id }.toSet()
                    // A hub, as the chat dialog: one row for each agent or service with its mark and its state; a tap opens its page.
                    val ink = uiPaletteOf().label
                    fun mark(b: String): (@Composable () -> Unit)? = if (hasBrandIcon(b)) ({ BrandIcon(b, ink, 24.dp) }) else null
                    val claudeRow = "claude" in installedAgents || agents.isEmpty()
                    if (claudeRow || "opencode" in installedAgents) UiGroup(header = "Agents") {
                        if (claudeRow) row {
                            val on = claudeAccounts.count { it.signedIn }
                            UiRow("Claude Code", copy = false, leading = mark("claude"), chevron = true,
                                detail = if (claudeAccounts.isEmpty()) "No account yet" else "$on of ${claudeAccounts.size} accounts signed in", detailLines = 1) { openFrom(SettingsPage.AllAccounts, SettingsPage.Claude) }
                        }
                        if ("opencode" in installedAgents) row {
                            UiRow("OpenCode", copy = false, leading = mark("opencode"), chevron = true, detail = null, detailLines = 1) { openFrom(SettingsPage.AllAccounts, SettingsPage.OpenCode) }
                        }
                    }
                }
                SettingsPage.Agents -> {
                    AgentsPanel(mttyd, agents, onHub = { openFrom(SettingsPage.Agents, SettingsPage.Hub) }) { a -> agentId = a.id; openFrom(SettingsPage.Agents, SettingsPage.Agent) }
                }
                SettingsPage.AgentTools -> AgentToolsPage(mttyd) { openFrom(SettingsPage.AgentTools, SettingsPage.Pp) }
                SettingsPage.Agent -> agents.firstOrNull { it.id == agentId }?.let { a ->
                    AgentPage(
                        mttyd, a,
                        onAccounts = when (a.id) {
                            "claude" -> { { openFrom(SettingsPage.Agent, SettingsPage.Claude) } }
                            "opencode" -> { { openFrom(SettingsPage.Agent, SettingsPage.OpenCode) } }
                            else -> null
                        },
                        onModels = { modelsOf = a.id; openFrom(SettingsPage.Agent, SettingsPage.Models) },
                        onSkills = { openFrom(SettingsPage.Agent, SettingsPage.Skills) },
                        onMcp = { openFrom(SettingsPage.Agent, SettingsPage.Mcp) },
                        onConfig = { openFrom(SettingsPage.Agent, SettingsPage.AgentConfig) },
                        onRemoved = { back() },
                    )
                }
                SettingsPage.Skills -> agentId?.let { id -> SkillsPage(mttyd, id) { k -> skillPath = k.path; openFrom(SettingsPage.Skills, SettingsPage.Skill) } }
                SettingsPage.Skill -> { val id = agentId; val path = skillPath; if (id != null && path != null) SkillPage(mttyd, id, path, onRemoved = { back() }) }
                SettingsPage.Mcp -> agentId?.let { id -> McpListPage(mttyd, id) { n -> mcpName = n; openFrom(SettingsPage.Mcp, SettingsPage.McpServer) } }
                SettingsPage.McpServer -> agentId?.let { id -> McpEditPage(mttyd, id, mcpName) { back() } }
                SettingsPage.Hub -> HubPage(
                    mttyd,
                    onServer = { s -> mcpName = s?.server?.name.orEmpty(); hubOf = s?.of.orEmpty(); openFrom(SettingsPage.Hub, if (s == null) SettingsPage.HubServerEdit else SettingsPage.HubServer) },
                    onSkill = { k -> hubFolder = null; hubOf = k?.skill?.path.orEmpty(); openFrom(SettingsPage.Hub, if (k == null) SettingsPage.HubSkillAdd else SettingsPage.HubSkill) },
                )
                SettingsPage.HubServer -> HubServerPage(mttyd, mcpName, hubOf, onEdit = { of -> hubOf = of; openFrom(SettingsPage.HubServer, SettingsPage.HubServerEdit) }) { back() }
                SettingsPage.HubServerEdit -> HubServerEditPage(mttyd, mcpName, hubOf) { n -> if (mcpName.isNotEmpty() && n != null) mcpName = n; back() }
                SettingsPage.HubSkill -> HubSkillPage(mttyd, hubOf) { back() }
                SettingsPage.HubSkillAdd -> HubSkillAddPage(mttyd, hubFolder, onBrowse = { hubBrowsing = true }) { back() }
                SettingsPage.AgentConfig -> agentId?.let { id -> AgentConfigPage(mttyd, id) }
                SettingsPage.Claude -> ClaudeAccountsPanel(mttyd, claudeAccounts)
                SettingsPage.OpenCode -> OpenCodeAccounts(mttyd)
                SettingsPage.Windows -> TerminalSettings(launch, shells, onKeys)
                SettingsPage.Alerts -> NotificationSettings(launch)
                SettingsPage.Schedules -> SchedulesSettings(mttyd)
                SettingsPage.Linux -> UbuntuPage(mttyd)
                SettingsPage.Permissions -> {
                    // Step 1 of the first-start guide shows the same items.
                    KeepAliveItems(childRow = false)
                    val off = childLimitOff(androidx.compose.ui.platform.LocalContext.current)
                    if (Build.VERSION.SDK_INT >= 31) {
                        UiGroup { row { UiRow("Child process limit", icon = androidx.compose.material.icons.Icons.Rounded.AccountTree, value = if (off) "Off" else "On", chevron = true) { openFrom(SettingsPage.Permissions, SettingsPage.ChildLimit) } } }
                    }
                    UiGroup {
                        row { UiRow("Setup guide", icon = Icons.Rounded.Checklist, chevron = true) { openFrom(SettingsPage.Permissions, SettingsPage.Guide) } }
                    }
                }
                SettingsPage.ChildLimit -> ChildLimitPanel()
                SettingsPage.Guide -> Unit // FirstStartGuide draws its own frame
                SettingsPage.Models -> {
                    // A chat-only agent writes its list when its first chat starts: ask again when the page opens.
                    LaunchedEffect(Unit) { mttyd.harness.value.forEach { mttyd.send("models", "harness" to it) } }
                    var open by remember { mutableStateOf(modelsOf?.let(::modelSources).orEmpty().take(1).toSet()) } // the list of one agent shows at once
                    val listed = models.filter { (h, m) -> m.list.isNotEmpty() && !h.startsWith("claude_") && modelsOf.let { it == null || h in modelSources(it) } }
                    if (listed.isEmpty()) UiNote("No models yet. Start a chat first.")
                    listed.forEach { (harness, m) ->
                        ModelsGroup(harness, m, hidden[harness].orEmpty(), harness in open, { open = if (harness in open) open - harness else open + harness }) { onToggle(harness, it) }
                    }
                }
                SettingsPage.Backup -> PhoneBackupPage { openFrom(SettingsPage.Backup, SettingsPage.OldBackup) }
                SettingsPage.OldBackup -> BackupSettings()
                SettingsPage.Pp -> PpSettings { openFrom(SettingsPage.Pp, SettingsPage.Adb) }
                SettingsPage.Adb -> AdbSettings()
                SettingsPage.Tunnel -> TunnelsPage()
                SettingsPage.Hermes -> HermesPage(mttyd) { agentId = "hermes"; openFrom(SettingsPage.Hermes, SettingsPage.Agent) }
                SettingsPage.Browser -> BrowserSettings(mttyd)
                SettingsPage.Desktop -> DesktopSettings()
                SettingsPage.Tools -> ToolsSettings()
                SettingsPage.Updates -> UpdatesPage()
                SettingsPage.SelfCheck -> {
                    SelfCheckPage(mttyd) { to -> pageOf(to)?.let { openFrom(SettingsPage.SelfCheck, it) } }
                    var missing by remember { mutableStateOf(false) }
                    UiGroup(header = "Logs", footer = if (missing) "No Files app found." else null) {
                        row { UiRow("Logs", icon = SettingsPage.ErrorLogs.icon, chevron = true) { openFrom(SettingsPage.SelfCheck, SettingsPage.ErrorLogs) } }
                        row { UiRow("App log files", icon = UiIcons.Folder, chevron = true) { missing = !openSystemFiles(app, "logs") } }
                    }
                    var askQuit by remember { mutableStateOf(false) }
                    if (askQuit) QuitDialog { askQuit = false }
                    UiGroup {
                        row { RestartMttydRow() }
                        row { UiRow("Quit mtty", icon = UiIcons.Quit, destructive = true) { askQuit = true } }
                    }
                }
                SettingsPage.ErrorLogs, SettingsPage.Servers, SettingsPage.About, SettingsPage.Keys -> Unit // they draw their own frame
            }
        }
    }
    // Over the page, not in it: the page scrolls.
    UiCover(shown == SettingsPage.HubSkillAdd && hubBrowsing, "Choose Folder", onDismiss = { hubBrowsing = false }) { FolderBrowser(hubFolder ?: "/root", { hubFolder = it; hubBrowsing = false }) }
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

/** What mtty is, its version, the source and the licenses. */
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
            // The mark of the app as on the launcher. It pops in once when the screen opens.
            val reduced = Motion.reduced()
            val pop = remember { androidx.compose.animation.core.Animatable(if (reduced) 1f else 0.6f) }
            val settle = UiMotion.settle<Float>()
            LaunchedEffect(Unit) { pop.animateTo(1f, settle) }
            Box(
                Modifier.size(200.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value },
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
                row { UiRow("Licenses", icon = androidx.compose.material.icons.Icons.Rounded.Description, chevron = true) { licenses = true } }
                row { UiRow("GNU AGPL v3.0 only", icon = androidx.compose.material.icons.Icons.Rounded.Gavel, chevron = true) { links.openUri("https://www.gnu.org/licenses/agpl-3.0.txt") } }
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
internal fun TailscaleSettings() {
    val context = LocalContext.current
    val userland = remember { (context.applicationContext as App).userland }
    val prefs = remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
    val distro = userland.installed.collectAsState().value
    val scope = rememberCoroutineScope()
    var installedNow by remember { mutableStateOf(userland.tailscaleInstalled()) }
    var installLog by remember { mutableStateOf(emptyList<String>()) }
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
    if (distro == null) { UiNote("Install Ubuntu first."); return }
    if (!installedNow) {
        fun install() {
            busy = true; failed = false; line = "Installing…"; installLog = emptyList()
            scope.launch {
                val error = userland.installTailscale { line = it; installLog = installLog + it }
                busy = false; failed = error != null
                line = null; installLog = logOf(error, installLog)
                installedNow = userland.tailscaleInstalled()
                app.services.refreshFeatures()
            }
        }
        UiGroup {
            row {
                if (busy) UiRow("Install Tailscale", line, icon = I.Download, detailLines = 1, trailing = { UiSpinner() })
                else if (failed) UiFailedRow("Tailscale Install Log", installLog, again = "Install") { install() }
                else UiActionRow("Install Tailscale", icon = I.Download) { install() }
            }
        }
        return
    }
    val runState = when {
        svc == SvcState.Failed -> svcReasons[tsId] ?: "Failed"
        !wanted -> "Stopped"
        status == null -> "Starting…"
        status?.state == "Running" -> "Connected"
        status?.state == "NeedsLogin" -> "Needs sign-in"
        else -> status?.state ?: ""
    }
    UiGroup {
        row {
            UiToggleRow("Run Tailscale", runState, wanted, icon = UiIcons.Tunnel, info = "Puts this phone in your private Tailscale network, so your other devices can reach it from anywhere. It needs a Tailscale account.") { on ->
                wanted = on
                if (on) app.services.start(tsId) else { userland.stopTailscaleLogin(); app.services.stop(tsId) }
            }
        }
        if (svc == SvcState.Failed) row { UiFailedRow("Tailscale Log", rememberServiceLog(app.services, tsId)) }
        row {
            UiToggleRow("Start with app", null, autoStart, icon = I.RocketLaunch) { on ->
                autoStart = on
                prefs.edit().putBoolean("ts", on).apply()
                app.services.refreshFeatures()
            }
        }
    }
    if (wanted && status?.state == "NeedsLogin") UiGroup(header = "Sign In") {
        val url = loginUrl
        if (url == null) row {
            UiActionRow("Sign In", icon = I.Login) {
                failed = false; line = "Waiting for sign-in link…"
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
        UiGroup(header = "This Device") {
            st.name?.let { n -> row { UiRow("Name", icon = I.Badge, detail = n, detailLines = 1, copy = false) { copy("Name", n) } } }
            st.ip?.let { ip -> row { UiRow("Address", icon = I.Lan, value = ip, copy = false) { copy("Address", ip) } } }
        }
        val host = st.name?.substringBefore('.') ?: BuildConfig.TS_HOSTNAME
        UiGroup(header = "SSH") {
            row {
                UiToggleRow("Tailscale SSH", null, st.ssh, busy = sshBusy, icon = UiIcons.Terminal, info = "Your other Tailscale devices can open a terminal on this phone with no password. Anyone who gets into your Tailscale account can too.") { on ->
                    sshBusy = true
                    scope.launch {
                        userland.tailscaleSsh(on)?.let { failed = true; line = it }
                        status = userland.tailscaleStatus()
                        sshBusy = false
                    }
                }
            }
            row {
                UiToggleRow("Auto-start SSH", null, sshAuto, icon = I.RocketLaunch) { on ->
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
    val footer = m.info.takeIf { shownAll && it.isNotBlank() && it.length <= 60 }
    UiGroup(footer = footer) {
        row {
            UiRow(
                harnessLabel(harness), copy = false, detail = if (shownAll) null else "${m.list.size} models", value = "$on on", detailLines = 1,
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
                row { UiToggleRow("Top labs", null, topLabs) { topLabs = it; prefs.edit().putBoolean(MODELS_TOP_LABS, it).apply() } }
                row { UiToggleRow("Hide legacy", null, hideLegacy) { hideLegacy = it; prefs.edit().putBoolean(MODELS_HIDE_LEGACY, it).apply() } }
            }
        }
        if (shownAll) list.forEach { model ->
            row {
                val picked = model.id !in hidden
                UiRow(
                    model.name, copy = false, detail = listOf(model.group, model.note, if (model.usable) "" else "OpenCode only").filter { it.isNotEmpty() }.joinToString(" · "), detailLines = 1,
                    enabled = model.usable || picked, onClick = { onToggle(model.id) },
                    trailing = { if (picked) Icon(Icons.Rounded.Check, "In the model list", Modifier.size(UiTokens.rowChevron), tint = p.accent) },
                )
            }
        }
    }
}

/** The view of the OpenRouter lists on the Models page (pi, Oh My Pi), kept in the app preferences. */
private const val MODELS_CURATED = "models.curated"
private const val MODELS_TOP_LABS = "models.topLabs"
private const val MODELS_HIDE_LEGACY = "models.hideLegacy"
