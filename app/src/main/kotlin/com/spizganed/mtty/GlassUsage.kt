package com.spizganed.mtty

import androidx.compose.foundation.Canvas
import androidx.compose.material.icons.Icons
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Ours: a limit at or above this percent shows in the error color. Color is not the only signal: the slice is near full too. */
internal const val GLASS_USAGE_HIGH = 90f

/**
 * The usage button of the Glass chat: a glass circle with a dot for the first limit.
 * The circle fills like a clock: a slice from 12 o'clock, clockwise, inside a thin edge ring. 50 % fills half the circle.
 * A filled slice with no number; the Usage screen has the numbers.
 */
@Composable
fun GlassUsageButton(usage: Usage?, onClick: () -> Unit) {
    val p = glassPaletteOf()
    // The clock runs while a cache bar counts down.
    val now by rememberNow(usage?.cache != null)
    val order = rememberUsageOrder()
    // RAM is a bar too: read it only when it can be the first bar: first in the order, or the only bar because the agent reports
    // nothing yet or no limit and no context (OpenCode). Was: an agent with no bars showed an empty grey disc.
    val memory by rememberMemory(order.firstOrNull() == "memory" || usage == null || usageBars(usage, now).isEmpty())
    // RAM needs no report of the agent: with no usage yet the button still shows it when it is first.
    val first = UsageOrder.sort(usageBars(usage ?: Usage.EMPTY, now, memory), order).firstOrNull()?.takeIf { usage != null || it.key == "memory" }
    val percent = first?.percent ?: 0f
    val color = if (percent >= GLASS_USAGE_HIGH) MaterialTheme.colorScheme.error else p.label
    val fill by androidx.compose.animation.core.animateFloatAsState((percent / 100f).coerceIn(0f, 1f), GlassMotion.settle(), label = "usageFill")
    Box(
        Modifier.pressScale().size(GlassTokens.hit).glass(CircleShape).clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = first?.let { "Usage: ${it.label} ${percent.toInt()} %" } ?: "Usage" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(28.dp)) {
            // No outline ring (the user asked): a faint full disc is the track, the pie of the use fills it.
            val r = size.minDimension / 2
            drawCircle(p.separator, r)
            val corner = androidx.compose.ui.geometry.Offset(center.x - r, center.y - r)
            if (fill > 0f) drawArc(color, -90f, 360f * fill, useCenter = true, topLeft = corner, size = androidx.compose.ui.geometry.Size(r * 2, r * 2))
        }
    }
}

/**
 * The usage of the chat as a screen: a large title, then one grouped list. Each limit is a row with its number, when it resets,
 * and a bar. The cost and the tokens follow when the harness reports them. Back is the system Back.
 */
@Composable
fun GlassUsage(usage: Usage?, chat: String, localStats: Map<String, LocalStats> = emptyMap(), window: String? = null, history: UsageHistory? = null, onClose: (() -> Unit)? = null) {
    val p = glassPaletteOf()
    val now by rememberNow(true)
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
        if (claude || window == "codex") { add("5h" to "5 hours"); add("7d" to "7 days") }
        // OpenCode reports no context: its bar waits only until the first report.
        if (window != null && window != "shell" && (usage == null || claude || window == "codex")) add("context" to "Context")
    }
    val waiting = expected.filter { (k, _) -> reported.none { it.key == k } }.map { (k, label) -> UsageBar(k, label, 0f, "Waiting for the agent", "–") }
    val bars = UsageOrder.sort(reported + waiting, rememberUsageOrder())
    // [onClose]: the terminal screen shows this screen in its own window: the back arrow closes it. In the Glass chat the arrow is the system Back.
    GlassPage(
        "Usage", subtitle = listOfNotNull(chat, usage?.model).joinToString(" · "),
        onBack = onClose,
    ) {
        // The usage of every account, with no chat (UsageAllPage): one tap from the usage of this chat.
        var all by remember { androidx.compose.runtime.mutableStateOf(false) }
        GlassGroup { row { GlassRow("All Agents and Accounts", icon = Icons.Rounded.DataUsage, chevron = true) { all = true } } }
        if (all) UsageAllPage((context.applicationContext as App).mttyd) { all = false }
        if (bars.none { it.key != "memory" }) GlassNote("This agent reports no limits.")
        // Hold a limit and drag it: the first one shows on the usage button.
        val bounds = remember { androidx.compose.runtime.mutableStateMapOf<String, androidx.compose.ui.geometry.Rect>() }
        var dragKey by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
        var drag by remember { androidx.compose.runtime.mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
        val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
        GlassGroup(footer = (if (bars.any { it.pace != null }) "The thin mark on a limit is where an even rate is now. " else "") + "Hold a limit and drag it to move it. The first limit shows on the usage button.") {
            bars.forEachIndexed { i, b ->
                row {
                    val high = b.warm == null && b.key != "memory" && b.percent >= GLASS_USAGE_HIGH
                    val fill = if (high) MaterialTheme.colorScheme.error else p.label
                    val lifted = dragKey == b.key
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight)
                            .onGloballyPositioned { bounds[b.key] = it.boundsInRoot() }
                            .zIndex(if (lifted) 1f else 0f)
                            .graphicsLayer { if (lifted) { translationY = drag.y; scaleX = 1.03f; scaleY = 1.03f } }
                            .background(if (lifted) p.separator else Color.Transparent)
                            .pointerInput(b.key, bars.map { it.key }) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); dragKey = b.key; drag = androidx.compose.ui.geometry.Offset.Zero },
                                    onDrag = { change, amount -> change.consume(); drag += amount },
                                    onDragEnd = {
                                        val from = bounds[b.key]
                                        val target = from?.let { f -> bounds.entries.firstOrNull { it.key != b.key && it.key in bars.map { x -> x.key } && it.value.contains(f.center + drag) }?.key }
                                        if (target != null) {
                                            val keys = bars.map { it.key }.toMutableList()
                                            keys.add(keys.indexOf(target), keys.removeAt(i))
                                            UsageOrder.save(context, keys)
                                        }
                                        dragKey = null; drag = androidx.compose.ui.geometry.Offset.Zero
                                    },
                                    onDragCancel = { dragKey = null; drag = androidx.compose.ui.geometry.Offset.Zero },
                                )
                            }
                            .semantics { contentDescription = "${b.label} ${b.value ?: "${b.percent.toInt()} %"}. Hold and drag to move." }
                            .padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(usageIcon(b.key), null, Modifier.size(24.dp), tint = if (high) fill else p.secondary)
                            Spacer(Modifier.width(GlassTokens.gap))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(glassTitle(b.label), style = GlassTokens.body, color = p.label)
                                    if (i == 0) { Spacer(Modifier.width(8.dp)); OnButtonPill() }
                                }
                                Text(b.detail, style = GlassTokens.footnote, color = p.secondary, maxLines = 2)
                            }
                            Text(b.value ?: "${b.percent.toInt()} %", style = GlassTokens.title2, color = fill)
                        }
                        Spacer(Modifier.height(8.dp))
                        GlassBar(b.percent / 100f, color = fill, mark = b.pace?.let { it / 100f })
                        // The pace: the used part against the part of the window that is over.
                        b.pace?.let { pace ->
                            val ahead = b.percent - pace
                            Text(
                                when {
                                    ahead > 5 -> "${ahead.toInt()} % ahead of an even rate"
                                    ahead < -5 -> "${(-ahead).toInt()} % under an even rate"
                                    else -> "On an even rate"
                                } + " · ${pace.toInt()} % of the time is over" + (b.runsOut?.let { " · at this rate it runs out ${forecastClock(it, now)}" } ?: ""),
                                Modifier.padding(top = 4.dp), style = GlassTokens.footnote, color = if (ahead > 5) p.label else p.secondary,
                            )
                        }
                    }
                }
            }
        }
        // A local model (llama-server): its speed and its RAM, while it runs.
        val stats = usage?.modelId?.let { localStats[it] } ?: localStats.values.firstOrNull()
        if (stats?.running == true) GlassGroup(header = "Local model") {
            row { GlassRow("Speed", icon = Icons.Rounded.Speed, detail = "tokens/s", value = "read ${"%.0f".format(stats.promptTps)} · write ${"%.1f".format(stats.genTps)}") }
            row { GlassRow("RAM", icon = Icons.Rounded.Memory, value = "${stats.rssMb} MB") }
        }
        history?.let { UsageStats(it) }
        usage?.cost?.let { cost ->
            GlassGroup(header = "This chat") {
                row {
                    GlassRow(
                        "Cost", icon = Icons.Rounded.Payments, detail = usage.tokens?.let { "${tokens(it)} tokens" },
                        value = if (cost >= 0.01 || cost == 0.0) "$${"%.2f".format(cost)}" else "$${"%.4f".format(cost)}",
                    )
                }
            }
        }
    }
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

/** A small capsule: this bar shows on the usage button of the chat. */
@Composable
private fun OnButtonPill() {
    val p = glassPaletteOf()
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(p.separator).padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.PushPin, null, Modifier.size(12.dp), tint = p.secondary)
        Spacer(Modifier.width(4.dp))
        Text("On the button", style = GlassTokens.caption1, color = p.secondary)
    }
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
    val p = glassPaletteOf()
    val days = h.days.takeLast(CHART_DAYS)
    if (h.days.none { d -> d.agents.values.any { it.fresh > 0 } }) return
    val dayLabel = { day: String -> runCatching { java.time.LocalDate.parse(day).let { "${it.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US)} ${it.dayOfMonth}" } }.getOrDefault(day) }
    val sum = { list: Collection<UsageTotals> -> UsageTotals(list.sumOf { it.input }, list.sumOf { it.output }, list.sumOf { it.cacheRead }, list.sumOf { it.cacheWrite }, list.sumOf { it.cost }, list.sumOf { it.turns }) }
    GlassGroup(header = "Last $CHART_DAYS Days", footer = "New tokens: input, output and cache writes. Cache reads cost much less and show apart. A cost shows only where the agent records it.") {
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
    GlassGroup(header = "Last ${weeks.size} Weeks", footer = "Usage from all chats of the last ${h.days.size} days.") {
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
            GlassRow("Cache share", icon = Icons.Rounded.Bolt, copy = false, detail = "${tokens(all.cacheRead)} of ${tokens(read)} input tokens came from the cache", value = "${(100 * all.cacheRead / read)} %")
        }
    }
    if (h.hours.isNotEmpty()) GlassGroup(header = "Busiest Hours", footer = "Replies in each hour of the day, local time.") {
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
        GlassGroup(header = header) {
            rows.entries.sortedByDescending { it.value.fresh }.take(TOP_ROWS).forEach { (k, t) ->
                row {
                    GlassRow(
                        title(k), copy = false,
                        detail = listOfNotNull(detail(k), "${t.turns} replies", "${tokens(t.cacheRead)} cache reads", if (t.cost > 0) "$${"%.2f".format(t.cost)}" else null).joinToString(" · "),
                        value = tokens(t.fresh), leading = leading(k),
                    )
                }
            }
        }
    }
    Totals("By Agent", h.days.flatMap { it.agents.entries }.groupBy({ it.key }, { it.value }).mapValues { sum(it.value) }, { agentLabel(it) }, { null }) { agent ->
        brandOfHarness(agent)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, 24.dp) } }
    }
    Totals("By Model", h.models, { it }, { null }) { null }
    Totals("By Folder", h.projects, { it.trimEnd('/').substringAfterLast('/').ifEmpty { it } }, { it.replace(Regex("^/root(?=/|$)"), "~") }) { null }
}

/**
 * A bar chart of [values] with a headline for the picked bar ([info]: title and detail). A tap picks a bar; the picked bar
 * has the full label color, the others are lighter. [labels] name the bars for TalkBack and the axis ends.
 */
@Composable
internal fun BarChart(values: List<Long>, labels: List<String>, pickFirst: Int = values.lastIndex, info: (Int) -> Pair<String, String>) {
    val p = glassPaletteOf()
    val top = values.maxOrNull()?.takeIf { it > 0 } ?: 1L
    var picked by remember(values) { androidx.compose.runtime.mutableIntStateOf(pickFirst) }
    Column(Modifier.padding(GlassTokens.margin)) {
        val (title, detail) = info(picked)
        val fade = GlassMotion.fade<Float>()
        androidx.compose.animation.AnimatedContent(title to detail, transitionSpec = { fadeIn(fade) togetherWith fadeOut(fade) }, label = "chartPick") { (t, d) ->
            Column {
                Text(t, style = GlassTokens.headline, color = p.label)
                Text(d, style = GlassTokens.footnote, color = p.secondary)
            }
        }
        Spacer(Modifier.height(GlassTokens.gap))
        Row(Modifier.fillMaxWidth().height(ChartHeight), verticalAlignment = Alignment.Bottom) {
            values.forEachIndexed { i, v ->
                val h by androidx.compose.animation.core.animateFloatAsState((v.toFloat() / top).coerceIn(0f, 1f), GlassMotion.settle(), label = "bar")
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
            Text(labels.first(), Modifier.weight(1f), style = GlassTokens.caption1, color = p.secondary)
            Text(labels.last(), style = GlassTokens.caption1, color = p.secondary)
        }
    }
}
