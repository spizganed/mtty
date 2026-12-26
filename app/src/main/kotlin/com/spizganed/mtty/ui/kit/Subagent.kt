package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PendingActions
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    model?.takeIf { it.isNotBlank() }?.let(::modelName),
    effort?.takeIf { it.isNotBlank() && it != "default" },
).joinToString(" · ")

/** [subagentMeta] with no agent name, for a spot that already shows the agent mark ("Sonnet 5.5 · medium"). */
internal fun subagentModelLine(model: String?, effort: String?): String = subagentMeta(null, model, effort)

/** The task in `mtty-delegate <agent> [--option value] "task"`. */
private val DELEGATE_TASK = Regex("""^mtty-delegate\s+\S+\s+(?:--\w+(?:\s+(?!["'])\S+)?\s+)*["'](.+?)["']?$""")

/** The name of a subagent row: its role (or label, title, description); else the first line of the call; a path falls back to its folder name. */
internal fun subagentTitle(t: ChatItem.Tool): String {
    val named = listOf("role", "label", "title", "description").firstNotNullOfOrNull { k -> t.input[k]?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() } }
    // A hand-over with no --role: the task itself, not the command around it.
    val text = named ?: summary(t, null).trim().let { s -> DELEGATE_TASK.find(s)?.groupValues?.get(1)?.trim() ?: s }
    return if (text.startsWith("/")) text.trimEnd('/').substringAfterLast('/') else text
}

/** Dedicated subagent mark: the harness brand icon when known, else the helper icon. */
@Composable
internal fun SubagentMark(harness: String?, tint: androidx.compose.ui.graphics.Color, size: androidx.compose.ui.unit.Dp = 20.dp) {
    val brand = harness?.let(::brandOfHarness)?.takeIf(::hasBrandIcon)
    if (brand != null) BrandIcon(brand, tint, size)
    else Icon(UiIcons.Helper, null, Modifier.size(size), tint = tint)
}

/** One subagent used in this chat, either working or finished. */
data class SubagentEntry(val tool: ChatItem.Tool, val working: Boolean, val error: Boolean = false, val stopped: Boolean = false)

/**
 * All subagents used in this chat (native subagent tool calls plus cross-harness delegates), working first and newest first
 * within each group. Finished subagents stay in the list so the user can open them later; [SubagentEntry.working] controls
 * the active badge count and the status icon in [SubagentsDialog].
 */
internal fun sessionSubagents(items: List<ChatItem>, delegates: List<DelegateRun>): List<SubagentEntry> {
    val ended = items.mapNotNullTo(HashSet()) { (it as? ChatItem.Notice)?.tool }
    val delegateById = delegates.associateBy { it.id }
    val stopped = items.mapNotNullTo(HashSet()) { n -> (n as? ChatItem.Notice)?.takeIf { it.status == "killed" || it.status == "stopped" }?.tool }
    val tools = items.filterIsInstance<ChatItem.Tool>().filter { it.subagent }
    // A delegate call (Bash "mtty-delegate", MCP "delegate") learns its run id only from the result marker, which comes when the
    // run ends. While it runs, the call and its run are one subagent: pair each unlinked call with the oldest run of the same
    // harness that the other calls have not claimed and that started after the call. Else the run shows twice (the call with the
    // model of its command line, the run with the model that it reports).
    val seen = tools.mapNotNullTo(HashSet()) { it.delegateId }
    val paired = HashMap<String, DelegateRun>()
    for (t in tools) {
        if (t.delegateId != null || !(t.name == "Bash" || t.name.endsWith("delegate"))) continue
        val d = delegates.filter { it.id !in seen && it.harness == t.harness && (t.ts == null || it.startedAt >= t.ts - 10_000) }.minByOrNull { it.startedAt } ?: continue
        seen += d.id
        paired[t.id] = d
    }
    val entries = ArrayList<SubagentEntry>()
    for (t0 in tools) {
        val d = t0.delegateId?.let { delegateById[it] } ?: paired[t0.id]
        // The run reports the model that it really uses ("Sonnet 5.5"); the call has only what the command line said ("sonnet").
        val t = if (d == null) t0 else t0.copy(delegateId = d.id, model = d.model ?: t0.model, effort = d.effort ?: t0.effort)
        val working = if (d != null) !d.done else subagentWorking(t, ended)
        val error = if (d != null) d.done && d.error != null else (!working && t.error)
        entries += SubagentEntry(t, working, error, stopped = if (d != null) d.error == STOPPED_BY_USER else !working && t.id in stopped)
    }
    for (d in delegates) {
        if (d.id in seen) continue
        val t = ChatItem.Tool(
            id = d.id, name = "Task", input = mapOf("description" to d.role),
            result = if (d.done) "" else null, error = d.done && d.error != null,
            subagent = true, running = !d.done, harness = d.harness, model = d.model, effort = d.effort, delegateId = d.id,
        )
        entries += SubagentEntry(t, working = !d.done, error = d.done && d.error != null)
    }
    val working = entries.filter { it.working }.asReversed()
    val finished = entries.filterNot { it.working }.asReversed()
    return working + finished
}

/** The helpers of the chat on screen, by tool id, and the agent that hands work over. */
class Helpers(val from: String?, list: List<SubagentEntry>) {
    val byTool = list.associateBy { it.tool.id }
}

val LocalHelpers = androidx.compose.runtime.staticCompositionLocalOf { Helpers(null, emptyList()) }

/** Opens the page of a helper. The screen holds the page, not the card: a card that scrolls off the list must not close it. */
internal val LocalOpenHelper = androidx.compose.runtime.staticCompositionLocalOf<(ChatItem.Tool) -> Unit> { {} }

/** The error that mttyd writes into a delegate that the user stopped (`stop_delegate`). */
private const val STOPPED_BY_USER = "Stopped by user"

internal fun helperStatus(e: SubagentEntry) = if (e.stopped) ChatStatus.Idle else if (e.working) ChatStatus.Working else if (e.error) ChatStatus.Failed else ChatStatus.Done

/** The first line of what a helper answered, without the marker line of `mtty-delegate` and markdown signs. */
internal fun helperAnswer(result: String?): String? = result?.takeIf { !it.startsWith("Async agent launched") }?.lineSequence()?.map { it.trim().trimStart('#', '*', '-', '>', ' ').replace("**", "").replace("`", "") }
    ?.firstOrNull { it.isNotEmpty() && !it.startsWith("[mtty-delegate:") }

/**
 * Work that the agent handed to a helper, as a card and not a tool row: the mark of the agent, an arrow, the mark of the helper in its
 * status ring, the task, and what it does or answered. A tap opens the work of the helper as a chat ([SubagentScreen]).
 */
@Composable
internal fun HandOverCard(item: ChatItem.Tool) {
    val p = uiPaletteOf()
    val helpers = LocalHelpers.current
    val entry = helpers.byTool[item.id] ?: SubagentEntry(item, subagentWorking(item, emptySet()), item.error)
    val t = entry.tool
    val status = helperStatus(entry)
    val openHelper = LocalOpenHelper.current
    val shape = RoundedCornerShape(UiTokens.groupRadius)
    val who = t.harness?.let(::harnessLabel) ?: "Helper"
    Row(
        Modifier.pressScale(UiMotion.PRESS_CARD).fillMaxWidth(LocalCardWidth.current).clip(shape).background(p.group).border(1.dp, p.edge, shape)
            .clickable(role = Role.Button, onClickLabel = "Open the work of $who") { openHelper(t) }.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            helpers.from?.let { SubagentMark(it, p.secondary, 18.dp) }
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(14.dp), tint = p.secondary)
            StatusRing(status, 34.dp) { SubagentMark(t.harness, p.label, 18.dp) }
        }
        Column(Modifier.weight(1f)) {
            Text(subagentTitle(t).ifBlank { who }, style = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row {
                UiSwapText(if (entry.stopped) "Stopped" else if (status == ChatStatus.Failed) "Failed" else if (status == ChatStatus.Working) "Working" else "Done", UiTokens.footnote.copy(fontWeight = FontWeight.SemiBold), statusColor(status))
                Text(" · " + subagentMeta(t.harness, t.model, t.effort).ifEmpty { who }, style = UiTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!entry.working) helperAnswer(t.result)?.let { Text(it, Modifier.padding(top = 2.dp), style = UiTokens.footnote, color = p.label.copy(alpha = 0.75f), maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = p.secondary)
    }
}

/**
 * All subagents of a chat (working and finished): a small glass dialog with one row each (a tap opens it,
 * [SubagentScreen]). Each row: the state ([SubagentStatus]), the title, and the agent and model marks with model and effort.
 */
@Composable
fun SubagentsDialog(subagents: List<SubagentEntry>, onPick: (ChatItem.Tool) -> Unit, onClose: () -> Unit) {
    val p = uiPaletteOf()
    LaunchedEffect(subagents.isEmpty()) { if (subagents.isEmpty()) onClose() }
    val workingCount = subagents.count { it.working }
    val doneCount = subagents.size - workingCount
    val title = when {
        workingCount > 0 && doneCount == 0 -> if (workingCount == 1) "1 helper works" else "$workingCount helpers work"
        workingCount > 0 -> "$workingCount working, $doneCount done"
        else -> if (subagents.size == 1) "1 helper" else "${subagents.size} helpers"
    }
    UiAlert(
        onDismiss = onClose, title = { Text(title) },
        text = {
            Column {
                subagents.forEach { entry ->
                    val t = entry.tool
                    UiRow(
                        subagentTitle(t).ifBlank { "Helper" },
                        detail = subagentMeta(t.harness, t.model, t.effort).ifEmpty { null },
                        leading = { SubagentStatus(entry) },
                        chevron = true, copy = false,
                    ) { onClose(); onPick(t) }
                }
            }
        },
        confirm = { UiAlertButton("Close") { onClose() } }, dismiss = null,
    )
}

/** The state of one subagent: the working mark (amber) while it runs, a green check when done, a red X on error or stop. */
@Composable
private fun SubagentStatus(entry: SubagentEntry) {
    val p = uiPaletteOf()
    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
        when {
            entry.working -> WorkingMark(20.dp)
            entry.stopped -> Icon(Icons.Rounded.Stop, "Stopped", Modifier.size(18.dp), tint = p.secondary)
            entry.error -> Icon(Icons.Rounded.Close, "Failed", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
            else -> Icon(Icons.Rounded.Check, "Done", Modifier.size(18.dp), tint = p.green)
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
    // A screen over the chat: the shared menu button of the home hides while it shows.
    val mttyd = LocalMttyd.current ?: return
    val answer by mttyd.subagent.collectAsState()
    val session by mttyd.wanted.collectAsState()
    val queryId = tool.delegateId ?: tool.id
    val steps = answer?.takeIf { (it.tool == queryId || it.tool == tool.id) && (it.session == null || it.session == session) }
    LaunchedEffect(queryId, session) { mttyd.subagent.value = null }
    // Only while the screen is in front. A helper that ended has no new steps.
    com.spizganed.mtty.ui.settings.PollWhileResumed(queryId, session, everyMs = SUBAGENT_POLL_MS) {
        val now = mttyd.subagent.value
        if (!(now != null && (now.tool == queryId || now.tool == tool.id) && (now.session == null || now.session == session) && now.found && now.done)) mttyd.askSubagent(queryId, session)
    }
    FadeDialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false), page = true) { close ->
        val p = uiPaletteOf()
        val count = steps?.items?.count { it is ChatItem.Tool } ?: 0
        val words = if (count == 1) "1 step" else "$count steps"
        val state = when {
            steps == null -> "Loading"
            !steps.found -> null
            !steps.done -> "Working · $words"
            else -> words
        }
        val harness = steps?.harness ?: tool.harness
        val model = steps?.model ?: steps?.stats?.model ?: tool.model
        val effort = steps?.effort ?: tool.effort
        val meta = subagentModelLine(model, effort)
        // Compact tool steps group the calls of the subagent as in the chat.
        val all = steps?.items.orEmpty()
        val subPrefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)
        val subCollapseThinking = rememberPref(subPrefs, COLLAPSE_THINKING) { it.getBoolean(COLLAPSE_THINKING, false) }
        val runs = remember(all, AppTheme.toolSteps, subCollapseThinking) { toolRuns(all, AppTheme.toolSteps == ToolSteps.Compact, subCollapseThinking) }
        val rows = remember(all, runs) { withoutRunMembers(all, runs) }
        val list = rememberLazyListState()
        // New rows pull the list down only for a reader who is at its end.
        var follow by remember { mutableStateOf(true) }
        LaunchedEffect(list) { androidx.compose.runtime.snapshotFlow { list.isScrollInProgress }.collect { moving -> if (!moving) follow = !list.canScrollForward } }
        LaunchedEffect(rows.size) { if (rows.isNotEmpty() && follow) list.animateScrollToItem(rows.size) }
        val density = androidx.compose.ui.platform.LocalDensity.current
        var topBar by remember { mutableStateOf(104.dp) }
        var foot by remember { mutableStateOf(0.dp) }
        var details by remember { mutableStateOf(false) }
        var shellsOpen by remember { mutableStateOf(false) }
        val subBusy = steps != null && steps.found && !steps.done
        val subSession = remember(queryId, harness, subBusy, all) {
            val bgIds = if (subBusy) all.filterIsInstance<ChatItem.Tool>().filter { toolRunning(it) && it.input["run_in_background"] == "true" }.map { it.id } else emptyList()
            Session(name = queryId, path = "", window = harness ?: "", title = "", busy = subBusy, mode = null, prompt = null, login = null, shellTools = bgIds)
        }
        var longTick by remember(queryId) { mutableIntStateOf(0) }
        LaunchedEffect(all, subSession, longTick) {
            val due = nextLongToolAt(all, subSession) ?: return@LaunchedEffect
            val wait = (due - System.currentTimeMillis()).coerceAtLeast(50L)
            delay(wait)
            longTick++
        }
        val shells = remember(all, subSession, longTick) { backgroundTasks(all, subSession) }
        val pillShape = Corners.pill
        val pillBorder = p.separator
        // A helper of this helper opens over this page.
        var child by remember { mutableStateOf<ChatItem.Tool?>(null) }
        val openChild = remember { { t: ChatItem.Tool -> child = t } }
        child?.let { SubagentScreen(it) { child = null } }
        androidx.compose.runtime.CompositionLocalProvider(LocalCardWidth provides 1f, LocalOpenHelper provides openChild) {
        Box(Modifier.fillMaxSize().background(p.content)) {
            LazyColumn(
                Modifier.fillMaxSize(), list,
                contentPadding = PaddingValues(start = UiTokens.margin, end = UiTokens.margin, top = topBar + UiTokens.gap, bottom = UiTokens.margin + foot),
                verticalArrangement = Arrangement.spacedBy(UiTokens.gap),
            ) {
                item(key = "numbers") { UiReveal(details && steps?.stats != null) { steps?.stats?.let { Box(Modifier.padding(start = UiTokens.margin)) { SubagentStatsLine(it, steps.done, p.secondary) } } } }
                when {
                    steps == null -> item(key = "loading") { Box(uiItem().fillMaxWidth(), contentAlignment = Alignment.Center) { WorkingSpinner() } }
                    !steps.found -> item(key = "none") { Box(uiItem()) { UiNote("No steps yet. They show once the helper starts.") } }
                    rows.isEmpty() -> item(key = "empty") { Box(uiItem()) { UiNote("The helper has no steps yet.") } }
                    else -> items(rows, key = { it.key }) { item ->
                        Box(uiItem()) {
                            ChatTextScale { runs[item.key]?.let { UiToolRun(it, p) } ?: UiChatItem(item, p, mttyd) }
                        }
                    }
                }
                if (steps != null && steps.found && !steps.done) item(key = "working") {
                    Row(uiItem().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WorkingMark(18.dp)
                        Text("Working…", style = UiTokens.footnote, color = p.secondary)
                    }
                }
            }
            // The scroll edge effect under the bar, as in the chat.
            Box(Modifier.fillMaxWidth().height(topBar + UiTokens.gap).align(Alignment.TopCenter).background(Brush.verticalGradient(listOf(p.content.copy(alpha = 0.92f), p.content.copy(alpha = 0.92f), p.content.copy(alpha = 0f)))))
            // The top bar of the chat that started it: the same capsule (UiSessionTop), back on the leading side.
            // Shows one agent CLI brand mark, then model and effort, in the subtitle. Tap capsule for full numbers.
            UiSessionTop(
                title = steps?.title?.takeIf { steps.found } ?: summary(tool, null).ifBlank { "Helper" },
                sub = listOfNotNull(meta.ifEmpty { null }, state).joinToString(" · "),
                subColor = p.secondary,
                brand = harness?.let(::brandOfHarness),
                titleLabel = "Numbers of this helper", onTitle = { details = !details },
                tabs = emptyList(), current = null, onTab = null,
                modifier = Modifier.onSizeChanged { topBar = with(density) { it.height.toDp() } }.statusBarsPadding(),
            ) {
                // A delegate by its run id. A subagent of Claude Code itself by the call that started it (mttyd: stop_task).
                val stopId = steps?.delegateId ?: tool.delegateId ?: tool.id.takeIf { tool.harness == null || brandOfHarness(tool.harness) == "claudecode" }
                if (stopId != null && steps?.done == false) {
                    UiIconButton(Icons.Rounded.Stop, "Stop this helper", { mttyd.stopSubagent(stopId) }, tint = MaterialTheme.colorScheme.error)
                }
            }
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().onSizeChanged { foot = with(density) { it.height.toDp() } }.imePadding().navigationBarsPadding().padding(horizontal = UiTokens.margin, vertical = UiTokens.gap), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
            UiReveal(shells.isNotEmpty()) {
                Row(Modifier.animateContentSize(UiMotion.settle()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (shells.isNotEmpty()) Row(
                        Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.chip).clip(pillShape).background(p.group, pillShape).border(1.dp, pillBorder, pillShape)
                            .clickable(role = Role.Button, onClickLabel = "Show the background tasks") { shellsOpen = true }.padding(horizontal = Space.md),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        val kinds = shells.map { taskIcon(it) }.distinct()
                        Icon(kinds.singleOrNull() ?: Icons.Rounded.PendingActions, null, Modifier.size(16.dp), tint = p.label)
                        val countLabel = if (shells.all { isMonitorTool(it) }) "${shells.size} monitors" else "${shells.size} tasks"
                        Text(if (shells.size == 1) taskTitle(shells.first()).take(SESSION_TAB_MAX) else countLabel, style = UiTokens.footnote, color = p.label, maxLines = 1)
                        if (shells.size == 1) UiTaskClock(shells.first(), p)
                    }
                }
            }
            // Only who can hear it: a delegate, or a subagent of Claude Code.
            val to = steps?.delegateId ?: tool.delegateId
            UiReveal(subBusy && (to != null || harness == null || brandOfHarness(harness) == "claudecode")) {
                HelperBox { mttyd.sayToHelper(to, subagentTitle(tool).ifBlank { steps?.title.orEmpty() }, it) }
            }
            }
            UiSheet(shellsOpen, onDismiss = { shellsOpen = false }) { UiShells(shells) }
        }
        }
    }
}

/** Ours: how long the message box of a helper says that a message went. */
private const val SENT_MS = 12_000L

/** The message box of a helper that works: one line, one button. */
@Composable
private fun HelperBox(onSend: (String) -> Unit) {
    val p = uiPaletteOf()
    var text by remember { mutableStateOf("") }
    // It shows in the steps only once the helper reads it: until then this line says that it went.
    var sent by remember { mutableStateOf(0) }
    LaunchedEffect(sent) { if (sent > 0) { delay(SENT_MS); sent = 0 } }
    UiReveal(sent > 0) { Text("Sent. It reads this after the step it is on.", Modifier.padding(horizontal = UiTokens.gap), style = UiTokens.footnote, color = p.secondary) }
    Row(Modifier.fillMaxWidth().glass(RoundedCornerShape(UiTokens.composerRadius)).padding(COMPOSER_PAD), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        Box(Modifier.weight(1f).heightIn(min = UiTokens.composerButton).padding(horizontal = Space.xs), contentAlignment = Alignment.CenterStart) {
            if (text.isEmpty()) Text("Tell this helper...", style = UiTokens.body, color = p.secondary, maxLines = 1)
            androidx.compose.foundation.text.BasicTextField(
                text, { text = it }, Modifier.fillMaxWidth().semantics { contentDescription = "Message to the helper" }, maxLines = 5,
                textStyle = UiTokens.body.copy(color = p.label), cursorBrush = androidx.compose.ui.graphics.SolidColor(p.accent),
            )
        }
        val ready = text.isNotBlank()
        Box(
            Modifier.pressScale().size(UiTokens.composerButton).uiButtonSurface(Corners.pill, accent = true, enabled = ready)
                .clickable(enabled = ready, role = Role.Button) { onSend(text.trim()); text = ""; sent++ }.semantics { contentDescription = "Send" },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.ArrowUpward, null, Modifier.size(UiTokens.compactMark), tint = if (ready) p.accentText else p.secondary) }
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
        s.model?.let(::modelName), context, cache,
        s.turns.takeIf { it > 0 }?.let { "$it turns" }, s.toolCalls.takeIf { it > 0 }?.let { "$it tools" },
        run?.let { if (it >= 60) "${it / 60} min ${it % 60} s" else "$it s" },
    ).joinToString(" · ")
    if (text.isNotEmpty()) Text(text, style = UiTokens.caption1, color = color)
}
