package com.spizganed.mtty.ui.viewer
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.content.ClipData
import android.content.ClipboardManager
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VerticalAlignBottom
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.rememberTextMeasurer

/** Puts a text into the chat box of the open chat and shows that chat. Null: no chat is open. */
internal val LocalAskAgent = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** Ours: the room at the end of a list of lines, so the floating tab bar does not cover the last line. */
internal val ListFoot = 128.dp

/** Ours: the style of code lines in the file viewer and the edit cards. */
internal val CodeStyle @Composable get() = UiTokens.footnote.copy(fontFamily = FontFamily.Monospace, lineHeight = 18.sp)

/** The width of [chars] characters in the monospace [style], so a list of lines can scroll sideways as one block. */
@Composable
internal fun monoWidth(chars: Int, style: TextStyle): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val one = remember(style, density) { measurer.measure("0000000000", style).size.width / 10f }
    return with(density) { (one * chars.coerceAtMost(4000)).toDp() }
}

/** The file names that the viewer shows as a picture (mttyd `image`, attachments.js IMAGE_MIME). */
internal val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")

/** Ours: the largest file that the editor opens. A bigger one stays read only: one text field with more text is slow. */
private const val EDIT_MAX = 256 * 1024

/** Ours: a longer Markdown file opens as source: the rendered page lays out all of it at once. */
private const val RENDER_MAX = 200 * 1024

/** Ours: the most characters of one line that show: with no wrap ([monoWidth] ends at 4000), and with wrap. */
private const val LINE_MAX = 3900
private const val WRAP_LINE_MAX = 20_000

/** Ours: a pause in typing this long starts a new undo step. */
private const val UNDO_PAUSE_MS = 800L

/** Ours: the most undo steps the editor keeps. */
private const val UNDO_MAX = 200

/** The code size range of the pinch zoom, in sp: from the smallest text of the app to the code size. Persisted in the pref [PREF_FONT]. */
private val ZOOM_RANGE = TextSize.caption.value..TextSize.code.value
private const val PREF_FONT = "files_font"

/** Ours: a file is long, and gets the fast scroll thumb, when it has this many screens of lines. */
private const val LONG_FILE_SCREENS = 4

/** Ours: the fast scroll thumb stays this long after the last scroll. */
private const val THUMB_IDLE_MS = 1200L

/** Ours: the loading box of a picture has the 4:3 shape of the chat pictures, so the row does not jump. */
private const val PICTURE_RATIO = 4f / 3f

/** The way a file shows. */
private enum class ViewMode { Code, Rendered, Pretty }

/** "412 lines". A file that was cut at the size limit shows "412+ lines". */
internal fun lineCount(f: FileView): String {
    val n = if (f.text.isEmpty()) 0 else f.text.count { it == '\n' } + if (f.text.endsWith("\n")) 0 else 1
    return "$n${if (f.truncated) "+" else ""} ${if (n == 1) "line" else "lines"}"
}

internal fun sizeText(bytes: Long) = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "${bytes / (1024 * 1024)} MB"
}

/** Copies [text], with a tick. A text over the size limit of Android gives a note, not a crash. */
private fun copyText(view: android.view.View, label: String, text: String): Boolean {
    val ok = runCatching { view.context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text)) }.isSuccess
    if (ok) view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    else android.widget.Toast.makeText(view.context, "The text is too long for the clipboard.", android.widget.Toast.LENGTH_LONG).show()
    return ok
}

/** A text button that copies [text] to the clipboard. */
@Composable
internal fun CopyText(label: String, text: String, wide: Boolean = false, small: Boolean = false) {
    val view = LocalView.current
    val copy: () -> Unit = { copyText(view, label, text) }
    UiButton(label, if (wide) Modifier.fillMaxWidth() else Modifier, icon = Icons.Rounded.ContentCopy, small = small, onClick = copy)
}

/** The page of one file that a chat link or an agent named: it asks mttyd for the file, shows the viewer, Back returns to [onBack]. */
@Composable
internal fun FileViewerScreen(mttyd: Mttyd, path: String, line: Int?, onBack: () -> Unit) {
    val file by mttyd.viewer.file.collectAsState()
    // A file that mttyd cannot read gives an error and no file.
    var failed by remember(path) { mutableStateOf<String?>(null) }
    LaunchedEffect(path) {
        launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { mttyd.events.collect { if (it is Event.Failed) failed = it.error } }
        mttyd.viewer.file.value = null
        mttyd.send("cat", "path" to path)
    }
    BackHandler(onBack = onBack)
    // mttyd answers with the resolved absolute path: a relative or ~ request matches by its tail.
    val tail = path.removePrefix("~/").removePrefix("./")
    val f = file?.takeIf { it.path == path || (!path.startsWith("/") && it.path.endsWith("/$tail")) }
    // The JSON view of a big file takes a moment: the page waits for it, the main thread does not.
    val ready by produceState<Pair<FileView, String?>?>(null, f) {
        value = f?.let { it to if (it.path.endsWith(".json", ignoreCase = true) && !it.truncated) withContext(Dispatchers.Default) { DiffText.prettyJson(it.text) } else null }
    }
    val (shown, pretty) = ready?.takeIf { it.first.path == f?.path } ?: (null to null)
    if (shown != null) FileViewer(mttyd, shown, pretty, startLine = line)
    else UiFrame(path.substringAfterLast('/'), copy = false, onBack = onBack) { failed?.let { UiNote(it, error = true) } ?: UiSkeletonRows(6) }
}

/**
 * A file as a page: the name as the title, a path bar that stays, then the lines with numbers and code colors.
 * Find in the file, go to a line, soft wrap, a Markdown and a JSON view, images, a line range to copy or to ask the agent
 * about, and a small editor (edit, undo, save). Long files draw lazily; mttyd cuts a file at 1 MB. The bar stays while the
 * viewer turns into the editor: only its buttons and the body fade.
 */
@Composable
internal fun FileViewer(mttyd: Mttyd, f: FileView, pretty: String?, startLine: Int? = null) {
    val p = uiPaletteOf()
    val view = LocalView.current
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
    fun copy(label: String, text: String) = copyText(view, label, text)
    val ext = f.path.substringAfterLast('.', "").lowercase()
    val image = ext in IMAGE_EXT
    val markdown = ext in setOf("md", "markdown")
    // A link to a line opens the source: the line numbers count the lines of the file, not of a pretty or rendered view.
    var mode by remember(f.path) { mutableStateOf(if (startLine != null) ViewMode.Code else if (markdown && f.text.length <= RENDER_MAX) ViewMode.Rendered else if (pretty != null) ViewMode.Pretty else ViewMode.Code) }
    var wrap by remember { mutableStateOf(prefs.getBoolean("files_wrap", true)) }
    var codeSize by remember { mutableFloatStateOf(prefs.getFloat(PREF_FONT, ZOOM_RANGE.start).coerceIn(ZOOM_RANGE)) }
    var finding by remember(f.path) { mutableStateOf(false) }
    var query by remember(f.path) { mutableStateOf("") }
    var caseSensitive by remember { mutableStateOf(false) }
    var hit by remember(f.path) { mutableIntStateOf(0) }
    var goTo by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    // Edits that another screen covered come back.
    val kept = remember(f.path) { mttyd.viewer.drafts[f.path]?.takeIf { it.value.text != f.text } }
    var editing by remember(f.path) { mutableStateOf(kept != null) }
    // A line range picked by taps on the line numbers: the first tap picks a line, a second tap ends the range there.
    // A long press starts a new range. A link "file:42" opens with line 42 picked; the list scrolls to it.
    var rangeStart by remember(f.path) { mutableStateOf<Int?>(startLine?.let { it - 1 }) }
    var rangeEnd by remember(f.path) { mutableStateOf<Int?>(null) }
    val ask = LocalAskAgent.current
    val shownText = if (mode == ViewMode.Pretty && pretty != null) pretty else f.text
    val lines = remember(shownText) { DiffText.lines(shownText) }
    val hits = remember(lines, query, caseSensitive) { DiffText.find(lines, query, caseSensitive) }
    val list = rememberLazyListState()
    val mdScroll = rememberScrollState()

    // The find jumps to the hit and centres it. Typing waits for a pause; the previous and next buttons jump at once.
    var jumpedFor by remember { mutableStateOf<List<Pair<Int, Int>>?>(null) }
    LaunchedEffect(hits, hit) {
        if (jumpedFor !== hits) delay(Motion.SEARCH_DEBOUNCE_MS)
        jumpedFor = hits
        hits.getOrNull(hit)?.let { list.centerOn(it.first) }
    }

    // A switch of view keeps the place: the share of the document above the top line (0 to 1) carries over to the other view.
    var anchor by remember(f.path) { mutableStateOf<Float?>(null) }
    fun anchorNow(): Float =
        if (mode == ViewMode.Rendered) mdScroll.value / mdScroll.maxValue.coerceAtLeast(1).toFloat()
        else list.firstVisibleItemIndex / (lines.size - 1).coerceAtLeast(1).toFloat()
    LaunchedEffect(mode) {
        val a = anchor ?: return@LaunchedEffect
        anchor = null
        if (mode == ViewMode.Rendered) {
            snapshotFlow { mdScroll.maxValue }.first { it > 0 }
            mdScroll.scrollTo((a * mdScroll.maxValue).roundToInt())
        } else list.scrollToItem((a * (lines.size - 1)).roundToInt().coerceIn(0, (lines.size - 1).coerceAtLeast(0)))
    }

    // The editor: its state lives here, so the bar can stay while the body changes.
    var value by remember(f.path) { mutableStateOf(kept?.value ?: TextFieldValue("")) }
    // The mtime of the text that the edit started from: mttyd refuses a save over a newer file.
    var base by remember(f.path) { mutableStateOf(kept?.mtime ?: f.mtime) }
    val undo = remember(f.path) { mutableStateListOf<TextFieldValue>() }
    val redo = remember(f.path) { mutableStateListOf<TextFieldValue>() }
    var lastEdit by remember { mutableStateOf(0L) }
    var saving by remember { mutableStateOf(false) }
    var leave by remember { mutableStateOf(false) }
    var conflict by remember(f.path) { mutableStateOf(false) }
    val changed = editing && value.text != f.text
    LaunchedEffect(f.path, editing, value.text) {
        if (editing && value.text != f.text) mttyd.viewer.drafts[f.path] = FileDraft(value, base) else mttyd.viewer.drafts.remove(f.path)
    }
    val saveError by mttyd.viewer.saveError.collectAsState()
    val saved by mttyd.viewer.saved.collectAsState()
    fun startEdit() {
        value = TextFieldValue(f.text); undo.clear(); redo.clear(); saving = false; base = f.mtime
        mode = ViewMode.Code; rangeStart = null; rangeEnd = null
        mttyd.viewer.saveError.value = null; mttyd.viewer.saved.value = null
        editing = true
    }
    fun edit(next: TextFieldValue) {
        if (next.text != value.text) {
            val now = System.currentTimeMillis()
            if (now - lastEdit > UNDO_PAUSE_MS || undo.isEmpty()) { undo += value; if (undo.size > UNDO_MAX) undo.removeAt(0) }
            lastEdit = now
            redo.clear()
        }
        value = next
    }
    LaunchedEffect(saved) {
        // The answer names the real file, which has another path behind a link. Only one save runs at a time ([startEdit] clears the last answer).
        if (editing && saving && saved != null) {
            saving = false
            mttyd.send("cat", "path" to f.path) // the viewer shows the saved text
            editing = false
        }
    }
    LaunchedEffect(saveError) {
        if (saveError != null) saving = false
        // The words of mttyd (`settings/files.rs`) for a file that changed on disk.
        conflict = saveError?.startsWith("The file changed") == true
    }
    fun save(force: Boolean) {
        saving = true
        mttyd.viewer.saveError.value = null
        // mtime 0 skips the check too: an mttyd without "force" still overwrites.
        mttyd.send("save", "path" to f.path, "text" to value.text, "mtime" to if (force) 0L else base, *(if (force) arrayOf("force" to true) else emptyArray()))
    }
    BackHandler(enabled = editing) { if (changed) leave = true else editing = false }
    // Not UTF-8: a save would write a replacement mark for each bad byte. Such a file stays read only.
    val canEditThis = !f.binary && !f.truncated && f.utf8 && f.size <= EDIT_MAX

    val lineInfo = remember(f.text, f.truncated) { lineCount(f) }
    val fade = UiMotion.fade<Float>()
    UiFrame(
        f.path.substringAfterLast('/'), copy = false,
        subtitle = when {
            editing -> if (changed) "Edited" else "No changes"
            f.binary || image -> sizeText(f.size) // an image has no lines
            else -> "$lineInfo · ${sizeText(f.size)}"
        },
        actions = {
            AnimatedContent(editing, transitionSpec = { fadeIn(fade) togetherWith fadeOut(fade) }, label = "fileActions") { isEditing ->
                Row(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
                    if (isEditing) {
                        UiIconButton(Icons.AutoMirrored.Rounded.Undo, "Undo", { undo.removeLastOrNull()?.let { redo += value; value = it } })
                        UiIconButton(Icons.AutoMirrored.Rounded.Redo, "Redo", { redo.removeLastOrNull()?.let { undo += value; value = it } })
                        UiReveal(saving) { UiSpinner() }
                        UiButton("Save", prominent = true, enabled = changed && !saving) { save(force = false) }
                    } else {
                        if (!f.binary) UiIconButton(Icons.Rounded.Search, if (finding) "Close search" else "Search file", {
                            finding = !finding
                            if (!finding) query = ""
                            // The hits are lines of the source: a rendered page cannot show them.
                            else if (mode == ViewMode.Rendered) { anchor = anchorNow(); mode = ViewMode.Code }
                        })
                        Box {
                            UiIconButton(Icons.Rounded.MoreVert, "More", { menu = true })
                            UiDropdownMenu(menu, { menu = false }) {
                                if (!f.binary && mode != ViewMode.Rendered) UiMenuItem("Wrap Lines", Icons.AutoMirrored.Rounded.WrapText, trailing = if (wrap) ({ Icon(Icons.Rounded.Check, "On", tint = p.accent) }) else null) {
                                    menu = false; wrap = !wrap; prefs.edit().putBoolean("files_wrap", wrap).apply()
                                }
                                if (!f.binary && mode != ViewMode.Rendered) UiMenuItem("Go to Line", Icons.Rounded.FormatListNumbered) { menu = false; goTo = true }
                                UiMenuItem("Copy Path", Icons.Rounded.ContentCopy) { menu = false; copy("Path", f.path) }
                                if (!f.binary) UiMenuItem("Copy All", Icons.Rounded.ContentCopy) { menu = false; copy("File", f.text) }
                                if (ask != null) UiMenuItem("Ask the Agent", UiIcons.Chat) { menu = false; ask("About ${shortPath(f.path)}: ") }
                                if (canEditThis) UiMenuItem("Edit", UiIcons.Pen) { menu = false; startEdit() }
                            }
                        }
                    }
                }
            }
        },
    ) {
        AnimatedContent(editing, Modifier.weight(1f).fillMaxWidth(), transitionSpec = { fadeIn(fade) togetherWith fadeOut(fade) }, label = "fileMode") { isEditing ->
        if (isEditing) EditorBody(value, ::edit, saveError) else Column(Modifier.fillMaxSize()) {
        // The path bar stays at the top while the lines scroll. A tap copies the path.
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Copy path") { copy("Path", f.path) }
                .padding(horizontal = UiTokens.margin, vertical = Space.xs),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Text(shortPath(f.path), Modifier.weight(1f), style = UiTokens.caption1.copy(fontFamily = CodeStyle.fontFamily), color = p.secondary, maxLines = 1, overflow = TextOverflow.StartEllipsis)
            Icon(Icons.Rounded.ContentCopy, null, Modifier.size(UiTokens.pillIcon), tint = p.secondary)
        }
        if ((markdown || pretty != null) && !f.binary) {
            Box(Modifier.padding(horizontal = UiTokens.margin, vertical = Space.xs)) {
                val other = if (markdown) "Rendered" else "Pretty"
                UiSegmented(listOf(other, "Source"), if (mode == ViewMode.Code) "Source" else other) {
                    anchor = anchorNow()
                    mode = if (it == "Source") ViewMode.Code else if (markdown) ViewMode.Rendered else ViewMode.Pretty
                    query = ""
                    if (mode == ViewMode.Rendered) finding = false
                    rangeStart = null; rangeEnd = null // the lines of another view are other lines
                }
            }
        }
        UiReveal(finding) {
            FindBar(query, { query = it; hit = 0 }, hits.size, hit, caseSensitive, { caseSensitive = it; hit = 0 }, onMove = { d -> if (hits.isNotEmpty()) hit = (hit + d + hits.size) % hits.size })
        }
        // A change of view fades through: the old body fades out, then the new one fades in. Only one body is in the
        // composition at a time, so a huge file is not laid out twice. Source and Pretty share one body and swap at once.
        val bodyKind = when { image -> 0; f.binary -> 1; mode == ViewMode.Rendered -> 2; else -> 3 }
        var shownKind by remember { mutableIntStateOf(bodyKind) }
        val bodyAlpha = remember { Animatable(1f) }
        val outSpec = UiMotion.fade<Float>(Motion.PRESS)
        val inSpec = UiMotion.fade<Float>()
        LaunchedEffect(bodyKind) {
            if (bodyKind != shownKind) {
                bodyAlpha.animateTo(0f, outSpec)
                shownKind = bodyKind
                bodyAlpha.animateTo(1f, inSpec)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().graphicsLayer { alpha = bodyAlpha.value }) {
        when (shownKind) {
            0 -> ImagePreview(mttyd, f.path)
            1 -> UiNote("Not a text file (${sizeText(f.size)}).")
            2 -> Column(Modifier.fillMaxSize().verticalScroll(mdScroll).padding(horizontal = UiTokens.margin)) {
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
                    onNumberLong = { i -> rangeStart = i; rangeEnd = null },
                    codeSize = codeSize,
                    onZoom = { z, done ->
                        if (done) { prefs.edit().putFloat(PREF_FONT, codeSize).apply() } else { codeSize = (codeSize * z).coerceIn(ZOOM_RANGE) }
                    },
                    foot = if (f.truncated) "The file is cut at 1 MB of ${sizeText(f.size)}. Open it in a terminal for the rest." else null,
                    modifier = Modifier.weight(1f),
                )
                val picked = rangeStart?.let { s -> val e = rangeEnd ?: s; minOf(s, e)..maxOf(s, e) }
                UiReveal(picked != null) {
                    val r = picked ?: 0..0
                    val label = if (r.first == r.last) "Line ${r.first + 1}" else "Lines ${r.first + 1}–${r.last + 1}"
                    val text = lines.subList(r.first.coerceIn(0, lines.size), (r.last + 1).coerceIn(0, lines.size)).joinToString("\n")
                    Row(
                        Modifier.fillMaxWidth().padding(UiTokens.margin).glass(Corners.pill).padding(horizontal = UiTokens.margin, vertical = Space.xs),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        Text(label, Modifier.weight(1f), style = UiTokens.subhead, color = p.label)
                        UiButton("Copy") { copy("Lines", text) }
                        if (ask != null) UiButton("Ask", prominent = true) {
                            // The lines of the pretty view are not the lines of the file: no numbers then.
                            val at = if (mode == ViewMode.Pretty) "" else ":${r.first + 1}${if (r.last != r.first) "-${r.last + 1}" else ""}"
                            ask("About ${shortPath(f.path)}$at\n```\n$text\n```\n")
                        }
                        UiIconButton(UiIcons.Close, "Clear selection", { rangeStart = null; rangeEnd = null })
                    }
                }
            }
        }
        }
        }
        }
    }
    if (goTo) GoToLine(lines.size, onDismiss = { goTo = false }) { n -> goTo = false; rangeStart = n - 1; rangeEnd = null }
    if (leave) UiAlert(
        { leave = false }, title = { Text("Discard Changes?") }, text = { Text("Edits to ${f.path.substringAfterLast('/')} are not saved.") },
        confirm = { UiAlertButton("Discard", destructive = true) { leave = false; editing = false } },
        dismiss = { UiAlertButton("Keep Editing") { leave = false } },
    )
    if (conflict && editing) UiAlert(
        { conflict = false }, title = { Text("The File Changed") },
        text = { Text("File changed on disk. Overwrite it, or copy and reload?") },
        confirm = { UiAlertButton("Overwrite", destructive = true) { conflict = false; save(force = true) } },
        dismiss = {
            UiAlertButton("Copy and Reload") {
                conflict = false
                // The edits stay when the clipboard did not take them.
                if (copy("My text", value.text)) { editing = false; mttyd.viewer.saveError.value = null; mttyd.send("cat", "path" to f.path) }
            }
        },
    )
    LaunchedEffect(rangeStart) { rangeStart?.takeIf { rangeEnd == null }?.let { s -> if (list.layoutInfo.visibleItemsInfo.none { it.index == s }) list.centerOn(s.coerceIn(0, (lines.size - 1).coerceAtLeast(0))) } }
}

/** Scrolls so that the item [index] sits in the middle of the viewport. */
private suspend fun LazyListState.centerOn(index: Int) {
    val info = layoutInfo
    val row = info.visibleItemsInfo.firstOrNull { it.index == index }?.size ?: info.visibleItemsInfo.firstOrNull()?.size ?: 0
    animateScrollToItem(index, if (index == 0) 0 else -(info.viewportSize.height - row) / 2)
}

/** The find bar: the field, the count ("3 of 12"), Aa for the case, and the previous and next hit. */
@Composable
private fun FindBar(query: String, onQuery: (String) -> Unit, count: Int, at: Int, caseSensitive: Boolean, onCase: (Boolean) -> Unit, onMove: (Int) -> Unit) {
    val p = uiPaletteOf()
    Row(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        UiSearchField(query, onQuery, Modifier.weight(1f), placeholder = "Search file")
        Text(
            when { query.isEmpty() -> ""; count == 0 -> "No match"; else -> "${at + 1} of ${if (count >= DiffText.FIND_MAX) "${DiffText.FIND_MAX}+" else count}" },
            style = UiTokens.footnote, color = if (query.isNotEmpty() && count == 0) MaterialTheme.colorScheme.error else p.secondary,
        )
        UiButton("Aa", prominent = caseSensitive) { onCase(!caseSensitive) }
        val moveAlpha by androidx.compose.animation.core.animateFloatAsState(if (count > 0) 1f else UiTokens.INSET, UiMotion.fade(), label = "findMove")
        UiIconButton(Icons.Rounded.KeyboardArrowUp, "Previous match", { if (count > 0) onMove(-1) }, Modifier.alpha(moveAlpha))
        UiIconButton(Icons.Rounded.KeyboardArrowDown, "Next match", { if (count > 0) onMove(1) }, Modifier.alpha(moveAlpha))
    }
}

/**
 * The lines of a text with their numbers. One lazy row for each line, so a long file stays smooth. [hits] are the places of
 * the find; [hit] is the current one. A tap on a number picks the line for [range]; a long press starts a new range.
 * With no wrap, the code scrolls sideways under the line numbers, which stay at the left edge: one list, so the numbers
 * and the code share the rows. Two fingers zoom the text ([onZoom]: the factor, and true when the fingers lift). The colours
 * are made off the main thread; the first frame shows plain text. A long file gets a fast scroll thumb.
 */
@Composable
private fun CodeLines(
    lines: List<String>, ext: String, wrap: Boolean, list: LazyListState,
    hits: List<Pair<Int, Int>>, hit: Int, len: Int, range: IntRange?, onNumber: (Int) -> Unit, onNumberLong: (Int) -> Unit,
    codeSize: Float, onZoom: (Float, Boolean) -> Unit, foot: String?, modifier: Modifier,
) {
    val p = uiPaletteOf()
    val density = LocalDensity.current
    val base = CodeStyle
    val style = remember(base, codeSize) { base.atSize(codeSize) }
    val colors = syntaxColors()
    val byLine = remember(hits) { hits.withIndex().groupBy({ it.value.first }, { it.index to it.value.second }) }
    // One scan of the whole file, off the main thread: a block comment or a string over several lines keeps its colour.
    // Plain text shows until it is done. The result names its lines, so the colours of another text never show on this one.
    val scanned by produceState<Pair<List<String>, List<List<SyntaxSpan>>>?>(null, lines, ext) { value = lines to lineSpansOffMain(lines, ext) }
    val spans = scanned?.takeIf { it.first === lines }?.second ?: emptyList()
    val gutter = maxOf(monoWidth(lines.size.toString().length, style) + Space.md + Space.sm, UiTokens.hit)
    val widest = remember(lines) { lines.maxOfOrNull { it.length } ?: 0 }
    val textWidth = monoWidth(widest + 2, style)
    val found = p.accent.copy(alpha = UiTokens.TINT)
    val current = p.accent.copy(alpha = UiTokens.SELECTION_ALPHA)
    val picked = p.accent.copy(alpha = UiTokens.SELECTED)
    val zoom by rememberUpdatedState(onZoom)
    BoxWithConstraints(
        modifier.fillMaxWidth().pointerInput(Unit) {
            // Two fingers zoom. One finger is not touched: the list scrolls. Seen on the first pass, so the list does not scroll under a pinch.
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var pinched = false
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.count { it.pressed } >= 2) {
                        val z = event.calculateZoom()
                        if (z != 1f) zoom(z, false)
                        event.changes.forEach { it.consume() }
                        pinched = true
                    }
                } while (event.changes.any { it.pressed })
                if (pinched) zoom(1f, true)
            }
        },
    ) {
        // The sideways scroll of the code: our own offset, read only when a row draws, so a swipe does not recompose.
        val maxX = with(density) { (gutter + textWidth + UiTokens.margin - maxWidth).toPx().coerceAtLeast(0f) }
        var hx by remember { mutableFloatStateOf(0f) }
        val sideways = rememberScrollableState { d -> val before = hx; hx = (hx + d).coerceIn(0f, maxX); hx - before }
        LaunchedEffect(maxX) { if (hx > maxX) hx = maxX }
        Box(Modifier.fillMaxSize().let { if (wrap) it else it.scrollable(sideways, Orientation.Horizontal, reverseDirection = true) }) {
            SelectionContainer {
                LazyColumn(Modifier.fillMaxSize(), state = list) {
                    items(lines.size, key = { it }) { i ->
                        val full = lines[i]
                        // A huge line in one Text freezes the screen, and with no wrap its end is out of reach. Copy gives all of it.
                        val cap = if (wrap) WRAP_LINE_MAX else LINE_MAX
                        val line = if (full.length <= cap) full else remember(full, cap) { full.take(cap) + " … ${full.length - cap} more characters" }
                        val marks = byLine[i]
                        val lineSpans = spans.getOrElse(i) { emptyList() }
                        val activeHit = if (marks != null) hit else -1
                        val text = remember(line, lineSpans, colors, marks, activeHit) {
                            val coloured = styled(line, lineSpans, colors)
                            if (marks == null) coloured else buildAnnotatedString {
                                append(coloured)
                                // The current hit also turns bold, so it is not shown by colour alone.
                                marks.forEach { (idx, col) ->
                                    if (col < line.length) addStyle(
                                        if (idx == activeHit) SpanStyle(background = current, fontWeight = FontWeight.Bold) else SpanStyle(background = found),
                                        col, minOf(col + len, line.length),
                                    )
                                }
                            }
                        }
                        val inRange = range != null && i in range
                        val ground by androidx.compose.animation.animateColorAsState(if (inRange) picked else Color.Transparent, UiMotion.fade(), label = "lineGround")
                        val shown = if (text.isEmpty()) androidx.compose.ui.text.AnnotatedString(" ") else text
                        if (wrap) Row(Modifier.fillMaxWidth().background(ground)) {
                            LineNumber(i + 1, gutter, style, inRange, { onNumber(i) }, { onNumberLong(i) })
                            Text(shown, Modifier.weight(1f).padding(end = UiTokens.margin), style = style, color = p.label, softWrap = true)
                        } else Box(Modifier.fillMaxWidth().background(ground)) {
                            Text(
                                shown, Modifier.padding(start = gutter).wrapContentWidth(Alignment.Start, unbounded = true).graphicsLayer { translationX = -minOf(hx, maxX) },
                                style = style, color = p.label, softWrap = false,
                            )
                            // The number has its own ground: the code scrolls under it.
                            LineNumber(i + 1, gutter, style, inRange, { onNumber(i) }, { onNumberLong(i) }, Modifier.background(p.content).background(ground))
                        }
                    }
                    foot?.let { item(key = "foot") { UiNote(it) } }
                    item(key = "end") { Spacer(Modifier.height(ListFoot)) }
                }
            }
        }
        ScrollThumb(list)
    }
}

/**
 * The number of a line, and the target that picks it. The target is [UiTokens.hit] wide at least. A tap picks the line or ends
 * the range; a long press starts a range here. Both give a tick under the finger, and the glass press wash shows the touch.
 */
@Composable
private fun LineNumber(n: Int, width: Dp, style: TextStyle, picked: Boolean, onTap: () -> Unit, onLong: () -> Unit, modifier: Modifier = Modifier) {
    val p = uiPaletteOf()
    val view = LocalView.current
    Text(
        "$n",
        modifier.width(width).combinedClickable(
            role = Role.Button, onClickLabel = "Pick line $n", onLongClickLabel = "Start a range at line $n",
            onLongClick = { view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); onLong() },
            onClick = { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onTap() },
        ).padding(end = Space.sm),
        style = style, color = if (picked) p.accent else p.secondary, textAlign = TextAlign.End,
    )
}

/**
 * The fast scroll of a long file: a thumb at the right edge that follows the list and can be dragged, and one button that jumps
 * to the top (in the lower half) or the bottom (in the upper half). Both show while the list scrolls and for [THUMB_IDLE_MS]
 * after, then fade out. A short file shows neither.
 */
@Composable
private fun BoxScope.ScrollThumb(list: LazyListState) {
    val p = uiPaletteOf()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val long by remember { derivedStateOf { val v = list.layoutInfo.visibleItemsInfo.size; v > 0 && list.layoutInfo.totalItemsCount > v * LONG_FILE_SCREENS } }
    val fraction by remember {
        derivedStateOf {
            val v = list.layoutInfo.visibleItemsInfo.size
            (list.firstVisibleItemIndex.toFloat() / (list.layoutInfo.totalItemsCount - v).coerceAtLeast(1)).coerceIn(0f, 1f)
        }
    }
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    var active by remember { mutableStateOf(false) }
    LaunchedEffect(list.isScrollInProgress, dragging) {
        if (list.isScrollInProgress || dragging) active = true else { delay(THUMB_IDLE_MS); active = false }
    }
    val fade = UiMotion.fade<Float>()
    val thumbHeight = Space.xxl * 2
    AnimatedVisibility(long && active, Modifier.align(Alignment.CenterEnd), enter = fadeIn(fade), exit = fadeOut(fade)) {
        BoxWithConstraints(Modifier.fillMaxHeight().width(UiTokens.hit).padding(bottom = UiTokens.hit + Space.sm)) {
            val range = with(density) { (constraints.maxHeight - thumbHeight.toPx()).coerceAtLeast(1f) }
            val currentRange by rememberUpdatedState(range)
            Box(
                Modifier.align(Alignment.TopEnd).offset { IntOffset(0, ((dragFraction ?: fraction) * range).roundToInt()) }
                    .size(UiTokens.hit, thumbHeight)
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragStart = { dragging = true; dragFraction = fraction },
                            onDragEnd = { dragging = false; dragFraction = null },
                            onDragCancel = { dragging = false; dragFraction = null },
                        ) { change, dy ->
                            change.consume()
                            val next = ((dragFraction ?: fraction) + dy / currentRange).coerceIn(0f, 1f)
                            dragFraction = next
                            scope.launch { list.scrollToItem((next * (list.layoutInfo.totalItemsCount - 1)).roundToInt()) }
                        }
                    },
            ) {
                Box(Modifier.align(Alignment.CenterEnd).padding(end = Space.xs).width(Space.xs).fillMaxHeight().clip(Corners.pill).background(if (dragging) p.accent else p.secondary))
            }
        }
    }
    AnimatedVisibility(long && active, Modifier.align(Alignment.BottomEnd).padding(Space.sm), enter = fadeIn(fade), exit = fadeOut(fade)) {
        val up = fraction > 0.5f
        UiIconButton(
            if (up) Icons.Rounded.VerticalAlignTop else Icons.Rounded.VerticalAlignBottom, if (up) "Top" else "Bottom",
            { scope.launch { list.scrollToItem(if (up) 0 else list.layoutInfo.totalItemsCount - 1) } },
        )
    }
}

/** An image file: fit to the width. A tap opens the full screen viewer (zoom, save) with the other pictures of the folder. */
@Composable
internal fun ImagePreview(mttyd: Mttyd, path: String) {
    val p = uiPaletteOf()
    var open by remember { mutableStateOf(false) }
    val folder by mttyd.viewer.pictures.collectAsState()
    LaunchedEffect(path) { if (path.startsWith("/")) mttyd.send("ls", "path" to path.substringBeforeLast('/').ifEmpty { "/" }) }
    val pic = rememberPic(mttyd, path, full = true)
    // The loading box has the 4:3 shape of the chat pictures and the same margin and corners as the picture. The size of the
    // picture is known only after the load, so the height eases to it instead of jumping.
    androidx.compose.animation.Crossfade(pic, Modifier.animateContentSize(UiMotion.settle()), animationSpec = UiMotion.fade(), label = "imagePreview") { state ->
        when (state) {
            Pic.Loading -> Box(
                Modifier.fillMaxWidth().padding(UiTokens.margin).aspectRatio(PICTURE_RATIO).clip(Corners.box)
                    .background(p.label.copy(alpha = UiTokens.TINT_OFF)),
                contentAlignment = Alignment.Center,
            ) { UiSpinner() }
            is Pic.Failed -> UiNote("Cannot load image: ${state.error}", error = true)
            is Pic.Ready -> androidx.compose.foundation.Image(
                state.bitmap, "Image ${path.substringAfterLast('/')}",
                // The aspect ratio makes a small picture grow to the width too, not only shrink a big one.
                Modifier.fillMaxWidth().padding(UiTokens.margin).aspectRatio(state.bitmap.width.toFloat() / state.bitmap.height.coerceAtLeast(1))
                    .clip(Corners.box)
                    .clickable(role = Role.Button, onClickLabel = "Open image") { open = true },
                contentScale = ContentScale.Fit,
            )
        }
    }
    if (open) CompositionLocalProvider(LocalMttyd provides mttyd) {
        val all = remember { folder.takeIf { path in it } ?: listOf(path) } // the answer can come while the viewer is open
        ImageViewer(all, all.indexOf(path)) { open = false }
    }
}

/** Asks for a line number, 1 to [count]. */
@Composable
private fun GoToLine(count: Int, onDismiss: () -> Unit, onGo: (Int) -> Unit) {
    var text by remember { mutableStateOf("") }
    val n = text.toIntOrNull()?.takeIf { it in 1..count }
    UiAlert(
        onDismiss, title = { Text("Go to Line") },
        text = {
            UiField(
                text, { t -> text = t.filter { it.isDigit() }.take(9) }, singleLine = true, label = { Text("Line, 1 to $count") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                isError = text.isNotEmpty() && n == null,
            )
        },
        confirm = { UiAlertButton("Go", main = true, enabled = n != null) { n?.let(onGo) } },
        dismiss = { UiAlertButton("Cancel", onClick = onDismiss) },
    )
}

/**
 * The body of the small editor: one text field with the whole file, and the error of a refused save above it. The state, the
 * bar and Save live in [FileViewer]. mttyd refuses the save when the file changed on disk after it was opened (an agent wrote it).
 */
@Composable
private fun EditorBody(value: TextFieldValue, onValue: (TextFieldValue) -> Unit, saveError: String?) {
    val p = uiPaletteOf()
    val errorText = rememberKept(saveError)
    Column(Modifier.fillMaxSize()) {
        UiReveal(saveError != null) { UiNote(errorText, error = true) }
        BasicTextField(
            value, onValue,
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = UiTokens.margin),
            textStyle = CodeStyle.copy(color = p.label),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(p.accent),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Text),
        )
    }
}

/**
 * A Markdown file, rendered with full GFM (mikepenz/multiplatform-markdown-renderer, Apache-2.0): task lists, alerts,
 * nested lists and tables. Code fences use the code block of the chat, with our code colours. Chat bubbles keep the own
 * renderer of Chat.kt: it makes file names tappable and fades in a live reply.
 */
@Composable
internal fun MarkdownDocument(text: String) {
    val p = uiPaletteOf()
    // YAML front matter (a SKILL.md, a blog post): one grey line for each field, not one run-on paragraph.
    val head = remember(text) { FRONT_MATTER.find(text) }
    if (head != null) {
        Column(Modifier.padding(bottom = UiTokens.gap)) {
            head.groupValues[1].lines().filter { it.isNotBlank() }.forEach { Text(it, style = UiTokens.footnote, color = p.secondary) }
        }
    }
    MarkdownBody(if (head != null) text.substring(head.range.last + 1) else text)
}

/** The YAML front matter at the start of a Markdown file. */
private val FRONT_MATTER = Regex("^---\\n([\\s\\S]*?)\\n---\\n?")

@Composable
private fun MarkdownBody(text: String) {
    val p = uiPaletteOf()
    val code: @Composable (String, String?, androidx.compose.ui.text.TextStyle) -> Unit = remember {
        { c, lang, _ -> CodeBlock(c.trimEnd('\n'), lang.orEmpty()) }
    }
    val body = remember(p.label) { UiTokens.subhead.copy(color = p.label) }
    val strong = remember(body) { body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold) }
    com.mikepenz.markdown.m3.Markdown(
        content = text,
        colors = com.mikepenz.markdown.m3.markdownColor(text = p.label, codeBackground = p.label.copy(alpha = UiTokens.BADGE), dividerColor = p.separator, tableBackground = p.label.copy(alpha = UiTokens.TINT_OFF)),
        typography = com.mikepenz.markdown.m3.markdownTypography(
            h1 = UiTokens.title2.copy(color = p.label), h2 = UiTokens.headline.copy(color = p.label), h3 = UiTokens.headline.copy(color = p.label),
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
