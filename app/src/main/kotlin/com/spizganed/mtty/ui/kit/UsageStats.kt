package com.spizganed.mtty.ui.kit

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.spizganed.mtty.daemon.Mttyd
import com.spizganed.mtty.daemon.UsageHistory
import com.spizganed.mtty.daemon.UsageTotals
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** The time that the statistics cover, in days. */
private val RANGES = listOf("7 Days" to 7, "30 Days" to 30, "8 Weeks" to 56)
private const val TOP_ROWS = 6

/** "$0.42", "$1,240". */
internal fun dollars(v: Double): String = when {
    v >= 1000 -> String.format(Locale.US, "$%,.0f", v)
    v > 0 && v < 0.01 -> "<$0.01"
    else -> String.format(Locale.US, "$%.2f", v)
}

/** The days in a row up to the last one with a reply. The day that runs now does not break it. */
internal fun streak(turns: List<Int>): Int = (if (turns.lastOrNull() == 0) turns.dropLast(1) else turns).takeLastWhile { it > 0 }.size

/**
 * The statistics of all chats: what the tokens would cost at the public API prices (mttyd, `prices.go`), then the days, some facts, the
 * hours, and where it went. It opens from the Usage sheet, which has only the limits.
 */
@Composable
internal fun UsageStatsPage(mttyd: Mttyd, onClose: () -> Unit) {
    val history by mttyd.usageHistory.collectAsState()
    var range by remember { mutableStateOf(RANGES[1]) }
    LaunchedEffect(range) { mttyd.send("usage-history", "days" to range.second) }
    FadeDialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false), page = true) { close ->
        UiFrame("Usage Stats", onBack = close) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin).padding(bottom = uiFoot())) {
                UiSegmented(RANGES.map { it.first }, range.first) { l -> range = RANGES.first { it.first == l } }
                Spacer(Modifier.height(UiTokens.gap))
                // Until this range has an answer, the newest one of another range stays.
                val h = history[range.second] ?: history.values.lastOrNull()
                when {
                    h == null -> UiSkeletonRows(4, "Counting the tokens")
                    h.days.all { d -> d.agents.values.all { it.turns == 0 } } -> UiNote("No chats in this time.")
                    else -> Stats(h)
                }
            }
        }
    }
}

@Composable
private fun Stats(h: UsageHistory) {
    val p = uiPaletteOf()
    val days = remember(h) { h.days.map { sumTotals(it.agents.values) } }
    val all = remember(h) { sumTotals(days) }
    Hero(all, h.days.size)
    DayChart(h)
    val read = all.input + all.cacheRead + all.cacheWrite
    val best = days.indices.maxBy { days[it].dollars * 1e6 + days[it].fresh }
    Tiles(
        listOfNotNull(
            "Replies" to "%,d".format(Locale.US, all.turns),
            "New tokens" to tokens(all.fresh),
            ("From the cache" to "${100 * all.cacheRead / read.coerceAtLeast(1)}%").takeIf { read > 0 },
            ("Saved by the cache" to dollars(all.saved)).takeIf { all.saved > 0 },
            "Biggest day" to dayName(h.days[best].day),
            "Days in a row" to "${streak(days.map { it.turns })}",
        ),
    )
    if (h.hours.isNotEmpty()) Hours(h.hours)
    Places(h)
    if (all.unpriced > 0) Text(
        "${tokens(all.unpriced)} new tokens are of models with no public price. They cost nothing here.",
        Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.gap), style = UiTokens.footnote, color = p.secondary,
    )
}

/** The one big number. */
@Composable
private fun Hero(all: UsageTotals, days: Int) {
    val p = uiPaletteOf()
    val shape = RoundedCornerShape(UiTokens.groupRadius)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(p.group).background(Brush.linearGradient(listOf(p.accent.copy(alpha = 0.26f), p.accent.copy(alpha = 0.02f))))
            .border(UiTokens.sheetBorderWidth, p.accent.copy(alpha = UiTokens.FILL), shape).padding(UiTokens.margin),
    ) {
        Text("At API prices", style = UiTokens.subhead, color = p.secondary)
        Text(dollars(all.dollars), style = UiTokens.title2.atSize(44f), color = p.accentText, maxLines = 1)
        Text("${dollars(all.dollars / days)} a day. Your plan does not bill this.", style = UiTokens.footnote, color = p.secondary)
    }
    Spacer(Modifier.height(UiTokens.gap))
}

private fun dayName(day: String) = runCatching { LocalDate.parse(day).let { "${it.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} ${it.dayOfMonth} ${it.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)}" } }.getOrDefault(day)

/** The colour of an agent in a chart. A white or black mark takes the grey of the text, so it shows on every ground. */
@Composable
private fun agentInk(harness: String): Color {
    val c = brandOfHarness(harness)?.let { Brands.color(it) }?.let { Color(it) }
    return if (c == null || c.luminance() > 0.8f || c.luminance() < 0.02f) uiPaletteOf().secondary else c
}

/** One bar for each day, in the colours of the agents. A tap or a drag over it picks a day. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DayChart(h: UsageHistory) {
    val p = uiPaletteOf()
    var what by remember { mutableStateOf("Cost") }
    var picked by remember(h.days.size) { mutableIntStateOf(h.days.lastIndex) }
    val view = LocalView.current
    val value: (UsageTotals) -> Double = when (what) { "Cost" -> { t -> t.dollars }; "Tokens" -> { t -> t.fresh.toDouble() }; else -> { t -> t.turns.toDouble() } }
    fun words(v: Double) = when (what) { "Cost" -> dollars(v); "Tokens" -> tokens(v.toLong()); else -> "${v.toInt()}" }
    // Two accounts of one agent are one colour, so they are one part of the bar.
    val byAgent = remember(h) { h.days.map { d -> d.agents.entries.groupBy({ agentLabel(it.key) }, { it }).map { (_, l) -> l.first().key to sumTotals(l.map { it.value }) } } }
    val order = remember(h, what) { byAgent.flatten().groupBy({ agentLabel(it.first) }, { it }).entries.sortedByDescending { e -> e.value.sumOf { value(it.second) } }.map { it.key } }
    val inks = byAgent.flatten().map { it.first }.distinctBy { agentLabel(it) }.associate { agentLabel(it) to agentInk(it) }
    val top = byAgent.maxOf { d -> d.sumOf { value(it.second) } }.takeIf { it > 0 } ?: 1.0
    val grow = remember { Animatable(0f) }
    val spec = UiMotion.settle<Float>()
    LaunchedEffect(h.days.size, what) { grow.snapTo(0f); grow.animateTo(1f, spec) }
    val day = byAgent[picked]
    UiGroup {
        row {
            Column(Modifier.padding(UiTokens.margin)) {
                UiSegmented(listOf("Cost", "Tokens", "Replies"), what) { what = it }
                Row(Modifier.fillMaxWidth().padding(top = UiTokens.gap), verticalAlignment = Alignment.Bottom) {
                    Text(words(day.sumOf { value(it.second) }), Modifier.weight(1f), style = UiTokens.title2, color = p.label)
                    Text(dayName(h.days[picked].day), style = UiTokens.subhead, color = p.secondary)
                }
                FlowRow(Modifier.fillMaxWidth().padding(top = Space.xs).heightIn(min = 20.dp), horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                    day.filter { value(it.second) > 0 }.sortedByDescending { value(it.second) }.forEach { (k, t) ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                            Box(Modifier.size(Space.sm).clip(Corners.pill).background(inks.getValue(agentLabel(k))))
                            Text("${agentLabel(k)} ${words(value(t))}", style = UiTokens.caption1, color = p.secondary)
                        }
                    }
                }
                val n = h.days.size
                fun pick(x: Float, width: Int) {
                    val i = (x / width * n).toInt().coerceIn(0, n - 1)
                    if (i != picked) { picked = i; view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                }
                Canvas(
                    Modifier.fillMaxWidth().padding(top = Space.sm).height(132.dp)
                        .pointerInput(n) { detectTapGestures { pick(it.x, size.width) } }
                        .pointerInput(n) { detectHorizontalDragGestures { c, _ -> c.consume(); pick(c.position.x, size.width) } }
                        .semantics { contentDescription = "${dayName(h.days[picked].day)}: ${words(day.sumOf { value(it.second) })}" },
                ) {
                    val step = size.width / n
                    val w = (step * 0.72f).coerceAtMost(28.dp.toPx())
                    val gap = 1.dp.toPx()
                    byAgent.forEachIndexed { i, list ->
                        val x = i * step + (step - w) / 2
                        val dim = if (i == picked) 1f else 0.5f
                        var y = size.height
                        // The days grow one after the other, from the left.
                        val up = ((grow.value * 1.6f) - 0.6f * i / n).coerceIn(0f, 1.1f)
                        order.forEach { name ->
                            val t = list.firstOrNull { agentLabel(it.first) == name } ?: return@forEach
                            val part = (value(t.second) / top).toFloat() * (size.height - 4.dp.toPx()) * up
                            if (part < 0.5f) return@forEach
                            y -= part
                            drawRoundRect(inks.getValue(name).copy(alpha = dim), Offset(x, y), Size(w, (part - gap).coerceAtLeast(gap)), CornerRadius(minOf(w / 3, 3.dp.toPx())))
                        }
                        if (y == size.height) drawRoundRect(p.separator, Offset(x, size.height - 2 * gap), Size(w, 2 * gap), CornerRadius(gap))
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = Space.xs)) {
                    Text(dayName(h.days.first().day), Modifier.weight(1f), style = UiTokens.caption1, color = p.secondary)
                    Text("Today", style = UiTokens.caption1, color = p.secondary)
                }
            }
        }
    }
}


/** Facts, two in a row. */
@Composable
private fun Tiles(facts: List<Pair<String, String>>) {
    val p = uiPaletteOf()
    val shape = RoundedCornerShape(UiTokens.fieldRadius)
    Column(Modifier.padding(vertical = UiTokens.cardGap), verticalArrangement = Arrangement.spacedBy(UiTokens.cardGap)) {
        facts.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(UiTokens.cardGap)) {
                pair.forEach { (name, value) ->
                    Column(Modifier.weight(1f).clip(shape).background(p.group).border(UiTokens.sheetBorderWidth, p.edge, shape).padding(Space.md)) {
                        Text(value, style = UiTokens.title2, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(name, style = UiTokens.caption1, color = p.secondary)
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** The hours of the day: the more replies, the brighter. */
@Composable
private fun Hours(hours: Map<String, UsageTotals>) {
    val p = uiPaletteOf()
    val turns = List(24) { hours["$it"]?.turns ?: 0 }
    val top = turns.max().coerceAtLeast(1)
    val busy = turns.indexOf(turns.max())
    UiGroup {
        row {
            Column(Modifier.padding(UiTokens.margin).semantics(mergeDescendants = true) {}) {
                Row(Modifier.fillMaxWidth()) {
                    Text("When you work", Modifier.weight(1f), style = UiTokens.body, color = p.label)
                    Text("Most at %02d:00".format(busy), style = UiTokens.subhead, color = p.secondary)
                }
                Row(Modifier.fillMaxWidth().padding(top = UiTokens.gap), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    turns.forEach { t -> Box(Modifier.weight(1f).height(28.dp).clip(RoundedCornerShape(4.dp)).background(if (t == 0) p.separator else p.accent.copy(alpha = 0.2f + 0.8f * t / top))) }
                }
                Row(Modifier.fillMaxWidth().padding(top = Space.xs), horizontalArrangement = Arrangement.SpaceBetween) {
                    listOf("00", "06", "12", "18", "24").forEach { Text(it, style = UiTokens.caption1, color = p.secondary) }
                }
            }
        }
    }
}

/** The models, agents or folders, the most expensive first, each with its share as a bar. */
@Composable
private fun Places(h: UsageHistory) {
    val p = uiPaletteOf()
    var by by remember { mutableStateOf("Models") }
    var open by remember(by) { mutableStateOf(false) }
    val rows: List<Triple<String, UsageTotals, String?>> = remember(h, by) {
        when (by) {
            "Models" -> modelUse(h.models).map { Triple(it.name, it.total, null) }
            "Agents" -> h.days.flatMap { it.agents.entries }.groupBy { agentLabel(it.key) }.map { (name, l) -> Triple(name, sumTotals(l.map { it.value }), l.first().key) }
            else -> h.projects.map { (path, t) -> Triple(path.trimEnd('/').substringAfterLast('/').ifEmpty { path }, t, path) }
        }.sortedWith(compareByDescending<Triple<String, UsageTotals, String?>> { it.second.dollars }.thenByDescending { it.second.fresh })
    }
    // With no price at all the bars show the tokens.
    val priced = rows.any { it.second.dollars > 0 }
    val top = rows.maxOfOrNull { if (priced) it.second.dollars else it.second.fresh.toDouble() }?.takeIf { it > 0 } ?: 1.0
    Spacer(Modifier.height(UiTokens.gap))
    UiSegmented(listOf("Models", "Agents", "Folders"), by) { by = it }
    Spacer(Modifier.height(UiTokens.gap))
    UiGroup {
        rows.take(if (open) rows.size else TOP_ROWS).forEach { (name, t, key) ->
            row {
                Column(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = Space.sm)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                        if (by == "Agents") AgentMark(key, p.label, UiTokens.rowIcon)
                        if (by == "Folders") ProjectIconAt(key, UiTokens.rowIcon)
                        Column(Modifier.weight(1f)) {
                            Text(name, style = UiTokens.body, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${tokens(t.fresh)} new tokens · ${"%,d".format(Locale.US, t.turns)} replies", style = UiTokens.caption1, color = p.secondary, maxLines = 1)
                        }
                        Text(if (t.dollars > 0) dollars(t.dollars) else if (t.unpriced > 0) "No price" else "Free", style = UiTokens.body.copy(fontWeight = FontWeight.SemiBold), color = if (t.dollars > 0) p.label else p.secondary)
                    }
                    Spacer(Modifier.height(Space.sm))
                    UiBar(((if (priced) t.dollars else t.fresh.toDouble()) / top).toFloat(), color = if (by == "Agents" && key != null) agentInk(key) else p.accent)
                }
            }
        }
        if (rows.size > TOP_ROWS) row { UiActionRow(if (open) "Show Less" else "Show All ${rows.size}") { open = !open } }
    }
}
