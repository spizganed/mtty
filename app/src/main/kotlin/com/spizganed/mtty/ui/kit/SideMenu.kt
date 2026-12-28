package com.spizganed.mtty.ui.kit

import androidx.compose.ui.focus.FocusRequester
import androidx.compose.material.icons.rounded.Search
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.expandHorizontally
import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.height
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import com.spizganed.mtty.App
import com.spizganed.mtty.LogoHead
import com.spizganed.mtty.folderName
import com.spizganed.mtty.daemon.Mttyd
import com.spizganed.mtty.daemon.Session
import com.spizganed.mtty.ui.settings.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Ours: the drag to the right that opens the menu, at the least; half of it is enough with a fast fling. */
private val MENU_SWIPE = 56.dp
/** Ours: the speed of a fling that opens or closes the menu, in dp per second. */
private const val MENU_FLING_DP = 500f
/** Ours: a menu swipe moves at least this many times more across than down, so a scroll never opens it. */
private const val MENU_SLANT = 1.4f
/** Ours: a drag that moves the open menu this share of its width to the start closes it on release. */
private const val MENU_CLOSE_SHARE = 0.33f
/** Ours: the width of the menu, and its share of the screen width at most. */
private val MENU_WIDTH = 360.dp
private const val MENU_SHARE = 0.875f
/** How the page sinks behind the open menu, measured frame by frame on the Claude app: 7 % smaller, half as bright, round corners. */
private const val PAGE_SINK = 0.07f
private const val PAGE_DIM = 0.48f
private val PAGE_CORNER = 32.dp

/**
 * The side menu of the window. The menu and the page are one surface: both follow [fraction] (0 closed, 1 open), so the page
 * sinks back as the menu slides over it. The menu button, the swipe, Back and a pick all change this one value.
 */
@Stable
internal class SideMenu(private val scope: CoroutineScope) {
    var fraction by mutableFloatStateOf(0f)
        private set
    /** Where the menu goes or rests. */
    var isOpen by mutableStateOf(false)
        private set
    /** Some of the menu is on screen. */
    val shown by derivedStateOf { isOpen || fraction > 0f }
    var spec: AnimationSpec<Float> = spring()
    private var move: Job? = null

    fun open() = go(true)
    fun close() = go(false)

    /** Moves on to open or closed, from where it is now. [velocity]: the speed of the finger, in menu widths a second. */
    fun go(open: Boolean, velocity: Float = 0f) {
        isOpen = open
        move?.cancel()
        move = scope.launch { animate(fraction, if (open) 1f else 0f, velocity, spec) { v, _ -> fraction = v.coerceIn(0f, 1f) } }
    }

    /** The quick list under the menu button (hold it): open or not, and the row under the finger. */
    var quick by mutableStateOf(false)
    var under by mutableStateOf<Int?>(null)

    var quickRow: (Float) -> Int? = { null }
    var onQuickEnd: (Int) -> Unit = {}

    fun drag(to: Float) { move?.cancel(); fraction = to.coerceIn(0f, 1f) }
}

/** The side menu of this window. Null in a bubble: it shows one chat and has no menu. */
internal val LocalSideMenu = staticCompositionLocalOf<SideMenu?> { null }

@Composable
internal fun rememberSideMenu(): SideMenu {
    val scope = rememberCoroutineScope()
    val spec = UiMotion.drawerClose<Float>()
    return remember { SideMenu(scope) }.also { it.spec = spec }
}

/**
 * Lays [menu] over the page ([content]). The page and the menu move together with the finger, over any screen of the app.
 * [swipe]: a swipe to the right on the page opens the menu (off on the terminal, which needs its own swipes).
 */
@Composable
internal fun SideMenuHost(
    menu: SideMenu, swipe: Boolean, nav: SessionNav, sessions: List<Session>, current: String?, page: String?, bar: Boolean, onTab: (Session) -> Unit,
    content: @Composable () -> Unit,
) {
    val p = uiPaletteOf()
    val focus = LocalFocusManager.current
    // The menu takes the focus away from a field, so the keyboard closes.
    LaunchedEffect(menu.shown) { if (menu.shown) focus.clearFocus() }
    // Another chat or page came to the front (a pick, an alert, a bubble): the menu leaves the way.
    val place = current to page
    var before by remember { mutableStateOf(place) }
    LaunchedEffect(place) { if (place != before) { before = place; if (menu.isOpen) menu.close() } }
    // The place in the list and the search stay between two visits.
    val list = remember { LazyListState() }
    BoxWithConstraints(Modifier.fillMaxSize().background(p.content).menuSwipe(menu, swipe)) {
        val width = minOf(maxWidth * MENU_SHARE, MENU_WIDTH)
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val f = menu.fraction
                scaleX = 1f - PAGE_SINK * f; scaleY = scaleX
                if (f > 0f) { shape = RoundedCornerShape(PAGE_CORNER * f); clip = true }
            }
                .then(if (menu.isOpen) Modifier.clearAndSetSemantics { } else Modifier),
        ) { CompositionLocalProvider(LocalSideMenu provides menu) { content() } }
        if (menu.shown) {
            // The page behind the open menu: dim, and a tap on it closes the menu.
            Box(
                Modifier.fillMaxSize().graphicsLayer { alpha = menu.fraction * PAGE_DIM }.background(androidx.compose.ui.graphics.Color.Black)
                    .clickable(remember { MutableInteractionSource() }, null, role = Role.Button) { menu.close() }
                    .semantics { contentDescription = "Close menu" },
            )
            BackHandler(menu.isOpen) { menu.close() }
            Box(Modifier.width(width).fillMaxHeight().graphicsLayer { translationX = (menu.fraction - 1f) * size.width }) {
                MenuPanel(menu, nav, sessions, current, page, bar, list, onTab)
            }
        }
        if (menu.quick) QuickList(menu, nav, sessions, current, onTab)
    }
}

/**
 * The swipe of the menu. It reads the events after the children (the Main pass), so a code block that scrolls across, the title
 * (next chat) or a text field keeps its drag. Two fingers cancel it. A haptic tick marks the point where a release opens it.
 */
@Composable
private fun Modifier.menuSwipe(menu: SideMenu, enabled: Boolean): Modifier {
    val view = LocalView.current
    val on by rememberUpdatedState(enabled)
    return pointerInput(menu) {
        val far = MENU_SWIPE.toPx()
        val panel = minOf(size.width * MENU_SHARE, MENU_WIDTH.toPx())
        val fling = MENU_FLING_DP * density
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
            val speed = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            val wasOpen = menu.isOpen
            var from = menu.fraction
            var dx = 0f
            var dy = 0f
            // null: not decided yet; true: a menu swipe; false: something else.
            var mine: Boolean? = null
            var ticked = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val c = event.changes.firstOrNull { it.id == down.id } ?: break
                if (event.changes.count { it.pressed } > 1 || (mine != true && c.isConsumed)) { if (mine == true) menu.go(wasOpen); mine = false; break }
                // The lift can carry the last move (a fast swipe): count it before the loop ends.
                val d = c.positionChangeIgnoreConsumed()
                dx += d.x; dy += d.y
                if (!c.pressed) break
                speed.addPosition(c.uptimeMillis, c.position)
                if (mine == null && (abs(dx) > slop || abs(dy) > slop)) {
                    mine = abs(dx) > abs(dy) * MENU_SLANT && (if (wasOpen) dx < 0 else on && dx > 0)
                    if (mine == true) from = menu.fraction
                }
                if (mine == false) break
                if (mine == true) {
                    c.consume()
                    menu.drag(from + dx / panel)
                    if (!wasOpen && !ticked && dx >= far) { ticked = true; Haptic.threshold(view) }
                }
            }
            if (mine == true) {
                val v = speed.calculateVelocity().x
                val open = if (wasOpen) -dx < panel * MENU_CLOSE_SHARE && v > -fling else dx >= far && v > -fling || dx >= far / 2 && v >= fling
                menu.go(open, v / panel)
            }
        }
    }
}

/** Ours: the rows of the quick list at the most, without New Chat. */
private const val QUICK_ROWS = 6

/** The chats of the quick list: the ones that need you first, not the one on screen. */
@Composable
private fun quickChats(sessions: List<Session>, current: String?): List<Session> = activeOrder(sessions.filter { it.name != current }, unreadSessions()).take(QUICK_ROWS)

/**
 * The open chats under the menu button, while it is held: slide to one and let go. Let go on the button, and the list stays for a tap.
 */
@Composable
private fun QuickList(menu: SideMenu, nav: SessionNav, sessions: List<Session>, current: String?, onTab: (Session) -> Unit) {
    val p = uiPaletteOf()
    val view = LocalView.current
    val chats = quickChats(sessions, current)
    val unread = unreadSessions()
    fun go(i: Int) { menu.quick = false; menu.under = null; chats.getOrNull(i)?.let(onTab) ?: nav.newChat(null) }
    val pick by rememberUpdatedState(::go)
    LaunchedEffect(menu) { menu.onQuickEnd = { i -> pick(i) } }
    LaunchedEffect(menu.under) { if (menu.under != null) Haptic.threshold(view) }
    BackHandler { menu.quick = false; menu.under = null }
    val grow = remember { androidx.compose.animation.core.Animatable(0f) }
    val spec = UiMotion.drawerClose<Float>()
    LaunchedEffect(Unit) { grow.animateTo(1f, spec) }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = grow.value * PAGE_DIM }.background(androidx.compose.ui.graphics.Color.Black)
        .clickable(remember { MutableInteractionSource() }, null, role = Role.Button) { menu.quick = false; menu.under = null }.semantics { contentDescription = "Close list" })
    Column(
        Modifier.statusBarsPadding().padding(start = UiTokens.margin, top = MENU_TOP + UiTokens.hit).width(QUICK_WIDTH)
            .graphicsLayer { alpha = grow.value; scaleX = 0.8f + 0.2f * grow.value; scaleY = scaleX; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f) }
            .clip(RoundedCornerShape(UiTokens.groupRadius)).background(p.menu).border(UiTokens.sheetBorderWidth, p.edge, RoundedCornerShape(UiTokens.groupRadius)),
    ) {
        for (i in 0..chats.size) {
            val s = chats.getOrNull(i)
            val on = menu.under == i
            Row(
                Modifier.fillMaxWidth().height(QUICK_ROW).background(if (on) p.bubble else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable(role = Role.Button) { go(i) }.padding(horizontal = Space.md),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.md),
            ) {
                val ink = if (on) p.accentText else p.label
                if (s != null) {
                    val status = chatStatus(s, s.name in unread)
                    ChatFace(s.window, s.path.takeIf { s.window != SHELL }, status, size = UiTokens.composerButton)
                    Column {
                        Text(s.title.ifBlank { if (s.window == SHELL) s.name else "New Chat" }, style = UiTokens.subhead, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(statusWords(s, status), folderName(s.path)).joinToString(" · "), style = UiTokens.caption1, color = if (status == ChatStatus.Idle) p.secondary else statusColor(status), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    Box(Modifier.size(UiTokens.composerButton), contentAlignment = Alignment.Center) { Icon(UiIcons.NewChat, null, Modifier.size(UiTokens.barIcon), tint = p.accentText) }
                    Text("New Chat", style = UiTokens.subhead, color = p.accentText)
                }
            }
        }
    }
    val rowPx = with(androidx.compose.ui.platform.LocalDensity.current) { QUICK_ROW.toPx() }
    LaunchedEffect(menu, chats.size, rowPx) { menu.quickRow = { y -> if (y < 0) null else (y / rowPx).toInt().takeIf { it <= chats.size } } }
}

private val QUICK_ROW = 56.dp
private val QUICK_WIDTH = 280.dp

/**
 * The hold on the menu button: it opens the quick list, and the finger goes on into it. The button itself stops at the hold, so this reads
 * the moves before it.
 */
internal fun Modifier.quickHold(menu: SideMenu): Modifier = pointerInput(menu) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        while (true) {
            val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
            if (menu.quick) { menu.under = menu.quickRow(c.position.y - size.height); if (c.pressed) c.consume() }
            if (!c.pressed) { if (menu.quick) menu.under?.let { menu.onQuickEnd(it) }; break }
        }
    }
}

/** The ways to change between open chats (Settings, Look). The side menu always works. */
internal object SwitchWays {
    const val TITLE = "switch_title"
    const val HOLD = "switch_hold"
    const val STRIP = "switch_strip"
    /** What a way is without a choice of the user. */
    fun on(p: SharedPreferences, key: String) = p.getBoolean(key, key != STRIP)
}

/** Every open chat as a face over the message box: one tap changes to it. */
@Composable
internal fun ChatStrip(sessions: List<Session>, current: String?, onTab: (Session) -> Unit) {
    val p = uiPaletteOf()
    val unread = unreadSessions()
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        // In the order they opened: a face does not jump when its state changes.
        sessions.forEach { s ->
            val here = s.name == current
            Box(
                Modifier.pressScale(UiMotion.PRESS_PILL).size(UiTokens.hit).clip(Corners.pill).background(if (here) p.bubble else p.group)
                    .clickable(role = Role.Tab) { if (!here) onTab(s) }.semantics { contentDescription = s.title.ifBlank { s.name }; selected = here },
                contentAlignment = Alignment.Center,
            ) { ChatFace(s.window, s.path.takeIf { s.window != SHELL }, chatStatus(s, s.name in unread && !here), size = UiTokens.composerButton) }
        }
    }
}

/** What the menu holds: the search (a button until it is used) and New Chat, the one list of chats ([ChatList]), and the tools ([MenuTools]). */
@Composable
private fun MenuPanel(menu: SideMenu, nav: SessionNav, sessions: List<Session>, current: String?, page: String?, bar: Boolean, list: LazyListState, onTab: (Session) -> Unit) {
    val p = uiPaletteOf()
    val mttyd = (LocalContext.current.applicationContext as App).mttyd
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    val field = remember { FocusRequester() }
    val keys = LocalFocusManager.current
    fun search(on: Boolean) { searching = on; if (!on) { query = ""; keys.clearFocus() } }
    BackHandler(searching) { search(false) }
    Column(
        Modifier.fillMaxSize().background(p.content)
            .drawBehind {
                val w = UiTokens.sheetBorderWidth.toPx()
                drawLine(p.edge, Offset(size.width - w / 2f, 0f), Offset(size.width - w / 2f, size.height), w)
            }
            // Takes the taps that no row takes, so none reaches the page under the menu.
            .pointerInput(Unit) {}
            .statusBarsPadding().navigationBarsPadding().imePadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = MENU_TOP).heightIn(min = UiTokens.hit),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            // The search unfolds from its button over the name, and folds back into it.
            Box(Modifier.weight(1f).heightIn(min = UiTokens.hit), contentAlignment = Alignment.CenterStart) {
                androidx.compose.animation.AnimatedVisibility(!searching, enter = fadeIn(UiMotion.fade()), exit = fadeOut(UiMotion.fade())) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                        LogoHead(UiTokens.compactMark.value.toInt(), p.label)
                        Text("mtty", style = UiTokens.headline, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                androidx.compose.animation.AnimatedVisibility(
                    searching, Modifier.align(Alignment.CenterEnd),
                    enter = expandHorizontally(UiMotion.drawerClose(), Alignment.End) + fadeIn(UiMotion.fade()), exit = shrinkHorizontally(UiMotion.drawerClose(), Alignment.End) + fadeOut(UiMotion.fade()),
                ) {
                    UiSearchField(query, { query = it }, placeholder = "Search chats", focus = field, clear = false)
                    LaunchedEffect(Unit) { field.requestFocus() }
                }
            }
            UiIconButton(if (searching) UiIcons.Close else Icons.Rounded.Search, if (searching) "Close search" else "Search chats", { search(!searching) })
            // A pen on a sheet and no word: the sign for a new chat in every chat app.
            Box(
                Modifier.pressScale(UiMotion.PRESS_PILL).size(UiTokens.hit).uiButtonSurface(ButtonKind.Agent)
                    .clickable(role = Role.Button) { menu.close(); nav.newChat(null) }.semantics { contentDescription = "New Chat" },
                contentAlignment = Alignment.Center,
            ) { Icon(UiIcons.NewChat, null, Modifier.size(UiTokens.barIcon), tint = buttonColors(ButtonKind.Agent).second) }
        }
        ChatList(mttyd, nav, sessions, current, query, onTab, menu::close, Modifier.weight(1f), list)
        MenuTools(mttyd, nav, page, bar, menu::close)
    }
}

/** One tool of the menu. [id] is the key in the pinned list, [name] the words where there is room for them. */
internal class MenuTool(val id: String, val label: String, val icon: ImageVector, val name: String = label, val go: () -> Unit)

/** Every tool, in the order of the menu and of the bottom bar. */
internal fun menuTools(nav: SessionNav): List<MenuTool> = listOfNotNull(
    MenuTool("terminal", "Terminal", UiIcons.Terminal) { nav.terminal() },
    nav.usage?.let { go -> MenuTool("usage", "Usage", UiIcons.Usage) { go() } },
    MenuTool("servers", "Servers", UiIcons.Servers) { nav.services() },
    nav.settings?.let { go -> MenuTool("scheduled", "Scheduled", UiIcons.Clock) { go("Schedules") } },
    MenuTool("desktop", "Plasma", UiIcons.Desktop, "KDE Plasma") { nav.desktop() },
    nav.settings?.let { go -> MenuTool("pc", "PC", UiIcons.Laptop, "mtty on Your PC") { go("Browser") } },
    nav.settings?.let { go -> MenuTool("tunnel", "Tunnel", UiIcons.Tunnel) { go("Tunnel") } },
)

/** Ours: the bar and the foot of the menu have room for this many tools with their names. */
private const val BAR_TOOLS = 4

/** The tools that the bottom bar shows beside Settings: the first pinned ones. */
internal fun barTools(all: List<MenuTool>, pins: List<String>) = all.filter { it.id in pins }.take(BAR_TOOLS)

/** The pref of the pinned tool ids, comma separated. Unset: the defaults. */
private const val MENU_TOOLS = "drawer_tiles"

/** The ids of the pinned tools. A change on any screen shows at once. */
@Composable
internal fun rememberPins(prefs: SharedPreferences): List<String> = rememberPref(prefs, MENU_TOOLS, ::pinsOf)

// tabbar_desktop: the switch of 3.9.0 and older, until the first change of the pins.
private fun pinsOf(prefs: SharedPreferences) = prefs.getString(MENU_TOOLS, null)?.split(',')?.filter { it.isNotBlank() }
    ?: (listOf("terminal", "usage", "servers") + listOfNotNull("desktop".takeIf { prefs.getBoolean("tabbar_desktop", false) }))

internal fun pinTool(prefs: SharedPreferences, id: String, on: Boolean) =
    prefs.edit().putString(MENU_TOOLS, (pinsOf(prefs) - id + listOfNotNull(id.takeIf { on })).joinToString(",")).apply()

/**
 * The foot of the menu, the one place of the tools: the pinned ones, Settings, and More at the end, each with its name under it.
 * More holds the others, and Edit, which pins and unpins. With the bottom bar on screen ([bar]) the pinned ones and Settings are there, and the foot has the rest.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MenuTools(mttyd: Mttyd, nav: SessionNav, page: String?, bar: Boolean, close: () -> Unit) {
    val p = uiPaletteOf()
    val prefs: SharedPreferences = LocalContext.current.getSharedPreferences("mtty", Context.MODE_PRIVATE)
    val all = remember(nav) { menuTools(nav) }
    val pins = rememberPins(prefs)
    var edit by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().drawBehind {
            val h = UiTokens.hairline.toPx()
            drawLine(p.separator, Offset(0f, h / 2f), Offset(size.width, h / 2f), h)
        }.padding(horizontal = UiTokens.margin, vertical = Space.xs).animateContentSize(UiMotion.settle()),
    ) {
        if (edit) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (bar) "Tools in the Bar" else "Pinned Tools", Modifier.weight(1f), style = UiTokens.footnote, color = p.secondary)
                UiButton("Done", small = true, prominent = true) { edit = false }
            }
            FlowRow(Modifier.padding(vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                all.forEach { t ->
                    val on = t.id in pins
                    Row(
                        Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.hit).clip(Corners.pill).background(p.group)
                            .then(if (on) Modifier.border(UiTokens.sheetBorderWidth, p.accent.copy(alpha = UiTokens.FILL), Corners.pill) else Modifier)
                            .clickable(role = Role.Checkbox) {
                                pinTool(prefs, t.id, !on)
                            }
                            .semantics { contentDescription = if (on) "Unpin ${t.name}" else "Pin ${t.name}" }
                            .padding(horizontal = Space.md),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        Icon(if (on) Icons.Rounded.Check else t.icon, null, Modifier.size(UiTokens.pillIcon), tint = if (on) p.accentText else p.secondary)
                        Text(t.name, style = UiTokens.footnote, color = if (on) p.accentText else p.secondary, maxLines = 1)
                    }
                }
            }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            // A tool that the bottom bar shows is not here a second time: its place goes to the others.
            val inBar = if (bar) barTools(all, pins) else emptyList()
            val shown = if (bar) (all - inBar.toSet()).take(BAR_TOOLS) else all.filter { it.id in pins }
            // More than six in a row leave no room for the names.
            val named = shown.size <= 4
            shown.forEach { t ->
                if (t.id == "usage") {
                    val first = rememberMenuUsage(mttyd, prefs)
                    MenuButton(t.label, named, page == t.id, { close(); t.go() }, usageWords(first)) { ink ->
                        if (first == null) Icon(t.icon, null, Modifier.size(UiTokens.barIcon), tint = ink) else UsageDial(first, UiTokens.barIcon, p.accentText, number = true)
                    }
                } else MenuButton(t.label, named, page == t.id, { close(); t.go() }) { Icon(t.icon, null, Modifier.size(UiTokens.barIcon), tint = it) }
            }
            if (!bar) MenuButton("Settings", named, page == "settings", { close(); if (page != "settings") nav.page("settings") }) { Icon(UiIcons.Settings, null, Modifier.size(UiTokens.barIcon), tint = it) }
            Box(Modifier.weight(1f)) {
                Row { MenuButton("More", named, false, { more = true }, "More") { Icon(Icons.Rounded.MoreHoriz, null, Modifier.size(UiTokens.barIcon), tint = it) } }
                UiDropdownMenu(more, { more = false }) {
                    (all - inBar.toSet() - shown.toSet()).forEach { t -> UiMenuItem(t.name, t.icon) { more = false; close(); t.go() } }
                    UiMenuItem("Edit Tools", UiIcons.Pen) { more = false; edit = true }
                }
            }
        }
    }
}

/** One button of the foot: its icon, and its name under it when [named]. */
@Composable
private fun RowScope.MenuButton(label: String, named: Boolean, here: Boolean, onClick: () -> Unit, words: String = label, icon: @Composable (ink: Color) -> Unit) {
    val p = uiPaletteOf()
    Column(
        Modifier.weight(1f).pressScale().heightIn(min = UiTokens.rowHeight).clip(RoundedCornerShape(UiTokens.buttonRadius))
            .clickable(role = Role.Button, onClick = onClick).clearAndSetSemantics { contentDescription = words; role = Role.Button; onClick { onClick(); true } }
            .padding(vertical = Space.xs),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.xs, Alignment.CenterVertically),
    ) {
        icon(if (here) p.accentText else p.label)
        if (named) Text(label, style = UiTokens.caption2, color = if (here) p.accentText else p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** What the usage ring of the menu shows: the chat that was on screen last, else the account of the last new chat. */
@Composable
internal fun rememberMenuUsage(mttyd: Mttyd, prefs: SharedPreferences): UsageBar? {
    LaunchedEffect(mttyd) { if (mttyd.usage.value == null) mttyd.send("usage-all") }
    val chat by mttyd.usage.collectAsState()
    val accounts by mttyd.usageAll.collectAsState()
    val last = remember { LaunchPrefs(prefs).lastHarness }
    return rememberFirstUsage(chat ?: accounts?.firstOrNull { it.harness == last }?.usage?.live(System.currentTimeMillis() / 1000))
}
