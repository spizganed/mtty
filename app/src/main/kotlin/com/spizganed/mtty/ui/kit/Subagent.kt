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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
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

/** The model and effort of a subagent ("Sonnet 5.5 · medium"). The mark beside it ([SubagentMark]) says the agent. */
internal fun subagentModelLine(model: String?, effort: String?): String = listOfNotNull(
    model?.takeIf { it.isNotBlank() }?.let(::modelName),
    effort?.takeIf { it.isNotBlank() && it != "default" },
).joinToString(" · ")

/** A subagent that Claude Code itself runs (null: its agent is not known): mtty can stop it and talk to it. */
private fun claudeRuns(harness: String?) = harness == null || harness == "openrouter" || brandOfHarness(harness) == "claudecode"

/** The task in `mtty-delegate <agent> [--option value] "task"`. */
private val DELEGATE_TASK = Regex("""^mtty-delegate\s+\S+\s+(?:--\w+(?:\s+(?!["'])\S+)?\s+)*["'](.+?)["']?$""")

/** The name of a subagent row: its role (or label, title, description); else the first line of the call; a path falls back to its folder name. */
internal fun subagentTitle(t: ChatItem.Tool): String {
    val named = listOf("role", "label", "title", "description", "prompt").firstNotNullOfOrNull { k -> t.input[k]?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() } }
    // A hand-over with no --role: the task itself, not the command around it.
    val text = named ?: summary(t, null).trim().let { s -> DELEGATE_TASK.find(s)?.groupValues?.get(1)?.trim() ?: s }
    return if (text.startsWith("/")) text.trimEnd('/').substringAfterLast('/') else text
}

/** Dedicated subagent mark: the harness brand icon when known, else the helper icon. TalkBack reads the agent name. */
@Composable
internal fun SubagentMark(harness: String?, tint: androidx.compose.ui.graphics.Color, size: androidx.compose.ui.unit.Dp = 20.dp) {
    val brand = harness?.let(::brandOfHarness)?.takeIf(::hasBrandIcon)
    val name = harness?.let(::harnessLabel) ?: "Subagent"
    Box(Modifier.semantics { contentDescription = name }) {
        if (brand != null) BrandIcon(brand, tint, size)
        else Icon(UiIcons.Helper, null, Modifier.size(size), tint = tint)
    }
}

/** One subagent used in this chat, either working or finished. */
/** [gone]: a delegate whose run mttyd no longer has, so there is no page to open. [took]: its run time in ms, once it ended and when it is known. [waiting]: paused while waiting for a background job it started. */
data class SubagentEntry(val tool: ChatItem.Tool, val working: Boolean, val error: Boolean = false, val stopped: Boolean = false, val gone: Boolean = false, val took: Long? = null, val waiting: Boolean = false)

/**
 * All subagents used in this chat (native subagent tool calls plus cross-harness delegates), working first and newest first
 * within each group. Finished subagents stay in the list so the user can open them later; [SubagentEntry.working] controls
 * the active badge count and the status icon in [SubagentsDialog]. [own]: the agent of the chat, which runs its native subagents.
 * [waitingTools]: tool call ids of subagents currently waiting for a background job. [runningTools]: tool call ids of subagents currently running a turn.
 */
internal fun sessionSubagents(
    items: List<ChatItem>,
    delegates: List<DelegateRun>,
    own: String? = null,
    waitingTools: Set<String> = emptySet(),
    runningTools: Set<String> = emptySet(),
): List<SubagentEntry> {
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
        val t = if (d == null) t0.copy(harness = t0.harness ?: own) else t0.copy(delegateId = d.id, model = d.model ?: t0.model, effort = d.effort ?: t0.effort)
        val waiting = d == null && t.id in waitingTools
        val working = if (d != null) !d.done else waiting || t.id in runningTools || subagentWorking(t, ended)
        val error = if (d != null) d.done && d.error != null else (!working && t.error)
        entries += SubagentEntry(t, working, error, stopped = if (d != null) d.error == STOPPED_BY_USER else !working && t.id in stopped, gone = d == null && t.delegateId != null && !working,
            // The answer to the call of a background subagent only says that it started.
            took = if (d != null) d.endedAt?.minus(d.startedAt) else if (t.running || t.ts == null || working) null else t.end?.minus(t.ts),
            waiting = waiting)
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
class Helpers(val from: String?, list: List<SubagentEntry>, items: List<ChatItem> = emptyList()) {
    val byTool = list.associateBy { it.tool.id }
    val byRun = list.filter { it.tool.delegateId != null }.associateBy { it.tool.delegateId!! }
    /** The newest notice id for each tool call: an earlier interim notice of a helper that waited does not show as an end card. */
    val lastNotice: Map<String, String> = buildMap {
        for (it in items) {
            val n = it as? ChatItem.Notice ?: continue
            val t = n.tool?.takeIf { s -> s.isNotEmpty() } ?: continue
            if (!n.status.isNullOrEmpty()) put(t, n.id)
        }
    }
}

val LocalHelpers = androidx.compose.runtime.staticCompositionLocalOf { Helpers(null, emptyList()) }

/** Opens the page of a helper. The screen holds the page, not the card: a card that scrolls off the list must not close it. */
internal val LocalOpenHelper = androidx.compose.runtime.staticCompositionLocalOf<(ChatItem.Tool) -> Unit> { {} }

/** The error that mttyd writes into a delegate that the user stopped (`stop_delegate`). */
private const val STOPPED_BY_USER = "Stopped by user"

internal fun helperStatus(e: SubagentEntry) = if (e.stopped) ChatStatus.Idle else if (e.working) ChatStatus.Working else if (e.error) ChatStatus.Failed else ChatStatus.Done

/** The facts of a subagent, only what is known: "Sonnet 5.5 · medium · 18 s". */
internal fun helperLine(t: ChatItem.Tool?, took: String?) = listOfNotNull(t?.let { subagentModelLine(it.model, it.effort) }?.ifEmpty { null }, took).joinToString(" · ")

/** The grey line of a subagent in the list or on its card. */
internal fun helperDetailLine(e: SubagentEntry) = if (e.waiting) "Waiting for a job" else subagentModelLine(e.tool.model, e.tool.effort)

/**
 * Work that the agent handed to a subagent, in the look of any other step: the mark of the subagent, the task, its model, effort and time, and the state
 * mark of a step. A tap opens its work as a chat ([SubagentScreen]).
 */
@Composable
internal fun HandOverCard(item: ChatItem.Tool) {
    val entry = LocalHelpers.current.byTool[item.id] ?: SubagentEntry(item, subagentWorking(item, emptySet()), item.error)
    val t = entry.tool
    val openHelper = LocalOpenHelper.current
    val line = if (entry.waiting) "Waiting for a job" else helperLine(t, entry.took?.takeIf { it >= 1000 }?.let { runTime(it / 1000) })
    HelperCard(t.harness, subagentTitle(t), helperStatus(entry), line, if (entry.gone) null else ({ openHelper(t) }), clock = t.takeIf { entry.working && it.ts != null })
}

/**
 * The strip of a subagent, at its start ([HandOverCard]) and at its end ([HelperEndCard]): its mark, the task, and under it [line]
 * (model, effort, time). [clock]: the call that runs now. [onOpen] null: there is nothing to open.
 */
@Composable
internal fun HelperCard(harness: String?, title: String, status: ChatStatus, line: String, onOpen: (() -> Unit)?, clock: ChatItem.Tool? = null) {
    val p = uiPaletteOf()
    val who = harness?.let(::harnessLabel) ?: "Subagent"
    StepStrip(
        p, if (onOpen != null) Modifier.pressScale(UiMotion.PRESS_CARD) else Modifier,
        line = when (status) { ChatStatus.NeedsYou -> p.accent; ChatStatus.Failed -> MaterialTheme.colorScheme.error; else -> null },
    ) {
        Row(
            (if (onOpen != null) Modifier.clickable(role = Role.Button, onClickLabel = "Open $who", onClick = onOpen) else Modifier.semantics(mergeDescendants = true) {}).stepHead(),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.md),
        ) {
            SubagentMark(harness, p.label)
            Column(Modifier.weight(1f)) {
                Text(title.ifBlank { "Subagent" }, style = UiTokens.subhead.copy(fontWeight = FontWeight.Medium), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (line.isNotEmpty() || clock != null) Row {
                    if (line.isNotEmpty()) Text(if (clock != null) "$line · " else line, Modifier.weight(1f, fill = false), style = UiTokens.footnote, color = p.secondary, maxLines = if (status == ChatStatus.Failed) 2 else 1, overflow = TextOverflow.Ellipsis)
                    clock?.let { UiTaskClock(it, p) }
                }
            }
            StepMark(status == ChatStatus.Working, status == ChatStatus.Failed, p, held = status == ChatStatus.NeedsYou, stopped = status == ChatStatus.Idle)
            if (onOpen != null) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(UiTokens.toolIcon), tint = p.secondary)
        }
    }
}

/**
 * All subagents of a chat (working and finished): a small glass dialog with one row each (a tap opens it,
 * [SubagentScreen]). Each row: the state ([SubagentStatus]), the title, and the agent mark with model and effort.
 */
@Composable
fun SubagentsDialog(visible: Boolean, subagents: List<SubagentEntry>, onPick: (ChatItem.Tool) -> Unit, onClose: () -> Unit) {
    val p = uiPaletteOf()
    LaunchedEffect(subagents.isEmpty()) { if (subagents.isEmpty()) onClose() }
    if (subagents.isEmpty()) return
    val workingCount = subagents.count { it.working }
    val doneCount = subagents.size - workingCount
    val title = when {
        workingCount > 0 && doneCount == 0 -> if (workingCount == 1) "1 subagent working" else "$workingCount subagents working"
        workingCount > 0 -> "$workingCount working, $doneCount done"
        else -> if (subagents.size == 1) "1 subagent" else "${subagents.size} subagents"
    }
    UiDialog(visible, onClose, at = DialogAt.Bar) {
        Text(title, Modifier.padding(bottom = UiTokens.gap), style = UiTokens.footnote, color = p.secondary)
        UiGroup {
                subagents.forEach { entry ->
                    val t = entry.tool
                    row { UiRow(
                        subagentTitle(t).ifBlank { "Subagent" },
                        detail = helperDetailLine(entry),
                        detailMark = { SubagentMark(t.harness, p.secondary, UiTokens.detailIcon) },
                        leading = { SubagentStatus(entry) },
                        chevron = !entry.gone, copy = false,
                        onClick = if (entry.gone) null else ({ onClose(); onPick(t) }),
                    ) }
                }
        }
    }
}

/** The state of one subagent: the working mark (amber) while it runs, a green check when done, a red X on error or stop. */
@Composable
private fun SubagentStatus(entry: SubagentEntry) {
    val p = uiPaletteOf()
    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
        when {
            entry.working -> WorkingMark(20.dp)
            entry.stopped -> Icon(Icons.Rounded.Stop, "Stopped", Modifier.size(18.dp), tint = p.secondary)
            entry.error -> Icon(UiIcons.Close, "Failed", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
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
fun SubagentScreen(tool: ChatItem.Tool, onClose: () -> Unit) =
    // Its own title bar: the dialogs of the chat under it keep their place.
    androidx.compose.runtime.CompositionLocalProvider(LocalDialogSpots provides remember { DialogSpots() }) { SubagentPage(tool, onClose) }

@Composable
private fun SubagentPage(tool: ChatItem.Tool, onClose: () -> Unit) {
    // A screen over the chat: the shared menu button of the home hides while it shows.
    val mttyd = LocalMttyd.current ?: return
    val session by mttyd.wanted.collectAsState()
    val sessions by mttyd.sessions.collectAsState()
    val parentSession = sessions.firstOrNull { it.name == session }
    val waitingForJob = parentSession?.waitingHelpers?.contains(tool.id) == true
    val queryId = tool.delegateId ?: tool.id
    // The last answer for this page. The flow has room for one subagent: a page over this one brings its own answers there.
    var last by remember(queryId, session) { mutableStateOf<Subagent?>(null) }
    LaunchedEffect(queryId, session) {
        mttyd.subagent.value = null
        mttyd.subagent.collect { if (it != null && (it.tool == queryId || it.tool == tool.id) && (it.session == null || it.session == session)) last = it }
    }
    val steps = last
    // A helper of this helper opens over this page, which then asks no more until it is in front again.
    var child by remember { mutableStateOf<ChatItem.Tool?>(null) }
    // Only while the screen is in front. A helper that ended has no new steps.
    com.spizganed.mtty.ui.settings.PollWhileResumed(queryId, session, waitingForJob, child, everyMs = SUBAGENT_POLL_MS) {
        val ended = steps?.let { it.found && it.done } == true
        if (child == null && (!ended || waitingForJob)) mttyd.askSubagent(queryId, session)
    }
    FadeDialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false), page = true) { close ->
        val p = uiPaletteOf()
        val count = steps?.items?.count { it is ChatItem.Tool } ?: 0
        val words = when (count) { 0 -> null; 1 -> "1 step"; else -> "$count steps" }
        val state = when {
            waitingForJob -> listOfNotNull("Waiting for a job", words).joinToString(" · ")
            steps == null -> "Loading"
            !steps.found -> null
            !steps.done -> listOfNotNull("Working", words).joinToString(" · ")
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
        val runs = remember(all, ChatLook.toolSteps, subCollapseThinking) { toolRuns(all, ChatLook.toolSteps == ToolSteps.Compact, subCollapseThinking) }
        val rows = remember(all, runs) { withoutRunMembers(all, runs) }
        val closeSteps = remember(rows, subCollapseThinking) { closeRows(rows, subCollapseThinking) }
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
        // Select Text of a message. There is no message box here for Quote and the rest.
        var picked by remember { mutableStateOf("") }
        var picking by remember { mutableStateOf(false) }
        val textActions = remember { ChatTextActions(pick = { picked = it; picking = true }) }
        // No side menu means a bubble: its window floats under the system's own frame, with no status bar inset (as its chat).
        val bubble = LocalSideMenu.current == null
        val subBusy = (steps != null && steps.found && !steps.done) || waitingForJob
        val ownSubShells = remember(parentSession?.subagentShells, tool.id) {
            parentSession?.subagentShells?.filter { it.parentTool == tool.id }.orEmpty()
        }
        val subSession = remember(queryId, harness, subBusy, all, ownSubShells) {
            val bgIds = if (subBusy) all.filterIsInstance<ChatItem.Tool>().filter { toolRunning(it) && it.input["run_in_background"] == "true" }.map { it.id } else emptyList()
            Session(name = queryId, path = "", window = harness ?: "", title = "", busy = subBusy, mode = null, prompt = null, login = null, shellTools = bgIds, subagentShells = ownSubShells)
        }
        var longTick by remember(queryId) { mutableIntStateOf(0) }
        LaunchedEffect(all, subSession, longTick) {
            val due = nextWakeupAt(all) ?: return@LaunchedEffect
            val wait = (due - System.currentTimeMillis()).coerceAtLeast(50L)
            delay(wait)
            longTick++
        }
        val shells = remember(all, subSession, longTick) { backgroundTasks(all, subSession) }
        val openChild = remember { { t: ChatItem.Tool -> child = t } }
        // The pictures of this page, not those of the chat under it.
        var viewing by remember { mutableStateOf<String?>(null) }
        val openImage = remember { { src: String -> viewing = src } }
        viewing?.let { src ->
            val sources = (imageSources(all) + src).distinct()
            ImageViewer(sources, sources.indexOf(src)) { viewing = null }
        }
        child?.let { SubagentScreen(it) { child = null } }
        androidx.compose.runtime.CompositionLocalProvider(LocalCardWidth provides 1f, LocalOpenHelper provides openChild, LocalOpenImage provides openImage, LocalChatText provides textActions) {
        // Landscape: the side navigation bar and the camera take the ends of the rows.
        Box(Modifier.fillMaxSize().background(p.content).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
            LazyColumn(
                Modifier.fillMaxSize(), list,
                contentPadding = PaddingValues(start = UiTokens.margin, end = UiTokens.margin, top = topBar + UiTokens.gap, bottom = UiTokens.margin + foot),
                verticalArrangement = Arrangement.spacedBy(Space.xs),
            ) {
                item(key = "numbers") { UiReveal(details && steps?.stats != null) { steps?.stats?.let { Box(Modifier.padding(start = UiTokens.margin)) { SubagentStatsLine(it, steps.done, p.secondary) } } } }
                when {
                    steps == null -> item(key = "loading") { Box(uiItem().fillMaxWidth(), contentAlignment = Alignment.Center) { WorkingSpinner() } }
                    !steps.found -> item(key = "none") { Box(uiItem()) { UiNote("No steps yet.") } }
                    rows.isEmpty() -> item(key = "empty") { Box(uiItem()) { UiNote("No steps yet.") } }
                    else -> items(rows, key = { it.key }) { item ->
                        Box(uiItem().rowGap(item.key in closeSteps)) {
                            ChatTextScale { runs[item.key]?.let { UiToolRun(it, p) } ?: UiChatItem(item, p, mttyd) }
                        }
                    }
                }
                if (subBusy) item(key = "working") {
                    Row(uiItem().rowGap().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WorkingMark(18.dp)
                        Text(if (waitingForJob) "Waiting for a job" else "Working…", style = UiTokens.footnote, color = p.secondary)
                    }
                }
            }
            val scope = rememberCoroutineScope()
            val more by remember(list) { androidx.compose.runtime.derivedStateOf { list.canScrollForward } }
            ScrollToNewest(!follow && more, foot) { follow = true; scope.launch { list.animateScrollToItem(Int.MAX_VALUE) } }
            ChatEdges(topBar, foot)
            // The top bar of the chat that started it: the same capsule (UiSessionTop), back on the leading side.
            // Agent, model and effort in the subtitle. Tap capsule for full numbers.
            // No side menu on this page: it would open behind it.
            androidx.compose.runtime.CompositionLocalProvider(LocalSideMenu provides null) { UiSessionTop(
                title = steps?.title?.takeIf { steps.found } ?: summary(tool, null).ifBlank { "Subagent" },
                sub = listOfNotNull(meta.ifEmpty { null }, state).joinToString(" · "),
                subColor = p.secondary,
                subMark = { SubagentMark(harness, p.secondary, UiTokens.detailIcon) },
                titleLabel = "Subagent stats", onTitle = { details = !details },
                tabs = emptyList(), current = null, onTab = null,
                modifier = Modifier.onSizeChanged { topBar = with(density) { it.height.toDp() } }.then(if (bubble) Modifier else Modifier.statusBarsPadding()),
                leading = { UiIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", close) },
            ) {
                // A delegate by its run id. A subagent of Claude Code itself by the call that started it (mttyd: stop_task).
                val stopId = steps?.delegateId ?: tool.delegateId ?: tool.id.takeIf { claudeRuns(tool.harness) }
                if (stopId != null && steps?.done == false) {
                    UiIconButton(Icons.Rounded.Stop, "Stop subagent", { mttyd.stopSubagent(stopId) }, tint = MaterialTheme.colorScheme.error)
                }
            } }
            RunningPill(shells, { shellsOpen = true }, Modifier.align(Alignment.TopStart).padding(top = topBar, start = UiTokens.margin))
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().onSizeChanged { foot = with(density) { it.height.toDp() } }.imePadding().navigationBarsPadding().padding(horizontal = UiTokens.margin, vertical = UiTokens.gap), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
            // Only who can hear it: a delegate, or a subagent of Claude Code.
            val to = steps?.delegateId ?: tool.delegateId
            UiReveal(subBusy && (to != null || claudeRuns(harness))) {
                HelperBox { mttyd.sayToHelper(to, subagentTitle(tool).ifBlank { steps?.title.orEmpty() }, it) }
            }
            }
            UiDialog(shellsOpen, onDismiss = { shellsOpen = false }, at = DialogAt.Bar) { UiShells(shells) }
            UiCover(picking, "Select Text", onDismiss = { picking = false }) { PickText(picked, textActions.quote) }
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
    UiReveal(sent > 0) { Text("Sent. It will read this after its current step.", Modifier.padding(horizontal = UiTokens.gap), style = UiTokens.footnote, color = p.secondary) }
    Row(Modifier.fillMaxWidth().glass().padding(COMPOSER_PAD), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        Box(Modifier.weight(1f).heightIn(min = UiTokens.composerButton).padding(horizontal = Space.xs), contentAlignment = Alignment.CenterStart) {
            if (text.isEmpty()) Text("Message subagent…", style = UiTokens.body, color = p.secondary, maxLines = 1)
            androidx.compose.foundation.text.BasicTextField(
                text, { text = it }, Modifier.fillMaxWidth().semantics { contentDescription = "Message subagent" }, maxLines = 5,
                textStyle = UiTokens.body.copy(color = p.label), cursorBrush = androidx.compose.ui.graphics.SolidColor(p.accent),
            )
        }
        val ready = text.isNotBlank()
        Box(
            Modifier.pressScale().size(UiTokens.composerButton).clip(Corners.pill)
                .clickable(enabled = ready, role = Role.Button) { onSend(text.trim()); text = ""; sent++ }.semantics { contentDescription = "Send" },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.ArrowUpward, null, Modifier.size(UiTokens.compactMark), tint = buttonInk(ButtonKind.Agent, ready)) }
    }
}

internal fun runTime(seconds: Long) = if (seconds >= 60) "${seconds / 60} min ${seconds % 60} s" else "$seconds s"

/** One short line of the subagent numbers: model, context, the live clock of the prompt cache, turns, tool calls and run time. */
@Composable
private fun SubagentStatsLine(s: SubagentStats, done: Boolean, color: androidx.compose.ui.graphics.Color) {
    // The cache clock ticks while the subagent works. A finished subagent shows no clock: its cache does not matter any more.
    val now = rememberNow(!done).value * 1000
    val cacheLeft = if (done || s.cacheAt == null) null else s.cacheAt + (if (s.cacheTtl == "1h") 3_600_000L else 300_000L) - now
    val context = if (s.contextUsed != null && s.contextWindow != null && s.contextWindow > 0) "${(s.contextUsed * 100 / s.contextWindow).coerceIn(0, 100)}% context" else null
    val cache = cacheLeft?.let { if (it > 0) "cache ${it / 60_000}:${"%02d".format(it / 1000 % 60)}" else "cache cold" }
    val run = if (s.startedAt != null && s.endedAt != null) (s.endedAt - s.startedAt) / 1000 else null
    val text = listOfNotNull(
        s.model?.let(::modelName), context, cache,
        s.turns.takeIf { it > 0 }?.let { "$it turns" }, s.toolCalls.takeIf { it > 0 }?.let { "$it tools" },
        run?.let(::runTime),
    ).joinToString(" · ")
    if (text.isNotEmpty()) Text(text, style = UiTokens.caption1, color = color)
}
