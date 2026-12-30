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

/** What the user hid on the Usage screen (bars by [UsageBar.key], sections by [USAGE_PARTS]). In SharedPreferences "mtty". */
internal object UsageLook {
    private const val HIDDEN = "usage.hidden"
    val hidden = kotlinx.coroutines.flow.MutableStateFlow<Set<String>?>(null)
    private fun prefs(context: android.content.Context) = context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)

    fun load(context: android.content.Context) {
        if (hidden.value != null) return
        hidden.value = prefs(context).getStringSet(HIDDEN, null).orEmpty().toSet()
    }

    fun toggle(context: android.content.Context, key: String) {
        val now = hidden.value.orEmpty().let { if (key in it) it - key else it + key }
        hidden.value = now
        prefs(context).edit().putStringSet(HIDDEN, now).apply()
    }
}

/** The sections under the limits, by the key in [UsageLook.hidden]. */
internal val USAGE_PARTS = listOf("s:cost" to "Cost of this chat")

@Composable
internal fun rememberUsageHidden(): Set<String> {
    val context = androidx.compose.ui.platform.LocalContext.current
    remember { UsageLook.load(context) }
    return UsageLook.hidden.collectAsState().value.orEmpty()
}

/** The fullest limit at [GLASS_USAGE_HIGH] or above that the user did not hide. Null: none is near its end. */
internal fun highLimit(usage: Usage, now: Long, hidden: Set<String> = emptySet()): UsageBar? =
    usageBars(usage.live(now), now).filter { it.warm == null && it.percent >= GLASS_USAGE_HIGH && it.key !in hidden }.maxByOrNull { it.percent }

@Composable
internal fun rememberHighLimit(usage: Usage?): UsageBar? {
    val hidden = rememberUsageHidden()
    return remember(usage, hidden) { usage?.let { highLimit(it, System.currentTimeMillis() / 1000, hidden) } }
}

/** "5h 92%" in red at the top of a chat, only while a limit is near its end. Usage is in the menu of the title at all times. */
@Composable
internal fun UiLimitButton(usage: Usage?, onClick: () -> Unit) {
    val limit = rememberHighLimit(usage) ?: return
    Box(
        Modifier.pressScale().heightIn(min = UiTokens.hit).clip(Corners.row).clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = usageWords(limit) }.padding(horizontal = Space.xs),
        contentAlignment = Alignment.Center,
    ) {
        val name = if (limit.key.startsWith("w:")) limit.label.substringBefore(" (") else limit.key
        Text("$name ${limit.percent.toInt()}%", style = UiTokens.subhead.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = MaterialTheme.colorScheme.error, maxLines = 1)
    }
}

/** What a screen reader says for the usage tool. [limit]: the one near its end. */
internal fun usageWords(limit: UsageBar?) = limit?.let { "Usage: ${it.label} ${it.percent.toInt()}%" } ?: "Usage"

/**
 * The usage of the chat as a screen: the limits as a list with bars, then the cost and the history. The edit icon moves, hides and shows
 * each part. The context is under the title of the chat ([contextWords]), the RAM on the page Servers.
 */
@Composable
fun UiUsage(usage: Usage?, window: String? = null, onClose: (() -> Unit)? = null, sheet: Boolean = false) {
    val p = uiPaletteOf()
    // The structure (which bars, their order) does not change with the clock: the 1 s tick lives in [UsageLive].
    val now = System.currentTimeMillis() / 1000
    val context = androidx.compose.ui.platform.LocalContext.current
    val reported = usage?.let { usageBars(it, now) }.orEmpty()
    // The agent reports its limits only after a while (Claude Code: after the first answer). Until then
    // the bars it will report show at 0 with "Waiting for the agent".
    val claude = window == "claude" || window?.startsWith("claude_") == true
    val expected = buildList {
        if (claude || window == "codex" || window == "antigravity") { add("5h" to "5 hours"); add("7d" to "7 days") }
    }
    val waiting = expected.filter { (k, _) -> reported.none { it.key == k } }.map { (k, label) -> UsageBar(k, label, 0f, "Waiting for the agent", "–") }
    val bars = UsageOrder.sort(reported + waiting, rememberUsageOrder())
    // Edit: the rows jiggle and a drag moves one.
    var editing by remember { androidx.compose.runtime.mutableStateOf(false) }
    val hidden = rememberUsageHidden()
    val shownBars = if (editing) bars else bars.filter { it.key !in hidden }
    // [onClose]: the terminal screen shows this screen in its own window: the back arrow closes it. In the Glass chat the arrow is the system Back.
    UsageFrame(
        sheet, "Usage",
        onBack = onClose,
    ) {
        if (bars.none { it.warm == null }) UiNote("This agent reports no limits.")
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
        if (shownBars.isNotEmpty()) UiGroup {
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
                        UsageLive(b, usage.takeIf { b !in waiting }) { b, tick ->
                            val high = b.warm == null && b.percent >= GLASS_USAGE_HIGH
                            val fill = if (high) MaterialTheme.colorScheme.error else p.label
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(if (editing) Icons.Rounded.DragHandle else usageIcon(b.key), null, Modifier.size(UiTokens.rowIcon), tint = if (editing) p.secondary else if (high) fill else p.accent)
                                Spacer(Modifier.width(UiTokens.gap))
                                Column(Modifier.weight(1f)) {
                                    Text(uiTitle(b.label), style = UiTokens.body, color = p.label, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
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
                            paceWords(b, tick)?.let { Text(it, Modifier.fillMaxWidth().padding(top = 4.dp), style = UiTokens.footnote, color = p.label, softWrap = true) }
                        }
                    }
                }
            }
        }
        if (editing) {
            UiGroup(header = "Sections") {
                USAGE_PARTS.forEach { (key, label) -> row { UiToggleRow(label, checked = key !in hidden) { UsageLook.toggle(context, key) } } }
            }
            UiButton("Done", Modifier.fillMaxWidth().padding(bottom = UiTokens.gap), prominent = true) { editing = false }
            return@UsageFrame
        }
        // The usage of every account, with no chat (UsageAllPage).
        var all by remember { androidx.compose.runtime.mutableStateOf(false) }
        var stats by remember { androidx.compose.runtime.mutableStateOf(false) }
        UiGroup {
            row { UiRow("Usage Stats", icon = Icons.Rounded.BarChart, chevron = true) { stats = true } }
            row { UiRow("All Agents and Accounts", icon = Icons.Rounded.DataUsage, chevron = true) { all = true } }
            row { UiRow("Customize", icon = UiIcons.Pen) { editing = true } }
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

/** The pace of a limit in words, with the forecast: null when the use is not ahead of an even rate, or its window is not known. */
internal fun paceWords(b: UsageBar, now: Long): String? {
    val ahead = b.percent - (b.pace ?: return null)
    return listOfNotNull(
        "${ahead.toInt()}% ahead of an even rate".takeIf { ahead > 5 },
        b.runsOut?.let { "runs out ${forecastClock(it, now)}" },
    ).joinToString(" · ").replaceFirstChar { it.uppercase() }.ifEmpty { null }
}

/** The eye of a row in Customize: it shows or hides the row on the Usage screen. */
@Composable
private fun ShowEye(label: String, on: Boolean, onClick: () -> Unit) =
    UiIconButton(if (on) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff, if (on) "Hide $label" else "Show $label", onClick, tint = if (on) null else uiPaletteOf().secondary)

/** Over a chat the usage is a dialog with no title ([sheet]): the chat stays under it. Over the terminal it is a page of its own. */
@Composable
private fun UsageFrame(sheet: Boolean, title: String, onBack: (() -> Unit)?, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    if (!sheet) { UiPage(title, onBack = onBack, content = content); return }
    Column(Modifier.fillMaxWidth(), content = content)
}

/** One Usage row body: the clock ticks here, so only the countdown, the pace and the bar recompose each second. */
@Composable
private fun UsageLive(bar: UsageBar, usage: Usage?, content: @Composable (UsageBar, Long) -> Unit) {
    val tick by rememberNow(bar.pace != null || bar.key == "cache" || bar.detail.startsWith("resets in"))
    val live = usage?.let { usageBars(it, tick) }?.firstOrNull { it.key == bar.key } ?: bar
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
    key == "5h" || key.endsWith(" 5 hours") -> UiIcons.Clock
    key == "7d" || key.endsWith(" 7 days") -> Icons.Rounded.CalendarMonth
    key.startsWith("w:") -> Icons.Rounded.Event
    else -> Icons.Rounded.Bolt
}

/** The levels that an agent puts at the end of a model id, from low to high. */
private val EFFORT_ENDS = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")
private val EFFORT_END = Regex("^(.+?)(?:-|\\s*\\()(${EFFORT_ENDS.joinToString("|")})\\)?$", RegexOption.IGNORE_CASE)

/** A model id without the effort at its end, and that effort: "gemini-4-neon-high" is "gemini-4-neon" and "high". Null: no effort in it. */
internal fun splitEffort(id: String): Pair<String, String?> {
    val m = EFFORT_END.find(id.trim()) ?: return id to null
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
