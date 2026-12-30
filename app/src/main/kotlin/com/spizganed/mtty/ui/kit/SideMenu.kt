package com.spizganed.mtty.ui.kit

import com.spizganed.mtty.ui.settings.SvcState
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
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.isImeVisible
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.height
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.spizganed.mtty.App
import com.spizganed.mtty.ui.kit.Motion
import com.spizganed.mtty.agentName
import com.spizganed.mtty.LogoHead
import com.spizganed.mtty.folderName
import com.spizganed.mtty.daemon.Mttyd
import com.spizganed.mtty.daemon.Session
import com.spizganed.mtty.ui.settings.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Where a swipe to the right opens the menu (Settings, Navigation). */
enum class MenuArea(val label: String) { Anywhere("Anywhere"), Half("Left Half"), Edge("Left Edge") }

/**
 * How little of a swipe opens the menu (Settings, Navigation). [drag]: the least drag to the right in dp; half of it is enough with a fling of
 * [fling] dp per second. [slant]: how many times more across than down it goes, so a scroll does not open it.
 */
enum class MenuTouch(val label: String, val drag: Float, val fling: Float, val slant: Float) {
    Light("Light", 24f, 200f, 1f), Normal("Normal", 40f, 350f, 1.2f), Firm("Firm", 72f, 500f, 1.4f)
}

internal object MenuSwipe {
    const val AREA = "menu_swipe_area"
    const val TOUCH = "menu_swipe_touch"
    fun area(p: SharedPreferences) = p.getString(AREA, null).let { k -> MenuArea.entries.firstOrNull { it.name == k } } ?: MenuArea.Anywhere
    fun touch(p: SharedPreferences) = p.getString(TOUCH, null).let { k -> MenuTouch.entries.firstOrNull { it.name == k } } ?: MenuTouch.Light
}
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
 * [swipe]: a swipe to the right that starts in the [MenuArea] opens the menu. With the bottom bar on ([slide]) every other swipe across moves
 * the pages of the bar.
 */
@Composable
internal fun SideMenuHost(
    menu: SideMenu, swipe: Boolean, nav: SessionNav, sessions: List<Session>, current: String?, page: String?, slide: PageSlide?, onTab: (Session) -> Unit,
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
    BoxWithConstraints(Modifier.fillMaxSize().background(p.content).menuSwipe(menu, swipe, slide)) {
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
                MenuPanel(menu, nav, sessions, current, page, list, onTab)
            }
        }
        if (menu.quick) QuickList(menu, nav, sessions, current, onTab)
    }
}

/** Who has the finger. [None]: not decided. [Child]: a part of the page that takes the drag (a code block, a slider). */
private enum class Hand { None, Child, Menu, Pages }

/**
 * What a part of the page that scrolls across does with the finger. While it can scroll the drag is its own, to the end of the touch. One
 * that has no room from the start is [idle]: the pages take the drag over ([taken]), and it gets nothing more of it.
 */
private class ChildScroll : NestedScrollConnection {
    var idle = false
        private set
    var taken = false
    private var moved = false

    fun reset() { idle = false; taken = false; moved = false }

    override fun onPreScroll(available: Offset, source: NestedScrollSource) = if (taken) Offset(available.x, 0f) else Offset.Zero

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        if (consumed.x != 0f) moved = true
        if (moved || available.x == 0f) return Offset.Zero
        idle = true
        return Offset(available.x, 0f)
    }

    override suspend fun onPreFling(available: Velocity) = if (taken) Velocity(available.x, 0f) else Velocity.Zero
}

/**
 * The swipes across the whole window: the menu, and the pages of the bottom bar ([slide]). It reads the events after the children (the
 * Main pass), so a code block that scrolls across, the title (next chat) or a text field keeps its drag. Two fingers cancel it. A haptic
 * tick marks the point where a release opens the menu.
 */
@Composable
private fun Modifier.menuSwipe(menu: SideMenu, enabled: Boolean, slide: PageSlide?): Modifier {
    val view = LocalView.current
    val on by rememberUpdatedState(enabled)
    val density = LocalDensity.current
    // The strip at the edge of the screen is the Back gesture of Android: the edge of the menu starts behind it.
    val edge by rememberUpdatedState(WindowInsets.systemGestures.getLeft(density, LayoutDirection.Ltr) + with(density) { UiTokens.menuEdge.toPx() })
    val child = remember { ChildScroll() }
    val prefs = LocalContext.current.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)
    val area by rememberUpdatedState(rememberPref(prefs, MenuSwipe.AREA) { MenuSwipe.area(it) })
    val touch = rememberPref(prefs, MenuSwipe.TOUCH) { MenuSwipe.touch(it) }
    return nestedScroll(child).pointerInput(menu, slide, touch) {
        val far = touch.drag * this.density
        val panel = minOf(size.width * MENU_SHARE, MENU_WIDTH.toPx())
        val fling = touch.fling * this.density
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
            child.reset()
            val speed = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            val wasOpen = menu.isOpen
            val inArea = when (area) { MenuArea.Anywhere -> true; MenuArea.Half -> down.position.x <= maxOf(size.width / 2f, edge); MenuArea.Edge -> down.position.x <= edge }
            var from = menu.fraction
            var dx = 0f
            var dy = 0f
            var hand = Hand.None
            var ticked = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    val c = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (event.changes.count { it.pressed } > 1) {
                        if (hand == Hand.Menu) menu.go(wasOpen)
                        if (hand == Hand.Pages) slide?.letGo(0f)
                        hand = Hand.Child
                        break
                    }
                    if (hand == Hand.None && c.isConsumed) hand = Hand.Child
                    // The lift can carry the last move (a fast swipe): count it before the loop ends.
                    val d = c.positionChangeIgnoreConsumed()
                    dx += d.x; dy += d.y
                    if (!c.pressed) break
                    speed.addPosition(c.uptimeMillis, c.position)
                    if (hand == Hand.Child) {
                        if (wasOpen) break
                        if (!child.idle) continue
                        if (on && inArea && dx > 0) { hand = Hand.Menu; from = menu.fraction }
                        else if (slide == null) break
                        else if (!slide.can()) continue
                        else { hand = Hand.Pages; slide.hold() }
                        child.taken = true
                    } else if (hand == Hand.None && (abs(dx) > slop || abs(dy) > slop)) {
                        val across = abs(dx) > abs(dy) * touch.slant
                        if (across && (if (wasOpen) dx < 0 else on && dx > 0 && inArea)) {
                            hand = Hand.Menu
                            from = menu.fraction
                        } else if (across && !wasOpen && slide != null && slide.can()) {
                            hand = Hand.Pages
                            slide.hold()
                            slide.drag((dx - d.x) / size.width)
                        } else break
                    }
                    if (hand == Hand.Menu) {
                        c.consume()
                        menu.drag(from + dx / panel)
                        if (!wasOpen && !ticked && dx >= far) { ticked = true; Haptic.threshold(view) }
                    }
                    if (hand == Hand.Pages) { c.consume(); slide?.drag(d.x / size.width) }
                }
                val v = speed.calculateVelocity().x
                if (hand == Hand.Menu) {
                    hand = Hand.Child
                    val open = if (wasOpen) -dx < panel * MENU_CLOSE_SHARE && v > -fling else dx >= far && v > -fling || dx >= far / 2 && v >= fling
                    menu.go(open, v / panel)
                }
                if (hand == Hand.Pages) { hand = Hand.Child; slide?.letGo(v / size.width) }
            } finally {
                // The touch was cut off (another window took it): the menu and the pages must not stay between two places.
                if (hand == Hand.Menu) menu.go(wasOpen)
                if (hand == Hand.Pages) slide?.letGo(0f)
            }
        }
    }
}

/** Ours: the rows of the quick list at the most, without New Chat. */
private const val QUICK_ROWS = 6

/** The chats of the quick list: the ones that need you first, not the one on screen. */
@Composable
private fun quickChats(sessions: List<Session>, current: String?): List<Session> = activeOrder(sessions.filter { it.name != current }, unreadSessions()).take(minOf(QUICK_ROWS, ((windowHeightDp() - QUICK_ABOVE) / quickRow()).toInt() - 1).coerceAtLeast(1))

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
            .glass(),
    ) {
        for (i in 0..chats.size) {
            val s = chats.getOrNull(i)
            val on = menu.under == i
            Row(
                Modifier.fillMaxWidth().height(quickRow()).background(if (on) p.control else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable(role = Role.Button) { go(i) }.padding(horizontal = Space.md),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.md),
            ) {
                if (s != null) {
                    val status = chatStatus(s, s.name in unread)
                    Box(Modifier.size(UiTokens.menuMarkSlot), contentAlignment = Alignment.Center) { AgentMark(s.window, p.label, UiTokens.menuMark) }
                    Column(Modifier.weight(1f)) {
                        Text(s.title.ifBlank { if (s.window == SHELL) s.name else "New Chat" }, style = UiTokens.chatRow, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(rowWords(s, status), folderName(s.path)).joinToString(" · "), style = UiTokens.caption1, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    StatusMark(status)
                } else {
                    Box(Modifier.size(UiTokens.menuMarkSlot), contentAlignment = Alignment.Center) { Icon(UiIcons.NewChat, null, Modifier.size(UiTokens.menuMark), tint = p.accentText) }
                    Text("New Chat", style = UiTokens.chatRow, color = p.accentText)
                }
            }
        }
    }
    val rowPx = with(androidx.compose.ui.platform.LocalDensity.current) { quickRow().toPx() }
    LaunchedEffect(menu, chats.size, rowPx) { menu.quickRow = { y -> if (y < 0) null else (y / rowPx).toInt().takeIf { it <= chats.size } } }
}

private val QUICK_ROW = 56.dp
/** The bars over and under the list: in landscape only the rows that fit show. */
private val QUICK_ABOVE = 120.dp
/** A row of the quick list: higher with a large font. */
@Composable
private fun quickRow() = QUICK_ROW * LocalDensity.current.fontScale.coerceAtLeast(1f)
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

/** The ways to change between open chats (Settings, Navigation). The side menu always works. */
internal object SwitchWays {
    const val TITLE = "switch_title"
    const val HOLD = "switch_hold"
    const val STRIP = "switch_strip"
    /** What a way is without a choice of the user. */
    fun on(p: SharedPreferences, key: String) = p.getBoolean(key, key != STRIP)
}

/** The open chats as tabs under the title bar: the agent in the ring of its state, and the title. The tab of the chat on screen is wider and comes into view. */
@Composable
internal fun ChatStrip(sessions: List<Session>, current: String?, onTab: (Session) -> Unit) {
    val p = uiPaletteOf()
    val unread = unreadSessions()
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val here = sessions.indexOfFirst { it.name == current }
    // Twice: the tab grows to its full width after the first scroll, and also when the chat gets its title.
    LaunchedEffect(here, sessions.getOrNull(here)?.title) {
        if (here < 0) return@LaunchedEffect
        repeat(2) {
            list.animateScrollToItem((here - 1).coerceAtLeast(0))
            // The tab before it can push it out at the end: then only as far as all of it shows.
            val info = list.layoutInfo
            val over = info.visibleItemsInfo.firstOrNull { it.index == here }?.let { it.offset + it.size - (info.viewportEndOffset - info.afterContentPadding) }
            if (over == null) list.animateScrollToItem(here) else if (over > 0) list.animateScrollBy(over.toFloat())
            kotlinx.coroutines.delay(Motion.SCREEN.toLong())
        }
    }
    // In the order they opened: a tab does not jump when its state changes.
    androidx.compose.foundation.lazy.LazyRow(
        Modifier.fillMaxWidth().padding(bottom = Space.xs), list, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = UiTokens.margin),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        items(sessions.size, { sessions[it].name }) { i ->
            val s = sessions[i]
            val on = i == here
            val status = chatStatus(s, s.name in unread && !on)
            val fill by androidx.compose.animation.animateColorAsState(if (on) p.control else p.content, UiMotion.fade(), label = "chatTab")
            val wide by androidx.compose.animation.core.animateDpAsState(if (on) UiTokens.tabHere else UiTokens.tabOther, UiMotion.settle(), label = "chatTabWidth")
            Row(
                Modifier.animateItem(UiMotion.fade(), UiMotion.settle(), UiMotion.fade()).pressScale(UiMotion.PRESS_PILL).height(UiTokens.hit).glass(Corners.pill, tint = fill)
                    .clickable(role = Role.Tab) { if (!on) onTab(s) }.semantics { selected = on }.padding(start = Space.xs, end = Space.md),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm),
            ) {
                ChatFace(s.window, s.path.takeIf { s.window != SHELL }, status, size = UiTokens.composerButton)
                Text(
                    s.title.ifBlank { agentName(s.window) }, Modifier.widthIn(max = wide), style = UiTokens.footnote.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal),
                    color = if (status == ChatStatus.Idle || on) (if (on) p.label else p.secondary) else statusColor(status), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** What the menu holds: the one list of chats ([ChatList]), and in reach of the thumb the search, New Chat and the tools ([MenuTools]). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MenuPanel(menu: SideMenu, nav: SessionNav, sessions: List<Session>, current: String?, page: String?, list: LazyListState, onTab: (Session) -> Unit) {
    val p = uiPaletteOf()
    val mttyd = (LocalContext.current.applicationContext as App).mttyd
    var query by remember { mutableStateOf("") }
    var typing by remember { mutableStateOf(false) }
    val keys = LocalFocusManager.current
    BackHandler(query.isNotEmpty()) { query = ""; keys.clearFocus() }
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
            LogoHead(UiTokens.compactMark.value.toInt(), p.label)
            Text("mtty", Modifier.weight(1f), style = UiTokens.headline, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            RunsNow(nav, menu::close)
        }
        ChatList(mttyd, nav, sessions, current, query, onTab, menu::close, Modifier.weight(1f), list)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = Space.sm),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            // A new search starts at its first hit, also when the list was far down.
            UiSearchField(query, { query = it; list.requestScrollToItem(0) }, Modifier.weight(1f).onFocusChanged { typing = it.hasFocus })
            // A pen on a sheet and no word: the sign for a new chat in every chat app.
            Box(
                Modifier.pressScale(UiMotion.PRESS_PILL).size(UiTokens.hit).uiButtonSurface(ButtonKind.Agent)
                    .clickable(role = Role.Button) { menu.close(); nav.newChat(null) }.semantics { contentDescription = "New Chat" },
                contentAlignment = Alignment.Center,
            ) { Icon(UiIcons.NewChat, null, Modifier.size(UiTokens.compactMark), tint = buttonInk(ButtonKind.Agent)) }
        }
        // The keyboard takes their place: the search stands on it, and the hits have the room.
        UiReveal(!(typing && WindowInsets.isImeVisible)) { MenuTools(mttyd, nav, page, menu::close) }
    }
}

/** What runs with no place in the list of chats: a PC that is connected, and the servers with their count. Nothing runs: nothing shows. */
@Composable
private fun RunsNow(nav: SessionNav, close: () -> Unit) {
    val app = LocalContext.current.applicationContext as App
    val web by app.mttyd.web.state.collectAsState()
    val list by app.services.list.collectAsState()
    val states by app.services.states.collectAsState()
    val pcs = if (web?.on == true) web?.pcs.orEmpty().filter { it.open } else emptyList()
    val servers = list.count { states[it.id] == SvcState.Running || states[it.id] == SvcState.Starting }
    val settings = nav.settings
    if (pcs.isNotEmpty() && settings != null) RunMark(UiIcons.Laptop, null, "Connected: ${pcs.joinToString { it.name }}") { close(); settings("Browser") }
    if (servers > 0) RunMark(UiIcons.Servers, servers, if (servers == 1) "1 server runs" else "$servers servers run") { close(); nav.services() }
}

@Composable
private fun RunMark(icon: ImageVector, count: Int?, words: String, onClick: () -> Unit) {
    val p = uiPaletteOf()
    Row(
        Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.hit).widthIn(min = UiTokens.hit).clip(Corners.pill).clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics { contentDescription = words; role = Role.Button; onClick { onClick(); true } }.padding(horizontal = Space.sm),
        horizontalArrangement = Arrangement.spacedBy(Space.xs, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(UiTokens.compactMark), tint = p.accent)
        count?.let { UiCountText(it, UiTokens.subhead, p.label) }
    }
}

/** One tool of the menu. [id] is its key in [TOOL_IDS], [name] the words where there is room for them. */
internal class MenuTool(val id: String, val label: String, val icon: ImageVector, val name: String = label, val go: () -> Unit)

/** Every tool, in the order of [TOOL_IDS]. */
internal fun menuTools(nav: SessionNav): List<MenuTool> = listOfNotNull(
    MenuTool(PAGE_TERMINAL, "Terminal", UiIcons.Terminal) { nav.terminal() },
    nav.usage?.let { go -> MenuTool("usage", "Usage", UiIcons.Usage) { go() } },
    MenuTool("servers", "Servers", UiIcons.Servers) { nav.services() },
    nav.settings?.let { go -> MenuTool("scheduled", "Scheduled", UiIcons.Clock, "Scheduled Chats") { go("Schedules") } },
    MenuTool("desktop", "Plasma", UiIcons.Desktop, "KDE Plasma") { nav.desktop() },
    nav.settings?.let { go -> MenuTool("pc", "Remote", UiIcons.Laptop, "mtty Remote") { go("Browser") } },
    nav.settings?.let { go -> MenuTool("tunnel", "Tunnel", UiIcons.Tunnel) { go("Tunnel") } },
    MenuTool("settings", "Settings", UiIcons.Settings) { nav.page("settings") },
)

/** The first limit of the last chat for the tool Usage, null for any other one. */
@Composable
internal fun toolUsage(mttyd: Mttyd, prefs: SharedPreferences, tool: MenuTool) = if (tool.id == "usage") rememberMenuUsage(mttyd, prefs) else null

/** The icon of a tool. Usage is its live ring ([toolUsage]). */
@Composable
internal fun ToolIcon(tool: MenuTool, usage: UsageBar?, ink: Color) {
    if (usage != null) UsageDial(usage, UiTokens.barIcon, uiPaletteOf().accentText, number = true)
    else Icon(tool.icon, null, Modifier.size(UiTokens.barIcon), tint = ink)
}

/** The prefs of [NavLayout]. The last two are of 3.11.0 and 3.9.0: read only, until the first change. */
private const val BAR_SETS = "bar_sets"
private const val MENU_ROWS = "menu_rows"
private const val MENU_SECOND = "menu_second_row"
private const val OLD_TILES = "drawer_tiles"
private const val OLD_DESKTOP = "tabbar_desktop"

private fun secondOf(prefs: SharedPreferences) = if (prefs.contains(MENU_SECOND)) prefs.getBoolean(MENU_SECOND, false) else null

private fun navLayout(prefs: SharedPreferences) = NavLayout.of(
    prefs.getString(BAR_SETS, null), prefs.getString(MENU_ROWS, null), secondOf(prefs), prefs.getString(OLD_TILES, null), prefs.getBoolean(OLD_DESKTOP, false), AppTheme.bottomBar.value,
)

/** The bar and the menu as the user set them. A change on any screen shows at once. */
@Composable
internal fun rememberNavLayout(prefs: SharedPreferences): NavLayout {
    val sets = rememberPref(prefs, BAR_SETS) { it.getString(BAR_SETS, null) }
    val rows = rememberPref(prefs, MENU_ROWS) { it.getString(MENU_ROWS, null) }
    val second = rememberPref(prefs, MENU_SECOND, ::secondOf)
    return remember(prefs, sets, rows, second, AppTheme.bottomBar.value) { navLayout(prefs) }
}

internal fun saveSets(prefs: SharedPreferences, sets: List<List<String>>) = prefs.edit().putString(BAR_SETS, sets.navText()).apply()
internal fun saveRows(prefs: SharedPreferences, rows: List<List<String>>) = prefs.edit().putString(MENU_ROWS, rows.navText()).apply()
internal fun saveSecond(prefs: SharedPreferences, on: Boolean) = prefs.edit().putBoolean(MENU_SECOND, on).apply()

/** The ids of the tools in the foot of the menu. */
@Composable
internal fun rememberPins(prefs: SharedPreferences): List<String> = rememberNavLayout(prefs).shownRows.flatten()

/** Puts a tool in the foot of the menu, or takes it out. With the first row full it goes to the second, which then shows. */
internal fun pinTool(prefs: SharedPreferences, id: String, on: Boolean) {
    val now = navLayout(prefs)
    val rows = now.rows.pinned(id, on)
    saveRows(prefs, rows)
    saveSecond(prefs, now.second || on && id in rows[1])
}

/**
 * The foot of the menu: one row of tools or two, as the user set them (Settings, Navigation), and More at the end. More holds the other
 * tools, and Edit Tools.
 */
@Composable
private fun MenuTools(mttyd: Mttyd, nav: SessionNav, page: String?, close: () -> Unit) {
    val p = uiPaletteOf()
    val prefs: SharedPreferences = LocalContext.current.getSharedPreferences("mtty", Context.MODE_PRIVATE)
    val all = remember(nav) { menuTools(nav) }
    val layout = rememberNavLayout(prefs)
    // An empty row does not show: More would stand alone in it.
    val rows = layout.shownRows.map { row -> row.mapNotNull { id -> all.firstOrNull { it.id == id } } }.filter { it.isNotEmpty() }.ifEmpty { listOf(emptyList()) }
    var more by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin).padding(bottom = Space.sm).animateContentSize(UiMotion.settle()),
        verticalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        rows.forEachIndexed { i, row ->
            val last = i == rows.lastIndex
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                row.forEach { t ->
                    val usage = toolUsage(mttyd, prefs, t)
                    val words = if (t.id == "usage") usageWords(usage) else t.name
                    MenuButton(words, page == t.id, { close(); if (page != t.id) t.go() }) { ToolIcon(t, usage, it) }
                }
                if (last) Box {
                    MenuButton("More", false, { more = true }) { Icon(Icons.Rounded.MoreHoriz, null, Modifier.size(UiTokens.barIcon), tint = it) }
                    UiDropdownMenu(more, { more = false }) {
                        (all - rows.flatten().toSet()).forEach { t -> UiMenuItem(t.name, t.icon) { more = false; close(); t.go() } }
                        nav.settings?.let { open -> UiMenuItem("Edit Tools", UiIcons.Pen) { more = false; close(); open("Navigation") } }
                    }
                }
            }
        }
    }
}

/** One button of the foot: round, as New Chat over it. [here]: its page is on screen. */
@Composable
private fun MenuButton(words: String, here: Boolean, onClick: () -> Unit, icon: @Composable (ink: Color) -> Unit) {
    Box(
        Modifier.pressScale().size(UiTokens.hit).uiButtonSurface(if (here) ButtonKind.Main else ButtonKind.Plain)
            .clickable(role = Role.Button, onClick = onClick).clearAndSetSemantics { contentDescription = words; role = Role.Button; onClick { onClick(); true } },
        contentAlignment = Alignment.Center,
    ) { icon(if (here) uiPaletteOf().accent else uiPaletteOf().label) }
}

/** What the usage ring of the menu shows: the chat that was on screen last, else the account of the last new chat. */
@Composable
internal fun rememberMenuUsage(mttyd: Mttyd, prefs: SharedPreferences): UsageBar? {
    LaunchedEffect(mttyd) { if (mttyd.usage.value == null) mttyd.send("usage-all") }
    val chat by mttyd.usage.collectAsState()
    val accounts by mttyd.usageAll.collectAsState()
    val last = remember { LaunchPrefs(prefs).lastHarness }
    // A terminal on screen has no usage: the numbers of the last chat stay.
    var kept by remember { mutableStateOf(chat) }
    androidx.compose.runtime.SideEffect { if (chat != null) kept = chat }
    return rememberFirstUsage(chat ?: kept ?: accounts?.firstOrNull { it.harness == last }?.usage?.live(System.currentTimeMillis() / 1000))
}
