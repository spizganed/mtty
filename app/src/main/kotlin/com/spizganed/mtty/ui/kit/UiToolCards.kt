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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Construction
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.QuestionAnswer
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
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

/**
 * A tool call: a capsule with the icon of the tool, its name and first argument, and its state at the end (a spinner while it
 * runs, a green check when done, a red mark on an error) with a chevron. A tap opens it in place and shows what ran, what came
 * back and the facts ([ToolDetails]). A second tap closes it. The height change is animated. [flat]: a plain row of an open run.
 * The picture that it read is under it ([StepPictures]); the run shows the ones of its flat rows.
 */
@Composable
internal fun UiToolCapsule(item: ChatItem.Tool, p: UiTokens.Palette, held: Boolean = false, flat: Boolean = false) {
    if (flat) ToolCapsule(item, p, held, true) else StepPictures(listOf(item)) { ToolCapsule(item, p, held, false) }
}

/** [content] (a step or a run) with the pictures that [tools] read under it, as the pictures of a message. */
@Composable
private fun StepPictures(tools: List<ChatItem.Tool>, content: @Composable () -> Unit) {
    val mttyd = LocalMttyd.current
    val pics = tools.filter { !it.error }.mapNotNull(::pictureOf).distinct()
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        content()
        if (pics.isNotEmpty() && mttyd != null) UiImageRow(pics, mttyd, start = true)
    }
}

@Composable
private fun ToolCapsule(item: ChatItem.Tool, p: UiTokens.Palette, held: Boolean, flat: Boolean) {
    var open by androidx.compose.runtime.saveable.rememberSaveable(item.id) { mutableStateOf(false) }
    val error = MaterialTheme.colorScheme.error
    Column(
        Modifier.animateContentSize(if (open) UiMotion.settle() else UiMotion.collapse())
            .then(if (flat) Modifier.fillMaxWidth() else Modifier.clip(RoundedCornerShape(if (open) UiTokens.groupRadius else 50.dp)).background(p.label.copy(alpha = 0.08f)).padding(horizontal = UiTokens.margin)),
        verticalArrangement = Arrangement.Center,
    ) {
        // Only the header row folds the capsule: the open content below takes a long press to select its text.
        Row(
            Modifier.then(if (open || flat) Modifier.fillMaxWidth() else Modifier)
                .foldTap(if (open) "Close the tool call" else "Open the tool call") { open = !open }.heightIn(min = UiTokens.capsuleMin).padding(vertical = Space.sm),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ToolBadge(taskIcon(item), p, !held && toolRunning(item))
            val plain = AppTheme.stepWords == StepWords.Plain
            val title = if (plain || serviceStep(item) != null) (if (held) "Waits for you" else toolPhrase(item)) else item.name
            val collapsed = if (plain) plainDetail(item) else summary(item, null)
            // The words may be long ("Reading a_long_name.kt"): they give way before the state mark.
            // When open, the title spans the full header bar on top of the expanded tool details.
            UiSwapText(title, UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), p.label, if (open) Modifier.weight(1f) else if (collapsed.isEmpty()) Modifier.weight(1f, fill = false) else Modifier)
            if (!open && collapsed.isNotEmpty()) Text(collapsed, Modifier.weight(1f, fill = false), style = UiTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!open) editTexts(item)?.let { (a, b) ->
                val counts by androidx.compose.runtime.produceState<Pair<Int, Int>?>(null, a, b) {
                    value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        val d = DiffText.lineDiff(if (a.isEmpty()) emptyList() else DiffText.lines(a), DiffText.lines(b))
                        d.count { it.k == '+' } to d.count { it.k == '-' }
                    }
                }
                counts?.let { (added, removed) ->
                    Text("+$added", style = UiTokens.footnote, color = p.green)
                    Text("−$removed", style = UiTokens.footnote, color = error)
                }
            }
            val monitorOrCron = isMonitorTool(item) || item.name == "CronCreate"
            var longRunning by remember(item.id, item.ts) {
                mutableStateOf(item.ts != null && System.currentTimeMillis() - item.ts >= LONG_TOOL_MS)
            }
            if (!monitorOrCron && toolRunning(item) && item.ts != null && !longRunning) {
                androidx.compose.runtime.LaunchedEffect(item.id, item.ts) {
                    val wait = (item.ts + LONG_TOOL_MS - System.currentTimeMillis()).coerceAtLeast(0L)
                    kotlinx.coroutines.delay(wait)
                    longRunning = true
                }
            }
            if (!held && toolRunning(item) && (monitorOrCron || longRunning)) UiTaskClock(item, p)
            ToolState(toolRunning(item), item.error, open, p, held)
        }
        if (open) {
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(p.label.copy(alpha = 0.08f)))
            Box(Modifier.height(Space.xs))
            ToolDetails(item, p)
        }
    }
}

/**
 * The icon of a tool call (the tool kind, not its state). It moves only while the step runs ([running]): the hourglass turns over
 * and rests, every other icon breathes. The motion lives in the draw layer, so it composes nothing.
 * The terminal icon of a plain command stays still: the hammer at the end moves already (the user asked).
 */
@Composable
private fun ToolBadge(icon: androidx.compose.ui.graphics.vector.ImageVector, p: UiTokens.Palette, running: Boolean = false) {
    val turns = icon == Icons.Rounded.HourglassTop
    val clock = if (running && icon != UiIcons.Terminal && !Motion.reduced()) rememberMarkClock(true, if (turns) 2200 else 1100) else null
    val tint by androidx.compose.animation.animateColorAsState(if (running) p.accent else p.label, UiMotion.fade(), label = "toolBadgeTint")
    Box(
        Modifier.size(UiTokens.toolBadge).graphicsLayer {
            val t = clock?.value ?: return@graphicsLayer
            if (turns) {
                val q = t * 4
                rotationZ = when { q < 1 -> 0f; q < 2 -> 180f * (q - 1); q < 3 -> 180f; else -> 180f * (q - 2) }
            } else {
                val wave = kotlin.math.sin(t * 2f * Math.PI.toFloat())
                val pulse = 0.5f - 0.5f * kotlin.math.cos(t * 2f * Math.PI.toFloat())
                alpha = 0.65f + 0.35f * (1f - pulse)
                scaleX = 0.88f + 0.24f * pulse
                scaleY = scaleX
                rotationZ = wave * 11f
            }
        }, contentAlignment = Alignment.Center,
    ) {
        androidx.compose.animation.Crossfade(icon, animationSpec = UiMotion.fade(), label = "toolIcon") { Icon(it, null, Modifier.size(UiTokens.toolGlyph), tint = tint) }
    }
}

/**
 * The state of a tool call or a run, at the end of its capsule: a spinner while it runs, a green check when done, a red mark on
 * an error (the color rule), then a chevron that turns when it is [open]. The state changes cross-fade.
 */
@Composable
private fun ToolState(running: Boolean, error: Boolean, open: Boolean, p: UiTokens.Palette, held: Boolean = false) {
    val red = MaterialTheme.colorScheme.error
    val spec = UiMotion.fade<Float>()
    var wasRunning by remember { mutableStateOf(running) }
    if (running) wasRunning = true
    androidx.compose.animation.Crossfade(when { held -> 3; running -> 0; error -> 2; else -> 1 }, animationSpec = spec, label = "toolState") { st ->
        when (st) {
            0 -> ToolHammerMark(UiTokens.toolIcon)
            1 -> AnimatedCheckMark(UiTokens.toolIcon, p.green, animate = wasRunning)
            3 -> Icon(UiIcons.Ask, "Waits for you", Modifier.size(UiTokens.toolIcon), tint = p.accent)
            else -> AnimatedErrorXMark(UiTokens.toolIcon, red, animate = wasRunning)
        }
    }
    val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, UiMotion.settle(), label = "toolChevron")
    Icon(Icons.Rounded.ExpandMore, null, Modifier.size(UiTokens.toolIcon).graphicsLayer { rotationZ = turn }, tint = p.secondary)
}

/** Text in an inset box, darker than the capsule. */
@Composable
private fun ToolInset(text: String, style: androidx.compose.ui.text.TextStyle, color: Color, p: UiTokens.Palette) {
    SelectionContainer {
        Text(text, Modifier.fillMaxWidth().clip(Corners.medium).background(p.content.copy(alpha = UiTokens.INSET)).padding(horizontal = 10.dp, vertical = 8.dp), style = style, color = color)
    }
}

/**
 * The inside of an open tool call: what the agent asked for and what came back in one block, as in a terminal, then one quiet line
 * of facts (the time, how long it took, the lines, the small arguments). A long output shows [TOOL_LINES] lines and opens with a tap.
 */
@Composable
private fun ToolDetails(item: ChatItem.Tool, p: UiTokens.Palette) {
    val mono = UiTokens.footnote.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
    val error = MaterialTheme.colorScheme.error
    val edit = editTexts(item)
    val parts = remember(item.input, item.name) { toolParts(item) }
    val result = item.result?.trim('\n')
    Column(Modifier.fillMaxWidth().padding(bottom = Space.md), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        parts.about?.let { Text(it, style = UiTokens.footnote, color = p.secondary) }
        Column(Modifier.fillMaxWidth().clip(Corners.medium).background(p.content.copy(alpha = UiTokens.INSET))) {
            parts.asked?.let { ToolText((if (item.name == "Bash") "$ " else "") + it, it, "Copy what ran", mono, p.label) }
            parts.long.forEach { (k, v) -> ToolText("$k: ${v.take(TOOL_TEXT_MAX)}", v, "Copy $k", mono, p.label) }
            // The answer to an edit says only that it worked: the diff below tells more. A picture is under the step.
            if (!(edit != null || pictureOf(item) != null) || item.error || result == null) {
                if (parts.asked != null || parts.long.isNotEmpty()) Box(Modifier.fillMaxWidth().height(1.dp).background(p.edge))
                if (result.isNullOrBlank()) Text(if (result == null) "Running" else "No output", Modifier.padding(horizontal = Space.md, vertical = Space.sm), style = mono, color = p.secondary)
                else ToolOutput(result, tail = item.name == "Bash", mono, if (item.error) error else p.secondary, p)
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

/** The output of a tool call. [tail]: the end of it counts (a command says at the end how it went). */
@Composable
private fun ToolOutput(text: String, tail: Boolean, style: androidx.compose.ui.text.TextStyle, color: Color, p: UiTokens.Palette) {
    var all by remember { mutableStateOf(false) }
    val lines = remember(text) { text.lines() }
    val cut = lines.size > TOOL_LINES + 2
    val shown = if (cut && !all) (if (tail) lines.takeLast(TOOL_LINES) else lines.take(TOOL_LINES)).joinToString("\n") else text
    val more: @Composable () -> Unit = {
        if (cut) Text(
            if (all) "Show less" else "Show all ${lines.size} lines",
            Modifier.fillMaxWidth().foldTap(if (all) "Show less" else "Show all lines") { all = !all }.padding(horizontal = Space.md, vertical = Space.md),
            style = UiTokens.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.accentText,
        )
    }
    if (tail) more()
    ToolText(if (tail) shown.takeLast(TOOL_ALL_MAX) else shown.take(TOOL_ALL_MAX), text, "Copy the output", style, color)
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

/** Ours: the lines of an output that show before "Show all", and the most characters after it. */
private const val TOOL_LINES = 12
private const val TOOL_ALL_MAX = 40_000

/**
 * The picture that a tool call read, or null: a Read of an image file (tools.js gives every agent the Read name and file_path). The
 * picture of the result is what the agent saw; the file can be another one by now.
 */
internal fun pictureOf(t: ChatItem.Tool): String? = t.input["file_path"]?.takeIf { t.name == "Read" && GLASS_IMAGE.containsMatchIn(it) }?.let { t.images.firstOrNull() ?: it }

/** The words after a plain title: only what the title does not say (the description of a command, the words of a search). */
private fun plainDetail(t: ChatItem.Tool) = when (t.name) {
    "Bash" -> t.input["description"].orEmpty().lineSequence().first()
    "Read", "Edit", "MultiEdit", "NotebookEdit", "Write", "WebFetch", "Skill" -> ""
    else -> summary(t, null)
}

/**
 * What a finished turn changed, under its last reply: the number of files with the lines added and removed. A tap opens the files,
 * a tap on a file its diff.
 */
@Composable
internal fun UiTurnChanges(changes: List<FileChange>, p: UiTokens.Palette, session: String) {
    var open by remember(changes.first().path) { mutableStateOf(false) }
    var all by remember(changes.first().path) { mutableStateOf(false) }
    val shape = RoundedCornerShape(UiTokens.fieldRadius)
    Column(Modifier.fillMaxWidth().clip(shape).background(p.group).border(UiTokens.sheetBorderWidth, p.edge, shape).animateContentSize(if (open) UiMotion.settle() else UiMotion.collapse())) {
        Row(
            Modifier.fillMaxWidth().foldTap(if (open) "Hide the changes" else "Show the changes") { open = !open }
                .heightIn(min = UiTokens.rowHeight).padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap),
        ) {
            Text(if (changes.size == 1) "${changes[0].name} changed" else "${changes.size} files changed", Modifier.weight(1f), style = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ChangeCount(changes.sumOf { it.added }, changes.sumOf { it.removed }, p, cut = changes.any { it.cut })
            UiSwapText(if (open) "Hide" else "View", UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), p.accentText)
        }
        if (open) changes.take(if (all) changes.size else TURN_FILES).forEach { c ->
            var diff by remember(c.path) { mutableStateOf(changes.size == 1) }
            if (changes.size > 1) Row(
                Modifier.fillMaxWidth().foldTap(if (diff) "Hide the change" else "Show the change") { diff = !diff }
                    .heightIn(min = UiTokens.rowHeight).padding(horizontal = UiTokens.margin),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap),
            ) {
                Text(c.name, Modifier.weight(1f), style = UiTokens.subhead, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ChangeCount(c.added, c.removed, p, cut = c.cut)
            }
            if (diff) Column(Modifier.padding(horizontal = UiTokens.gap).padding(bottom = UiTokens.gap)) {
                if (c.checkpoint == null) c.edits.forEach { (a, b) -> EditDiff(a, b, c.path) } else ComparedDiff(session, c.checkpoint, c.path)
            }
        }
        if (open && !all && changes.size > TURN_FILES) UiActionRow("Show All ${changes.size} Files") { all = true }
    }
}

/** Ours: the files of a turn that show before "Show All". */
private const val TURN_FILES = 12

/** The change of one file over a whole turn. Its text comes from mttyd. */
@Composable
private fun ComparedDiff(session: String, checkpoint: String, path: String) {
    val mttyd = LocalMttyd.current ?: return
    val diffs by mttyd.rewind.diffs.collectAsState()
    val d = diffs[checkpoint to path]
    androidx.compose.runtime.LaunchedEffect(checkpoint, path, d == null) { mttyd.rewind.askDiff(session, checkpoint, path) }
    when {
        d == null -> UiSkeletonRows(1)
        d.error != null -> UiNote(d.error)
        else -> EditDiff(d.before, d.after, path)
    }
}

@Composable
private fun ChangeCount(added: Int, removed: Int, p: UiTokens.Palette, cut: Boolean = false) {
    if (added > 0) Text("+$added" + if (cut) " or more" else "", style = UiTokens.footnote, color = p.green)
    if (removed > 0) Text("−$removed", style = UiTokens.footnote, color = MaterialTheme.colorScheme.error)
}

/** Ours: the widest the title of a run gets when more words follow it. */
private val RUN_TITLE_MAX = 200.dp

/** The icon of a tool by its name (tools.js maps every agent to the Claude Code names). */
internal fun toolIcon(name: String) = when (name) {
    "Bash", "BashOutput", "KillShell", "KillBash" -> UiIcons.Terminal
    "Read" -> Icons.Rounded.Description
    "Edit", "MultiEdit", "NotebookEdit" -> UiIcons.Pen
    "Write" -> Icons.Rounded.NoteAdd
    "Grep", "Glob", "ToolSearch" -> Icons.Rounded.Search
    "WebFetch", "WebSearch" -> Icons.Rounded.Language
    "Task", "Agent" -> UiIcons.Helper
    "SendMessage" -> UiIcons.Chat
    "AskUserQuestion" -> Icons.Rounded.QuestionAnswer
    "TodoWrite", "EnterPlanMode", "ExitPlanMode" -> Icons.Rounded.Checklist
    "Monitor" -> Icons.Rounded.Sensors
    "CronCreate", "CronDelete", "CronList" -> UiIcons.Clock
    "Skill" -> Icons.Rounded.AutoAwesome
    else -> if (name.startsWith("mcp__")) Icons.Rounded.Extension else UiIcons.Tools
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
            val styled = shown.map { (origIdx, l) ->
                if (l.k == '~') return@map androidx.compose.ui.text.AnnotatedString("⋯")
                val base = highlight(l.t, ext, colors)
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
    Column(Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(UiTokens.fieldRadius))) {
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

/** A run of tool calls and interleaved thinking in Compact mode: one capsule with the step count. A tap opens it and shows each item in order. The pictures that its steps read are under it. */
@Composable
internal fun UiToolRun(run: List<ChatItem>, p: UiTokens.Palette, held: Boolean = false) {
    val tools = run.filterIsInstance<ChatItem.Tool>()
    StepPictures(tools) { ToolRun(run, tools, p, held) }
}

@Composable
private fun ToolRun(run: List<ChatItem>, tools: List<ChatItem.Tool>, p: UiTokens.Palette, held: Boolean) {
    var open by remember(run.first().key) { mutableStateOf(false) }
    val plain = AppTheme.stepWords == StepWords.Plain
    val (title, more) = remember(run, plain, held) { if (plain) (if (held) "Waits for you" to runPhrase(tools.filter { it.result != null }.ifEmpty { tools }).first else runPhrase(tools)) else (if (tools.size == 1) "1 step" else "${tools.size} steps") to runNames(tools) }
    // It opens with the settle spring and closes faster, with no overshoot.
    // Open, the steps are plain rows on the one card of the run.
    Column(
        Modifier.then(if (open) Modifier.fillMaxWidth(LocalCardWidth.current) else Modifier).animateContentSize(if (open) UiMotion.settle() else UiMotion.collapse())
            .clip(if (open) RoundedCornerShape(UiTokens.groupRadius) else Corners.pill).background(p.label.copy(alpha = 0.08f)).padding(horizontal = UiTokens.margin),
    ) {
        Row(
            Modifier.then(if (open) Modifier.fillMaxWidth() else Modifier)
                .foldTap(if (open) "Close the tool calls" else "Open the tool calls") { open = !open }.heightIn(min = UiTokens.capsuleMin).padding(vertical = Space.sm),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ToolBadge(runIcon(tools), p, !held && tools.any(::toolRunning))
            UiSwapText(title, UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), p.label, if (open && more.isEmpty()) Modifier.weight(1f) else if (more.isEmpty()) Modifier.weight(1f, fill = false) else Modifier.widthIn(max = RUN_TITLE_MAX))
            if (more.isNotEmpty()) Text(more, if (open) Modifier.weight(1f) else Modifier.weight(1f, fill = false), style = UiTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ToolState(tools.any(::toolRunning), tools.any { it.error }, open, p, held)
        }
        if (open) run.forEach { item ->
            when (item) {
                // One step: the head of the run says its name already.
                is ChatItem.Tool -> if (tools.size == 1) ToolDetails(item, p) else UiToolCapsule(item, p, flat = true)
                is ChatItem.Thinking -> UiThinkingCapsule(item, item.id == "live-think", p, flat = true)
                else -> {}
            }
        }
    }
}

/** The name of a Bash tool in one line, for the chip and the sheet: its description, else its command without a leading `cd`. */
internal fun shellName(t: ChatItem.Tool) =
    (t.input["description"] ?: shellParts(t.input["command"].orEmpty()).second).lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "Bash" }

private val LEADING_CD = Regex("""^\s*cd\s+("[^"]+"|'[^']+'|[^\s;&]+)\s*(?:;|&&)\s*""")

/** A shell command split into the folder of a leading `cd DIR;` or `cd DIR &&` (null when it has none) and the rest. */
internal fun shellParts(command: String): Pair<String?, String> {
    val m = LEADING_CD.find(command) ?: return null to command.trim()
    return m.groupValues[1].trim('"', '\'') to command.substring(m.range.last + 1).trim()
}

/** The output file that Claude Code names in the result of a background command, or null for any other result. */
internal fun shellOutputFile(result: String?): String? =
    result?.let { Regex("""Output is being written to: (\S+?)\.?(?:\s|$)""").find(it)?.groupValues?.get(1) }

/**
 * The active background tasks, monitors, and long-running (>10s) foreground tools: shells (Bash with run_in_background),
 * monitors (`Monitor`, `ScheduleWakeup`, `Bash` running `sleep`/`time.sleep`/`timeout`), scheduled jobs (`CronCreate`),
 * and any non-subagent foreground tool running for at least [LONG_TOOL_MS].
 */
internal fun backgroundTasks(items: List<ChatItem>, session: Session?, now: Long = System.currentTimeMillis()): List<ChatItem.Tool> {
    if (session == null) return emptyList()
    val ids = session.shellTools.toSet() + session.cronTools
    val lastTurnIdx = items.indexOfLast { it is ChatItem.User || (it is ChatItem.Reply && it.text.isNotBlank()) }
    // A message that still waits does not end a call that runs.
    val lastCallIdx = items.indexOfLast { (it is ChatItem.User && !it.id.startsWith(PENDING)) || (it is ChatItem.Reply && it.text.isNotBlank()) }
    return items.withIndex().mapNotNull { (idx, item) ->
        val t = item as? ChatItem.Tool ?: return@mapNotNull null
        val fg = session.busy && session.prompt == null && !t.subagent && toolRunning(t) && t.input["run_in_background"] != "true"
        val fgMonitor = fg && isMonitorTool(t)
        val fgLong = fg && idx > lastCallIdx && t.ts != null && now - t.ts >= LONG_TOOL_MS
        val activeWakeup = t.name == "ScheduleWakeup" && idx > lastTurnIdx && (taskExpiryMs(t, now)?.let { it > now } == true)
        if (t.id in ids || fgMonitor || fgLong || activeWakeup) t else null
    }
}

/** Next timestamp (ms) when a running foreground non-subagent tool reaches [LONG_TOOL_MS] or an active `ScheduleWakeup` expires, or null. */
internal fun nextLongToolAt(items: List<ChatItem>, session: Session?, now: Long = System.currentTimeMillis()): Long? {
    if (session == null) return null
    val ids = session.shellTools.toSet() + session.cronTools
    val lastTurnIdx = items.indexOfLast { it is ChatItem.User || (it is ChatItem.Reply && it.text.isNotBlank()) }
    // A message that still waits does not end a call that runs.
    val lastCallIdx = items.indexOfLast { (it is ChatItem.User && !it.id.startsWith(PENDING)) || (it is ChatItem.Reply && it.text.isNotBlank()) }
    return items.withIndex().mapNotNull { (idx, item) ->
        val t = item as? ChatItem.Tool ?: return@mapNotNull null
        when {
            t.name == "ScheduleWakeup" && idx > lastTurnIdx -> taskExpiryMs(t, now)?.takeIf { it > now }
            session.busy && idx > lastCallIdx && !t.subagent && toolRunning(t) && t.input["run_in_background"] != "true" && t.id !in ids && !isMonitorTool(t) && t.ts != null && now - t.ts < LONG_TOOL_MS ->
                t.ts + LONG_TOOL_MS
            else -> null
        }
    }.minOrNull()
}

/** The job id of a CronCreate result and whether it repeats, or null for any other text. */
internal fun cronJob(result: String?): Pair<String, Boolean>? =
    result?.let { Regex("""Scheduled (recurring |one-shot )?job (\w+)""").find(it) }?.let { it.groupValues[2] to (it.groupValues[1] == "recurring ") }

/** The schedule that Claude Code names in a CronCreate result ("Every hour at :07"), else the cron expression of the call. */
private fun cronSchedule(t: ChatItem.Tool) =
    t.result?.let { Regex("""job \w+ \(([^)]*)\)""").find(it)?.groupValues?.get(1) } ?: t.input["cron"].orEmpty()

/** The name of a background task or monitor in one line, for the chip and the sheet. */
internal fun taskTitle(t: ChatItem.Tool) = when (t.name) {
    "Monitor" -> t.input["description"]?.lineSequence()?.firstOrNull()?.trim()?.ifBlank { null } ?: "Monitor"
    "ScheduleWakeup" -> t.input["reason"]?.lineSequence()?.firstOrNull()?.trim()?.ifBlank { null } ?: "Monitor"
    "CronCreate" -> cronSchedule(t).ifBlank { "Scheduled job" }
    "Bash" -> shellName(t)
    else -> t.name
}

internal fun taskIcon(t: ChatItem.Tool) = when {
    serviceStep(t) != null -> if (serviceStep(t)?.second == "tailscale") UiIcons.Tunnel else UiIcons.Servers
    isBuild(t) -> Icons.Rounded.Construction
    isMonitorTool(t) -> Icons.Rounded.HourglassTop // it waits
    else -> toolIcon(t.name)
}

/** The icon of a run of steps: the step that its words name first ([runPhrase]). */
internal fun runIcon(tools: List<ChatItem.Tool>) = taskIcon(leadStep(tools))

/** The look of what runs now, under the title bar at the start ([RunningPill], [ScreenPill]): a mark that moves, then words. */
@Composable
internal fun TopPill(action: String, onClick: () -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val p = uiPaletteOf()
    Row(
        Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.hit).clip(Corners.pill).background(p.menu).border(1.dp, p.edge, Corners.pill)
            .clickable(role = Role.Button, onClickLabel = action, onClick = onClick).padding(start = Space.md, end = UiTokens.margin)
            .animateContentSize(UiMotion.settle()),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm), content = content,
    )
}

/**
 * What runs for long ([backgroundTasks]), under the title bar at the start, across from the helpers button: a ring, the name and
 * the time. The ring fills when the end is known, else it turns. A tap opens the sheet with all of them.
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
        TopPill("Show what runs", onClick) {
            val end = if (shown.size == 1 && first.name != "CronCreate") taskExpiryMs(first, now * 1000) else null
            val from = first.ts
            if (end != null && from != null && end > from) androidx.compose.material3.CircularProgressIndicator(
                { ((now * 1000 - from).toFloat() / (end - from)).coerceIn(0f, 1f) }, Modifier.size(UiTokens.compactMark),
                color = p.accent, trackColor = p.label.copy(alpha = 0.12f), strokeWidth = 2.5.dp,
            ) else UiSpinner(UiTokens.compactMark)
            val label = if (shown.size == 1) taskTitle(first) else if (shown.all(::isMonitorTool)) "${shown.size} monitors" else "${shown.size} tasks"
            Text(label, Modifier.widthIn(max = UiTokens.menuTitle), style = UiTokens.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            UiTaskClock(shown.filter { it.ts != null }.minByOrNull { it.ts!! } ?: first, p)
        }
    }
}

/**
 * The background tasks, in a sheet, each on its own card. Each one: its icon badge, name, what it is, its timer ([taskClock]), a
 * spinner and a chevron, and the command (a shell without the leading `cd`, a monitor) or the prompt (a scheduled job) in an
 * inset box. A tap opens the whole text and the facts.
 * The note of Claude Code ("Command running in background with ID ...") does not show: the output file is the part of it that helps.
 */
@Composable
internal fun UiShells(shells: List<ChatItem.Tool>) {
    val p = uiPalette()
    val mono = UiTokens.footnote.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
    val now by rememberNow(shells.isNotEmpty())
    Column(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin).padding(bottom = Space.lg).verticalScroll(rememberScrollState())) {
        if (shells.isEmpty()) UiNote("No task runs in the background.")
        else UiGroup(separate = true) {
            shells.forEach { t ->
                row {
                    var open by remember(t.id) { mutableStateOf(false) }
                    val cron = t.name == "CronCreate"
                    val (dir, command) = if (cron) null to t.input["prompt"].orEmpty() else shellParts(t.input["command"].orEmpty())
                    val file = if (cron) null else shellOutputFile(t.result)
                    val output = t.result?.takeIf { t.name == "Bash" && file == null && it.isNotBlank() }
                    val what = when {
                        t.name == "Monitor" -> "Monitor · watches the output"
                        t.name == "ScheduleWakeup" -> "Monitor · scheduled wakeup"
                        isMonitorTool(t) -> "Monitor · waiting"
                        t.name == "CronCreate" -> if (cronJob(t.result)?.second == false) "Scheduled once" else "Scheduled job · repeats"
                        t.name == "Bash" -> listOfNotNull(dir?.trimEnd('/')?.substringAfterLast('/')?.ifEmpty { dir }, "Shell · running").joinToString(" · ")
                        else -> "Tool · running"
                    }
                    Column(
                        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (open) "Show less" else "Show the whole text") { open = !open }
                            .animateContentSize(UiMotion.drawerClose()).padding(UiTokens.margin),
                        verticalArrangement = Arrangement.spacedBy(Space.sm),
                    ) {
                        // The head keeps one shape open or closed: the badge, two lines of title, the kind, the timer and the state.
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                            ToolBadge(taskIcon(t), p, running = true)
                            Column(Modifier.weight(1f)) {
                                Text(taskTitle(t), style = UiTokens.body.copy(fontWeight = FontWeight.SemiBold), color = p.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(what, style = UiTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            // The timer: how long it runs, or the next run of a scheduled job. Tabular digits, so it does not jitter.
                            taskClock(t, now * 1000)?.let { clock ->
                                val timed = isMonitorTool(t) || t.name == "CronCreate"
                                Text(
                                    clock,
                                    Modifier.clip(Corners.pill)
                                        .background((if (timed) p.accent else p.label).copy(alpha = 0.12f))
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                    style = UiTokens.caption1.copy(fontFeatureSettings = "tnum", fontWeight = FontWeight.Medium),
                                    color = if (timed) p.accent else p.secondary, maxLines = 1,
                                )
                            }
                            ToolState(running = true, error = false, open = open, p = p)
                        }
                        // Every text is in the same inset box; open, each one is selectable and wraps in its box.
                        if (command.isNotBlank()) {
                            if (open) ShellFact(if (cron) "Prompt" else "Command", command, if (cron) UiTokens.footnote else mono, p)
                            else Text(
                                command, Modifier.fillMaxWidth().clip(Corners.medium).background(p.content.copy(alpha = UiTokens.INSET)).padding(horizontal = 10.dp, vertical = 8.dp),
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

/** The share of the row width that a reply, a thought and a task notice take. The chat leaves a ragged edge on the end side; the subagent screen reads full width. */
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
 * runs now, grey is still to do (the color rule). An update of the plan changes the card in place (same call id).
 */
@Composable
internal fun UiPlanCard(steps: List<PlanStep>, p: UiTokens.Palette) {
    val done = steps.count { it.status == "completed" }
    Column(
        Modifier.animateContentSize(UiMotion.settle()).clip(RoundedCornerShape(UiTokens.groupRadius)).background(p.label.copy(alpha = 0.08f))
            .semantics(mergeDescendants = true) {}.padding(horizontal = UiTokens.margin, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.Checklist, null, Modifier.size(18.dp), tint = p.secondary)
            Text("Plan", style = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
            Text("$done of ${steps.size} done", style = UiTokens.footnote, color = p.secondary)
        }
        steps.forEach { step ->
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val (icon, tint, label) = when (step.status) {
                    "completed" -> Triple(Icons.Rounded.CheckCircle, p.green, "Done")
                    "in_progress" -> Triple(Icons.Rounded.RadioButtonChecked, p.accent, "Running")
                    else -> Triple(Icons.Rounded.RadioButtonUnchecked, p.secondary, "To do")
                }
                Icon(icon, label, Modifier.size(18.dp).padding(top = 1.dp), tint = tint)
                Text(step.text, style = UiTokens.footnote, color = if (step.status == "completed") p.secondary else p.label)
            }
        }
    }
}

/**
 * Compact tool steps: each run of 2 or more consecutive tool calls and interleaved thinking blocks (with at least one
 * tool call), keyed by its first item. The chat and subagent steps show a run as one capsule ([UiToolRun]).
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
