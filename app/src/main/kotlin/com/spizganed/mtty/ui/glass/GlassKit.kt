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

import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.launch
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.material.icons.rounded.Close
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

/*
 * The Glass page kit: the parts every Glass page is made of (Apple, HIG Lists and tables, Toolbars, Alerts, Toggles, Progress
 * indicators). A page is a large title over grouped lists on the solid content layer. The title shrinks into the bar when the
 * content scrolls, and the content fades under the bar (the scroll edge effect). Values that Apple does not give are ours and are
 * listed in docs/DESIGN.md, section "Glass".
 */

/** Words that Apple's title-style capitals keep small: articles, coordinating conjunctions, prepositions of 3 letters or fewer. */
private val SMALL_WORDS = setOf("a", "an", "the", "and", "but", "or", "nor", "for", "so", "yet", "as", "at", "by", "in", "of", "on", "to", "up", "via", "per", "vs")

/** Names that keep their own spelling. */
private val OWN_SPELLING = setOf("mtty", "fastroot", "mttyd", "gh", "glab", "tmux", "ssh", "npm", "fish", "bash", "zsh")

/**
 * Apple's title-style capitals for UI copy: every word starts with a capital, except small words that are not first or last.
 * A word with a digit, a dot, a slash or a capital after its first letter keeps its spelling (versions, paths, OpenCode).
 */
fun glassTitle(text: String): String {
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

/** Ours: the height of the bar that holds the small title and the page buttons. Apple gives no number. */
private val GlassBarHeight: Dp = 52.dp

/**
 * A Glass page frame: a bar with the button at its start, the title in the middle and the page [actions] at its end, then
 * [content]. The title stays in the bar and is centred on the screen (the user asked: no large title that scrolls away), with
 * the [subtitle] under it. Content scrolls under the bar with a fade (the scroll edge effect).
 * The bar starts with one button: [menu] given (a top page of the home) opens the menu drawer; else a back arrow runs [onBack],
 * or the system Back when [onBack] is null. The system Back gesture goes back too.
 * [copy] false keeps the title as it is (a file or folder name); true gives it title-style capitals.
 */
@Composable
fun GlassFrame(
    title: String, subtitle: String? = null, copy: Boolean = true, actions: (@Composable RowScope.() -> Unit)? = null,
    menu: (() -> Unit)? = null, onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = glassPaletteOf()
    val shown = if (copy) glassTitle(title) else title
    var scrolled by remember { mutableFloatStateOf(0f) } // how far the content scrolled, for the edge fade
    val connection = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                scrolled = (scrolled - consumed.y).coerceAtLeast(0f)
                return Offset.Zero
            }
        }
    }
    val edge by animateFloatAsState(if (scrolled > 1f) 1f else 0f, GlassMotion.fade(), label = "edge")
    // The widths of the two ends of the bar: the title keeps the same room on both sides, so it stays centred on the screen.
    var start by remember { mutableFloatStateOf(0f) }
    var end by remember { mutableFloatStateOf(0f) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    Column(Modifier.fillMaxSize().background(p.content).statusBarsPadding()) {
        // The menu button sits [MENU_TOP] under the status bar, at the same height in every bar.
        Box(Modifier.fillMaxWidth().heightIn(min = GlassBarHeight).padding(start = GlassTokens.margin, end = GlassTokens.margin, top = MENU_TOP - (GlassBarHeight - GlassTokens.hit) / 2), contentAlignment = Alignment.Center) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.onSizeChanged { start = it.width.toFloat() }) {
                    if (menu != null) {
                        // A top page of the home: no session is in view, so every session with a new reply counts.
                        val sessions by (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).mttyd.sessions.collectAsState()
                        GlassMenuIconButton("Open menu", unreadCount(sessions, null), menu)
                    }
                }
                Spacer(Modifier.weight(1f))
                // Buttons that come and go with the content (a Storage part) fade, and keep their last look while they leave.
                var lastActions by remember { androidx.compose.runtime.mutableStateOf(actions) }
                if (actions != null) lastActions = actions
                androidx.compose.animation.AnimatedVisibility(
                    actions != null, Modifier.onSizeChanged { end = it.width.toFloat() },
                    enter = androidx.compose.animation.fadeIn(GlassMotion.fade()) + androidx.compose.animation.expandHorizontally(GlassMotion.settle()),
                    exit = androidx.compose.animation.fadeOut(GlassMotion.fade()) + androidx.compose.animation.shrinkHorizontally(GlassMotion.collapse()),
                ) { Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { lastActions?.invoke(this) } }
            }
            val side = with(density) { maxOf(start, if (actions != null) end else 0f).toDp() } + 8.dp
            Column(Modifier.padding(horizontal = side).semantics(mergeDescendants = true) { heading() }, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(shown, style = GlassTokens.headline, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                subtitle?.let { Text(it, style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().nestedScroll(connection)) {
            Column(Modifier.fillMaxSize(), content = content)
            // The scroll edge effect: content fades under the bar once it scrolls (Apple: one effect for each view).
            Box(Modifier.fillMaxWidth().height(GlassTokens.margin).alpha(edge).background(Brush.verticalGradient(listOf(p.content, p.content.copy(alpha = 0f)))))
        }
    }
}

/**
 * A Glass page: [GlassFrame] with [content] in one vertical scroll (or none, when [scroll] is false and the content scrolls by
 * itself). [foot] keeps room at the end, for example for the floating tab bar.
 */
@Composable
fun GlassPage(
    title: String, subtitle: String? = null, copy: Boolean = true, foot: Dp = GlassTokens.margin * 2,
    actions: (@Composable RowScope.() -> Unit)? = null, scroll: Boolean = true, menu: (() -> Unit)? = null, onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    GlassFrame(title, subtitle, copy, actions, menu, onBack) {
        Column(
            Modifier.fillMaxSize().let { if (scroll) it.verticalScroll(rememberScrollState()) else it }
                .padding(start = GlassTokens.margin, end = GlassTokens.margin, bottom = foot),
            content = content,
        )
    }
}

/** The rows of one group. Each [row] call adds one row; the group draws the separators between them. */
class GlassGroupScope {
    internal val rows = mutableListOf<@Composable () -> Unit>()
    fun row(content: @Composable () -> Unit) { rows += content }
}

/**
 * A grouped list: an optional [header] (title-style capitals) over it, the rows on one rounded block, an optional [footer].
 * [separate] gives each row its own rounded card, [GlassTokens.cardGap] apart, with no separators (lists of chats and sessions).
 */
@Composable
fun GlassGroup(header: String? = null, footer: String? = null, separate: Boolean = false, flat: Boolean = false, rows: GlassGroupScope.() -> Unit) {
    val p = glassPaletteOf()
    val stroke = if (p.content.red < 0.5f) GlassTokens.sheetBorder else p.separator
    val groupShape = RoundedCornerShape(GlassTokens.groupRadius)
    val list = GlassGroupScope().apply(rows).rows
    // One Column: a group inside a Crossfade, a GlassReveal or a Box (they stack their children) keeps its header, rows and
    // footer in order. Without it the footer drew over the first row.
    Column(Modifier.fillMaxWidth()) {
    header?.let { Text(glassTitle(it), Modifier.padding(start = GlassTokens.margin, top = 4.dp, bottom = 6.dp), style = GlassTokens.footnote, color = p.secondary) }
    // A row that grows, shrinks or comes and goes moves the block smoothly, not in one step.
    // [flat]: a list that people scan (files, changes, processes) has flat rows on the ground, as Chats and History. Settings
    // and forms keep the filled group. A touch shows a rounded wash.
    if (list.isNotEmpty() && flat) Column(Modifier.fillMaxWidth().animateContentSize(GlassMotion.settle())) {
        list.forEach { r -> Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(GlassTokens.fieldRadius))) { r() } }
    }
    else if (list.isNotEmpty() && separate) Column(Modifier.fillMaxWidth().animateContentSize(GlassMotion.settle()), verticalArrangement = Arrangement.spacedBy(GlassTokens.cardGap)) {
        list.forEach { r -> Box(Modifier.pressScale(GlassMotion.PRESS_CARD).fillMaxWidth().clip(groupShape).background(p.group).border(1.dp, stroke, groupShape)) { r() } }
    }
    else if (list.isNotEmpty()) Column(Modifier.fillMaxWidth().clip(groupShape).background(p.group).border(1.dp, stroke, groupShape).animateContentSize(GlassMotion.settle())) {
        list.forEachIndexed { i, r ->
            r()
            if (i != list.lastIndex) Box(Modifier.padding(start = GlassTokens.margin).fillMaxWidth().height(0.5.dp).background(p.separator))
        }
    }
    footer?.let { Text(it, Modifier.padding(start = GlassTokens.margin, end = GlassTokens.margin, top = 8.dp), style = GlassTokens.footnote, color = p.secondary) }
    Spacer(Modifier.height(12.dp))
    }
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
fun GlassRow(
    title: String, detail: String? = null, icon: ImageVector? = null, value: String? = null, chevron: Boolean = false,
    destructive: Boolean = false, enabled: Boolean = true, copy: Boolean = true, onLongClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null, trailing: (@Composable RowScope.() -> Unit)? = null, detailColor: Color? = null,
    compact: Boolean = false, mono: Boolean = false, detailLines: Int = 3, detailIconPath: String? = null, onClick: (() -> Unit)? = null,
) {
    val p = glassPaletteOf()
    val ink = when { !enabled -> p.secondary; destructive -> MaterialTheme.colorScheme.error; else -> p.label }
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (compact) GlassTokens.compactRow else GlassTokens.rowHeight)
            .let { if (onClick != null || onLongClick != null) it.combinedClickable(enabled = enabled, role = Role.Button, onLongClick = onLongClick, onClick = onClick ?: {}) else it }
            .padding(horizontal = if (compact) GlassTokens.gap else GlassTokens.margin, vertical = if (compact) Space.xs else GlassTokens.rowPad),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.let { it(); Spacer(Modifier.width(GlassTokens.gap)) }
        icon?.let {
            Icon(it, null, Modifier.size(if (compact) GlassTokens.compactMark else 22.dp), tint = if (destructive) ink else p.secondary)
            Spacer(Modifier.width(GlassTokens.gap))
        }
        Column(Modifier.weight(1f)) {
            Text(if (copy) glassTitle(title) else title, style = if (mono) GlassTokens.footnote.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) else if (compact) GlassTokens.subhead else GlassTokens.body, color = ink, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
            detail?.takeIf { it.isNotBlank() }?.let { d ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                    if (detailIconPath != null) ProjectIconAt(detailIconPath, GlassTokens.detailIcon)
                    Text(d, Modifier.weight(1f, fill = false), style = if (compact) GlassTokens.caption1 else GlassTokens.footnote, color = detailColor ?: p.secondary, maxLines = if (compact) 1 else detailLines, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        value?.let { Spacer(Modifier.width(8.dp)); Text(it, Modifier.widthIn(max = 180.dp), style = GlassTokens.body, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        trailing?.let { Spacer(Modifier.width(8.dp)); it() }
        if (chevron) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(GlassTokens.rowChevron), tint = p.secondary)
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
fun GlassMenuItem(
    label: String, icon: ImageVector, destructive: Boolean = false, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit,
) {
    // Body text, a 20 dp icon and the hit height: the Material item (17 sp semibold, 48 dp, wide padding) was too big for a menu.
    val p = glassPaletteOf()
    val red = MaterialTheme.colorScheme.error
    Row(
        Modifier.fillMaxWidth().widthIn(min = MENU_MIN_WIDTH, max = MENU_MAX_WIDTH).heightIn(min = GlassTokens.hit).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = GlassTokens.margin),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GlassTokens.gap),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = if (destructive) red else p.secondary)
        Text(label, Modifier.weight(1f), style = GlassTokens.subhead, color = if (destructive) red else p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing?.let { Box(Modifier.heightIn(min = 20.dp), contentAlignment = Alignment.Center) { it() } }
    }
}

/**
 * A row that opens in place (Apple: an inline picker in a list). Closed, it shows the [title] and the current [value]; a tap opens
 * its [content] under it, and the chevron turns down. The caller keeps one row open at a time, so a sheet stays short.
 */
@Composable
fun GlassExpandRow(title: String, value: String?, open: Boolean, onToggle: () -> Unit, icon: ImageVector? = null, content: @Composable () -> Unit) {
    val p = glassPaletteOf()
    val turn by animateFloatAsState(if (open) 90f else 0f, GlassMotion.settle(), label = "chevron")
    Column(Modifier.semantics { stateDescription = if (open) "Open" else "Closed" }) {
        GlassRow(
            title, value = value, icon = icon, copy = false, onClick = onToggle,
            trailing = { Icon(Icons.Rounded.ChevronRight, null, Modifier.size(GlassTokens.rowChevron).graphicsLayer { rotationZ = turn }, tint = p.secondary) },
        )
        androidx.compose.animation.AnimatedVisibility(
            open,
            enter = androidx.compose.animation.expandVertically(GlassMotion.settle()) + androidx.compose.animation.fadeIn(GlassMotion.fade()),
            exit = androidx.compose.animation.shrinkVertically(GlassMotion.collapse()) + androidx.compose.animation.fadeOut(GlassMotion.fade()),
        ) { Column { content() } }
    }
}

/**
 * A row for a choice of 2 to 4 values: an [icon] and a [title] (and an optional [detail]) above a segmented control.
 * One look for every choice in Settings; the value in use is the selected segment.
 */
@Composable
fun GlassChoiceRow(title: String, icon: ImageVector?, options: List<String>, selected: String?, detail: String? = null, onPick: (String) -> Unit) {
    val p = glassPaletteOf()
    Column(Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin, vertical = GlassTokens.rowPad)) {
        Row(Modifier.heightIn(min = GlassTokens.rowHeight - GlassTokens.rowPad * 2), verticalAlignment = Alignment.CenterVertically) {
            icon?.let { Icon(it, null, Modifier.size(GlassTokens.rowIcon), tint = p.secondary); Spacer(Modifier.width(GlassTokens.gap)) }
            Column(Modifier.weight(1f)) {
                Text(glassTitle(title), style = GlassTokens.body, color = p.label)
                detail?.takeIf { it.isNotBlank() }?.let { Text(it, style = GlassTokens.footnote, color = p.secondary) }
            }
        }
        Spacer(Modifier.height(6.dp))
        GlassSegmented(options, selected, onPick = onPick)
    }
}

/**
 * A row with a switch (Apple: a switch only in a list row). The whole row toggles, and a screen reader hears one switch with the
 * title. [busy] shows the activity indicator and blocks the switch; [enabled] false only blocks it. [icon] goes at the start.
 */
@Composable
fun GlassToggleRow(title: String, detail: String? = null, checked: Boolean, busy: Boolean = false, icon: ImageVector? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val p = glassPaletteOf()
    val view = androidx.compose.ui.platform.LocalView.current
    val src = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight)
            .toggleable(checked, src, null, enabled = !busy && enabled, role = Role.Switch) { Haptic.toggle(view, it); onChange(it) }
            .padding(horizontal = GlassTokens.margin, vertical = GlassTokens.rowPad),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { Icon(it, null, Modifier.size(GlassTokens.rowIcon), tint = p.secondary); Spacer(Modifier.width(GlassTokens.gap)) }
        Column(Modifier.weight(1f)) {
            Text(glassTitle(title), style = GlassTokens.body, color = if (enabled) p.label else p.secondary)
            detail?.takeIf { it.isNotBlank() }?.let { Text(it, style = GlassTokens.footnote, color = p.secondary) }
        }
        if (busy) { GlassSpinner(); Spacer(Modifier.width(8.dp)) }
        GlassSwitch(checked, enabled = !busy && enabled, interaction = src)
    }
}

/**
 * The switch of iOS: a pill track (system green when on) and a white knob. While a finger is on it, the knob widens and turns to
 * glass (Apple, Liquid Glass: the knob of a toggle turns into glass while the person touches it). [onChange] null: the row toggles.
 */
@Composable
fun GlassSwitch(checked: Boolean, enabled: Boolean = true, interaction: MutableInteractionSource? = null, onChange: ((Boolean) -> Unit)? = null) {
    val p = glassPaletteOf()
    val src = interaction ?: remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val at by animateFloatAsState(if (checked) 1f else 0f, GlassMotion.settle(), label = "switch")
    val wide by animateFloatAsState(if (pressed) 1f else 0f, GlassMotion.press(), label = "knob")
    val track = androidx.compose.ui.graphics.lerp(p.label.copy(alpha = 0.16f), p.green, at)
    Box(
        Modifier.size(GlassTokens.switchWidth, GlassTokens.switchHeight).alpha(if (enabled) 1f else 0.4f).clip(CircleShape).background(track)
            .let { m -> if (onChange != null) m.toggleable(checked, src, null, enabled, Role.Switch) { onChange(it) } else m },
    ) {
        val knob = GlassTokens.switchHeight - 4.dp
        val knobWidth = knob + 6.dp * wide
        val travel = GlassTokens.switchWidth - knobWidth - 4.dp
        Box(
            Modifier.offset { IntOffset((2.dp.toPx() + travel.toPx() * at).roundToInt(), 2.dp.roundToPx()) }
                .size(knobWidth, knob).clip(CircleShape)
                .background(if (pressed) Color.White.copy(alpha = 0.55f) else Color.White),
        )
    }
}

/** The activity indicator: the working mark ([WorkingMark]), one style for every busy place. */
@Composable
fun GlassSpinner(size: Dp = 20.dp) = WorkingMark(size)

/** A row that is one action, its label in the label color or red (Apple: a button in a list). */
@Composable
fun GlassActionRow(label: String, icon: ImageVector? = null, destructive: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val p = glassPaletteOf()
    val ink = when { !enabled -> p.secondary; destructive -> MaterialTheme.colorScheme.error; else -> p.label }
    Row(
        Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight).combinedClickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = GlassTokens.margin), verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { Icon(it, null, Modifier.size(GlassTokens.rowIcon), tint = ink); Spacer(Modifier.width(GlassTokens.gap)) }
        Text(glassTitle(label), style = GlassTokens.body.copy(fontWeight = FontWeight.SemiBold), color = ink)
    }
}

/**
 * A capsule button. [prominent]: the one main action of a page, in the accent. Else a grey capsule. [destructive]: red text (Delete,
 * Revert). [small]: a button under a row ([RowAction]): 32 dp high with footnote text; the touch area stays 48 dp. [copy] false keeps the label as it is (a name or a choice that the agent words). A press scales it.
 */
@Composable
fun GlassButton(label: String, modifier: Modifier = Modifier, icon: ImageVector? = null, prominent: Boolean = false, enabled: Boolean = true, destructive: Boolean = false, small: Boolean = false, copy: Boolean = true, onClick: () -> Unit) {
    val p = glassPaletteOf()
    val src = remember { MutableInteractionSource() }
    // A change of state (Start to Stop, enabled to disabled) fades: the fill and ink move, the label and icon cross fade.
    // Prominent: the accent at 32 % with a specular rim. Else a neutral elevated glass with a hairline. Both are crisp with the blur off.
    val ink by androidx.compose.animation.animateColorAsState(if (!enabled) p.secondary else if (prominent) p.accentText else if (destructive) MaterialTheme.colorScheme.error else p.label, GlassMotion.fade(), label = "buttonInk")
    Box(
        modifier.then(if (small) Modifier.minimumInteractiveComponentSize() else Modifier).pressScale(GlassMotion.PRESS_PILL)
            .heightIn(min = if (small) GlassTokens.smallButton else GlassTokens.hit)
            .glassButtonSurface(RoundedCornerShape(50), accent = prominent, enabled = enabled, tint = if (destructive && enabled && !prominent) MaterialTheme.colorScheme.error else null)
            .combinedClickable(src, null, enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = if (small) GlassTokens.gap else GlassTokens.margin),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.animation.Crossfade(label to icon, animationSpec = GlassMotion.fade(), label = "buttonLabel") { (text, mark) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                mark?.let { Icon(it, null, Modifier.size(if (small) 16.dp else 20.dp), tint = ink); Spacer(Modifier.width(if (small) Space.xs else 6.dp)) }
                Text(if (copy) glassTitle(text) else text, style = if (small) GlassTokens.footnote.copy(fontWeight = FontWeight.SemiBold) else GlassTokens.headline, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A thin bar for a part of a whole (a disk, a folder against the biggest). */
@Composable
fun GlassBar(fraction: Float, modifier: Modifier = Modifier, color: Color = glassPaletteOf().label, mark: Float? = null) {
    val p = glassPaletteOf()
    // [mark]: a thin upright line at that part of the bar (the usage page: where an even rate is now).
    Box(modifier.fillMaxWidth().height(if (mark != null) 14.dp else 6.dp), contentAlignment = Alignment.CenterStart) {
        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)).background(p.separator)) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().clip(RoundedCornerShape(50)).background(color))
        }
        mark?.let {
            Box(Modifier.fillMaxWidth(it.coerceIn(0.01f, 1f)).fillMaxHeight(), contentAlignment = Alignment.CenterEnd) {
                Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(50)).background(p.secondary))
            }
        }
    }
}

/** A short status line under a group: progress or an error. */
@Composable
fun GlassNote(text: String, error: Boolean = false) {
    Text(
        text, Modifier.padding(start = GlassTokens.margin, end = GlassTokens.margin, bottom = GlassTokens.gap),
        style = GlassTokens.footnote, color = if (error) MaterialTheme.colorScheme.error else glassPaletteOf().secondary,
    )
}

/**
 * An alert of Apple: a centered title and message on a rounded panel, then the buttons under a separator, side by side (two) or
 * stacked. The buttons come as the slots of a Material alert ([confirm], [dismiss]); the separators and the order are Apple's
 * (Cancel at the leading side).
 * [text] scrolls in a box of at most 360 dp. A scroll inside [text] needs its own height limit first
 * (`Modifier.heightIn(max = ...).verticalScroll(...)`): with no limit it gets an endless height, and Compose stops the app.
 */
@Composable
fun GlassAlert(onDismiss: () -> Unit, title: (@Composable () -> Unit)?, text: (@Composable () -> Unit)?, confirm: @Composable () -> Unit, dismiss: (@Composable () -> Unit)?) {
    val p = glassPaletteOf()
    val dark = p.content.red < 0.5f
    val fill = if (dark) GlassTokens.sheetSurface else p.group
    val stroke = if (dark) GlassTokens.sheetBorder else p.separator
    val shape = RoundedCornerShape(GlassTokens.groupRadius)
    FadeDialog(onDismiss) {
      // A dialog is its own window: it sets the content colour itself.
      androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides p.label) {
        Column(
            Modifier.widthIn(max = GlassTokens.alertWidth).clip(shape)
                .background(fill).border(1.dp, stroke, shape),
        ) {
            Column(Modifier.fillMaxWidth().padding(GlassTokens.margin), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                title?.let {
                    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalTextStyle provides GlassTokens.headline.copy(textAlign = TextAlign.Center, color = p.label)) { it() }
                }
                text?.let {
                    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalTextStyle provides GlassTokens.footnote.copy(textAlign = TextAlign.Center, color = p.label)) {
                        Box(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) { it() }
                    }
                }
            }
            // The buttons are glass capsules (never invisible at rest), side by side, under the text.
            Row(Modifier.fillMaxWidth().padding(start = GlassTokens.gap, end = GlassTokens.gap, bottom = GlassTokens.gap), horizontalArrangement = Arrangement.spacedBy(GlassTokens.gap), verticalAlignment = Alignment.CenterVertically) {
                dismiss?.let { Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { it() } }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { confirm() }
            }
        }
      }
    }
}

/** The clear button of a text or search field (Apple: an x in a filled circle at the trailing end). */
@Composable
fun GlassClear(onClear: () -> Unit) {
    val p = glassPaletteOf()
    Box(
        Modifier.pressScale().size(GlassTokens.hit).clip(CircleShape).combinedClickable(role = Role.Button, onClick = onClear).semantics { contentDescription = "Clear" },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(18.dp).clip(CircleShape).background(p.secondary), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Close, null, Modifier.size(12.dp), tint = p.content)
        }
    }
}

/** A stepper of Apple: minus and plus in one capsule, for a small range of values. */
@Composable
fun GlassStepper(canDown: Boolean, canUp: Boolean, onDown: () -> Unit, onUp: () -> Unit) {
    val p = glassPaletteOf()
    Row(Modifier.clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.10f)), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(GlassTokens.hit + 4.dp, GlassTokens.hit - 8.dp).combinedClickable(enabled = canDown, role = Role.Button, onClick = onDown).semantics { contentDescription = "Less" }, contentAlignment = Alignment.Center) {
            Text("−", style = GlassTokens.title2.copy(fontWeight = FontWeight.Normal), color = if (canDown) p.label else p.secondary)
        }
        Box(Modifier.width(0.5.dp).height(18.dp).background(p.separator))
        Box(Modifier.size(GlassTokens.hit + 4.dp, GlassTokens.hit - 8.dp).combinedClickable(enabled = canUp, role = Role.Button, onClick = onUp).semantics { contentDescription = "More" }, contentAlignment = Alignment.Center) {
            Text("+", style = GlassTokens.title2.copy(fontWeight = FontWeight.Normal), color = if (canUp) p.label else p.secondary)
        }
    }
}

/**
 * A dialog window that fades in, and fades out when it asks to close (Back, a tap outside, or [content] calling the
 * `close` it gets). [onDismiss] runs after the fade out. Role: dialog.
 * [page] true: the window is a page, not a dialog. It slides in from the end edge on the push spring and slides out the same way
 * (Reduce Motion: the fade). Use it for a page that opens over the screens.
 */
/** True while an enclosing [FadeDialog] is running its exit animation: children drop touch interception so taps hit the screen below immediately. */
internal val LocalOverlayClosing = androidx.compose.runtime.compositionLocalOf { false }

@Composable
internal fun FadeDialog(
    onDismiss: () -> Unit,
    properties: androidx.compose.ui.window.DialogProperties = androidx.compose.ui.window.DialogProperties(),
    // The exit motion of the content (a panel that slides out), at the same time as the fade. Every close runs it: a tap, Back.
    exit: (suspend () -> Unit)? = null,
    // In the window of the activity ([WindowOverlay]), not a dialog window: a window that opens during a swipe ends the swipe.
    inWindow: Boolean = false,
    page: Boolean = false,
    content: @Composable (close: () -> Unit) -> Unit,
) {
    val fade = remember { androidx.compose.animation.core.Animatable(0f) }
    val ms = if (Motion.reduced()) 0 else Motion.SMALL
    val slides = page && !Motion.reduced()
    // 1 = off the end edge, 0 = in place.
    val slide = remember { androidx.compose.animation.core.Animatable(if (slides) 1f else 0f) }
    var closing by remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(closing) {
        val out = if (closing && exit != null) launch { exit() } else null
        if (slides) slide.animateTo(if (closing) 1f else 0f, GlassMotion.reveal())
        else fade.animateTo(if (closing) 0f else 1f, androidx.compose.animation.core.tween(ms))
        out?.join()
        if (closing) onDismiss()
    }
    val close = { closing = true }
    if (inWindow) {
        WindowOverlay {
            androidx.activity.compose.BackHandler(!closing) { close() }
            // Content with its own exit motion (the drawer panel slides, its dim part follows the slide) does not fade as a whole.
            // Never swallow touches while closing: taps pass straight through to the screen underneath immediately.
            androidx.compose.runtime.CompositionLocalProvider(LocalOverlayClosing provides closing) {
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (exit != null) 1f else fade.value }) { content(close) }
            }
        }
        return
    }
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
        androidx.compose.runtime.CompositionLocalProvider(LocalOverlayClosing provides closing) {
            Box(Modifier.graphicsLayer { if (slides) translationX = slide.value * size.width else alpha = fade.value }) { content(close) }
        }
    }
}

/**
 * A part of a screen that shows and hides in place (a banner, a row of chips): it fades and grows open, then fades and shrinks
 * closed. Role: inline reveal. [content] keeps its last state while it closes.
 */
@Composable
fun GlassReveal(visible: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    androidx.compose.animation.AnimatedVisibility(
        visible, modifier,
        enter = androidx.compose.animation.fadeIn(GlassMotion.fade()) + androidx.compose.animation.expandVertically(GlassMotion.settle()),
        exit = androidx.compose.animation.fadeOut(GlassMotion.fade()) + androidx.compose.animation.shrinkVertically(GlassMotion.collapse()),
    ) { content() }
}

/**
 * The messages of a screen (a file that is missing, an error of the agent): a glass capsule over the content, not the
 * default Material bar. The text wraps. Role: toast. The host fades it in and out. An action label (Undo) shows as a button.
 */
@Composable
fun GlassSnackbarHost(state: androidx.compose.material3.SnackbarHostState, modifier: Modifier = Modifier) {
    androidx.compose.material3.SnackbarHost(state, modifier) { data ->
        val p = glassPaletteOf()
        androidx.compose.foundation.layout.Box(
            Modifier.padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap)
                .glass(RoundedCornerShape(GlassTokens.groupRadius))
                .padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap),
        ) {
            // An action (Undo) is a text button in the accent at the end; a message with a dismiss action gets a close button.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(data.visuals.message, Modifier.weight(1f, fill = false), style = GlassTokens.subhead, color = p.label)
                data.visuals.actionLabel?.let { label ->
                    Spacer(Modifier.width(GlassTokens.gap))
                    GlassButton(label, prominent = true, small = true) { data.performAction() }
                }
                if (data.visuals.withDismissAction) {
                    Spacer(Modifier.width(Space.xs))
                    GlassIconButton(Icons.Rounded.Close, "Close", { data.dismiss() })
                }
            }
        }
    }
}

/** The tone of a [GlassPill], by the color rule: [Act] is orange (act now, you), [Good] green (done, on), [Bad] red (stop, error), [Neutral] grey. */
enum class PillTone { Neutral, Act, Good, Bad }

/**
 * The status pill: a small capsule with a short state or fact ("Update available", "main", "3 changed"), sentence case. It does not
 * react to a touch. Color is never the only sign: the text says it. A pill that opens a choice is a [GlassPickPill].
 */
@Composable
fun GlassPill(text: String, tone: PillTone = PillTone.Neutral, icon: ImageVector? = null) {
    val p = glassPaletteOf()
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
        icon?.let { Icon(it, null, Modifier.size(GlassTokens.pillIcon), tint = ink) }
        Text(text, Modifier.widthIn(max = 160.dp), style = GlassTokens.caption1, color = if (tone == PillTone.Neutral) p.label else ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The pick pill: a grey capsule that taps to act or to open a short choice (the folder, agent and model of New Chat, the branch of a
 * folder row, an attachment, a suggestion). A [leading] mark (an icon or a brand), the [text] (a name, kept as it is) and at the end
 * a [trailing] icon (an arrow for a choice; null for none). It is [GlassTokens.smallButton] high; the touch area is 48 dp.
 * [label] is the accessibility label.
 */
@Composable
fun GlassPickPill(
    text: androidx.compose.ui.text.AnnotatedString, label: String, modifier: Modifier = Modifier, trailing: ImageVector? = Icons.Rounded.ExpandMore,
    maxWidth: Dp = 160.dp, leading: (@Composable () -> Unit)? = null, after: (@Composable () -> Unit)? = null, onClick: () -> Unit,
) {
    val p = glassPaletteOf()
    Box(
        modifier.pressScale(GlassMotion.PRESS_PILL).minimumInteractiveComponentSize().clip(Corners.pill)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.heightIn(min = GlassTokens.smallButton).clip(Corners.pill).background(p.label.copy(alpha = GlassTokens.SELECTED)).padding(horizontal = Space.md),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            leading?.invoke()
            // No max width: the pill sits in a bounded slot, and the name gives way first so [after] stays in view.
            // A weight needs a bounded row: a pill in a scrolling row keeps a max width.
            Text(text, if (maxWidth == Dp.Infinity) Modifier.weight(1f, fill = false) else Modifier.widthIn(max = maxWidth), style = GlassTokens.footnote, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            after?.invoke()
            trailing?.let { Icon(it, null, Modifier.size(GlassTokens.pillIcon), tint = p.secondary) }
        }
    }
}

@Composable
fun GlassPickPill(
    text: String, label: String = text, modifier: Modifier = Modifier, trailing: ImageVector? = Icons.Rounded.ExpandMore,
    maxWidth: Dp = 160.dp, leading: (@Composable () -> Unit)? = null, onClick: () -> Unit,
) = GlassPickPill(androidx.compose.ui.text.AnnotatedString(text), label, modifier, trailing, maxWidth, leading, onClick = onClick)

/** The steps of [effortTag], low to high. [EffortBars] fills one bar for each step, up to [EFFORT_BARS]. */
private val EFFORT_STEPS = listOf("min", "low", "med", "high", "xhigh", "ultra")
private const val EFFORT_BARS = 5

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
 * Micro signal bars for an effort [tag] ([effortTag]): one bar more for each step. "ultra" fills every bar in the accent.
 * The bars are drawn in the draw phase; a screen reader hears the tag.
 */
@Composable
internal fun EffortBars(tag: String) {
    val p = glassPaletteOf()
    val step = EFFORT_STEPS.indexOf(tag)
    val filled = (step + 1).coerceAtMost(EFFORT_BARS)
    val on = if (tag == "ultra") p.accent else p.label
    val off = p.label.copy(alpha = GlassTokens.SELECTED * 2)
    androidx.compose.foundation.Canvas(Modifier.size(GlassTokens.pillIcon).semantics { contentDescription = "Effort $tag" }) {
        val gap = size.width / (EFFORT_BARS * 3f)
        val w = (size.width - gap * (EFFORT_BARS - 1)) / EFFORT_BARS
        for (i in 0 until EFFORT_BARS) {
            val h = size.height * (i + 1) / EFFORT_BARS
            drawRoundRect(
                if (i < filled) on else off,
                androidx.compose.ui.geometry.Offset(i * (w + gap), size.height - h),
                androidx.compose.ui.geometry.Size(w, h),
                androidx.compose.ui.geometry.CornerRadius(w / 2, w / 2),
            )
        }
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

/** The effort mark of a pill in the style of Settings, Appearance: the full label, or the bars for a known step. */
@Composable
internal fun EffortMark(level: String?) {
    val tag = effortTag(level) ?: return
    val p = glassPaletteOf()
    if (AppTheme.effortStyle == EffortStyle.Bars && tag in EFFORT_STEPS) EffortBars(tag)
    else Text(effortText(level) ?: tag, style = GlassTokens.footnote, color = p.secondary, maxLines = 1)
}

/**
 * The model pill of New Chat and of the message box: `[agent mark] Short name` and the effort mark ([EffortMark]).
 * [harness] gives the single agent mark; a brand with no mark shows nothing. [name] is the short model or agent name.
 * [suffix] follows the name (the permission mode of a chat).
 */
@Composable
fun ModelAgentPill(
    harness: String?, name: String, effort: String?, label: String, modifier: Modifier = Modifier,
    suffix: androidx.compose.ui.text.AnnotatedString? = null, maxWidth: Dp = 160.dp, onClick: () -> Unit,
) {
    val p = glassPaletteOf()
    val harnessMark = harness?.let(::brandOfHarness)?.takeIf { hasBrandIcon(it) }
    val text = androidx.compose.ui.text.buildAnnotatedString { append(name); suffix?.let { append(" · "); append(it) } }
    GlassPickPill(
        text, label, modifier, trailing = null, maxWidth = maxWidth,
        leading = harnessMark?.let { b -> { BrandIcon(b, p.label, GlassTokens.pillIcon) } },
        after = effortTag(effort)?.let { { EffortMark(effort) } },
        onClick = onClick,
    )
}

/** One item in [AgentStrip]: its harness id, display name, and brand mark id (defaults to [brandOfHarness]). */
internal data class AgentChipItem(val id: String, val name: String, val brand: String? = brandOfHarness(id))

/**
 * Compact horizontal row of selectable agent chips for the unified agent/model/effort sheet.
 * Shows only the agent's own brand icon and name.
 */
@Composable
internal fun AgentStrip(
    items: List<AgentChipItem>,
    selectedId: String,
    modifier: Modifier = Modifier,
    onPick: (String) -> Unit,
) {
    val p = glassPaletteOf()
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { item ->
            val selected = item.id == selectedId
            val bg by androidx.compose.animation.animateColorAsState(
                if (selected) p.accent.copy(alpha = 0.14f) else p.label.copy(alpha = 0.08f),
                GlassMotion.fade(), label = "agentChipBg",
            )
            val border by androidx.compose.animation.animateColorAsState(
                if (selected) p.accent.copy(alpha = 0.35f) else p.separator,
                GlassMotion.fade(), label = "agentChipBorder",
            )
            val ink by androidx.compose.animation.animateColorAsState(
                if (selected) p.accentText else p.label,
                GlassMotion.fade(), label = "agentChipInk",
            )
            Row(
                Modifier.pressScale(GlassMotion.PRESS_PILL).heightIn(min = 40.dp)
                    .clip(shape).background(bg, shape).border(GlassTokens.hairline, border, shape)
                    .selectable(selected, role = Role.RadioButton) { if (!selected) onPick(item.id) }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item.brand?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, ink, 16.dp) }
                Text(
                    item.name,
                    style = GlassTokens.subhead.copy(fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal),
                    color = ink,
                    maxLines = 1,
                )
            }
        }
    }
}

/** A grey bar where a text will come: a row that is still loading shows its shape first. */
@Composable
fun GlassSkeleton(modifier: Modifier = Modifier) {
    Box(modifier.height(Space.md).clip(Corners.small).background(glassPaletteOf().label.copy(alpha = 0.08f)))
}

/** A small button under a [GlassInfoRow]. */
class RowAction(val label: String, val icon: ImageVector? = null, val destructive: Boolean = false, val enabled: Boolean = true, val onClick: () -> Unit)

/**
 * The shared row of Storage, Servers and the first-start guide: a [title], a [detail] line, a status pill at the end ([status] with its [tone]), the
 * [facts] as one line of grey text ("v2.1 · 783 MB": a list people scan has compact rows), a red [error] line, and a line of small
 * buttons ([actions]). [menu] holds the rare actions behind a More button at the end (also on a hold of the row). [loading] shows a grey bar and a spinner where the facts will come, so the row fills in. An [error] turns the title and the icon red (the row of a crash). [copy] true gives the
 * title title-style capitals; false keeps a name as it is.
 */
@Composable
fun GlassInfoRow(
    title: String, detail: String? = null, icon: ImageVector? = null, leading: (@Composable () -> Unit)? = null,
    status: String? = null, tone: PillTone = PillTone.Neutral, statusIcon: ImageVector? = null,
    facts: List<String> = emptyList(), loading: Boolean = false, error: String? = null, actions: List<RowAction> = emptyList(),
    copy: Boolean = false, chevron: Boolean = false, onLongClick: (() -> Unit)? = null, onClick: (() -> Unit)? = null,
    menu: List<RowAction> = emptyList(),
) {
    val p = glassPaletteOf()
    val red = MaterialTheme.colorScheme.error
    // [menu]: the rare actions (Remove, Delete) in a menu behind a More button at the end; a hold on the row opens it too.
    var menuOpen by remember { androidx.compose.runtime.mutableStateOf(false) }
    val hold = onLongClick ?: if (menu.isNotEmpty()) ({ menuOpen = true }) else null
    val inset = if (leading != null || icon != null) GlassTokens.rowIcon + GlassTokens.gap else 0.dp
    Column(
        Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight)
            .let { if (onClick != null || hold != null) it.combinedClickable(role = Role.Button, onLongClick = hold, onClick = onClick ?: {}) else it }
            .padding(horizontal = GlassTokens.margin, vertical = GlassTokens.rowPad),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            leading?.let { it(); Spacer(Modifier.width(GlassTokens.gap)) }
            icon?.let { Icon(it, null, Modifier.size(GlassTokens.rowIcon), tint = if (error != null) red else p.secondary); Spacer(Modifier.width(GlassTokens.gap)) }
            Column(Modifier.weight(1f)) {
                Text(if (copy) glassTitle(title) else title, style = GlassTokens.body, color = if (error != null) red else p.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (detail != null) Text(detail, style = GlassTokens.footnote, color = p.secondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                else if (loading) GlassSkeleton(Modifier.padding(top = Space.xs).fillMaxWidth(0.5f))
            }
            status?.let { Spacer(Modifier.width(Space.sm)); GlassPill(it, tone, statusIcon) }
            if (loading) { Spacer(Modifier.width(Space.sm)); GlassSpinner() }
            if (menu.isNotEmpty()) Box {
                RowMoreButton("More for $title") { menuOpen = true }
                GlassDropdownMenu(menuOpen, { menuOpen = false }) {
                    menu.forEach { a -> GlassMenuItem(a.label, a.icon ?: Icons.Rounded.MoreHoriz, destructive = a.destructive) { menuOpen = false; a.onClick() } }
                }
            } else if (chevron) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(GlassTokens.rowChevron), tint = p.secondary)
        }
        error?.let { Text(it, Modifier.padding(start = inset, top = Space.xs), style = GlassTokens.footnote, color = red, maxLines = 4, overflow = TextOverflow.Ellipsis) }
        if (actions.isNotEmpty()) {
            // The buttons wrap to a second line: a sideways scroll hid the last one ("Rem" of Remove) with no sign that it scrolls.
            androidx.compose.foundation.layout.FlowRow(Modifier.padding(start = inset, top = Space.sm), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                actions.forEach { a -> GlassButton(a.label, icon = a.icon, destructive = a.destructive, enabled = a.enabled, small = true, onClick = a.onClick) }
            }
        }
    }
}

/** [count] grey placeholder rows in a group: a page that is loading shows its shape, then the rows fill in. */
@Composable
fun GlassSkeletonRows(count: Int = 4, header: String? = null) {
    GlassGroup(header = header) {
        repeat(count) { i ->
            row {
                Row(Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight).padding(horizontal = GlassTokens.margin), verticalAlignment = Alignment.CenterVertically) {
                    GlassSkeleton(Modifier.size(GlassTokens.rowIcon))
                    Spacer(Modifier.width(GlassTokens.gap))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        GlassSkeleton(Modifier.fillMaxWidth(if (i % 2 == 0) 0.55f else 0.4f))
                        GlassSkeleton(Modifier.fillMaxWidth(if (i % 2 == 0) 0.3f else 0.45f))
                    }
                }
            }
        }
    }
}

/** The layer over the whole window of an activity: [MeowTheme] draws [content] last, over every screen. */
internal class OverlayHost {
    var content by androidx.compose.runtime.mutableStateOf<(@Composable () -> Unit)?>(null)
    /** 0 to 1: how much the blurred picture of the screens shows (the menu drawer sets it as it slides). Read in the draw phase. */
    var backdrop by androidx.compose.runtime.mutableFloatStateOf(0f)
    /** The menu drawer is open and wants the blurred picture of the screens behind it. */
    var wantBackdrop by androidx.compose.runtime.mutableStateOf(false)
    /** The blurred picture of the screens ([blurSnapshot]), made once when the drawer opens. */
    var blurred by androidx.compose.runtime.mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
    /** The blurred picture covers the screens: they are not drawn, and a native view (the terminal) must hide and take no touch. */
    val screensHidden: Boolean get() = blurred != null && backdrop >= 0.999f
}

/**
 * A picture of the screens, made 1/[BACKDROP_SCALE] of its size and blurred with three box passes (close to a Gaussian). Drawn
 * back at full size with filtering, it reads as a strong blur. A few ms of CPU, once.
 */
internal fun blurSnapshot(shot: androidx.compose.ui.graphics.ImageBitmap): androidx.compose.ui.graphics.ImageBitmap {
    val full = shot.asAndroidBitmap().let { if (it.config == android.graphics.Bitmap.Config.HARDWARE) it.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else it }
    val w = (full.width / BACKDROP_SCALE).coerceAtLeast(1); val h = (full.height / BACKDROP_SCALE).coerceAtLeast(1)
    val small = android.graphics.Bitmap.createScaledBitmap(full, w, h, true)
    val px = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
    val tmp = IntArray(w * h)
    repeat(3) { boxBlur(px, tmp, w, h, BACKDROP_RADIUS, horizontal = true); boxBlur(tmp, px, w, h, BACKDROP_RADIUS, horizontal = false) }
    return android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** One box blur pass of [r] pixels from [src] to [dst], along rows or columns. */
private fun boxBlur(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
    val lines = if (horizontal) h else w
    val len = if (horizontal) w else h
    for (line in 0 until lines) {
        var a = 0; var rr = 0; var g = 0; var b = 0
        fun at(i: Int) = src[if (horizontal) line * w + i.coerceIn(0, len - 1) else i.coerceIn(0, len - 1) * w + line]
        for (i in -r..r) { val c = at(i); a += c ushr 24; rr += (c shr 16) and 255; g += (c shr 8) and 255; b += c and 255 }
        val n = 2 * r + 1
        for (i in 0 until len) {
            dst[if (horizontal) line * w + i else i * w + line] = ((a / n) shl 24) or ((rr / n) shl 16) or ((g / n) shl 8) or (b / n)
            val out = at(i - r); val inn = at(i + r + 1)
            a += (inn ushr 24) - (out ushr 24); rr += ((inn shr 16) and 255) - ((out shr 16) and 255)
            g += ((inn shr 8) and 255) - ((out shr 8) and 255); b += (inn and 255) - (out and 255)
        }
    }
}

/** Ours: the snapshot behind the menu drawer is made this many times smaller, then blurred by this many pixels a pass. */
private const val BACKDROP_SCALE = 8
private const val BACKDROP_RADIUS = 3
internal val LocalOverlay = androidx.compose.runtime.staticCompositionLocalOf<OverlayHost?> { null }

/**
 * Shows [content] over the whole window while this composable is in the composition, in the same window (no dialog window).
 * [content] keeps the composition locals of the caller.
 */
@Composable
internal fun WindowOverlay(content: @Composable () -> Unit) {
    val host = LocalOverlay.current ?: error("WindowOverlay needs MeowTheme")
    val locals = androidx.compose.runtime.currentCompositionLocalContext
    val latest by androidx.compose.runtime.rememberUpdatedState(content)
    androidx.compose.runtime.DisposableEffect(host) {
        val shown: @Composable () -> Unit = { androidx.compose.runtime.CompositionLocalProvider(locals) { latest() } }
        host.content = shown
        onDispose { if (host.content === shown) host.content = null }
    }
}

/** The More button at the end of a list row: a plain icon in the secondary colour (a glass circle on every row is too heavy), 48 dp to touch. */
@Composable
fun RowMoreButton(label: String, onClick: () -> Unit) {
    androidx.compose.material3.IconButton(onClick) { Icon(Icons.Rounded.MoreHoriz, label, tint = glassPaletteOf().secondary) }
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
    androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.CheckCircle, "Installed", Modifier.size(22.dp), tint = glassPaletteOf().green)
}
