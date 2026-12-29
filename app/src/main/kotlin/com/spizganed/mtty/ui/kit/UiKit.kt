package com.spizganed.mtty.ui.kit
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.draw.drawBehind
import com.spizganed.mtty.ui.settings.fadeEdges
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.launch
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material.icons.rounded.Download
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlin.math.roundToInt

/* The page kit: the parts every page is made of (docs/DESIGN.md): the frame, groups, rows, buttons, alerts and pills. */

/** Words that Apple's title-style capitals keep small: articles, coordinating conjunctions, prepositions of 3 letters or fewer. */
private val SMALL_WORDS = setOf("a", "an", "the", "and", "but", "or", "nor", "for", "so", "yet", "as", "at", "by", "in", "of", "on", "to", "up", "via", "per", "vs")

/** Names that keep their own spelling. */
private val OWN_SPELLING = setOf("mtty", "sidepod", "mttyd", "gh", "glab", "tmux", "ssh", "npm", "fish", "bash", "zsh")

/**
 * Apple's title-style capitals for UI copy: every word starts with a capital, except small words that are not first or last.
 * A word with a digit, a dot, a slash or a capital after its first letter keeps its spelling (versions, paths, OpenCode).
 */
fun uiTitle(text: String): String {
    val words = text.split(' ')
    return words.mapIndexed { i, w ->
        val core = w.trimStart('(', '"').trimEnd(')', '"', ':', ',', '.')
        val lower = core.lowercase()
        when {
            core.isEmpty() -> w
            lower in OWN_SPELLING -> w
            core.any { it.isDigit() || it == '/' || it == '.' || it == '~' || it == '@' } -> w
            core.drop(1).any { it.isUpperCase() } -> w
            i != 0 && i != words.lastIndex && lower in SMALL_WORDS -> w.replace(core, lower)
            else -> w.replace(core, core.split('-').joinToString("-") { p -> p.replaceFirstChar { it.uppercaseChar() } })
        }
    }.joinToString(" ")
}

/**
 * Set around a page that the bottom bar shows beside the others, but that opens as a window of its own without the bar (Usage, a page of
 * Settings): the action of its menu button. Its [FadeDialog] draws in place, and its [UiFrame] has the menu button in the place of Back.
 */
internal val LocalPageMenu = androidx.compose.runtime.staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * A page frame: one bar with a button, the title next to it and the page [actions] at the end, then [content], which fades under the
 * bar when it scrolls. The title stays: it does not scroll away. The [subtitle] sits under it.
 * The bar starts with one button: [menu] given (a top page of the home) opens the menu drawer; else a back arrow runs [onBack],
 * or the system Back when [onBack] is null. The system Back gesture goes back too.
 * [copy] false keeps the title as it is (a file or folder name); true gives it title-style capitals. [fade] false: something stands still
 * under the bar, so nothing fades there.
 */
@Composable
fun UiFrame(
    title: String, subtitle: String? = null, copy: Boolean = true, actions: (@Composable RowScope.() -> Unit)? = null,
    menu: (() -> Unit)? = null, onBack: (() -> Unit)? = null, fade: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = uiPaletteOf()
    @Suppress("NAME_SHADOWING") val menu = menu ?: LocalPageMenu.current
    val shown = if (copy) uiTitle(title) else title
    val dispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    var scrolled by remember { mutableFloatStateOf(0f) } // how far the content scrolled, for the edge fade
    val connection = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                scrolled = (scrolled - consumed.y).coerceAtLeast(0f)
                return Offset.Zero
            }
        }
    }
    val edge by animateFloatAsState(if (fade && scrolled > 1f) 1f else 0f, UiMotion.fade(), label = "edge")
    // Landscape: the side navigation bar and the camera take the ends of the rows. The keyboard takes the bottom.
    Column(Modifier.fillMaxSize().background(p.content).statusBarsPadding().windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing.only(androidx.compose.foundation.layout.WindowInsetsSides.Horizontal)).imePadding()) {
        // The first button sits [MENU_TOP] under the status bar, at the same height in every bar.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = MENU_TOP).heightIn(min = UiTokens.hit),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.composerGap),
        ) {
            if (menu != null) {
                // A top page of the home: no session is in view, so every session with a new reply counts.
                val sessions by (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).mttyd.sessions.collectAsState()
                UiMenuIconButton("Open menu", menuNews(sessions, null), onClick = menu)
            } else {
                UiIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack ?: { dispatcher?.onBackPressed(); Unit })
            }
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                UiSwapText(shown, if (menu != null) UiTokens.title2 else UiTokens.headline, p.label)
                subtitle?.let { UiSwapText(it, UiTokens.footnote, p.secondary) }
            }
            // Buttons that come and go with the content (a Storage part) fade, and keep their last look while they leave.
            var lastActions by remember { androidx.compose.runtime.mutableStateOf(actions) }
            if (actions != null) lastActions = actions
            androidx.compose.animation.AnimatedVisibility(
                actions != null,
                enter = androidx.compose.animation.fadeIn(UiMotion.fade()) + androidx.compose.animation.expandHorizontally(UiMotion.settle()),
                exit = androidx.compose.animation.fadeOut(UiMotion.fade()) + androidx.compose.animation.shrinkHorizontally(UiMotion.collapse()),
            ) { Row(Modifier.height(UiTokens.hit), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { lastActions?.invoke(this) } }
        }
        Box(Modifier.weight(1f).fillMaxWidth().nestedScroll(connection)) {
            Column(Modifier.fillMaxSize()) { androidx.compose.runtime.CompositionLocalProvider(LocalPageMenu provides null, LocalInDialog provides false) { content() } }
            // The scroll edge effect: content fades under the bar once it scrolls.
            Box(Modifier.fillMaxWidth().height(UiTokens.margin).alpha(edge).background(Brush.verticalGradient(listOf(p.content, p.content.copy(alpha = 0f)))))
        }
    }
}

/**
 * A Glass page: [UiFrame] with [content] in one vertical scroll (or none, when [scroll] is false and the content scrolls by
 * itself). [foot] keeps room at the end, for example for the floating tab bar.
 */
@Composable
fun UiPage(
    title: String, subtitle: String? = null, copy: Boolean = true, foot: Dp = UiTokens.margin * 2,
    actions: (@Composable RowScope.() -> Unit)? = null, scroll: Boolean = true, menu: (() -> Unit)? = null, onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    UiFrame(title, subtitle, copy, actions, menu, onBack) {
        Column(
            Modifier.fillMaxSize().let { if (scroll) it.verticalScroll(rememberScrollState()) else it }
                .padding(start = UiTokens.margin, end = UiTokens.margin, bottom = foot),
            content = content,
        )
    }
}

/** The rows of one group. Each [row] call adds one row; the group draws the separators between them. */
class UiGroupScope {
    internal val rows = mutableListOf<@Composable () -> Unit>()
    fun row(content: @Composable () -> Unit) { rows += content }
}

/**
 * A grouped list: an optional [header] (title-style capitals) over it, the rows on one rounded block, an optional [footer].
 * [separate] gives each row its own rounded card, [UiTokens.cardGap] apart, with no separators (lists of chats and sessions).
 * In a [UiDialog] every group is bare rows from edge to edge, with a full line over a group that has something above it.
 */
@Composable
fun UiGroup(header: String? = null, footer: String? = null, separate: Boolean = false, flat: Boolean = false, rows: UiGroupScope.() -> Unit) {
    val p = uiPaletteOf()
    val list = UiGroupScope().apply(rows).rows
    val bare = LocalInDialog.current
    var below by remember { androidx.compose.runtime.mutableStateOf(false) }
    // One Column: a group inside a Crossfade, a UiReveal or a Box (they stack their children) keeps its header, rows and
    // footer in order. Without it the footer drew over the first row.
    Column(
        if (!bare) Modifier.fillMaxWidth()
        else Modifier.onPlaced { below = it.positionInParent().y > 0f }.edgeToEdge()
            .drawBehind { if (below) drawRect(p.separator, size = size.copy(height = UiTokens.hairline.toPx())) }.padding(top = Space.xs),
    ) {
    header?.let { Text(uiTitle(it), Modifier.padding(start = UiTokens.margin, top = 4.dp, bottom = 6.dp), style = UiTokens.footnote, color = p.secondary) }
    // A row that grows, shrinks or comes and goes moves the block smoothly, not in one step.
    // [flat]: a list that people scan (files, changes, processes) has flat rows on the ground, as Chats and History. Settings
    // and forms keep the filled group. A touch shows a rounded wash.
    if (list.isNotEmpty() && flat) Column(Modifier.fillMaxWidth().animateContentSize(UiMotion.settle())) {
        list.forEach { r -> Box(Modifier.fillMaxWidth().clip(Corners.row)) { r() } }
    }
    else if (list.isNotEmpty() && separate && !bare) Column(Modifier.fillMaxWidth().animateContentSize(UiMotion.settle()), verticalArrangement = Arrangement.spacedBy(UiTokens.cardGap)) {
        list.forEach { r -> Box(Modifier.pressScale(UiMotion.PRESS_CARD).fillMaxWidth().glass(Corners.row)) { r() } }
    }
    else if (list.isNotEmpty()) Column(Modifier.fillMaxWidth().then(if (bare) Modifier else Modifier.glass()).animateContentSize(UiMotion.settle())) {
        list.forEachIndexed { i, r ->
            r()
            if (i != list.lastIndex) Box(Modifier.padding(start = UiTokens.margin).fillMaxWidth().height(0.5.dp).background(p.separator))
        }
    }
    footer?.let { Text(it, Modifier.padding(start = UiTokens.margin, end = UiTokens.margin, top = 8.dp), style = UiTokens.footnote, color = p.secondary) }
    Spacer(Modifier.height(if (bare) Space.xs else 12.dp))
    }
}

/** Takes back the side padding of a [UiDialog]. */
private fun Modifier.edgeToEdge() = layout { m, c ->
    val pad = UiTokens.margin.roundToPx()
    val wide = m.measure(c.copy(minWidth = c.maxWidth + pad * 2, maxWidth = c.maxWidth + pad * 2))
    layout(c.maxWidth, wide.height) { wide.place(-pad, 0) }
}

/**
 * One row: an optional [icon] or [leading] mark, a title, an optional detail line, an optional value at the end, and a chevron when
 * it opens a page. [copy] false keeps the title as it is (a file, a model, a name); true gives it title-style capitals.
 * [destructive] makes the title red (Apple: a destructive action). [trailing] replaces the value (a button, a spinner, a switch).
 * [detailLines]: the most lines of the detail (1 for the subtitles of the Settings list).
 * [detailIconPath]: a path in a project; the icon of that project stands before the detail line (nothing when it has none).
 * [detailColor] colours the detail line (the accent for "Waiting for you"). [compact]: a lower row with one line of title and
 * one of detail, for long lists that are scanned (the sessions of the menu drawer). [mono]: the title in monospace (a command).
 */
@Composable
fun UiRow(
    title: String, detail: String? = null, icon: ImageVector? = null, value: String? = null, chevron: Boolean = false,
    destructive: Boolean = false, enabled: Boolean = true, copy: Boolean = true, onLongClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null, trailing: (@Composable RowScope.() -> Unit)? = null, detailColor: Color? = null,
    compact: Boolean = false, mono: Boolean = false, detailLines: Int = 3, detailIconPath: String? = null, detailMark: (@Composable () -> Unit)? = null, info: String? = null, iconTint: Color? = null, onClick: (() -> Unit)? = null,
) {
    val p = uiPaletteOf()
    @Suppress("NAME_SHADOWING") val enabled = enabled && LocalUiEnabled.current
    val ink = when { !enabled -> p.secondary; destructive -> MaterialTheme.colorScheme.error; else -> p.label }
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (compact) UiTokens.compactRow else UiTokens.rowHeight)
            .let { if (onClick != null || onLongClick != null) it.combinedClickable(enabled = enabled, role = Role.Button, onLongClick = onLongClick, onClick = onClick ?: {}) else it }
            .padding(horizontal = if (compact) UiTokens.gap else UiTokens.margin, vertical = if (compact) Space.xs else UiTokens.rowPad),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.let { it(); Spacer(Modifier.width(UiTokens.gap)) }
        icon?.let {
            Icon(it, null, Modifier.size(if (compact) UiTokens.compactMark else 22.dp), tint = if (destructive) ink else iconTint ?: p.secondary)
            Spacer(Modifier.width(UiTokens.gap))
        }
        Column(Modifier.weight(1f)) {
            val name = if (copy) uiTitle(title) else title
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f, fill = false), style = if (mono) UiTokens.footnote.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) else UiTokens.body, color = ink, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                info?.let { UiInfoMark(name, it) }
            }
            detail?.takeIf { it.isNotBlank() || detailMark != null }?.let { d ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                    if (detailIconPath != null) ProjectIconAt(detailIconPath, UiTokens.detailIcon)
                    detailMark?.invoke()
                    Text(d, Modifier.weight(1f, fill = false), style = if (compact) UiTokens.caption1 else UiTokens.footnote, color = detailColor ?: p.secondary, maxLines = if (compact) 1 else detailLines, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        value?.let { Spacer(Modifier.width(8.dp)); UiSwapText(it, UiTokens.body, p.secondary, Modifier.widthIn(max = 180.dp)) }
        trailing?.let { Spacer(Modifier.width(8.dp)); it() }
        if (chevron) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(UiTokens.rowChevron), tint = p.secondary)
    }
}

/**
 * One item of a popup menu: an [icon] at the start, then the [label]. [destructive] makes both red (Delete, Remove, Close).
 * [trailing] shows a mark at the end (a check for an attribute that is on).
 */
/** Ours: the narrowest and the widest popup menu (Material: 112 to 280 dp). */
private val MENU_MIN_WIDTH = 160.dp
private val MENU_MAX_WIDTH = 280.dp

@Composable
fun UiMenuItem(
    label: String, icon: ImageVector, destructive: Boolean = false, trailing: (@Composable () -> Unit)? = null, tint: Color? = null, onClick: () -> Unit,
) {
    // Body text, a 20 dp icon and the hit height: the Material item (17 sp semibold, 48 dp, wide padding) was too big for a menu.
    val p = uiPaletteOf()
    @Suppress("NAME_SHADOWING") val destructive = destructive || saysNo(label)
    val red = MaterialTheme.colorScheme.error
    Row(
        Modifier.fillMaxWidth().widthIn(min = MENU_MIN_WIDTH, max = MENU_MAX_WIDTH).heightIn(min = UiTokens.rowHeight).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = UiTokens.chatMargin),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.composerGap),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = if (destructive) red else tint ?: p.label)
        Text(label, Modifier.weight(1f), style = UiTokens.body, color = if (destructive) red else p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing?.let { Box(Modifier.heightIn(min = 20.dp), contentAlignment = Alignment.Center) { it() } }
    }
}

/** The line in a popup menu before what closes or deletes. */
@Composable
fun MenuLine() = Box(Modifier.fillMaxWidth().padding(horizontal = UiTokens.chatMargin, vertical = Space.xs).height(UiTokens.hairline).background(uiPaletteOf().separator))

/**
 * A row that opens in place (Apple: an inline picker in a list). Closed, it shows the [title] and the current [value]; a tap opens
 * its [content] under it, and the chevron turns down. The caller keeps one row open at a time, so a dialog stays short.
 */
@Composable
fun UiExpandRow(title: String, value: String?, open: Boolean, onToggle: () -> Unit, icon: ImageVector? = null, content: @Composable () -> Unit) {
    val p = uiPaletteOf()
    val turn by animateFloatAsState(if (open) 90f else 0f, UiMotion.settle(), label = "chevron")
    Column(Modifier.semantics { stateDescription = if (open) "Open" else "Closed" }) {
        UiRow(
            title, value = value, icon = icon, copy = false, onClick = onToggle,
            trailing = { Icon(Icons.Rounded.ChevronRight, null, Modifier.size(UiTokens.rowChevron).graphicsLayer { rotationZ = turn }, tint = p.secondary) },
        )
        androidx.compose.animation.AnimatedVisibility(
            open,
            enter = androidx.compose.animation.expandVertically(UiMotion.settle()) + androidx.compose.animation.fadeIn(UiMotion.fade()),
            exit = androidx.compose.animation.shrinkVertically(UiMotion.collapse()) + androidx.compose.animation.fadeOut(UiMotion.fade()),
        ) { Column { content() } }
    }
}

/**
 * A row for a choice of 2 to 4 values: an [icon] and a [title] (and an optional [detail]) above a segmented control.
 * One look for every choice in Settings; the value in use is the selected segment.
 */
@Composable
fun UiChoiceRow(title: String, icon: ImageVector?, options: List<String>, selected: String?, detail: String? = null, info: String? = null, onPick: (String) -> Unit) {
    val p = uiPaletteOf()
    Column(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad)) {
        Row(Modifier.heightIn(min = UiTokens.rowHeight - UiTokens.rowPad * 2), verticalAlignment = Alignment.CenterVertically) {
            icon?.let { Icon(it, null, Modifier.size(UiTokens.rowIcon), tint = p.secondary); Spacer(Modifier.width(UiTokens.gap)) }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(uiTitle(title), Modifier.weight(1f, fill = false), style = UiTokens.body, color = p.label)
                    info?.let { UiInfoMark(uiTitle(title), it) }
                }
                detail?.takeIf { it.isNotBlank() }?.let { Text(it, style = UiTokens.footnote, color = p.secondary) }
            }
        }
        Spacer(Modifier.height(6.dp))
        UiSegmented(options, selected, onPick = onPick)
    }
}

/** What a setting does, in at most three sentences: the shared dialog with the title of the row. */
@Composable
fun UiInfoDialog(title: String, info: String, onClose: () -> Unit) =
    UiAlert(onClose, { Text(uiTitle(title)) }, { Text(info) }, { UiAlertButton("Got It", main = true, onClick = onClose) }, null, wide = true)

/** The quiet "i" after the title of a row. It takes a little room and touches in 48 dp, so the row keeps its height. */
@Composable
private fun UiInfoMark(title: String, info: String) {
    var open by remember { androidx.compose.runtime.mutableStateOf(false) }
    Box(Modifier.size(32.dp, 20.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.requiredSize(48.dp).clip(CircleShape).combinedClickable(role = Role.Button) { open = true }.semantics { contentDescription = "About $title" },
            contentAlignment = Alignment.Center,
        ) { Icon(UiIcons.Info, null, Modifier.size(18.dp), tint = uiPaletteOf().secondary) }
    }
    if (open) UiInfoDialog(title, info) { open = false }
}

/**
 * A row with a switch (Apple: a switch only in a list row). The whole row toggles, and a screen reader hears one switch with the
 * title. [busy] shows the activity indicator and blocks the switch; [enabled] false only blocks it. [icon] goes at the start.
 */
@Composable
fun UiToggleRow(title: String, detail: String? = null, checked: Boolean, busy: Boolean = false, icon: ImageVector? = null, enabled: Boolean = true, info: String? = null, onChange: (Boolean) -> Unit) {
    val p = uiPaletteOf()
    val view = androidx.compose.ui.platform.LocalView.current
    @Suppress("NAME_SHADOWING") val enabled = enabled && LocalUiEnabled.current
    val src = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = UiTokens.rowHeight)
            .toggleable(checked, src, null, enabled = !busy && enabled, role = Role.Switch) { Haptic.toggle(view, it); onChange(it) }
            .padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { Icon(it, null, Modifier.size(UiTokens.rowIcon), tint = p.secondary); Spacer(Modifier.width(UiTokens.gap)) }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(uiTitle(title), Modifier.weight(1f, fill = false), style = UiTokens.body, color = if (enabled) p.label else p.secondary)
                info?.let { UiInfoMark(uiTitle(title), it) }
            }
            detail?.takeIf { it.isNotBlank() }?.let { Text(it, style = UiTokens.footnote, color = p.secondary) }
        }
        if (busy) { UiSpinner(); Spacer(Modifier.width(8.dp)) }
        UiSwitch(checked, enabled = !busy && enabled, interaction = src)
    }
}

/**
 * The switch of iOS: a pill track (system green when on) and a white knob. While a finger is on it, the knob widens and turns to
 * glass (Apple, Liquid Glass: the knob of a toggle turns into glass while the person touches it). [onChange] null: the row toggles.
 */
@Composable
fun UiSwitch(checked: Boolean, enabled: Boolean = true, interaction: MutableInteractionSource? = null, onChange: ((Boolean) -> Unit)? = null) {
    val p = uiPaletteOf()
    val src = interaction ?: remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val at by animateFloatAsState(if (checked) 1f else 0f, UiMotion.settle(), label = "switch")
    val wide by animateFloatAsState(if (pressed) 1f else 0f, UiMotion.press(), label = "knob")
    val track = androidx.compose.ui.graphics.lerp(p.label.copy(alpha = 0.16f), p.accent, at)
    Box(
        Modifier.size(UiTokens.switchWidth, UiTokens.switchHeight).alpha(if (enabled) 1f else 0.4f).clip(CircleShape).background(track)
            .let { m -> if (onChange != null) m.toggleable(checked, src, null, enabled, Role.Switch) { onChange(it) } else m },
    ) {
        val knob = UiTokens.switchHeight - 4.dp
        val knobWidth = knob + 6.dp * wide
        val travel = UiTokens.switchWidth - knobWidth - 4.dp
        Box(
            Modifier.offset { IntOffset((2.dp.toPx() + travel.toPx() * at).roundToInt(), 2.dp.roundToPx()) }
                .size(knobWidth, knob).clip(CircleShape)
                .background(if (pressed) Color.White.copy(alpha = 0.55f) else Color.White),
        )
    }
}

/** The activity indicator: the 3D circle spinner ([CircleSpinner3D]), one style for every busy place. */
@Composable
fun UiSpinner(size: Dp = 20.dp) = CircleSpinner3D(size)

/** False: the rows and controls under it take no touch ([UiEnabled]). */
internal val LocalUiEnabled = androidx.compose.runtime.compositionLocalOf { true }

/** Settings of something that is not on the phone yet: they stay in view, greyed out, until [on]. */
@Composable
fun UiEnabled(on: Boolean, content: @Composable () -> Unit) {
    val alpha by animateFloatAsState(if (on) 1f else UiTokens.OFF, UiMotion.fade(), label = "enabled")
    Column(Modifier.fillMaxWidth().graphicsLayer { this.alpha = alpha }) {
        androidx.compose.runtime.CompositionLocalProvider(LocalUiEnabled provides on, content = content)
    }
}

/**
 * The head of a page for something to download: its [mark], [name] and one [line]. Under it the download button with its size, or the progress
 * ([part], 0 to 1) while it loads. [button] null: nothing to download.
 */
@Composable
fun UiDownloadHead(name: String, line: String, button: String?, part: Float?, error: String? = null, onDownload: () -> Unit, mark: @Composable () -> Unit) {
    val p = uiPaletteOf()
    Column(Modifier.fillMaxWidth().padding(vertical = UiTokens.margin), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        mark()
        Text(name, style = UiTokens.title2, color = p.label)
        Text(line, style = UiTokens.footnote, color = p.secondary, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        UiReveal(error != null) { UiNote(rememberKept(error), error = true) }
        UiReveal(part != null) {
            val now by animateFloatAsState(part ?: 0f, UiMotion.settle(), label = "download")
            Row(Modifier.fillMaxWidth().heightIn(min = UiTokens.hit), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                UiBar(now, Modifier.weight(1f), color = p.accent)
                Text("${((part ?: 1f) * 100).toInt()}%", style = UiTokens.subhead, color = p.secondary)
            }
        }
        UiReveal(part == null && button != null) { UiButton(rememberKept(button), Modifier.fillMaxWidth(), icon = androidx.compose.material.icons.Icons.Rounded.Download, prominent = true, onClick = onDownload) }
    }
}

/** A row that is one action, its label in the label color or red (Apple: a button in a list). */
@Composable
fun UiActionRow(label: String, icon: ImageVector? = null, destructive: Boolean = false, enabled: Boolean = true, info: String? = null, onClick: () -> Unit) {
    val p = uiPaletteOf()
    @Suppress("NAME_SHADOWING") val destructive = destructive || saysNo(label)
    @Suppress("NAME_SHADOWING") val enabled = enabled && LocalUiEnabled.current
    val ink = when { !enabled -> p.secondary; destructive -> MaterialTheme.colorScheme.error; else -> p.label }
    Row(
        Modifier.fillMaxWidth().heightIn(min = UiTokens.rowHeight).combinedClickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = UiTokens.margin), verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { Icon(it, null, Modifier.size(UiTokens.rowIcon), tint = ink); Spacer(Modifier.width(UiTokens.gap)) }
        Text(uiTitle(label), Modifier.weight(1f, fill = false), style = UiTokens.body.copy(fontWeight = FontWeight.SemiBold), color = ink)
        info?.let { UiInfoMark(uiTitle(label), it) }
    }
}

/**
 * A capsule button in the colour of its [ButtonKind]. [prominent]: the one main action of a page. [go]: it starts something. [destructive]: Delete, Stop;
 * a [small] one is grey with red words, as many can stand in a list. [small]: a button under a row ([RowAction]): 32 dp high with footnote text; the touch area stays 48 dp. [copy] false keeps the label as it is (a name or a choice that the agent words). A press scales it.
 */
@Composable
fun UiButton(label: String, modifier: Modifier = Modifier, icon: ImageVector? = null, prominent: Boolean = false, enabled: Boolean = true, destructive: Boolean = false, small: Boolean = false, copy: Boolean = true, go: Boolean = false, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    // A change of state (Start to Stop, enabled to disabled) fades: the fill and ink move, the label and icon cross fade.
    val no = !destructive && saysNo(label)
    val quietRed = destructive && small || no
    val kind = if (go) ButtonKind.Go else if (no) ButtonKind.Plain else if (prominent) ButtonKind.Main else if (destructive && !small) ButtonKind.Danger else ButtonKind.Plain
    val ink by androidx.compose.animation.animateColorAsState(if (quietRed && enabled) MaterialTheme.colorScheme.error else buttonColors(kind, enabled).second, UiMotion.fade(), label = "buttonInk")
    Box(
        modifier.then(if (small) Modifier.minimumInteractiveComponentSize() else Modifier).pressScale(UiMotion.PRESS_PILL)
            .heightIn(min = if (small) UiTokens.smallButton else UiTokens.hit)
            .uiButtonSurface(kind, enabled)
            .combinedClickable(src, null, enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = if (small) UiTokens.gap else UiTokens.margin),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.animation.Crossfade(label to icon, animationSpec = UiMotion.fade(), label = "buttonLabel") { (text, mark) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                mark?.let { Icon(it, null, Modifier.size(if (small) 16.dp else 20.dp), tint = ink); Spacer(Modifier.width(if (small) Space.xs else 6.dp)) }
                Text(if (copy) uiTitle(text) else text, style = if (small) UiTokens.footnote.copy(fontWeight = FontWeight.SemiBold) else UiTokens.headline, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A thin bar for a part of a whole (a disk, a folder against the biggest). */
@Composable
fun UiBar(fraction: Float, modifier: Modifier = Modifier, color: Color = uiPaletteOf().label, mark: Float? = null) {
    val p = uiPaletteOf()
    // [mark]: a thin upright line at that part of the bar (the usage page: where an even rate is now).
    Box(modifier.fillMaxWidth().height(if (mark != null) 14.dp else 6.dp), contentAlignment = Alignment.CenterStart) {
        Box(Modifier.fillMaxWidth().height(6.dp).clip(Corners.pill).background(p.separator)) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().clip(Corners.pill).background(color))
        }
        mark?.let {
            Box(Modifier.fillMaxWidth(it.coerceIn(0.01f, 1f)).fillMaxHeight(), contentAlignment = Alignment.CenterEnd) {
                Box(Modifier.width(3.dp).fillMaxHeight().clip(Corners.pill).background(p.secondary))
            }
        }
    }
}

/** A short status line under a group: progress or an error. */
@Composable
fun UiNote(text: String, error: Boolean = false) {
    Text(
        text, Modifier.padding(start = UiTokens.margin, end = UiTokens.margin, bottom = UiTokens.gap),
        style = UiTokens.footnote, color = if (error) MaterialTheme.colorScheme.error else uiPaletteOf().secondary,
    )
}

/**
 * An alert of Apple: a centered title and message on a rounded panel, then the buttons under a separator, side by side (two) or
 * stacked. The buttons come as the slots of a Material alert ([confirm], [dismiss]); the separators and the order are Apple's
 * (Cancel at the leading side).
 * [text] scrolls in a box of at most 360 dp. A scroll inside [text] needs its own height limit first
 * (`Modifier.heightIn(max = ...).verticalScroll(...)`): with no limit it gets an endless height, and Compose stops the app.
 * [wide]: a dialog to read (the info of a setting, the notes of an update): almost the whole width, up to 85 % of the screen high,
 * the text at the start, its cut edge faded.
 */
@Composable
fun UiAlert(onDismiss: () -> Unit, title: (@Composable () -> Unit)?, text: (@Composable () -> Unit)?, confirm: @Composable () -> Unit, dismiss: (@Composable () -> Unit)?, wide: Boolean = false) {
    val p = uiPaletteOf()
    val shape = Corners.box
    // Read here: inside the dialog the window is the dialog.
    val tallest = windowHeightDp() * 0.85f
    FadeDialog(onDismiss, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = !wide)) {
      // A dialog is its own window: it sets the content colour itself.
      androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides p.label) {
        Column(
            (if (wide) Modifier.padding(horizontal = UiTokens.margin).widthIn(max = UiTokens.readWidth).fillMaxWidth().heightIn(max = tallest)
            else Modifier.widthIn(max = UiTokens.alertWidth)).glass(shape),
        ) {
            // The buttons get their room first: in landscape a long text scrolls in what is left.
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().padding(UiTokens.margin), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                title?.let {
                    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalTextStyle provides UiTokens.headline.copy(textAlign = TextAlign.Center, color = p.label)) { it() }
                }
                text?.let {
                    val style = if (wide) UiTokens.subhead.copy(textAlign = TextAlign.Start, color = p.label) else UiTokens.footnote.copy(textAlign = TextAlign.Center, color = p.label)
                    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalTextStyle provides style) {
                        val scroll = rememberScrollState()
                        Box((if (wide) Modifier.weight(1f, fill = false).fillMaxWidth().fadeEdges(scroll, false) else Modifier.heightIn(max = 360.dp)).verticalScroll(scroll)) { it() }
                    }
                }
            }
            // The buttons are glass capsules (never invisible at rest), side by side, under the text.
            Row(Modifier.fillMaxWidth().padding(start = UiTokens.gap, end = UiTokens.gap, bottom = UiTokens.gap), horizontalArrangement = Arrangement.spacedBy(UiTokens.gap), verticalAlignment = Alignment.CenterVertically) {
                dismiss?.let { Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { it() } }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { confirm() }
            }
        }
      }
    }
}

/** The clear button of a text or search field (Apple: an x in a filled circle at the trailing end). */
@Composable
fun UiClear(onClear: () -> Unit) {
    val p = uiPaletteOf()
    Box(
        Modifier.pressScale().size(UiTokens.hit).clip(CircleShape).combinedClickable(role = Role.Button, onClick = onClear).semantics { contentDescription = "Clear" },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(18.dp).clip(CircleShape).background(p.secondary), contentAlignment = Alignment.Center) {
            Icon(UiIcons.Close, null, Modifier.size(12.dp), tint = p.content)
        }
    }
}

/** A stepper of Apple: minus and plus in one capsule, for a small range of values. */
@Composable
fun UiStepper(canDown: Boolean, canUp: Boolean, onDown: () -> Unit, onUp: () -> Unit) {
    val p = uiPaletteOf()
    Row(Modifier.clip(Corners.pill).background(p.label.copy(alpha = 0.10f)), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(UiTokens.hit + 4.dp, UiTokens.hit - 8.dp).combinedClickable(enabled = canDown, role = Role.Button, onClick = onDown).semantics { contentDescription = "Less" }, contentAlignment = Alignment.Center) {
            Text("−", style = UiTokens.title2.copy(fontWeight = FontWeight.Normal), color = if (canDown) p.label else p.secondary)
        }
        Box(Modifier.width(0.5.dp).height(18.dp).background(p.separator))
        Box(Modifier.size(UiTokens.hit + 4.dp, UiTokens.hit - 8.dp).combinedClickable(enabled = canUp, role = Role.Button, onClick = onUp).semantics { contentDescription = "More" }, contentAlignment = Alignment.Center) {
            Text("+", style = UiTokens.title2.copy(fontWeight = FontWeight.Normal), color = if (canUp) p.label else p.secondary)
        }
    }
}

/**
 * A dialog window that fades in, and fades out when it asks to close (Back, a tap outside, or [content] calling the
 * `close` it gets). [onDismiss] runs after the fade out. Role: dialog.
 * [page] true: the window is a page, not a dialog. It slides in from the end edge on the push spring and slides out the same way
 * (Reduce Motion: the fade). Use it for a page that opens over the screens.
 */
@Composable
internal fun FadeDialog(
    onDismiss: () -> Unit,
    properties: androidx.compose.ui.window.DialogProperties = androidx.compose.ui.window.DialogProperties(),
    page: Boolean = false,
    content: @Composable (close: () -> Unit) -> Unit,
) {
    if (page && LocalPageMenu.current != null) { content(onDismiss); return }
    val fade = remember { androidx.compose.animation.core.Animatable(0f) }
    val ms = if (Motion.off()) 0 else Motion.SMALL
    val slides = page && !Motion.reduced()
    // 1 = off the end edge, 0 = in place.
    val slide = remember { androidx.compose.animation.core.Animatable(if (slides) 1f else 0f) }
    var closing by remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(closing) {
        if (slides) slide.animateTo(if (closing) 1f else 0f, UiMotion.reveal())
        else fade.animateTo(if (closing) 0f else 1f, androidx.compose.animation.core.tween(ms))
        if (closing) onDismiss()
    }
    val close = { closing = true }
    Dialog(close, properties) {
        // A dialog is its own window: its frames go to the performance hint too (Hint).
        val view = androidx.compose.ui.platform.LocalView.current
        androidx.compose.runtime.DisposableEffect(view) {
            val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
            // A page has no dim of its own: it slides over the screens.
            if (page) window?.setDimAmount(0f)
            val stop = window?.let { Hint.attach(it) }
            onDispose { stop?.invoke() }
        }
        // As soon as the dialog starts closing, mark its window non-touchable so Android passes taps straight through to the screen underneath.
        androidx.compose.runtime.LaunchedEffect(closing) {
            if (closing) {
                val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
                window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            }
        }
        Box(Modifier.graphicsLayer { if (slides) translationX = slide.value * size.width else alpha = fade.value }) { content(close) }
    }
}

/**
 * A part of a screen that shows and hides in place (a banner, a row of chips): it fades and grows open, then fades and shrinks
 * closed. Role: inline reveal. [content] keeps its last state while it closes.
 */
@Composable
fun UiReveal(visible: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    androidx.compose.animation.AnimatedVisibility(
        visible, modifier,
        enter = androidx.compose.animation.fadeIn(UiMotion.fade()) + androidx.compose.animation.expandVertically(UiMotion.settle()),
        exit = androidx.compose.animation.fadeOut(UiMotion.fade()) + androidx.compose.animation.shrinkVertically(UiMotion.collapse()),
    ) { content() }
}

/**
 * The messages of a screen (a file that is missing, an error of the agent): a glass capsule over the content, not the
 * default Material bar. The text wraps. Role: toast. The host fades it in and out. An action label (Undo) shows as a button.
 */
@Composable
fun UiSnackbarHost(state: androidx.compose.material3.SnackbarHostState, modifier: Modifier = Modifier) {
    androidx.compose.material3.SnackbarHost(state, modifier) { data ->
        val p = uiPaletteOf()
        androidx.compose.foundation.layout.Box(
            Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.gap)
                .glass()
                .padding(horizontal = UiTokens.margin, vertical = UiTokens.gap),
        ) {
            // An action (Undo) is a text button in the accent at the end; a message with a dismiss action gets a close button.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(data.visuals.message, Modifier.weight(1f, fill = false), style = UiTokens.subhead, color = p.label)
                data.visuals.actionLabel?.let { label ->
                    Spacer(Modifier.width(UiTokens.gap))
                    UiButton(label, prominent = true, small = true) { data.performAction() }
                }
                if (data.visuals.withDismissAction) {
                    Spacer(Modifier.width(Space.xs))
                    UiIconButton(UiIcons.Close, "Close", { data.dismiss() })
                }
            }
        }
    }
}

/** The tone of a [UiPill], by the color rule: [Act] is orange (act now, you), [Good] green (done, on), [Bad] red (stop, error), [Neutral] grey. */
enum class PillTone { Neutral, Act, Good, Bad }

/**
 * The status pill: a small capsule with a short state or fact ("Update available", "main", "3 changed"), sentence case. It does not
 * react to a touch. Color is never the only sign: the text says it. A pill that opens a choice is a [UiPickPill].
 */
@Composable
fun UiPill(text: String, tone: PillTone = PillTone.Neutral, icon: ImageVector? = null) {
    val p = uiPaletteOf()
    val ink = when (tone) {
        PillTone.Neutral -> p.secondary
        PillTone.Act -> p.accentText
        PillTone.Good -> p.green
        PillTone.Bad -> MaterialTheme.colorScheme.error
    }
    Row(
        Modifier.clip(Corners.pill).background(if (tone == PillTone.Neutral) p.label.copy(alpha = 0.10f) else ink.copy(alpha = 0.16f))
            .padding(horizontal = Space.sm, vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        icon?.let { Icon(it, null, Modifier.size(UiTokens.pillIcon), tint = ink) }
        UiSwapText(text, UiTokens.caption1, if (tone == PillTone.Neutral) p.label else ink, Modifier.widthIn(max = 160.dp))
    }
}

/**
 * The pick pill: a grey capsule that taps to act or to open a short choice (the folder, agent and model of New Chat, the branch of a
 * folder row, an attachment, a suggestion). A [leading] mark (an icon or a brand), the [text] (a name, kept as it is) and at the end
 * a [trailing] icon (an arrow for a choice; null for none). It is [height] high; the touch area is 48 dp.
 * [label] is the accessibility label.
 */
@Composable
fun UiPickPill(
    text: androidx.compose.ui.text.AnnotatedString, label: String, modifier: Modifier = Modifier, trailing: ImageVector? = Icons.Rounded.ExpandMore,
    maxWidth: Dp = 160.dp, leading: (@Composable () -> Unit)? = null, after: (@Composable () -> Unit)? = null, height: Dp = UiTokens.smallButton, onClick: () -> Unit,
) {
    val p = uiPaletteOf()
    Box(
        modifier.pressScale(UiMotion.PRESS_PILL).minimumInteractiveComponentSize().clip(Corners.pill)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.heightIn(min = height).clip(Corners.pill).background(p.label.copy(alpha = UiTokens.SELECTED)).padding(horizontal = Space.md),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            leading?.invoke()
            // No max width: the pill sits in a bounded slot, and the name gives way first so [after] stays in view.
            // A weight needs a bounded row: a pill in a scrolling row keeps a max width.
            Text(text, if (maxWidth == Dp.Infinity) Modifier.weight(1f, fill = false) else Modifier.widthIn(max = maxWidth), style = UiTokens.subhead, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            after?.invoke()
            trailing?.let { Icon(it, null, Modifier.size(UiTokens.pillIcon), tint = p.secondary) }
        }
    }
}

@Composable
fun UiPickPill(
    text: String, label: String = text, modifier: Modifier = Modifier, trailing: ImageVector? = Icons.Rounded.ExpandMore,
    maxWidth: Dp = 160.dp, leading: (@Composable () -> Unit)? = null, height: Dp = UiTokens.smallButton, onClick: () -> Unit,
) = UiPickPill(androidx.compose.ui.text.AnnotatedString(text), label, modifier, trailing, maxWidth, leading, height = height, onClick = onClick)

/** The steps of [effortTag], low to high. */
private val EFFORT_STEPS = listOf("min", "low", "med", "high", "xhigh", "ultra")

/**
 * The short tag of an effort level for a pill: "min", "low", "med", "high", "xhigh" or "ultra". Null for no level or "default"
 * (the agent's own default). A level the list does not know keeps its own name.
 */
internal fun effortTag(level: String?): String? {
    val l = level?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "default" } ?: return null
    return when (l) {
        "minimal", "min", "none", "off" -> "min"
        "low" -> "low"
        "medium", "med" -> "med"
        "high" -> "high"
        "xhigh", "x-high", "extra-high", "extra high", "very high" -> "xhigh"
        "max", "ultra", "ultrathink", "maximum" -> "ultra"
        else -> l
    }
}

/**
 * Where [level] stands among the [levels] of its model: how many parts of the ring are full, and how many it has. An agent has two levels or
 * seven: each is one part. "off" is no level. A level that the list does not name counts by its place in [EFFORT_STEPS]; with no list the ring has those steps.
 * Null: the level has no place.
 */
internal fun effortParts(level: String?, levels: List<String>): Pair<Int, Int>? {
    val tag = effortTag(level) ?: return null
    fun off(l: String) = l.trim().lowercase() in setOf("off", "none", "default")
    val all = levels.filterNot(::off).ifEmpty { listOf("low", "medium", "high", "xhigh", "max") }
    if (off(level!!)) return 0 to all.size
    val at = all.indexOfFirst { it.equals(level.trim(), ignoreCase = true) }.takeIf { it >= 0 } ?: all.indexOfFirst { effortTag(it) == tag }
    if (at >= 0) return at + 1 to all.size
    val rank = EFFORT_STEPS.indexOf(tag).takeIf { it >= 0 } ?: return null
    return all.count { l -> EFFORT_STEPS.indexOf(effortTag(l)).let { it in 0..rank } }.coerceAtLeast(1) to all.size
}

/** The colors of the effort levels, from cool to hot. */
private val EFFORT_HUES = listOf(Hue.Blue, Hue.Teal, Hue.Green, Hue.Amber, Hue.Red, Hue.Pink, Hue.Violet)

/** The color of the level [i] of [parts] (from 0), spread over the [EFFORT_HUES]: an agent has two levels or seven. */
@Composable
internal fun effortColor(i: Int, parts: Int): Color {
    val at = if (parts < 2) 0f else i.coerceIn(0, parts - 1) * (EFFORT_HUES.size - 1f) / (parts - 1)
    val low = at.toInt()
    return androidx.compose.ui.graphics.lerp(EFFORT_HUES[low].ink(), EFFORT_HUES[minOf(low + 1, EFFORT_HUES.lastIndex)].ink(), at - low)
}

/** The colors of a ring with [full] of [parts] on, one for each part, in the look of Settings, Look, Effort Colors ([EffortColors]). The highest level is a rainbow. */
@Composable
internal fun effortColors(full: Int, parts: Int): List<Color> {
    val p = uiPaletteOf()
    val each = List(parts) { effortColor(it, parts) }
    return when {
        AppTheme.effortColors == EffortColors.Parts || full == parts && parts > 1 -> each
        AppTheme.effortColors == EffortColors.Level -> List(parts) { effortColor(full - 1, parts) }
        else -> List(parts) { p.accent.copy(alpha = 0.45f + 0.55f * full / parts) }
    }
}

/** The effort as a ring with a part for each level of the model, full from the top on. */
@Composable
internal fun EffortRing(full: Int, parts: Int, label: String) {
    val p = uiPaletteOf()
    val on = effortColors(full, parts)
    val off = p.label.copy(alpha = UiTokens.SELECTED * 2)
    androidx.compose.foundation.Canvas(Modifier.size(UiTokens.pillIcon).semantics { contentDescription = "Effort $label" }) {
        // The line of our icons: 2 of 24.
        val w = size.width / 12f * 1.15f
        val r = (size.width - w) / 2
        // The round ends stand out of each arc by half a line.
        val cap = Math.toDegrees((w / r).toDouble()).toFloat()
        val gap = if (parts == 1) 0f else cap + 360f * 0.035f
        val sweep = 360f / parts - gap
        for (i in 0 until parts) drawArc(
            if (i < full) on[i] else off, -90f + gap / 2 + i * 360f / parts, sweep.coerceAtLeast(1f), false,
            androidx.compose.ui.geometry.Offset(w / 2, w / 2), androidx.compose.ui.geometry.Size(r * 2, r * 2),
            style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round),
        )
    }
}

/** Full readable label for an effort level in a pill (matches the pill's regular font). */
internal fun effortText(level: String?): String? {
    val l = level?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "default" } ?: return null
    return when (l) {
        "none", "off" -> "Off"
        "minimal", "min" -> "Minimal"
        "low" -> "Low"
        "medium", "med" -> "Medium"
        "high" -> "High"
        "xhigh", "x-high", "extra-high", "extra high", "very high" -> "Extra High"
        "max", "maximum" -> "Max"
        "ultra", "ultrathink" -> "Ultra"
        else -> l.replaceFirstChar { it.uppercase() }
    }
}

/** The effort mark of a pill in the style of Settings, Look: the full label, or the ring of the [levels] of the model. */
@Composable
internal fun EffortMark(level: String?, levels: List<String>) {
    val tag = effortTag(level) ?: return
    val ring = effortParts(level, levels).takeIf { AppTheme.effortStyle == EffortStyle.Ring }
    if (ring != null) EffortRing(ring.first, ring.second, effortText(level) ?: tag)
    else Text(effortText(level) ?: tag, style = UiTokens.subhead, color = uiPaletteOf().secondary, maxLines = 1)
}

/**
 * The model pill of New Chat and of the message box: `[agent mark] Short name` and the effort mark ([EffortMark]).
 * [harness] gives the single agent mark; a brand with no mark shows nothing. [name] is the short model or agent name.
 * [suffix] follows the name (the permission mode of a chat).
 */
@Composable
fun ModelAgentPill(
    harness: String?, name: String, effort: String?, label: String, modifier: Modifier = Modifier,
    suffix: androidx.compose.ui.text.AnnotatedString? = null, maxWidth: Dp = 160.dp, levels: List<String> = emptyList(), onClick: () -> Unit,
) {
    val p = uiPaletteOf()
    val harnessMark = harness?.let(::brandOfHarness)?.takeIf { hasBrandIcon(it) }
    val text = androidx.compose.ui.text.buildAnnotatedString { append(name); suffix?.let { append(" · "); append(it) } }
    UiPickPill(
        text, label, modifier, trailing = null, maxWidth = maxWidth,
        leading = harnessMark?.let { b -> { BrandIcon(b, p.label, UiTokens.pillIcon) } },
        after = effortTag(effort)?.takeIf { AppTheme.effortStyle != EffortStyle.Hidden }?.let { { EffortMark(effort, levels) } }, height = UiTokens.composerButton,
        onClick = onClick,
    )
}

/** One item in [AgentStrip]: its harness id, display name, and brand mark id (defaults to [brandOfHarness]). */
internal data class AgentChipItem(val id: String, val name: String, val brand: String? = brandOfHarness(id))

/**
 * Compact horizontal row of selectable agent chips for the unified agent/model/effort dialog.
 * Shows only the agent's own brand icon and name.
 */
@Composable
internal fun AgentStrip(
    items: List<AgentChipItem>,
    selectedId: String,
    modifier: Modifier = Modifier,
    onPick: (String) -> Unit,
) {
    val p = uiPaletteOf()
    val shape = Corners.row
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { item ->
            val selected = item.id == selectedId
            val bg by androidx.compose.animation.animateColorAsState(
                if (selected) p.accent.copy(alpha = 0.14f) else p.accent.copy(alpha = 0f),
                UiMotion.fade(), label = "agentChipBg",
            )
            val border by androidx.compose.animation.animateColorAsState(
                if (selected) p.accent.copy(alpha = 0.35f) else p.edge,
                UiMotion.fade(), label = "agentChipBorder",
            )
            val ink by androidx.compose.animation.animateColorAsState(
                if (selected) p.accentText else p.label,
                UiMotion.fade(), label = "agentChipInk",
            )
            Row(
                Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = 40.dp)
                    .glass(shape, tint = bg, line = border)
                    .selectable(selected, role = Role.RadioButton) { if (!selected) onPick(item.id) }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item.brand?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, ink, 16.dp) }
                Text(
                    item.name,
                    style = UiTokens.subhead.copy(fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal),
                    color = ink,
                    maxLines = 1,
                )
            }
        }
    }
}

/** A grey bar where a text will come: a row that is still loading shows its shape first. */
@Composable
fun UiSkeleton(modifier: Modifier = Modifier) {
    Box(modifier.height(Space.md).clip(Corners.small).background(uiPaletteOf().label.copy(alpha = 0.08f)))
}

/** A small button under a [UiInfoRow]. */
class RowAction(val label: String, val icon: ImageVector? = null, val destructive: Boolean = false, val enabled: Boolean = true, val onClick: () -> Unit)

/**
 * The shared row of Storage, Servers and the first-start guide: a [title], a [detail] line, a status pill at the end ([status] with its [tone]), the
 * [facts] as one line of grey text ("v2.1 · 783 MB": a list people scan has compact rows), a red [error] line, and a line of small
 * buttons ([actions]). [menu] holds the rare actions behind a More button at the end (also on a hold of the row). [loading] shows a grey bar and a spinner where the facts will come, so the row fills in. An [error] turns the title and the icon red (the row of a crash). [copy] true gives the
 * title title-style capitals; false keeps a name as it is.
 */
@Composable
fun UiInfoRow(
    title: String, detail: String? = null, icon: ImageVector? = null, leading: (@Composable () -> Unit)? = null,
    status: String? = null, tone: PillTone = PillTone.Neutral, statusIcon: ImageVector? = null,
    facts: List<String> = emptyList(), loading: Boolean = false, error: String? = null, actions: List<RowAction> = emptyList(),
    copy: Boolean = false, chevron: Boolean = false, onLongClick: (() -> Unit)? = null, onClick: (() -> Unit)? = null,
    menu: List<RowAction> = emptyList(),
) {
    val p = uiPaletteOf()
    val red = MaterialTheme.colorScheme.error
    // [menu]: the rare actions (Remove, Delete) in a menu behind a More button at the end; a hold on the row opens it too.
    var menuOpen by remember { androidx.compose.runtime.mutableStateOf(false) }
    val hold = onLongClick ?: if (menu.isNotEmpty()) ({ menuOpen = true }) else null
    val inset = if (leading != null || icon != null) UiTokens.rowIcon + UiTokens.gap else 0.dp
    Column(
        Modifier.fillMaxWidth().heightIn(min = UiTokens.rowHeight)
            .let { if (onClick != null || hold != null) it.combinedClickable(role = Role.Button, onLongClick = hold, onClick = onClick ?: {}) else it }
            .padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            leading?.let { it(); Spacer(Modifier.width(UiTokens.gap)) }
            icon?.let { Icon(it, null, Modifier.size(UiTokens.rowIcon), tint = if (error != null) red else p.secondary); Spacer(Modifier.width(UiTokens.gap)) }
            Column(Modifier.weight(1f)) {
                Text(if (copy) uiTitle(title) else title, style = UiTokens.body, color = if (error != null) red else p.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (detail != null) Text(detail, style = UiTokens.footnote, color = p.secondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = UiTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                else if (loading) UiSkeleton(Modifier.padding(top = Space.xs).fillMaxWidth(0.5f))
            }
            status?.let { Spacer(Modifier.width(Space.sm)); UiPill(it, tone, statusIcon) }
            if (loading) { Spacer(Modifier.width(Space.sm)); UiSpinner() }
            if (menu.isNotEmpty()) Box {
                RowMoreButton("More") { menuOpen = true }
                UiDropdownMenu(menuOpen, { menuOpen = false }) {
                    menu.forEach { a -> UiMenuItem(a.label, a.icon ?: Icons.Rounded.MoreHoriz, destructive = a.destructive) { menuOpen = false; a.onClick() } }
                }
            } else if (chevron) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(UiTokens.rowChevron), tint = p.secondary)
        }
        error?.let { Text(it, Modifier.padding(start = inset, top = Space.xs), style = UiTokens.footnote, color = red, maxLines = 4, overflow = TextOverflow.Ellipsis) }
        if (actions.isNotEmpty()) {
            // The buttons wrap to a second line: a sideways scroll hid the last one ("Rem" of Remove) with no sign that it scrolls.
            androidx.compose.foundation.layout.FlowRow(Modifier.padding(start = inset, top = Space.sm), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                actions.forEach { a -> UiButton(a.label, icon = a.icon, destructive = a.destructive, enabled = a.enabled, small = true, onClick = a.onClick) }
            }
        }
    }
}

/** [count] grey placeholder rows in a group: a page that is loading shows its shape, then the rows fill in. */
@Composable
fun UiSkeletonRows(count: Int = 4, header: String? = null) {
    UiGroup(header = header) {
        repeat(count) { i ->
            row {
                Row(Modifier.fillMaxWidth().heightIn(min = UiTokens.rowHeight).padding(horizontal = UiTokens.margin), verticalAlignment = Alignment.CenterVertically) {
                    UiSkeleton(Modifier.size(UiTokens.rowIcon))
                    Spacer(Modifier.width(UiTokens.gap))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        UiSkeleton(Modifier.fillMaxWidth(if (i % 2 == 0) 0.55f else 0.4f))
                        UiSkeleton(Modifier.fillMaxWidth(if (i % 2 == 0) 0.3f else 0.45f))
                    }
                }
            }
        }
    }
}

/** What the pages of an activity tell its bottom bar. */
internal class OverlayHost {
    /** How many dialogs and full screens cover the page now ([CoversBottomBar]). */
    var covers by androidx.compose.runtime.mutableIntStateOf(0)
}

internal val LocalOverlay = androidx.compose.runtime.staticCompositionLocalOf<OverlayHost?> { null }

/** While it is composed, the bottom bar hides: a dialog or a full screen inside a page is under the bar in the draw order. */
@Composable
internal fun CoversBottomBar() {
    val host = LocalOverlay.current ?: return
    androidx.compose.runtime.DisposableEffect(host) { host.covers++; onDispose { host.covers-- } }
}

/** The More button at the end of a list row: a plain icon in the secondary colour (a glass circle on every row is too heavy), 48 dp to touch. */
@Composable
fun RowMoreButton(label: String, onClick: () -> Unit) {
    androidx.compose.material3.IconButton(onClick) { Icon(Icons.Rounded.MoreHoriz, label, tint = uiPaletteOf().secondary) }
}

/**
 * The icon of a project (`Project.icon`, found by mttyd `settings/projecticon.rs`): the picture, cropped to a rounded square. With no
 * icon, or while it loads, [fallback] shows (nothing by default), so a row keeps its look.
 */
@Composable
fun ProjectIcon(path: String?, size: Dp, fallback: (@Composable () -> Unit)? = null) {
    val mttyd = (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).mttyd
    if (path == null) { fallback?.invoke(); return }
    val pic = mttyd.images[path]
    // The key holds "no picture": a picture that the cache dropped is asked again. The decode runs off the main thread (Mttyd.icon).
    androidx.compose.runtime.LaunchedEffect(path, pic == null) { mttyd.icon(path) }
    when (pic) {
        is Pic.Ready -> androidx.compose.foundation.Image(
            pic.bitmap, null, Modifier.size(size).clip(RoundedCornerShape(size * PROJECT_ICON_ROUND)),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        )
        else -> fallback?.invoke()
    }
}

/**
 * The icon of the project that holds [path]: the project folder, its main repo, one repo of a group, or a folder below one
 * (the longest match wins). Null for no match, for "/" and for the home folder.
 */
internal fun projectIconAt(projects: List<Project>, path: String?): String? {
    val at = path?.trimEnd('/')?.takeIf { it.isNotEmpty() && it != "/root" } ?: return null
    var best: String? = null
    var bestLen = -1
    fun test(root: String?, icon: String?) {
        val r = root?.trimEnd('/') ?: return
        if (icon != null && r.length > bestLen && (at == r || at.startsWith("$r/"))) { best = icon; bestLen = r.length }
    }
    projects.forEach { pr ->
        test(pr.path, pr.icon); test(pr.dir, pr.icon)
        // A repo of a group has its own icon, or the one of the group.
        pr.repos.forEach { test(it.path, it.icon ?: pr.icon) }
    }
    return best
}

/** The project icon for [path] (see [projectIconAt]) at [size]. It shows nothing when the project has no icon, so a row keeps its look. */
@Composable
fun ProjectIconAt(path: String?, size: Dp) {
    val projects by (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).mttyd.projects.collectAsState()
    val icon = remember(projects, path) { projectIconAt(projects, path) }
    ProjectIcon(icon, size)
}

/** The icon of the project with the name [name] (a project or one repo of a group), or null. */
internal fun projectIconOf(projects: List<Project>, name: String?): String? =
    name?.let { n -> projects.firstOrNull { it.name == n }?.icon ?: projects.firstOrNull { p -> p.repos.any { it.name == n } }?.icon }

/** Ours: the corner of a project icon, as a part of its size. */
private const val PROJECT_ICON_ROUND = 0.25f

/** Green: the agent or module is installed (the color rule: green is done and on). */
@Composable
internal fun InstalledMark() {
    androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.CheckCircle, "Installed", Modifier.size(22.dp), tint = uiPaletteOf().green)
}

/** The last non-null [value] (empty before the first): a note that fades out keeps its text while it leaves. */
@Composable
internal fun rememberKept(value: String?): String {
    val kept = remember { arrayOf("") }
    if (value != null) kept[0] = value
    return kept[0]
}
