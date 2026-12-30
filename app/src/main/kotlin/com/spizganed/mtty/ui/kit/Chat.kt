package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.togetherWith
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.zIndex
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.key
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Terminal
import android.content.ContentValues
import android.graphics.Bitmap
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Download
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.TextUnit
import androidx.lifecycle.repeatOnLifecycle


/** The link that loads images for the chat. */
internal val LocalMttyd = staticCompositionLocalOf<Mttyd?> { null }

/** Opens the image viewer on one image source. */
internal val LocalOpenImage =staticCompositionLocalOf<(String) -> Unit> { {} }

/** Every image source of the chat, in chat order, for the viewer. */
internal fun imageSources(items: List<ChatItem>) = items.flatMap { item ->
    when (item) {
        is ChatItem.Image -> listOf(item.src)
        is ChatItem.Tool -> item.images
        is ChatItem.Reply -> blocks(item.text).filterIsInstance<Block.Picture>().map { item.pics[it.src] ?: it.src }
        is ChatItem.User -> item.images // a message on its way: the "+N" of its row leads to them
        is ChatItem.Failure, is ChatItem.Notice, is ChatItem.Thinking -> emptyList()
    }
}.distinct()

/**
 * The scroll place of a chat and its pin to the end. The session screen keeps it while the terminal covers the chat,
 * so the chat comes back where the user left it, or at the end when it followed the end.
 */
class ChatScroll {
    val list = androidx.compose.foundation.lazy.LazyListState()
    var pinned by mutableStateOf(true)
}

/**
 * The link handler of a chat: a tap on a path in a reply asks mttyd to open it (an [Event.Opened] comes back, and the
 * session host opens the file viewer). Any other link goes to the browser. The Glass chat uses it.
 */
@Composable
internal fun rememberFileLinks(mttyd: Mttyd?, cwd: String?): androidx.compose.ui.platform.UriHandler {
    val system = androidx.compose.ui.platform.LocalUriHandler.current
    // The handler stays one object: LocalUriHandler is a static local, so a new handler composes the whole chat again. The
    // folder is read at the tap.
    val folder = androidx.compose.runtime.rememberUpdatedState(cwd)
    return remember(mttyd, system) {
        object : androidx.compose.ui.platform.UriHandler {
            override fun openUri(uri: String) {
                if (uri.startsWith(FILE_SCHEME)) mttyd?.send("open", "path" to uri.removePrefix(FILE_SCHEME), "cwd" to folder.value)
                else system.openUri(uri)
            }
        }
    }
}

/** How long a chat keeps its rows when a reset with no items comes. */
internal const val EMPTY_HOLD_MS = 600L

/**
 * The rows that a chat shows. A reset with no items can come for a moment (a status write, a transcript that is not
 * written yet, a new link). The old rows stay for [EMPTY_HOLD_MS], so the chat does not blink to empty and back, and the
 * list does not lose its scroll place. [onShow] gets the old and the new rows each time the shown rows change.
 * The Glass chat uses it.
 */
@Composable
internal fun steadyItems(items: List<ChatItem>, onShow: (List<ChatItem>, List<ChatItem>) -> Unit = { _, _ -> }): List<ChatItem> {
    var shown by remember { mutableStateOf(items) }
    LaunchedEffect(items) {
        if (items.isEmpty()) delay(EMPTY_HOLD_MS)
        onShow(shown, items)
        shown = items
    }
    return shown
}

/** The spinner of a working turn: one style for every harness and every place. */
@Composable
internal fun WorkingSpinner(size: Int = 18) {
    UiSpinner(size.dp)
}

/**
 * The part of [text] that a reply shows now. A streaming reply ([live] when its row first shows) grows at [Motion.REVEAL_CPS]
 * characters a second, faster when it falls behind ([Motion.REVEAL_LAG]), so a fast agent that sends whole sentences at
 * once reads as smoothly as one that sends single words. The state lives by the row [key]: the final reply takes the key of
 * the live bubble and finishes the reveal. A reply from history, and Reduce Motion, show the whole text at once.
 * The count also lives in [ChatMotionMemory] by [key] ("<session>:<row key>"): a row that scrolls off, or a chat that opens
 * again, goes on from what it showed and never types the text again from 0.
 */
/** Interval between smoothReveal steps (~25 Hz instead of 120 Hz per-frame markdown re-parses). */
private const val REVEAL_STEP_MS = 40L

@Composable
internal fun smoothReveal(key: String, text: String, live: Boolean): String {
    val still = Motion.off()
    val shown = remember(key) {
        val before = ChatMotionMemory.revealed(key)
        androidx.compose.runtime.mutableIntStateOf(if (still) text.length else before?.coerceAtMost(text.length) ?: if (live) 0 else text.length)
    }
    LaunchedEffect(key, text, still) {
        if (still) { shown.intValue = text.length; ChatMotionMemory.reveal(key, text.length); return@LaunchedEffect }
        var last = withFrameMillis { it }
        while (shown.intValue < text.length) {
            delay(REVEAL_STEP_MS)
            val now = withFrameMillis { it }
            val dt = (now - last).coerceIn(1L, 120L)
            last = now
            val behind = text.length - shown.intValue
            val step = maxOf(Math.ceil(dt * Motion.REVEAL_CPS / 1000.0), Math.ceil(behind * dt.toDouble() / Motion.REVEAL_LAG)).toInt()
            var next = minOf(text.length, shown.intValue + step)
            // Snap forward up to 8 chars to a whitespace boundary so chunks land cleanly on words.
            if (next < text.length && !text[next].isWhitespace()) {
                val limit = minOf(text.length, next + 8)
                var ws = next
                while (ws < limit && !text[ws].isWhitespace()) ws++
                if (ws < limit) next = ws
            }
            if (next < text.length && text[next - 1].isHighSurrogate()) next++ // never split an emoji
            shown.intValue = next
            ChatMotionMemory.reveal(key, next)
        }
        if (shown.intValue > text.length) shown.intValue = text.length
        ChatMotionMemory.reveal(key, shown.intValue)
    }
    return if (shown.intValue >= text.length) text else text.substring(0, shown.intValue)
}

/** The agent answers "[react: 👍]" when a message needs no full answer (Settings, Look, Quick reactions). */
private val REACTION = Regex("""^\s*\[react:([^\]]{1,16})]\s*""")

/**
 * A reply split into its leading quick reaction and the text after it. An agent can send the reaction alone or
 * put text after it in the same reply: the reaction goes on the message, the text stays a bubble.
 */
internal fun splitReaction(text: String): Pair<String?, String> =
    REACTION.find(text)?.let { it.groupValues[1].trim() to text.substring(it.range.last + 1) } ?: (null to text)

/** Claude Code wraps a long paste in `<pasted_content id=...>` tags. The chat shows the text only, with no blank edge lines. */
private val PASTE_TAG = Regex("</?pasted_content[^>]*>")

/** The marks that Claude Code puts in the text for each attached image. The images show below the bubble. */
private val IMAGE_TAG = Regex("""\[Image #\d+]""")

private val MULTI_BLANK = Regex("\n{3,}")

/** The text of a user message as the bubble shows it: no paste tags, no image marks, no empty lines at the ends. */
internal fun cleanPaste(text: String) = text.replace(PASTE_TAG, "").replace(IMAGE_TAG, "")
    .lines().joinToString("\n") { it.trimEnd() }.replace(MULTI_BLANK, "\n\n").trim()

/** A compact 32 dp copy button: puts [text] on the clipboard with a brief checkmark confirmation. */
@Composable
internal fun CopyButton(text: String, label: String) {
    val view = LocalView.current
    val p = uiPaletteOf()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { kotlinx.coroutines.delay(1500); copied = false } }
    Box(
        Modifier.pressScale().size(32.dp).clip(CircleShape).clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = label) {
            view.context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            copied = true
        }.semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy, null, Modifier.size(16.dp), tint = if (copied) p.green else p.secondary)
    }
}

/** One line that names what the tool does, for the folded card. */
internal fun summary(tool: ChatItem.Tool, cwd: String?): String {
    val i = tool.input
    fun path(p: String?) = p?.let { if (cwd != null && it.startsWith("$cwd/")) it.removePrefix("$cwd/") else it }
    return when (tool.name) {
        "Bash" -> i["description"] ?: i["command"]
        "Read", "Write", "Edit", "MultiEdit", "NotebookEdit" -> path(i["file_path"] ?: i["notebook_path"])
        "Grep", "Glob" -> i["pattern"]
        "WebFetch" -> i["url"]
        "WebSearch" -> i["query"]
        "Skill" -> i["skill"]
        "Task", "Agent" -> i["description"]
        "Monitor" -> i["description"] ?: i["command"]
        "ScheduleWakeup" -> i["reason"] ?: (i["delaySeconds"] ?: i["delay_seconds"])?.let { "in ${it}s" }
        "CronCreate" -> i["cron"] ?: i["after"]?.let { "in $it" } ?: i["prompt"]
        "update_steps" -> summarizeSteps(i["steps"] ?: i.values.firstOrNull())
        else -> i.values.firstOrNull()
    }?.lineSequence()?.firstOrNull() ?: ""
}

/** Clean one-line summary for `update_steps` tool input instead of raw JSON. */
private fun summarizeSteps(raw: String?): String {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return "Update steps"
    return try {
        val arr = when {
            text.startsWith("[") -> org.json.JSONArray(text)
            text.startsWith("{") -> org.json.JSONArray().put(org.json.JSONObject(text))
            else -> return "Update steps"
        }
        val total = arr.length()
        if (total == 0) return "Update steps"
        var done = 0
        var active: String? = null
        for (idx in 0 until total) {
            val o = arr.optJSONObject(idx) ?: continue
            val status = o.optString("status").lowercase()
            val title = o.optString("title").ifBlank { o.optString("content") }.trim()
            if (status == "done" || status == "completed") done++
            if (active == null && (status == "in_progress" || status == "running") && title.isNotEmpty()) active = title
        }
        active ?: "$done/$total steps done"
    } catch (_: Exception) {
        "Update steps"
    }
}

// Markdown: the subset Claude Code writes. Code fences, headings, lists, quotes, rules, tables, and inline code,
// bold, italic and links.

@androidx.compose.runtime.Immutable
internal sealed interface Block {
    @androidx.compose.runtime.Immutable
    data class Code(val text: String, val lang: String) : Block
    @androidx.compose.runtime.Immutable
    data class Heading(val level: Int, val text: String) : Block
    /** [done]: null for a plain item, else the box of a task ("- [x]"). */
    @androidx.compose.runtime.Immutable
    data class Item(val marker: String, val indent: Int, val text: String, val done: Boolean? = null) : Block
    @androidx.compose.runtime.Immutable
    data class Quote(val text: String) : Block
    /** [header] is null when the table has no separator row. [align]: of each column, from the separator ("---:" is the end). */
    @androidx.compose.runtime.Immutable
    data class Table(val header: List<String>?, val rows: List<List<String>>, val align: List<TextAlign>) : Block
    @androidx.compose.runtime.Immutable
    data class Para(val text: String) : Block
    @androidx.compose.runtime.Immutable
    data class Picture(val alt: String, val src: String) : Block
    @androidx.compose.runtime.Immutable
    data object Rule : Block
}

private val HEADING = Regex("^(#{1,6})\\s+(.*)")
private val PICTURE = Regex("^!\\[([^\\]]*)]\\(([^)\\s]+)\\)$")
private val ITEM = Regex("^(\\s*)([-*+]|\\d+[.)])\\s+(.*)")

private val TASK = Regex("^\\[([ xX])]\\s+")

private val TABLE_SEPARATOR = Regex("^:?-+:?$")

private val LINE_BREAK = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)

private val UNESCAPED_PIPE = Regex("(?<!\\\\)\\|")

/** The cells of one table row: the outer pipes go, an escaped pipe ("\\|") stays in its cell, and a "<br>" is a new line. */
private fun cells(row: String): List<String> {
    val body = row.trim().removePrefix("|").let { if (it.endsWith("|") && !it.endsWith("\\|")) it.dropLast(1) else it }
    return body.split(UNESCAPED_PIPE).map { it.trim().replace("\\|", "|").replace(LINE_BREAK, "\n") }
}

internal fun table(lines: List<String>): Block {
    val rows = lines.map(::cells)
    val separator = rows.getOrNull(1)?.takeIf { r -> r.isNotEmpty() && r.all { TABLE_SEPARATOR.matches(it) } }
    val header = if (separator != null) rows[0] else null
    val body = if (separator != null) rows.drop(2) else rows
    return Block.Table(header, body, separator?.map { if (!it.endsWith(":")) TextAlign.Start else if (it.startsWith(":")) TextAlign.Center else TextAlign.End } ?: emptyList())
}

/** A part of a reply: text for a bubble, or the images of one or more image lines next to each other, for their own row. */
internal sealed interface ReplyPart {
    data class Text(val md: String) : ReplyPart
    data class Pictures(val srcs: List<String>) : ReplyPart
}

/** The reply cut at its image lines ("![alt](src)" alone on a line, not in a code block). Blank lines between images join them. */
internal fun replyParts(md: String): List<ReplyPart> {
    if ("![" !in md && '\r' !in md) {
        return if (md.isBlank()) emptyList() else listOf(ReplyPart.Text(md.trim('\n')))
    }
    val out = mutableListOf<ReplyPart>()
    val text = StringBuilder()
    var fence = 0
    for (line in md.lines()) {
        val t = line.trim()
        if (fence > 0) { if (closesFence(t, fence)) fence = 0 } else fence = fenceOf(t)
        val pic = if (fence > 0) null else PICTURE.find(t)
        when {
            pic != null -> {
                if (text.isNotBlank()) out += ReplyPart.Text(text.toString().trim('\n'))
                text.clear()
                val last = out.lastOrNull()
                if (last is ReplyPart.Pictures) out[out.lastIndex] = ReplyPart.Pictures(last.srcs + pic.groupValues[2])
                else out += ReplyPart.Pictures(listOf(pic.groupValues[2]))
            }
            else -> text.appendLine(line)
        }
    }
    if (text.isNotBlank()) out += ReplyPart.Text(text.toString().trim('\n'))
    return out
}

/** The number of ticks when [t] opens a code block, else 0. "```npm install```" on one line is inline code, not a fence. */
internal fun fenceOf(t: String): Int {
    val ticks = t.takeWhile { it == '`' }.length
    return if (ticks >= 3 && '`' !in t.substring(ticks)) ticks else 0
}

/** True when [t] ends a block that [open] ticks began: at least as many ticks and nothing after them. */
internal fun closesFence(t: String, open: Int) = t.length >= open && t.all { it == '`' }

internal fun blocks(md: String): List<Block> {
    val out = mutableListOf<Block>()
    val lines = md.lines()
    var i = 0
    val para = StringBuilder()
    fun flush() {
        if (para.isNotBlank()) out += Block.Para(para.toString().trim())
        para.clear()
    }
    while (i < lines.size) {
        val line = lines[i]
        val t = line.trim()
        val open = if (t.length >= 3 && t[0] == '`') fenceOf(t) else 0
        when {
            open > 0 -> {
                flush()
                val lang = t.drop(open).trim()
                val code = StringBuilder()
                i++
                while (i < lines.size && !closesFence(lines[i].trim(), open)) code.appendLine(lines[i++])
                out += Block.Code(code.toString().trimEnd('\n'), lang)
            }
            t.isEmpty() -> flush()
            t == "---" || t == "***" -> { flush(); out += Block.Rule }
            t.startsWith(">") -> {
                flush()
                val quote = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) quote += lines[i++].trim().removePrefix(">").trim()
                out += Block.Quote(quote.joinToString("\n").trim('\n'))
                continue
            }
            t.startsWith("|") -> {
                flush()
                val rows = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith("|")) rows += lines[i++]
                out += table(rows)
                continue
            }
            else -> {
                val pic = if (t.startsWith("![")) PICTURE.matchEntire(t) else null
                val heading = if (pic == null && t[0] == '#') HEADING.matchEntire(t) else null
                val item = if (pic == null && heading == null) ITEM.matchEntire(line) else null
                when {
                    pic != null -> { flush(); out += Block.Picture(pic.groupValues[1], pic.groupValues[2]) }
                    heading != null -> { flush(); out += Block.Heading(heading.groupValues[1].length, heading.groupValues[2]) }
                    item != null -> {
                        flush()
                        val task = TASK.find(item.groupValues[3])
                        out += Block.Item(item.groupValues[2], item.groupValues[1].length / 2, item.groupValues[3].substring(task?.value?.length ?: 0), task?.let { it.groupValues[1] != " " })
                    }
                    else -> para.append(t).append(' ')
                }
            }
        }
        i++
    }
    flush()
    return out
}

/** Last char index right after a blank line outside any code fence; everything before it is sealed during streaming. */
internal fun lastSealedBoundary(md: String, from: Int = 0): Int {
    var fence = 0
    var pos = from
    var lastBlankEnd = from
    val len = md.length
    while (pos < len) {
        val nl = md.indexOf('\n', pos)
        val lineEnd = if (nl < 0) len else nl
        val nextPos = if (nl < 0) len else nl + 1
        var s = pos
        while (s < lineEnd && md[s].isWhitespace()) s++
        var e = lineEnd
        while (e > s && md[e - 1].isWhitespace()) e--
        if (fence > 0) {
            if (e - s >= fence && md[s] == '`') {
                var allTicks = true
                for (k in s until e) if (md[k] != '`') { allTicks = false; break }
                if (allTicks) fence = 0
            }
        } else if (s == e) {
            if (nextPos < len) lastBlankEnd = nextPos
        } else if (e - s >= 3 && md[s] == '`') {
            var ticks = 0
            while (s + ticks < e && md[s + ticks] == '`') ticks++
            if (ticks >= 3) {
                var moreTick = false
                for (k in (s + ticks) until e) if (md[k] == '`') { moreTick = true; break }
                if (!moreTick) fence = ticks
            }
        }
        pos = nextPos
    }
    return lastBlankEnd
}

@androidx.compose.runtime.Immutable
internal class BlockList(val items: List<Block>)

internal class IncrementalBlocks {
    private var sealedPrefix = ""
    private val sealedList = ArrayList<Block>()
    private var sealed = BlockList(emptyList())
    private var lastMd: String? = null
    private var lastTail = BlockList(emptyList())

    fun update(md: String): Pair<BlockList, BlockList> {
        if (md == lastMd) return sealed to lastTail
        val keepsPrefix = sealedPrefix.isNotEmpty() && md.startsWith(sealedPrefix)
        val split = lastSealedBoundary(md, if (keepsPrefix) sealedPrefix.length else 0)
        if (keepsPrefix && split > sealedPrefix.length) {
            val delta = md.substring(sealedPrefix.length, split)
            sealedList.addAll(blocks(delta))
            sealed = BlockList(ArrayList(sealedList))
            sealedPrefix = md.substring(0, split)
        } else if (!keepsPrefix && (split > 0 || sealedPrefix.isNotEmpty())) {
            sealedPrefix = if (split > 0) md.substring(0, split) else ""
            sealedList.clear()
            if (split > 0) sealedList.addAll(blocks(sealedPrefix))
            sealed = BlockList(if (sealedList.isEmpty()) emptyList() else ArrayList(sealedList))
        }
        lastTail = BlockList(if (sealedPrefix.length < md.length) blocks(md.substring(sealedPrefix.length)) else emptyList())
        lastMd = md
        return sealed to lastTail
    }
}

@Composable
internal fun Markdown(
    md: String,
    live: Boolean = false,
    selectable: Boolean = true,
    codeColor: Color = MaterialTheme.colorScheme.primary,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    CountRedraws("Markdown")
    val color = textColor
    val cache = remember { IncrementalBlocks() }
    val blocks = remember { RisingBlocks() }
    val rising = blocks.takeIf { !Motion.reduced() }
    val (sealed, tail) = if (live) cache.update(md) else remember(md) { BlockList(blocks(md)) to BlockList(emptyList()) }
    val wrap: @Composable (@Composable () -> Unit) -> Unit = { if (selectable) SelectionContainer { it() } else it() }
    wrap {
        Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            if (sealed.items.isNotEmpty()) MarkdownBlockList(sealed, color, codeColor, live = false, rising, 0, live)
            if (tail.items.isNotEmpty()) MarkdownBlockList(tail, color, codeColor, live = live, rising, sealed.items.size, live)
        }
    }
    androidx.compose.runtime.SideEffect { blocks.started = true }
}

@Composable
private fun MarkdownBlockList(parts: BlockList, color: Color, codeColor: Color, live: Boolean, rising: RisingBlocks?, first: Int, grows: Boolean) {
    val list = parts.items
    for (i in list.indices) {
        val b = list[i]
        val isLiveTail = live && i == list.lastIndex
        val rise = rising?.of(first + i, grows)
        when (b) {
            is Block.Code -> CodeBlock(b.text, b.lang, live = isLiveTail, rise = rise)
            is Block.Heading -> LinkText(
                inline(b.text, codeColor), color = color, fontWeight = FontWeight.SemiBold,
                fontSize = if (b.level <= 2) TextSize.heading else TextSize.reading, rise = rise,
            )
            is Block.Item -> Row(Modifier.padding(start = (b.indent * 16).dp)) {
                if (b.done != null) Icon(
                    if (b.done) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank, if (b.done) "Done" else "Not done",
                    Modifier.padding(top = Space.xxs, end = Space.xs).size(18.dp), tint = if (b.done) uiPaletteOf().green else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else Text(if (b.marker[0].isDigit()) b.marker else "•", Modifier.width(22.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.reading)
                LinkText(inline(b.text, codeColor), color = color, fontSize = TextSize.reading, rise = rise)
            }
            is Block.Quote -> LinkText(
                inline(b.text, codeColor),
                uiPaletteOf().accent.let { bar -> Modifier.fillMaxWidth().drawBehind { drawRoundRect(bar, size = Size(3.dp.toPx(), size.height), cornerRadius = androidx.compose.ui.geometry.CornerRadius(1.5.dp.toPx())) } }
                    .padding(start = Space.md, top = Space.xxs, bottom = Space.xxs),
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.reading, rise = rise,
            )
            is Block.Table -> TableBlock(b, color, codeColor)
            is Block.Para -> LinkText(inline(b.text, codeColor), color = color, fontSize = TextSize.reading, lineHeight = 22.sp, rise = rise)
            Block.Rule -> Box(Modifier.fillMaxWidth().height(0.5.dp).background(uiPaletteOf().separator))
            is Block.Picture -> ChatImage(b.src, b.alt.ifBlank { b.src })
        }
    }
}

/** Markdown representation of [t] for clipboard copy. */
private fun tableMarkdown(t: Block.Table): String = buildList {
    val cols = (listOfNotNull(t.header) + t.rows).maxOfOrNull { it.size } ?: 0
    fun line(row: List<String>) = "| " + (0 until cols).joinToString(" | ") { row.getOrElse(it) { "" }.replace("|", "\\|").replace("\n", "<br>") } + " |"
    t.header?.let { h ->
        add(line(h))
        add("| " + (0 until cols).joinToString(" | ") { when (t.align.getOrNull(it)) { TextAlign.End -> "---:"; TextAlign.Center -> ":---:"; else -> "---" } } + " |")
    }
    t.rows.forEach { add(line(it)) }
}.joinToString("\n")

/**
 * A table as a grid, as wide as the chat. Each column takes the width of its widest cell, at most [Sizes.tableColumn]; a longer cell
 * wraps. No column is squeezed: a table wider than the chat scrolls sideways. Its first column stays in place, and the cut edge
 * fades, so it shows that there is more.
 */
@Composable
private fun TableBlock(t: Block.Table, color: Color, codeColor: Color) {
    val rows = listOfNotNull(t.header) + t.rows
    val cols = rows.maxOf { it.size }.coerceAtLeast(1)
    val line = MaterialTheme.colorScheme.outlineVariant
    val ground = uiPaletteOf().group
    val head = if (t.header != null) uiPaletteOf().label.copy(alpha = 0.07f) else Color.Transparent
    val scroll = rememberScrollState()
    // The row bottoms of the last layout, for the hairlines.
    val bottoms = remember { mutableListOf<Int>() }
    val md = remember(t) { tableMarkdown(t) }
    fun androidx.compose.ui.graphics.drawscope.DrawScope.grid() {
        val w = 1.dp.toPx()
        drawRect(head, size = Size(size.width, bottoms.firstOrNull()?.toFloat() ?: 0f))
        for (y in bottoms.dropLast(1)) drawRect(line, Offset(0f, y - w / 2), Size(size.width, w))
    }
    Column(Modifier.fillMaxWidth().glass()) {
        Row(Modifier.fillMaxWidth().padding(start = Space.md), verticalAlignment = Alignment.CenterVertically) {
            // The label is not a part of the reply: a selection over it leaves it out.
            androidx.compose.foundation.text.selection.DisableSelection {
                Text(if (t.rows.size == 1) "1 row" else "${t.rows.size} rows", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
            }
            CopyButton(md, "Copy table")
        }
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            val room = constraints.maxWidth
            Layout(
                content = {
                    rows.forEachIndexed { r, row ->
                        for (c in 0 until cols) LinkText(
                            inline(row.getOrElse(c) { "" }, codeColor),
                            Modifier.padding(horizontal = Space.md, vertical = Space.sm),
                            color = color, fontSize = TextSize.small,
                            fontWeight = if (r == 0 && t.header != null) FontWeight.SemiBold else null,
                            textAlign = t.align.getOrElse(c) { TextAlign.Start },
                        )
                    }
                    // The ground of the first column, over the cells that scroll under it.
                    Box(Modifier.drawBehind {
                        drawRect(ground)
                        grid()
                        if (scroll.value > 0) drawRect(line, Offset(size.width - 1.dp.toPx(), 0f), Size(1.dp.toPx(), size.height))
                    })
                },
                modifier = Modifier.fadeEdges(scroll, horizontal = true, start = false).horizontalScroll(scroll).drawBehind { grid() },
            ) { all, _ ->
                val cells = all.dropLast(1)
                val cap = Sizes.tableColumn.roundToPx()
                val natural = IntArray(cols) { c -> rows.indices.maxOf { r -> cells[r * cols + c].maxIntrinsicWidth(Constraints.Infinity) } }
                // A very long text gets a wider column, so its row stays about three lines high.
                val widths = IntArray(cols) { c -> minOf(natural[c], (natural[c] / 3).coerceIn(cap, cap * 2)) }
                fillColumns(widths, room)
                val placeables = cells.mapIndexed { i, m -> m.measure(Constraints.fixedWidth(widths[i % cols])) }
                val heights = IntArray(rows.size) { r -> (0 until cols).maxOf { placeables[r * cols + it].height } }
                bottoms.clear()
                heights.fold(0) { y, h -> (y + h).also { bottoms += it } }
                // A wide first column would leave too little room for the others: it scrolls with them.
                val pinned = cols > 1 && widths.sum() > room && widths[0] <= room * PINNED_MAX
                val under = all.last().measure(if (pinned) Constraints.fixed(widths[0], heights.sum()) else Constraints.fixed(0, 0))
                layout(widths.sum(), heights.sum()) {
                    val pin = if (pinned) scroll.value else 0
                    under.place(pin, 0, 1f)
                    var y = 0
                    for (r in rows.indices) {
                        var x = 0
                        for (c in 0 until cols) {
                            if (c == 0) placeables[r * cols].place(pin, y, 2f) else placeables[r * cols + c].place(x, y)
                            x += widths[c]
                        }
                        y += heights[r]
                    }
                }
            }
        }
    }
}

/** Ours: the widest first column that stays in place while a table scrolls, as a share of the chat width. */
private const val PINNED_MAX = 0.45f

/** Makes narrow columns wider, each by its share, until they fill [room]. */
internal fun fillColumns(widths: IntArray, room: Int) {
    val sum = widths.sum()
    if (sum == 0 || sum >= room) return
    for (i in widths.indices) widths[i] = (widths[i].toLong() * room / sum).toInt()
    widths[widths.lastIndex] += room - widths.sum()
}

/** The text of [md] as it reads on screen, with no Markdown signs. */
internal fun plainText(md: String): String {
    fun line(t: String) = buildAnnotatedString { appendInline(t, Color.Unspecified, TextLinkStyles()) }.text
    val out = StringBuilder()
    var last: Block? = null
    for (b in blocks(md)) {
        // The items of a list stay together; other parts have a blank line between them.
        if (last != null) out.append(if (last is Block.Item && b is Block.Item) "\n" else "\n\n")
        out.append(when (b) {
            is Block.Code -> b.text
            is Block.Heading -> line(b.text)
            is Block.Item -> "  ".repeat(b.indent) + (if (b.done != null) (if (b.done) "☑ " else "☐ ") else if (b.marker[0].isDigit()) b.marker + " " else "• ") + line(b.text)
            is Block.Quote -> line(b.text)
            is Block.Table -> (listOfNotNull(b.header) + b.rows).joinToString("\n") { r -> r.joinToString(" | ") { line(it).replace('\n', ' ') } }
            is Block.Para -> line(b.text)
            is Block.Picture -> b.alt.ifBlank { b.src }
            Block.Rule -> "———"
        })
        last = b
    }
    return out.toString()
}

/**
 * Text with links. A tap opens a link (LinkAnnotation). A long press on a link copies its URL; a long press
 * elsewhere is left to the text selection.
 */
@Composable
private fun LinkText(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    textAlign: TextAlign? = null,
    rise: RisingText? = null,
) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val currentText by androidx.compose.runtime.rememberUpdatedState(text)
    val view = LocalView.current
    Text(
        text,
        modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                val l = layout ?: return@awaitEachGesture
                val t = currentText
                if (t.isEmpty()) return@awaitEachGesture
                val at = l.getOffsetForPosition(held.position).coerceAtMost(t.length - 1).coerceAtLeast(0)
                val url = (t.getLinkAnnotations(at, at + 1).firstOrNull()?.item as? LinkAnnotation.Url)?.url
                    ?: return@awaitEachGesture
                held.consume()
                view.context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Link", url.removePrefix(FILE_SCHEME)))
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                Toast.makeText(view.context, if (url.startsWith(FILE_SCHEME)) "Path copied" else "Link copied", Toast.LENGTH_SHORT).show()
            }
        }.risingText(rise, color),
        color = color, fontSize = fontSize, fontWeight = fontWeight, lineHeight = lineHeight, textAlign = textAlign,
        onTextLayout = { layout = it; rise?.laidOut(it) },
    )
}

private val INLINE = Regex("`+([^`]+)`+|\\*\\*(.+?)\\*\\*|\\[([^\\]]+)]\\(([^)\\s]+)\\)|(?<![\\w*])\\*([^*\\s][^*]*?)\\*(?!\\w)|(?<!\\w)_([^_\\s][^_]*?)_(?!\\w)|((?:https?|file)://[^\\s<>]*[^\\s<>.,;:!?)\\]'\"*_])|(?<![\\w.:/@-])((?:localhost|127\\.0\\.0\\.1):\\d{1,5}(?:/[^\\s<>]*[^\\s<>.,;:!?)\\]'\"*_])?)|~~(\\S(?:.*?\\S)?)~~")

/** A path that an agent names: absolute, with ~ or ./, with a file extension, or with two folders. Dates and "and/or" do not match. */
private val PATH = Regex("""(?<![\w/.~:@-])(?:~/|\.{1,2}/|/)?[\w@.-]+(?:/[\w@.-]+)+/?(?::\d+(?::\d+)?)?""")

private val TRAILING_LINE_COL = Regex(":\\d+(:\\d+)?$")
private val FILE_EXT = Regex("""\.[A-Za-z0-9]{1,8}$""")
private val HASH_LINE = Regex("""^L?(\d+)""")

private fun looksLikePath(t: String): Boolean {
    if ("://" in t || t.length < 2 || t.any { it.isWhitespace() }) return false
    val body = t.replace(TRAILING_LINE_COL, "")
    if (!body.any { it.isLetter() }) return false
    val rooted = body.startsWith("/") || body.startsWith("~/") || body.startsWith("./") || body.startsWith("../")
    val ext = FILE_EXT.containsMatchIn(body.trimEnd('/'))
    return rooted || ext || body.count { it == '/' } >= 2
}

private val LOCAL_BARE_LINK = Regex("""(?:localhost|127\.0\.0\.1):\d{1,5}(?:/\S*)?""")

private const val FILE_SCHEME = "mtty-file:"

/** Converts a Markdown link target (`https://`, `file:///path#L10-L20`, or a local path) into a clickable URI, or null if not a link. */
internal fun linkTargetUri(target: String): String? = when {
    target.startsWith("http://") || target.startsWith("https://") -> target
    LOCAL_BARE_LINK.matches(target) -> "http://127.0.0.1:" + target.substringAfter(':')
    target.startsWith("file://") -> {
        val raw = target.removePrefix("file://")
        val hash = raw.indexOf('#')
        val path = if (hash >= 0) raw.substring(0, hash) else raw
        val decoded = runCatching { java.net.URLDecoder.decode(path, "UTF-8") }.getOrDefault(path)
        val line = if (hash >= 0) HASH_LINE.find(raw.substring(hash + 1))?.groupValues?.get(1) else null
        FILE_SCHEME + decoded + (line?.let { ":$it" } ?: "")
    }
    looksLikePath(target.substringBefore('#')) -> {
        val hash = target.indexOf('#')
        val path = if (hash >= 0) target.substring(0, hash) else target
        val line = if (hash >= 0) HASH_LINE.find(target.substring(hash + 1))?.groupValues?.get(1) else null
        FILE_SCHEME + path + (line?.let { ":$it" } ?: "")
    }
    else -> null
}

@Composable
private fun inline(text: String, code: Color = MaterialTheme.colorScheme.primary): AnnotatedString {
    return remember(text, code) { buildAnnotatedString { appendInline(text, code, TextLinkStyles(SpanStyle(color = code))) } }
}

/**
 * Appends [text] with its inline Markdown. Bold and italic text holds inline code, links and paths too: their content goes
 * through the same rules.
 */
internal fun AnnotatedString.Builder.appendInline(text: String, code: Color, link: TextLinkStyles) {
    var at = 0
    // Plain text: a path in it is a link to the file.
    fun plain(from: Int, to: Int) {
        var p = from
        for (pm in PATH.findAll(text.substring(from, to))) {
            if (!looksLikePath(pm.value)) continue
            append(text, p, from + pm.range.first)
            withLink(LinkAnnotation.Url(FILE_SCHEME + pm.value, link)) { append(pm.value) }
            p = from + pm.range.last + 1
        }
        append(text, p, to)
    }
    for (m in INLINE.findAll(text)) {
        plain(at, m.range.first)
        val g = m.groupValues
        when {
            g[1].isNotEmpty() && looksLikePath(g[1]) -> withLink(LinkAnnotation.Url(FILE_SCHEME + g[1], link)) {
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = code, fontSize = TextSize.small)) { append(g[1]) }
            }
            g[1].isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = code, fontSize = TextSize.small)) { append(g[1]) }
            g[2].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { appendInline(g[2], code, link) }
            g[3].isNotEmpty() -> {
                val uri = linkTargetUri(g[4])
                if (uri != null) {
                    val label = g[3]
                    val codeLabel = label.length > 2 && label.startsWith("`") && label.endsWith("`")
                    withLink(LinkAnnotation.Url(uri, link)) {
                        if (codeLabel) withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = code, fontSize = TextSize.small)) { append(label.substring(1, label.length - 1)) }
                        else append(label)
                    }
                } else append(m.value)
            }
            g[7].isNotEmpty() -> {
                val uri = linkTargetUri(g[7]) ?: g[7]
                val shown = if (g[7].startsWith("file://")) uri.removePrefix(FILE_SCHEME).substringAfterLast('/').ifBlank { g[7] } else g[7]
                withLink(LinkAnnotation.Url(uri, link)) { append(shown) }
            }
            g[8].isNotEmpty() -> withLink(LinkAnnotation.Url(linkTargetUri(g[8]) ?: g[8], link)) { append(g[8]) }
            g[9].isNotEmpty() -> withStyle(SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough)) { appendInline(g[9], code, link) }
            else -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { appendInline(g[5].ifEmpty { g[6] }, code, link) }
        }
        at = m.range.last + 1
    }
    plain(at, text.length)
}

/**
 * An image in the chat, at most [max] high and wide (320 dp by default), or a square thumbnail. A tap opens the viewer on it.
 * While it loads, a box of the final height holds its place.
 */
@Composable
private fun ChatImage(src: String, label: String, thumb: Boolean = false, max: Dp = 320.dp) {
    val mttyd = LocalMttyd.current ?: return
    val open = LocalOpenImage.current
    val pic = rememberPic(mttyd, src)
    val box = picBox(mttyd, src, max)
    when (pic) {
        Pic.Loading -> Box(
            (if (thumb) Modifier.size(Sizes.thumbnail) else box ?: Modifier.size(200.dp, 160.dp)).glass(Corners.row),
            contentAlignment = Alignment.Center,
        ) { UiSpinner(20.dp) }
        is Pic.Failed -> Text(
            "Cannot show $src: ${pic.error}",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = TextSize.small,
        )
        is Pic.Ready -> {
            if (thumb) Image(
                pic.bitmap,
                label,
                Modifier.size(Sizes.thumbnail).clip(Corners.row).clickable { open(src) },
                contentScale = ContentScale.Crop,
            ) else Image(
                pic.bitmap,
                label,
                (box ?: Modifier.heightIn(max = max).widthIn(max = max)).clip(Corners.row).clickable { open(src) },
                contentScale = ContentScale.Fit,
            )
        }
    }
}

/**
 * All images of the chat, full screen, on black. A swipe or an arrow goes to the next image. One tap hides the buttons and shows them again.
 * The buttons are white on a dark disc over a soft shade, so they read on a white screenshot as well as on a black one.
 */
@Composable
internal fun ImageViewer(sources: List<String>, start: Int, onClose: () -> Unit) {
    val mttyd = LocalMttyd.current ?: return
    val context = LocalView.current.context
    val pager = rememberPagerState(start) { sources.size }
    // A zoomed image takes the drag for its pan, so the pager does not swipe.
    var zoomed by remember { mutableStateOf(false) }
    var hud by remember { mutableStateOf(true) }
    val session = remember { mttyd.wanted.value }
    FadeDialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) { close ->
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed) { page ->
                val src = sources[page]
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    when (val pic = rememberPic(mttyd, src, full = true)) {
                        Pic.Loading -> UiSpinner(28.dp)
                        is Pic.Failed -> Text("Cannot show ${src.substringAfterLast('/')}: ${pic.error}", Modifier.padding(Space.lg), color = UiTokens.onScrim)
                        is Pic.Ready -> ZoomableImage(pic.bitmap, src.substringAfterLast('/'), active = page == pager.currentPage, onTap = { hud = !hud }) { zoomed = it }
                    }
                }
            }
            val scope = rememberCoroutineScope()
            for (step in listOf(-1, 1)) androidx.compose.animation.AnimatedVisibility(
                hud && !zoomed && pager.targetPage + step in sources.indices, Modifier.align(if (step < 0) Alignment.CenterStart else Alignment.CenterEnd),
                enter = androidx.compose.animation.fadeIn(UiMotion.fade()), exit = androidx.compose.animation.fadeOut(UiMotion.fade()),
            ) {
                Box(Modifier.safeDrawingPadding().padding(Space.md)) {
                    ViewerButton(
                        if (step < 0) Icons.AutoMirrored.Rounded.KeyboardArrowLeft else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        if (step < 0) "Previous image" else "Next image",
                    ) { (pager.targetPage + step).takeIf { it in sources.indices }?.let { scope.launch { pager.animateScrollToPage(it) } } }
                }
            }
            val current = sources.getOrNull(pager.currentPage)
            val pic = current?.let { mttyd.images[picKey(it, session)] } as? Pic.Ready
            androidx.compose.animation.AnimatedVisibility(
                hud || pic == null, Modifier.align(Alignment.TopCenter), // a picture that does not show keeps the way out
                enter = androidx.compose.animation.fadeIn(UiMotion.fade()), exit = androidx.compose.animation.fadeOut(UiMotion.fade()),
            ) {
                Row(
                    Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(UiTokens.scrim, Color.Transparent)))
                        .safeDrawingPadding().padding(Space.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ViewerButton(UiIcons.Close, "Close", onClick = close)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        if (sources.size > 1) Text(
                            "${pager.currentPage + 1} / ${sources.size}",
                            Modifier.clip(Corners.pill).background(UiTokens.viewerDisc).padding(horizontal = Space.md, vertical = Space.sm),
                            color = UiTokens.onScrim, style = UiTokens.subhead,
                        )
                    }
                    ViewerButton(Icons.Rounded.Download, "Save image", enabled = pic?.full == true) { pic?.let { saveImage(context, it.bitmap, current!!) } }
                }
            }
        }
    }
}

/** A live view ([ScreenButton]) full screen, as the images of the chat: a tap hides the close button, and nothing else reacts. */
@Composable
internal fun LiveViewer(label: String, ratio: Float, content: @Composable () -> Unit, onClose: () -> Unit) {
    var hud by remember { mutableStateOf(true) }
    FadeDialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) { close ->
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Box(Modifier.aspectRatio(ratio).semantics { contentDescription = label }) { content() }
            Box(Modifier.fillMaxSize().clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) { hud = !hud })
            androidx.compose.animation.AnimatedVisibility(
                hud, Modifier.align(Alignment.TopStart), enter = androidx.compose.animation.fadeIn(UiMotion.fade()), exit = androidx.compose.animation.fadeOut(UiMotion.fade()),
            ) { Box(Modifier.safeDrawingPadding().padding(Space.md)) { ViewerButton(UiIcons.Close, "Close", onClick = close) } }
        }
    }
}

/**
 * An image of the viewer. Pinch zooms from 1x to [ZOOM_MAX] around the fingers. A drag pans a zoomed image.
 * A double tap zooms to [ZOOM_DOUBLE_TAP] at the tap, or back to 1x. [onZoom] tells the pager if the image is zoomed.
 * The image goes back to 1x when its page is no longer the [active] page.
 */
@Composable
private fun ZoomableImage(bitmap: ImageBitmap, label: String, active: Boolean, onTap: () -> Unit, onZoom: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val settle = UiMotion.settle<Float>()
    val tap by androidx.compose.runtime.rememberUpdatedState(onTap)
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    // The pan limit: the image edge stops at the screen edge. The fitted image can be smaller than the box.
    fun clamp(o: Offset, s: Float): Offset {
        if (box.width == 0 || bitmap.width == 0) return Offset.Zero
        val fit = minOf(box.width.toFloat() / bitmap.width, box.height.toFloat() / bitmap.height)
        val mx = ((bitmap.width * fit * s - box.width) / 2).coerceAtLeast(0f)
        val my = ((bitmap.height * fit * s - box.height) / 2).coerceAtLeast(0f)
        if (o.x.isNaN() || o.y.isNaN()) return Offset.Zero
        return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }
    val zooming = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    // Animates to a scale; [at] (from the box center) stays under the finger.
    fun zoomTo(target: Float, at: Offset) {
        val s0 = scale; val o0 = offset
        zooming[0]?.cancel()
        zooming[0] = scope.launch {
            androidx.compose.animation.core.animate(s0, target, animationSpec = settle) { s, _ ->
                scale = s; offset = clamp(at - (at - o0) * (s / s0), s)
            }
        }
    }
    LaunchedEffect(active) { if (!active) { scale = 1f; offset = Offset.Zero } }
    LaunchedEffect(active, scale > 1f) { if (active) onZoom(scale > 1f) }
    Image(
        bitmap, label,
        Modifier.fillMaxSize().onSizeChanged { box = it }
            .pointerInput(Unit) {
                detectTapGestures(onTap = { tap() }, onDoubleTap = { p ->
                    val at = p - Offset(box.width / 2f, box.height / 2f)
                    if (scale > 1f) zoomTo(1f, Offset.Zero) else zoomTo(ZOOM_DOUBLE_TAP, at)
                })
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        // One finger on a 1x image: leave the drag to the pager.
                        // The event that lifts the last finger has no pressed pointer: its centroid is Unspecified (NaN). A NaN offset
                        // drew the image nowhere, so the viewer went black after a zoom.
                        val centroid = event.calculateCentroid()
                        if (fingers > 0 && centroid.isSpecified && (fingers > 1 || scale > 1f)) {
                            val s = (scale * event.calculateZoom()).coerceIn(1f, ZOOM_MAX)
                            val at = centroid - Offset(box.width / 2f, box.height / 2f)
                            offset = clamp(at - (at - offset) * (s / scale) + event.calculatePan(), s)
                            scale = s
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
        contentScale = ContentScale.Fit,
    )
}

private const val ZOOM_MAX = 5f
private const val ZOOM_DOUBLE_TAP = 2.5f

/** A white icon on a dark disc with a thin light edge: it shows on every picture. Disabled, it dims and takes no tap. */
@Composable
private fun ViewerButton(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val alpha by animateFloatAsState(if (enabled) 1f else 0.35f, UiMotion.fade(), label = "viewerAlpha")
    Box(
        Modifier.pressScale().graphicsLayer { this.alpha = alpha }.size(UiTokens.hit).clip(CircleShape).background(UiTokens.viewerDisc)
            .border(1.dp, UiTokens.onScrim.copy(alpha = 0.22f), CircleShape).clickable(enabled, onClickLabel = label, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(UiTokens.rowIcon), tint = UiTokens.onScrim) }
}

/** Saves the image as PNG in Pictures/mtty. No permission is needed for the app's own files. */
private fun saveImage(context: android.content.Context, bitmap: ImageBitmap, src: String) {
    val name = src.substringAfterLast('/').substringBeforeLast('.').ifBlank { "image" }
        .replace(Regex("[^\\w.-]"), "_").take(40) + "-" + System.currentTimeMillis() / 1000 + ".png"
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/mtty")
    }
    // The PNG of a large picture takes long to encode: off the main thread.
    val app = context.applicationContext as App
    app.scope.launch {
        val saved = withContext(Dispatchers.IO) {
            val resolver = app.contentResolver
            var uri: android.net.Uri? = null
            val ok = Logs.tryLog("Chat", "save of an image to Pictures/mtty") {
                val at = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
                uri = at
                resolver.openOutputStream(at)!!.use { bitmap.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
            } == true
            if (!ok) uri?.let { at -> Logs.tryLog("Chat", "removal of the empty picture") { resolver.delete(at, null, null) } }
            ok
        }
        Toast.makeText(app, if (saved) "Saved to Pictures/mtty" else "Could not save image", Toast.LENGTH_SHORT).show()
    }
}

@Composable
internal fun CodeBlock(code: String, lang: String, live: Boolean = false, rise: RisingText? = null) {
    Column(Modifier.fillMaxWidth().glass()) {
        Row(Modifier.fillMaxWidth().padding(start = Space.md), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.text.selection.DisableSelection {
                Text(lang.ifEmpty { "code" }, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
            }
            CopyButton(code, "Copy code")
        }
        // Code colours by the fence name (```kotlin): Highlights for 17 languages, our scan for JSON and YAML.
        // Never highlight synchronously on the main thread: render plain monospace while streaming, then highlight on Dispatchers.Default.
        val colors = syntaxColors()
        val styledCode by androidx.compose.runtime.produceState(
            initialValue = AnnotatedString(code),
            code, lang, colors, live,
        ) {
            if (live || lang.isBlank()) {
                value = AnnotatedString(code)
            } else {
                if (value.text != code) value = AnnotatedString(code)
                value = withContext(Dispatchers.Default) { highlight(code, lang.trim().lowercase(), colors) }
            }
        }
        val codeInk = MaterialTheme.colorScheme.onSurface
        Text(
            styledCode,
            Modifier.horizontalScroll(rememberScrollState()).padding(start = Space.md, end = Space.md, bottom = Space.md).risingText(rise, codeInk),
            color = codeInk,
            fontFamily = FontFamily.Monospace,
            fontSize = TextSize.small,
            softWrap = false,
            onTextLayout = { rise?.laidOut(it) },
        )
    }
}

/**
 * One bar of the usage dialog. [warm] is set for the prompt cache only. [pace] is the part of the limit window that is over, in
 * percent: at an even rate the bar is at this mark. Null when the window length is not known.
 */
internal data class UsageBar(
    val key: String, val label: String, val percent: Float, val detail: String, val value: String? = null, val warm: Boolean? = null, val pace: Float? = null,
    /** When the limit is used up at the rate of this window so far (epoch s), if that comes before the reset. */
    val runsOut: Long? = null,
)

/** The length of the limit windows of Claude Code and Codex, in seconds. */
private const val FIVE_HOURS = 5 * 3600L
private const val SEVEN_DAYS = 7 * 86400L

/** The part of a [length] window that is over at [now], in percent. */
private fun paceOf(resetsAt: Long, length: Long, now: Long) = (100f * (length - (resetsAt - now)) / length).coerceIn(0f, 100f)

/** The clock time of a reset: "at 14:05" today or tomorrow, "Mon 14:05" later. */
private fun resetClock(at: Long, now: Long): String {
    val t = java.time.Instant.ofEpochSecond(at).atZone(java.time.ZoneId.systemDefault())
    val clock = "%02d:%02d".format(t.hour, t.minute)
    return if (at - now < 86400) "at $clock" else t.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.US) + " " + clock
}

/**
 * When a limit of a [length] window that resets at [resetsAt] is used up, at the rate of the window so far ([percent] used at
 * [now], all in s). Null when it lasts until the reset, or when too little of the window is over to tell (10 minutes).
 */
internal fun runsOutAt(percent: Float, resetsAt: Long, length: Long, now: Long): Long? {
    val elapsed = length - (resetsAt - now)
    if (percent <= 0f || elapsed < 600) return null
    if (percent >= 100f) return now
    val at = now + ((100f - percent) * elapsed / percent).toLong()
    return at.takeIf { it < resetsAt }
}

private fun limitBar(key: String, label: String, l: Limit, length: Long?, now: Long) =
    if (l.resetsAt <= 0L) UsageBar(key, label, l.percent, if (l.percent > 0f) "No reset time" else "Not used yet")
    else {
        val out = length?.let { runsOutAt(l.percent, l.resetsAt, it, now) }
        // With a forecast behind it the line has room for one of the two times.
        UsageBar(key, label, l.percent, if (out != null) "resets ${resetClock(l.resetsAt, now)}" else "resets in ${left(l.resetsAt)} · ${resetClock(l.resetsAt, now)}",
            pace = length?.let { paceOf(l.resetsAt, it, now) }, runsOut = out)
    }

/** The clock time of [at] (epoch s) for a forecast: "at 14:05" or "Mon 14:05". */
internal fun forecastClock(at: Long, now: Long) = resetClock(at, now)

internal fun usageBars(u: Usage, now: Long, memory: Pair<Long, Long>? = null): List<UsageBar> = buildList {
    u.fiveHour?.let { add(limitBar("5h", "5 hours", it, FIVE_HOURS, now)) }
    u.sevenDay?.let { add(limitBar("7d", "7 days", it, SEVEN_DAYS, now)) }
    u.windows.forEach { add(limitBar("w:${it.label}", it.label, it.limit, null, now)) }
    // No usage yet: the ring shows 0 of 0. A usage with no context (OpenCode) has no context bar.
    if (u.context != null || u.model == null) {
        val c = u.context
        val free = c?.let { (it.size - it.used).coerceAtLeast(0) }
        add(UsageBar("context", "Context", c?.percent ?: 0f, "${tokens(c?.used ?: 0)} of ${tokens(c?.size ?: 0)}" + (free?.takeIf { c.size > 0 }?.let { " · ${tokens(it)} free" } ?: "")))
    }
    // No end is known (OpenCode): only the part of the context that came from the cache.
    u.cache?.takeIf { it.expiresAt == 0L }?.let { c -> add(UsageBar("cache", "Cache", 100f * (c.hitRatio ?: 0.0).toFloat(), "of the context came from the cache", warm = true)) }
    u.cache?.takeIf { it.expiresAt > 0 }?.let { c ->
        val remaining = (c.expiresAt - now).coerceAtLeast(0)
        val warm = remaining > 0
        val hits = c.hitRatio?.let { " · ${(it * 100).toInt()}% cached" }.orEmpty()
        val detail = when {
            warm -> "cached rate$hits"
            else -> c.coldTokens?.let { "next message re-caches ${tokens(it)}" } ?: "next message re-caches"
        }
        add(UsageBar("cache", if (warm) "Cache warm" else "Cache cold", (100f * remaining / (if (c.ttl == "1h") 3600f else 300f)).coerceAtMost(100f), detail, "%d:%02d".format(remaining / 60, remaining % 60), warm))
    }
    memory?.let { (used, total) ->
        val gb = { bytes: Long -> String.format(Locale.US, "%.1f GB", bytes / 1073741824.0) }
        add(UsageBar("memory", "RAM", 100f * used / total.coerceAtLeast(1), "${gb(used)} of ${gb(total)}"))
    }
}

/** The order of the bars: the user moves a bar by holding it. The top bar shows on the ring. */
internal object UsageOrder {
    private const val PREF = "usage.order"
    val keys = MutableStateFlow<List<String>?>(null)

    fun load(context: Context): List<String> = keys.value ?: (context.getSharedPreferences("mtty", Context.MODE_PRIVATE)
        .getString(PREF, "").orEmpty().split(',').filter { it.isNotEmpty() }).also { keys.value = it }

    fun save(context: Context, order: List<String>) {
        keys.value = order
        context.getSharedPreferences("mtty", Context.MODE_PRIVATE).edit().putString(PREF, order.joinToString(",")).apply()
    }

    /** A bar that has no place yet keeps its usual place after the ones that have one. */
    fun sort(bars: List<UsageBar>, order: List<String>) = bars.sortedBy { b -> order.indexOf(b.key).let { if (it < 0) Int.MAX_VALUE else it } }
}

@Composable
internal fun rememberNow(active: Boolean): State<Long> {
    val now = remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    val life = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    // Not in the background: it would wake the phone each second.
    LaunchedEffect(active, life) { if (active) life.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { while (true) { now.longValue = System.currentTimeMillis() / 1000; delay(1000) } } }
    return now
}

@Composable
internal fun rememberUsageOrder(): List<String> {
    val context = LocalContext.current
    remember { UsageOrder.load(context) }
    return UsageOrder.keys.collectAsState().value.orEmpty()
}

/**
 * The usage of the session in front, from the ring of the terminal bar: [UiUsage] over the app in its own window. The close
 * button or Back closes it. BubbleActivity uses it too.
 */
@Composable
fun UsageScreen(usage: Usage?, window: String? = null, onDismiss: () -> Unit) {
    FadeDialog(
        onDismiss, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) { close -> UiUsage(usage, window = window, onClose = close) }
}

/** The memory of the phone in use (used, total in bytes), read every 2 s while [active] and the app is on screen. */
@Composable
internal fun rememberMemory(active: Boolean): State<Pair<Long, Long>?> {
    val context = LocalContext.current
    val am = remember { context.getSystemService(ActivityManager::class.java) }
    val memory = remember { mutableStateOf<Pair<Long, Long>?>(null) }
    val life = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(active, life) {
        if (active) life.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
                memory.value = (mem.totalMem - mem.availMem) to mem.totalMem
                delay(2000)
            }
        }
    }
    return memory
}

private fun left(at: Long): String {
    val s = (at - System.currentTimeMillis() / 1000).coerceAtLeast(0)
    val d = s / 86400
    val h = s % 86400 / 3600
    val m = s % 3600 / 60
    return when {
        d > 0 -> "$d d $h h"
        h > 0 -> "$h h $m min"
        else -> "$m min"
    }
}

/** One formatter per pattern and locale: a formatter is immutable, and a new one per row cost each recomposition. */
private val timeFormats = java.util.concurrent.ConcurrentHashMap<Pair<String, Locale>, java.time.format.DateTimeFormatter>()

/** [ms] (since 1970) in [pattern], in the locale and time zone of the phone now. */
internal fun formatMillis(ms: Long, pattern: String): String {
    val locale = Locale.getDefault()
    val fmt = timeFormats.getOrPut(pattern to locale) { java.time.format.DateTimeFormatter.ofPattern(pattern, locale) }
    return fmt.format(java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()))
}

internal fun formatTime(ts: Long): String = formatMillis(ts, "HH:mm")

internal fun tokens(n: Long) = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1_000_000f)
    n >= 1000 -> "${n / 1000}k"
    else -> "$n"
}

/** Scales the text of the chat rows by the Chat text size setting (Appearance). Sizes in dp stay: touch targets keep 48 dp. */
@Composable
internal fun ChatTextScale(content: @Composable () -> Unit) {
    val d = androidx.compose.ui.platform.LocalDensity.current
    val scale = ChatLook.chatText.scale
    if (scale == 1f) content()
    else {
        val scaled = remember(d, scale) { androidx.compose.ui.unit.Density(d.density, d.fontScale * scale) }
        CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides scaled, content = content)
    }
}

