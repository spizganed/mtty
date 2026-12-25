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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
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
import androidx.compose.animation.togetherWith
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
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.Color

/**
 * The top of a session, one row: the sessions button at the start (it opens [SessionsDrawer]), the title as plain text, then the
 * buttons. The chat ([UiChat]) and its terminal ([UiTerminalBar]) both draw it, at the same
 * place. A switch between them changes only the content and the bottom; this bar stays.
 * A swipe on the title moves to the next (left) or the previous (right) session, as the address bar of Safari.
 * No sessions button when [onTab] is null or [tabs] is empty (a bubble: one session for each bubble).
 */
@Composable
internal fun UiSessionTop(
    title: String, sub: String, subColor: androidx.compose.ui.graphics.Color, brand: String?,
    titleLabel: String, onTitle: () -> Unit,
    tabs: List<Session>, current: String?, onTab: ((Session) -> Unit)?,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    menu: @Composable () -> Unit = {},
    leading: @Composable RowScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val p = uiPaletteOf()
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
            .padding(horizontal = UiTokens.margin, vertical = MENU_TOP),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap),
    ) {
        val swipe = with(LocalDensity.current) { UiTokens.hit.toPx() }
        if (onTab != null && tabs.isNotEmpty()) UiMenuIconButton("Open menu", menuNews(tabs, current), { drawer = true })
        leading()
        Row(
            Modifier.weight(1f).pressScale(UiMotion.PRESS_CARD).heightIn(min = UiTokens.hit).clip(RoundedCornerShape(UiTokens.buttonRadius))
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
                .padding(horizontal = Space.xs, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // The words take the whole pill and end in "…" when long. No chevron (the user asked: more room for the title).
            Column(Modifier.weight(1f)) {
                menu()
                FadeText(title, "title", active, Modifier) { Text(it, style = UiTokens.headline, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (sub.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    brand?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, p.secondary, 14.dp) }
                    // The project icon of the chat before its folder (a shell has no brand, so no icon here).
                    if (brand != null) ProjectIconAt(tabs.firstOrNull { it.name == current }?.path, UiTokens.detailIcon)
                    val ink by androidx.compose.animation.animateColorAsState(subColor, UiMotion.fade(), label = "subInk")
                    FadeText(sub, "sub", active, Modifier.weight(1f, fill = false)) { Text(it, style = UiTokens.caption1, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), content = actions)
    }
    if (drawer && onTab != null) SessionsDrawer(tabs, current, onTab) { drawer = false }
}


/**
 * What the sessions drawer offers besides the sessions: a new chat or shell, the pages of the home, the desktop, a close for each
 * session, and the wake of an earlier chat ([resume]). The app gives it ([MainActivity]); a bubble has no drawer. [page] takes
 * the id of a top page ([GLASS_TABS]).
 */
internal class SessionNav(
    /** Opens the home to start a chat in [folder]. Null: the folder of the chat on screen, else the last one. */
    val newChat: (folder: String?) -> Unit, val newShell: () -> Unit, val page: (String) -> Unit, val desktop: () -> Unit, val services: () -> Unit,
    /** [start] makes a new session (a shell, a sign-in window); the app opens it as soon as the session list has it. */
    val openNew: (start: () -> Unit) -> Unit,
    val close: (Session) -> Unit,
    val resume: (HistoryEntry) -> Unit,
    /** Opens a Settings page by its name ("Schedules", "Tunnel"). Null: the drawer shows no shortcut for it. */
    val settings: ((String) -> Unit)? = null,
    /** Opens the Usage screen. Null: the drawer shows no Usage shortcut. */
    val usage: (() -> Unit)? = null,
)

internal val LocalSessionNav = androidx.compose.runtime.staticCompositionLocalOf<SessionNav?> { null }

/**
 * The open sessions in the order of the drawer, by [ChatStatus]. Inside a rank the order of mttyd stays (the order they opened).
 */
internal fun activeOrder(sessions: List<Session>, unread: Set<String>): List<Session> = sessions.sortedBy { s -> chatStatus(s, s.name in unread) }

/** Ours: the blurred picture covers the screens after 1 / this of the slide; then the screens under it stop drawing. */
private const val BACKDROP_RAMP = 2.5f

/** Ours: a drag that moves the open drawer this share of its width to the start closes it on release. */
private const val DRAWER_CLOSE_SHARE = 0.33f

/**
 * The menu drawer: the one navigation of the app and the one list of chats ([ChatList]), from a chat, a terminal and every top page
 * of the home. A panel slides in from the start edge over a dim screen; the menu button stays in its corner. A tap on it, on the dim part or Back closes the drawer.
 * The shortcut grid over the chats opens the top pages ([SessionNav]); [page] is the top page on screen (it is in the accent),
 * null over a session. The foot holds Settings, the search of all chats and New Chat, in reach of the thumb.
 */
@Composable
internal fun SessionsDrawer(tabs: List<Session>, current: String?, onTab: (Session) -> Unit, page: String? = null, onClose: () -> Unit) {
    val nav = LocalSessionNav.current
    val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)
    val desktopRow = rememberPref(prefs, TABBAR_DESKTOP) { it.getBoolean(TABBAR_DESKTOP, false) }
    val mttyd = (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).mttyd
    var query by remember { mutableStateOf("") }
    // The panel slides in from the start edge and slides back out on every close. A close after a drag leaves at the speed of the
    // finger ([flung], panel widths a second); a tap or Back runs the same spring from rest, so the slide shows the whole way.
    val slide = remember { androidx.compose.animation.core.Animatable(if (DrawerDrag.active) (DrawerDrag.fraction - 1f).coerceIn(-1f, 0f) else -1f) }
    var flung by remember { mutableStateOf(0f) }
    val leave = UiMotion.drawerClose<Float>()
    FadeDialog(onClose, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false), exit = { slide.animateTo(-1f, leave, initialVelocity = flung) }, inWindow = true) { close ->
        // An alert or a bubble opened another chat under the drawer: it leaves the way.
        val opened = remember { current }
        LaunchedEffect(current) { if (current != opened) close() }
        val p = uiPaletteOf()
        val enter = UiMotion.settle<Float>()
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
        val drag = androidx.compose.foundation.gestures.rememberDraggableState { d -> scope.launch { slide.snapTo((slide.value + d / panelPx).coerceIn(-1f, 0f)) } }
        val flingPx = with(density) { DRAWER_FLING_DP.dp.toPx() }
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
                Modifier.fillMaxSize().graphicsLayer { alpha = (1f + slide.value).coerceIn(0f, 1f) }.background(UiTokens.sheetScrim)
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
                    .graphicsLayer { translationX = slide.value * size.width }
                    .background(p.content)
                    .drawBehind {
                        val w = UiTokens.sheetBorderWidth.toPx()
                        drawLine(
                            p.edge,
                            androidx.compose.ui.geometry.Offset(size.width - w / 2f, 0f),
                            androidx.compose.ui.geometry.Offset(size.width - w / 2f, size.height),
                            w,
                        )
                    }
                    .statusBarsPadding().navigationBarsPadding().imePadding(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = MENU_TOP),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap),
                ) {
                    // The room of the menu button, which floats over the panel in the same corner as in every bar.
                    Spacer(Modifier.size(UiTokens.hit))
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                        LogoHead(UiTokens.compactMark.value.toInt(), p.label)
                        Text("mtty", style = UiTokens.headline, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (nav != null) Row(
                        Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.composerButton)
                            .uiButtonSurface(Corners.pill, accent = true)
                            .clickable(role = Role.Button) { close(); nav.newChat(null) }
                            .semantics { contentDescription = "New Chat" }
                            .padding(horizontal = Space.md),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        Icon(Icons.Rounded.Add, null, Modifier.size(UiTokens.pillIcon), tint = p.accentText)
                        Text("New", style = UiTokens.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.accentText, maxLines = 1)
                    }
                }
                if (nav != null) UiSearchField(
                    query, { query = it },
                    Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin).padding(bottom = Space.sm),
                    placeholder = "Search chats",
                )
                ChatList(mttyd, nav, tabs, current, query, onTab, close, Modifier.weight(1f)) {
                    if (nav != null) DrawerShortcuts(nav, page, desktopRow, prefs, close)
                }
                if (nav != null) DrawerFoot(page, nav, close)
            }
            // The same menu button in the same place, over the panel: one spot opens and closes the drawer.
            Box(Modifier.statusBarsPadding().padding(start = UiTokens.margin, top = MENU_TOP)) {
                UiMenuIconButton("Close menu", menuNews(tabs, current), close, inDrawer = true)
            }
        }
    }
}

/** One shortcut of the drawer strip. [id] is the key in the pinned list. */
private class DrawerTile(val id: String, val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val on: Boolean, val ask: Boolean = false, val go: () -> Unit)

/** The pref of the pinned shortcut ids, comma separated. Unset: the smart defaults. */
private const val DRAWER_TILES = "drawer_tiles"

/**
 * Slim horizontal strip of quick shortcuts over the chat list. Unset, it pins Terminal, Usage, Servers and Desktop
 * (Scheduled when the Desktop row is off in Settings, Look). "Edit" shows every shortcut: a tap pins or unpins one.
 */
@Composable
private fun DrawerShortcuts(nav: SessionNav, page: String?, desktopRow: Boolean, prefs: android.content.SharedPreferences, close: () -> Unit) {
    val p = uiPaletteOf()
    val all = remember(nav, page) {
        listOfNotNull(
            DrawerTile("terminal", "Terminal", UiIcons.Terminal, false) { nav.newShell() },
            nav.usage?.let { go -> DrawerTile("usage", "Usage", UiIcons.Usage, false) { go() } },
            DrawerTile("servers", "Servers", UiIcons.Servers, page == "servers") { nav.services() },
            nav.settings?.let { go -> DrawerTile("scheduled", "Scheduled", UiIcons.Clock, false) { go("Schedules") } },
            DrawerTile("desktop", "Desktop", UiIcons.Desktop, false) { nav.desktop() },
            nav.settings?.let { go -> DrawerTile("tunnel", "Tunnel", UiIcons.Tunnel, false) { go("Tunnel") } },
            DrawerTile("quit", "Quit", UiIcons.Quit, false, ask = true) {},
        )
    }
    var pinned by remember { mutableStateOf(prefs.getString(DRAWER_TILES, null)?.split(',')?.filter { it.isNotBlank() }) }
    val shown = pinned ?: listOf("terminal", "usage", "servers", if (desktopRow) "desktop" else "scheduled")
    var edit by remember { mutableStateOf(false) }
    var quitAsk by remember { mutableStateOf(false) }
    if (quitAsk) QuitDialog { quitAsk = false }
    val tiles = if (edit) all else all.filter { it.id in shown }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = Space.xs).animateContentSize(UiMotion.settle()),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tiles.forEach { t ->
            val pin = t.id in shown
            val active = t.on || (edit && pin)
            val ink = if (active) p.accentText else if (edit && !pin) p.secondary else p.label
            val bg = if (active) p.accent.copy(alpha = UiTokens.TINT) else p.group
            Row(
                Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.chip).clip(Corners.pill).background(bg)
                    .then(if (edit && pin) Modifier.border(UiTokens.sheetBorderWidth, p.accent.copy(alpha = UiTokens.FILL), Corners.pill) else Modifier)
                    .clickable(role = Role.Button) {
                        if (edit) {
                            val next = if (pin) shown - t.id else shown + t.id
                            pinned = next; prefs.edit().putString(DRAWER_TILES, next.joinToString(",")).apply()
                        } else if (t.ask) quitAsk = true else { close(); t.go() }
                    }
                    .semantics { contentDescription = if (edit) (if (pin) "Unpin ${t.label}" else "Pin ${t.label}") else t.label }
                    .padding(horizontal = Space.md),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
            ) {
                Icon(t.icon, null, Modifier.size(UiTokens.pillIcon), tint = ink)
                Text(t.label, style = UiTokens.footnote.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal), color = ink, maxLines = 1)
            }
        }
        Box(
            Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.chip).clip(Corners.pill)
                .clickable(role = Role.Button) { edit = !edit }.padding(horizontal = Space.sm),
            contentAlignment = Alignment.Center,
        ) { Text(if (edit) "Done" else "Edit", style = UiTokens.footnote, color = p.secondary) }
    }
}

/** The foot of the drawer: borderless 44 dp bar icons matching the top bar aesthetic (no line/fill until touch). */
@Composable
private fun DrawerFoot(page: String?, nav: SessionNav, close: () -> Unit) {
    val p = uiPaletteOf()
    Row(
        Modifier.fillMaxWidth()
            .drawBehind {
                val h = UiTokens.hairline.toPx()
                drawLine(p.separator, androidx.compose.ui.geometry.Offset(0f, h / 2f), androidx.compose.ui.geometry.Offset(size.width, h / 2f), h)
            }
            .padding(horizontal = UiTokens.margin, vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        UiIconButton(UiIcons.Settings, "Settings", { close(); if (page != "settings") nav.page("settings") }, tint = if (page == "settings") p.accent else null)
        UiIconButton(UiIcons.Servers, "Servers", { close(); nav.services() }, tint = if (page == "servers") p.accent else null)
        UiIconButton(UiIcons.Desktop, "Desktop", { close(); nav.desktop() })
        UiIconButton(UiIcons.Terminal, "Terminal", { close(); nav.newShell() })
    }
}

/**
 * The button of a drawer row that puts the chat to sleep (a shell closes). The first tap arms it, the second does it, so
 * a stray tap does not end a working agent.
 */
@Composable
internal fun DrawerClose(title: String, armed: Boolean, shell: Boolean, onClick: () -> Unit) {
    val p = uiPaletteOf()
    val ink by androidx.compose.animation.animateColorAsState(if (armed) MaterialTheme.colorScheme.error else p.secondary, UiMotion.fade(), label = "closeInk")
    Box(
        Modifier.pressScale().heightIn(min = UiTokens.hit).widthIn(min = UiTokens.hit).clip(Corners.pill)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (shell) (if (armed) "Tap again to close $title" else "Close $title") else if (armed) "Tap again to put $title to sleep" else "Put $title to sleep" },
        contentAlignment = Alignment.Center,
    ) {
        val inSpec = UiMotion.fade<Float>()
        val outSpec = UiMotion.fade<Float>()
        androidx.compose.animation.AnimatedContent(armed, label = "closeArm", transitionSpec = {
            androidx.compose.animation.fadeIn(inSpec) togetherWith androidx.compose.animation.fadeOut(outSpec) using androidx.compose.animation.SizeTransform(clip = false)
        }) { on ->
            if (on) Text(if (shell) "Close" else "Sleep", Modifier.padding(horizontal = 8.dp), style = UiTokens.footnote, color = ink)
            else Icon(if (shell) Icons.Rounded.Close else UiIcons.Sleep, null, Modifier.size(20.dp), tint = ink)
        }
    }
}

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

/**
 * The top of the terminal screen in the Glass style: the same bar as the chat ([UiSessionTop]). The title opens
 * the session menu (Close Chat, search). A terminal window is a plain terminal: the bar has no way to a chat view.
 * No back button: system Back returns to Glass.
 */
@Composable
internal fun UiTerminalBar(
    session: Session?, sessions: List<Session>, connected: Boolean, usage: Usage?, headless: Boolean,
    onUsage: () -> Unit, onClose: () -> Unit, onSearch: (() -> Unit)?, onTab: (Session) -> Unit,
    onOpenApp: (() -> Unit)? = null,
) {
    val p = uiPaletteOf()
    var menu by remember { mutableStateOf(false) }
    // The terminal of a session shows its replies too: it is read.
    SeenEffect(session?.name)
    val harness = session?.window?.takeIf { it != "shell" }
    val status = session?.let { chatStatus(it, false) } ?: ChatStatus.Idle
    val sub = when {
        !connected -> "Not connected"
        // A shell: the title is its folder already.
        else -> if (harness == null) "Shell"
        // The same words as the chat: a switch changes nothing in the bar. The agent's own screen shows its model.
        else chatSubtitle(folderName(session?.path), session?.let { statusWords(it, status) })
    }
    UiSessionTop(
        title = if (harness != null) chatTitle(session?.title) else session?.title?.ifBlank { null } ?: session?.name ?: "mtty",
        sub = sub, subColor = if (!connected) MaterialTheme.colorScheme.error else statusColor(status),
        brand = harness?.let(::brandOfHarness), titleLabel = "Chat options", onTitle = { menu = true },
        tabs = sessions, current = session?.name, onTab = onTab,
        menu = { SessionMenu(menu, { menu = false }, if (harness != null) "Put to Sleep" else "Close Shell", onClose, onSearch) },
    ) {
        // A bubble: the cat opens the app on this session (as in the bubble chat), before the usage ring.
        if (onOpenApp != null) UiOpenAppButton(onOpenApp)
        // A shell window has no chat and no usage: no usage button.
        if (harness != null && (headless || usage != null)) UiUsageButton(usage, onUsage)
    }
}
