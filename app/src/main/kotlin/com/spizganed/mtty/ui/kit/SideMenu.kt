package com.spizganed.mtty.ui.kit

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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.spizganed.mtty.App
import com.spizganed.mtty.LogoHead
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
    menu: SideMenu, swipe: Boolean, nav: SessionNav, sessions: List<Session>, current: String?, page: String?, onTab: (Session) -> Unit,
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
            Box(Modifier.width(width).fillMaxHeight().graphicsLayer { translationX = (menu.fraction - 1f) * size.width }) {
                MenuPanel(menu, nav, sessions, current, page, list, onTab)
            }
            BackHandler(menu.isOpen) { menu.close() }
        }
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

/** What the menu holds: the search and New Chat, the one list of chats ([ChatList]), and the tools ([MenuTools]). */
@Composable
private fun MenuPanel(menu: SideMenu, nav: SessionNav, sessions: List<Session>, current: String?, page: String?, list: LazyListState, onTab: (Session) -> Unit) {
    val p = uiPaletteOf()
    val mttyd = (LocalContext.current.applicationContext as App).mttyd
    var query by remember { mutableStateOf("") }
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
            Row(
                Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.composerButton)
                    .uiButtonSurface(Corners.pill, accent = true)
                    .clickable(role = Role.Button) { menu.close(); nav.newChat(null) }
                    .semantics { contentDescription = "New Chat" }
                    .padding(horizontal = Space.md),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
            ) {
                Icon(Icons.Rounded.Add, null, Modifier.size(UiTokens.pillIcon), tint = p.accentText)
                Text("New", style = UiTokens.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.accentText, maxLines = 1)
            }
        }
        UiSearchField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin).padding(bottom = Space.sm), placeholder = "Search chats")
        ChatList(mttyd, nav, sessions, current, query, onTab, menu::close, Modifier.weight(1f), list)
        MenuTools(nav, page, menu::close)
    }
}

/** One tool of the menu. [id] is the key in the pinned list. */
private class MenuTool(val id: String, val label: String, val icon: ImageVector, val go: () -> Unit)

/** The pref of the pinned tool ids, comma separated. Unset: the defaults. */
private const val MENU_TOOLS = "drawer_tiles"

/**
 * The foot of the menu, the one place of the tools: the pinned ones, Settings and More. A tool that the bottom bar shows is not
 * here a second time. More holds the others, and Edit, which pins and unpins.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MenuTools(nav: SessionNav, page: String?, close: () -> Unit) {
    val p = uiPaletteOf()
    val prefs: SharedPreferences = LocalContext.current.getSharedPreferences("mtty", Context.MODE_PRIVATE)
    val desktop = rememberPref(prefs, TABBAR_DESKTOP) { it.getBoolean(TABBAR_DESKTOP, false) }
    val bar = AppTheme.bottomBar.value
    var quitAsk by remember { mutableStateOf(false) }
    if (quitAsk) QuitDialog { quitAsk = false }
    val all = remember(nav, bar) {
        listOfNotNull(
            MenuTool("terminal", "Terminal", UiIcons.Terminal) { nav.newShell() },
            nav.usage?.let { go -> MenuTool("usage", "Usage", UiIcons.Usage) { go() } },
            MenuTool("servers", "Servers", UiIcons.Servers) { nav.services() }.takeIf { !bar },
            nav.settings?.let { go -> MenuTool("scheduled", "Scheduled", UiIcons.Clock) { go("Schedules") } },
            MenuTool("desktop", "Desktop", UiIcons.Desktop) { nav.desktop() },
            nav.settings?.let { go -> MenuTool("tunnel", "Tunnel", UiIcons.Tunnel) { go("Tunnel") } },
        )
    }
    var pinned by remember { mutableStateOf(prefs.getString(MENU_TOOLS, null)?.split(',')?.filter { it.isNotBlank() }) }
    val pins = pinned ?: listOf("terminal", "usage", "servers", if (desktop) "desktop" else "scheduled")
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
                Text("Shown in the menu", Modifier.weight(1f), style = UiTokens.footnote, color = p.secondary)
                UiButton("Done", small = true, prominent = true) { edit = false }
            }
            FlowRow(Modifier.padding(vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                all.forEach { t ->
                    val on = t.id in pins
                    Row(
                        Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.hit).clip(Corners.pill).background(p.group)
                            .then(if (on) Modifier.border(UiTokens.sheetBorderWidth, p.accent.copy(alpha = UiTokens.FILL), Corners.pill) else Modifier)
                            .clickable(role = Role.Checkbox) {
                                val next = if (on) pins - t.id else pins + t.id
                                pinned = next; prefs.edit().putString(MENU_TOOLS, next.joinToString(",")).apply()
                            }
                            .semantics { contentDescription = if (on) "Unpin ${t.label}" else "Pin ${t.label}" }
                            .padding(horizontal = Space.md),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        Icon(if (on) Icons.Rounded.Check else t.icon, null, Modifier.size(UiTokens.pillIcon), tint = if (on) p.accentText else p.secondary)
                        Text(t.label, style = UiTokens.footnote, color = if (on) p.accentText else p.secondary, maxLines = 1)
                    }
                }
            }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            all.filter { it.id in pins }.forEach { t ->
                UiIconButton(t.icon, t.label, { close(); t.go() }, tint = if (page == t.id) p.accent else null)
            }
            if (!bar) UiIconButton(UiIcons.Settings, "Settings", { close(); if (page != "settings") nav.page("settings") }, tint = if (page == "settings") p.accent else null)
            Box {
                UiIconButton(Icons.Rounded.MoreHoriz, "More tools", { more = true })
                UiDropdownMenu(more, { more = false }) {
                    all.filter { it.id !in pins }.forEach { t -> UiMenuItem(t.label, t.icon) { more = false; close(); t.go() } }
                    UiMenuItem("Edit Tools", UiIcons.Pen) { more = false; edit = true }
                    UiMenuItem("Quit", UiIcons.Quit) { more = false; quitAsk = true }
                }
            }
        }
    }
}
