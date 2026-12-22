package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.Canvas
import androidx.compose.material.icons.Icons
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Schedule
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

@Composable
private fun rememberClockPct(): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    remember { UsageClockPct.load(context) }
    return UsageClockPct.on.collectAsState().value == true
}

/**
 * The usage button of the Glass chat: a clock face for the first limit of the Usage list.
 * The face fills like a clock: a slice from 12 o'clock, clockwise. 50 % fills half the face. No ring, no spinner.
 * With "Show % inside clock button" on, the face is an outline and the percent of the first limit is inside it.
 */
@Composable
fun UiUsageButton(usage: Usage?, onClick: () -> Unit) {
    val p = uiPaletteOf()
    // The clock runs while a cache bar counts down.
    val now by rememberNow(usage?.cache != null)
    val order = rememberUsageOrder()
    val showPct = rememberClockPct()
    // RAM is a bar too: read it only when it can be the first bar: first in the order, or the only bar because the agent reports
    // nothing yet or no limit and no context (OpenCode).
    val memory by rememberMemory(order.firstOrNull() == "memory" || usage == null || usageBars(usage, now).isEmpty())
    // RAM needs no report of the agent: with no usage yet the button still shows it when it is first.
    val first = UsageOrder.sort(usageBars(usage ?: Usage.EMPTY, now, memory), order).firstOrNull()?.takeIf { usage != null || it.key == "memory" }
    val percent = first?.percent ?: 0f
    val color = if (percent >= GLASS_USAGE_HIGH) MaterialTheme.colorScheme.error else p.label
    val fill by androidx.compose.animation.core.animateFloatAsState((percent / 100f).coerceIn(0f, 1f), UiMotion.settle(), label = "usageFill")
    val outline = with(androidx.compose.ui.platform.LocalDensity.current) { 1.5.dp.toPx() }
    val shape = RoundedCornerShape(UiTokens.buttonRadius)
    Box(
        Modifier.pressScale().size(UiTokens.hit).clip(shape).background(p.control, shape).clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = first?.let { "Usage: ${it.label} ${percent.toInt()} %" } ?: "Usage" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(28.dp)) {
            val r = size.minDimension / 2
            val corner = androidx.compose.ui.geometry.Offset(center.x - r, center.y - r)
            val face = androidx.compose.ui.geometry.Size(r * 2, r * 2)
            if (showPct && first != null) {
                // The outline of the clock, with a faint slice under the number so the number reads.
                drawCircle(p.separator, r - outline / 2, style = androidx.compose.ui.graphics.drawscope.Stroke(outline))
                if (fill > 0f) drawArc(color.copy(alpha = 0.25f), -90f, 360f * fill, useCenter = true, topLeft = corner, size = face)
            } else {
                // A faint full disc is the track, the slice of the use fills it.
                drawCircle(p.separator, r)
                if (fill > 0f) drawArc(color, -90f, 360f * fill, useCenter = true, topLeft = corner, size = face)
            }
        }
        if (showPct && first != null) {
            UiCountText(percent.toInt(), UiTokens.caption2.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color)
        }
    }
}

/**
 * The usage of the chat as a screen: a large title, then one grouped list. Each limit is a row with its number, when it resets,
 * and a bar. The cost and the tokens follow when the harness reports them. Back is the system Back.
 */
@Composable
fun UiUsage(usage: Usage?, chat: String, window: String? = null, history: UsageHistory? = null, onClose: (() -> Unit)? = null, onSummarize: (() -> Unit)? = null, sheet: Boolean = false) {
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
    // [onClose]: the terminal screen shows this screen in its own window: the back arrow closes it. In the Glass chat the arrow is the system Back.
    UsageFrame(
        sheet, "Usage", subtitle = listOfNotNull(chat.ifBlank { null }, usage?.model).joinToString(" · ").ifBlank { null },
        onBack = onClose,
        actions = {
            if (bars.size > 1) UiIconButton(
                if (editing) Icons.Rounded.Check else Icons.Rounded.Edit,
                if (editing) "Done" else "Reorder",
                { editing = !editing },
                prominent = editing,
            )
        },
    ) {
        // The usage of every account, with no chat (UsageAllPage): one tap from the usage of this chat.
        var all by remember { androidx.compose.runtime.mutableStateOf(false) }
        UiGroup { row { UiRow("All Agents and Accounts", icon = Icons.Rounded.DataUsage, chevron = true) { all = true } } }
        if (all) UsageAllPage((context.applicationContext as App).mttyd) { all = false }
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
        UiGroup(footer = "Tap the edit icon to reorder. The top item shows on the usage button.") {
            bars.forEachIndexed { i, b ->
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
                                contentDescription = "${b.label} ${b.value ?: "${b.percent.toInt()} %"}"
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
                                        if (i == 0) { Spacer(Modifier.width(8.dp)); UiPill("On the button", icon = Icons.Rounded.PushPin) }
                                    }
                                    Text(b.detail, style = UiTokens.footnote, color = p.secondary, softWrap = true)
                                }
                                Spacer(Modifier.width(UiTokens.gap))
                                Text(b.value ?: "${b.percent.toInt()} %", style = UiTokens.headline, color = fill, maxLines = 1, softWrap = false)
                            }
                            Spacer(Modifier.height(8.dp))
                            UiBar(b.percent / 100f, color = fill, mark = b.pace?.let { it / 100f })
                            // The pace: the used part against the part of the window that is over.
                            b.pace?.let { pace ->
                                val ahead = b.percent - pace
                                Text(
                                    when {
                                        ahead > 5 -> "${ahead.toInt()} % ahead of an even rate"
                                        ahead < -5 -> "${(-ahead).toInt()} % under an even rate"
                                        else -> "On an even rate"
                                    } + " · ${pace.toInt()} % of the time is over" + (b.runsOut?.let { " · at this rate it runs out ${forecastClock(it, tick)}" } ?: ""),
                                    Modifier.fillMaxWidth().padding(top = 4.dp), style = UiTokens.footnote, color = if (ahead > 5) p.label else p.secondary, softWrap = true,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (onSummarize != null) {
            UiGroup {
                row {
                    UiRow(
                        "Summarize & continue in new chat",
                        detail = "Starts a fresh chat with a summary of this conversation.",
                        leading = { Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(22.dp), tint = p.accent) },
                        chevron = true,
                        copy = false,
                    ) { onClose?.invoke(); onSummarize() }
                }
            }
        }
        UiGroup {
            row { UiToggleRow("Show % inside clock button", checked = showPct) { UsageClockPct.save(context, it) } }
        }
        history?.let { UsageStats(it) }
        usage?.cost?.let { cost ->
            UiGroup {
                row {
                    UiRow(
                        "Cost", icon = Icons.Rounded.Payments, detail = usage.tokens?.let { "${tokens(it)} tokens" },
                        value = if (cost >= 0.01 || cost == 0.0) "$${"%.2f".format(cost)}" else "$${"%.4f".format(cost)}",
                    )
                }
            }
        }
    }
}

/** Over a chat the usage is a [sheet]: the chat stays under it. Over the terminal it is a page of its own window. */
@Composable
private fun UsageFrame(sheet: Boolean, title: String, subtitle: String?, onBack: (() -> Unit)?, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    if (!sheet) { UiPage(title, subtitle = subtitle, onBack = onBack, actions = actions, content = content); return }
    val p = uiPaletteOf()
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.gap).padding(bottom = UiTokens.margin)) {
        Row(Modifier.fillMaxWidth().padding(start = UiTokens.gap, bottom = UiTokens.gap), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, Modifier.semantics { heading() }, style = UiTokens.title2, color = p.label)
                subtitle?.let { Text(it, style = UiTokens.footnote, color = p.secondary, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
            }
            actions()
        }
        content()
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
    if (c.expiresAt > now) return null
    return (c.coldTokens ?: usage.context?.used)?.takeIf { it >= BIG_CHAT_TOKENS }
}

/** Asks before a send to a large chat whose prompt cache expired: start a fresh chat, or resume at the full input rate. */
@Composable
internal fun ColdCacheDialog(context: Long, onFresh: () -> Unit, onResume: () -> Unit, onDismiss: () -> Unit) {
    UiAlert(
        onDismiss = onDismiss,
        title = { Text("This chat went idle") },
        text = { Text("It is long (~${tokens(context)} tokens), so the next message uses more of your plan than usual.", softWrap = true) },
        confirm = { UiAlertButton("Go On Here", main = true, onClick = onResume) },
        dismiss = { UiAlertButton("Start a New Chat", onClick = onFresh) },
    )
}

/** The icon of a usage bar, by its key. */
internal fun usageIcon(key: String): ImageVector = when {
    key == "5h" -> Icons.Rounded.Schedule
    key == "7d" -> Icons.Rounded.CalendarMonth
    key.startsWith("w:") -> Icons.Rounded.Event
    key == "context" -> Icons.Rounded.DataUsage
    key == "cache" -> Icons.Rounded.Bolt
    else -> Icons.Rounded.Memory
}

/** The days of usage history that the Usage page asks for: 8 weeks, for the week chart. The day chart shows the last 14. */
const val USAGE_HISTORY_DAYS = 56
private const val CHART_DAYS = 14
private const val TOP_ROWS = 5

/** The height of a bar chart of the usage history. */
private val ChartHeight = 96.dp

/**
 * The usage of all chats: new tokens by day and by week, the busiest hours, the cache share, and the totals by agent, model
 * and folder. A tap on a bar shows its numbers. One series in each chart, so one color and no legend; rows give the numbers.
 */
@Composable
internal fun UsageStats(h: UsageHistory) {
    val p = uiPaletteOf()
    val days = h.days.takeLast(CHART_DAYS)
    if (h.days.none { d -> d.agents.values.any { it.fresh > 0 } }) return
    val dayLabel = { day: String -> runCatching { java.time.LocalDate.parse(day).let { "${it.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US)} ${it.dayOfMonth}" } }.getOrDefault(day) }
    val sum = { list: Collection<UsageTotals> -> UsageTotals(list.sumOf { it.input }, list.sumOf { it.output }, list.sumOf { it.cacheRead }, list.sumOf { it.cacheWrite }, list.sumOf { it.cost }, list.sumOf { it.turns }) }
    UiGroup(header = "Last $CHART_DAYS Days", footer = "New tokens: input, output and cache writes.") {
        row {
            val fresh = days.map { d -> d.agents.values.sumOf { it.fresh } }
            BarChart(fresh, days.map { dayLabel(it.day) }) { i ->
                val d = days[i]
                "${dayLabel(d.day)}: ${tokens(fresh[i])} new tokens" to "${d.agents.values.sumOf { it.turns }} replies · ${tokens(d.agents.values.sumOf { it.cacheRead })} cache reads"
            }
        }
    }
    // Weeks of 7 days, the newest last. The first week can be short when the history is.
    val weeks = h.days.reversed().chunked(7) { it.reversed() }.reversed()
    UiGroup(header = "Last ${weeks.size} Weeks") {
        row {
            val fresh = weeks.map { w -> w.sumOf { d -> d.agents.values.sumOf { it.fresh } } }
            BarChart(fresh, weeks.map { "from ${dayLabel(it.first().day)}" }) { i ->
                val w = weeks[i]
                "Week from ${dayLabel(w.first().day)}: ${tokens(fresh[i])} new tokens" to "${w.sumOf { d -> d.agents.values.sumOf { it.turns } }} replies"
            }
        }
        // The share of input that came from the cache: high is cheap and fast.
        val all = sum(h.days.flatMap { it.agents.values })
        val read = all.input + all.cacheRead + all.cacheWrite
        if (read > 0) row {
            UiRow("Cache share", icon = Icons.Rounded.Bolt, detail = "${tokens(all.cacheRead)} of ${tokens(read)} input tokens came from the cache", value = "${(100 * all.cacheRead / read)} %")
        }
    }
    if (h.hours.isNotEmpty()) UiGroup(header = "Busiest Hours") {
        row {
            val turns = (0 until 24).map { (h.hours[it.toString()]?.turns ?: 0).toLong() }
            BarChart(turns, (0 until 24).map { "%02d:00".format(it) }, pickFirst = turns.indices.maxBy { turns[it] }) { i ->
                "%02d:00 to %02d:00: ${turns[i]} replies".format(i, (i + 1) % 24) to "${tokens(h.hours[i.toString()]?.fresh ?: 0)} new tokens"
            }
        }
    }
    @Composable
    fun Totals(header: String, rows: Map<String, UsageTotals>, title: (String) -> String, detail: (String) -> String?, leading: (String) -> (@Composable () -> Unit)?) {
        if (rows.isEmpty()) return
        UiGroup(header = header) {
            rows.entries.sortedByDescending { it.value.fresh }.take(TOP_ROWS).forEach { (k, t) ->
                row {
                    UiRow(
                        title(k), copy = false,
                        detail = listOfNotNull(detail(k), "${t.turns} replies", "${tokens(t.cacheRead)} cache reads", if (t.cost > 0) "$${"%.2f".format(t.cost)}" else null).joinToString(" · "),
                        value = tokens(t.fresh), leading = leading(k),
                    )
                }
            }
        }
    }
    Totals("By Agent", h.days.flatMap { it.agents.entries }.groupBy({ it.key }, { it.value }).mapValues { sum(it.value) }, { agentLabel(it) }, { null }) { agent ->
        brandOfHarness(agent)?.takeIf { hasBrandIcon(it) }?.let { b -> { UiBadge { BrandIcon(b, p.label, 18.dp) } } }
    }
    Totals("By Model", h.models, { it }, { null }) { null }
    Totals("By Folder", h.projects, { it.trimEnd('/').substringAfterLast('/').ifEmpty { it } }, { it.replace(Regex("^/root(?=/|$)"), "~") }) { path -> { ProjectIconAt(path, UiTokens.rowIcon) } }
}

/**
 * A bar chart of [values] with a headline for the picked bar ([info]: title and detail). A tap picks a bar; the picked bar
 * has the full label color, the others are lighter. [labels] name the bars for TalkBack and the axis ends.
 */
@Composable
internal fun BarChart(values: List<Long>, labels: List<String>, pickFirst: Int = values.lastIndex, info: (Int) -> Pair<String, String>) {
    val p = uiPaletteOf()
    val top = values.maxOrNull()?.takeIf { it > 0 } ?: 1L
    var picked by remember(values) { androidx.compose.runtime.mutableIntStateOf(pickFirst) }
    Column(Modifier.padding(UiTokens.margin)) {
        val (title, detail) = info(picked)
        val fade = UiMotion.fade<Float>()
        androidx.compose.animation.AnimatedContent(title to detail, transitionSpec = { fadeIn(fade) togetherWith fadeOut(fade) }, label = "chartPick") { (t, d) ->
            Column {
                Text(t, style = UiTokens.headline, color = p.label)
                Text(d, style = UiTokens.footnote, color = p.secondary)
            }
        }
        Spacer(Modifier.height(UiTokens.gap))
        Row(Modifier.fillMaxWidth().height(ChartHeight), verticalAlignment = Alignment.Bottom) {
            values.forEachIndexed { i, v ->
                val h by androidx.compose.animation.core.animateFloatAsState((v.toFloat() / top).coerceIn(0f, 1f), UiMotion.settle(), label = "bar")
                val color by androidx.compose.animation.animateColorAsState(if (i == picked) p.label else p.label.copy(alpha = 0.35f), label = "barColor")
                Box(
                    Modifier.weight(1f).fillMaxHeight().clickable(role = Role.Button, onClickLabel = labels[i]) { picked = i }
                        .semantics { contentDescription = info(i).first },
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(
                        Modifier.padding(horizontal = 2.dp).fillMaxWidth().fillMaxHeight(maxOf(h, 0.02f))
                            .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)).background(color),
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text(labels.first(), Modifier.weight(1f), style = UiTokens.caption1, color = p.secondary)
            Text(labels.last(), style = UiTokens.caption1, color = p.secondary)
        }
    }
}
