package com.spizganed.mtty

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
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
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
 * A Glass page frame: a bar with the small title and the page [actions], then the large title, then [content]. The large title
 * scrolls away under the bar as the content scrolls up (any vertical scroll in [content] drives it), and the small title fades in.
 * Content scrolls under the bar with a fade (the scroll edge effect).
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
    var titleHeight by remember { mutableFloatStateOf(0f) }
    var offset by remember { mutableFloatStateOf(0f) } // 0 (large title in full) to -titleHeight (title gone)
    var scrolled by remember { mutableFloatStateOf(0f) } // how far the content scrolled, for the edge fade
    val connection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // Up: the large title goes first, then the content scrolls.
                if (available.y >= 0f) return Offset.Zero
                val next = (offset + available.y).coerceAtLeast(-titleHeight)
                val used = next - offset
                offset = next
                return Offset(0f, used)
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                scrolled = (scrolled - consumed.y).coerceAtLeast(0f)
                // Down: the content scrolls first; at its top the large title comes back.
                if (available.y <= 0f) return Offset.Zero
                val next = (offset + available.y).coerceAtMost(0f)
                val used = next - offset
                offset = next
                return Offset(0f, used)
            }
        }
    }
    val collapsed = if (titleHeight > 0f) (-offset / titleHeight).coerceIn(0f, 1f) else 0f
    val edge by animateFloatAsState(if (scrolled > 1f || collapsed > 0.98f) 1f else 0f, GlassMotion.fade(), label = "edge")
    Column(Modifier.fillMaxSize().background(p.content).statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().height(GlassBarHeight).padding(horizontal = GlassTokens.margin),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (menu != null) {
                // A top page of the home: no session is in view, so every session with a new reply counts.
                val sessions by (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).mttyd.sessions.collectAsState()
                GlassMenuIconButton("Open menu", unreadCount(sessions, null), menu)
            }
            else {
                val dispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                GlassIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", { onBack?.invoke() ?: dispatcher?.onBackPressed() })
            }
            Text(
                shown, Modifier.weight(1f).alpha(collapsed), style = GlassTokens.headline, color = p.label, maxLines = 1,
                overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            )
            // Buttons that come and go with the content (a Storage part) fade, and keep their last look while they leave.
            var lastActions by remember { androidx.compose.runtime.mutableStateOf(actions) }
            if (actions != null) lastActions = actions
            androidx.compose.animation.AnimatedVisibility(
                actions != null,
                enter = androidx.compose.animation.fadeIn(GlassMotion.fade()) + androidx.compose.animation.expandHorizontally(GlassMotion.settle()),
                exit = androidx.compose.animation.fadeOut(GlassMotion.fade()) + androidx.compose.animation.shrinkHorizontally(GlassMotion.collapse()),
            ) { Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { lastActions?.invoke(this) } }
        }
        Column(
            Modifier.fillMaxWidth().clipToBounds().layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity))
                titleHeight = placeable.height.toFloat()
                val h = (placeable.height + offset.roundToInt()).coerceAtLeast(0)
                layout(placeable.width, h) { placeable.place(0, offset.roundToInt()) }
            }.padding(horizontal = GlassTokens.margin).padding(bottom = GlassTokens.gap),
        ) {
            Text(shown, style = GlassTokens.largeTitle, color = p.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
            subtitle?.let { Text(it, style = GlassTokens.subhead, color = p.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis) }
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

/** A grouped list: an optional [header] (title-style capitals) over it, the rows on one rounded block, an optional [footer]. */
@Composable
fun GlassGroup(header: String? = null, footer: String? = null, rows: GlassGroupScope.() -> Unit) {
    val p = glassPaletteOf()
    val list = GlassGroupScope().apply(rows).rows
    header?.let { Text(glassTitle(it), Modifier.padding(start = GlassTokens.margin, top = GlassTokens.gap, bottom = 8.dp), style = GlassTokens.footnote, color = p.secondary) }
    // A row that grows, shrinks or comes and goes moves the block smoothly, not in one step.
    if (list.isNotEmpty()) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(GlassTokens.groupRadius)).background(p.group).animateContentSize(GlassMotion.settle())) {
        list.forEachIndexed { i, r ->
            r()
            if (i != list.lastIndex) Box(Modifier.padding(start = GlassTokens.margin).fillMaxWidth().height(0.5.dp).background(p.separator))
        }
    }
    footer?.let { Text(it, Modifier.padding(start = GlassTokens.margin, end = GlassTokens.margin, top = 8.dp), style = GlassTokens.footnote, color = p.secondary) }
    Spacer(Modifier.height(GlassTokens.margin + GlassTokens.gap))
}

/**
 * One row: an optional [icon] or [leading] mark, a title, an optional detail line, an optional value at the end, and a chevron when
 * it opens a page. [copy] false keeps the title as it is (a file, a model, a name); true gives it title-style capitals.
 * [destructive] makes the title red (Apple: a destructive action). [trailing] replaces the value (a button, a spinner, a switch).
 * [detailColor] colours the detail line (the accent for "Waiting for you").
 */
@Composable
fun GlassRow(
    title: String, detail: String? = null, icon: ImageVector? = null, value: String? = null, chevron: Boolean = false,
    destructive: Boolean = false, enabled: Boolean = true, copy: Boolean = true, onLongClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null, trailing: (@Composable RowScope.() -> Unit)? = null, detailColor: Color? = null,
    onClick: (() -> Unit)? = null,
) {
    val p = glassPaletteOf()
    val ink = when { !enabled -> p.secondary; destructive -> MaterialTheme.colorScheme.error; else -> p.label }
    Row(
        Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight)
            .let { if (onClick != null || onLongClick != null) it.combinedClickable(enabled = enabled, role = Role.Button, onLongClick = onLongClick, onClick = onClick ?: {}) else it }
            .padding(horizontal = GlassTokens.margin, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.let { it(); Spacer(Modifier.width(GlassTokens.gap)) }
        icon?.let { Icon(it, null, Modifier.size(24.dp), tint = if (destructive) ink else p.secondary); Spacer(Modifier.width(GlassTokens.gap)) }
        Column(Modifier.weight(1f)) {
            Text(if (copy) glassTitle(title) else title, style = GlassTokens.body, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            detail?.takeIf { it.isNotBlank() }?.let { Text(it, style = GlassTokens.footnote, color = detailColor ?: p.secondary, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        }
        value?.let { Spacer(Modifier.width(8.dp)); Text(it, Modifier.widthIn(max = 180.dp), style = GlassTokens.body, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        trailing?.let { Spacer(Modifier.width(8.dp)); it() }
        if (chevron) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(22.dp), tint = p.secondary)
    }
}

/**
 * One item of a popup menu: an [icon] at the start, then the [label]. [destructive] makes both red (Delete, Remove, Close).
 * [trailing] shows a mark at the end (a check for an attribute that is on).
 */
@Composable
fun GlassMenuItem(
    label: String, icon: ImageVector, destructive: Boolean = false, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit,
) {
    val tint = if (destructive) MaterialTheme.colorScheme.error else glassPaletteOf().secondary
    androidx.compose.material3.DropdownMenuItem(
        text = { Text(label, color = if (destructive) MaterialTheme.colorScheme.error else Color.Unspecified) },
        onClick = onClick,
        leadingIcon = { Icon(icon, null, tint = tint) },
        trailingIcon = trailing,
    )
}

/**
 * The project groups that are open in the menu drawer and on the Chats page, by folder path. Every group starts closed (the user
 * asked); the app keeps the open ones until it stops. The drawer and the Chats page share it.
 */
internal object OpenGroups { val paths = androidx.compose.runtime.mutableStateSetOf<String>() }

/**
 * The header of a project group that opens and closes: the folder [title], a short [detail] (counts), an accent dot when [mark]
 * (a reply not seen yet), and a chevron that turns down when [open]. The whole row is the tap target.
 */
@Composable
fun GlassGroupHeader(title: String, detail: String?, open: Boolean, mark: Boolean = false, onToggle: () -> Unit) {
    val p = glassPaletteOf()
    val turn by animateFloatAsState(if (open) 90f else 0f, GlassMotion.settle(), label = "chevron")
    Row(
        Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(GlassTokens.fieldRadius))
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics(mergeDescendants = true) { stateDescription = if (open) "Open" else "Closed" }
            .padding(horizontal = GlassTokens.margin),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // The title and the dot take the free width; the counts and the chevron keep their place at the end.
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(glassTitle(title), Modifier.weight(1f, fill = false), style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (mark) Box(Modifier.size(GlassTokens.unreadDot).clip(CircleShape).background(p.accent).semantics { contentDescription = "New reply" })
        }
        detail?.let { Text(it, style = GlassTokens.footnote, color = p.secondary) }
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(20.dp).graphicsLayer { rotationZ = turn }, tint = p.secondary)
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
            trailing = { Icon(Icons.Rounded.ChevronRight, null, Modifier.size(22.dp).graphicsLayer { rotationZ = turn }, tint = p.secondary) },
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
    Column(Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin, vertical = 10.dp)) {
        Row(Modifier.heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
            icon?.let { Icon(it, null, Modifier.size(24.dp), tint = p.secondary); Spacer(Modifier.width(GlassTokens.gap)) }
            Column(Modifier.weight(1f)) {
                Text(glassTitle(title), style = GlassTokens.body, color = p.label)
                detail?.takeIf { it.isNotBlank() }?.let { Text(it, style = GlassTokens.footnote, color = p.secondary) }
            }
        }
        Spacer(Modifier.height(8.dp))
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
            .padding(horizontal = GlassTokens.margin, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { Icon(it, null, Modifier.size(24.dp), tint = p.secondary); Spacer(Modifier.width(GlassTokens.gap)) }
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

/** The activity indicator of Apple: spokes around a center, the bright one going around. Reduce Motion: it holds still. */
@Composable
fun GlassSpinner(size: Dp = 20.dp) {
    val p = glassPaletteOf()
    val reduced = Motion.reduced()
    val turn = if (reduced) 0f else rememberInfiniteTransition(label = "spinner").animateFloat(
        0f, GLASS_SPOKES.toFloat(), infiniteRepeatable(tween(GLASS_SPIN_MS, easing = LinearEasing)), label = "spin",
    ).value
    Canvas(Modifier.size(size).semantics { contentDescription = "Working" }) {
        val r = this.size.minDimension / 2
        val head = turn.toInt()
        for (i in 0 until GLASS_SPOKES) {
            val age = ((head - i + GLASS_SPOKES) % GLASS_SPOKES).toFloat() / GLASS_SPOKES
            val a = Math.toRadians(i * 360.0 / GLASS_SPOKES - 90)
            val dx = kotlin.math.cos(a).toFloat(); val dy = kotlin.math.sin(a).toFloat()
            drawLine(
                p.accent.copy(alpha = 1f - age * 0.8f), Offset(center.x + dx * r * 0.45f, center.y + dy * r * 0.45f), Offset(center.x + dx * r, center.y + dy * r),
                strokeWidth = r * 0.18f, cap = StrokeCap.Round,
            )
        }
    }
}

/** Ours: the spokes of the activity indicator and one turn in ms. */
private const val GLASS_SPOKES = 8
private const val GLASS_SPIN_MS = 800

/** A row that is one action, its label in the label color or red (Apple: a button in a list). */
@Composable
fun GlassActionRow(label: String, icon: ImageVector? = null, destructive: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val p = glassPaletteOf()
    val ink = when { !enabled -> p.secondary; destructive -> MaterialTheme.colorScheme.error; else -> p.label }
    Row(
        Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight).combinedClickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = GlassTokens.margin), verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { Icon(it, null, Modifier.size(24.dp), tint = ink); Spacer(Modifier.width(GlassTokens.gap)) }
        Text(glassTitle(label), style = GlassTokens.body.copy(fontWeight = FontWeight.SemiBold), color = ink)
    }
}

/** A capsule button. [prominent]: the one main action of a page, in the accent. Else a grey capsule. [destructive]: red text (Delete, Revert). A press dims it. */
@Composable
fun GlassButton(label: String, modifier: Modifier = Modifier, icon: ImageVector? = null, prominent: Boolean = false, enabled: Boolean = true, destructive: Boolean = false, onClick: () -> Unit) {
    val p = glassPaletteOf()
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, GlassMotion.press(), label = "button")
    // A change of state (Start to Stop, enabled to disabled) fades: the colors move, the label and icon cross fade.
    val bg by androidx.compose.animation.animateColorAsState(
        when { prominent -> Color.Transparent; destructive && enabled -> MaterialTheme.colorScheme.error.copy(alpha = 0.16f); else -> p.label.copy(alpha = if (enabled) 0.12f else 0.06f) },
        GlassMotion.fade(), label = "buttonBg",
    )
    val ink by androidx.compose.animation.animateColorAsState(if (!enabled) p.secondary else if (prominent) p.accentText else if (destructive) MaterialTheme.colorScheme.error else p.label, GlassMotion.fade(), label = "buttonInk")
    Box(
        modifier.graphicsLayer { scaleX = scale; scaleY = scale }.heightIn(min = GlassTokens.hit)
            // Prominent: tinted glass (glassTint), not a solid orange capsule.
            .then(if (prominent) Modifier.glassTint(RoundedCornerShape(50), enabled, pressed) else Modifier).clip(RoundedCornerShape(50)).background(bg)
            .combinedClickable(src, null, enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = GlassTokens.margin),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.animation.Crossfade(label to icon, animationSpec = GlassMotion.fade(), label = "buttonLabel") { (text, mark) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                mark?.let { Icon(it, null, Modifier.size(20.dp), tint = ink); Spacer(Modifier.width(6.dp)) }
                Text(glassTitle(text), style = GlassTokens.headline, color = ink, maxLines = 1)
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
    FadeDialog(onDismiss) {
        Column(Modifier.widthIn(max = GlassTokens.alertWidth).clip(RoundedCornerShape(GlassTokens.groupRadius)).background(p.group)) {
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
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(p.separator))
            Row(Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit), verticalAlignment = Alignment.CenterVertically) {
                dismiss?.let {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { it() }
                    Box(Modifier.width(0.5.dp).height(GlassTokens.hit).background(p.separator))
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { confirm() }
            }
        }
    }
}

/** The clear button of a text or search field (Apple: an x in a filled circle at the trailing end). */
@Composable
fun GlassClear(onClear: () -> Unit) {
    val p = glassPaletteOf()
    Box(
        Modifier.size(GlassTokens.hit).clip(CircleShape).combinedClickable(role = Role.Button, onClick = onClear).semantics { contentDescription = "Clear" },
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
 */
@Composable
internal fun FadeDialog(
    onDismiss: () -> Unit,
    properties: androidx.compose.ui.window.DialogProperties = androidx.compose.ui.window.DialogProperties(),
    // The exit motion of the content (a panel that slides out), at the same time as the fade. Every close runs it: a tap, Back.
    exit: (suspend () -> Unit)? = null,
    content: @Composable (close: () -> Unit) -> Unit,
) {
    val fade = remember { androidx.compose.animation.core.Animatable(0f) }
    val ms = if (Motion.reduced()) 0 else Motion.SMALL
    var closing by remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(closing) {
        val out = if (closing && exit != null) launch { exit() } else null
        fade.animateTo(if (closing) 0f else 1f, androidx.compose.animation.core.tween(ms))
        out?.join()
        if (closing) onDismiss()
    }
    val close = { closing = true }
    Dialog(close, properties) {
        Box(Modifier.graphicsLayer { alpha = fade.value }) { content(close) }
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
 * default Material bar. The text wraps. Role: toast. The host fades it in and out.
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
            Text(data.visuals.message, style = GlassTokens.subhead, color = p.label)
        }
    }
}
