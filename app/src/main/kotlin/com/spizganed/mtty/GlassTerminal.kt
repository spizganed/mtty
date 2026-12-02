package com.spizganed.mtty

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.rounded.Settings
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
    modelBrand: String? = null,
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
        if (onTab != null && tabs.isNotEmpty()) GlassMenuIconButton("Open sessions", unreadCount(tabs, current)) { drawer = true }
        leading()
        Row(
            Modifier.weight(1f).pressScale(GlassMotion.PRESS_CARD).heightIn(min = GlassTokens.hit).glass(RoundedCornerShape(50))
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
                    modelBrand?.takeIf { it != brand && hasBrandIcon(it) }?.let { BrandIcon(it, p.secondary, 14.dp) }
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
    val close: (Session) -> Unit,
    val history: kotlinx.coroutines.flow.StateFlow<List<HistoryEntry>?>, val resume: (HistoryEntry) -> Unit,
)

internal val LocalSessionNav = androidx.compose.runtime.staticCompositionLocalOf<SessionNav?> { null }

/** Ours: the earlier chats in the drawer. All of them are on the Chats page. */
internal const val DRAWER_RECENT = 5

/**
 * The open sessions in the order of the drawer and the Chats page: the ones that wait for you, then the working ones, then the
 * ones with a reply not seen yet ([unread]), then the rest. Inside a rank the order of mttyd stays (the order they opened).
 */
internal fun activeOrder(sessions: List<Session>, unread: Set<String>): List<Session> = sessions.sortedBy { s ->
    when { s.prompt != null || s.waiting != null -> 0; s.busy -> 1; s.name in unread -> 2; else -> 3 }
}

/**
 * The earlier chats of the drawer: the newest [DRAWER_RECENT], in one flat list (the user asked: no project to open first). A chat
 * that a session shows, a failed run and a chat that runs outside mtty are not in it.
 */
internal fun drawerRecent(sessions: List<Session>, history: List<HistoryEntry>): List<HistoryEntry> {
    val open = sessions.mapNotNullTo(HashSet()) { it.chat }
    return history.asSequence().filter { it.id !in open && it.failed == null && !it.external }.sortedByDescending { it.modified }.take(DRAWER_RECENT).toList()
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
 * The actions sit at the foot, in reach of the thumb: New Chat, New Shell, the Desktop (Settings, Appearance) and the top pages
 * of the home ([SessionNav]); [page] is the top page on screen (it is in the accent), null over a session.
 */
@Composable
internal fun SessionsDrawer(tabs: List<Session>, current: String?, onTab: (Session) -> Unit, page: String? = null, onClose: () -> Unit) {
    val nav = LocalSessionNav.current
    val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)
    val desktopRow = rememberPref(prefs, TABBAR_DESKTOP) { it.getBoolean(TABBAR_DESKTOP, false) }
    val history by (nav?.history ?: remember { kotlinx.coroutines.flow.MutableStateFlow<List<HistoryEntry>?>(null) }).collectAsState()
    val earlier = remember(tabs, history) { drawerRecent(tabs, history.orEmpty()) }
    val unread = unreadSessions()
    // The panel slides in from the start edge and slides back out on every close. A close after a drag leaves at the speed of the
    // finger ([flung], panel widths a second); a tap or Back runs the same spring from rest, so the slide shows the whole way.
    val slide = remember { androidx.compose.animation.core.Animatable(-1f) }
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
                    .onEach { (f, _) -> slide.snapTo(f - 1f) }.first { it.second != null }.second
                DrawerDrag.clear()
                if (open == true) slide.animateTo(0f, enter) else close()
            } else slide.animateTo(0f, enter)
        }
        // A drag to the start on the panel moves it with the finger; a release past a third of its width, or a fling, closes it.
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        var panelPx by remember { mutableStateOf(1f) }
        val drag = androidx.compose.foundation.gestures.rememberDraggableState { d -> scope.launch { slide.snapTo((slide.value + d / panelPx).coerceIn(-1f, 0f)) } }
        val flingPx = with(androidx.compose.ui.platform.LocalDensity.current) { DRAWER_FLING_DP.dp.toPx() }
        // The session whose close button waits for the second tap.
        var armed by remember { mutableStateOf<String?>(null) }
        // A floating panel, inset from the edges as the sidebar of iPadOS. A dark see-through fill with the glass edge: the glass
        // tint over the ground made it look almost white on a black screen (the user).
        val shape = RoundedCornerShape(GlassTokens.groupRadius)
        // The screens behind blur with the slide (a blurred snapshot, OverlayHost); the blur goes when the drawer leaves.
        val host = LocalOverlay.current
        androidx.compose.runtime.LaunchedEffect(host) { androidx.compose.runtime.snapshotFlow { 1f + slide.value }.collect { host?.backdrop = (it * BACKDROP_RAMP).coerceIn(0f, 1f) } }
        androidx.compose.runtime.DisposableEffect(host) { host?.wantBackdrop = true; onDispose { host?.backdrop = 0f; host?.wantBackdrop = false } }
        Box(Modifier.fillMaxSize()) {
            // The dim part: a tap closes the drawer.
            Box(
                Modifier.fillMaxSize().graphicsLayer { alpha = 1f + slide.value }.background(GlassTokens.scrim)
                    .clickable(remember { MutableInteractionSource() }, null, role = Role.Button, onClick = close)
                    .semantics { contentDescription = "Close Sessions" },
            )
            Column(
                Modifier.fillMaxHeight().fillMaxWidth(DRAWER_SHARE).widthIn(max = DRAWER_WIDTH)
                    .onSizeChanged { panelPx = it.width.toFloat().coerceAtLeast(1f) }
                    .draggable(drag, androidx.compose.foundation.gestures.Orientation.Horizontal, onDragStopped = { v ->
                        if (slide.value < -DRAWER_CLOSE_SHARE || v < -flingPx) { flung = (v / panelPx).coerceAtMost(0f); close() } else slide.animateTo(0f, enter)
                    })
                    .graphicsLayer { translationX = slide.value * (size.width + GlassTokens.gap.toPx()) }
                    .statusBarsPadding().navigationBarsPadding().padding(start = 8.dp, top = 8.dp, bottom = 8.dp)
                    .clip(shape).background(p.content.copy(alpha = GlassTokens.DRAWER_FILL_BLUR))
                    .border(androidx.compose.foundation.BorderStroke(1.dp, glassEdgeBrush(p)), shape),
            ) {
                Text("Sessions", Modifier.padding(start = 20.dp, end = GlassTokens.margin, top = 20.dp, bottom = Space.sm), style = GlassTokens.title2, color = p.label)
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp).padding(bottom = GlassTokens.gap)
                        .animateContentSize(GlassMotion.settle()),
                ) {
                    // Flat rows, as the Claude app lists its chats: no card for each row. The session on screen has a soft pill.
                    if (tabs.isEmpty()) GlassNote("No chat is open. Start one below.")
                    else DrawerSection("Active") {
                        activeOrder(tabs, unread).forEach { s ->
                            val harness = s.window.takeIf { it != "shell" }
                            val new = s.name in unread && s.name != current
                            val waiting = s.prompt != null || s.waiting != null
                            val state = when { waiting -> "Waiting for you"; s.busy -> "Working"; new -> "New reply"; harness == null -> "Shell"; else -> "Ready" }
                            val title = if (harness == null) s.title.ifBlank { s.name } else s.title.ifBlank { "New chat" }
                            DrawerRow(s.name == current) {
                                GlassRow(
                                    title, detail = if (harness == null) state else "${folderName(s.path) ?: "root"} · $state", copy = false, detailColor = if (waiting) p.accent else null, compact = true,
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
                    if (earlier.isNotEmpty()) DrawerSection("History") {
                        val now = System.currentTimeMillis()
                        earlier.forEach { e ->
                            DrawerRow(false) {
                                GlassRow(
                                    e.title.ifBlank { "Chat" }, detail = "${folderName(e.cwd) ?: "root"} · ${groupTime(e.modified, now)}", copy = false, compact = true,
                                    leading = { DrawerMark(e.harness, p.secondary) },
                                ) { close(); nav?.resume?.invoke(e) }
                            }
                        }
                        if (nav != null) DrawerRow(false) { GlassRow("All Chats and Search", copy = false, compact = true, chevron = true, leading = { Icon(Icons.Rounded.History, null, Modifier.size(GlassTokens.compactMark), tint = p.secondary) }) { close(); nav.page("chats") } }
                    }
                    // The other top pages and the tools used often, as the Claude app lists "More": one tap from any screen.
                    if (nav != null) DrawerSection("More") {
                        GLASS_TABS.filter { it.id != "chats" && it.id != "settings" }.forEach { t ->
                            DrawerRow(t.id == page) { GlassRow(t.label, copy = false, compact = true, leading = { Icon(t.icon, null, Modifier.size(GlassTokens.compactMark), tint = p.secondary) }) { close(); if (t.id != page) nav.page(t.id) } }
                        }
                        DrawerRow(false) { GlassRow("Servers", copy = false, compact = true, leading = { Icon(Icons.Rounded.Dns, null, Modifier.size(GlassTokens.compactMark), tint = p.secondary) }) { close(); nav.services() } }
                        if (desktopRow) DrawerRow(false) { GlassRow("Desktop", copy = false, compact = true, leading = { Icon(Icons.Rounded.DesktopWindows, null, Modifier.size(GlassTokens.compactMark), tint = p.secondary) }) { close(); nav.desktop() } }
                    }
                }
                if (nav != null) DrawerFoot(page, nav, close)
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

/**
 * The foot of the drawer, in reach of the thumb, as the Claude app has it: Settings at the start, then New Shell and the New Chat
 * pill (the main action) at the end.
 */
@Composable
private fun DrawerFoot(page: String?, nav: SessionNav, close: () -> Unit) {
    val p = glassPaletteOf()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = GlassTokens.gap, vertical = GlassTokens.gap),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        val settingsOn = page == "settings"
        GlassIconButton(Icons.Rounded.Settings, "Settings", { close(); if (!settingsOn) nav.page("settings") }, tint = if (settingsOn) p.accent else null)
        GlassIconButton(Icons.Rounded.Terminal, "New Shell", { close(); nav.newShell() })
        Spacer(Modifier.weight(1f))
        GlassButton("New Chat", icon = Icons.Rounded.Add, prominent = true) { close(); nav.newChat() }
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
 * the session menu (Close Chat, search). A session of the drawer shows in the terminal. No back button: system Back returns to Glass.
 */
@Composable
internal fun GlassTerminalBar(
    session: Session?, sessions: List<Session>, connected: Boolean, canChat: Boolean, usage: Usage?, headless: Boolean,
    onView: () -> Unit, onTerminal: () -> Unit, onUsage: () -> Unit, onClose: () -> Unit, onSearch: (() -> Unit)?, onTab: (Session) -> Unit,
    onOpenApp: (() -> Unit)? = null,
    onChatOnly: (() -> Unit)? = null,
    switchButton: Boolean = false,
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
        menu = { SessionMenu(menu, { menu = false }, if (harness != null) "Close Chat" else "Close Shell", onClose, onSearch, onChatOnly.takeUnless { switchButton }) },
    ) {
        // A bubble: the cat opens the app on this session (as in the bubble chat), before the usage ring.
        if (onOpenApp != null) GlassOpenAppButton(onOpenApp)
        // A shell window has no chat and no usage: no usage button.
        if (harness != null && (canChat || headless || usage != null)) GlassUsageButton(usage, onUsage)
        val terminal = headless && canOpenTerminal(session)
        val chatOnly = switchButton && onChatOnly != null
        // One action alone is its own button: a menu with one item is one tap too many (as in the chat bar).
        val count = listOf(terminal, canChat, chatOnly).count { it }
        if (count == 1) when {
            terminal -> GlassIconButton(Icons.Rounded.Terminal, "Switch to Terminal", onTerminal)
            canChat -> GlassSwitchButton(Icons.AutoMirrored.Rounded.Chat, "Switch to Chat", onView)
            else -> GlassSwitchButton(Icons.AutoMirrored.Rounded.Chat, "Continue in Chat") { onChatOnly!!() }
        }
        else if (count > 1) GlassMoreButton { close, fromHere ->
            // A chat-only window has no terminal view of its own: this item starts the terminal in the same session.
            if (terminal) GlassMenuItem("Switch to Terminal", Icons.Rounded.Terminal) { close(); onTerminal() }
            if (canChat) GlassMenuItem("Switch to Chat", Icons.AutoMirrored.Rounded.Chat) { close(); fromHere(); onView() }
            // No chat view (the default): this item resumes the conversation in chat only.
            if (chatOnly) GlassMenuItem("Continue in Chat", Icons.AutoMirrored.Rounded.Chat) { close(); fromHere(); onChatOnly!!() }
        }
    }
}
