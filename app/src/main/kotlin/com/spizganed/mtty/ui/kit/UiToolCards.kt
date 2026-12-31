package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.height
import androidx.compose.ui.composed
import androidx.compose.foundation.layout.widthIn
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Visibility
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** A tap that opens or closes a part of the chat. It shows nothing on a touch: a scroll that starts here must not move the card. */
internal fun Modifier.foldTap(label: String, onClick: () -> Unit): Modifier = composed {
    clickable(remember { MutableInteractionSource() }, null, onClickLabel = label, role = Role.Button, onClick = onClick)
}

/** The chat rows that stand close to the row before them: a step after a step. Every other row has [UiTokens.gap] over it ([rowGap]). */
internal fun closeRows(rows: List<ChatItem>, foldThinking: Boolean): Set<String> {
    if (rows.size < 2) return emptySet()
    val out = HashSet<String>()
    for (i in 1 until rows.size) {
        if (isCloseStep(rows[i - 1], foldThinking) && isCloseStep(rows[i], foldThinking)) out.add(rows[i].key)
    }
    return out
}

internal fun closeRowsWithTail(settledClose: Set<String>, lastSettled: ChatItem?, tail: List<ChatItem>, foldThinking: Boolean): Set<String> {
    if (tail.isEmpty()) return settledClose
    var extra: HashSet<String>? = null
    var prev = lastSettled
    for (item in tail) {
        if (prev != null && isCloseStep(prev, foldThinking) && isCloseStep(item, foldThinking)) {
            (extra ?: HashSet(settledClose).also { extra = it }).add(item.key)
        }
        prev = item
    }
    return extra ?: settledClose
}

private fun isCloseStep(i: ChatItem, foldThinking: Boolean) =
    (i is ChatItem.Tool && i.name != "TodoWrite") || (foldThinking && i is ChatItem.Thinking)

/** The room over a row of a list whose rows stand [Space.xs] apart. */
internal fun Modifier.rowGap(close: Boolean = false) = if (close) this else padding(top = UiTokens.gap - Space.xs)

/**
 * The card of a step, a run, folded thinking and a subagent: a strip over the full width of the chat. [line]: the line of the box in the
 * color of the state, only for a step that failed or needs the user. [flat]: a plain row of an open run.
 */
@Composable
internal fun StepStrip(p: UiTokens.Palette, modifier: Modifier = Modifier, open: Boolean = false, flat: Boolean = false, line: Color? = null, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth()
            .then(if (flat) Modifier else Modifier.glass(Corners.row, line = line ?: p.edge))
            .animateContentSize(if (open) UiMotion.settle() else UiMotion.collapse()),
        content = content,
    )
}

/** The kind of a step, at its start: a quiet word with nothing around it. The mark at the end has the state. */
@Composable
internal fun StepTag(text: String, p: UiTokens.Palette, held: Boolean = false) =
    UiSwapText(text, UiTokens.footnote, if (held) p.accentText else p.secondary, Modifier.widthIn(max = UiTokens.stepTag))

/** The words that only say the state, which the mark at the end shows. */
private val STATE_WORDS = setOf("Running", "Ran", "Failed")

/** The head of a step: the kind, what it worked on over all the room that is left, and the facts or the clock at the end. */
@Composable
private fun StepLine(item: ChatItem.Tool, facts: List<StepFact>, p: UiTokens.Palette, held: Boolean, modifier: Modifier = Modifier) {
    val plain = ChatLook.stepWords == StepWords.Plain
    val head = remember(item, plain) { stepHead(item, plain) }
    val running = toolRunning(item)
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
        if (held) StepTag("Needs you", p, held = true)
        else if (head.tag !in STATE_WORDS || head.subject.isBlank()) StepTag(head.tag, p)
        val quiet = remember(p.secondary) { UiTokens.footnote.toSpanStyle().copy(color = p.secondary) }
        val subject = remember(head, quiet) {
            androidx.compose.ui.text.buildAnnotatedString {
                append(head.subject)
                if (head.more.isNotEmpty()) { pushStyle(quiet); append("  ${head.more}") }
            }
        }
        Text(subject, Modifier.weight(1f), style = if (head.code) CodeStyle else UiTokens.subhead.copy(fontWeight = FontWeight.Medium), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        FactsText(facts, p)
        val timed = isMonitorTool(item) || item.name == "CronCreate"
        var long by remember(item.id, item.ts) { mutableStateOf(item.ts != null && System.currentTimeMillis() - item.ts >= LONG_TOOL_MS) }
        if (!timed && running && item.ts != null && !long) androidx.compose.runtime.LaunchedEffect(item.id, item.ts) {
            kotlinx.coroutines.delay((item.ts + LONG_TOOL_MS - System.currentTimeMillis()).coerceAtLeast(0L))
            long = true
        }
        if (!held && running && (timed || long)) UiTaskClock(item, p)
    }
}

/** Facts in one line, in quiet ink: changed lines in the colors of a diff, a failure in red. */
@Composable
private fun FactsText(facts: List<StepFact>, p: UiTokens.Palette, modifier: Modifier = Modifier) {
    if (facts.isEmpty()) return
    val red = MaterialTheme.colorScheme.error
    val text = remember(facts, p, red) {
        androidx.compose.ui.text.buildAnnotatedString {
            facts.forEachIndexed { i, f ->
                if (i > 0) append(if (f.kind == '+' || f.kind == '-') " " else " · ")
                pushStyle(androidx.compose.ui.text.SpanStyle(color = when (f.kind) { '+' -> p.green; '-', '!' -> red; else -> p.secondary }))
                append(f.text)
                pop()
            }
        }
    }
    Text(text, modifier, style = UiTokens.footnote.copy(fontFeatureSettings = "tnum"), color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** The lines under a closed step ([StepNews.peek]). A command that still writes keeps the room of both lines, so the chat does not jump with each one. */
@Composable
private fun StepPeek(peek: List<DiffLine>, running: Boolean, p: UiTokens.Palette) {
    if (peek.isEmpty()) return
    val app = LocalAppColors.current
    val red = MaterialTheme.colorScheme.error
    Column(Modifier.fillMaxWidth().background(p.content.copy(alpha = UiTokens.INSET)).padding(vertical = Space.xs)) {
        peek.forEach { l ->
            val change = l.k == '+' || l.k == '-'
            Row(Modifier.fillMaxWidth().background(when (l.k) { '+' -> app.diffAdd; '-' -> app.diffRemove; else -> Color.Transparent }).padding(horizontal = Space.md, vertical = Space.xxs)) {
                if (change) Text(if (l.k == '+') "+ " else "− ", style = CodeStyle, color = if (l.k == '+') p.green else red)
                Text(l.t, style = CodeStyle, color = when (l.k) { '!' -> red; ' ' -> p.secondary; else -> p.label }, maxLines = if (l.k == '!') 2 else 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (running && peek.size == 1 && peek[0].k == ' ') Text(" ", Modifier.padding(vertical = Space.xxs), style = CodeStyle)
    }
}

/**
 * A tool call: a strip with its kind, what it worked on, the facts and its state (a green
 * check when done, a red X on an error), and under it what helps with no tap ([StepNews.peek]). A tap opens it in place and shows
 * what ran, what came back and the facts ([ToolDetails]); a second tap closes it. [flat]: a plain row of an open run.
 * The picture that it read is under it ([StepPictures]); the run shows the ones of its flat rows.
 */
@Composable
internal fun UiToolStep(item: ChatItem.Tool, p: UiTokens.Palette, held: Boolean = false, flat: Boolean = false, skippable: Set<String> = emptySet()) {
    if (flat) ToolStep(item, p, held, true, skippable) else StepPictures(listOf(item)) { ToolStep(item, p, held, false, skippable) }
}

/** [content] (a step or a run) with the pictures that [tools] read under it, as the pictures of a message. */
@Composable
private fun StepPictures(tools: List<ChatItem.Tool>, content: @Composable () -> Unit) {
    val mttyd = LocalMttyd.current
    val pics = remember(tools) { tools.filter { !it.error }.mapNotNull(::pictureOf).distinct() }
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        content()
        if (pics.isNotEmpty() && mttyd != null) UiImageRow(pics, mttyd, start = true)
    }
}

/** Shared rewind step files provided once by [UiChatRows] to avoid N StateFlow collectors across tool rows. */
internal val LocalStepFiles = androidx.compose.runtime.compositionLocalOf<Map<String, List<TurnFile>>?> { null }

/** What the commands of the chat on screen changed, by the id of the step. */
@Composable
internal fun stepFiles(): Map<String, List<TurnFile>> {
    LocalStepFiles.current?.let { return it }
    val steps = LocalMttyd.current?.rewind?.steps?.collectAsState()?.value
    return steps?.second.orEmpty().takeIf { steps?.first == LocalChatSession.current }.orEmpty()
}

@Composable
private fun ToolStep(item: ChatItem.Tool, p: UiTokens.Palette, held: Boolean, flat: Boolean, skippable: Set<String>) {
    var open by androidx.compose.runtime.saveable.rememberSaveable(item.id) { mutableStateOf(false) }
    val files = stepFiles()[item.id].orEmpty()
    val news = remember(item, files) { stepNews(item, files) }
    val running = toolRunning(item)
    val mttyd = LocalMttyd.current
    val session = LocalChatSession.current
    val chat = LocalChatText.current
    val canSkip = running && !held && item.id in skippable && mttyd != null && session.isNotEmpty()
    val command = if (item.name == "Bash") item.input["command"]?.trim()?.takeIf { it.isNotEmpty() } else null
    StepStrip(p, open = open, flat = flat, line = if (held) p.accent else if (item.error && !running) MaterialTheme.colorScheme.error else null) {
        // Only this part folds the step: the open content below takes a long press to select its text.
        Column(Modifier.fillMaxWidth().foldTap(if (open) "Hide step" else "Show step") { open = !open }) {
            val actions = if (canSkip) StepActions(command, onSkip = { mttyd?.skipStep(session, item.id) })
                else if (!running && command != null && chat?.runAgain != null) StepActions(command, onRunAgain = chat.runAgain) else null
            StepHeadBox(actions, p) { menuButton ->
                Row(Modifier.stepHead(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    StepLine(item, news.facts, p, held, Modifier.weight(1f))
                    menuButton()
                    ToolState(running, item.error, null, p, held, waits(item))
                }
            }
            if (!open) StepPeek(news.peek, running, p)
        }
        if (open) ToolDetails(item, p)
    }
}

/** What the menu of a command step can do. It opens under the head of the step, at the end of the card ([StepHeadBox]). */
private class StepActions(val command: String?, val onSkip: (() -> Unit)? = null, val onRunAgain: ((String) -> Unit)? = null)

/** The head of a step or a run with its menu. [actions] is null: no menu. [head] gets the button. */
@Composable
private fun StepHeadBox(actions: StepActions?, p: UiTokens.Palette, head: @Composable (menuButton: @Composable () -> Unit) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    Box(Modifier.fillMaxWidth()) {
        head {
            if (actions != null) Box(
                Modifier.pressScale().size(32.dp).clip(CircleShape)
                    .clickable(role = Role.Button, onClickLabel = "Step actions") { menu = true }
                    .semantics { contentDescription = "Step actions" },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.MoreHoriz, null, Modifier.size(16.dp), tint = p.secondary) }
        }
        // Its place comes from this box, which is as wide as the card. "Skip Step" is in the menu so no tap beside the row does it.
        if (actions != null) UiDropdownMenu(menu, { menu = false }, end = true) {
            actions.onSkip?.let { skip -> UiMenuItem("Skip Step", UiIcons.Close, tint = MaterialTheme.colorScheme.error) { menu = false; skip() } }
            if (actions.command != null) {
                actions.onRunAgain?.let { again -> UiMenuItem("Run Again", Icons.Rounded.Refresh) { menu = false; again(actions.command) } }
                UiMenuItem("Copy Command", Icons.Rounded.ContentCopy) {
                    menu = false
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Command", actions.command))
                }
            }
        }
    }
}

/** The room of the head of a strip. */
internal fun Modifier.stepHead() = fillMaxWidth().heightIn(min = UiTokens.capsuleMin).padding(horizontal = Space.md, vertical = Space.sm)

/**
 * The state of a tool call or a run, at the end of its strip: the spinner while it runs, a green check when done, a red mark on
 * an error (the color rule), then a chevron that turns when it is [open] (null: no chevron). The state changes cross-fade.
 */
@Composable
private fun ToolState(running: Boolean, error: Boolean, open: Boolean?, p: UiTokens.Palette, held: Boolean = false, waiting: Boolean = false) {
    StepMark(running, error, p, held, waiting)
    if (open == null) return
    val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, UiMotion.settle(), label = "toolChevron")
    Icon(Icons.Rounded.ExpandMore, null, Modifier.size(UiTokens.toolIcon).graphicsLayer { rotationZ = turn }, tint = p.secondary)
}

/** The state of a step or a subagent: the spinner while it runs, then the check, the X or, [stopped], a square. */
@Composable
internal fun StepMark(running: Boolean, error: Boolean, p: UiTokens.Palette, held: Boolean = false, waiting: Boolean = false, stopped: Boolean = false) {
    val red = MaterialTheme.colorScheme.error
    val spec = UiMotion.fade<Float>()
    var wasRunning by remember { mutableStateOf(running) }
    if (running) wasRunning = true
    androidx.compose.animation.Crossfade(when { held -> 3; running -> 4; stopped -> 5; error -> 2; else -> 1 }, animationSpec = spec, label = "toolState") { st ->
        Box(Modifier.size(UiTokens.stepMark), contentAlignment = Alignment.Center) {
        when (st) {
            1 -> AnimatedCheckMark(UiTokens.toolIcon, p.green, animate = wasRunning)
            4 -> Box(Modifier.semantics { contentDescription = if (waiting) "Waiting" else "Running step" }) { UiSpinner(UiTokens.toolIcon) }
            5 -> Icon(Icons.Rounded.Stop, "Stopped", Modifier.size(UiTokens.toolIcon), tint = p.secondary)
            3 -> Icon(UiIcons.Ask, "Needs you", Modifier.size(UiTokens.toolIcon), tint = p.accent)
            else -> AnimatedErrorXMark(UiTokens.toolIcon, red, animate = wasRunning)
        }
        }
    }
}

/** Text in an inset box, darker than the capsule. */
@Composable
private fun ToolInset(text: String, style: androidx.compose.ui.text.TextStyle, color: Color, p: UiTokens.Palette) {
    SelectionContainer {
        Text(text, Modifier.fillMaxWidth().clip(Corners.small).background(p.content.copy(alpha = UiTokens.INSET)).padding(horizontal = 10.dp, vertical = 8.dp), style = style, color = color)
    }
}

/**
 * The inside of an open tool call: what the agent asked for and what came back in one block, as in a terminal, then one quiet line
 * of facts (the time, how long it took, the lines, the small arguments). A long script or output shows [TOOL_LINES] lines and opens with a tap.
 * The files that a command changed are under the last reply of the turn ([UiTurnChanges]), not here.
 */
@Composable
private fun ToolDetails(item: ChatItem.Tool, p: UiTokens.Palette) {
    val mono = UiTokens.footnote.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
    val error = MaterialTheme.colorScheme.error
    val edit = editTexts(item)
    val parts = remember(item.input, item.name) { toolParts(item) }
    val result = item.result?.trim('\n')
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.md).padding(bottom = Space.md), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        parts.about?.let { Text(it, style = UiTokens.footnote, color = p.secondary) }
        Column(Modifier.fillMaxWidth().clip(Corners.small).background(p.content.copy(alpha = UiTokens.INSET))) {
            parts.asked?.let { ToolLines((if (item.name == "Bash") "$ " else "") + it, it, "Copy input", tail = false, mono, p.label, p) }
            parts.long.forEach { (k, v) -> ToolText("$k: ${v.take(TOOL_TEXT_MAX)}", v, "Copy $k", mono, p.label) }
            // The answer to an edit says only that it worked: the diff below tells more. A picture is under the step.
            if (!(edit != null || pictureOf(item) != null) || item.error || result == null) {
                if (parts.asked != null || parts.long.isNotEmpty()) Box(Modifier.fillMaxWidth().height(1.dp).background(p.edge))
                if (result.isNullOrBlank()) Text(if (result == null) "Running" else "No output", Modifier.padding(horizontal = Space.md, vertical = Space.sm), style = mono, color = p.secondary)
                else ToolLines(result, result, "Copy output", tail = item.name == "Bash", mono, if (item.error) error else p.secondary, p)
            }
        }
        if (edit != null) EditDiff(edit.first, edit.second, item.input["file_path"].orEmpty())
        val facts = toolFacts(item, parts)
        if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = UiTokens.caption1, color = p.secondary)
    }
}

/** One text of an open tool call with its Copy button. [copy]: the whole text, when [shown] is a part of it. */
@Composable
private fun ToolText(shown: String, copy: String, label: String, style: androidx.compose.ui.text.TextStyle, color: Color) {
    Row(Modifier.fillMaxWidth().padding(start = Space.md)) {
        Box(Modifier.weight(1f).padding(vertical = Space.sm)) { SelectionContainer { Text(shown, style = style, color = color) } }
        CopyButton(copy, label)
    }
}

/** A script or an output, cut when it is long, with its Copy button for all of it ([copy]). [tail]: the end of it counts (a command says at the end how it went). */
@Composable
private fun ToolLines(text: String, copy: String, label: String, tail: Boolean, style: androidx.compose.ui.text.TextStyle, color: Color, p: UiTokens.Palette) {
    var all by remember { mutableStateOf(false) }
    val lines = remember(text) { text.lines() }
    val cut = lines.size > TOOL_LINES + 2
    val shown = if (cut && !all) (if (tail) lines.takeLast(TOOL_LINES) else lines.take(TOOL_LINES)).joinToString("\n") else text
    val more: @Composable () -> Unit = {
        if (cut) Text(
            if (all) "Show Less" else "Show All ${lines.size} Lines",
            Modifier.fillMaxWidth().foldTap(if (all) "Show less" else "Show all lines") { all = !all }.padding(horizontal = Space.md, vertical = Space.md),
            style = UiTokens.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.accentText,
        )
    }
    if (tail) more()
    ToolText(if (tail) shown.takeLast(TOOL_ALL_MAX) else shown.take(TOOL_ALL_MAX), copy, label, style, color)
    if (!tail) more()
}

/** The arguments of a call as an open step shows them: [about] in words, [asked] is what ran, [long] the other long ones, [small] the rest. */
internal data class ToolParts(val about: String?, val asked: String?, val long: List<Pair<String, String>>, val small: List<Pair<String, String>>)

internal fun toolParts(t: ChatItem.Tool): ToolParts {
    val main = listOf("command", "file_path", "notebook_path", "pattern", "query", "url", "skill").firstOrNull { !t.input[it].isNullOrBlank() }
    val rest = t.input.filter { (k, v) -> k != main && k != "description" && v.isNotBlank() && !(editTexts(t) != null && k in EDIT_FIELDS) }.toList()
    val (long, small) = rest.partition { (_, v) -> v.length > SMALL_ARG || '\n' in v }
    return ToolParts(t.input["description"]?.trim()?.ifEmpty { null }, main?.let { t.input[it]!!.trim() }, long, small)
}

/** The facts under an open step, the most useful first. */
internal fun toolFacts(t: ChatItem.Tool, parts: ToolParts): List<String> = buildList {
    if (t.error) add("Failed")
    t.ts?.let { add(formatTime(it)) }
    // Under a second says nothing, and some agents give both ends the same time.
    if (t.ts != null && t.end != null && t.end - t.ts >= 1000) add("took ${taskElapsed(t.end - t.ts)}")
    t.result?.trim('\n')?.takeIf { it.isNotBlank() && editTexts(t) == null }?.lines()?.size?.let { if (it > 1) add("$it lines") }
    parts.small.forEach { (k, v) -> if (v == "true") add(k.replace('_', ' ')) else if (v != "false") add("${k.replace('_', ' ')} $v") }
}

/** Ours: an argument up to this long, on one line, is a fact and not a text of its own. */
private const val SMALL_ARG = 48

/** Ours: the lines of a script or an output that show before "Show all", and the most characters after it. */
private const val TOOL_LINES = 12
private const val TOOL_ALL_MAX = 40_000

/**
 * The picture that a tool call read, or null: a Read of an image file (tools.js gives every agent the Read name and file_path). The
 * picture of the result is what the agent saw; the file can be another one by now.
 */
internal fun pictureOf(t: ChatItem.Tool): String? = t.input["file_path"]?.takeIf { t.name == "Read" && GLASS_IMAGE.containsMatchIn(it) }?.let { t.images.firstOrNull() ?: it }

/**
 * What a finished turn changed, under its last reply: the number of files with the lines added and removed. A tap opens the files;
 * tapping an existing file opens it in the viewer, with a share button beside it (deleted files have no share button) and a chevron for the diff.
 */
@Composable
internal fun UiTurnChanges(changes: List<FileChange>, p: UiTokens.Palette, session: String, cwd: String? = null) {
    var open by remember(changes.first().path) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().glass(Corners.row).animateContentSize(if (open) UiMotion.settle() else UiMotion.collapse())) {
        Row(
            Modifier.fillMaxWidth().foldTap(if (open) "Hide changes" else "Show changes") { open = !open }
                .heightIn(min = UiTokens.rowHeight).padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap),
        ) {
            Text(if (changes.size == 1) "${changes[0].name} changed" else "${changes.size} files changed", Modifier.weight(1f), style = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ChangeCount(changes.sumOf { it.added }, changes.sumOf { it.removed }, p, cut = changes.any { it.cut })
            UiSwapText(if (open) "Hide" else "View", UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), p.accentText)
        }
        if (open) ChangedFiles(changes, p, session, cwd)
    }
}

/** The rows of [changes]. One file alone shows its diff at once. */
@Composable
private fun ChangedFiles(changes: List<FileChange>, p: UiTokens.Palette, session: String, cwd: String?) {
    var all by remember(changes.first().path) { mutableStateOf(false) }
    changes.take(if (all) changes.size else TURN_FILES).forEach { c -> ChangedFile(c, changes.size == 1, p, session, cwd) }
    if (!all && changes.size > TURN_FILES) UiActionRow("Show All ${changes.size} Files") { all = true }
}

/** One changed file: its name with the lines added and removed, Share, and its diff ([open]: from the start). */
@Composable
private fun ChangedFile(c: FileChange, open: Boolean, p: UiTokens.Palette, session: String, cwd: String?) {
    val mttyd = LocalMttyd.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val review = rememberPref(remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }, REVIEW_CHANGES) { it.getBoolean(REVIEW_CHANGES, false) }
    var diff by remember(c.path) { mutableStateOf(open) }
    val exists by androidx.compose.runtime.produceState(false, cwd, c.path) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val app = context.applicationContext as? App ?: return@withContext false
            val distro = app.userland.installed.value ?: return@withContext false
            resolveChatFile(app.userland.root(distro), cwd, c.path) != null
        }
    }
    val turn by androidx.compose.animation.core.animateFloatAsState(if (diff) 180f else 0f, UiMotion.settle(), label = "changeChevron")
    Row(
        Modifier.fillMaxWidth().heightIn(min = UiTokens.rowHeight).padding(start = UiTokens.margin, end = Space.sm),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = UiTokens.rowHeight)
                .clickable(role = Role.Button, onClickLabel = if (exists) "Open ${c.name}" else if (diff) "Hide diff" else "Show diff") {
                    if (exists && mttyd != null) mttyd.send("open", "path" to c.path, "cwd" to cwd)
                    else diff = !diff
                },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap),
        ) {
            Text(c.name, Modifier.weight(1f), style = UiTokens.subhead, color = if (exists) p.label else p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ChangeCount(c.added, c.removed, p, cut = c.cut)
        }
        if (exists) Box(
            Modifier.pressScale().size(36.dp).clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = "Share ${c.name}") { scope.launch { shareLinuxFile(context, cwd, c.path) } }
                .semantics { contentDescription = "Share ${c.name}" },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Share, null, Modifier.size(18.dp), tint = p.secondary) }
        Box(
            Modifier.pressScale().size(36.dp).clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = if (diff) "Hide diff" else "Show diff") { diff = !diff }
                .semantics { contentDescription = if (diff) "Hide diff" else "Show diff" },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.ExpandMore, null, Modifier.size(UiTokens.toolIcon).graphicsLayer { rotationZ = turn }, tint = p.secondary) }
    }
    if (diff) Column(Modifier.padding(horizontal = UiTokens.gap).padding(bottom = UiTokens.gap)) {
        if (c.checkpoint == null) {
            c.edits.forEach { (a, b) -> EditDiff(a, b, c.path) }
            c.steps.forEach { (step, f) -> ComparedDiff(session, step, f.path) }
        } else if (review) ReviewDiff(session, c.checkpoint, c.path) else ComparedDiff(session, c.checkpoint, c.path)
    }
}

/** Ours: the files of a turn that show before "Show All". */
private const val TURN_FILES = 12

/** The change of one file over a whole turn or by one command. Its text comes from mttyd. */
@Composable
private fun ComparedDiff(session: String, checkpoint: String, path: String) {
    val mttyd = LocalMttyd.current ?: return
    val diffs by mttyd.rewind.diffs.collectAsState()
    val d = diffs[Triple(session, checkpoint, path)]
    androidx.compose.runtime.LaunchedEffect(checkpoint, path, d == null) { mttyd.rewind.askDiff(session, checkpoint, path) }
    when {
        d == null -> UiSkeletonRows(1)
        d.error != null -> UiNote(d.error)
        else -> EditDiff(d.before, d.after, path)
    }
}

/** The changes of one file one by one, each with Keep and Undo. mttyd says how each stands in the file now, so it is asked at each opening. */
@Composable
private fun ReviewDiff(session: String, checkpoint: String, path: String) {
    val mttyd = LocalMttyd.current ?: return
    val p = uiPaletteOf()
    val client = mttyd.rewind
    val r = client.hunks.collectAsState().value[checkpoint to path]
    val kept by client.kept.collectAsState()
    androidx.compose.runtime.LaunchedEffect(checkpoint, path) { client.askHunks(session, checkpoint, path) }
    if (r == null) { UiSkeletonRows(1); return }
    r.error?.let { UiNote(it, error = true) }
    val open = r.list.indices.filter { r.list[it].state == "in" && Triple(checkpoint, path, it) !in kept }
    val undone = r.list.indices.filter { r.list[it].state == "out" }
    if (open.size > 1 || undone.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.sm, Alignment.End)) {
        if (open.size > 1) {
            UiButton("Keep All", small = true) { client.kept.value += open.map { Triple(checkpoint, path, it) } }
            UiButton("Undo All", small = true) { client.setHunks(session, checkpoint, path, open, undo = true) }
        } else UiButton("Redo All", small = true) { client.setHunks(session, checkpoint, path, undone, undo = false) }
    }
    r.list.forEachIndexed { n, h ->
        EditDiff(h.before, h.after, path)
        val key = Triple(checkpoint, path, n)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm, Alignment.End)) {
            val word = when { h.state == "changed" -> "Changed since"; h.state == "out" -> "Undone"; key in kept -> "Kept"; else -> null }
            if (word != null) Text(word, style = UiTokens.footnote, color = p.secondary)
            else UiButton("Keep", small = true) { client.kept.value += key }
            when (h.state) {
                "in" -> UiButton("Undo", small = true) { client.setHunks(session, checkpoint, path, listOf(n), undo = true) }
                "out" -> UiButton("Redo", small = true) { client.setHunks(session, checkpoint, path, listOf(n), undo = false) }
            }
        }
    }
}

@Composable
private fun ChangeCount(added: Int, removed: Int, p: UiTokens.Palette, cut: Boolean = false) {
    if (added > 0) Text("+$added" + if (cut) " or more" else "", style = UiTokens.footnote, color = p.green)
    if (removed > 0) Text("−$removed", style = UiTokens.footnote, color = MaterialTheme.colorScheme.error)
}

/** The input fields that the diff of an edit card replaces. */
private val EDIT_FIELDS = setOf("old_string", "new_string", "content", "edits")

/** The old and new text of an Edit or Write call (the Claude Code field names; tools.js maps the other agents to them). */
internal fun editTexts(t: ChatItem.Tool): Pair<String, String>? = DiffText.editTexts(t.name, t.input)

/** Ours: the most lines that the diff of an edit card shows. */
private const val EDIT_LINES = 60

private data class PreparedDiff(
    val lines: List<DiffLine>,
    val styled: List<androidx.compose.ui.text.AnnotatedString>,
    val totalLines: Int,
)

/** The change of an edit card: removed lines red, added lines green, with word marks. Computed off the main thread. */
@Composable
private fun EditDiff(old: String, new: String, file: String) {
    val p = uiPaletteOf()
    val app = LocalAppColors.current
    val colors = syntaxColors()
    val errorColor = MaterialTheme.colorScheme.error
    val ext = file.substringAfterLast('.', "").lowercase()
    val prepared by androidx.compose.runtime.produceState<PreparedDiff?>(null, old, new, ext, colors, p.green, errorColor) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val all = DiffText.lineDiff(if (old.isEmpty()) emptyList() else DiffText.lines(old), DiffText.lines(new))
            val marks = DiffText.hunkMarks(all)
            // Keep only changed lines plus 3 lines of context on each side; collapse unchanged runs into a separator.
            val ctx = 3
            val keep = BooleanArray(all.size)
            var anyChange = false
            for (i in all.indices) {
                if (all[i].k != ' ') {
                    anyChange = true
                    for (j in maxOf(0, i - ctx)..minOf(all.lastIndex, i + ctx)) keep[j] = true
                }
            }
            val filtered = ArrayList<Pair<Int, DiffLine>>()
            if (!anyChange) {
                all.forEachIndexed { idx, l -> filtered.add(idx to l) }
            } else {
                var skipping = false
                for (i in all.indices) {
                    if (keep[i]) {
                        if (skipping) { filtered.add(-1 to DiffLine('~', "⋯", 0, 0)); skipping = false }
                        filtered.add(i to all[i])
                    } else {
                        skipping = true
                    }
                }
            }
            val shown = filtered.take(EDIT_LINES)
            val addMark = p.green.copy(alpha = 0.35f)
            val remMark = errorColor.copy(alpha = 0.35f)
            val codeIndices = ArrayList<Int>(shown.size)
            val codeLines = ArrayList<String>(shown.size)
            shown.forEachIndexed { idx, (_, l) ->
                if (l.k != '~') {
                    codeIndices.add(idx)
                    codeLines.add(l.t)
                }
            }
            val allSpans = if (codeLines.isEmpty()) emptyList() else lineSpans(codeLines, ext)
            val spansByIdx = HashMap<Int, List<SyntaxSpan>>(codeIndices.size)
            codeIndices.forEachIndexed { spanIdx, shownIdx -> spansByIdx[shownIdx] = allSpans[spanIdx] }
            val styled = shown.mapIndexed { idx, (origIdx, l) ->
                if (l.k == '~') return@mapIndexed androidx.compose.ui.text.AnnotatedString("⋯")
                val base = styled(l.t, spansByIdx[idx].orEmpty(), colors)
                val ms = marks[origIdx]
                if (ms.isNullOrEmpty()) base
                else androidx.compose.ui.text.buildAnnotatedString {
                    append(base)
                    val bg = if (l.k == '+') addMark else remMark
                    ms.forEach { r -> addStyle(androidx.compose.ui.text.SpanStyle(background = bg), r.first, minOf(r.last + 1, l.t.length)) }
                }
            }
            PreparedDiff(shown.map { it.second }, styled, filtered.size)
        }
    }
    val diff = prepared ?: return
    val style = CodeStyle
    Column(Modifier.padding(top = 8.dp).fillMaxWidth().clip(Corners.row)) {
        diff.lines.forEachIndexed { i, l ->
            if (l.k == '~') {
                Row(Modifier.fillMaxWidth().background(p.label.copy(alpha = 0.04f)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                    Text("⋯", style = UiTokens.caption1, color = p.secondary)
                }
                return@forEachIndexed
            }
            val ground = when (l.k) { '+' -> app.diffAdd; '-' -> app.diffRemove; else -> Color.Transparent }
            val text = diff.styled[i]
            Row(Modifier.fillMaxWidth().background(ground).padding(horizontal = 6.dp)) {
                Text(if (l.k == ' ') " " else l.k.toString(), Modifier.width(14.dp), style = style, color = when (l.k) { '+' -> p.green; '-' -> errorColor; else -> p.secondary })
                Text(if (text.isEmpty()) androidx.compose.ui.text.AnnotatedString(" ") else text, style = style, color = p.label)
            }
        }
        if (diff.totalLines > EDIT_LINES) Text("${diff.totalLines - EDIT_LINES} more lines", Modifier.padding(6.dp), style = UiTokens.caption1, color = p.secondary)
    }
}

/** Ours: the most text one argument or result shows in an open tool call. A longer text is cut. */
private const val TOOL_TEXT_MAX = 4000

/** A file name that mttyd pastes as an image. */
internal val GLASS_IMAGE = Regex("""\.(png|jpe?g|gif|webp)$""", RegexOption.IGNORE_CASE)

/**
 * A run of tool calls and interleaved thinking in Compact mode: one strip of two lines, how much it was and what happened. While a
 * step works, that step is the first line. A tap opens it and shows each item in order. The pictures that its steps read are under it.
 */
@Composable
internal fun UiToolRun(run: List<ChatItem>, p: UiTokens.Palette, held: Boolean = false, skippable: Set<String> = emptySet()) {
    val tools = remember(run) { run.filterIsInstance<ChatItem.Tool>() }
    StepPictures(tools) { ToolRun(run, tools, p, held, skippable) }
}

@Composable
private fun ToolRun(run: List<ChatItem>, tools: List<ChatItem.Tool>, p: UiTokens.Palette, held: Boolean, skippable: Set<String>) {
    var open by androidx.compose.runtime.saveable.rememberSaveable(run.first().key) { mutableStateOf(false) }
    val plain = ChatLook.stepWords == StepWords.Plain
    val now = tools.lastOrNull(::toolRunning)
    val mttyd = LocalMttyd.current
    val session = LocalChatSession.current
    val canSkipNow = now != null && !held && now.id in skippable && mttyd != null && session.isNotEmpty()
    // The changed lines take a diff of each edit: they come a moment later, into the line that is there already.
    val steps = stepFiles()
    val first = remember(tools, steps) { runFacts(tools, lines = false, steps) }
    val counted by androidx.compose.runtime.produceState(first, tools, steps) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runFacts(tools, lines = true, steps) }
    }
    val facts = (if (now != null) listOf(StepFact("${tools.size} steps")) else emptyList()) + if (plain) counted else listOf(StepFact(runNames(tools)))
    StepStrip(p, open = open, line = if (held) p.accent else null) {
        val singleCmd = if (now == null) tools.singleOrNull()?.takeIf { it.name == "Bash" }?.input?.get("command")?.trim()?.takeIf { it.isNotEmpty() } else null
        val chat = LocalChatText.current
        val actions = if (canSkipNow && now != null) StepActions(now.input["command"]?.trim()?.takeIf { it.isNotEmpty() }, onSkip = { mttyd?.skipStep(session, now.id) })
            else if (singleCmd != null && chat?.runAgain != null) StepActions(singleCmd, onRunAgain = chat.runAgain) else null
        StepHeadBox(actions, p) { menuButton ->
        Row(
            Modifier.foldTap(if (open) "Hide steps" else "Show steps") { open = !open }.stepHead(),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                // One step between thoughts is itself the line.
                val lead = now ?: tools.singleOrNull()
                androidx.compose.animation.Crossfade(lead?.id, animationSpec = UiMotion.fade(), label = "runLead") { id ->
                    val step = tools.firstOrNull { it.id == id }
                    Box(Modifier.fillMaxWidth().heightIn(min = UiTokens.stepLine), contentAlignment = Alignment.CenterStart) {
                        if (step != null) StepLine(step, remember(step, steps) { stepNews(step, steps[step.id].orEmpty()).facts }, p, held && step == now)
                        else Text(remember(tools) { runTitle(tools) }, style = UiTokens.subhead.copy(fontWeight = FontWeight.Medium), color = p.label, maxLines = 1)
                    }
                }
                if (tools.size > 1) FactsText(facts, p)
            }
            menuButton()
            ToolState(now != null, tools.any { it.error }, open, p, held, now?.let(::waits) == true)
        }
        }
        if (open) run.forEach { item ->
            when (item) {
                // One step: the head of the run says its name already.
                is ChatItem.Tool -> if (tools.size == 1) ToolDetails(item, p) else UiToolStep(item, p, held && item == now, flat = true, skippable = skippable)
                is ChatItem.Thinking -> UiThinkingStep(item, item.id == "live-think", p, flat = true)
                else -> {}
            }
        }
    }
}

/** The name of a Bash tool in one line, for the chip and the dialog: its description, else its command without a leading `cd`. */
internal fun shellName(t: ChatItem.Tool) =
    (t.input["description"] ?: shellParts(t.input["command"].orEmpty()).second).lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "Bash" }

private val LEADING_CD = Regex("""^\s*cd\s+("[^"]+"|'[^']+'|[^\s;&]+)\s*(?:;|&&)\s*""")

/** A shell command split into the folder of a leading `cd DIR;` or `cd DIR &&` (null when it has none) and the rest. */
internal fun shellParts(command: String): Pair<String?, String> {
    val m = LEADING_CD.find(command) ?: return null to command.trim()
    return m.groupValues[1].trim('"', '\'') to command.substring(m.range.last + 1).trim()
}

private val OUTPUT_FILE = Regex("""Output is being written to: (\S+?)\.?(?:\s|$)""")

/** The output file that Claude Code names in the result of a background command, or null for any other result. */
internal fun shellOutputFile(result: String?): String? =
    result?.let { OUTPUT_FILE.find(it)?.groupValues?.get(1) }

private const val SUBAGENT_OWNER_KEY = "_subagent"

/** The name of the subagent that owns a synthetic background shell item, or null for a job of the chat. */
internal fun subagentShellOwner(t: ChatItem.Tool): String? = t.input[SUBAGENT_OWNER_KEY]

/**
 * What runs beside the turn: shells (Bash with run_in_background), shells of subagents, monitors, scheduled jobs (`CronCreate`) and a
 * wakeup that is set. A step of the turn is not here, also not a long one: its row in the chat has the clock.
 */
internal fun backgroundTasks(items: List<ChatItem>, session: Session?, now: Long = System.currentTimeMillis()): List<ChatItem.Tool> {
    if (session == null) return emptyList()
    val ids = session.shellTools.toSet() + session.cronTools
    val lastTurnIdx = items.indexOfLast { it is ChatItem.User || (it is ChatItem.Reply && it.text.isNotBlank()) }
    val fromItems = items.withIndex().mapNotNull { (idx, item) ->
        val t = item as? ChatItem.Tool ?: return@mapNotNull null
        val activeWakeup = t.name == "ScheduleWakeup" && idx > lastTurnIdx && (taskExpiryMs(t, now)?.let { it > now } == true)
        if (t.id in ids || activeWakeup) t else null
    }
    if (session.subagentShells.isEmpty()) return fromItems
    val seen = fromItems.mapTo(HashSet()) { it.id }
    val fromSubagents = session.subagentShells.mapNotNull { sh ->
        val id = sh.tool.ifBlank { sh.task }
        if (id.isBlank() || !seen.add(id)) return@mapNotNull null
        val owner = sh.parent?.takeIf { it.isNotBlank() }
            ?: sh.parentTool?.let { pt -> items.firstOrNull { it is ChatItem.Tool && it.id == pt } as? ChatItem.Tool }?.let(::subagentTitle)
            ?: "Subagent"
        ChatItem.Tool(
            id = id,
            name = "Bash",
            input = buildMap {
                if (sh.desc.isNotBlank()) put("description", sh.desc)
                put("run_in_background", "true")
                put(SUBAGENT_OWNER_KEY, owner)
            },
            ts = sh.startedAt,
        )
    }
    return fromItems + fromSubagents
}

/** When (ms) the next `ScheduleWakeup` that is set expires, or null. */
internal fun nextWakeupAt(items: List<ChatItem>, now: Long = System.currentTimeMillis()): Long? {
    val lastTurnIdx = items.indexOfLast { it is ChatItem.User || (it is ChatItem.Reply && it.text.isNotBlank()) }
    return items.drop(lastTurnIdx + 1).filterIsInstance<ChatItem.Tool>().filter { it.name == "ScheduleWakeup" }.mapNotNull { t -> taskExpiryMs(t, now)?.takeIf { it > now } }.minOrNull()
}

private val CRON_JOB = Regex("""Scheduled (recurring |one-shot )?job (\w+)""")

/** The job id of a CronCreate result and whether it repeats, or null for any other text. */
internal fun cronJob(result: String?): Pair<String, Boolean>? =
    result?.let { CRON_JOB.find(it) }?.let { it.groupValues[2] to (it.groupValues[1] == "recurring ") }

private val CRON_SCHEDULE = Regex("""job \w+ \(([^)]*)\)""")

/** The schedule that Claude Code names in a CronCreate result ("Every hour at :07"), else the cron expression of the call. */
private fun cronSchedule(t: ChatItem.Tool) =
    t.result?.let { CRON_SCHEDULE.find(it)?.groupValues?.get(1) } ?: t.input["cron"].orEmpty()

/** The name of a background task or monitor in one line, for the chip and the dialog. */
internal fun taskTitle(t: ChatItem.Tool) = when (t.name) {
    "Monitor" -> t.input["description"]?.lineSequence()?.firstOrNull()?.trim()?.ifBlank { null } ?: "Monitor"
    "ScheduleWakeup" -> t.input["reason"]?.lineSequence()?.firstOrNull()?.trim()?.ifBlank { null } ?: "Monitor"
    "CronCreate" -> cronSchedule(t).ifBlank { "Scheduled job" }
    "Bash" -> shellName(t)
    else -> t.name.substringAfterLast("__").replace('_', ' ').replaceFirstChar(Char::uppercase)
}

/** The look of what runs now, under the title bar at the start ([RunningPill]): a mark that moves, then words. */
@Composable
internal fun TopPill(action: String, onClick: () -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val p = uiPaletteOf()
    Row(
        Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.hit).glass(Corners.pill)
            .clickable(role = Role.Button, onClickLabel = action, onClick = onClick).padding(start = Space.xs, end = UiTokens.margin)
            .animateContentSize(UiMotion.settle()),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm), content = content,
    )
}

/** The kind of a background task: its icon and its color. */
private fun taskKind(t: ChatItem.Tool) = when {
    t.name == "CronCreate" || t.name == "ScheduleWakeup" -> UiIcons.Clock to Hue.Blue
    isMonitorTool(t) -> Icons.Rounded.Visibility to Hue.Violet
    else -> UiIcons.Terminal to Hue.Green
}

/** The mark of a task that runs: its kind in a ring. The ring fills when the end is known ([alone]: one task), else it turns. */
@Composable
private fun TaskMark(t: ChatItem.Tool, nowMs: Long, alone: Boolean = true) {
    val (icon, hue) = taskKind(t)
    val ink = hue.ink()
    val end = if (alone && t.name != "CronCreate") taskExpiryMs(t, nowMs) else null
    val from = t.ts
    Box(Modifier.size(UiTokens.composerButton), contentAlignment = Alignment.Center) {
        val ring = Modifier.fillMaxSize()
        if (end != null && from != null && end > from) androidx.compose.material3.CircularProgressIndicator(
            { ((nowMs - from).toFloat() / (end - from)).coerceIn(0f, 1f) }, ring, color = ink, trackColor = ink.copy(alpha = UiTokens.TINT), strokeWidth = Space.xxs,
        )
        else if (t.name == "CronCreate" || Motion.off()) Box(ring.clip(CircleShape).background(ink.copy(alpha = UiTokens.TINT)))
        else {
            val turn = rememberMarkClock(true, Motion.PULSE)
            androidx.compose.foundation.Canvas(ring.graphicsLayer {}) {
                val w = Space.xxs.toPx()
                val at = androidx.compose.ui.geometry.Offset(w / 2, w / 2)
                val area = androidx.compose.ui.geometry.Size(size.width - w, size.height - w)
                drawArc(ink.copy(alpha = UiTokens.TINT), 0f, 360f, false, at, area, style = androidx.compose.ui.graphics.drawscope.Stroke(w))
                drawArc(ink, turn.value * 360f, 100f, false, at, area, style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round))
            }
        }
        Icon(icon, null, Modifier.size(UiTokens.menuMark), tint = ink)
    }
}

/**
 * What runs for long ([backgroundTasks]), under the title bar at the start, across from the helpers button: a ring, the name and
 * the time. The ring fills when the end is known, else it turns. A tap opens the dialog with all of them.
 */
@Composable
internal fun RunningPill(tasks: List<ChatItem.Tool>, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = uiPaletteOf()
    // The last tasks stay drawn while the pill leaves.
    var shown by remember { mutableStateOf(tasks) }
    if (tasks.isNotEmpty()) shown = tasks
    androidx.compose.animation.AnimatedVisibility(
        tasks.isNotEmpty(), modifier,
        enter = androidx.compose.animation.fadeIn(UiMotion.fade()) + androidx.compose.animation.scaleIn(UiMotion.settle(), 0.8f),
        exit = androidx.compose.animation.fadeOut(UiMotion.fade()) + androidx.compose.animation.scaleOut(UiMotion.fade(), 0.8f),
    ) {
        val first = shown.firstOrNull() ?: return@AnimatedVisibility
        val now by rememberNow(true)
        TopPill("Running tasks", onClick) {
            TaskMark(first, now * 1000, alone = shown.size == 1)
            val label = if (shown.size == 1) taskTitle(first) else if (shown.all(::isMonitorTool)) "${shown.size} monitors" else "${shown.size} tasks"
            Text(label, Modifier.weight(1f, fill = false).widthIn(max = UiTokens.menuTitle), style = UiTokens.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            UiTaskClock(shown.filter { it.ts != null }.minByOrNull { it.ts!! } ?: first, p, nowSec = now)
        }
    }
}

/**
 * The background tasks, in a dialog, each on its own card. Each one: its name, what it is, its timer ([taskClock]), a
 * mark that moves and a chevron, and the command (a shell without the leading `cd`, a monitor) or the prompt (a scheduled job) in an
 * inset box. A tap opens the whole text and the facts.
 * The note of Claude Code ("Command running in background with ID ...") does not show: the output file is the part of it that helps.
 */
@Composable
internal fun UiShells(shells: List<ChatItem.Tool>) {
    val p = uiPalette()
    val mono = UiTokens.footnote.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
    val now by rememberNow(shells.isNotEmpty())
    Column(Modifier.fillMaxWidth()) {
        if (shells.isEmpty()) UiNote("No background tasks.")
        else UiGroup {
            shells.forEach { t ->
                row {
                    var open by remember(t.id) { mutableStateOf(false) }
                    val cron = t.name == "CronCreate"
                    val (dir, command) = if (cron) null to t.input["prompt"].orEmpty() else shellParts(t.input["command"].orEmpty())
                    val file = if (cron) null else shellOutputFile(t.result)
                    val output = t.result?.takeIf { t.name == "Bash" && file == null && it.isNotBlank() }
                    val owner = subagentShellOwner(t)
                    val what = when {
                        owner != null -> "$owner · running"
                        t.name == "Monitor" -> "Monitor · watches the output"
                        t.name == "ScheduleWakeup" -> "Monitor · scheduled wakeup"
                        isMonitorTool(t) -> "Monitor · waiting"
                        t.name == "CronCreate" -> if (cronJob(t.result)?.second == false) "Scheduled once" else "Scheduled job · repeats"
                        t.name == "Bash" -> listOfNotNull(dir?.trimEnd('/')?.substringAfterLast('/')?.ifEmpty { dir }, "Shell · running").joinToString(" · ")
                        else -> "Tool · running"
                    }
                    Column(
                        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (open) "Show less" else "Show all") { open = !open }
                            .animateContentSize(UiMotion.drawerClose()).padding(UiTokens.margin),
                        verticalArrangement = Arrangement.spacedBy(Space.sm),
                    ) {
                        // The head keeps one shape open or closed: two lines of title, the kind, the timer and the state.
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                            TaskMark(t, now * 1000)
                            Column(Modifier.weight(1f)) {
                                Text(taskTitle(t), style = UiTokens.body.copy(fontWeight = FontWeight.SemiBold), color = p.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(what, style = UiTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            // The timer: how long it runs, or the next run of a scheduled job. Tabular digits, so it does not jitter.
                            taskClock(t, now * 1000)?.let { clock ->
                                val ink = taskKind(t).second.ink()
                                Text(
                                    clock,
                                    Modifier.pillLine(ink.copy(alpha = UiTokens.BUTTON_LINE))
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                    style = UiTokens.caption1.copy(fontFeatureSettings = "tnum", fontWeight = FontWeight.Medium),
                                    color = p.label, maxLines = 1,
                                )
                            }
                            ToolState(running = true, error = false, open = open, p = p, waiting = waits(t))
                        }
                        // Every text is in the same inset box; open, each one is selectable and wraps in its box.
                        if (command.isNotBlank()) {
                            if (open) ShellFact(if (cron) "Prompt" else "Command", command, if (cron) UiTokens.footnote else mono, p)
                            else Text(
                                command, Modifier.fillMaxWidth().clip(Corners.small).background(p.content.copy(alpha = UiTokens.INSET)).padding(horizontal = 10.dp, vertical = 8.dp),
                                style = if (cron) UiTokens.footnote else mono, color = p.label, maxLines = 3, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (open) {
                            dir?.let { ShellFact("Folder", it, mono, p) }
                            taskExpiryMs(t, now * 1000)?.let { ShellFact("Expires", formatExpiry(it, now * 1000), mono, p) }
                            file?.let { ShellFact("Output file", it, mono, p) }
                            cronJob(t.result)?.let { ShellFact("Job", it.first, mono, p) }
                            output?.let { ShellFact("Output", it.lines().takeLast(12).joinToString("\n"), mono, p) }
                        } else output?.let { Text(it.lines().last { l -> l.isNotBlank() }, style = mono, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
    }
}

/** A labeled fact of a background task (command, folder, output file, output): selectable, in the inset box of a tool call. */
@Composable
private fun ShellFact(label: String, value: String, style: androidx.compose.ui.text.TextStyle, p: UiTokens.Palette) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text(label, style = UiTokens.caption1, color = p.secondary)
        ToolInset(value, style, p.label, p)
    }
}

/** The share of the row width that a thought in a bubble and a task notice take. The chat leaves a ragged edge on the end side; the subagent screen reads full width. */
internal val LocalCardWidth = androidx.compose.runtime.compositionLocalOf { 0.94f }

/** A tool call runs: it has no result yet, or its result is the live output of a command that runs now (not a subagent). */
internal fun toolRunning(t: ChatItem.Tool) = t.result == null || (t.running && !t.subagent)

/** The result of a call whose process ended first. */
internal const val STOPPED_RESULT = "Stopped before it ended."

/** Ours: a chat is idle, and a call with no result is old, only after this time: the state and the rows come in separate messages. */
internal const val IDLE_AFTER_MS = 3_000L

/**
 * [items] where each call that gets no result any more is stopped: Android killed the agent, or its process died. A tool call is over
 * when the chat is [idle] or a later message of the user is there; a helper only when none of the [helpers] of the chat works.
 */
internal fun stoppedCalls(items: List<ChatItem>, idle: Boolean, helpers: Int, now: Long = System.currentTimeMillis()): List<ChatItem> {
    val ended = items.mapNotNullTo(HashSet()) { (it as? ChatItem.Notice)?.tool }
    val lastUser = items.indexOfLast { it is ChatItem.User && !it.id.startsWith(PENDING) }
    fun over(i: Int, t: ChatItem.Tool): Boolean {
        if (!(if (t.subagent) helpers == 0 && subagentWorking(t, ended) else toolRunning(t))) return false
        return (idle && now - (t.ts ?: 0L) >= IDLE_AFTER_MS) || (i < lastUser && (t.result == null || !t.subagent))
    }
    return items.mapIndexed { i, item ->
        if (item !is ChatItem.Tool || !over(i, item)) item
        // The live output of a command stays; the first answer of a background helper ("launched") says nothing.
        else item.copy(result = listOfNotNull(item.result.takeIf { !item.subagent }, STOPPED_RESULT).joinToString("\n"), running = false, error = true)
    }
}

/** One step of the checklist of an agent: [status] is pending, in_progress or completed. */
internal data class PlanStep(val text: String, val status: String)

/**
 * The steps of a checklist call, or null for any other call. Claude Code and OpenCode write TodoWrite with `todos`
 * ([{ content, status }]); mttyd gives the checklists of Codex (update_plan) and the ACP agents (plan) the same shape.
 */
internal fun planSteps(item: ChatItem.Tool): List<PlanStep>? {
    if (item.name != "TodoWrite") return null
    val list = runCatching { org.json.JSONArray(item.input["todos"] ?: return null) }.getOrNull() ?: return null
    return (0 until list.length()).mapNotNull { i -> list.optJSONObject(i)?.let { o -> o.optString("content").takeIf { it.isNotBlank() }?.let { PlanStep(it, o.optString("status", "pending")) } } }
}

/**
 * The checklist of an agent: a card that stays open, with the count of done steps. Green is done, the accent is the step that
 * runs now, grey is still to do (the color rule). An update of the plan changes the card in place (same call id), and what changed
 * moves: the mark, the text, the bar and the count. The spinner turns only while the chat works.
 */
@Composable
internal fun UiPlanCard(steps: List<PlanStep>, p: UiTokens.Palette) {
    val done = steps.count { it.status == "completed" }
    val chat = LocalChatSession.current
    val works = LocalMttyd.current?.sessions?.collectAsState()?.value?.firstOrNull { it.name == chat }?.busy == true
    val part by androidx.compose.animation.core.animateFloatAsState(if (steps.isEmpty()) 0f else done.toFloat() / steps.size, UiMotion.settle(), label = "planPart")
    Column(
        Modifier.fillMaxWidth().glass().animateContentSize(UiMotion.settle())
            .semantics(mergeDescendants = true) {}.padding(horizontal = Space.md, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Plan", style = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
            Row {
                UiCountText(done, UiTokens.footnote, p.secondary)
                Text(" of ${steps.size} done", style = UiTokens.footnote, color = p.secondary)
            }
        }
        Box(Modifier.fillMaxWidth().height(3.dp).clip(Corners.pill).background(p.separator).drawBehind { drawRect(p.green, size = size.copy(width = size.width * part)) })
        steps.forEach { step ->
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val enter = fadeIn(UiMotion.fade()) + androidx.compose.animation.scaleIn(UiMotion.settle(), 0.5f)
                val exit = fadeOut(UiMotion.fade())
                androidx.compose.animation.AnimatedContent(
                    if (step.status == "in_progress" && works) "works" else step.status, Modifier.size(18.dp), transitionSpec = { enter togetherWith exit },
                    contentAlignment = Alignment.Center, label = "planMark",
                ) { st ->
                    if (st == "works") Box(Modifier.semantics { contentDescription = "Running" }, contentAlignment = Alignment.Center) { UiSpinner(16.dp) }
                    else {
                        val (icon, tint, label) = when (st) {
                            "completed" -> Triple(Icons.Rounded.CheckCircle, p.green, "Done")
                            "in_progress" -> Triple(Icons.Rounded.RadioButtonChecked, p.accent, "Running")
                            else -> Triple(Icons.Rounded.RadioButtonUnchecked, p.secondary, "To do")
                        }
                        Icon(icon, label, Modifier.size(17.dp), tint = tint)
                    }
                }
                val ink by androidx.compose.animation.animateColorAsState(if (step.status == "completed") p.secondary else p.label, UiMotion.fade(), label = "planInk")
                Text(step.text, style = UiTokens.footnote, color = ink)
            }
        }
    }
}

/**
 * Compact tool steps: each run of 2 or more consecutive tool calls and interleaved thinking blocks (with at least one
 * tool call), keyed by its first item. The chat and subagent steps show a run as one strip ([UiToolRun]).
 * Standalone thinking blocks, checklists (TodoWrite), and other items stay outside a run.
 */
internal fun toolRuns(items: List<ChatItem>, compact: Boolean, collapseThinking: Boolean = true): Map<String, List<ChatItem>> {
    val out = mutableMapOf<String, List<ChatItem>>()
    if (!compact) return out
    var run = mutableListOf<ChatItem>()
    fun close() { if (run.size >= 2 && run.any { it is ChatItem.Tool }) out[run.first().key] = run; run = mutableListOf() }
    for (item in items) {
        if ((item is ChatItem.Tool && !item.subagent && planSteps(item) == null && serviceStep(item) == null) || (collapseThinking && item is ChatItem.Thinking)) run += item
        else close()
    }
    close()
    return out
}

/** The rows of a list with [runs]: the first item of a run stands for the whole run, the other items of it go. */
internal fun withoutRunMembers(items: List<ChatItem>, runs: Map<String, List<ChatItem>>): List<ChatItem> {
    val hidden = runs.values.flatMap { r -> r.drop(1).map { it.key } }.toSet()
    return items.filter { it.key !in hidden }
}
