package com.spizganed.mtty.ui.glass
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.PowerSettingsNew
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DesktopWindows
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
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.Color

/**
 * The top of a session in the Glass style, one row: the sessions button at the start (it opens [SessionsDrawer]), the title in a
 * glass capsule, then the round buttons. The chat ([GlassChat]) and its terminal ([GlassTerminalBar]) both draw it, at the same
 * place. A switch between them changes only the content and the bottom; this bar stays.
 * A swipe on the title moves to the next (left) or the previous (right) session, as the address bar of Safari.
 * No sessions button when [onTab] is null or [tabs] is empty (a bubble: one session for each bubble).
 */
@Composable
internal fun GlassSessionTop(
    title: String, sub: String, subColor: androidx.compose.ui.graphics.Color, brand: String?,
    titleLabel: String, onTitle: () -> Unit,
    tabs: List<Session>, current: String?, onTab: ((Session) -> Unit)?,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    menu: @Composable () -> Unit = {},
    leading: @Composable RowScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val p = glassPaletteOf()
    val here = tabs.indexOfFirst { it.name == current }
    fun by(step: Int) { tabs.getOrNull(here + step)?.let { onTab?.invoke(it) } }
    val switches = onTab != null && tabs.size > 1
    // The chat shares this state with its swipe (LocalDrawerOpen); the terminal bar keeps its own.
    val ownDrawer = remember { mutableStateOf(false) }
    var drawer by (LocalDrawerOpen.current ?: ownDrawer)
    // Ours: the bottom edge of this bar, so the switch reveal leaves it in place (SwitchMemory.keepTop). Only the bar in front writes it.
    val memory = LocalSwitchMemory.current
    Row(
        modifier.fillMaxWidth().onGloballyPositioned { if (active) memory.keepTop = it.boundsInRoot().bottom }
            .padding(horizontal = GlassTokens.margin, vertical = MENU_TOP),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GlassTokens.gap),
    ) {
        val swipe = with(LocalDensity.current) { GlassTokens.hit.toPx() }
        if (onTab != null && tabs.isNotEmpty()) GlassMenuIconButton("Open sessions", unreadCount(tabs, current), { drawer = true })
        leading()
        val barShape = RoundedCornerShape(12.dp)
        val barBorder = if (p.content.red < 0.5f) GlassTokens.sheetBorder else p.separator
        Row(
            Modifier.weight(1f).pressScale(GlassMotion.PRESS_CARD).heightIn(min = GlassTokens.hit)
                .clip(barShape).background(p.group, barShape).border(1.dp, barBorder, barShape)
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
                // A title and a detail line fill the hit height exactly, so the bar is as high as the menu button.
                .padding(horizontal = GlassTokens.margin, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // The words take the whole pill and end in "…" when long. No chevron (the user asked: more room for the title).
            Column(Modifier.weight(1f)) {
                menu()
                FadeText(title, "title", active, Modifier) { Text(it, style = GlassTokens.headline, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (sub.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    brand?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, p.secondary, 14.dp) }
                    // The project icon of the chat before its folder (a shell has no brand, so no icon here).
                    if (brand != null) ProjectIconAt(tabs.firstOrNull { it.name == current }?.path, GlassTokens.detailIcon)
                    val ink by androidx.compose.animation.animateColorAsState(subColor, GlassMotion.fade(), label = "subInk")
                    FadeText(sub, "sub", active, Modifier.weight(1f, fill = false)) { Text(it, style = GlassTokens.caption1, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
        actions()
    }
    if (drawer && onTab != null) SessionsDrawer(tabs, current, onTab) { drawer = false }
}


/**
 * What the sessions drawer offers besides the sessions: a new chat or shell, the pages of the home, the desktop, a close for each
 * session, the earlier chats ([history]) and their resume. The app gives it ([MainActivity]); a bubble has no drawer. [page] takes
 * the id of a top page ([GLASS_TABS]).
 */
internal class SessionNav(
    val newChat: () -> Unit, val newShell: () -> Unit, val page: (String) -> Unit, val desktop: () -> Unit, val services: () -> Unit,
    /** [start] makes a new session (a shell, a sign-in window); the app opens it as soon as the session list has it. */
    val openNew: (start: () -> Unit) -> Unit,
    val close: (Session) -> Unit,
    val history: kotlinx.coroutines.flow.StateFlow<List<HistoryEntry>?>, val resume: (HistoryEntry) -> Unit,
    /** Opens a Settings page by its name ("Schedules", "Tunnel"). Null: the drawer shows no shortcut for it. */
    val settings: ((String) -> Unit)? = null,
    /** Opens the Usage screen. Null: the drawer shows no Usage shortcut. */
    val usage: (() -> Unit)? = null,
)

internal val LocalSessionNav = androidx.compose.runtime.staticCompositionLocalOf<SessionNav?> { null }

/** Ours: the earlier chats in the drawer. All of them are on the Chats page. */
internal const val DRAWER_RECENT = 5

/**
 * The open sessions in the order of the drawer and the Chats page: the ones that wait for you, then the working ones, then the
 * ones with a reply not seen yet ([unread]), then the rest. Inside a rank the order of mttyd stays (the order they opened).
 */
internal fun activeOrder(sessions: List<Session>, unread: Set<String>): List<Session> = sessions.sortedBy { s ->
    when { s.prompt != null -> 0; s.busy -> 1; s.name in unread -> 2; else -> 3 }
}

/**
 * The earlier chats of the drawer: the newest [DRAWER_RECENT], in one flat list (the user asked: no project to open first). A chat
 * that a session shows, a failed run and a chat that runs outside mtty are not in it.
 */
internal fun drawerRecent(sessions: List<Session>, history: List<HistoryEntry>, query: String = ""): List<HistoryEntry> {
    val open = sessions.mapNotNullTo(HashSet()) { it.chat }
    val q = query.trim()
    val all = history.asSequence().filter { it.id !in open && it.failed == null && !it.external }.sortedByDescending { it.modified }
    // A filter looks through every earlier chat; with none, the newest few show.
    if (q.isEmpty()) return all.take(DRAWER_RECENT).toList()
    return all.filter { it.title.contains(q, ignoreCase = true) || (folderName(it.cwd) ?: "").contains(q, ignoreCase = true) }.toList()
}

/** Ours: the blurred picture covers the screens after 1 / this of the slide; then the screens under it stop drawing. */
private const val BACKDROP_RAMP = 2.5f

/** Ours: a drag that moves the open drawer this share of its width to the start closes it on release. */
private const val DRAWER_CLOSE_SHARE = 0.33f

/**
 * The menu drawer: the one navigation of the app, from a chat, a terminal and every top page of the home. A glass panel slides in
 * from the start edge over a dim screen; a tap on the dim part or Back closes it. On top, every open session in one flat group,
 * the ones that need you first ([activeOrder]; a tap shows one, the close button closes it on the second tap): no project to
 * open first (the user asked). Under them the newest earlier chats ([drawerRecent]; a tap resumes one).
 * The shortcut grid under the header opens the top pages ([SessionNav]); [page] is the top page on screen (it is in the accent),
 * null over a session. The foot holds New Chat and Settings, in reach of the thumb.
 */
@Composable
internal fun SessionsDrawer(tabs: List<Session>, current: String?, onTab: (Session) -> Unit, page: String? = null, onClose: () -> Unit) {
    val nav = LocalSessionNav.current
    val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)
    val desktopRow = rememberPref(prefs, TABBAR_DESKTOP) { it.getBoolean(TABBAR_DESKTOP, false) }
    val history by (nav?.history ?: remember { kotlinx.coroutines.flow.MutableStateFlow<List<HistoryEntry>?>(null) }).collectAsState()
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val earlier = remember(tabs, history, query) { drawerRecent(tabs, history.orEmpty(), query) }
    val unread = unreadSessions()
    val active = remember(tabs, unread) { activeOrder(tabs, unread) }
    // The panel slides in from the start edge and slides back out on every close. A close after a drag leaves at the speed of the
    // finger ([flung], panel widths a second); a tap or Back runs the same spring from rest, so the slide shows the whole way.
    val slide = remember { androidx.compose.animation.core.Animatable(if (DrawerDrag.active) (DrawerDrag.fraction - 1f).coerceIn(-1f, 0f) else -1f) }
    var flung by remember { mutableStateOf(0f) }
    val leave = GlassMotion.drawerClose<Float>()
    FadeDialog(onClose, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false), exit = { slide.animateTo(-1f, leave, initialVelocity = flung) }, inWindow = true) { close ->
        val p = glassPaletteOf()
        val enter = GlassMotion.settle<Float>()
        // The drawer takes the focus away from a field, so the keyboard closes.
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        androidx.compose.runtime.LaunchedEffect(Unit) { focus.clearFocus() }
        // Opened by a swipe: the panel follows the finger until the release opens or closes it. Else it slides in.
        androidx.compose.runtime.LaunchedEffect(Unit) {
            if (DrawerDrag.active) {
                val open = androidx.compose.runtime.snapshotFlow { DrawerDrag.fraction to DrawerDrag.result }
                    .onEach { (f, _) -> slide.snapTo((f - 1f).coerceIn(-1f, 0f)) }.first { it.second != null }.second
                val vel = DrawerDrag.velocity
                DrawerDrag.clear()
                if (open == true) slide.animateTo(0f, enter, initialVelocity = vel.coerceAtLeast(0f))
                else { flung = vel.coerceAtMost(0f); close() }
            } else slide.animateTo(0f, enter)
        }
        // A horizontal drag anywhere (panel or scrim) moves the drawer 1:1 with the finger; releasing past a third or flinging left closes it.
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val density = LocalDensity.current
        var panelPx by remember { mutableStateOf(1f) }
        val gapPx = with(density) { GlassTokens.gap.toPx() }
        val drag = androidx.compose.foundation.gestures.rememberDraggableState { d -> scope.launch { slide.snapTo((slide.value + d / panelPx).coerceIn(-1f, 0f)) } }
        val flingPx = with(density) { DRAWER_FLING_DP.dp.toPx() }
        // The session whose close button waits for the second tap.
        var armed by remember { mutableStateOf<String?>(null) }
        val shape = RoundedCornerShape(GlassTokens.groupRadius)
        val dark = p.content.red < 0.5f
        val drawerFill = if (dark) GlassTokens.sheetSurface else p.content
        val drawerBorder = if (dark) GlassTokens.sheetBorder else p.separator
        // The screens behind blur with the slide (a blurred snapshot, OverlayHost); the blur goes when the drawer leaves.
        val host = LocalOverlay.current
        androidx.compose.runtime.LaunchedEffect(host) { androidx.compose.runtime.snapshotFlow { 1f + slide.value }.collect { host?.backdrop = (it * BACKDROP_RAMP).coerceIn(0f, 1f) } }
        androidx.compose.runtime.DisposableEffect(host) { host?.wantBackdrop = true; onDispose { host?.backdrop = 0f; host?.wantBackdrop = false } }
        val closing = LocalOverlayClosing.current
        Box(
            Modifier.fillMaxSize().then(
                if (!closing) Modifier.draggable(
                    drag, androidx.compose.foundation.gestures.Orientation.Horizontal,
                    onDragStopped = { v ->
                        if (slide.value < -DRAWER_CLOSE_SHARE || v < -flingPx) { flung = (v / panelPx).coerceAtMost(0f); close() }
                        else scope.launch { slide.animateTo(0f, enter, initialVelocity = (v / panelPx).coerceAtLeast(0f)) }
                    },
                ) else Modifier,
            ),
        ) {
            // The dim part: a tap closes the drawer. Drops click interception immediately while closing so taps pass through.
            Box(
                Modifier.fillMaxSize().graphicsLayer { alpha = (1f + slide.value).coerceIn(0f, 1f) }.background(GlassTokens.sheetScrim)
                    .then(
                        if (!closing) Modifier
                            .clickable(remember { MutableInteractionSource() }, null, role = Role.Button, onClick = close)
                            .semantics { contentDescription = "Close menu" }
                        else Modifier,
                    ),
            )
            Column(
                Modifier.fillMaxHeight().fillMaxWidth(DRAWER_SHARE).widthIn(max = DRAWER_WIDTH)
                    .onSizeChanged { panelPx = it.width.toFloat().coerceAtLeast(1f) }
                    .graphicsLayer {
                        val progress = (1f + slide.value).coerceIn(0f, 1f)
                        translationX = slide.value * (size.width + gapPx)
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                        scaleY = 0.94f + 0.06f * progress
                    }
                    .statusBarsPadding().navigationBarsPadding().padding(start = 8.dp, top = 8.dp, bottom = 8.dp)
                    .clip(shape).background(drawerFill)
                    .border(androidx.compose.foundation.BorderStroke(1.dp, drawerBorder), shape),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = GlassTokens.margin, end = GlassTokens.margin, top = GlassTokens.gap, bottom = Space.sm),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LogoHead(22, p.label)
                    Text("mtty", Modifier.weight(1f), style = GlassTokens.title2, color = p.label)
                    GlassIconButton(Icons.Rounded.Search, "Search chats", { searching = !searching; if (!searching) query = "" }, tint = if (searching) p.accent else null)
                    Spacer(Modifier.size(GlassTokens.hit))
                }
                if (searching) GlassSearchField(query, { query = it }, Modifier.padding(horizontal = GlassTokens.margin).padding(bottom = Space.sm), placeholder = "Search chats")
                if (nav != null && !searching) DrawerShortcuts(nav, page, desktopRow, prefs, close)
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = GlassTokens.margin).padding(bottom = GlassTokens.gap)
                        .animateContentSize(GlassMotion.settle()),
                ) {
                    // Flat rows, as the Claude app lists its chats: no card for each row. The session on screen has a soft pill.
                    if (tabs.isEmpty()) { if (!searching) GlassNote("No chat is open. Start one below.") }
                    else if (!searching) DrawerSection("Active") {
                        active.forEach { s ->
                            val harness = s.window.takeIf { it != "shell" }
                            val new = s.name in unread && s.name != current
                            val waiting = s.prompt != null
                            val state = when { waiting -> "Waiting for you"; s.busy -> "Working"; new -> "New reply"; harness == null -> "Shell"; else -> "Ready" }
                            val title = if (harness == null) s.title.ifBlank { s.name } else s.title.ifBlank { "New chat" }
                            DrawerRow(s.name == current) {
                                GlassRow(
                                    title, detail = if (harness == null) state else "${folderName(s.path) ?: "root"} · $state", copy = false, detailColor = if (waiting) p.accent else null, compact = true,
                                    detailIconPath = s.path.takeIf { harness != null },
                                    leading = { DrawerMark(harness, p.label) },
                                    trailing = {
                                      // The marks keep a gap: the working mark touched the unread dot and the close button.
                                      Row(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
                                        if (s.busy && !waiting) GlassSpinner()
                                        // Apple Mail: an accent dot marks what is new. The detail says "New reply" too.
                                        if (new) Box(Modifier.size(GlassTokens.unreadDot).clip(CircleShape).background(p.accent))
                                        if (nav != null) DrawerClose(title, armed == s.name) {
                                            if (armed == s.name) { armed = null; nav.close(s); if (s.name == current) close() } else armed = s.name
                                        }
                                      }
                                    },
                                ) { close(); if (s.name != current) onTab(s) }
                            }
                        }
                    }
                    if (searching && query.isNotBlank() && earlier.isEmpty()) GlassNote("No chat matches.")
                    if (earlier.isNotEmpty() || (nav != null && !searching)) DrawerSection("Recent") {
                        val now = System.currentTimeMillis()
                        earlier.forEach { e ->
                            DrawerRow(false) {
                                GlassRow(
                                    e.title.ifBlank { "Chat" }, detail = "${folderName(e.cwd) ?: "root"} · ${groupTime(e.modified, now)}", copy = false, compact = true,
                                    detailIconPath = e.cwd,
                                    leading = { DrawerMark(e.harness, p.secondary) },
                                ) { close(); nav?.resume?.invoke(e) }
                            }
                        }
                        if (nav != null) DrawerRow(false) { GlassRow("All Chats", copy = false, compact = true, chevron = true, leading = { Icon(Icons.Rounded.History, null, Modifier.size(GlassTokens.compactMark), tint = p.secondary) }) { close(); nav.page("chats") } }
                    }
                }
                if (nav != null) DrawerFoot(page, nav, close)
            }
            // One menu button moves with the drawer from the top bar's left spot to the drawer header's right spot.
            val marginPx = with(density) { GlassTokens.margin.toPx() }
            val hitPx = with(density) { GlassTokens.hit.toPx() }
            val closedY = with(density) { MENU_TOP.toPx() }
            val openY = with(density) { (8.dp + GlassTokens.gap).toPx() }
            Box(
                Modifier.statusBarsPadding().graphicsLayer {
                    val progress = (1f + slide.value).coerceIn(0f, 1f)
                    val openX = (panelPx - marginPx - hitPx).coerceAtLeast(marginPx)
                    translationX = marginPx + (openX - marginPx) * progress
                    translationY = closedY + (openY - closedY) * progress
                },
            ) {
                GlassMenuIconButton("Close menu", unreadCount(tabs, current), close, inDrawer = true)
            }
        }
    }
}

/** A section of the drawer: a small grey header over flat rows. */
@Composable
private fun DrawerSection(header: String, rows: @Composable ColumnScope.() -> Unit) {
    val p = glassPaletteOf()
    Text(glassTitle(header), Modifier.padding(start = GlassTokens.gap, top = GlassTokens.gap, bottom = Space.xs), style = GlassTokens.footnote, color = p.secondary)
    Column(Modifier.fillMaxWidth().animateContentSize(GlassMotion.settle()), content = rows)
    Spacer(Modifier.height(Space.sm))
}

/** A flat row of the drawer. [on]: the session or page on screen, under a soft pill that fades in and out. */
@Composable
private fun DrawerRow(on: Boolean, content: @Composable () -> Unit) {
    val p = glassPaletteOf()
    val fill by androidx.compose.animation.animateColorAsState(if (on) p.label.copy(alpha = GlassTokens.SELECTED) else Color.Transparent, GlassMotion.fade(), label = "drawerRow")
    Box(Modifier.pressScale(GlassMotion.PRESS_CARD).fillMaxWidth().clip(RoundedCornerShape(GlassTokens.fieldRadius)).background(fill)) { content() }
}

/** The mark of a session or an earlier chat in the drawer: the brand of its agent, or the terminal for a shell. */
@Composable
private fun DrawerMark(harness: String?, tint: Color) {
    val brand = harness?.takeIf { it != "shell" }?.let(::brandOfHarness)
    if (brand != null && hasBrandIcon(brand)) BrandIcon(brand, tint, GlassTokens.compactMark)
    else Icon(Icons.Rounded.Terminal, null, Modifier.size(GlassTokens.compactMark), tint = tint)
}

/** One shortcut of the drawer grid. [id] is the key in the pinned list. */
private class DrawerTile(val id: String, val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val on: Boolean, val ask: Boolean = false, val go: () -> Unit)

/** The pref of the pinned shortcut ids, comma separated. Unset: the smart defaults. */
private const val DRAWER_TILES = "drawer_tiles"

/**
 * The shortcut grid of the drawer: 4 columns, an icon above its label. Unset, it pins Terminal, Usage, Servers and Desktop (Storage
 * when the Desktop row is off in Settings, Appearance). "Customize" shows every shortcut: a tap pins or unpins one, saved in the pref.
 * A shortcut whose route the app does not give ([SessionNav.usage], [SessionNav.settings]) is not offered.
 */
@Composable
private fun DrawerShortcuts(nav: SessionNav, page: String?, desktopRow: Boolean, prefs: android.content.SharedPreferences, close: () -> Unit) {
    val p = glassPaletteOf()
    val all = remember(nav, page) {
        listOfNotNull(
            DrawerTile("terminal", "Terminal", Icons.Rounded.Terminal, false) { nav.newShell() },
            nav.usage?.let { go -> DrawerTile("usage", "Usage", Icons.Rounded.Speed, false) { go() } },
            DrawerTile("servers", "Servers", Icons.Rounded.Dns, false) { nav.services() },
            DrawerTile("storage", "Storage", Icons.Rounded.Storage, page == "storage") { if (page != "storage") nav.page("storage") },
            nav.settings?.let { go -> DrawerTile("scheduled", "Scheduled", Icons.Rounded.Schedule, false) { go("Schedules") } },
            DrawerTile("desktop", "Desktop", Icons.Rounded.DesktopWindows, false) { nav.desktop() },
            nav.settings?.let { go -> DrawerTile("tunnel", "Tunnel", Icons.Rounded.VpnLock, false) { go("Tunnel") } },
            DrawerTile("quit", "Quit mtty", Icons.Rounded.PowerSettingsNew, false, ask = true) {},
        )
    }
    var pinned by remember { mutableStateOf(prefs.getString(DRAWER_TILES, null)?.split(',')?.filter { it.isNotBlank() }) }
    val shown = pinned ?: listOf("terminal", "usage", "servers", if (desktopRow) "desktop" else "storage")
    var edit by remember { mutableStateOf(false) }
    var quitAsk by remember { mutableStateOf(false) }
    if (quitAsk) QuitDialog { quitAsk = false }
    val tiles = if (edit) all else all.filter { it.id in shown }
    val tileEdge = if (p.content.red < 0.5f) GlassTokens.sheetBorder else p.separator
    Row(Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin), verticalAlignment = Alignment.CenterVertically) {
        Text("Shortcuts", Modifier.weight(1f), style = GlassTokens.footnote, color = p.secondary)
        Box(
            Modifier.heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).clickable(role = Role.Button) { edit = !edit }.padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) { Text(if (edit) "Done" else "Customize", style = GlassTokens.footnote, color = p.accent) }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin).padding(bottom = Space.sm).animateContentSize(GlassMotion.settle()), verticalArrangement = Arrangement.spacedBy(GlassTokens.cardGap)) {
        tiles.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(GlassTokens.cardGap)) {
                row.forEach { t ->
                    val pin = t.id in shown
                    val ink = if (t.on || (edit && pin)) p.accent else p.label
                    val shape = RoundedCornerShape(GlassTokens.fieldRadius)
                    Column(
                        Modifier.weight(1f).pressScale(GlassMotion.PRESS_CARD).heightIn(min = 52.dp).clip(shape).background(p.group)
                            .border(1.dp, if (edit && pin) p.accent else tileEdge, shape)
                            .clickable(role = Role.Button) {
                                if (edit) {
                                    val next = if (pin) shown - t.id else shown + t.id
                                    pinned = next; prefs.edit().putString(DRAWER_TILES, next.joinToString(",")).apply()
                                } else if (t.ask) quitAsk = true else { close(); t.go() }
                            }
                            .semantics { contentDescription = if (edit) (if (pin) "Unpin ${t.label}" else "Pin ${t.label}") else t.label }
                            .padding(vertical = 6.dp, horizontal = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                    ) {
                        Icon(t.icon, null, Modifier.size(20.dp), tint = ink)
                        Text(t.label, style = GlassTokens.footnote, color = if (edit && !pin) p.secondary else ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                // A short last row keeps the tile width of the other rows.
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** The foot of the drawer, pinned under the list: New Chat (the main action), then Settings in the last row. */
@Composable
private fun DrawerFoot(page: String?, nav: SessionNav, close: () -> Unit) {
    val p = glassPaletteOf()
    Column(Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap)) {
        DrawerRow(false) { GlassRow("New Chat", copy = false, compact = true, leading = { Icon(Icons.Rounded.Add, null, Modifier.size(GlassTokens.compactMark), tint = p.accent) }) { close(); nav.newChat() } }
        DrawerRow(page == "settings") { GlassRow("Settings", copy = false, compact = true, leading = { Icon(Icons.Rounded.Settings, null, Modifier.size(GlassTokens.compactMark), tint = if (page == "settings") p.accent else p.secondary) }) { close(); if (page != "settings") nav.page("settings") } }
    }
}

/**
 * The close button of a drawer row. The first tap arms it: it turns red and says "Close". The second tap closes the session, so
 * a stray tap does not end a working agent.
 */
@Composable
private fun DrawerClose(title: String, armed: Boolean, onClick: () -> Unit) {
    val p = glassPaletteOf()
    val ink by androidx.compose.animation.animateColorAsState(if (armed) MaterialTheme.colorScheme.error else p.secondary, GlassMotion.fade(), label = "closeInk")
    Box(
        Modifier.pressScale().heightIn(min = GlassTokens.hit).widthIn(min = GlassTokens.hit).clip(RoundedCornerShape(50))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (armed) "Tap again to close $title" else "Close $title" },
        contentAlignment = Alignment.Center,
    ) {
        val inSpec = GlassMotion.fade<Float>()
        val outSpec = GlassMotion.fade<Float>()
        androidx.compose.animation.AnimatedContent(armed, label = "closeArm", transitionSpec = {
            androidx.compose.animation.fadeIn(inSpec) togetherWith androidx.compose.animation.fadeOut(outSpec) using androidx.compose.animation.SizeTransform(clip = false)
        }) { on ->
            if (on) Text("Close", Modifier.padding(horizontal = 8.dp), style = GlassTokens.footnote, color = ink)
            else Icon(Icons.Rounded.Close, null, Modifier.size(20.dp), tint = ink)
        }
    }
}

/**
 * The round "More" button at the end of a session bar: a menu with the actions that do not need a button of their own.
 * [content] gets `close` (it closes the menu) and `fromHere` (a switch between chat and terminal grows from this button).
 */
@Composable
internal fun GlassMoreButton(content: @Composable ColumnScope.(close: () -> Unit, fromHere: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var center by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val memory = LocalSwitchMemory.current
    Box(Modifier.onGloballyPositioned { center = it.boundsInRoot().center }) {
        GlassIconButton(Icons.Rounded.MoreHoriz, "More", { open = true })
        GlassDropdownMenu(open, { open = false }) { content({ open = false }, { memory.tapped = center }) }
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
    val inSpec = GlassMotion.fade<Float>()
    val outSpec = GlassMotion.fade<Float>()
    androidx.compose.animation.AnimatedContent(
        shown, modifier, label = "fadeText",
        transitionSpec = { androidx.compose.animation.fadeIn(inSpec) togetherWith androidx.compose.animation.fadeOut(outSpec) using androidx.compose.animation.SizeTransform(clip = false) },
    ) { content(it) }
}

/** Ours: the longest shell name in the shells pill, in characters. */
internal const val SESSION_TAB_MAX = 24

/**
 * The top of the terminal screen in the Glass style: the same bar as the chat ([GlassSessionTop]). The title opens
 * the session menu (Close Chat, search). A terminal window is a plain terminal: the bar has no way to a chat view.
 * No back button: system Back returns to Glass.
 */
@Composable
internal fun GlassTerminalBar(
    session: Session?, sessions: List<Session>, connected: Boolean, usage: Usage?, headless: Boolean,
    onUsage: () -> Unit, onClose: () -> Unit, onSearch: (() -> Unit)?, onTab: (Session) -> Unit,
    onOpenApp: (() -> Unit)? = null,
) {
    val p = glassPaletteOf()
    var menu by remember { mutableStateOf(false) }
    // The terminal of a session shows its replies too: it is read.
    SeenEffect(session?.name)
    val harness = session?.window?.takeIf { it != "shell" }
    val waiting = session?.prompt != null
    val sub = when {
        !connected -> "Not connected"
        // A shell: the title is its folder already.
        else -> if (harness == null) "Shell"
        // The same words as the chat: a switch changes nothing in the bar. The agent's own screen shows its model.
        else chatSubtitle(folderName(session?.path), waiting)
    }
    GlassSessionTop(
        title = if (harness != null) chatTitle(session?.title) else session?.title?.ifBlank { null } ?: session?.name ?: "mtty",
        sub = sub, subColor = if (!connected) MaterialTheme.colorScheme.error else if (waiting) p.accent else p.secondary,
        brand = harness?.let(::brandOfHarness), titleLabel = "Chat options", onTitle = { menu = true },
        tabs = sessions, current = session?.name, onTab = onTab,
        menu = { SessionMenu(menu, { menu = false }, if (harness != null) "Close Chat" else "Close Shell", onClose, onSearch) },
    ) {
        // A bubble: the cat opens the app on this session (as in the bubble chat), before the usage ring.
        if (onOpenApp != null) GlassOpenAppButton(onOpenApp)
        // A shell window has no chat and no usage: no usage button.
        if (harness != null && (headless || usage != null)) GlassUsageButton(usage, onUsage)
    }
}
