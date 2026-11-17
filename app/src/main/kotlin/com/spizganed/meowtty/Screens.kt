package com.spizganed.meowtty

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
import androidx.compose.material3.CircularProgressIndicator
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.rounded.KeyboardArrowDown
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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

/** The screens above Main. Each has a top bar with a back arrow; the system Back goes there too. */
/** The screens over the main one. [depth]: how far from the main screen, so a change knows if it goes in or back. */
enum class Screen(val depth: Int) { Main(0), Glass(1), Settings(1), NewSession(1), Files(1), History(1), About(2), Keys(2), Guides(2), Services(2) }

@Composable
private fun ScreenBar(title: String, icon: ImageVector?, onBack: () -> Unit, action: (@Composable () -> Unit)?) {
    Row(Modifier.fillMaxWidth().height(56.dp).hairline().padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = MaterialTheme.colorScheme.onSurface) }
        Spacer(Modifier.width(Space.xs))
        // The icon of the screen, the same one as on its row in Settings.
        if (icon != null) { Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(Space.md)) }
        else Spacer(Modifier.width(Space.xs))
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        // The top right corner: a small note about the screen, for example the lines of a file.
        action?.let { Box(Modifier.padding(end = Space.md)) { it() } }
    }
}

/** A screen: black, inside the safe area, with the bar on top and the content below. */
@Composable
internal fun ScreenFrame(title: String, onBack: () -> Unit, action: (@Composable () -> Unit)? = null, icon: ImageVector? = null, content: @Composable ColumnScope.() -> Unit) {
    // Glass: a large title and no back arrow. The system Back (gesture or button) goes back.
    if (LocalGlassStyle.current) return GlassFrame(title, actions = action?.let { a -> { a() } }) {
        // The callers pad their content for Classic (Space.lg): the Glass margin is the same 16 dp.
        content()
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        ScreenBar(title, icon, onBack, action)
        content()
    }
}

/** A group of related settings on the surface colour. */
@Composable
internal fun SettingsCard(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(if (LocalGlassStyle.current) RoundedCornerShape(GlassTokens.groupRadius) else Corners.large).background(MaterialTheme.colorScheme.surface).padding(Space.lg),
        content = content,
    )
}

@Composable
internal fun SectionTitle(text: String) {
    if (LocalGlassStyle.current) {
        // Glass: a group header of Apple, small and grey, over its group.
        Text(glassTitle(text), Modifier.padding(start = GlassTokens.margin, top = Space.xl, bottom = Space.sm), style = GlassTokens.footnote, color = glassPaletteOf().secondary)
        return
    }
    Text(
        text,
        Modifier.padding(top = Space.xl, bottom = Space.sm),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

/** Alerts and chat bubbles. Android must allow bubbles for the app too: the page says so and opens the system page. */
@Composable
private fun NotificationSettings(launch: LaunchPrefs) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val nm = remember { context.getSystemService(android.app.NotificationManager::class.java) }
    val bubblesOn by launch.bubbles.collectAsState()
    var allowed by remember { mutableStateOf(android.os.Build.VERSION.SDK_INT < 29 || nm.areBubblesAllowed()) }
    // The answer comes from a system screen: read it again while this page shows.
    LaunchedEffect(Unit) {
        while (true) {
            allowed = android.os.Build.VERSION.SDK_INT < 29 || nm.areBubblesAllowed()
            kotlinx.coroutines.delay(1000)
        }
    }
    fun openSystem(bubbles: Boolean) {
        val action = if (bubbles && android.os.Build.VERSION.SDK_INT >= 29) android.provider.Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS
        else android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
        context.startActivity(
            android.content.Intent(action).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
    if (LocalGlassStyle.current) {
        GlassGroup(footer = if (bubblesOn && !allowed) "Android blocks bubbles for MeowTTY." else "An alert opens as a floating chat over other apps.") {
            row { GlassToggleRow("Chat bubbles", checked = bubblesOn) { launch.setBubbles(it); if (it && !allowed) openSystem(true) } }
            if (bubblesOn && !allowed) row { GlassActionRow("Allow bubbles in Android") { openSystem(true) } }
        }
        GlassGroup { row { GlassRow("Android notification settings", chevron = true) { openSystem(false) } } }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        Spacer(Modifier.height(Space.sm))
        SettingsCard {
            BubbleSettings(launch) { if (it && !allowed) openSystem(true) }
            if (bubblesOn && !allowed) {
                Row(Modifier.fillMaxWidth().padding(top = Space.sm), verticalAlignment = Alignment.CenterVertically) {
                    Text("Android blocks bubbles.", Modifier.weight(1f), color = MaterialTheme.colorScheme.error, fontSize = TextSize.small)
                    TextButton({ openSystem(true) }) { Text("Allow") }
                }
            }
        }
        SettingsRow(Icons.Rounded.Notifications, "Android notification settings", "") { openSystem(false) }
    }
}

/** The bubble option: an alert opens as a floating chat over other apps. */
@Composable
private fun BubbleSettings(launch: LaunchPrefs, onChange: (Boolean) -> Unit = {}) {
    val on by launch.bubbles.collectAsState()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Corners.medium).toggleable(on, role = Role.Switch) { launch.setBubbles(it); onChange(it) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = Space.md)) {
            Text("Chat bubbles", color = MaterialTheme.colorScheme.onSurface)
        }
        Switch(on, null)
    }
}

/** How a new Claude Code session starts: chat only, or the chat with the terminal. */
@Composable
private fun InterfaceSettings(launch: LaunchPrefs) {
    val on by launch.chatOnly.collectAsState()
    if (LocalGlassStyle.current) { GlassToggleRow("Chat only", "Claude Code runs without its terminal screen. On a subscription, Anthropic counts this use faster against the 5-hour limit.", on) { launch.setChatOnly(it) }; return }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Corners.medium).toggleable(on, role = Role.Switch) { launch.setChatOnly(it) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Forum, null, Modifier.padding(end = Space.md), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f).padding(end = Space.md)) {
            Text("Chat only", color = MaterialTheme.colorScheme.onSurface)
            Text("Claude Code runs without its terminal screen. On a subscription, Anthropic counts this use faster against the 5-hour limit.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
        }
        Switch(on, null)
    }
}

/** The voice option: a microphone button in the message box, in the app and in the bubble. */
@Composable
private fun VoiceSettings(launch: LaunchPrefs) {
    val on by launch.voice.collectAsState()
    if (LocalGlassStyle.current) { GlassToggleRow("Voice input", "A microphone button in the message box.", on) { launch.setVoice(it) }; return }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Corners.medium).toggleable(on, role = Role.Switch) { launch.setVoice(it) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Mic, null, Modifier.padding(end = Space.md), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f).padding(end = Space.md)) {
            Text("Voice input", color = MaterialTheme.colorScheme.onSurface)
        }
        Switch(on, null)
    }
}

/** The pages of Settings. The first screen lists them; a row opens one. */
private enum class SettingsPage(val title: String, val icon: ImageVector) {
    Appearance("Appearance", Icons.Rounded.Palette), Agents("Agents", Icons.Rounded.SmartToy), Accounts("GitHub and GitLab", Icons.Rounded.Key),
    Claude("Claude Code accounts", Icons.Rounded.Key), OpenCode("OpenCode accounts", Icons.Rounded.Key), Windows("Terminal", Icons.Rounded.Terminal),
    Notifications("Notifications and bubbles", Icons.Rounded.Notifications), Models("Models", Icons.Rounded.AutoAwesome), Local("Local AI", Icons.Rounded.Memory),
    Providers("Cloud providers", Icons.Rounded.Cloud), Backup("Backup and restore", Icons.Rounded.Save), Sync("Syncthing", Icons.Rounded.Sync),
    Tailscale("Tailscale", Icons.Rounded.VpnLock), Desktop("Desktop", Icons.Rounded.DesktopWindows), Tools("Developer tools", Icons.Rounded.Build),
    Linux("Linux systems", Icons.Rounded.Layers), Permissions("Permissions", Icons.Rounded.Lock), Guide("Setup guide", Icons.Rounded.Checklist),
    ChildLimit("Child process limit", Icons.Rounded.AccountTree),
    Shortcuts("Shortcuts", Icons.Rounded.Apps), Pi("Pi providers", Icons.Rounded.Key), Chat("Chat", Icons.Rounded.Forum), AllAccounts("Accounts and providers", Icons.Rounded.Key), Agent("Agent", Icons.Rounded.SmartToy),
}

/** Starts a hung meowttyd again. The sessions stay: they live in tmux and the PTY host, not in meowttyd. */
@Composable
private fun RestartMeowttydRow() {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as App
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var state by remember { mutableStateOf<String?>(null) }
    GlassRow("Restart meowttyd", detail = "The sessions keep running.", icon = Icons.Rounded.Refresh, value = state) {
        if (state == "Restarting…") return@GlassRow
        state = "Restarting…"
        scope.launch {
            val token = app.userland.restartMeowttyd()
            if (token != null) app.meowttyd.open(token)
            state = if (token != null) "Done" else "Did not start: see Errors"
        }
    }
}

/** A titled group of Settings rows on one card. */
@Composable
private fun SettingsGroup(title: String, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    // The icons and names of the rows say what a group holds: the cards alone, with space between them.
    Spacer(Modifier.height(Space.md))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surface).padding(vertical = Space.xs), content = content)
}

/** One row of a Settings group: an icon, the name of the page, and one line about what is in it. */
@Composable
private fun SettingsRow(icon: ImageVector?, title: String, summary: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(onClick = onClick).padding(horizontal = Space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // No icon: the row is about the app itself, so it carries the mark of the app.
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            // Glass keeps the accent for the one prominent action: the row icons are grey there.
            val tint = if (LocalGlassStyle.current) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
            if (icon != null) Icon(icon, null, Modifier.size(24.dp), tint = tint)
            else LogoHead(18, tint)
        }
        Spacer(Modifier.width(Space.lg))
        Column(Modifier.weight(1f).padding(vertical = Space.sm)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            if (summary.isNotEmpty()) Text(summary, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Settings: a list of pages (accounts, terminal and windows, models, Local AI, cloud providers, guides, about).
 * A tap opens the page; Back goes to the list.
 */
@Composable
fun SettingsScreen(
    meowttyd: Meowttyd,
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
    onStyle: (String) -> Unit = {},
    onKeys: () -> Unit,
    onGuides: () -> Unit,
    onBack: () -> Unit,
    listScroll: androidx.compose.foundation.ScrollState = rememberScrollState(),
    onDepth: (Boolean) -> Unit = {},
    onStartUsed: () -> Unit = {},
) {
    val errorsContext = androidx.compose.ui.platform.LocalContext.current
    val errors = remember { (errorsContext.applicationContext as App).userland.recentErrors() }
    var showErrors by remember { mutableStateOf(false) }
    if (showErrors) AlertDialog(
        onDismissRequest = { showErrors = false },
        title = { Text("Errors of meowttyd") },
        text = { Text(errors.takeLast(20).joinToString("\n\n").ifBlank { "No error in the last 24 hours." }, fontSize = TextSize.caption, fontFamily = FontFamily.Monospace) },
        confirmButton = { TextButton({ showErrors = false }) { Text("Close") } },
    )
    fun pageOf(start: String?) = when (start) { "accounts", "opencode" -> SettingsPage.AllAccounts; "agents" -> SettingsPage.Agents; else -> SettingsPage.entries.firstOrNull { it.name == start } }
    var page by rememberSaveable { mutableStateOf(pageOf(startPage)) }
    // A page opened from another page (an agent's accounts from Agents) goes back to that page.
    // A stack: Agents, an agent, its accounts goes back one page at a time. Was: one page, so Back from the third page
    // skipped the second (T-33).
    var from by rememberSaveable { mutableStateOf(emptyList<SettingsPage>()) }
    // Glass keeps Settings open as a tab: a later start page (Desktop from Tools) opens over it.
    LaunchedEffect(startPage) { if (startPage != null) { pageOf(startPage)?.let { page = it; from = emptyList() }; onStartUsed() } }
    var forward by remember { mutableStateOf(true) }
    // The agent whose page shows (SettingsPage.Agent).
    var agentId by rememberSaveable { mutableStateOf<String?>(null) }
    // The Models page from an agent page shows only the models of that agent. From Settings it shows all agents.
    var modelsOf by rememberSaveable { mutableStateOf<String?>(null) }
    fun back() { forward = false; page = from.lastOrNull(); from = from.dropLast(1) }
    fun openFrom(parent: SettingsPage, p: SettingsPage) { forward = true; from = from + parent; page = p }
    val pageBack = rememberBackPreview(page != null, page) { back() }
    LaunchedEffect(page) { onDepth(page != null) } // Glass hides its tab bar while a page shows
    val glass = LocalGlassStyle.current
    val reduced = Motion.reduced()
    val accounts by meowttyd.accountSetup.accounts.collectAsState()
    val claudeAccounts by meowttyd.accountSetup.claudeAccounts.collectAsState()
    val agents by meowttyd.agentSetup.agents.collectAsState()
    LaunchedEffect(Unit) { meowttyd.accountSetup.refresh(); meowttyd.agentSetup.refreshAgents(); meowttyd.accountSetup.refreshClaude() }
    // The list keeps its place while a page shows, also across About and the other screens ([listScroll] lives in Main).
    // Each page starts at its top. A page slides in from the right; Back slides it out.
    androidx.compose.animation.AnimatedContent(
        page,
        transitionSpec = {
            val fwd = targetState != null && (initialState == null || forward)
            if (glass) GlassMotion.push(fwd, reduced) else Motion.page(fwd)
        },
        label = "settings-page",
    ) { shown ->
    Box(Modifier.backPreview(pageBack, shown)) {
    ScreenFrame(if (shown == SettingsPage.Agent) agents.firstOrNull { it.id == agentId }?.name ?: "Agent" else shown?.title ?: "Settings", { if (shown != null) back() else onBack() }, icon = shown?.icon ?: Icons.Rounded.Settings) {
        Column(Modifier.padding(horizontal = Space.lg).scrollFaded(if (shown == null) listScroll else rememberScrollState()).padding(bottom = Space.xxl)) {
            when (shown) {
                null -> if (glass) {
                    val have = agents.filter { it.installed }.size
                    GlassGroup(header = "Look and feel") {
                        row { GlassRow("Appearance", icon = Icons.Rounded.Palette, chevron = true) { page = SettingsPage.Appearance } }
                        row { GlassRow("Terminal", icon = Icons.Rounded.Terminal, chevron = true) { page = SettingsPage.Windows } }
                        row { GlassRow("Alerts and bubbles", icon = Icons.Rounded.Notifications, chevron = true) { page = SettingsPage.Notifications } }
                    }
                    GlassGroup(header = "Agents") {
                        row { GlassRow("Agents", icon = Icons.Rounded.SmartToy, value = if (have > 0) "$have" else null, chevron = true) { page = SettingsPage.Agents } }
                        row { GlassRow("Accounts", icon = Icons.Rounded.Key, chevron = true) { page = SettingsPage.AllAccounts } }
                        row { GlassRow("Models", icon = Icons.Rounded.AutoAwesome, chevron = true) { modelsOf = null; page = SettingsPage.Models } }
                    }
                    GlassGroup(header = "System") {
                        row { GlassRow("Linux systems", icon = Icons.Rounded.Layers, chevron = true) { page = SettingsPage.Linux } }
                        row { GlassRow("Permissions", icon = Icons.Rounded.Lock, chevron = true) { page = SettingsPage.Permissions } }
                        row { GlassRow("Servers", icon = Icons.Rounded.Dns, chevron = true, onClick = onServices) }
                        row { GlassRow("Backup and restore", icon = Icons.Rounded.Save, chevron = true) { page = SettingsPage.Backup } }
                        row { GlassRow("Errors", icon = Icons.Rounded.Warning, value = if (errors.isEmpty()) "None" else "${errors.size}", chevron = true) { showErrors = true } }
                        row { GlassRow("Desktop", icon = Icons.Rounded.DesktopWindows, chevron = true) { page = SettingsPage.Desktop } }
                        row { GlassRow("Developer tools", icon = Icons.Rounded.Build, chevron = true) { page = SettingsPage.Tools } }
                        row { RestartMeowttydRow() }
                    }
                    GlassGroup(header = "Help") {
                        row { GlassRow("Setup guide", icon = Icons.Rounded.Checklist, chevron = true) { page = SettingsPage.Guide } }
                        row { GlassRow("About MeowTTY", icon = Icons.Rounded.Info, chevron = true, onClick = onAbout) }
                    }
                } else {
                    val who = accounts.mapNotNull { a -> a.user?.let { "${a.name}: $it" } }
                    val have = agents.filter { it.installed }.map { it.name }
                    SettingsGroup("Look and feel") {
                        SettingsRow(Icons.Rounded.Palette, "Appearance", "") { page = SettingsPage.Appearance }
                        SettingsRow(Icons.Rounded.Terminal, "Terminal", "") { page = SettingsPage.Windows }
                        SettingsRow(Icons.Rounded.Notifications, "Alerts and bubbles", "") { page = SettingsPage.Notifications }
                        SettingsRow(Icons.Rounded.Apps, "Shortcuts", "") { page = SettingsPage.Shortcuts }
                    }
                    SettingsGroup("Agents") {
                        SettingsRow(Icons.Rounded.SmartToy, "Agents", "") { page = SettingsPage.Agents }
                        SettingsRow(Icons.Rounded.Key, "Accounts", "") { page = SettingsPage.AllAccounts }
                        SettingsRow(Icons.Rounded.AutoAwesome, "Models", "") { modelsOf = null; page = SettingsPage.Models }
                    }
                    SettingsGroup("System") {
                        SettingsRow(Icons.Rounded.Layers, "Linux systems", "") { page = SettingsPage.Linux }
                        SettingsRow(Icons.Rounded.Lock, "Permissions", "") { page = SettingsPage.Permissions }
                        SettingsRow(Icons.Rounded.Dns, "Servers", "", onServices)
                        SettingsRow(Icons.Rounded.Storage, "Storage", "") { onStorage() }
                        SettingsRow(Icons.Rounded.Save, "Backup and restore", "") { page = SettingsPage.Backup }
                        SettingsRow(Icons.Rounded.Build, "Errors", if (errors.isEmpty()) "None in the last day" else "${errors.size} in the last day") { showErrors = true }
                        SettingsRow(Icons.Rounded.DesktopWindows, "Desktop", "") { page = SettingsPage.Desktop }
                        SettingsRow(Icons.Rounded.Build, "Developer tools", "") { page = SettingsPage.Tools }
                    }
                    SettingsGroup("Help") {
                        SettingsRow(Icons.Rounded.Checklist, "Setup guide", "") { page = SettingsPage.Guide }
                        SettingsRow(null, "About MeowTTY", "", onAbout)
                    }
                }
                SettingsPage.Appearance -> if (glass) {
                    AppearancePanel(onStyle)
                    GlassGroup(header = "Chat") { row { InterfaceSettings(launch) }; row { VoiceSettings(launch) } }
                } else { AppearancePanel(onStyle); Spacer(Modifier.height(Space.md)); SettingsCard { InterfaceSettings(launch); VoiceSettings(launch) } }
                SettingsPage.AllAccounts -> {
                    // Every login in one place. A section shows only when its tool is installed.
                    val installedAgents = agents.filter { it.installed }.map { it.id }.toSet()
                    if ("claude" in installedAgents || agents.isEmpty()) { SectionTitle("Claude Code"); ClaudeAccountsPanel(meowttyd, claudeAccounts) }
                    if ("opencode" in installedAgents) { SectionTitle("OpenCode"); OpenCodeAccounts(meowttyd) }
                    SectionTitle("OpenRouter")
                    OpenRouterSettings(models["openrouter"]?.ready == true, onOpenRouterKey)
                    if ("pi" in installedAgents || "pimono" in installedAgents) { SectionTitle("Pi providers"); PiProvidersSettings(pi, onPiInstall, onPiKey) }
                    val git = accounts.filter { it.installed }
                    if (git.isNotEmpty()) { SectionTitle("GitHub and GitLab"); AccountsPanel(meowttyd, git) }
                }
                SettingsPage.Agents -> AgentsPanel(meowttyd, agents) { a -> agentId = a.id; openFrom(SettingsPage.Agents, SettingsPage.Agent) }
                SettingsPage.Agent -> agents.firstOrNull { it.id == agentId }?.let { a ->
                    AgentPage(
                        meowttyd, a, launch,
                        onAccounts = when (a.id) {
                            "claude" -> { { openFrom(SettingsPage.Agent, SettingsPage.Claude) } }
                            "opencode" -> { { openFrom(SettingsPage.Agent, SettingsPage.OpenCode) } }
                            "pi", "pimono" -> { { openFrom(SettingsPage.Agent, SettingsPage.Pi) } }
                            else -> null
                        },
                        onModels = { modelsOf = a.id; openFrom(SettingsPage.Agent, SettingsPage.Models) },
                        onRemoved = { back() },
                    )
                }
                SettingsPage.Pi -> PiProvidersSettings(pi, onPiInstall, onPiKey)
                SettingsPage.Accounts -> AccountsPanel(meowttyd, accounts)
                SettingsPage.Claude -> ClaudeAccountsPanel(meowttyd, claudeAccounts)
                SettingsPage.OpenCode -> OpenCodeAccounts(meowttyd)
                SettingsPage.Windows -> if (glass) {
                    val shell by launch.shell.collectAsState()
                    if (shells.isNotEmpty()) GlassGroup(header = "Shell", footer = "For your own terminal windows. Agents always use bash.") {
                        row {
                            Box(Modifier.padding(GlassTokens.gap)) {
                                val ordered = shells.sortedBy { it != Defaults.SHELL }
                                GlassSegmented(ordered, shell?.takeIf { it in shells } ?: ordered.first()) { launch.setShell(it) }
                            }
                        }
                    }
                    GlassGroup(header = "Keys row", footer = "The keys under the terminal.") {
                        row { GlassRow("Edit the keys row", chevron = true, onClick = onKeys) }
                        row { Box(Modifier.padding(GlassTokens.gap)) { KeysTray(launch.keys.keys.collectAsState().value) { onKeys() } } }
                    }
                } else {
                    Spacer(Modifier.height(Space.sm))
                    SettingsCard { ShellSettings(launch, shells) }
                    Spacer(Modifier.height(Space.md))
                    // The keys row as the terminal shows it. A tap on the card edits it.
                    SettingsCard(Modifier.clickable(onClick = onKeys)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Keys row", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                                Text("The keys under the terminal", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
                            }
                            Icon(Icons.Rounded.ChevronRight, "Edit the keys row", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(Space.md))
                        KeysTray(launch.keys.keys.collectAsState().value) { onKeys() }
                    }
                }
                SettingsPage.Notifications -> NotificationSettings(launch)
                SettingsPage.Chat -> if (glass) GlassGroup { row { InterfaceSettings(launch) }; row { VoiceSettings(launch) } }
                    else { Spacer(Modifier.height(Space.sm)); SettingsCard { InterfaceSettings(launch); VoiceSettings(launch) } }
                SettingsPage.Linux -> LinuxSystemsPanel()
                SettingsPage.Permissions -> {
                    PermissionsPanel()
                    val off = childLimitOff(androidx.compose.ui.platform.LocalContext.current)
                    if (Build.VERSION.SDK_INT >= 31) {
                        if (glass) GlassGroup { row { GlassRow("Child process limit", value = if (off) "Off" else "On", chevron = true) { openFrom(SettingsPage.Permissions, SettingsPage.ChildLimit) } } }
                        else SettingsRow(Icons.Rounded.AccountTree, "Child process limit", if (off) "Off" else "On") { openFrom(SettingsPage.Permissions, SettingsPage.ChildLimit) }
                    }
                }
                SettingsPage.ChildLimit -> ChildLimitPanel()
                SettingsPage.Guide -> { SetupGuidePanel { page = SettingsPage.Linux }; SettingsRow(Icons.Rounded.MenuBook, "More guides", "", onGuides) }
                SettingsPage.Models -> if (glass) {
                    GlassGroup { row { GlassRow("Local AI", icon = Icons.Rounded.Memory, chevron = true) { openFrom(SettingsPage.Models, SettingsPage.Local) } } }
                    var open by remember { mutableStateOf(emptySet<String>()) }
                    models.filter { (h, m) -> m.list.isNotEmpty() && !h.startsWith("claude_") && modelsOf.let { it == null || h in modelSources(it) } }.forEach { (harness, m) ->
                        val long = m.list.size > 8
                        val shownAll = !long || harness in open
                        val on = m.list.count { it.id !in hidden[harness].orEmpty() }
                        GlassGroup(header = harnessLabel(harness), footer = listOf(m.info, "Models with a checkmark show in the model sheet.").filter { it.isNotBlank() }.joinToString(" ")) {
                            if (long) row { GlassRow(if (shownAll) "Hide the list" else "Show all ${m.list.size} models", value = "$on on") { open = if (harness in open) open - harness else open + harness } }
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
                } else {
                    var open by remember { mutableStateOf(emptySet<String>()) }
                    SettingsRow(Icons.Rounded.Memory, "Local AI", "") { openFrom(SettingsPage.Models, SettingsPage.Local) }
                    // Each Claude account has the same models: only the main account shows its list.
                    models.filter { (h, m) -> m.list.isNotEmpty() && !h.startsWith("claude_") && modelsOf.let { it == null || h in modelSources(it) } }.forEach { (harness, m) ->
                        // A long catalog (OpenCode lists 78 models) starts collapsed: the sections below it stay in reach.
                        val long = m.list.size > 8
                        val shown = !long || harness in open
                        Row(
                            Modifier.fillMaxWidth().padding(top = Space.lg).heightIn(min = 48.dp).clip(Corners.medium)
                                .clickable(enabled = long) { open = if (harness in open) open - harness else open + harness },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            brandOfHarness(harness)?.let { b ->
                                BrandIcon(b, MaterialTheme.colorScheme.primary, 18.dp)
                                Spacer(Modifier.width(10.dp))
                            }
                            Text(
                                "Models · ${harnessLabel(harness)}", Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
                            )
                            if (long) {
                                val turn by androidx.compose.animation.core.animateFloatAsState(if (shown) 180f else 0f, androidx.compose.animation.core.tween(Motion.SCREEN), label = "fold")
                                Icon(
                                    Icons.Rounded.ExpandMore,
                                    if (shown) "Collapse the ${harnessLabel(harness)} models" else "Show the ${harnessLabel(harness)} models",
                                    Modifier.graphicsLayer { rotationZ = turn }, tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        // The list unfolds: the height grows while the rows fade in. Folding does the reverse.
                        androidx.compose.animation.AnimatedContent(
                            shown,
                            transitionSpec = {
                                (androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(Motion.SCREEN, delayMillis = Motion.PRESS)) togetherWith
                                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(Motion.PRESS))) using
                                    androidx.compose.animation.SizeTransform(clip = true) { _, _ -> androidx.compose.animation.core.tween(Motion.SCREEN, easing = androidx.compose.animation.core.FastOutSlowInEasing) }
                            },
                            label = "models-fold",
                        ) { shown -> Column {
                        if (!shown) {
                            val on = m.list.count { it.id !in hidden[harness].orEmpty() }
                            Text("$on of ${m.list.size} models in the model sheet.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
                        } else {
                            if (m.info.isNotEmpty()) Text(m.info, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
                            Text("Models with a checkmark show in the model sheet.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
                            m.list.groupBy { it.group }.forEach { (group, models) ->
                                if (group.isNotEmpty()) {
                                    Spacer(Modifier.height(Space.md))
                                    Text("$group · ${models.size}", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                                }
                                models.forEach { model ->
                                    val dim = if (model.usable) 1f else 0.5f
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Corners.medium).toggleable(model.id !in hidden[harness].orEmpty(), role = Role.Checkbox) { onToggle(harness, model.id) },
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(model.id !in hidden[harness].orEmpty(), null)
                                        brandOfModel(model.id + " " + model.name).let { b ->
                                            if (b != null) BrandIcon(b, MaterialTheme.colorScheme.onSurfaceVariant, 16.dp) else Spacer(Modifier.width(Space.lg))
                                            Spacer(Modifier.width(Space.sm))
                                        }
                                        Column(Modifier.weight(1f).alpha(dim)) {
                                            Text(model.name, color = MaterialTheme.colorScheme.onSurface)
                                            Text(
                                                listOf(model.id, model.note, if (model.usable) "" else "OpenCode harness only").filter { it.isNotEmpty() }.joinToString(" · "),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        } }
                    }

                }
                SettingsPage.Local -> LocalAiSettings(meowttyd, local, onLocalInstall, localStats, onPollLocalStats)
                SettingsPage.Providers -> {
                    SectionTitle("OpenRouter")
                    OpenRouterSettings(models["openrouter"]?.ready == true, onOpenRouterKey)

                    SectionTitle("Pi providers")
                    PiProvidersSettings(pi, onPiInstall, onPiKey)
                }
                SettingsPage.Backup -> BackupSettings()
                SettingsPage.Sync -> SyncSettings()
                SettingsPage.Tailscale -> TailscaleSettings()
                SettingsPage.Desktop -> DesktopSettings()
                SettingsPage.Tools -> ToolsSettings()
                SettingsPage.Shortcuts -> ShortcutsSettings(launch.shortcuts)
            }
        }
    }
    }
    }
}

/** One link of the About page: the mark of the place, its name and one line about it. */
@Composable
private fun AboutRow(brand: String?, title: String, summary: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).heightIn(min = 64.dp).clip(Corners.large)
            .background(MaterialTheme.colorScheme.surface).clickable(onClick = onClick).padding(horizontal = Space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
            if (brand == null) Icon(Icons.Rounded.MenuBook, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
            else BrandIcon(brand, MaterialTheme.colorScheme.primary, 22.dp, useTint = true)
        }
        Spacer(Modifier.width(Space.md))
        Column(Modifier.weight(1f).padding(vertical = Space.sm)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            if (summary.isNotEmpty()) Text(summary, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
        }
        Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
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
    val cs = MaterialTheme.colorScheme
    val muted = cs.onSurfaceVariant
    val build = remember { BuildInfo(context) }
    ScreenFrame("About", onBack, icon = Icons.Rounded.Info) {
        Column(Modifier.padding(horizontal = Space.lg).scrollFaded().padding(bottom = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(Space.lg))
            // The mark of the app as on the launcher: the black head on an orange disc. It pops in once when the screen opens.
            val reduced = Motion.reduced()
            val pop = remember { androidx.compose.animation.core.Animatable(if (reduced) 1f else 0.6f) }
            LaunchedEffect(Unit) { pop.animateTo(1f, Motion.pop()) }
            Box(
                Modifier.size(120.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value }.clip(androidx.compose.foundation.shape.CircleShape).background(androidx.compose.ui.res.colorResource(R.color.cat_orange)),
                contentAlignment = Alignment.Center,
            ) { LogoHead(58, androidx.compose.ui.res.colorResource(R.color.cat_black)) }
            Text("MeowTTY", Modifier.padding(top = Space.md), style = MaterialTheme.typography.headlineMedium, color = cs.onSurface, fontWeight = FontWeight.Bold)
            Text("Version ${build.version} (${build.code})", color = muted)
            Text(
                "A Linux computer in your pocket, with a chat for AI coding agents.",
                Modifier.padding(top = Space.md, start = Space.lg, end = Space.lg), color = cs.onSurface,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(Space.xl))
            if (LocalGlassStyle.current) {
                GlassGroup(footer = "Agents belong to their makers: Claude Code, Codex, OpenCode, Oh My Pi, pi, Hermes, Cursor, DeepSeek Harness, Antigravity.\nBuilt ${build.date} · ${build.commit} · ${build.size}") {
                    row { GlassRow("Source", chevron = true) { links.openUri("https://github.com/spizganed/MeowTTY") } }
                    row { GlassRow("Ko-fi", chevron = true) { links.openUri("https://ko-fi.com/spizganed") } }
                    row { GlassRow("Changelog", chevron = true) { links.openUri("https://github.com/spizganed/MeowTTY/releases") } }
                    row { GlassRow("GNU AGPL v3.0 only", detail = "Free and open source. Read the full text.", chevron = true) { links.openUri("https://www.gnu.org/licenses/agpl-3.0.txt") } }
                }
                return@Column
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                AboutTile("github", null, "Source", Modifier.weight(1f)) { links.openUri("https://github.com/spizganed/MeowTTY") }
                AboutTile("kofi", null, "Ko-fi", Modifier.weight(1f)) { links.openUri("https://ko-fi.com/spizganed") }
            }
            Spacer(Modifier.height(Space.sm))
            AboutTile(null, Icons.Rounded.MenuBook, "Changelog", Modifier.fillMaxWidth()) { links.openUri("https://github.com/spizganed/MeowTTY/releases") }
            Column(Modifier.fillMaxWidth()) {
                AboutRow(null, "GNU AGPL v3.0 only", "Free and open source. Read the full text.") { links.openUri("https://www.gnu.org/licenses/agpl-3.0.txt") }
                Text("Agents belong to their makers: Claude Code, Codex, OpenCode, Oh My Pi, pi, Hermes, Cursor, DeepSeek Harness, Antigravity.", Modifier.padding(top = Space.md), color = muted, fontSize = TextSize.small)
                Text("Built ${build.date} · ${build.commit} · ${build.size}", Modifier.padding(top = Space.md), color = muted, fontSize = TextSize.caption)
            }
        }
    }
}

/** A link of the About screen as a tile: a mark in the accent and a name. */
@Composable
private fun AboutTile(brand: String?, icon: ImageVector?, label: String, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.heightIn(min = 52.dp).clip(Corners.large).background(MaterialTheme.colorScheme.surface).clickable(onClick = onClick).padding(horizontal = Space.md),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (brand != null) BrandIcon(brand, MaterialTheme.colorScheme.primary, 20.dp, useTint = true)
        else if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(Space.sm))
        Text(label, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}


/** The pi harness for cloud providers: install pi once, then set a key for each provider. The key stays on the phone, in the pi settings. */
@Composable
private fun PiProvidersSettings(pi: PiProviders?, onInstall: () -> Unit, onKey: (String, String) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var keyFor by remember { mutableStateOf<PiProvider?>(null) }
    if (LocalGlassStyle.current) GlassGroup(footer = "Add an API key to use the models of a provider in Oh My Pi and pi. Tap a provider to set its key.") {
        when {
            pi == null -> row { GlassRow("Waiting for meowttyd", enabled = false) }
            pi.installing -> row { GlassRow("Installing Oh My Pi", detail = pi.line, trailing = { WorkingSpinner() }) }
            !pi.installed -> row { GlassActionRow("Install Oh My Pi", onClick = onInstall) }
            else -> pi.list.forEach { p ->
                row {
                    GlassRow(
                        p.name, copy = false, detail = if (p.hasKey) "Key set" else "No key", onLongClick = if (p.hasKey) ({ onKey(p.id, "") }) else null,
                        trailing = { if (p.hasKey) TextButton({ onKey(p.id, "") }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
                        chevron = true,
                    ) { keyFor = p }
                }
            }
        }
    } else {
    Text(
        "Add an API key to use the models of a provider in Oh My Pi and pi.",
        color = muted, fontSize = TextSize.small,
    )
    Spacer(Modifier.height(Space.sm))
    when {
        pi == null -> Text("Waiting for meowttyd", color = muted)
        pi.installing -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Spacer(Modifier.height(Space.sm))
            Text(pi.line, color = muted, fontSize = TextSize.caption, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        !pi.installed -> OutlinedButton(onInstall) { Text("Install Oh My Pi") }
        else -> pi.list.forEach { p ->
            Row(Modifier.fillMaxWidth().padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                brandOfProvider(p.id).let { b ->
                    if (b != null) BrandIcon(b, muted, 18.dp) else Spacer(Modifier.width(18.dp))
                    Spacer(Modifier.width(Space.md))
                }
                Column(Modifier.weight(1f)) {
                    Text(p.name, color = MaterialTheme.colorScheme.onSurface)
                    Text(if (p.hasKey) "Key set" else "No key", color = muted, fontSize = TextSize.caption)
                }
                if (p.hasKey) TextButton({ onKey(p.id, "") }) { Text("Remove") }
                OutlinedButton({ keyFor = p }) { Text(if (p.hasKey) "Change" else "Set key") }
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
                OutlinedTextField(
                    key, { key = it.trim() }, Modifier.fillMaxWidth(),
                    label = { Text("Key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                )
            },
            confirmButton = { TextButton({ onKey(p.id, key); keyFor = null }, enabled = key.length >= 8) { Text("Save") } },
            dismissButton = { TextButton({ keyFor = null }) { Text("Cancel") } },
        )
    }
}

/** The optional Local AI models. Nothing is in the app: a button downloads the model and builds llama.cpp, once. */
/** The Local AI models that run well on a mid-range phone: good answers at a usable speed. */
private val RECOMMENDED_LOCAL = setOf("qwen3.5-4b", "lfm3")

@Composable
private fun LocalAiSettings(
    meowttyd: Meowttyd,
    local: Map<String, LocalAi>,
    onInstall: (String) -> Unit,
    stats: Map<String, LocalStats>,
    onPoll: () -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    // Live stats: ask meowttyd every 2 s while Settings is open.
    LaunchedEffect(Unit) { while (true) { onPoll(); delay(2000) } }
    if (!LocalGlassStyle.current) Text(
        "Models that run on this phone, with Oh My Pi.",
        color = muted, fontSize = TextSize.small, modifier = Modifier.padding(horizontal = Space.xs, vertical = Space.sm),
    )
    HuggingFaceSearch(meowttyd)
    var removing by remember { mutableStateOf<String?>(null) }
    removing?.let { id ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${local[id]?.name ?: id}?") },
            text = { Text(if (local[id]?.custom == true) "The model file is deleted and the model leaves the list." else "The model file is deleted. You can install it again.") },
            confirmButton = { TextButton({ meowttyd.localAi.remove(id); removing = null }) { Text("Remove") } },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } },
        )
    }
    if (LocalGlassStyle.current) {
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
                            when (m.state) {
                                "ready" -> GlassButton("Remove") { removing = id }
                                "installing" -> GlassSpinner()
                                else -> GlassButton(if (m.state == "failed") "Try again" else "Install") { onInstall(id) }
                            }
                        },
                    )
                }
            }
        }
        return
    }
    SectionTitle("Models")
    // What fits a phone: the reference is a mid-range phone (Nothing Phone 3a, 12 GB of memory).
    Text(
        "Up to 4B runs well on a mid-range phone. Low-end phones can be too slow for any model. Flagship phones run larger ones.",
        Modifier.padding(horizontal = Space.xs, vertical = Space.xs), color = muted, fontSize = TextSize.small,
    )
    local.entries.sortedBy { it.key !in RECOMMENDED_LOCAL }.forEach { (id, m) ->
        Row(
            Modifier.fillMaxWidth().padding(vertical = 3.dp).heightIn(min = 64.dp).clip(Corners.large)
                .background(MaterialTheme.colorScheme.surface).padding(horizontal = Space.lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The mark of the maker, as on every other model row; a memory chip stands in when no mark matches.
            val brand = brandOfModel("${m.name} $id")
            Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                if (hasBrandIcon(brand)) BrandIcon(brand!!, muted, 22.dp)
                else Icon(Icons.Rounded.Memory, null, Modifier.size(22.dp), tint = muted)
            }
            Spacer(Modifier.width(Space.md))
            Column(Modifier.weight(1f).padding(vertical = Space.sm)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(m.name, Modifier.weight(1f, fill = false), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    if (id in RECOMMENDED_LOCAL) {
                        Spacer(Modifier.width(Space.sm))
                        Text(
                            "Recommended", Modifier.clip(Corners.pill).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)).padding(horizontal = Space.sm, vertical = Space.xxs),
                            color = MaterialTheme.colorScheme.primary, fontSize = TextSize.caption, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        )
                    }
                }
                val state = when (m.state) {
                    "ready" -> stats[id]?.takeIf { it.running }?.let {
                        "Running" + (if (it.genTps > 0) " · read ${"%.0f".format(it.promptTps)} · write ${"%.1f".format(it.genTps)} tokens/s" else "")
                    } ?: "Stopped"
                    "installing" -> m.line
                    "failed" -> "Failed: ${m.line}"
                    else -> "Not installed"
                }
                Text(
                    "${m.size} · $state" + "",
                    color = if (m.state == "failed") MaterialTheme.colorScheme.error else muted, fontSize = TextSize.caption,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            when (m.state) {
                "ready" -> IconButton({ removing = id }) { Icon(Icons.Rounded.Delete, "Remove ${m.name}", tint = muted) }
                "installing" -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else -> TextButton({ onInstall(id) }) { Text(if (m.state == "failed") "Try again" else "Install") }
            }
        }
    }
}

/**
 * Search Hugging Face for GGUF models, or paste a link. A result shows its files with their sizes; a tap on a file
 * downloads it and adds it to the list below. A file bigger than half the memory of the phone is marked.
 */
@Composable
private fun HuggingFaceSearch(meowttyd: Meowttyd) {
    val cs = MaterialTheme.colorScheme
    val results by meowttyd.hf.results.collectAsState()
    val files by meowttyd.hf.files.collectAsState()
    val error by meowttyd.hf.error.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(results, files, error) { searching = false }
    DisposableEffect(Unit) { onDispose { meowttyd.hf.clear() } }
    SectionTitle("Add from Hugging Face")
    OutlinedTextField(
        query, { query = it }, Modifier.fillMaxWidth(),
        placeholder = { Text("Search, or paste a link") }, singleLine = true,
        trailingIcon = {
            if (searching) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else IconButton({ if (query.isNotBlank()) { searching = true; meowttyd.hf.search(query) } }) {
                Icon(Icons.Rounded.Search, "Search")
            }
        },
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = {
            if (query.isNotBlank()) { searching = true; meowttyd.hf.search(query) }
        }),
    )
    error?.let { Text(it, Modifier.padding(top = Space.sm), color = cs.error, fontSize = TextSize.small) }
    val f = files
    if (LocalGlassStyle.current) {
        Spacer(Modifier.height(GlassTokens.gap))
        if (f != null) GlassGroup(header = f.repo, footer = if (f.files.isEmpty()) "This repo has no GGUF file." else "A Q4 file is the usual pick: small and still good.") {
            row { GlassActionRow("Back to the results") { meowttyd.hf.closeFiles() } }
            f.files.forEach { file ->
                val big = f.ram > 0 && file.size > f.ram / 2
                row {
                    GlassRow(
                        file.name.substringAfterLast('/'), copy = false, detail = "%.1f GB".format(file.size / 1e9) + if (big) " · too big for this phone" else "",
                        trailing = { Icon(Icons.Rounded.Download, "Download ${file.name}", tint = glassPaletteOf().label) },
                    ) { meowttyd.hf.add(f.repo, file.name, file.size) }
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
                        ) { searching = true; meowttyd.hf.listFiles(res.repo) }
                    }
                }
            }
        }
        return
    }
    if (f != null) {
        Row(Modifier.padding(top = Space.md), verticalAlignment = Alignment.CenterVertically) {
            Text(f.repo, Modifier.weight(1f), color = cs.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
            TextButton({ meowttyd.hf.closeFiles() }) { Text("Back") }
        }
        if (f.files.isEmpty()) Text("This repo has no GGUF file.", color = cs.onSurfaceVariant, fontSize = TextSize.small)
        Text("A Q4 file is the usual pick: small and still good.", color = cs.onSurfaceVariant, fontSize = TextSize.caption)
        f.files.forEach { file ->
            val big = f.ram > 0 && file.size > f.ram / 2
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp).heightIn(min = 52.dp).clip(Corners.medium).background(cs.surface)
                    .clickable { meowttyd.hf.add(f.repo, file.name, file.size) }.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    Text(file.name.substringAfterLast('/'), color = cs.onSurface, fontSize = TextSize.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        "%.1f GB".format(file.size / 1e9) + if (big) " · too big for this phone" else "",
                        color = if (big) cs.error else cs.onSurfaceVariant, fontSize = TextSize.caption,
                    )
                }
                Icon(Icons.Rounded.Download, "Download ${file.name}", tint = if (big) cs.onSurfaceVariant else cs.primary)
            }
        }
    } else results?.let { list ->
        if (list.isEmpty()) Text("No GGUF model found.", Modifier.padding(top = Space.sm), color = cs.onSurfaceVariant, fontSize = TextSize.small)
        Spacer(Modifier.height(Space.sm))
        list.forEach { r ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp).heightIn(min = 52.dp).clip(Corners.medium).background(cs.surface)
                    .clickable { searching = true; meowttyd.hf.listFiles(r.repo) }.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val brand = brandOfModel(r.repo)
                Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                    if (hasBrandIcon(brand)) BrandIcon(brand!!, cs.onSurfaceVariant, 20.dp)
                    else Icon(Icons.Rounded.Memory, null, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                }
                Spacer(Modifier.width(Space.sm))
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    Text(r.repo.substringAfter('/'), color = cs.onSurface, fontSize = TextSize.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${r.repo.substringBefore('/')} · ${compactCount(r.downloads)} downloads", color = cs.onSurfaceVariant, fontSize = TextSize.caption, maxLines = 1)
                }
                Icon(Icons.Rounded.ChevronRight, null, tint = cs.onSurfaceVariant)
            }
        }
    }
}

private fun compactCount(n: Long) = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1e6)
    n >= 1_000 -> "${n / 1000}k"
    else -> "$n"
}

/**
 * New session: the project folder, the harness, the model and the effort. "Start" makes the session.
 * "+" makes a project folder or clones a GitHub repo. The trash icon moves a folder to meowttyd's trash.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun NewSessionScreen(
    meowttyd: Meowttyd,
    launch: LaunchPrefs,
    hidden: Map<String, Set<String>>,
    busyPaths: Set<String>,
    onStart: (Array<Pair<String, Any?>>) -> Unit,
    onBack: () -> Unit,
) {
    val startView = androidx.compose.ui.platform.LocalView.current
    val harnesses by meowttyd.harness.collectAsState()
    val projects by meowttyd.projects.collectAsState()
    val models by meowttyd.models.collectAsState()
    // The screen opens with the choices of the last session.
    LaunchedEffect(Unit) { meowttyd.agentSetup.refreshAgents(); meowttyd.accountSetup.refreshClaude() }
    var project by remember { mutableStateOf(launch.lastProject) }
    // The chips name the agent. The models of its sources sit under one chip: a model picks the real harness (see `owner`).
    val agents by meowttyd.agentSetup.agents.collectAsState()
    // A shell is not an agent: the drawer and the empty screen have their own Shell button.
    val chips = listOf("claude", "opencode", "pi", "pimono", "codex", "hermes", "antigravity", "cursor", "deepseek").filter { c ->
        // A chip shows only for an agent that is installed. Before meowttyd answers, all show.
        val installed = agents.isEmpty() || agents.firstOrNull { it.id == c }?.installed == true
        installed && c in harnesses
    }
    // The choice of agent, account, model and effort lives in one holder (see AgentChoice); these names read and write it.
    val choice = remember { AgentChoice(launch.lastHarness ?: "claude", launch.lastAccount ?: "claude", launch.lastModel, launch.lastSource, launch.lastEffort) }
    var harness by choice::harness
    // The Claude Code account of a "claude" session: the harness "claude" is the main one. The last choice stays.
    val claudeAccounts by meowttyd.accountSetup.claudeAccounts.collectAsState()
    var account by choice::account
    LaunchedEffect(claudeAccounts) { if (claudeAccounts.isNotEmpty() && claudeAccounts.none { it.harness == account }) account = "claude" }
    LaunchedEffect(chips) { if (chips.isNotEmpty() && harness !in chips) harness = chips.first() }
    var model by choice::model
    var modelSource by choice::modelSource
    var effort by choice::effort
    // A chip tap loads the default of that agent, when it has one. The first pass keeps the choices of the last session.
    var firstChip by remember { mutableStateOf(true) }
    LaunchedEffect(harness) {
        if (firstChip) { firstChip = false; return@LaunchedEffect }
        launch.agentDefault(harness)?.let { model = it.model; modelSource = it.source; effort = it.effort }
    }
    var trash by remember { mutableStateOf<Project?>(null) }
    var cloning by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        meowttyd.send("projects")
        harnesses.forEach { meowttyd.send("models", "harness" to it) }
    }
    // The last folder stays picked while it exists. A project that is gone from ~/projects gives way to the newest one.
    // "/" (the Linux system) and a folder outside ~/projects stay as they are.
    var otherPath by remember { mutableStateOf(launch.lastProject?.takeIf { p -> p != "/" && projects.none { it.path == p } }.orEmpty()) }
    LaunchedEffect(projects) {
        val p = project
        val gone = p != null && p != "/" && projects.none { it.path == p } && projects.any { it.path.substringBeforeLast('/') == p.substringBeforeLast('/') }
        if (projects.isNotEmpty() && (p == null || gone)) project = projects.first().path
    }
    val mode by launch.mode.collectAsState()
    // The branch of the picked workspace. A pick other than the checked-out branch changes the folder when the chat starts.
    val branchInfo by meowttyd.branchInfo.collectAsState()
    val foundRepos by meowttyd.foundRepos.collectAsState()
    var branchPick by remember { mutableStateOf<String?>(null) }
    var branchOpen by remember { mutableStateOf(false) }
    var askDirty by remember { mutableStateOf(false) }
    var waitBranch by remember { mutableStateOf(false) }
    var finding by remember { mutableStateOf(false) }
    // A new list of projects keeps the pick; only another folder clears it.
    LaunchedEffect(project) { branchPick = null }
    LaunchedEffect(project, projects) {
        val p = projects.firstOrNull { it.path == project }
        if (p?.branch != null) meowttyd.send("branches", "path" to p.path)
    }
    val branches = branchInfo?.takeIf { it.path == project }

    fun startChat(cwd: String?) {
        launch.saveLast(project, harness, model, effort, modelSource)
        if (harness == "claude") launch.saveAccount(account)
        // Claude models run on the account that the chips picked. The Go and OpenRouter sources have their own login.
        val source = modelSource ?: realHarness(harness, model, models)
        val real = if (source == "claude") account else source
        // A level kept from another harness is not valid here: meowttyd would refuse it.
        val level = effort?.takeIf { it in effortsFor(real, model, models) }
        Haptic.confirm(startView)
        onStart(arrayOf("cwd" to cwd, "harness" to real, "model" to model, "effort" to level, *launch.fields(), *(if (launch.headlessFor(real)) arrayOf("headless" to true) else emptyArray())))
    }
    fun useBranch(mode: String) {
        waitBranch = true
        meowttyd.send("branch-use", "path" to project, "branch" to branchPick, "mode" to mode)
    }
    // The collector lives on: it must call the newest startChat.
    val start by androidx.compose.runtime.rememberUpdatedState({ at: String? -> startChat(at) })
    LaunchedEffect(Unit) { meowttyd.branchReady.collect { path -> if (waitBranch) { waitBranch = false; start(path) } } }

    ScreenFrame("New chat", onBack, icon = Icons.Rounded.Add) {
        Column(Modifier.weight(1f).padding(horizontal = Space.lg).verticalScroll(rememberScrollState())) {
            WorkspaceSection(
                meowttyd, projects, project, { project = it }, otherPath, { otherPath = it }, branches, branchPick, { branchOpen = true }, busyPaths,
                onTrash = { trash = it }, onClone = { cloning = true },
                onFind = { finding = true; meowttyd.foundRepos.value = null; meowttyd.send("workspace-find") },
            )
            AgentSection(choice, chips, claudeAccounts, models, hidden, launch)
            Spacer(Modifier.height(Space.xl))
        }
        Button(
            {
                val pick = branchPick
                when {
                    pick == null || branches == null || pick == branches.current -> startChat(project)
                    project in busyPaths -> useBranch("worktree")
                    branches.dirty -> askDirty = true
                    else -> useBranch("checkout")
                }
            },
            Modifier.fillMaxWidth().padding(Space.lg).heightIn(min = 52.dp),
            enabled = project != null,
        ) { Text(if (project != null) "Start chat" else "Pick a workspace to start") }
    }

    if (branchOpen && branches != null) {
        AlertDialog(
            onDismissRequest = { branchOpen = false },
            title = { Text("Branch") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    branches.list.forEach { b ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { branchPick = b; branchOpen = false },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(b + if (b == branches.current) " (now)" else "", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                            if (b == (branchPick ?: branches.current)) Icon(Icons.Rounded.Check, "Picked", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            },
            confirmButton = { TextButton({ branchOpen = false }) { Text("Cancel") } },
        )
    }
    if (askDirty) {
        AlertDialog(
            onDismissRequest = { askDirty = false },
            title = { Text("This workspace has changes") },
            text = { Text("Switch here: the changes stay in the files if they do not clash with ${branchPick}. Worktree: this chat gets its own folder and the changes stay on ${branches?.current}.") },
            confirmButton = { TextButton({ askDirty = false; useBranch("checkout") }) { Text("Switch here") } },
            dismissButton = { TextButton({ askDirty = false; useBranch("worktree") }) { Text("Use a worktree") } },
        )
    }
    if (finding) {
        AlertDialog(
            onDismissRequest = { finding = false },
            title = { Text("Find repos") },
            text = {
                val list = foundRepos
                when {
                    list == null -> Text("Looking for git repos…")
                    list.isEmpty() -> Text("No new repos found.")
                    else -> Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                        list.forEach { path ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { meowttyd.send("workspace-add", "path" to path); meowttyd.foundRepos.value = list - path }, verticalAlignment = Alignment.CenterVertically) {
                                Text(path.removePrefix("/root/"), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.small)
                                Icon(Icons.Rounded.Add, "Add ${path.substringAfterLast('/')}", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ finding = false }) { Text("Done") } },
        )
    }

    if (cloning) RepoSheet(meowttyd, projects.map { it.name }.toSet()) { cloning = false }

    trash?.let { p ->
        AlertDialog(
            onDismissRequest = { trash = null },
            title = { Text("Move ${p.name} to trash?") },
            text = { Text("The folder moves to ~/.local/share/meowtty/trash. Nothing is deleted. You can move it back from there.") },
            confirmButton = {
                TextButton({
                    meowttyd.send("project-trash", "name" to p.name)
                    trash = null
                }) { Text("Move to trash", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ trash = null }) { Text("Cancel") } },
        )
    }
}

/** One model in the open list. The brand slot stays empty when the maker has no mark, so the names line up. */
@Composable
internal fun ModelRow(name: String, brand: String?, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = Space.xxs).heightIn(min = 48.dp).clip(Corners.medium)
            .background(MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick).padding(horizontal = Space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hasBrandIcon(brand)) BrandIcon(brand!!, MaterialTheme.colorScheme.onSurfaceVariant, 16.dp) else Spacer(Modifier.width(Space.lg))
        Spacer(Modifier.width(Space.md))
        Text(name, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
        if (on) Icon(Icons.Rounded.Check, "Picked", tint = MaterialTheme.colorScheme.primary)
    }
}

/** A start folder that is not a project: the Linux system, or a folder by its path. */
@Composable
internal fun FolderRow(icon: ImageVector, title: String, summary: String, on: Boolean, arrow: Boolean? = null, compact: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (compact) 48.dp else 56.dp).clip(if (compact) Corners.medium else Corners.large).background(MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick).padding(horizontal = Space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(Space.md))
        Column(Modifier.weight(1f).padding(vertical = Space.sm)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            Text(summary, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (on) Icon(Icons.Rounded.Check, "Picked", tint = MaterialTheme.colorScheme.primary)
        if (arrow != null) {
            val turn by animateFloatAsState(if (arrow) 180f else 0f, tween(Motion.SMALL), label = "folder-arrow")
            Icon(Icons.Rounded.KeyboardArrowDown, if (arrow) "Hide the folders" else "Show the folders", Modifier.graphicsLayer { rotationZ = turn }, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}



/** One box for the OpenRouter key. It unlocks the free OpenRouter models in Claude Code and the OpenRouter provider in pi. */
@Composable
private fun OpenRouterSettings(hasKey: Boolean, onKey: (String) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var asking by remember { mutableStateOf(false) }
    if (LocalGlassStyle.current) GlassGroup(footer = "One key for many models, free ones too (openrouter.ai).") {
        row { GlassRow("Key", value = if (hasKey) "Set" else "None") }
        row { GlassActionRow(if (hasKey) "Change the key" else "Add a key") { asking = true } }
        if (hasKey) row { GlassActionRow("Remove the key", destructive = true) { onKey("") } }
    } else {
    Text(
        "One key for many models, free ones too (openrouter.ai).",
        color = muted, fontSize = TextSize.small,
    )
    Spacer(Modifier.height(Space.sm))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (hasKey) "Key set" else "No key", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
        if (hasKey) TextButton({ onKey("") }) { Text("Remove") }
        OutlinedButton({ asking = true }) { Text(if (hasKey) "Change" else "Add key") }
    }
    }
    if (asking) {
        var key by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("OpenRouter key") },
            text = {
                val clipboard = LocalContext.current.getSystemService(android.content.ClipboardManager::class.java)
                Column {
                    OutlinedTextField(
                        key, { key = it.trim() }, Modifier.fillMaxWidth(),
                        label = { Text("Key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    )
                    TextButton({ key = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty() }) { Text("Paste") }
                }
            },
            confirmButton = { TextButton({ onKey(key); asking = false }, enabled = key.length >= 10) { Text("Save") } },
            dismissButton = { TextButton({ asking = false }) { Text("Cancel") } },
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

/** A horizontal scroll that fades its edges. */
@Composable
internal fun Modifier.hScrollFaded(): Modifier {
    val state = rememberScrollState()
    return fadeEdges(state, true).horizontalScroll(state)
}

/** Backup and restore of everything in the app, as one encrypted file ([Backup]), in a folder that the user picks. */
@Composable
private fun BackupSettings() {
    val context = LocalContext.current
    val userland = remember { (context.applicationContext as App).userland }
    val distro = userland.installed.collectAsState().value
    val prefs = remember { context.getSharedPreferences("meowtty", android.content.Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var pass by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var withModels by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var restored by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<android.net.Uri?>(null) }
    var importPass by remember { mutableStateOf("") }
    var confirmSmall by remember { mutableStateOf(false) }
    var backUpAfterPick by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf(prefs.getString("backupDir", null)?.let(android.net.Uri::parse)) }

    fun run(label: String, work: suspend () -> Unit) {
        busy = true; failed = false; status = label
        scope.launch {
            try {
                withContext(Dispatchers.IO) { work() }
            } catch (e: Exception) {
                failed = true
                status = e.message ?: e.toString()
            } finally {
                busy = false
            }
        }
    }
    fun mb(bytes: Long) = "${bytes / (1 shl 20)} MB"

    /** Writes the backup as a new file in the folder [tree]. */
    fun backUp(tree: android.net.Uri) = run("Writing the backup…") {
        val r = context.contentResolver
        val parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree))
        val name = "meowtty-${java.time.LocalDateTime.now().toString().take(16).replace(':', '-')}.meowbak"
        val file = android.provider.DocumentsContract.createDocument(r, parent, "application/octet-stream", name)
            ?: error("The folder does not take a new file. Pick another folder.")
        val warn = try {
            r.openOutputStream(file)!!.use { out ->
                Backup.export(context, out, pass.toCharArray(), withModels) { status = "Writing the backup… ${mb(it)}" }
            }
        } catch (e: Exception) {
            runCatching { android.provider.DocumentsContract.deleteDocument(r, file) } // no half file stays in the folder
            throw e
        }
        status = "Saved $name." + (warn?.let { " $it" } ?: "")
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val rw = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(uri, rw) }
        prefs.edit().putString("backupDir", uri.toString()).apply()
        folder = uri
        // Only the "Pick a folder and back up" button backs up after the pick. Was: each folder pick started a backup.
        if (backUpAfterPick) backUp(uri)
        backUpAfterPick = false
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        confirmSmall = uri != null && runCatching { context.contentResolver.openInputStream(uri)!!.use { SmallBackup.isSmall(ByteArray(2).also { b -> it.read(b) }) } }.getOrDefault(false)
        confirm = uri
    }
    /** The folder name for the screen: the last part of the tree id ("primary:Download/Backups" gives "Download/Backups"). */
    val folderName = folder?.let { runCatching { android.provider.DocumentsContract.getTreeDocumentId(it).substringAfter(':').ifEmpty { "Phone storage" } }.getOrNull() }
    val canWrite = folder?.let { f -> context.contentResolver.persistedUriPermissions.any { it.uri == f && it.isWritePermission } } == true

    var small by remember { mutableStateOf(SmallBackup.mode(context)) }
    var lastSmall by remember { mutableStateOf(SmallBackup.last(context)) }
    fun smallNow() = run("Writing the small backup…") {
        val err = SmallBackup.run(context)
        lastSmall = SmallBackup.last(context)
        if (err != null) error(err)
        status = "Small backup saved."
    }
    if (LocalGlassStyle.current) {
        GlassGroup(header = "Back up", footer = "One encrypted file with everything of the app: the Linux systems, projects, chats, logins and settings. Keep the passphrase: nobody can recover it.") {
            row {
                Column(Modifier.padding(GlassTokens.gap), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        pass, { pass = it }, Modifier.fillMaxWidth(), enabled = !busy, placeholder = { Text("Passphrase") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), isError = pass.isNotEmpty() && pass.length < 8,
                        supportingText = if (pass.isNotEmpty() && pass.length < 8) { { Text("Use at least 8 characters.") } } else null,
                    )
                    OutlinedTextField(
                        again, { again = it }, Modifier.fillMaxWidth(), enabled = !busy, placeholder = { Text("Passphrase again") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), isError = again.isNotEmpty() && again != pass,
                        supportingText = if (again.isNotEmpty() && again != pass) { { Text("The two passphrases differ.") } } else null,
                    )
                }
            }
            row { GlassToggleRow("Include Local AI models", "1 to 5 GB for each model.", withModels, busy = busy) { withModels = it } }
            row { GlassRow("Folder", value = if (canWrite) folderName ?: "" else "None yet", chevron = true, enabled = !busy) { pickFolder.launch(null) } }
        }
        GlassButton(
            if (canWrite) "Back up everything" else "Pick a folder and back up", Modifier.fillMaxWidth(), prominent = true,
            enabled = !busy && distro != null && pass.length >= Backup.MIN_PASS && pass == again,
        ) { val f = folder; if (canWrite && f != null) backUp(f) else { backUpAfterPick = true; pickFolder.launch(null) } }
        Spacer(Modifier.height(GlassTokens.margin + GlassTokens.gap))
        GlassGroup(
            header = "Small backup",
            footer = "A plain file with settings, agent files, chats and unpushed work. It leaves out logins, keys and tokens: auth files, .env files and the provider files of pi and Oh My Pi. Automatic runs every night while the phone charges and keeps the newest ${SmallBackup.KEEP}.",
        ) {
            row {
                Box(Modifier.padding(GlassTokens.gap)) {
                    val names = SmallBackup.Mode.entries.associateBy { if (it == SmallBackup.Mode.Auto) "Automatic" else it.name }
                    GlassSegmented(names.keys.toList(), names.entries.first { it.value == small }.key) { k -> names[k]?.let { small = it; SmallBackup.setMode(context, it) } }
                }
            }
            if (lastSmall > 0) row { GlassRow("Last", value = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(lastSmall), java.time.ZoneId.systemDefault()).toString().take(16).replace('T', ' ')) }
            row { GlassActionRow(if (canWrite) "Back up now" else "Pick a folder above first", enabled = !busy && canWrite && distro != null && small != SmallBackup.Mode.Off) { smallNow() } }
        }
        GlassGroup(header = "Restore", footer = "Files with the same name are replaced. All sessions stop, and the app starts again.") {
            row { GlassActionRow("Choose a backup file", enabled = !busy) { importPass = ""; import.launch(arrayOf("*/*")) } }
        }
        status?.let { GlassGroup { row { GlassRow(it, destructive = failed, trailing = if (busy) ({ WorkingSpinner() }) else null) } } }
        if (restored) GlassButton("Start the app again", Modifier.fillMaxWidth(), prominent = true) { restartApp(context) }
    } else {
    Spacer(Modifier.height(Space.sm))
    Text(
        "One encrypted file with everything of the app: the Linux systems with their programs, projects, chats and logins, and the settings. A new phone needs no download after a restore.",
        color = muted, fontSize = TextSize.small,
    )

    SettingsCard(Modifier.padding(top = Space.lg)) {
        Text("Back up", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Text("Keep the passphrase: nobody can recover it.", color = muted, fontSize = TextSize.small, modifier = Modifier.padding(top = Space.xs))
        OutlinedTextField(
            pass, { pass = it }, Modifier.fillMaxWidth().padding(top = Space.md), enabled = !busy,
            label = { Text("Passphrase") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
            isError = pass.isNotEmpty() && pass.length < 8,
            supportingText = if (pass.isNotEmpty() && pass.length < 8) { { Text("Use at least 8 characters.") } } else null,
        )
        OutlinedTextField(
            again, { again = it }, Modifier.fillMaxWidth().padding(top = Space.sm), enabled = !busy, isError = again.isNotEmpty() && again != pass,
            label = { Text("Passphrase again") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
            supportingText = if (again.isNotEmpty() && again != pass) { { Text("The two passphrases differ.") } } else null,
        )
        Spacer(Modifier.height(Space.sm))
        SwitchRow("Include Local AI models", "1 to 5 GB for each model.", withModels, busy = busy) { withModels = it }
        Row(Modifier.fillMaxWidth().padding(top = Space.sm).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Folder, null, tint = muted, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(Space.md))
            Text(if (canWrite) folderName ?: "" else "No folder yet", Modifier.weight(1f), color = if (canWrite) MaterialTheme.colorScheme.onSurface else muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (canWrite) TextButton({ pickFolder.launch(null) }, enabled = !busy) { Text("Change") }
        }
        Button(
            { val f = folder; if (canWrite && f != null) backUp(f) else { backUpAfterPick = true; pickFolder.launch(null) } },
            Modifier.fillMaxWidth().padding(top = Space.sm).heightIn(min = 48.dp),
            enabled = !busy && distro != null && pass.length >= Backup.MIN_PASS && pass == again,
        ) { Text(if (canWrite) "Back up everything" else "Pick a folder and back up") }
    }

    // The small backup: settings, agent files, chats and unpushed work, as a plain file. It uses the folder of the backup above.
    SettingsCard(Modifier.padding(top = Space.lg)) {
        Text("Small backup", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Text(
            "A plain file with settings, agent files, chats and unpushed work of your repos. It leaves out logins, keys and tokens: auth files, .env files and the provider files of pi and Oh My Pi. The encrypted backup holds those. " +
                "Automatic backs up every night while the phone charges and keeps the newest ${SmallBackup.KEEP}.",
            color = muted, fontSize = TextSize.small, modifier = Modifier.padding(top = Space.xs),
        )
        Row(Modifier.fillMaxWidth().padding(top = Space.md), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            SmallBackup.Mode.entries.forEach { m ->
                Chip(if (m == SmallBackup.Mode.Auto) "Automatic" else m.name, small == m) { small = m; SmallBackup.setMode(context, m) }
            }
        }
        if (lastSmall > 0) Text(
            "Last: " + java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(lastSmall), java.time.ZoneId.systemDefault()).toString().take(16).replace('T', ' '),
            color = muted, fontSize = TextSize.small, modifier = Modifier.padding(top = Space.sm),
        )
        OutlinedButton(
            { smallNow() },
            Modifier.fillMaxWidth().padding(top = Space.md).heightIn(min = 48.dp),
            enabled = !busy && canWrite && distro != null && small != SmallBackup.Mode.Off,
        ) { Text(if (canWrite) "Back up now" else "Pick a folder above first") }
    }

    SettingsCard(Modifier.padding(top = Space.lg)) {
        Text("Restore", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Text(
            "Puts the backup back. Files with the same name are replaced. All sessions stop, and the app starts again.",
            color = muted, fontSize = TextSize.small, modifier = Modifier.padding(top = Space.xs),
        )
        OutlinedButton(
            { importPass = ""; import.launch(arrayOf("*/*")) },
            Modifier.fillMaxWidth().padding(top = Space.md).heightIn(min = 48.dp), enabled = !busy,
        ) { Text("Choose a backup file") }
    }

    status?.let {
        Spacer(Modifier.height(Space.lg))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            if (busy) Spacer(Modifier.width(Space.md))
            Text(it, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
    }
    if (restored) {
        Spacer(Modifier.height(Space.sm))
        Button({ restartApp(context) }, Modifier.heightIn(min = 48.dp)) { Text("Start the app again") }
    }
    }
    confirm?.let { uri ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (confirmSmall) "Restore this small backup?" else "Restore this backup?") },
            text = {
                Column {
                    Text("All sessions stop. Files with the same name are replaced.")
                    if (confirmSmall) Text(
                        "Settings, agent files and chats go back into the Linux system. The file has no logins and no keys: sign in to the agents again.",
                        Modifier.padding(top = Space.sm),
                    )
                    else OutlinedTextField(
                        importPass, { importPass = it }, Modifier.fillMaxWidth().padding(top = Space.lg),
                        label = { Text("Passphrase of the backup") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = confirmSmall || importPass.isNotEmpty(), onClick = {
                    confirm = null
                    if (confirmSmall) run("Restoring the small backup…") {
                        val d = distro ?: error("Install a Linux system first, then restore the small backup.")
                        val warn = context.contentResolver.openInputStream(uri)!!.use { SmallBackup.restore(context, d, it) { userland.stopAll() } }
                        restored = true
                        status = "Restored. Start the app again." + (warn?.let { " $it" } ?: "")
                    }
                    else run("Checking the passphrase…") {
                        val warn = context.contentResolver.openInputStream(uri)!!.use { input ->
                            Backup.import(context, distro, input, importPass.toCharArray(), beforeWrite = { userland.stopAll() }) { status = "Restoring… ${mb(it)}" }
                        }
                        restored = true
                        status = "Restored. Start the app again." + (warn?.let { " $it" } ?: "")
                    }
                }) { Text("Restore") }
            },
            dismissButton = { TextButton({ confirm = null }) { Text("Cancel") } },
        )
    }
}

/** Syncthing in the app's Linux system: install, start and stop, the device ID, and a link to its web page. A stop-gap until MeowTTY has its own sync. */
@Composable
internal fun SyncSettings() {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val userland = app.userland
    val prefs = remember { context.getSharedPreferences("meowtty", android.content.Context.MODE_PRIVATE) }
    val distro = userland.installed.collectAsState().value
    val scope = rememberCoroutineScope()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var installedNow by remember { mutableStateOf(userland.syncthingInstalled()) }
    val svcStates by app.services.states.collectAsState()
    var wanted by remember { mutableStateOf(prefs.getBoolean("sync", false)) }
    // The switch follows the service: the Sync page and the Services screen show the same thing.
    LaunchedEffect(svcStates["syncthing"]) { wanted = svcStates["syncthing"] == SvcState.Running || svcStates["syncthing"] == SvcState.Starting }
    var id by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var line by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }

    // While the page is open, ask Syncthing for its ID every 2 s.
    LaunchedEffect(wanted, installedNow) {
        while (true) {
            id = if (wanted && installedNow) userland.syncthingId() else null
            kotlinx.coroutines.delay(2000)
        }
    }
    Spacer(Modifier.height(Space.sm))
    if (distro == null) {
        Text("Install the Linux system first.", color = muted, fontSize = TextSize.small)
        return
    }
    Text(
        "Keeps folders the same on this phone and your computers.",
        color = muted, fontSize = TextSize.small,
    )
    Spacer(Modifier.height(Space.lg))
    if (!installedNow) {
        Button({
            busy = true; failed = false; line = "Installing…"
            scope.launch {
                val error = userland.installSyncthing { line = it }
                busy = false
                failed = error != null
                line = error ?: "Installed."
                installedNow = userland.syncthingInstalled()
                app.services.refreshFeatures()
            }
        }, enabled = !busy) { Text("Install Syncthing") }
    } else {
        val svcLogs by app.services.logs.collectAsState()
        val svcReasons by app.services.reasons.collectAsState()
        val runState = when {
            svcStates["syncthing"] == SvcState.Failed -> svcReasons["syncthing"] ?: "Failed. See the log below."
            id != null -> "Running"
            wanted -> "Starting… The log below shows what it does."
            else -> "Stopped"
        }
        SwitchRow("Run Syncthing", runState, wanted) { on ->
            wanted = on
            prefs.edit().putBoolean("sync", on).apply()
            if (on) app.services.start("syncthing") else app.services.stop("syncthing")
        }
        // The output of Syncthing, live, until it answers: a start that hangs or fails shows why.
        val stLog = svcLogs["syncthing"].orEmpty()
        var showLog by remember { mutableStateOf(false) }
        if (id != null && stLog.isNotEmpty()) TextButton({ showLog = !showLog }) { Text(if (showLog) "Hide the log" else "Show the log") }
        androidx.compose.animation.AnimatedVisibility(stLog.isNotEmpty() && (id == null || showLog)) { LogBox(stLog.takeLast(80), Modifier.padding(top = Space.md)) }
        if (id != null) {
            val api = remember(distro) { SyncApi(java.io.File(userland.root(distro), "root/.config/syncthing/config.xml")) }
            SyncPanel(api)
            TextButton({
                context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("http://127.0.0.1:$SYNC_PORT")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }, Modifier.padding(top = Space.lg)) { Text("Open the Syncthing web page (advanced)") }
        }
    }
    line?.let {
        Spacer(Modifier.height(Space.lg))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            if (busy) Spacer(Modifier.width(Space.md))
            Text(it, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface, fontSize = TextSize.small)
        }
    }
}

/** A setting with a title, one line about it, and a switch. The whole row toggles. */
@Composable
internal fun SwitchRow(title: String, summary: String, on: Boolean, busy: Boolean = false, change: (Boolean) -> Unit) {
    if (LocalGlassStyle.current) { GlassToggleRow(title, summary, on, busy, change); return }
    val view = androidx.compose.ui.platform.LocalView.current
    val onChange = { v: Boolean -> Haptic.toggle(view, v); change(v) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Corners.medium).toggleable(on, enabled = !busy, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = Space.sm)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface)
            if (summary.isNotEmpty()) Text(summary, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
        }
        // Padding before size: inside the size it squeezed the spinner to 10 x 18 dp, and the arc swung around off center.
        if (busy) CircularProgressIndicator(Modifier.padding(end = Space.sm).size(18.dp), strokeWidth = 2.dp)
        Switch(on, null, enabled = !busy)
    }
}

/** Tailscale in the app's Linux system: install, switch on, sign in, and the address. Programs in the Linux system use it through a proxy. */
@Composable
internal fun TailscaleSettings() {
    val context = LocalContext.current
    val userland = remember { (context.applicationContext as App).userland }
    val prefs = remember { context.getSharedPreferences("meowtty", android.content.Context.MODE_PRIVATE) }
    val distro = userland.installed.collectAsState().value
    val scope = rememberCoroutineScope()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var installedNow by remember { mutableStateOf(userland.tailscaleInstalled()) }
    val app = context.applicationContext as App
    val svcStates by app.services.states.collectAsState()
    val svcLogs by app.services.logs.collectAsState()
    val svcReasons by app.services.reasons.collectAsState()
    val tsId = "tailscale"
    val svc = svcStates[tsId]
    // The switch follows the service: this page and the Services screen show the same thing.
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

    LaunchedEffect(wanted, installedNow) {
        while (true) {
            status = if (wanted && installedNow) userland.tailscaleStatus() else null
            if (status?.state == "Running") loginUrl = null
            kotlinx.coroutines.delay(3000)
        }
    }
    Spacer(Modifier.height(Space.sm))
    if (distro == null) {
        Text("Install the Linux system first.", color = muted, fontSize = TextSize.small)
        return
    }
    Text(
        "Your tailnet for the Linux system (proxy socks5://127.0.0.1:$TS_SOCKS). Other apps need the Tailscale app.",
        color = muted, fontSize = TextSize.small,
    )
    Spacer(Modifier.height(Space.lg))
    if (!installedNow) {
        Button({
            busy = true; failed = false; line = "Installing…"
            scope.launch {
                val error = userland.installTailscale { line = it }
                busy = false; failed = error != null
                line = error ?: "Installed."
                installedNow = userland.tailscaleInstalled()
                app.services.refreshFeatures()
            }
        }, enabled = !busy) { Text("Install Tailscale") }
    } else {
        val runState = when {
            svc == SvcState.Failed -> svcReasons[tsId] ?: "Failed. See the log below."
            !wanted -> "Stopped"
            status == null -> "Starting… The log below shows what it does."
            status?.state == "Running" -> "Connected"
            status?.state == "NeedsLogin" -> "Needs sign-in"
            else -> status?.state ?: ""
        }
        SwitchRow("Run Tailscale", runState, wanted) { on ->
            wanted = on
            if (on) app.services.start(tsId) else { userland.stopTailscaleLogin(); app.services.stop(tsId) }
        }
        SwitchRow("Start with the app", "Tailscale starts each time MeowTTY starts.", autoStart) { on ->
            autoStart = on
            prefs.edit().putBoolean("ts", on).apply()
            app.services.refreshFeatures()
        }
        // The output of tailscaled, live, while it is not connected: a start that hangs shows why.
        val tsLog = svcLogs[tsId].orEmpty()
        var showLog by remember { mutableStateOf(false) }
        val connected = status?.state == "Running"
        if (connected && tsLog.isNotEmpty()) TextButton({ showLog = !showLog }) { Text(if (showLog) "Hide the log" else "Show the log") }
        androidx.compose.animation.AnimatedVisibility(tsLog.isNotEmpty() && (!connected || showLog)) { LogBox(tsLog.takeLast(80), Modifier.padding(top = Space.md)) }
        if (wanted && status?.state == "NeedsLogin") {
            Spacer(Modifier.height(Space.sm))
            if (loginUrl == null) Button({
                failed = false; line = "Waiting for the sign-in link…"
                scope.launch {
                    val error = userland.tailscaleLogin { loginUrl = it; line = null }
                    if (error != null) { failed = true; line = error }
                }
            }) { Text("Sign in") }
            loginUrl?.let { url ->
                Text("Open the link, sign in, and approve the device.", color = muted, fontSize = TextSize.small)
                Spacer(Modifier.height(Space.sm))
                Button({ context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text("Open the sign-in page") }
                CopyText("Copy link", url)
            }
        }
        status?.takeIf { it.state == "Running" }?.let { st ->
            SectionTitle("This device")
            st.name?.let { Text(it, color = MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace, fontSize = TextSize.small) }
            st.ip?.let { Text(it, color = MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace, fontSize = TextSize.small) }
            Spacer(Modifier.height(Space.sm))

            SectionTitle("SSH")
            SwitchRow("Tailscale SSH", if (st.ssh) "On" else "Off", st.ssh, busy = sshBusy) { on ->
                sshBusy = true
                scope.launch {
                    userland.tailscaleSsh(on)?.let { failed = true; line = it }
                    status = userland.tailscaleStatus()
                    sshBusy = false
                }
            }
            SwitchRow("Turn on at start", "SSH is on each time Tailscale starts with the app.", sshAuto) { on ->
                sshAuto = on
                prefs.edit().putBoolean("ts.ssh", on).apply()
            }
            val host = st.name?.substringBefore('.') ?: BuildConfig.TS_HOSTNAME
            Text(
                "From your tailnet: ssh root@$host",
                Modifier.padding(top = Space.sm), color = muted, fontSize = TextSize.caption,
            )
            CopyText("Copy the command", "ssh root@$host")
        }
    }
    line?.let {
        Spacer(Modifier.height(Space.lg))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            if (busy) Spacer(Modifier.width(Space.md))
            Text(it, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface, fontSize = TextSize.small)
        }
    }
}
