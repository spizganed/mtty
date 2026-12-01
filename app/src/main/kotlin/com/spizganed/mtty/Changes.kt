package com.spizganed.mtty

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.WrapText
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Opens the Changes screen on a folder, at a file when it is not null. The app and the bubble each give their own. */
internal val LocalOpenChanges = staticCompositionLocalOf<((path: String, file: String?) -> Unit)?> { null }

/** Puts a text into the chat box of the open chat and shows that chat. Null: no chat is open. */
internal val LocalAskAgent = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** Ours: the most lines of one hunk that show before "Show more". A big hunk stays smooth to scroll. */
private const val HUNK_LINES = 400

/** Ours: the room at the end of a list of lines, so the floating tab bar does not cover the last line. */
internal val ListFoot = 128.dp

/** Ours: the style of code lines in the diff and the file viewer. */
internal val CodeStyle @Composable get() = GlassTokens.footnote.copy(fontFamily = FontFamily.Monospace, lineHeight = 18.sp)

/** One file row of the status list: the file and the side it is on (staged or not). */
private data class Pick(val file: GitFile, val staged: Boolean)

/** A hunk action that waits for its confirm. [hunk] null: the whole file. */
private data class Pending(val file: String, val action: String, val hunk: Int?, val header: String?, val untracked: Boolean)

/**
 * The Changes screen: the git status of the repo that holds [path], then the diff of one file. Stage, unstage and revert
 * work on a file or a hunk; each asks first. [startFile] opens that file at once (a diff card of a chat).
 */
@Composable
fun ChangesScreen(mttyd: Mttyd, path: String, startFile: String?, active: Boolean = true, onOpenFile: (String) -> Unit, onBack: () -> Unit) {
    val statuses by mttyd.git.status.collectAsState()
    val status = statuses[path]
    val error by mttyd.git.error.collectAsState()
    val applied by mttyd.git.applied.collectAsState()
    var pick by remember { mutableStateOf<Pick?>(null) }
    var started by remember { mutableStateOf(false) }
    // True while the file of [startFile] shows: Back then closes the screen. A file picked from the list goes back to the list.
    var direct by remember { mutableStateOf(false) }
    LaunchedEffect(path, applied) { mttyd.git.refresh(path) }
    LaunchedEffect(Unit) { mttyd.git.error.value = null }
    // A diff card opens its file: the staged side when the file has only staged changes.
    LaunchedEffect(status) {
        val s = status ?: return@LaunchedEffect
        if (started || startFile == null || !s.repo) return@LaunchedEffect
        started = true
        val rel = s.root?.let { startFile.removePrefix("$it/") } ?: startFile
        s.files.firstOrNull { it.path == rel }?.let { pick = Pick(it, !it.unstaged); direct = true }
    }
    BackHandler(enabled = active) { if (pick != null && !direct) pick = null else onBack() }
    val reduced = Motion.reduced()
    AnimatedContent(pick, transitionSpec = { GlassMotion.push(forward = targetState != null, reduced) }, label = "changes") { pk ->
        if (pk == null || status?.root == null) ChangesList(status, error?.takeIf { it.path == path || it.path == status?.root }, onPick = { pick = it; direct = false }, onRefresh = { mttyd.git.refresh(path) }, mttyd = mttyd)
        else DiffPage(mttyd, status.root, pk, error, onOpenFile = onOpenFile)
    }
}

/** The kind of a file as one letter and its color: green for new, red for gone, the accent for a conflict. */
@Composable
private fun kindMark(kind: String): Pair<String, Color> {
    val p = glassPaletteOf()
    return when (kind) {
        "added" -> "A" to p.green
        "untracked" -> "U" to p.green
        "deleted" -> "D" to MaterialTheme.colorScheme.error
        "renamed" -> "R" to p.label
        "conflict" -> "!" to p.accent
        else -> "M" to p.secondary
    }
}

@Composable
internal fun KindBadge(kind: String) {
    val (letter, color) = kindMark(kind)
    Box(Modifier.size(28.dp).clip(Corners.small).background(color.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
        Text(letter, style = GlassTokens.footnote.copy(fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace), color = color)
    }
}

/** The words of a kind for screen readers and the detail line. */
private fun kindWord(kind: String) = when (kind) {
    "added" -> "Added"; "untracked" -> "New"; "deleted" -> "Deleted"; "renamed" -> "Renamed"; "conflict" -> "Conflict"; else -> "Changed"
}

@Composable
private fun ChangesList(status: GitStatus?, error: GitError?, onPick: (Pick) -> Unit, onRefresh: () -> Unit, mttyd: Mttyd) {
    var pending by remember { mutableStateOf<Pending?>(null) }
    val branch = status?.branch?.let { b ->
        listOfNotNull(b, status.ahead.takeIf { it > 0 }?.let { "$it ahead" }, status.behind.takeIf { it > 0 }?.let { "$it behind" }).joinToString(" · ")
    }
    GlassPage(
        "Changes", subtitle = listOfNotNull(branch, status?.root?.let(::shortPath)).joinToString(" · ").ifEmpty { null },
        actions = { GlassIconButton(Icons.Rounded.Refresh, "Load the changes again", onRefresh) },
    ) {
        error?.takeIf { it.op == "status" || it.file == null }?.let { GlassNote(it.error, error = true) }
        when {
            status == null -> GlassSkeletonRows()
            !status.repo -> GlassNote("This folder is not in a git repo. Changes shows the work of a git repo: run git init in the folder, or open a chat in a repo.")
            status.files.isEmpty() -> GlassNote("No changes. The files match the last commit.")
            else -> {
                error?.takeIf { it.file != null }?.let { GlassNote(it.error, error = true) }
                val staged = status.files.filter { it.staged }
                val unstaged = status.files.filter { it.unstaged }
                // A file moves between the groups: each group grows, shrinks, or fades when it has no row.
                GlassReveal(staged.isNotEmpty()) { GlassGroup("Staged", flat = true, footer = "These changes go into the next commit.") {
                    staged.forEach { f -> row { FileRow(f, true, onPick) { pending = Pending(f.path, "unstage", null, null, false) } } }
                } }
                GlassReveal(unstaged.isNotEmpty()) { GlassGroup("Not Staged", flat = true, footer = "Tap a file for its diff. + stages it.") {
                    unstaged.forEach { f -> row { FileRow(f, false, onPick) { pending = Pending(f.path, "stage", null, null, f.kind == "untracked") } } }
                } }
            }
        }
    }
    pending?.let { pd -> ConfirmAction(pd, onDismiss = { pending = null }) { status?.root?.let { mttyd.git.apply(it, pd.file, pd.action, pd.hunk, pd.header) }; pending = null } }
}

@Composable
private fun FileRow(f: GitFile, staged: Boolean, onPick: (Pick) -> Unit, onToggle: () -> Unit) {
    val p = glassPaletteOf()
    val name = f.path.substringAfterLast('/')
    val folder = f.path.substringBeforeLast('/', "").ifEmpty { null }
    GlassRow(
        name, detail = listOfNotNull(kindWord(f.kind), f.old?.let { "from $it" }, folder).joinToString(" · "), copy = false,
        leading = { KindBadge(f.kind) },
        trailing = {
            GlassIconButton(if (staged) Icons.Rounded.Remove else Icons.Rounded.Add, if (staged) "Unstage $name" else "Stage $name", onToggle)
        },
        onClick = { onPick(Pick(f, staged)) },
    )
}

/** The confirm of a stage, unstage or revert. A revert is red and says that it cannot be undone. */
@Composable
private fun ConfirmAction(pd: Pending, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val name = pd.file.substringAfterLast('/')
    val what = if (pd.hunk != null) "this change" else name
    val (title, text, verb) = when (pd.action) {
        "stage" -> Triple("Stage $what?", if (pd.hunk != null) "The lines of this change go into the next commit. The other changes of $name stay as they are." else "All changes of $name go into the next commit.", "Stage")
        "unstage" -> Triple("Unstage $what?", "The lines leave the next commit. The file on disk does not change.", "Unstage")
        else -> Triple(
            "Revert $what?",
            when {
                pd.untracked -> "$name is new. It moves to the mtty trash (~/.local/share/mtty/trash)."
                pd.hunk != null -> "These lines go back to the last staged or committed text. This cannot be undone."
                else -> "All changes of $name that are not staged are thrown away. This cannot be undone."
            },
            "Revert",
        )
    }
    GlassAlert(
        onDismiss, title = { Text(title) }, text = { Text(text) },
        confirm = { GlassAlertButton(verb, destructive = pd.action == "revert", main = pd.action != "revert", onClick = onConfirm) },
        dismiss = { GlassAlertButton("Cancel", onClick = onDismiss) },
    )
}

/** The width of [chars] characters in the monospace [style], so a list of lines can scroll sideways as one block. */
@Composable
internal fun monoWidth(chars: Int, style: TextStyle): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val one = remember(style, density) { measurer.measure("0000000000", style).size.width / 10f }
    return with(density) { (one * chars.coerceAtMost(4000)).toDp() }
}

@Composable
private fun DiffPage(mttyd: Mttyd, root: String, pick: Pick, error: GitError?, onOpenFile: (String) -> Unit) {
    val p = glassPaletteOf()
    val f = pick.file
    val untracked = f.kind == "untracked"
    var full by remember(f.path) { mutableStateOf(false) }
    var wrap by remember { mutableStateOf(true) }
    var pending by remember { mutableStateOf<Pending?>(null) }
    val applied by mttyd.git.applied.collectAsState()
    val loaded by mttyd.git.diff.collectAsState()
    val diff = loaded?.takeIf { it.root == root && it.file == f.path && it.staged == pick.staged && it.full == full }
    LaunchedEffect(f.path, pick.staged, full, applied) { mttyd.git.loadDiff(root, f.path, pick.staged, full) }
    // Keyed by hunk index: a stage or revert moves the hunks, so the folds start again after each action.
    val collapsed = remember(f.path, full, applied) { androidx.compose.runtime.mutableStateMapOf<Int, Boolean>() }
    val more = remember(f.path, full, applied) { androidx.compose.runtime.mutableStateMapOf<Int, Int>() }
    val name = f.path.substringAfterLast('/')
    GlassFrame(
        name, copy = false,
        subtitle = listOfNotNull(
            if (pick.staged) "Staged" else "Not staged",
            diff?.takeIf { !it.binary }?.let { "+${it.added} −${it.removed}" }, // a binary file has no lines
            f.path.substringBeforeLast('/', "").ifEmpty { null },
        ).joinToString(" · "),
        // Wrap and the whole file act on lines: a binary file has none.
        actions = {
            if (diff?.binary != true) {
                GlassIconButton(Icons.AutoMirrored.Rounded.WrapText, if (wrap) "Turn off line wrap" else "Wrap long lines", { wrap = !wrap })
                GlassIconButton(if (full) Icons.Rounded.UnfoldLess else Icons.Rounded.UnfoldMore, if (full) "Show the changes only" else "Show the whole file", { full = !full })
            }
        },
    ) {
        // The buttons wrap to a second line: a sideways scroll cut the last one at the edge with no sign that it scrolls.
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (pick.staged) GlassButton("Unstage File", icon = Icons.Rounded.Remove) { pending = Pending(f.path, "unstage", null, null, false) }
            else GlassButton("Stage File", icon = Icons.Rounded.Add) { pending = Pending(f.path, "stage", null, null, untracked) }
            if (!pick.staged) GlassButton("Revert File", icon = Icons.AutoMirrored.Rounded.Undo) { pending = Pending(f.path, "revert", null, null, untracked) }
            if (f.kind != "deleted") GlassButton("Open File", icon = Icons.Rounded.Description) { onOpenFile("$root/${f.path}") }
        }
        Spacer(Modifier.height(GlassTokens.gap))
        error?.takeIf { it.file == f.path }?.let { GlassNote(it.error, error = true) }
        // A change of the diff (the whole file, another file, a stage) cross-fades: no snap from the old lines to the new.
        Box(Modifier.weight(1f).fillMaxWidth()) {
        androidx.compose.animation.Crossfade(diff, animationSpec = GlassMotion.fade(), label = "diffBody") { diff ->
        when {
            diff == null -> GlassSkeletonRows()
            // A picture shows its new version; other binary files have no lines to show.
            diff.binary && f.kind != "deleted" && f.path.substringAfterLast('.').lowercase() in IMAGE_EXT -> Column {
                GlassNote(if (f.kind == "added" || untracked) "A new picture." else "The new version of the picture.")
                ImagePreview(mttyd, "$root/${f.path}")
            }
            diff.binary -> GlassNote("This file is not text. Git shows no lines for it.")
            diff.hunks.isEmpty() -> GlassNote(if (pick.staged) "No staged changes in this file." else "No changes that are not staged in this file.")
            else -> {
                val style = CodeStyle
                val ext = f.path.substringAfterLast('.', "").lowercase()
                val colors = syntaxColors()
                val app = LocalAppColors.current
                val widest = remember(diff) { diff.hunks.maxOf { h -> h.lines.maxOfOrNull { it.t.length } ?: 0 } }
                val digits = remember(diff) { diff.hunks.maxOf { h -> h.lines.maxOfOrNull { maxOf(it.o, it.n) } ?: 0 }.toString().length }
                val gutter = monoWidth(digits, style) + 6.dp
                val textWidth = monoWidth(widest + 2, style)
                val list = rememberLazyListState()
                // The word marks of every hunk, once for each diff (not at each redraw). A huge diff stops after 300 ms: the rest
                // keeps whole-line colours.
                val marks = remember(diff) { val end = System.currentTimeMillis() + 300; diff.hunks.map { DiffText.hunkMarks(it.lines, end) } }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val rowWidth = if (wrap) maxWidth else maxOf(maxWidth, gutter * 2 + textWidth + GlassTokens.margin * 2)
                    SelectionContainer {
                        LazyColumn(
                            Modifier.fillMaxSize().let { if (wrap) it else it.horizontalScroll(rememberScrollState()) }.let { if (wrap) it else it.width(rowWidth) },
                            state = list,
                        ) {
                            diff.hunks.forEachIndexed { hi, h ->
                                val shut = collapsed[hi] == true
                                item(key = "h$hi") {
                                    HunkHeader(
                                        h, shut, glassItem(),
                                        actions = !full && !untracked,
                                        staged = pick.staged,
                                        onToggle = { collapsed[hi] = !shut },
                                        onAction = { action -> pending = Pending(f.path, action, hi, h.header, false) },
                                    )
                                }
                                if (!shut) {
                                    val shown = more[hi] ?: HUNK_LINES
                                    val lines = h.lines.take(shown)
                                    items(lines.size, key = { "l$hi.$it" }) { li ->
                                        DiffRow(lines[li], marks[hi][li], ext, colors, app, gutter, style, wrap, glassItem())
                                    }
                                    if (h.lines.size > shown) item(key = "m$hi") {
                                        GlassButton("Show ${minOf(HUNK_LINES, h.lines.size - shown)} More Lines", glassItem().padding(horizontal = GlassTokens.margin)) { more[hi] = shown + HUNK_LINES }
                                    }
                                }
                            }
                            if (diff.truncated) item(key = "cut") { GlassNote("The diff is longer than 1 MB. The rest is cut: open the file, or see it in a terminal.") }
                            item(key = "end") { Spacer(Modifier.height(ListFoot)) }
                        }
                    }
                }
            }
        }
        }
        }
    }
    pending?.let { pd -> ConfirmAction(pd, onDismiss = { pending = null }) { mttyd.git.apply(root, pd.file, pd.action, pd.hunk, pd.header); pending = null } }
}

@Composable
private fun HunkHeader(h: DiffHunk, shut: Boolean, modifier: Modifier, actions: Boolean, staged: Boolean, onToggle: () -> Unit, onAction: (String) -> Unit) {
    val p = glassPaletteOf()
    val turn by androidx.compose.animation.core.animateFloatAsState(if (shut) -90f else 0f, GlassMotion.settle(), label = "hunkTurn")
    Row(
        modifier.fillMaxWidth().padding(top = 8.dp).background(p.label.copy(alpha = 0.06f))
            .clickable(role = Role.Button, onClickLabel = if (shut) "Show the lines" else "Hide the lines", onClick = onToggle)
            .heightIn(min = GlassTokens.hit).padding(start = GlassTokens.margin, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Rounded.ExpandMore, null, Modifier.size(20.dp).rotate(turn), tint = p.secondary)
        val range = h.header.substringAfter("@@ ").substringBefore(" @@")
        Text(
            listOf(range, h.section).filter { it.isNotBlank() }.joinToString("  "), Modifier.weight(1f),
            style = GlassTokens.caption1.copy(fontFamily = FontFamily.Monospace), color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (actions) {
            if (staged) GlassButton("Unstage") { onAction("unstage") }
            else {
                GlassButton("Stage") { onAction("stage") }
                GlassButton("Revert", destructive = true) { onAction("revert") }
            }
        }
    }
}

/** One line of a diff: the old and new numbers, the sign, then the text with code colors and the word marks. */
@Composable
private fun DiffRow(l: DiffLine, marks: List<IntRange>?, ext: String, colors: SyntaxColors, app: AppColors, gutter: Dp, style: TextStyle, wrap: Boolean, modifier: Modifier) {
    val p = glassPaletteOf()
    val ground = when (l.k) { '+' -> app.diffAdd; '-' -> app.diffRemove; else -> Color.Transparent }
    // A word mark is the same tone, stronger: the line color at full strength over the line ground.
    val mark = when (l.k) { '+' -> p.green.copy(alpha = 0.35f); '-' -> MaterialTheme.colorScheme.error.copy(alpha = 0.35f); else -> Color.Transparent }
    val text = remember(l, marks, colors) {
        val base = highlight(l.t, ext, colors)
        if (marks.isNullOrEmpty()) base else buildAnnotatedString {
            append(base)
            marks.forEach { r -> if (r.first < l.t.length) addStyle(SpanStyle(background = mark), r.first, minOf(r.last + 1, l.t.length)) }
        }
    }
    val numbers = p.secondary.copy(alpha = 0.7f)
    Row(modifier.fillMaxWidth().background(ground).padding(horizontal = 4.dp)) {
        Text(if (l.o > 0) "${l.o}" else "", Modifier.width(gutter), style = style, color = numbers, textAlign = TextAlign.End)
        Text(if (l.n > 0) "${l.n}" else "", Modifier.width(gutter), style = style, color = numbers, textAlign = TextAlign.End)
        Text(
            if (l.k == ' ') " " else l.k.toString(), Modifier.width(16.dp).padding(start = 4.dp), style = style,
            color = when (l.k) { '+' -> p.green; '-' -> MaterialTheme.colorScheme.error; else -> numbers },
        )
        Text(text.ifEmptyLine(), Modifier.weight(1f).padding(end = GlassTokens.margin), style = style, color = p.label, softWrap = wrap)
    }
}

/** An empty line keeps its height. */
private fun AnnotatedString.ifEmptyLine() = if (isEmpty()) AnnotatedString(" ") else this
