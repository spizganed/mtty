package com.spizganed.mtty

import android.content.ClipData
import android.content.ClipboardManager
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.WrapText
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The file names that the viewer shows as a picture (mttyd `image`, attachments.js IMAGE_MIME). */
internal val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")

/** Ours: the largest file that the editor opens. A bigger one stays read only: one text field with more text is slow. */
private const val EDIT_MAX = 256 * 1024

/** Ours: a pause in typing this long starts a new undo step. */
private const val UNDO_PAUSE_MS = 800L

/** Ours: the most undo steps the editor keeps. */
private const val UNDO_MAX = 200

/** The way a file shows. */
private enum class ViewMode { Code, Rendered, Pretty }

/**
 * A file as a page: the name as the title, a path bar that stays, then the lines with numbers and code colors.
 * Find in the file, go to a line, soft wrap, a Markdown and a JSON view, images, a line range to copy or to ask the agent
 * about, and a small editor (edit, undo, save). Long files draw lazily; mttyd cuts a file at 1 MB.
 */
@Composable
internal fun FileViewer(mttyd: Mttyd, f: FileView, canEdit: Boolean, onExport: () -> Unit, onDelete: () -> Unit, startLine: Int? = null) {
    val p = glassPaletteOf()
    val view = LocalView.current
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
    fun copy(label: String, text: String) {
        view.context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }
    val ext = f.path.substringAfterLast('.', "").lowercase()
    val image = ext in IMAGE_EXT
    val markdown = ext in setOf("md", "markdown")
    val pretty = remember(f.text) { if (ext == "json" && !f.truncated) DiffText.prettyJson(f.text) else null }
    // A link to a line opens the source: the line numbers count the lines of the file, not of a pretty or rendered view.
    var mode by remember(f.path) { mutableStateOf(if (startLine != null) ViewMode.Code else if (markdown) ViewMode.Rendered else if (pretty != null) ViewMode.Pretty else ViewMode.Code) }
    var wrap by remember { mutableStateOf(prefs.getBoolean("files_wrap", true)) }
    var finding by remember(f.path) { mutableStateOf(false) }
    var query by remember(f.path) { mutableStateOf("") }
    var caseSensitive by remember { mutableStateOf(false) }
    var hit by remember(f.path) { mutableIntStateOf(0) }
    var goTo by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var editing by remember(f.path) { mutableStateOf(false) }
    // A line range picked by taps on the line numbers: the first tap picks a line, a second tap ends the range there.
    // A link "file:42" opens with line 42 picked; the list scrolls to it.
    var rangeStart by remember(f.path) { mutableStateOf<Int?>(startLine?.let { it - 1 }) }
    var rangeEnd by remember(f.path) { mutableStateOf<Int?>(null) }
    val ask = LocalAskAgent.current
    val shownText = if (mode == ViewMode.Pretty && pretty != null) pretty else f.text
    val lines = remember(shownText) { DiffText.lines(shownText) }
    val hits = remember(lines, query, caseSensitive) { DiffText.find(lines, query, caseSensitive) }
    val list = rememberLazyListState()
    LaunchedEffect(hits, hit) { hits.getOrNull(hit)?.let { list.animateScrollToItem((it.first - 3).coerceAtLeast(0)) } }
    // Not UTF-8: a save would write a replacement mark for each bad byte. Such a file stays read only.
    val canEditThis = canEdit && !f.binary && !f.truncated && f.utf8 && f.size <= EDIT_MAX && mode == ViewMode.Code

    // The editor is one level deeper than the viewer: a push.
    val reduced = Motion.reduced()
    AnimatedContent(editing, transitionSpec = { GlassMotion.push(forward = targetState, reduced) }, label = "fileEdit") { isEditing ->
    if (isEditing) FileEditor(mttyd, f, onDone = { editing = false }) else GlassFrame(
        f.path.substringAfterLast('/'), copy = false,
        subtitle = if (f.binary || image) sizeText(f.size) else "${lineCount(f)} · ${sizeText(f.size)}", // an image has no lines
        actions = {
            if (!f.binary) GlassIconButton(Icons.Rounded.Search, if (finding) "Close find" else "Find in the file", { finding = !finding; if (!finding) query = "" })
            Box {
                GlassIconButton(Icons.Rounded.MoreVert, "More actions", { menu = true })
                GlassDropdownMenu(menu, { menu = false }) {
                    if (!f.binary && mode != ViewMode.Rendered) GlassMenuItem("Wrap Lines", Icons.AutoMirrored.Rounded.WrapText, trailing = if (wrap) ({ Icon(Icons.Rounded.Check, "On", tint = p.accent) }) else null) {
                        menu = false; wrap = !wrap; prefs.edit().putBoolean("files_wrap", wrap).apply()
                    }
                    if (!f.binary && mode != ViewMode.Rendered) GlassMenuItem("Go to Line", Icons.Rounded.FormatListNumbered) { menu = false; goTo = true }
                    GlassMenuItem("Copy Path", Icons.Rounded.ContentCopy) { menu = false; copy("Path", f.path) }
                    if (!f.binary) GlassMenuItem("Copy All", Icons.Rounded.ContentCopy) { menu = false; copy("File", f.text) }
                    if (ask != null) GlassMenuItem("Ask the Agent", Icons.Rounded.ChatBubbleOutline) { menu = false; ask("About ${shortPath(f.path)}: ") }
                    if (canEditThis) GlassMenuItem("Edit", Icons.Rounded.Edit) { menu = false; editing = true }
                    if (canEdit) GlassMenuItem("Export", Icons.Rounded.Download) { menu = false; onExport() }
                    if (canEdit) GlassMenuItem("Delete", Icons.Rounded.Delete, destructive = true) { menu = false; onDelete() }
                }
            }
        },
    ) {
        // The path bar stays at the top while the lines scroll. A tap copies the path.
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Copy the path") { copy("Path", f.path) }
                .padding(horizontal = GlassTokens.margin, vertical = Space.xs),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Text(shortPath(f.path), Modifier.weight(1f), style = GlassTokens.caption1.copy(fontFamily = CodeStyle.fontFamily), color = p.secondary, maxLines = 1, overflow = TextOverflow.StartEllipsis)
            Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp), tint = p.secondary)
        }
        if ((markdown || pretty != null) && !f.binary) {
            Box(Modifier.padding(horizontal = GlassTokens.margin, vertical = Space.xs)) {
                val other = if (markdown) "Rendered" else "Pretty"
                GlassSegmented(listOf(other, "Source"), if (mode == ViewMode.Code) "Source" else other) {
                    mode = if (it == "Source") ViewMode.Code else if (markdown) ViewMode.Rendered else ViewMode.Pretty
                    query = ""
                    rangeStart = null; rangeEnd = null // the lines of another view are other lines
                }
            }
        }
        GlassReveal(finding) {
            FindBar(query, { query = it; hit = 0 }, hits.size, hit, caseSensitive, { caseSensitive = it; hit = 0 }, onMove = { d -> if (hits.isNotEmpty()) hit = (hit + d + hits.size) % hits.size })
        }
        // The body changes with the mode (source, rendered, pretty): a cross fade, not a snap.
        val bodyKind = when { image -> 0; f.binary -> 1; mode == ViewMode.Rendered -> 2; else -> 3 }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        androidx.compose.animation.Crossfade(bodyKind, animationSpec = GlassMotion.fade(), label = "fileBody") { kind ->
        when (kind) {
            0 -> ImagePreview(mttyd, f.path)
            1 -> GlassNote("This file is not text: ${sizeText(f.size)}. Export it to open it in another app.")
            2 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = GlassTokens.margin)) {
                MarkdownDocument(f.text); Spacer(Modifier.height(ListFoot))
            }
            else -> Column(Modifier.fillMaxSize()) {
                val ext2 = if (mode == ViewMode.Pretty) "json" else ext
                CodeLines(
                    lines, ext2, wrap, list, hits, hit, query.length,
                    range = rangeStart?.let { s -> val e = rangeEnd ?: s; minOf(s, e)..maxOf(s, e) },
                    onNumber = { i ->
                        when {
                            rangeStart == null -> rangeStart = i
                            rangeEnd == null && i != rangeStart -> rangeEnd = i
                            else -> { rangeStart = i; rangeEnd = null }
                        }
                    },
                    foot = if (f.truncated) "The file is cut at 1 MB of ${sizeText(f.size)}. Open it in a terminal for the rest." else null,
                    modifier = Modifier.weight(1f),
                )
                val picked = rangeStart?.let { s -> val e = rangeEnd ?: s; minOf(s, e)..maxOf(s, e) }
                GlassReveal(picked != null) {
                    val r = picked ?: 0..0
                    val label = if (r.first == r.last) "Line ${r.first + 1}" else "Lines ${r.first + 1}–${r.last + 1}"
                    val text = lines.subList(r.first.coerceIn(0, lines.size), (r.last + 1).coerceIn(0, lines.size)).joinToString("\n")
                    Row(
                        Modifier.fillMaxWidth().padding(GlassTokens.margin).glass(Corners.pill).padding(horizontal = GlassTokens.margin, vertical = Space.xs),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        Text(label, Modifier.weight(1f), style = GlassTokens.subhead, color = p.label)
                        GlassButton("Copy") { copy("Lines", text) }
                        if (ask != null) GlassButton("Ask", prominent = true) { ask("About ${shortPath(f.path)}:${r.first + 1}${if (r.last != r.first) "-${r.last + 1}" else ""}\n```\n$text\n```\n") }
                        GlassIconButton(Icons.Rounded.Close, "Clear the lines", { rangeStart = null; rangeEnd = null })
                    }
                }
            }
        }
        }
        }
    }
    }
    if (goTo) GoToLine(lines.size, onDismiss = { goTo = false }) { n -> goTo = false; rangeStart = n - 1; rangeEnd = null }
    LaunchedEffect(rangeStart) { rangeStart?.takeIf { rangeEnd == null }?.let { s -> if (list.layoutInfo.visibleItemsInfo.none { it.index == s }) list.animateScrollToItem((s - 3).coerceIn(0, (lines.size - 1).coerceAtLeast(0))) } }
}

/** The find bar: the field, the count ("3 of 12"), Aa for the case, and the previous and next hit. */
@Composable
private fun FindBar(query: String, onQuery: (String) -> Unit, count: Int, at: Int, caseSensitive: Boolean, onCase: (Boolean) -> Unit, onMove: (Int) -> Unit) {
    val p = glassPaletteOf()
    Row(Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        GlassSearchField(query, onQuery, Modifier.weight(1f), placeholder = "Find in the file")
        Text(
            when { query.isEmpty() -> ""; count == 0 -> "None"; else -> "${at + 1} of ${if (count >= DiffText.FIND_MAX) "${DiffText.FIND_MAX}+" else count}" },
            style = GlassTokens.footnote, color = if (query.isNotEmpty() && count == 0) MaterialTheme.colorScheme.error else p.secondary,
        )
        GlassButton("Aa", prominent = caseSensitive) { onCase(!caseSensitive) }
        val moveAlpha by androidx.compose.animation.core.animateFloatAsState(if (count > 0) 1f else 0.4f, GlassMotion.fade(), label = "findMove")
        GlassIconButton(Icons.Rounded.KeyboardArrowUp, "Previous match", { if (count > 0) onMove(-1) }, Modifier.alpha(moveAlpha))
        GlassIconButton(Icons.Rounded.KeyboardArrowDown, "Next match", { if (count > 0) onMove(1) }, Modifier.alpha(moveAlpha))
    }
}

/**
 * The lines of a text with their numbers. One lazy row for each line, so a long file stays smooth. [hits] are the places of
 * the find; [hit] is the current one. A tap on a number picks the line for [range]. With no wrap, the list scrolls sideways
 * as one block (the width of the longest line).
 */
@Composable
private fun CodeLines(
    lines: List<String>, ext: String, wrap: Boolean, list: androidx.compose.foundation.lazy.LazyListState,
    hits: List<Pair<Int, Int>>, hit: Int, len: Int, range: IntRange?, onNumber: (Int) -> Unit, foot: String?, modifier: Modifier,
) {
    val p = glassPaletteOf()
    val style = CodeStyle
    val colors = syntaxColors()
    val byLine = remember(hits) { hits.withIndex().groupBy({ it.value.first }, { it.index to it.value.second }) }
    // One scan of the whole file: a block comment or a string over several lines keeps its colour.
    val spans = remember(lines, ext) { lineSpans(lines, ext) }
    val gutter = monoWidth(lines.size.toString().length, style) + 12.dp
    val widest = remember(lines) { lines.maxOfOrNull { it.length } ?: 0 }
    val textWidth = monoWidth(widest + 2, style)
    val found = p.accent.copy(alpha = 0.28f)
    val current = p.accent.copy(alpha = 0.6f)
    val picked = p.accent.copy(alpha = 0.12f)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = if (wrap) maxWidth else maxOf(maxWidth, gutter + textWidth + GlassTokens.margin * 2)
        SelectionContainer {
            LazyColumn(
                Modifier.fillMaxSize().let { if (wrap) it else it.horizontalScroll(rememberScrollState()).width(width) },
                state = list,
            ) {
                items(lines.size, key = { it }) { i ->
                    val line = lines[i]
                    val marks = byLine[i]
                    val text = remember(line, spans, colors, marks, hit) {
                        val base = styled(line, spans.getOrElse(i) { emptyList() }, colors)
                        if (marks == null) base else buildAnnotatedString {
                            append(base)
                            marks.forEach { (idx, col) -> if (col < line.length) addStyle(SpanStyle(background = if (idx == hit) current else found), col, minOf(col + len, line.length)) }
                        }
                    }
                    val inRange = range != null && i in range
                    val ground by androidx.compose.animation.animateColorAsState(if (inRange) picked else Color.Transparent, GlassMotion.fade(), label = "lineGround")
                    Row(Modifier.fillMaxWidth().background(ground)) {
                        Text(
                            "${i + 1}",
                            Modifier.width(gutter).clickable(role = Role.Button, onClickLabel = "Pick line ${i + 1}") { onNumber(i) }.padding(end = 8.dp),
                            style = style, color = if (inRange) p.accent else p.secondary.copy(alpha = 0.6f), textAlign = TextAlign.End,
                        )
                        Text(if (text.isEmpty()) androidx.compose.ui.text.AnnotatedString(" ") else text, Modifier.weight(1f).padding(end = GlassTokens.margin), style = style, color = p.label, softWrap = wrap)
                    }
                }
                foot?.let { item(key = "foot") { GlassNote(it) } }
                item(key = "end") { Spacer(Modifier.height(ListFoot)) }
            }
        }
    }
}

/** An image file: fit to the width. A tap opens the full screen viewer (zoom, save). */
@Composable
internal fun ImagePreview(mttyd: Mttyd, path: String) {
    var open by remember { mutableStateOf(false) }
    val pic = rememberPic(mttyd, path)
    androidx.compose.animation.Crossfade(pic, animationSpec = GlassMotion.fade(), label = "imagePreview") { state ->
        when (state) {
            Pic.Loading -> Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) { GlassSpinner() }
            is Pic.Failed -> GlassNote("Cannot show the image: ${state.error}", error = true)
            is Pic.Ready -> androidx.compose.foundation.Image(
                state.bitmap, "The image ${path.substringAfterLast('/')}",
                // The aspect ratio makes a small picture grow to the width too, not only shrink a big one.
                Modifier.fillMaxWidth().padding(GlassTokens.margin).aspectRatio(state.bitmap.width.toFloat() / state.bitmap.height.coerceAtLeast(1))
                    .clip(RoundedCornerShape(GlassTokens.groupRadius))
                    .clickable(role = Role.Button, onClickLabel = "Open the image") { open = true },
                contentScale = ContentScale.Fit,
            )
        }
    }
    if (open) CompositionLocalProvider(LocalMttyd provides mttyd) { ImageViewer(listOf(path), 0) { open = false } }
}

/** Asks for a line number, 1 to [count]. */
@Composable
private fun GoToLine(count: Int, onDismiss: () -> Unit, onGo: (Int) -> Unit) {
    var text by remember { mutableStateOf("") }
    val n = text.toIntOrNull()?.takeIf { it in 1..count }
    GlassAlert(
        onDismiss, title = { Text("Go to Line") },
        text = {
            OutlinedTextField(
                text, { t -> text = t.filter { it.isDigit() }.take(9) }, singleLine = true, label = { Text("Line, 1 to $count") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                isError = text.isNotEmpty() && n == null,
            )
        },
        confirm = { GlassAlertButton("Go", main = true, enabled = n != null) { n?.let(onGo) } },
        dismiss = { GlassAlertButton("Cancel", onClick = onDismiss) },
    )
}

/**
 * The small editor: one text field with the whole file, undo and redo, and Save. mttyd refuses the save when the file
 * changed on disk after it was opened (an agent wrote it). Back with changes asks first.
 */
@Composable
private fun FileEditor(mttyd: Mttyd, f: FileView, onDone: () -> Unit) {
    val p = glassPaletteOf()
    var value by remember(f.path) { mutableStateOf(TextFieldValue(f.text)) }
    val undo = remember(f.path) { mutableStateListOf<TextFieldValue>() }
    val redo = remember(f.path) { mutableStateListOf<TextFieldValue>() }
    var lastEdit by remember { mutableStateOf(0L) }
    var saving by remember { mutableStateOf(false) }
    var leave by remember { mutableStateOf(false) }
    val changed = value.text != f.text
    val saveError by mttyd.files.saveError.collectAsState()
    val saved by mttyd.files.saved.collectAsState()
    LaunchedEffect(Unit) { mttyd.files.saveError.value = null; mttyd.files.saved.value = null }
    LaunchedEffect(saved) {
        if (saved?.first == f.path && saving) {
            saving = false
            mttyd.send("cat", "path" to f.path) // the viewer shows the saved text
            onDone()
        }
    }
    LaunchedEffect(saveError) { if (saveError != null) saving = false }
    BackHandler { if (changed) leave = true else onDone() }
    GlassFrame(
        f.path.substringAfterLast('/'), copy = false, subtitle = if (changed) "Edited" else "No changes",
        actions = {
            GlassIconButton(Icons.AutoMirrored.Rounded.Undo, "Undo", {
                undo.removeLastOrNull()?.let { redo += value; value = it }
            })
            GlassIconButton(Icons.AutoMirrored.Rounded.Redo, "Redo", {
                redo.removeLastOrNull()?.let { undo += value; value = it }
            })
            GlassReveal(saving) { GlassSpinner() }
            GlassButton("Save", prominent = true, enabled = changed && !saving) { saving = true; mttyd.files.saveError.value = null; mttyd.send("save", "path" to f.path, "text" to value.text, "mtime" to f.mtime) }
        },
    ) {
        val errorText = rememberKept(saveError)
        GlassReveal(saveError != null) { GlassNote(errorText, error = true) }
        BasicTextField(
            value,
            { next ->
                if (next.text != value.text) {
                    val now = System.currentTimeMillis()
                    if (now - lastEdit > UNDO_PAUSE_MS || undo.isEmpty()) { undo += value; if (undo.size > UNDO_MAX) undo.removeAt(0) }
                    lastEdit = now
                    redo.clear()
                }
                value = next
            },
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = GlassTokens.margin),
            textStyle = CodeStyle.copy(color = p.label),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(p.accent),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
        )
    }
    if (leave) GlassAlert(
        { leave = false }, title = { Text("Discard Changes?") }, text = { Text("Your edits of ${f.path.substringAfterLast('/')} are not saved.") },
        confirm = { GlassAlertButton("Discard", destructive = true) { leave = false; onDone() } },
        dismiss = { GlassAlertButton("Keep Editing") { leave = false } },
    )
}

/**
 * Text search in the files of [folder]: a field (a pause in typing starts the search), Aa for the case, and the hits by
 * file. A tap opens the file at that line.
 */
@Composable
internal fun FileSearchPage(
    mttyd: Mttyd, folder: String, query: String, onQuery: (String) -> Unit, caseSensitive: Boolean, onCase: (Boolean) -> Unit,
    onOpen: (path: String, line: Int) -> Unit,
) {
    val p = glassPaletteOf()
    val result by mttyd.files.search.collectAsState()
    // The answer that belongs to this folder, text and case. A new search waits for its own answer (the sequence number).
    var asked by remember { mutableStateOf(-1L) }
    LaunchedEffect(query, caseSensitive) {
        if (query.trim().length < 2) return@LaunchedEffect
        // Back from a hit: the answer is there already.
        val now = mttyd.files.search.value
        if (now != null && now.path.trimEnd('/') == folder.trimEnd('/') && now.q == query.trim() && now.case == caseSensitive) { asked = now.seq - 1; return@LaunchedEffect }
        kotlinx.coroutines.delay(SEARCH_PAUSE_MS)
        asked = mttyd.files.search.value?.seq ?: 0L
        mttyd.send("file-search", "path" to folder, "q" to query.trim(), "case" to caseSensitive)
    }
    val shown = result?.takeIf { it.seq > asked && it.path.trimEnd('/') == folder.trimEnd('/') && it.q == query.trim() && it.case == caseSensitive }
    val waiting = query.trim().length >= 2 && shown == null
    GlassFrame("Search", copy = true, subtitle = shortPath(folder)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            GlassSearchField(query, onQuery, Modifier.weight(1f), placeholder = "Text in these files")
            GlassButton("Aa", prominent = caseSensitive) { onCase(!caseSensitive) }
        }
        Spacer(Modifier.height(GlassTokens.gap))
        val groups = remember(shown) { shown?.hits?.groupBy { it.file }.orEmpty() }
        androidx.compose.animation.Crossfade(
            when { query.trim().length < 2 -> "hint"; waiting || shown == null -> "wait"; shown.error != null -> "error"; groups.isEmpty() -> "none"; else -> "hits" },
            animationSpec = GlassMotion.fade(), label = "searchState",
        ) { state ->
            when (state) {
                "hint" -> GlassNote("Type 2 or more characters. The search reads every text file under this folder, not in .git or node_modules.")
                "wait" -> Row(Modifier.padding(horizontal = GlassTokens.margin), horizontalArrangement = Arrangement.spacedBy(8.dp)) { GlassSpinner(); Text("Searching", style = GlassTokens.footnote, color = p.secondary) }
                "error" -> GlassNote(shown?.error.orEmpty(), error = true)
                "none" -> GlassNote("No file has \"${query.trim()}\".")
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    item(key = "count") {
                        val n = shown?.hits?.size ?: 0
                        GlassNote("$n ${if (n == 1) "hit" else "hits"} in ${groups.size} ${if (groups.size == 1) "file" else "files"}${if (shown?.more == true) ". The list stops here: search for longer text" else ""}.")
                    }
                    groups.forEach { (file, hits) ->
                        item(key = "f:$file") {
                            Text(file, glassItem().fillMaxWidth().padding(start = GlassTokens.margin, end = GlassTokens.margin, top = GlassTokens.gap, bottom = 4.dp), style = GlassTokens.subhead.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = p.label)
                        }
                        items(hits.size, key = { "h:$file:${hits[it].line}:$it" }) { i ->
                            val h = hits[i]
                            val text = remember(h, caseSensitive) {
                                buildAnnotatedString {
                                    val t = h.text.trim()
                                    append(t)
                                    var at = t.indexOf(query.trim(), 0, !caseSensitive)
                                    while (at >= 0 && query.isNotBlank()) { addStyle(SpanStyle(background = p.accent.copy(alpha = 0.3f)), at, at + query.trim().length); at = t.indexOf(query.trim(), at + query.trim().length, !caseSensitive) }
                                }
                            }
                            Row(
                                glassItem().fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open $file at line ${h.line}") { onOpen(folder.trimEnd('/') + "/" + file, h.line) }
                                    .heightIn(min = GlassTokens.compactRow).padding(horizontal = GlassTokens.margin, vertical = Space.xs),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm),
                            ) {
                                Text("${h.line}", Modifier.width(40.dp), style = CodeStyle, color = p.secondary, textAlign = TextAlign.End)
                                Text(text, Modifier.weight(1f), style = CodeStyle, color = p.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    item(key = "end") { Spacer(Modifier.height(ListFoot)) }
                }
            }
        }
    }
}

/** Ours: a pause in typing this long starts a search. */
private const val SEARCH_PAUSE_MS = 400L

/**
 * A Markdown file, rendered with full GFM (mikepenz/multiplatform-markdown-renderer, Apache-2.0): task lists, alerts,
 * nested lists and tables. Code fences use the code block of the chat, with our code colours. Chat bubbles keep the own
 * renderer of Chat.kt: it makes file names tappable and fades in a live reply.
 */
@Composable
internal fun MarkdownDocument(text: String) {
    val p = glassPaletteOf()
    // YAML front matter (a SKILL.md, a blog post): one grey line for each field, not one run-on paragraph.
    val head = FRONT_MATTER.find(text)
    if (head != null) {
        Column(Modifier.padding(bottom = GlassTokens.gap)) {
            head.groupValues[1].lines().filter { it.isNotBlank() }.forEach { Text(it, style = GlassTokens.footnote, color = p.secondary) }
        }
    }
    MarkdownBody(if (head != null) text.substring(head.range.last + 1) else text)
}

/** The YAML front matter at the start of a Markdown file. */
private val FRONT_MATTER = Regex("^---\\n([\\s\\S]*?)\\n---\\n?")

@Composable
private fun MarkdownBody(text: String) {
    val p = glassPaletteOf()
    val code: @Composable (String, String?, androidx.compose.ui.text.TextStyle) -> Unit = { c, lang, _ -> CodeBlock(c.trimEnd('\n'), lang.orEmpty()) }
    val body = GlassTokens.subhead.copy(color = p.label)
    val strong = body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
    com.mikepenz.markdown.m3.Markdown(
        content = text,
        colors = com.mikepenz.markdown.m3.markdownColor(text = p.label, codeBackground = p.label.copy(alpha = 0.08f), dividerColor = p.separator, tableBackground = p.label.copy(alpha = 0.04f)),
        typography = com.mikepenz.markdown.m3.markdownTypography(
            h1 = GlassTokens.title2.copy(color = p.label), h2 = GlassTokens.headline.copy(color = p.label), h3 = GlassTokens.headline.copy(color = p.label),
            h4 = strong, h5 = strong, h6 = strong, text = body, paragraph = body, ordered = body, bullet = body, list = body, table = body,
            code = CodeStyle.copy(color = p.label), quote = body.copy(color = p.secondary, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic),
            textLink = androidx.compose.ui.text.TextLinkStyles(style = androidx.compose.ui.text.SpanStyle(color = p.accentText)),
        ),
        components = com.mikepenz.markdown.compose.components.markdownComponents(
            codeFence = { com.mikepenz.markdown.compose.elements.MarkdownCodeFence(it.content, it.node, block = code) },
            codeBlock = { com.mikepenz.markdown.compose.elements.MarkdownCodeBlock(it.content, it.node, block = code) },
            // A task list item shows a box icon, not the "[x]" text of the library. The box has the size of the text.
            checkbox = {
                com.mikepenz.markdown.compose.elements.MarkdownCheckBox(it.content, it.node, body, checkedIndicator = { on, m ->
                    val size = with(androidx.compose.ui.platform.LocalDensity.current) { body.fontSize.toDp() * 1.2f }
                    Icon(
                        if (on) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                        if (on) "Done" else "Open",
                        m.size(size), tint = if (on) p.accentText else p.secondary,
                    )
                })
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}
