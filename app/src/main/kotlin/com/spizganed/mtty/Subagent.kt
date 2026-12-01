package com.spizganed.mtty

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

/**
 * The subagent mark of a tool call. mttyd marks it ([field]). An old mttyd
 * ([marked] false: it sends no `caps`) does not: then the tool name says it (Claude Code Agent or Task).
 */
internal fun subagentCall(name: String, field: Boolean, marked: Boolean) = field || (!marked && (name == "Agent" || name == "Task"))

/**
 * [tool] with its result [text] and the marks of the result item: [running] (the subagent works on after the result) and
 * [subagent] (the call starts one). An old mttyd sends no marks: then the Claude Code texts say it ("Async agent launched",
 * a SendMessage that names resumedAgentId).
 */
internal fun withSubagentResult(tool: ChatItem.Tool, text: String, running: Boolean, subagent: Boolean, marked: Boolean): ChatItem.Tool {
    val resumed = !marked && tool.name == "SendMessage" && text.contains("\"resumedAgentId\"")
    return tool.copy(
        result = text,
        subagent = tool.subagent || subagent || resumed,
        running = running || (!marked && (resumed || (tool.subagent && text.startsWith("Async agent launched")))),
    )
}

/** The subagent of [tool] works now: it has no result yet, or it works on after it until a notice in [ended] names the call. */
internal fun subagentWorking(tool: ChatItem.Tool, ended: Set<String>) = tool.subagent && (tool.result == null || (tool.running && tool.id !in ended))

/** How often the steps of a working subagent are read again. */
private const val SUBAGENT_POLL_MS = 2000L

/** Short metadata line naming the agent CLI, model and effort of a subagent ("Claude Code · Sonnet 5.5 · medium"). */
internal fun subagentMeta(harness: String?, model: String?, effort: String?): String = listOfNotNull(
    harness?.takeIf { it.isNotBlank() }?.let(::harnessLabel),
    model?.takeIf { it.isNotBlank() }?.let(::subagentModelLabel),
    effort?.takeIf { it.isNotBlank() && it != "default" },
).joinToString(" · ")

/** Dedicated subagent mark: the harness brand icon when known, else the subagent icon (SmartToy). */
@Composable
internal fun SubagentMark(harness: String?, tint: androidx.compose.ui.graphics.Color, size: androidx.compose.ui.unit.Dp = 20.dp) {
    val brand = harness?.let(::brandOfHarness)?.takeIf(::hasBrandIcon)
    if (brand != null) BrandIcon(brand, tint, size)
    else Icon(Icons.Rounded.SmartToy, null, Modifier.size(size), tint = tint)
}

/**
 * The running subagents of a chat, when more than one runs: a small glass dialog with one row each (a tap opens it,
 * [SubagentScreen]). One subagent needs no list: the button opens it at once. The dialog closes when the last one ends.
 */
@Composable
fun SubagentsDialog(subagents: List<ChatItem.Tool>, onPick: (ChatItem.Tool) -> Unit, onClose: () -> Unit) {
    val p = glassPaletteOf()
    LaunchedEffect(subagents.isEmpty()) { if (subagents.isEmpty()) onClose() }
    GlassAlert(
        onDismiss = onClose, title = { Text(if (subagents.size == 1) "1 Subagent Works" else "${subagents.size} Subagents Work") },
        text = {
            Column {
                subagents.forEach { t ->
                    val detail = subagentMeta(t.harness, t.model, t.effort).ifEmpty { null }
                    GlassRow(
                        summary(t, null).ifBlank { "Subagent" },
                        detail = detail,
                        leading = { SubagentMark(t.harness, p.label, 20.dp) },
                        chevron = true, copy = false,
                    ) { onClose(); onPick(t) }
                }
            }
        },
        confirm = { GlassAlertButton("Close") { onClose() } }, dismiss = null,
    )
}

/**
 * One subagent as a chat of its own, full screen over the app: the task of the main agent as the first bubble, then the
 * replies and tool calls in the same rows as the Glass chat. It follows the newest step while the subagent works.
 * mttyd reads the steps from the subagent transcript ([Mttyd.askSubagent]), again every 2 s until it is done.
 * Back closes it.
 */
@Composable
fun SubagentScreen(tool: ChatItem.Tool, onClose: () -> Unit) {
    // A screen over the chat: the shared menu button of the home hides while it shows.
    val mttyd = LocalMttyd.current ?: return
    val answer by mttyd.subagent.collectAsState()
    val queryId = tool.delegateId ?: tool.id
    val steps = answer?.takeIf { it.tool == queryId || it.tool == tool.id }
    LaunchedEffect(queryId) {
        mttyd.subagent.value = null
        while (true) {
            mttyd.askSubagent(queryId)
            delay(SUBAGENT_POLL_MS)
            val now = mttyd.subagent.value
            if (now != null && (now.tool == queryId || now.tool == tool.id) && now.done) break
        }
    }
    FadeDialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false), page = true) { close ->
        val p = glassPaletteOf()
        val count = steps?.items?.count { it is ChatItem.Tool } ?: 0
        val words = if (count == 1) "1 step" else "$count steps"
        val state = when {
            steps == null -> "Loading"
            !steps.found -> null
            !steps.done -> "Working · $words"
            else -> "Done · $words"
        }
        val harness = steps?.harness ?: tool.harness
        val model = steps?.model ?: steps?.stats?.model ?: tool.model
        val effort = steps?.effort ?: tool.effort
        val meta = subagentMeta(harness, model, effort)
        // Compact tool steps group the calls of the subagent as in the chat.
        val all = steps?.items.orEmpty()
        val runs = remember(all, AppTheme.toolSteps) { toolRuns(all, AppTheme.toolSteps == ToolSteps.Compact) }
        val rows = remember(all, runs) { withoutRunMembers(all, runs) }
        val list = rememberLazyListState()
        LaunchedEffect(rows.size) { if (rows.isNotEmpty()) list.animateScrollToItem(rows.size) }
        val density = androidx.compose.ui.platform.LocalDensity.current
        var topBar by remember { mutableStateOf(104.dp) }
        var details by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxSize().background(p.content)) {
            LazyColumn(
                Modifier.fillMaxSize(), list,
                contentPadding = PaddingValues(start = GlassTokens.margin, end = GlassTokens.margin, top = topBar + GlassTokens.gap, bottom = GlassTokens.margin * 2),
                verticalArrangement = Arrangement.spacedBy(GlassTokens.gap),
            ) {
                item(key = "numbers") { GlassReveal(details && steps?.stats != null) { steps?.stats?.let { Box(Modifier.padding(start = GlassTokens.margin)) { SubagentStatsLine(it, steps.done, p.secondary) } } } }
                when {
                    steps == null -> item(key = "loading") { Box(glassItem().fillMaxWidth(), contentAlignment = Alignment.Center) { WorkingSpinner() } }
                    !steps.found -> item(key = "none") { Box(glassItem()) { GlassNote("No steps for this subagent yet. They show once the subagent starts.") } }
                    rows.isEmpty() -> item(key = "empty") { Box(glassItem()) { GlassNote("The subagent has no steps yet.") } }
                    else -> items(rows, key = { it.key }) { item ->
                        Box(glassItem()) {
                            ChatTextScale { runs[item.key]?.let { GlassToolRun(it, p) } ?: GlassChatItem(item, p, mttyd) }
                        }
                    }
                }
                if (steps != null && steps.found && !steps.done) item(key = "working") {
                    Row(glassItem().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WorkingSpinner(18)
                        Text("Working…", style = GlassTokens.footnote, color = p.secondary)
                    }
                }
            }
            // The scroll edge effect under the bar, as in the chat.
            Box(Modifier.fillMaxWidth().height(80.dp).align(Alignment.TopCenter).background(Brush.verticalGradient(listOf(p.content.copy(alpha = 0.92f), p.content.copy(alpha = 0f)))))
            // The top bar of the chat that started it: the same capsule (GlassSessionTop), back on the leading side.
            // Shows the agent CLI brand mark, model and effort in the subtitle. Tap capsule for full numbers.
            GlassSessionTop(
                title = steps?.title?.takeIf { steps.found } ?: summary(tool, null).ifBlank { "Subagent" },
                sub = listOfNotNull(meta.ifEmpty { "Subagent" }, state).joinToString(" · "),
                subColor = if (steps?.done == true && steps.found) p.green else p.secondary,
                brand = harness?.let(::brandOfHarness),
                titleLabel = "Subagent numbers", onTitle = { details = !details },
                tabs = emptyList(), current = null, onTab = null,
                modifier = Modifier.onSizeChanged { topBar = with(density) { it.height.toDp() } }.statusBarsPadding(),
                leading = { GlassIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back to the chat", close) },
            ) {
                val stopId = steps?.delegateId ?: tool.delegateId
                if (stopId != null && steps?.done != true) {
                    GlassIconButton(Icons.Rounded.Stop, "Stop subagent", { mttyd.stopSubagent(stopId) }, tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

/** One short line of the subagent numbers: model, context, the live clock of the prompt cache, turns, tool calls and run time. */
@Composable
private fun SubagentStatsLine(s: SubagentStats, done: Boolean, color: androidx.compose.ui.graphics.Color) {
    // The cache clock ticks while the subagent works. A finished subagent shows no clock: its cache does not matter any more.
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(done) { while (!done) { now = System.currentTimeMillis(); delay(1000) } }
    val cacheLeft = if (done || s.cacheAt == null) null else s.cacheAt + (if (s.cacheTtl == "1h") 3_600_000L else 300_000L) - now
    val context = if (s.contextUsed != null && s.contextWindow != null && s.contextWindow > 0) "${(s.contextUsed * 100 / s.contextWindow).coerceIn(0, 100)} % context" else null
    val cache = cacheLeft?.let { if (it > 0) "cache ${it / 60_000}:${"%02d".format(it / 1000 % 60)}" else "cache cold" }
    val run = if (s.startedAt != null && s.endedAt != null) (s.endedAt - s.startedAt) / 1000 else null
    val text = listOfNotNull(
        s.model?.let(::subagentModelLabel), context, cache,
        s.turns.takeIf { it > 0 }?.let { "$it turns" }, s.toolCalls.takeIf { it > 0 }?.let { "$it tools" },
        run?.let { if (it >= 60) "${it / 60} min ${it % 60} s" else "$it s" },
    ).joinToString(" · ")
    if (text.isNotEmpty()) Text(text, style = GlassTokens.caption1, color = color)
}

/** "claude-haiku-5-5" becomes "Haiku 5.5". An id with another shape stays as mttyd sent it. */
internal fun subagentModelLabel(id: String): String {
    val m = Regex("""^claude-([a-z]+)-(\d+)-(\d+)""").find(id) ?: return id
    return "${m.groupValues[1].replaceFirstChar { it.uppercase() }} ${m.groupValues[2]}.${m.groupValues[3]}"
}
