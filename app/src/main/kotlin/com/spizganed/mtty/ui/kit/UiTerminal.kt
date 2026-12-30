package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.Color

/**
 * The top of a session, one row: the menu button at the start (it opens the [SideMenu]), the title as plain text, then the
 * buttons. The chat ([UiChat]) and its terminal ([UiTerminalBar]) both draw it, at the same
 * place. A switch between them changes only the content and the bottom; this bar stays.
 * A swipe on the title moves to the next (left) or the previous (right) session, as the address bar of Safari.
 * No menu button in a bubble ([LocalSideMenu] is null there): it shows one session.
 */
@Composable
internal fun UiSessionTop(
    title: String, sub: String, subColor: androidx.compose.ui.graphics.Color,
    titleLabel: String, onTitle: () -> Unit,
    tabs: List<Session>, current: String?, onTab: ((Session) -> Unit)?,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    menu: @Composable () -> Unit = {},
    leading: @Composable RowScope.() -> Unit = {},
    subMark: (@Composable () -> Unit)? = null,
    /** The context of the chat ([contextWords]), at the end of the line under the title. */
    context: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val p = uiPaletteOf()
    val here = tabs.indexOfFirst { it.name == current }
    fun by(step: Int) { tabs.getOrNull(here + step)?.let { onTab?.invoke(it) } }
    val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)
    val holds = rememberPref(prefs, SwitchWays.HOLD) { SwitchWays.on(it, SwitchWays.HOLD) }
    val switches = onTab != null && tabs.size > 1 && rememberPref(prefs, SwitchWays.TITLE) { SwitchWays.on(it, SwitchWays.TITLE) }
    val sideMenu = LocalSideMenu.current
    // Ours: the bottom edge of this bar, so the switch reveal leaves it in place (SwitchMemory.keepTop). Only the bar in front writes it.
    val memory = LocalSwitchMemory.current
    val spots = LocalDialogSpots.current
    Row(
        modifier.fillMaxWidth().onGloballyPositioned { if (active) { memory.keepTop = it.boundsInRoot().bottom; spots?.bar = memory.keepTop } }
            .padding(horizontal = UiTokens.margin, vertical = MENU_TOP),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap),
    ) {
        val swipe = with(LocalDensity.current) { UiTokens.hit.toPx() }
        if (sideMenu != null) Box(if (holds) Modifier.quickHold(sideMenu) else Modifier) { UiMenuIconButton("Open menu", menuNews(tabs, current), onHold = if (holds) ({ sideMenu.quick = true }) else null, onClick = sideMenu::open) }
        leading()
        Row(
            Modifier.weight(1f).pressScale(UiMotion.PRESS_CARD).heightIn(min = UiTokens.hit).clip(Corners.row)
                .then(if (switches) Modifier.pointerInput(here, tabs.size) {
                    var dx = 0f
                    detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = { if (kotlin.math.abs(dx) > swipe) by(if (dx < 0) 1 else -1) }) { c, d -> c.consume(); dx += d }
                }.semantics {
                    customActions = listOfNotNull(
                        tabs.getOrNull(here + 1)?.let { CustomAccessibilityAction("Next chat") { by(1); true } },
                        tabs.getOrNull(here - 1)?.let { CustomAccessibilityAction("Previous chat") { by(-1); true } },
                    )
                } else Modifier)
                .sessionMenu(titleLabel, onTitle)
                // A title and a detail line fill the hit height.
                .padding(horizontal = Space.xs, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                menu()
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xxs)) {
                    FadeText(title, "title", active, Modifier.weight(1f, fill = false)) { Text(it, style = UiTokens.headline, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    // The sign that the title opens something.
                    Icon(androidx.compose.material.icons.Icons.Rounded.ExpandMore, null, Modifier.size(UiTokens.rowChevron), tint = p.secondary)
                }
                if (sub.isNotEmpty() || subMark != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    ProjectIconAt(tabs.firstOrNull { it.name == current }?.path, UiTokens.detailIcon)
                    subMark?.invoke()
                    val ink by androidx.compose.animation.animateColorAsState(subColor, UiMotion.fade(), label = "subInk")
                    FadeText(sub, "sub", active, Modifier.weight(1f, fill = false)) { Text(it, style = UiTokens.caption1, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    tabs.firstOrNull { it.name == current }?.startedAt?.takeIf { it > 0 }?.let { OpenFor(it, ink, "· ", active) }
                    context?.let { Text("· $it", style = UiTokens.caption1, color = p.secondary, maxLines = 1, softWrap = false) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), content = actions)
    }
}


/**
 * What the sessions drawer offers besides the sessions: a new chat or shell, the pages of the home, the desktop, a close for each
 * session, and the wake of an earlier chat ([resume]). The app gives it ([MainActivity]); a bubble has no drawer. [page] takes
 * the id of a top page ([GLASS_TABS]), or [PAGE_CHAT] with the bottom bar on.
 */
internal class SessionNav(
    /** Opens the home to start a chat in [folder]. Null: the folder of the chat on screen, else the last one. */
    val newChat: (folder: String?) -> Unit, val newShell: () -> Unit, /** The terminal that is open, else a new one. */ val terminal: () -> Unit, val page: (String) -> Unit, val desktop: () -> Unit, val services: () -> Unit,
    /** [start] makes a new session (a shell, a sign-in window); the app opens it as soon as the session list has it. */
    val openNew: (start: () -> Unit) -> Unit,
    val close: (Session) -> Unit,
    val resume: (HistoryEntry) -> Unit,
    /** Opens a Settings page by its name ("Schedules", "Tunnel"). Null: the drawer shows no shortcut for it. */
    val settings: ((String) -> Unit)? = null,
    /** Opens the usage of all accounts. Null: the drawer shows no Usage shortcut. */
    val usage: (() -> Unit)? = null,
)

internal val LocalSessionNav = androidx.compose.runtime.staticCompositionLocalOf<SessionNav?> { null }

/**
 * The open sessions in the order of the drawer, by [ChatStatus]. Inside a rank the order of mttyd stays (the order they opened).
 */
internal fun activeOrder(sessions: List<Session>, unread: Set<String>): List<Session> = sessions.sortedBy { s -> chatStatus(s, s.name in unread) }

/**
 * The round "More" button at the end of a session bar: a menu with the actions that do not need a button of their own.
 * [content] gets `close` (it closes the menu) and `fromHere` (a switch between chat and terminal grows from this button).
 */
@Composable
internal fun UiMoreButton(content: @Composable ColumnScope.(close: () -> Unit, fromHere: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var center by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val memory = LocalSwitchMemory.current
    Box(Modifier.onGloballyPositioned { center = it.boundsInRoot().center }) {
        UiIconButton(Icons.Rounded.MoreHoriz, "More", { open = true })
        UiDropdownMenu(open, { open = false }) { content({ open = false }, { memory.tapped = center }) }
    }
}

/**
 * A label that cross-fades to its new words: a tab switch or a new model does not change it in one frame. The first words come
 * from the bar before ([SwitchMemory.words]), so a new screen fades from the old label. [key] names the label.
 */
@Composable
private fun FadeText(text: String, key: String, active: Boolean, modifier: Modifier, content: @Composable (String) -> Unit) {
    val memory = LocalSwitchMemory.current
    var shown by remember { mutableStateOf(memory.words[key] ?: text) }
    androidx.compose.runtime.LaunchedEffect(text) { shown = text }
    if (active) androidx.compose.runtime.SideEffect { memory.words[key] = text }
    val swap = UiMotion.swap()
    androidx.compose.animation.AnimatedContent(
        shown, modifier, label = "fadeText",
        transitionSpec = { swap },
    ) { content(it) }
}

/** Ours: the longest shell name in the shells pill, in characters. */
internal const val SESSION_TAB_MAX = 24

/** The chat of the shell [session], when it is open. */
private fun chatOf(session: Session?, sessions: List<Session>) =
    if (session?.window != SHELL) null else sessions.firstOrNull { it.name == session.name.substringBefore("-shell") && it.window != SHELL }

/** The other terminals of the chat or the folder of the shell [session], with itself. */
private fun shellsOf(session: Session?, sessions: List<Session>): List<Session> {
    if (session?.window != SHELL) return emptyList()
    val base = session.name.substringBefore("-shell")
    return sessions.filter { it.window == SHELL && (it.name == "$base-shell" || it.name.startsWith("$base-shell-") || it.path == session.path) }
}

/**
 * The top of the terminal screen in the Glass style: the same bar as the chat ([UiSessionTop]). The title opens the menu with all
 * actions ([TerminalMenu]), as in the chat. No back button: system Back returns to Glass.
 */
@Composable
internal fun UiTerminalBar(
    session: Session?, sessions: List<Session>, connected: Boolean, usage: Usage?,
    onUsage: () -> Unit, onMenu: () -> Unit, menu: @Composable () -> Unit, onTab: (Session) -> Unit,
    onCloseTab: (String) -> Unit,
    onNewTab: (() -> Unit)? = null,
    onOpenApp: (() -> Unit)? = null, inView: Boolean = true,
) {
    // The terminal of a session shows its replies too: it is read.
    SeenEffect(session?.name.takeIf { inView })
    val harness = session?.window?.takeIf { it != SHELL }
    val status = session?.let { chatStatus(it, false) } ?: ChatStatus.Idle
    val sub = when {
        !connected -> "Not connected"
        harness == null -> shortPath(session?.path)
        // The same words as the chat: a switch changes nothing in the bar. The agent's own screen shows its model.
        else -> chatSubtitle(folderName(session?.path), session?.let { statusWords(it, status) })
    }
    val parentChat = chatOf(session, sessions)
    val shellTabs = shellsOf(session, sessions)
    Column(Modifier.fillMaxWidth()) {
        UiSessionTop(
            // mttyd titles a shell with its session name ("root-2-shell-2"): say its tab number instead.
            title = if (harness != null) chatTitle(session?.title) else session?.title?.takeIf { it.isNotBlank() && it != session.name }
                ?: if (shellTabs.size > 1) "Terminal ${shellTabs.indexOfFirst { it.name == session?.name } + 1}" else "Terminal",
            sub = sub, subColor = if (!connected) MaterialTheme.colorScheme.error else statusColor(status),
            titleLabel = if (harness != null) "Chat options" else "Terminal options", onTitle = onMenu, menu = menu,
            tabs = sessions, current = session?.name, onTab = onTab, context = contextWords(usage).takeIf { harness != null },
        ) {
            if (onNewTab != null) UiIconButton(Icons.Rounded.Add, "New Terminal", onNewTab)
            // A bubble: the cat opens the app on this session (as in the bubble chat), before the limit.
            if (onOpenApp != null) UiOpenAppButton(onOpenApp)
            // A shell window has no chat and no usage.
            if (harness != null) UiLimitButton(usage, onUsage)
        }
        // One terminal needs no strip: its chat is in the menu of the title.
        if (shellTabs.size > 1) Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin).padding(bottom = Space.sm),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (parentChat != null) TabPill("Chat", UiIcons.Chat, false, { onTab(parentChat) })
            shellTabs.forEachIndexed { i, tab ->
                val active = tab.name == session?.name
                TabPill("${i + 1}", UiIcons.Terminal, active, { if (!active) onTab(tab) }, if (!active) null else ({
                    // The tab in front closes: its neighbour shows first, so the terminal screen stays.
                    onTab(shellTabs.getOrNull(i + 1) ?: shellTabs[i - 1])
                    onCloseTab(tab.name)
                }))
            }
        }
        Box(Modifier.fillMaxWidth().height(UiTokens.hairline).background(uiPaletteOf().separator))
    }
}

/** A tab of the terminal strip. [onClose]: the small x at its end; only the tab in front has it, so a tap to switch never closes one. */
@Composable
private fun TabPill(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, active: Boolean, onClick: () -> Unit, onClose: (() -> Unit)? = null) {
    val p = uiPaletteOf()
    val ink by androidx.compose.animation.animateColorAsState(if (active) p.label else p.secondary, UiMotion.fade(), label = "tabInk")
    val fill by androidx.compose.animation.animateColorAsState(if (active) p.control else p.control.copy(alpha = 0f), UiMotion.fade(), label = "tabFill")
    val name = if (icon == UiIcons.Terminal) "Terminal $label" else label
    Row(
        Modifier.pressScale(UiMotion.PRESS_PILL).height(UiTokens.composerButton).glass(Corners.pill, tint = fill)
            .selectable(active, role = Role.Tab, onClick = onClick).semantics { contentDescription = name }
            .padding(start = Space.md, end = if (onClose == null) Space.md else 0.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, Modifier.size(UiTokens.menuMark), tint = ink)
        Text(label, style = UiTokens.subhead.copy(fontWeight = if (active) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal), color = ink, maxLines = 1)
        if (onClose != null) Box(
            Modifier.size(UiTokens.composerButton).clip(Corners.pill).clickable(role = Role.Button, onClick = onClose).semantics { contentDescription = "Close $name" },
            contentAlignment = Alignment.Center,
        ) { Icon(UiIcons.Close, null, Modifier.size(UiTokens.pillIcon), tint = MaterialTheme.colorScheme.error) }
    }
}

/** The menu of the terminal title: everything to do with this terminal, as the menu of a chat. */
@Composable
internal fun TerminalMenu(link: Mttyd, term: Term, window: SessionWindow, host: SessionHost, session: Session?, onTab: (Session) -> Unit) {
    fun close() { window.terminalMenu = false }
    // The terminal under the menu closed or changed by itself.
    LaunchedEffect(session?.name) { close() }
    UiDropdownMenu(window.terminalMenu, { close(); term.view.requestFocus() }) {
        val context = androidx.compose.ui.platform.LocalContext.current
        val view = androidx.compose.ui.platform.LocalView.current
        val sessions by link.sessions.collectAsState()
        val shell = session?.window == SHELL
        val pick = { go: () -> Unit -> { close(); go() } }
        if (host.tabs) chatOf(session, sessions)?.let { chat -> UiMenuItem("Show Chat", UiIcons.Chat, onClick = pick { onTab(chat) }) }
        if (session != null && !shell) UiMenuItem("Usage", UiIcons.Usage, onClick = pick { window.usageOpen = true })
        UiMenuItem("Search", Icons.Rounded.Search, onClick = pick { term.finding.value = true })
        UiMenuItem("Copy All", Icons.Rounded.ContentCopy, onClick = pick { term.copyAll(); Haptic.confirm(view); term.view.requestFocus() })
        // Ctrl+L: the shell draws a clean screen and keeps the line in work. The program of an agent has its own screen.
        if (shell) UiMenuItem("Clear Screen", Icons.Rounded.CleaningServices, onClick = pick { term.type(keyBytes("^L")); term.view.requestFocus() })
        val (sp, set) = rememberTermSize(context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE))
        UiMenuItem("Text Size", Icons.Rounded.FormatSize, trailing = { UiStepper(sp > TermPrefs.SIZES.first, sp < TermPrefs.SIZES.last, { set(sp - 1) }, { set(sp + 1) }) }) {}
        UiMenuItem("Terminal Settings", UiIcons.Settings, onClick = pick { host.openSettings("Windows") })
        MenuLine()
        UiMenuItem(if (shell) "Close Terminal" else "Close Chat", UiIcons.Close, destructive = true, onClick = pick { session?.name?.let(link::kill); host.onClosed() })
    }
}

/** The text size of the terminal in sp, and how to change it. */
@Composable
private fun rememberTermSize(prefs: android.content.SharedPreferences): Pair<Int, (Int) -> Unit> {
    val context = androidx.compose.ui.platform.LocalContext.current
    return TermPrefs.sp(context, rememberPref(prefs, TermPrefs.SIZE) { TermPrefs.px(context, it) }) to { to -> prefs.edit().putInt(TermPrefs.SIZE, TermPrefs.px(context, to)).apply() }
}

/** The text size of the terminal in Settings, in steps of 1 sp. */
@Composable
internal fun TermSizeRow(prefs: android.content.SharedPreferences) {
    val (sp, set) = rememberTermSize(prefs)
    UiRow("Text size", icon = Icons.Rounded.FormatSize, value = "$sp", trailing = {
        UiStepper(sp > TermPrefs.SIZES.first, sp < TermPrefs.SIZES.last, { set(sp - 1) }, { set(sp + 1) })
    })
}
