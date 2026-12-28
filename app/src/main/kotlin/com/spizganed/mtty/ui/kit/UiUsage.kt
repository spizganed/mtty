package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.Canvas
import androidx.compose.material.icons.Icons
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.animation.core.animateFloat
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Ours: a limit at or above this percent shows in the error color. Color is not the only signal: the slice is near full too. */
internal const val GLASS_USAGE_HIGH = 90f

/** The "Show % inside clock button" setting of the Usage screen, in SharedPreferences "mtty". */
internal object UsageClockPct {
    private const val PREF = "usage_clock_pct"
    val on = kotlinx.coroutines.flow.MutableStateFlow<Boolean?>(null)

    fun load(context: android.content.Context): Boolean = on.value
        ?: context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE).getBoolean(PREF, false).also { on.value = it }

    fun save(context: android.content.Context, value: Boolean) {
        on.value = value
        context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE).edit().putBoolean(PREF, value).apply()
    }
}

/** What the user hid on the Usage screen (bars by [UsageBar.key], sections by [USAGE_PARTS]), and rings or bars for the limits. In SharedPreferences "mtty". */
internal object UsageLook {
    private const val HIDDEN = "usage.hidden"
    private const val BARS = "usage.bars"
    val hidden = kotlinx.coroutines.flow.MutableStateFlow<Set<String>?>(null)
    val bars = kotlinx.coroutines.flow.MutableStateFlow(false)
    private fun prefs(context: android.content.Context) = context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)

    fun load(context: android.content.Context) {
        if (hidden.value != null) return
        bars.value = prefs(context).getBoolean(BARS, false)
        hidden.value = prefs(context).getStringSet(HIDDEN, null).orEmpty().toSet()
    }

    fun toggle(context: android.content.Context, key: String) {
        val now = hidden.value.orEmpty().let { if (key in it) it - key else it + key }
        hidden.value = now
        prefs(context).edit().putStringSet(HIDDEN, now).apply()
    }

    fun setBars(context: android.content.Context, on: Boolean) { bars.value = on; prefs(context).edit().putBoolean(BARS, on).apply() }
}

/** The sections under the limits, by the key in [UsageLook.hidden]. */
internal val USAGE_PARTS = listOf("s:cost" to "Cost of this chat")

@Composable
internal fun rememberUsageHidden(): Set<String> {
    val context = androidx.compose.ui.platform.LocalContext.current
    remember { UsageLook.load(context) }
    return UsageLook.hidden.collectAsState().value.orEmpty()
}

@Composable
private fun rememberClockPct(): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    remember { UsageClockPct.load(context) }
    return UsageClockPct.on.collectAsState().value == true
}

/**
 * The usage button of a chat: a ring for the first limit of the Usage screen that is not hidden. It fills clockwise from the top.
 * With "Number in the usage button" on, the percent is inside it.
 */
@Composable
fun UiUsageButton(usage: Usage?, onClick: () -> Unit) {
    val showPct = rememberClockPct()
    val first = rememberFirstUsage(usage)
    val shape = Corners.row
    Box(
        Modifier.pressScale().size(UiTokens.hit).clip(shape).clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = usageWords(first) },
        contentAlignment = Alignment.Center,
    ) { UsageDial(first, if (showPct) 28.dp else 22.dp, uiPaletteOf().label, showPct) }
}

/** What a screen reader says for the ring of [first]. */
internal fun usageWords(first: UsageBar?) = first?.let { "Usage: ${it.label} ${it.percent.toInt()}%" } ?: "Usage"

/** The first limit of the Usage screen that is not hidden: the one that the usage ring shows. Null: nothing to show yet. */
@Composable
internal fun rememberFirstUsage(usage: Usage?): UsageBar? {
    // The clock runs while a cache bar counts down.
    val now by rememberNow(usage?.cache != null)
    val order = rememberUsageOrder()
    val hidden = rememberUsageHidden()
    // RAM is a bar too: read it only when it can be the first bar: first in the order, or the only bar because the agent reports
    // nothing yet or no limit and no context (OpenCode).
    val memory by rememberMemory(order.firstOrNull() == "memory" || usage == null || usageBars(usage, now).isEmpty())
    // RAM needs no report of the agent: with no usage yet the button still shows it when it is first.
    return UsageOrder.sort(usageBars(usage ?: Usage.EMPTY, now, memory), order).firstOrNull { it.key !in hidden }?.takeIf { usage != null || it.key == "memory" }
}

/** The ring of [first], in [ink] or red near the limit. [number]: the percent is inside it. */
@Composable
internal fun UsageDial(first: UsageBar?, size: androidx.compose.ui.unit.Dp, ink: Color, number: Boolean) {
    val percent = first?.percent ?: 0f
    val color = if (percent >= GLASS_USAGE_HIGH && first?.warm == null) MaterialTheme.colorScheme.error else ink
    val fill by androidx.compose.animation.core.animateFloatAsState((percent / 100f).coerceIn(0f, 1f), UiMotion.settle(), label = "usageFill")
    UsageRing(fill, color, size, 2.5.dp) {
        if (number && first != null) UiCountText(percent.toInt(), UiTokens.caption2.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color)
    }
}

/** A ring that fills clockwise from the top to [fraction]. [mark]: a dot where an even rate would be now. [content] sits in the middle. */
@Composable
internal fun UsageRing(fraction: Float, color: Color, size: androidx.compose.ui.unit.Dp, width: androidx.compose.ui.unit.Dp, mark: Float? = null, content: @Composable () -> Unit) {
    val p = uiPaletteOf()
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val w = width.toPx()
            val at = androidx.compose.ui.geometry.Offset(w / 2, w / 2)
            val area = androidx.compose.ui.geometry.Size(this.size.width - w, this.size.height - w)
            val stroke = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round)
            drawArc(p.separator, 0f, 360f, false, at, area, style = stroke)
            if (fraction > 0f) drawArc(color, -90f, 360f * fraction.coerceIn(0f, 1f), false, at, area, style = stroke)
            mark?.let {
                val a = Math.toRadians(360.0 * it - 90)
                val r = area.width / 2
                val dot = androidx.compose.ui.geometry.Offset(center.x + r * kotlin.math.cos(a).toFloat(), center.y + r * kotlin.math.sin(a).toFloat())
                drawCircle(p.sheet, w * 0.75f, dot)
                drawCircle(p.accent, w * 0.5f, dot)
            }
        }
        content()
    }
}

/**
 * The usage of the chat as a screen: the first limit as a big ring with its forecast, the others as tiles ([UsageRings]), or all as
 * a list with bars ([UsageLook.bars]). Then the cost and the history. The edit icon moves, hides and shows each part.
 */
@Composable
fun UiUsage(usage: Usage?, window: String? = null, onClose: (() -> Unit)? = null, sheet: Boolean = false) {
    val p = uiPaletteOf()
    // The structure (which bars, their order) does not change with the clock: the 1 s tick lives in [UsageLive].
    val now = System.currentTimeMillis() / 1000
    val context = androidx.compose.ui.platform.LocalContext.current
    val memory by rememberMemory(true)
    // RAM shows also before the harness reports usage.
    // A context bar of "0 of 0" (no report yet) counts as not reported.
    val reported = (usage?.let { usageBars(it, now, memory) } ?: usageBars(Usage.EMPTY, now, memory).filter { it.key == "memory" })
        .filter { it.key != "context" || usage?.context != null }
    // The agent reports its limits and its context only after a while (Claude Code: after the first answer). Until then
    // the bars it will report show at 0 with "Waiting for the agent".
    val claude = window == "claude" || window?.startsWith("claude_") == true
    val expected = buildList {
        if (claude || window == "codex" || window == "antigravity") { add("5h" to "5 hours"); add("7d" to "7 days") }
        // OpenCode reports no context: its bar waits only until the first report.
        if (window != null && window != "shell" && (usage == null || claude || window == "codex" || window == "antigravity")) add("context" to "Context")
    }
    val waiting = expected.filter { (k, _) -> reported.none { it.key == k } }.map { (k, label) -> UsageBar(k, label, 0f, "Waiting for the agent", "–") }
    val bars = UsageOrder.sort(reported + waiting, rememberUsageOrder())
    // Edit: the rows jiggle and a drag moves one. The first row shows on the usage button.
    var editing by remember { androidx.compose.runtime.mutableStateOf(false) }
    val showPct = rememberClockPct()
    val hidden = rememberUsageHidden()
    val asBars by UsageLook.bars.collectAsState()
    val shownBars = if (editing) bars else bars.filter { it.key !in hidden }
    // [onClose]: the terminal screen shows this screen in its own window: the back arrow closes it. In the Glass chat the arrow is the system Back.
    UsageFrame(
        sheet, "Usage",
        onBack = onClose,
        actions = {
            UiIconButton(
                if (editing) Icons.Rounded.Check else UiIcons.Pen,
                if (editing) "Done" else "Customize",
                { editing = !editing },
                tint = if (editing || !sheet) null else p.secondary,
                prominent = editing,
                iconSize = if (sheet) UiTokens.compactMark else UiTokens.barIcon,
            )
        },
        // The big ring leaves the corner free; a list needs the room.
        over = !editing && !asBars,
    ) {
        if (bars.none { it.key != "memory" }) UiNote("This agent reports no limits.")
        val bounds = remember { androidx.compose.runtime.mutableStateMapOf<String, androidx.compose.ui.geometry.Rect>() }
        var dragKey by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
        var drag by remember { androidx.compose.runtime.mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
        val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
        val keys = bars.map { it.key }
        fun move(from: Int, to: Int) {
            if (to !in keys.indices || from == to) return
            UsageOrder.save(context, keys.toMutableList().apply { add(to, removeAt(from)) })
        }
        val jiggle = if (editing && !Motion.reduced()) androidx.compose.animation.core.rememberInfiniteTransition(label = "jiggle").animateFloat(
            -USAGE_JIGGLE_DEG, USAGE_JIGGLE_DEG,
            androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(Motion.JIGGLE), androidx.compose.animation.core.RepeatMode.Reverse),
            label = "jiggleAngle",
        ) else null
        if (editing) {
            UiSegmented(listOf("Rings", "Bars"), if (asBars) "Bars" else "Rings") { UsageLook.setBars(context, it == "Bars") }
            Spacer(Modifier.height(UiTokens.gap))
        }
        if (!editing && !asBars) UsageRings(shownBars, usage, waiting, memory)
        else if (shownBars.isNotEmpty()) UiGroup {
            shownBars.forEachIndexed { i, b ->
                row {
                    val lifted = dragKey == b.key
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = UiTokens.rowHeight)
                            .onGloballyPositioned { bounds[b.key] = it.boundsInRoot() }
                            .zIndex(if (lifted) 1f else 0f)
                            .graphicsLayer {
                                // Every other row wobbles the other way, as on a home screen in edit mode.
                                rotationZ = if (lifted) 0f else (jiggle?.value ?: 0f) * (if (i % 2 == 0) 1f else -1f)
                                if (lifted) { translationY = drag.y; scaleX = 1.03f; scaleY = 1.03f }
                            }
                            .background(if (lifted) p.separator else Color.Transparent)
                            .pointerInput(b.key, keys, editing) {
                                if (!editing) return@pointerInput
                                detectDragGestures(
                                    onDragStart = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); dragKey = b.key; drag = androidx.compose.ui.geometry.Offset.Zero },
                                    onDrag = { change, amount -> change.consume(); drag += amount },
                                    onDragEnd = {
                                        val from = bounds[b.key]
                                        val target = from?.let { f -> bounds.entries.firstOrNull { it.key != b.key && it.key in keys && it.value.contains(f.center + drag) }?.key }
                                        if (target != null) move(i, keys.indexOf(target))
                                        dragKey = null; drag = androidx.compose.ui.geometry.Offset.Zero
                                    },
                                    onDragCancel = { dragKey = null; drag = androidx.compose.ui.geometry.Offset.Zero },
                                )
                            }
                            .semantics {
                                contentDescription = "${b.label} ${b.value ?: "${b.percent.toInt()}%"}"
                                // The drag has buttons for TalkBack.
                                if (editing) customActions = listOfNotNull(
                                    if (i > 0) CustomAccessibilityAction("Move up") { move(i, i - 1); true } else null,
                                    if (i < keys.lastIndex) CustomAccessibilityAction("Move down") { move(i, i + 1); true } else null,
                                )
                            }
                            .padding(horizontal = USAGE_ROW_PAD, vertical = UiTokens.gap),
                    ) {
                        // A waiting row has no live numbers: usageBars would make it "0 of 0".
                        UsageLive(b, usage.takeIf { b !in waiting }, memory) { b, tick ->
                            val high = b.warm == null && b.key != "memory" && b.percent >= GLASS_USAGE_HIGH
                            val fill = if (high) MaterialTheme.colorScheme.error else p.label
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(if (editing) Icons.Rounded.DragHandle else usageIcon(b.key), null, Modifier.size(24.dp), tint = if (high && !editing) fill else p.secondary)
                                Spacer(Modifier.width(UiTokens.gap))
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(uiTitle(b.label), Modifier.weight(1f, fill = false), style = UiTokens.body, color = p.label, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                        if (editing && b.key == bars.firstOrNull { it.key !in hidden }?.key) { Spacer(Modifier.width(8.dp)); UiPill("On the button", icon = Icons.Rounded.PushPin) }
                                    }
                                    Text(b.detail, style = UiTokens.footnote, color = p.secondary, softWrap = true)
                                }
                                Spacer(Modifier.width(UiTokens.gap))
                                if (editing) ShowEye(b.label, b.key !in hidden) { UsageLook.toggle(context, b.key) }
                                else Text(b.value ?: "${b.percent.toInt()}%", style = UiTokens.headline, color = fill, maxLines = 1, softWrap = false)
                            }
                            if (editing) return@UsageLive
                            Spacer(Modifier.height(8.dp))
                            UiBar(b.percent / 100f, color = fill, mark = b.pace?.let { it / 100f })
                            // The pace: the used part against the part of the window that is over.
                            b.pace?.let { pace ->
                                val ahead = b.percent - pace
                                Text(paceWords(b, tick).orEmpty(), Modifier.fillMaxWidth().padding(top = 4.dp), style = UiTokens.footnote, color = if (ahead > 5) p.label else p.secondary, softWrap = true)
                            }
                        }
                    }
                }
            }
        }
        if (editing) {
            UiGroup(header = "Sections") {
                USAGE_PARTS.forEach { (key, label) -> row { UiToggleRow(label, checked = key !in hidden) { UsageLook.toggle(context, key) } } }
            }
            UiGroup { row { UiToggleRow("Number in the usage button", checked = showPct) { UsageClockPct.save(context, it) } } }
            return@UsageFrame
        }
        // The usage of every account, with no chat (UsageAllPage).
        var all by remember { androidx.compose.runtime.mutableStateOf(false) }
        var stats by remember { androidx.compose.runtime.mutableStateOf(false) }
        UiGroup {
            row { UiRow("Usage Stats", icon = Icons.Rounded.BarChart, chevron = true) { stats = true } }
            row { UiRow("All Agents and Accounts", icon = Icons.Rounded.DataUsage, chevron = true) { all = true } }
        }
        if (stats) UsageStatsPage((context.applicationContext as App).mttyd) { stats = false }
        if (all) UsageAllPage((context.applicationContext as App).mttyd) { all = false }
        usage?.cost?.takeIf { "s:cost" !in hidden }?.let { cost ->
            UiGroup {
                row {
                    UiRow(
                        "Cost of this chat", icon = Icons.Rounded.Payments, detail = usage.tokens?.let { "${tokens(it)} tokens" },
                        value = if (cost >= 0.01 || cost == 0.0) "$${"%.2f".format(cost)}" else "$${"%.4f".format(cost)}",
                    )
                }
            }
        }
    }
}

/** The pace of a limit in words, with the forecast: null when its window is not known. */
internal fun paceWords(b: UsageBar, now: Long): String? = b.pace?.let { pace ->
    val ahead = b.percent - pace
    val rate = when { ahead > 5 -> "${ahead.toInt()}% ahead of an even rate"; ahead < -5 -> "${(-ahead).toInt()}% under an even rate"; else -> "On an even rate" }
    rate + (b.runsOut?.let { " · runs out ${forecastClock(it, now)}" } ?: "")
}

/** The eye of a row in Customize: it shows or hides the row on the Usage screen. */
@Composable
private fun ShowEye(label: String, on: Boolean, onClick: () -> Unit) =
    UiIconButton(if (on) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff, if (on) "Hide $label" else "Show $label", onClick, tint = if (on) null else uiPaletteOf().secondary)

/** The limits as rings: the first one big, with its reset and its pace in words, the others two in a row. [waiting]: bars with no report yet. */
@Composable
private fun UsageRings(bars: List<UsageBar>, usage: Usage?, waiting: List<UsageBar>, memory: Pair<Long, Long>?) {
    val p = uiPaletteOf()
    @Composable
    fun ink(b: UsageBar) = if (b.warm == null && b.key != "memory" && b.percent >= GLASS_USAGE_HIGH) MaterialTheme.colorScheme.error else p.label
    @Composable
    fun ring(b: UsageBar, size: androidx.compose.ui.unit.Dp, width: androidx.compose.ui.unit.Dp, style: androidx.compose.ui.text.TextStyle) {
        val fill by androidx.compose.animation.core.animateFloatAsState(b.percent / 100f, UiMotion.settle(), label = "ring")
        UsageRing(fill, ink(b), size, width, mark = b.pace?.let { it / 100f }) { Text(b.value ?: "${b.percent.toInt()}%", style = style, color = ink(b), maxLines = 1) }
    }
    val shape = Corners.box
    bars.firstOrNull()?.let { first ->
        UsageLive(first, usage.takeIf { first !in waiting }, memory) { b, tick ->
            Column(
                Modifier.fillMaxWidth().padding(vertical = UiTokens.margin).semantics(mergeDescendants = true) { contentDescription = "${b.label} ${b.value ?: "${b.percent.toInt()}%"}" },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ring(b, 148.dp, 12.dp, UiTokens.title2)
                Text(uiTitle(b.label), Modifier.padding(top = UiTokens.gap), style = UiTokens.headline, color = p.label)
                Text(b.detail, style = UiTokens.footnote, color = p.secondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                paceWords(b, tick)?.let { Text(it, style = UiTokens.footnote, color = if (b.runsOut != null) p.accentText else p.secondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
            }
        }
    }
    bars.drop(1).chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth().padding(bottom = UiTokens.cardGap).height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(UiTokens.cardGap)) {
            pair.forEach { bar ->
                Box(Modifier.weight(1f).fillMaxHeight().glass(shape).padding(12.dp)) {
                    UsageLive(bar, usage.takeIf { bar !in waiting }, memory) { b, tick ->
                        Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(UiTokens.gap)) {
                            ring(b, 48.dp, 4.dp, UiTokens.caption1)
                            Column(Modifier.weight(1f)) {
                                Text(uiTitle(b.label), style = UiTokens.subhead.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = p.label, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                Text(b.detail + (b.runsOut?.let { " · runs out ${forecastClock(it, tick)}" } ?: ""), style = UiTokens.caption1, color = p.secondary)
                            }
                        }
                    }
                }
            }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
    Spacer(Modifier.height(UiTokens.gap))
}

/** Over a chat the usage is a [sheet] with no title: the chat stays under it, and the [actions] stand in the corner, [over] the content when it leaves room. Over the terminal it is a page of its own window. */
@Composable
private fun UsageFrame(sheet: Boolean, title: String, onBack: (() -> Unit)?, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit, over: Boolean, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    if (!sheet) { UiPage(title, onBack = onBack, actions = actions, content = content); return }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.gap).padding(bottom = UiTokens.margin)) {
        Box(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(top = if (over) 0.dp else UiTokens.hit - Space.md), content = content)
            Row(Modifier.align(Alignment.TopEnd).offset(y = -Space.sm)) { actions() }
        }
    }
}

/** One Usage row body: the clock ticks here, so only the countdown, the pace and the bar recompose each second. */
@Composable
private fun UsageLive(bar: UsageBar, usage: Usage?, memory: Pair<Long, Long>?, content: @Composable (UsageBar, Long) -> Unit) {
    val tick by rememberNow(bar.pace != null || bar.key == "cache" || bar.detail.startsWith("resets in"))
    val live = usage?.let { usageBars(it, tick, memory) }?.firstOrNull { it.key == bar.key } ?: bar
    content(live, tick)
}

/** The shortest prompt cache life (Claude Code "5m"): an earlier chat last written longer ago has a cold cache. */
internal const val PROMPT_CACHE_MS = 300_000L

/** The horizontal padding of a Usage row: text wraps inside it and never meets the right edge. */
private val USAGE_ROW_PAD = UiTokens.margin

/** How far a row of the Usage list turns each way in Edit mode, in degrees. */
private const val USAGE_JIGGLE_DEG = 0.6f

/** A send that waits for the answer of [ColdCacheDialog]. */
internal class ColdResume(val tokens: Long, val text: String, val files: List<String>, val send: () -> Unit)

/** The context a send re-sends at full rate, when the prompt cache of [usage] expired at [now] (s) and the chat is large. Else null. */
internal fun coldCacheTokens(usage: Usage?, now: Long): Long? {
    val c = usage?.cache ?: return null
    if (c.expiresAt == 0L || c.expiresAt > now) return null
    return (c.coldTokens ?: usage.context?.used)?.takeIf { it >= BIG_CHAT_TOKENS }
}

/** Asks before a send to a large chat whose prompt cache expired: start a fresh chat, or resume at the full input rate. */
@Composable
internal fun ColdCacheDialog(context: Long, onFresh: () -> Unit, onResume: () -> Unit, onDismiss: () -> Unit) {
    UiAlert(
        onDismiss = onDismiss,
        title = { Text("This chat went idle") },
        text = { Text("~${tokens(context)} tokens: next message uses more of your plan.", softWrap = true) },
        confirm = { UiAlertButton("Continue Here", main = true, onClick = onResume) },
        dismiss = { UiAlertButton("New Chat", onClick = onFresh) },
    )
}

/** The icon of a usage bar, by its key. */
internal fun usageIcon(key: String): ImageVector = when {
    key == "5h" -> UiIcons.Clock
    key == "7d" -> Icons.Rounded.CalendarMonth
    key.startsWith("w:") -> Icons.Rounded.Event
    key == "context" -> Icons.Rounded.DataUsage
    key == "cache" -> Icons.Rounded.Bolt
    else -> Icons.Rounded.Memory
}

/** The levels that an agent puts at the end of a model id, from low to high. */
private val EFFORT_ENDS = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")

/** A model id without the effort at its end, and that effort: "gemini-4-neon-high" is "gemini-4-neon" and "high". Null: no effort in it. */
internal fun splitEffort(id: String): Pair<String, String?> {
    val m = Regex("^(.+?)(?:-|\\s*\\()(${EFFORT_ENDS.joinToString("|")})\\)?$", RegexOption.IGNORE_CASE).find(id.trim()) ?: return id to null
    return m.groupValues[1].trim() to m.groupValues[2].lowercase()
}

/** One model of the usage list: its totals, and the new tokens of each effort when it ran with more than one. */
internal class ModelUse(val name: String, val total: UsageTotals, val efforts: List<Pair<String, Long>>)

/** The models by name, with every effort level of one model in one entry, the most used first. */
internal fun modelUse(models: Map<String, UsageTotals>): List<ModelUse> = models.entries.groupBy { modelName(splitEffort(it.key).first) }
    .map { (name, all) ->
        val levels = all.groupBy({ splitEffort(it.key).second }, { it.value.fresh }).mapValues { it.value.sum() }
        ModelUse(name, sumTotals(all.map { it.value }), if (levels.size < 2) emptyList() else levels.entries.sortedBy { EFFORT_ENDS.indexOf(it.key) }.map { (it.key ?: "default") to it.value })
    }.sortedByDescending { it.total.fresh }

internal fun sumTotals(l: Collection<UsageTotals>) = UsageTotals(
    l.sumOf { it.input }, l.sumOf { it.output }, l.sumOf { it.cacheRead }, l.sumOf { it.cacheWrite }, l.sumOf { it.cost }, l.sumOf { it.turns },
    l.sumOf { it.api }, l.sumOf { it.saved }, l.sumOf { it.unpriced },
)
