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
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material3.Text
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

/**
 * The running subagents of a chat, full screen over the app: one row each, a tap opens it ([SubagentScreen]). The screen
 * closes when the last one ends. Back closes it.
 */
@Composable
fun SubagentsScreen(subagents: List<ChatItem.Tool>, onPick: (ChatItem.Tool) -> Unit, onClose: () -> Unit) {
    LaunchedEffect(subagents.isEmpty()) { if (subagents.isEmpty()) onClose() }
    FadeDialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) { close ->
        val p = glassPaletteOf()
        val density = androidx.compose.ui.platform.LocalDensity.current
        var topBar by remember { mutableStateOf(104.dp) }
        Box(Modifier.fillMaxSize().background(p.content)) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = GlassTokens.margin, end = GlassTokens.margin, top = topBar + GlassTokens.gap, bottom = GlassTokens.margin * 2),
            ) {
                item(key = "list") {
                    GlassGroup {
                        subagents.forEach { t ->
                            row { GlassRow(summary(t, null).ifBlank { "Subagent" }, icon = Icons.Rounded.AccountTree, chevron = true, copy = false) { onPick(t) } }
                        }
                    }
                }
            }
            GlassSessionTop(
                title = "Subagents", sub = if (subagents.size == 1) "1 works now" else "${subagents.size} work now",
                subColor = p.secondary, brand = null, titleLabel = "Subagents", onTitle = {},
                tabs = emptyList(), current = null, onTab = null,
                modifier = Modifier.onSizeChanged { topBar = with(density) { it.height.toDp() } }.statusBarsPadding(),
                leading = { GlassIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back to the chat", close) },
            )
        }
    }
}

/**
 * One subagent as a chat of its own, full screen over the app: the task of the main agent as the first bubble, then the
 * replies and tool calls in the same rows as the Glass chat. It follows the newest step while the subagent works.
 * mttyd reads the steps from the subagent transcript ([Mttyd.askSubagent]), again every 2 s until it is done.
 * Back closes it.
 */
@Composable
fun SubagentScreen(tool: ChatItem.Tool, onClose: () -> Unit) {
    val mttyd = LocalMttyd.current ?: return
    val answer by mttyd.subagent.collectAsState()
    val steps = answer?.takeIf { it.tool == tool.id }
    LaunchedEffect(tool.id) {
        mttyd.subagent.value = null
        while (true) {
            mttyd.askSubagent(tool.id)
            delay(SUBAGENT_POLL_MS)
            val now = mttyd.subagent.value
            if (now != null && now.tool == tool.id && now.done) break
        }
    }
    FadeDialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) { close ->
        val p = glassPaletteOf()
        val count = steps?.items?.count { it is ChatItem.Tool } ?: 0
        val words = if (count == 1) "1 step" else "$count steps"
        val state = when {
            steps == null -> "Loading"
            !steps.found -> null
            !steps.done -> "Working · $words"
            else -> "Done · $words"
        }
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
                    steps == null -> item(key = "loading") { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { WorkingSpinner() } }
                    !steps.found -> item(key = "none") { GlassNote("No steps for this subagent yet. They show once the subagent starts.") }
                    rows.isEmpty() -> item(key = "empty") { GlassNote("The subagent has no steps yet.") }
                    else -> items(rows, key = { it.key }) { item ->
                        Box(Modifier.animateItem(fadeInSpec = GlassMotion.fade(Motion.SCREEN), placementSpec = GlassMotion.settle(), fadeOutSpec = GlassMotion.fade())) {
                            ChatTextScale { runs[item.key]?.let { GlassToolRun(it, p) } ?: GlassChatItem(item, p, mttyd) }
                        }
                    }
                }
                if (steps != null && steps.found && !steps.done) item(key = "working") {
                    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WorkingSpinner(18)
                        Text("Working…", style = GlassTokens.footnote, color = p.secondary)
                    }
                }
            }
            // The scroll edge effect under the bar, as in the chat.
            Box(Modifier.fillMaxWidth().height(80.dp).align(Alignment.TopCenter).background(Brush.verticalGradient(listOf(p.content.copy(alpha = 0.92f), p.content.copy(alpha = 0f)))))
            // The top bar of the chat that started it: the same capsule (GlassSessionTop), back on the leading side.
            // A tap on the capsule shows or hides the numbers of the subagent.
            GlassSessionTop(
                title = steps?.title?.takeIf { steps.found } ?: summary(tool, null).ifBlank { "Subagent" },
                sub = listOfNotNull("Subagent", state).joinToString(" · "),
                subColor = if (steps?.done == true && steps.found) p.green else p.secondary, brand = null,
                titleLabel = "Subagent numbers", onTitle = { details = !details },
                tabs = emptyList(), current = null, onTab = null,
                modifier = Modifier.onSizeChanged { topBar = with(density) { it.height.toDp() } }.statusBarsPadding(),
                leading = { GlassIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back to the chat", close) },
            )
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
