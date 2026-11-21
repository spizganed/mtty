package com.spizganed.meowtty

import androidx.compose.foundation.Canvas
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Ours: a limit at or above this percent shows in the error color. Color is not the only signal: the slice is near full too. */
private const val GLASS_USAGE_HIGH = 90f

/**
 * The usage button of the Glass chat: a glass circle with a dot for the first limit.
 * The circle fills like a clock: a slice from 12 o'clock, clockwise, inside a thin edge ring. 50 % fills half the circle.
 * Was: an arc with the number in it. Is: a filled slice with no number; the Usage screen has the numbers.
 */
@Composable
fun GlassUsageButton(usage: Usage?, onClick: () -> Unit) {
    val p = glassPaletteOf()
    // The clock runs while a cache bar counts down. Was: a clock fixed at the first draw, so the cache bar grew past 100 % (T-17).
    val now by rememberNow(usage?.cache != null)
    val order = rememberUsageOrder()
    // RAM is a bar too: read it only when it is the first bar.
    val memory by rememberMemory(order.firstOrNull() == "memory")
    val first = usage?.let { UsageOrder.sort(usageBars(it, now, memory), order).firstOrNull() }
    val percent = first?.percent ?: 0f
    val color = if (percent >= GLASS_USAGE_HIGH) MaterialTheme.colorScheme.error else p.label
    val fill by androidx.compose.animation.core.animateFloatAsState((percent / 100f).coerceIn(0f, 1f), GlassMotion.settle(), label = "usageFill")
    Box(
        Modifier.size(GlassTokens.hit).glass(CircleShape).clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = first?.let { "Usage: ${it.label} ${percent.toInt()} %" } ?: "Usage" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(28.dp)) {
            val edge = 1.5.dp.toPx()
            val outer = size.minDimension / 2
            drawCircle(p.separator, outer - edge / 2, style = Stroke(edge))
            val r = outer - edge * 2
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
fun GlassUsage(usage: Usage?, chat: String, localStats: Map<String, LocalStats> = emptyMap(), window: String? = null, history: List<UsageDay>? = null, onClose: (() -> Unit)? = null) {
    val p = glassPaletteOf()
    val now by rememberNow(true)
    val context = androidx.compose.ui.platform.LocalContext.current
    val memory by rememberMemory(true)
    // RAM shows also before the harness reports usage.
    // A context bar of "0 of 0" (no report yet) counts as not reported.
    val reported = (usage?.let { usageBars(it, now, memory) } ?: usageBars(Usage.EMPTY, now, memory).filter { it.key == "memory" })
        .filter { it.key != "context" || usage?.context != null }
    // The agent reports its limits and its context only after a while (Claude Code: after the first answer). Until then
    // the bars it will report show at 0 with "Waiting for the agent". Was: no bars, then they popped in.
    val claude = window == "claude" || window?.startsWith("claude_") == true
    val expected = buildList {
        if (claude || window == "codex") { add("5h" to "5 hours"); add("7d" to "7 days") }
        // OpenCode reports no context: its bar waits only until the first report.
        if (window != null && window != "shell" && (usage == null || claude || window == "codex")) add("context" to "Context")
    }
    val waiting = expected.filter { (k, _) -> reported.none { it.key == k } }.map { (k, label) -> UsageBar(k, label, 0f, "Waiting for the agent", "–") }
    val bars = UsageOrder.sort(reported + waiting, rememberUsageOrder())
    // [onClose]: the terminal screen shows this screen in its own window, so it has a close button. The Glass chat closes it with Back.
    GlassPage(
        "Usage", subtitle = listOfNotNull(chat, usage?.model).joinToString(" · "),
        actions = onClose?.let { close -> { GlassIconButton(Icons.Rounded.Close, "Close", close) } },
    ) {
        if (bars.none { it.key != "memory" }) GlassNote("This agent reports no usage.")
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
                                } + " · ${pace.toInt()} % of the time is over",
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
        history?.let { UsageHistory(it) }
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

/** The days of usage history that the Usage page asks for. */
const val USAGE_HISTORY_DAYS = 14

/**
 * The usage of all chats in the last days: one bar for each day (the new tokens), a tap on a bar shows that day, and one row for
 * each agent with its totals. One series, so one color and no legend; the rows give the numbers as text.
 */
@Composable
private fun UsageHistory(days: List<UsageDay>) {
    val p = glassPaletteOf()
    val fresh = days.map { d -> d.agents.values.sumOf { it.fresh } }
    val top = fresh.maxOrNull()?.takeIf { it > 0 } ?: return
    var picked by remember(days) { androidx.compose.runtime.mutableIntStateOf(days.lastIndex) }
    val label = { day: String -> runCatching { java.time.LocalDate.parse(day).let { "${it.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US)} ${it.dayOfMonth}" } }.getOrDefault(day) }
    GlassGroup(header = "Last ${days.size} Days", footer = "New tokens: input, output and cache writes. Cache reads cost much less and show apart. A cost shows only where the agent records it.") {
        row {
            Column(Modifier.padding(GlassTokens.margin)) {
                val d = days[picked]
                val turns = d.agents.values.sumOf { it.turns }
                Text("${label(d.day)}: ${tokens(fresh[picked])} new tokens", style = GlassTokens.headline, color = p.label)
                Text("$turns replies · ${tokens(d.agents.values.sumOf { it.cacheRead })} cache reads", style = GlassTokens.footnote, color = p.secondary)
                Spacer(Modifier.height(GlassTokens.gap))
                Row(Modifier.fillMaxWidth().height(96.dp), verticalAlignment = Alignment.Bottom) {
                    days.forEachIndexed { i, _ ->
                        val h = (fresh[i].toFloat() / top).coerceIn(0f, 1f)
                        Box(
                            Modifier.weight(1f).fillMaxHeight().clickable(role = Role.Button, onClickLabel = label(days[i].day)) { picked = i }
                                .semantics { contentDescription = "${label(days[i].day)}: ${tokens(fresh[i])} new tokens" },
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            Box(
                                Modifier.padding(horizontal = 2.dp).fillMaxWidth().fillMaxHeight(maxOf(h, 0.02f))
                                    .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                                    .background(if (i == picked) p.label else p.label.copy(alpha = 0.35f)),
                            )
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Text(label(days.first().day), Modifier.weight(1f), style = GlassTokens.caption1, color = p.secondary)
                    Text(label(days.last().day), style = GlassTokens.caption1, color = p.secondary)
                }
            }
        }
        // The totals of each agent over these days, the busiest first.
        days.flatMap { it.agents.entries }.groupBy({ it.key }, { it.value })
            .mapValues { (_, v) -> UsageTotals(v.sumOf { it.input }, v.sumOf { it.output }, v.sumOf { it.cacheRead }, v.sumOf { it.cacheWrite }, v.sumOf { it.cost }, v.sumOf { it.turns }) }
            .entries.sortedByDescending { it.value.fresh }.forEach { (agent, t) ->
                row {
                    GlassRow(
                        agentLabel(agent), copy = false, detail = "${t.turns} replies · ${tokens(t.cacheRead)} cache reads" + if (t.cost > 0) " · $${"%.2f".format(t.cost)}" else "",
                        value = tokens(t.fresh),
                        leading = brandOfHarness(agent)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, 24.dp) } },
                    )
                }
            }
    }
}
