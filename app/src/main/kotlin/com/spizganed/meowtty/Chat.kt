package com.spizganed.meowtty

import android.content.ClipData
import android.content.ClipboardManager
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import android.content.ContentValues
import android.graphics.Bitmap
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.coroutines.launch
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.TextUnit

/** Usage state colours: grey below 60 %, the orange accent from 60 %, red from 85 %. */
@Composable
private fun levelColor(percent: Float) = when {
    percent >= 85f -> MaterialTheme.colorScheme.error
    percent >= 60f -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

private val DiffAdd = Color(0xFF1E3A26)
private val DiffRemove = Color(0xFF45201F)

/** The link that loads images for the chat. */
private val LocalAgentd = staticCompositionLocalOf<Agentd?> { null }

/** Opens the image viewer on one image source. */
private val LocalOpenImage = staticCompositionLocalOf<(String) -> Unit> { {} }

/** Every image source of the chat, in chat order, for the viewer. */
private fun imageSources(items: List<ChatItem>) = items.flatMap { item ->
    when (item) {
        is ChatItem.Image -> listOf(item.src)
        is ChatItem.Tool -> item.images
        is ChatItem.Reply -> blocks(item.text).filterIsInstance<Block.Picture>().map { it.src }
        is ChatItem.User, is ChatItem.Failure -> emptyList()
    }
}.distinct()

/** The conversation as native UI. The newest item stays in view while the user is at the end. */
@Composable
fun ChatView(agentd: Agentd, items: List<ChatItem>, busy: Boolean, cwd: String?) {
    CompositionLocalProvider(LocalAgentd provides agentd) { Chat(items, busy, cwd) }
}

@Composable
private fun Chat(items: List<ChatItem>, busy: Boolean, cwd: String?) {
    val sources = remember(items) { imageSources(items) }
    var viewing by remember { mutableStateOf<String?>(null) }
    CompositionLocalProvider(LocalOpenImage provides { viewing = it }) { ChatList(items, busy, cwd) }
    viewing?.let { src -> ImageViewer(sources, sources.indexOf(src).coerceAtLeast(0)) { viewing = null } }
}

@Composable
private fun ChatList(items: List<ChatItem>, busy: Boolean, cwd: String?) {
    val list = rememberLazyListState()
    var seen by remember { mutableIntStateOf(0) }
    LaunchedEffect(items.size) {
        val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        if (items.isNotEmpty() && (seen == 0 || last >= seen - 2)) {
            if (items.size - seen > 3) list.scrollToItem(items.size) else list.animateScrollToItem(items.size)
        }
        seen = items.size
    }
    if (items.isEmpty()) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            LogoCat(140)
            Spacer(Modifier.height(16.dp))
            Text("No messages yet. Write one below.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
        items(items, key = { it.id }) { item ->
            when (item) {
                is ChatItem.User -> UserBubble(item.text)
                is ChatItem.Reply -> Reply(item.text)
                is ChatItem.Image -> Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.CenterEnd) {
                    ChatImage(item.src, "Image you sent")
                }
                is ChatItem.Tool -> ToolCard(item, running = busy && item.result == null, cwd = cwd)
                is ChatItem.Failure -> FailureCard(item.text)
            }
        }
        item(key = "working") {
            AnimatedVisibility(busy, enter = fadeIn(tween(Motion.SMALL)), exit = fadeOut(tween(Motion.PRESS))) {
                Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Working…", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                }
            }
        }
    }
}

/** A failed turn. The text is the error of the provider. The red edge and the label say it is an error. */
@Composable
private fun FailureCard(text: String) {
    val red = MaterialTheme.colorScheme.error
    SelectionContainer {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 8.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface)
                .border(1.dp, red.copy(alpha = 0.6f), RoundedCornerShape(14.dp)).padding(14.dp),
        ) {
            Text("The model returned an error", color = red, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))
            Text(text, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp)
        }
    }
}

@Composable
private fun UserBubble(text: String) {
    Box(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp), contentAlignment = Alignment.CenterEnd) {
        SelectionContainer {
            Text(
                text,
                Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 15.sp,
            )
        }
    }
}

@Composable
private fun Reply(text: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Markdown(text)
        CopyButton(text, "Copy reply")
    }
}

@Composable
internal fun CopyButton(text: String, label: String) {
    val view = LocalView.current
    IconButton({
        view.context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }) {
        Icon(Icons.Rounded.ContentCopy, label, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One line that names what the tool does, for the folded card. */
private fun summary(tool: ChatItem.Tool, cwd: String?): String {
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
        else -> i.values.firstOrNull()
    }?.lineSequence()?.firstOrNull() ?: ""
}

/** A tool call as a card that folds. Open, it shows the input (a diff for Edit) and the result. */
@Composable
private fun ToolCard(tool: ChatItem.Tool, running: Boolean, cwd: String?) {
    var open by rememberSaveable(tool.id) { mutableStateOf(false) }
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(Motion.SMALL), label = "fold")
    Column(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { open = !open }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(tool.name, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Spacer(Modifier.width(8.dp))
            Text(
                summary(tool, cwd),
                Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            when {
                running -> CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                tool.error -> Icon(Icons.Rounded.ErrorOutline, "Failed", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
            }
            Icon(
                Icons.Rounded.ExpandMore,
                if (open) "Fold" else "Open",
                Modifier.padding(start = 4.dp).size(20.dp).rotate(turn),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(open, enter = expandVertically(tween(Motion.SMALL)) + fadeIn(tween(Motion.SMALL)),
            exit = shrinkVertically(tween(Motion.PRESS)) + fadeOut(tween(Motion.PRESS))) {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                ToolInput(tool)
                tool.result?.takeIf { it.isNotBlank() }?.let { r ->
                    Spacer(Modifier.height(8.dp))
                    Mono(r, if (tool.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                tool.images.forEach { src ->
                    Spacer(Modifier.height(8.dp))
                    ChatImage(src, "Image from ${tool.name}")
                }
            }
        }
    }
}

@Composable
private fun ToolInput(tool: ChatItem.Tool) {
    val i = tool.input
    val old = i["old_string"]
    val new = i["new_string"]
    when {
        old != null && new != null -> Diff(old, new)
        tool.name == "Bash" -> Mono("$ ${i["command"] ?: ""}", MaterialTheme.colorScheme.onSurface)
        tool.name == "Write" -> Diff("", i["content"] ?: "")
        else -> Mono(i.entries.joinToString("\n") { "${it.key}: ${it.value}" }, MaterialTheme.colorScheme.onSurface)
    }
}

/** The removed lines, then the added lines. Each line has a sign as well as a colour. */
@Composable
private fun Diff(old: String, new: String) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).heightIn(max = 360.dp).verticalScroll(rememberScrollState())
        .horizontalScroll(rememberScrollState())) {
        if (old.isNotEmpty()) old.lines().forEach { DiffLine("- $it", DiffRemove) }
        new.lines().forEach { DiffLine("+ $it", DiffAdd) }
    }
}

@Composable
private fun DiffLine(text: String, bg: Color) {
    Text(
        text,
        Modifier.background(bg).padding(horizontal = 8.dp).widthIn(min = 600.dp),
        color = MaterialTheme.colorScheme.onSurface,
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        softWrap = false,
    )
}

@Composable
private fun Mono(text: String, color: Color) {
    SelectionContainer {
        Text(
            text,
            Modifier.fillMaxWidth().heightIn(max = 300.dp).clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).verticalScroll(rememberScrollState()).padding(8.dp),
            color = color,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
        )
    }
}

// Markdown: the subset Claude Code writes. Code fences, headings, lists, quotes, rules, tables as plain
// monospace, and inline code, bold, italic and links.

private sealed interface Block {
    data class Code(val text: String, val lang: String) : Block
    data class Heading(val level: Int, val text: String) : Block
    data class Item(val marker: String, val indent: Int, val text: String) : Block
    data class Quote(val text: String) : Block
    data class Table(val text: String) : Block
    data class Para(val text: String) : Block
    data class Picture(val alt: String, val src: String) : Block
    data object Rule : Block
}

private val HEADING = Regex("^(#{1,6})\\s+(.*)")
private val PICTURE = Regex("^!\\[([^\\]]*)]\\(([^)\\s]+)\\)$")
private val ITEM = Regex("^(\\s*)([-*+]|\\d+[.)])\\s+(.*)")

private fun blocks(md: String): List<Block> {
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
        when {
            t.startsWith("```") -> {
                flush()
                val lang = t.removePrefix("```").trim()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) code.appendLine(lines[i++])
                out += Block.Code(code.toString().trimEnd('\n'), lang)
            }
            t.isEmpty() -> flush()
            PICTURE.matches(t) -> { flush(); PICTURE.find(t)!!.let { out += Block.Picture(it.groupValues[1], it.groupValues[2]) } }
            HEADING.matches(t) -> { flush(); HEADING.find(t)!!.let { out += Block.Heading(it.groupValues[1].length, it.groupValues[2]) } }
            t == "---" || t == "***" -> { flush(); out += Block.Rule }
            ITEM.matches(line) -> {
                flush()
                ITEM.find(line)!!.let { out += Block.Item(it.groupValues[2], it.groupValues[1].length / 2, it.groupValues[3]) }
            }
            t.startsWith(">") -> { flush(); out += Block.Quote(t.removePrefix(">").trim()) }
            t.startsWith("|") -> {
                flush()
                val table = StringBuilder()
                while (i < lines.size && lines[i].trim().startsWith("|")) table.appendLine(lines[i++].trim())
                out += Block.Table(table.toString().trimEnd())
                continue
            }
            else -> para.append(t).append(' ')
        }
        i++
    }
    flush()
    return out
}

@Composable
private fun Markdown(md: String) {
    val color = MaterialTheme.colorScheme.onSurface
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (b in blocks(md)) when (b) {
                is Block.Code -> CodeBlock(b.text, b.lang)
                is Block.Heading -> LinkText(
                    inline(b.text), color = color, fontWeight = FontWeight.SemiBold,
                    fontSize = if (b.level <= 2) 17.sp else 15.sp,
                )
                is Block.Item -> Row(Modifier.padding(start = (b.indent * 16).dp)) {
                    Text(if (b.marker[0].isDigit()) b.marker else "•", Modifier.width(22.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp)
                    LinkText(inline(b.text), color = color, fontSize = 15.sp)
                }
                is Block.Quote -> LinkText(
                    inline(b.text),
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp,
                )
                is Block.Table -> Text(
                    b.text,
                    Modifier.horizontalScroll(rememberScrollState()),
                    color = color, fontFamily = FontFamily.Monospace, fontSize = 12.sp, softWrap = false,
                )
                is Block.Para -> LinkText(inline(b.text), color = color, fontSize = 15.sp, lineHeight = 22.sp)
                Block.Rule -> HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                is Block.Picture -> ChatImage(b.src, b.alt.ifBlank { b.src })
            }
        }
    }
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
) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val view = LocalView.current
    Text(
        text,
        modifier.pointerInput(text) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                val l = layout ?: return@awaitEachGesture
                val at = l.getOffsetForPosition(held.position).coerceAtMost(text.length - 1).coerceAtLeast(0)
                val url = (text.getLinkAnnotations(at, at + 1).firstOrNull()?.item as? LinkAnnotation.Url)?.url
                    ?: return@awaitEachGesture
                held.consume()
                view.context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Link", url))
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                Toast.makeText(view.context, "Link copied", Toast.LENGTH_SHORT).show()
            }
        },
        color = color, fontSize = fontSize, fontWeight = fontWeight, lineHeight = lineHeight,
        onTextLayout = { layout = it },
    )
}

private val INLINE = Regex("`([^`]+)`|\\*\\*(.+?)\\*\\*|\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)|(?<![\\w*])\\*([^*\\s][^*]*?)\\*(?!\\w)|(?<!\\w)_([^_\\s][^_]*?)_(?!\\w)|(https?://[^\\s<>]*[^\\s<>.,;:!?)\\]'\"*_])")

@Composable
private fun inline(text: String): AnnotatedString {
    val code = MaterialTheme.colorScheme.primary
    val link = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary))
    return remember(text) {
        buildAnnotatedString {
            var at = 0
            for (m in INLINE.findAll(text)) {
                append(text, at, m.range.first)
                val g = m.groupValues
                when {
                    g[1].isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = code, fontSize = 13.sp)) { append(g[1]) }
                    g[2].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(g[2]) }
                    g[3].isNotEmpty() -> withLink(LinkAnnotation.Url(g[4], link)) { append(g[3]) }
                    g[7].isNotEmpty() -> withLink(LinkAnnotation.Url(g[7], link)) { append(g[7]) }
                    else -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(g[5].ifEmpty { g[6] }) }
                }
                at = m.range.last + 1
            }
            append(text, at, text.length)
        }
    }
}

/**
 * An image in the chat, at most 320 dp high. A tap opens the viewer on it.
 * While it loads, a box of the final height holds its place.
 */
@Composable
private fun ChatImage(src: String, label: String) {
    val agentd = LocalAgentd.current ?: return
    val open = LocalOpenImage.current
    LaunchedEffect(src) { agentd.image(src) }
    when (val pic = agentd.images[src] ?: Pic.Loading) {
        Pic.Loading -> Box(
            Modifier.size(200.dp, 160.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface),
            contentAlignment = Alignment.Center,
        ) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
        is Pic.Failed -> Text(
            "Cannot show $src: ${pic.error}",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
        )
        is Pic.Ready -> {
            Image(
                pic.bitmap,
                label,
                Modifier.heightIn(max = 320.dp).widthIn(max = 320.dp).clip(RoundedCornerShape(12.dp)).clickable { open(src) },
                contentScale = ContentScale.Fit,
            )
        }
    }
}

/**
 * All images of the chat, full screen. A swipe or the arrow buttons go to the next image.
 * Top right: Save (to Pictures/MeowTTY) and Close.
 */
@Composable
private fun ImageViewer(sources: List<String>, start: Int, onClose: () -> Unit) {
    val agentd = LocalAgentd.current ?: return
    val context = LocalView.current.context
    val pager = rememberPagerState(start) { sources.size }
    val scope = rememberCoroutineScope()
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                val src = sources[page]
                LaunchedEffect(src) { agentd.image(src) }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    when (val pic = agentd.images[src] ?: Pic.Loading) {
                        Pic.Loading -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                        is Pic.Failed -> Text("Cannot show $src: ${pic.error}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        is Pic.Ready -> Image(pic.bitmap, src.substringAfterLast('/'), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    }
                }
            }
            Row(
                Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val pic = agentd.images[sources[pager.currentPage]] as? Pic.Ready
                ViewerButton(Icons.Rounded.Download, "Save image", enabled = pic != null) {
                    pic?.let { saveImage(context, it.bitmap, sources[pager.currentPage]) }
                }
                ViewerButton(Icons.Rounded.Close, "Close", onClick = onClose)
            }
            if (sources.size > 1) {
                Row(
                    Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    ViewerButton(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous image", enabled = pager.currentPage > 0) {
                        scope.launch { pager.animateScrollToPage(pager.currentPage - 1) }
                    }
                    Text("${pager.currentPage + 1} / ${sources.size}", color = Color.White, fontSize = 14.sp)
                    ViewerButton(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Next image", enabled = pager.currentPage < sources.lastIndex) {
                        scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
                    }
                }
            }
        }
    }
}

/** A round 48 dp button on a dark disc, so it shows on light and dark images. */
@Composable
private fun ViewerButton(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(
        onClick,
        Modifier.size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)),
        enabled = enabled,
    ) {
        Icon(icon, label, tint = if (enabled) Color.White else Color.White.copy(alpha = 0.35f))
    }
}

/** Saves the image as PNG in Pictures/MeowTTY. No permission is needed for the app's own files. */
private fun saveImage(context: android.content.Context, bitmap: ImageBitmap, src: String) {
    val name = src.substringAfterLast('/').substringBeforeLast('.').ifBlank { "image" }
        .replace(Regex("[^\\w.-]"), "_").take(40) + "-" + System.currentTimeMillis() / 1000 + ".png"
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MeowTTY")
    }
    val saved = runCatching {
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
        context.contentResolver.openOutputStream(uri)!!.use { bitmap.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }.isSuccess
    Toast.makeText(context, if (saved) "Saved to Pictures/MeowTTY" else "Could not save the image", Toast.LENGTH_SHORT).show()
}

@Composable
private fun CodeBlock(code: String, lang: String) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(lang.ifEmpty { "code" }, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            CopyButton(code, "Copy code")
        }
        Text(
            code,
            Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            color = MaterialTheme.colorScheme.onSurface,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            softWrap = false,
        )
    }
}

/** The 5 h use as a ring. A tap opens the usage sheet. */
@Composable
fun UsageRing(usage: Usage, onClick: () -> Unit) {
    val percent = usage.fiveHour?.percent ?: 0f
    val sweep by animateFloatAsState(percent / 100f, Motion.settle(), label = "ring")
    val color by animateColorAsState(levelColor(percent), tween(Motion.SMALL), label = "ring-color")
    val track = MaterialTheme.colorScheme.outline
    IconButton(onClick, Modifier.semantics { contentDescription = "Usage: 5 hours ${percent.toInt()} percent" }) {
        Canvas(Modifier.size(24.dp)) {
            val stroke = Stroke(3.dp.toPx(), cap = StrokeCap.Round)
            drawArc(track, 0f, 360f, false, style = stroke)
            drawArc(color, -90f, 360f * sweep.coerceIn(0f, 1f), false, style = stroke)
        }
    }
}

/** A thin bar with the used part of the context window. A tap opens the usage sheet. */
@Composable
fun ContextBar(context: Context, onClick: () -> Unit) {
    val part by animateFloatAsState(context.percent / 100f, Motion.settle(), label = "context")
    val color by animateColorAsState(levelColor(context.percent), tween(Motion.SMALL), label = "context-color")
    val track = MaterialTheme.colorScheme.outline
    Canvas(
        Modifier.fillMaxWidth().height(12.dp).clickable(onClick = onClick).padding(horizontal = 12.dp)
            .semantics { contentDescription = "Context ${context.percent.toInt()} percent used" },
    ) {
        val y = size.height / 2
        val w = 3.dp.toPx()
        drawLine(track, Offset(0f, y), Offset(size.width, y), w, StrokeCap.Round)
        drawLine(color, Offset(0f, y), Offset(size.width * part.coerceIn(0f, 1f), y), w, StrokeCap.Round)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageSheet(usage: Usage, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text(usage.model ?: "Usage", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            usage.fiveHour?.let { UsageRow("5 hours", it.percent, "resets in ${left(it.resetsAt)}") }
            usage.sevenDay?.let { UsageRow("7 days", it.percent, "resets in ${left(it.resetsAt)}") }
            usage.context?.let { UsageRow("Context", it.percent, "${tokens(it.used)} of ${tokens(it.size)} tokens") }
            if (usage.fiveHour == null && usage.sevenDay == null) {
                Text("Claude Code reports no usage limits for this account.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun UsageRow(label: String, percent: Float, detail: String) {
    val color = levelColor(percent)
    val track = MaterialTheme.colorScheme.outline
    Column {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            Text("${percent.toInt()} %", color = color, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(8.dp))
        Canvas(Modifier.fillMaxWidth().height(6.dp)) {
            val y = size.height / 2
            drawLine(track, Offset(0f, y), Offset(size.width, y), size.height, StrokeCap.Round)
            drawLine(color, Offset(0f, y), Offset(size.width * (percent / 100f).coerceIn(0f, 1f), y), size.height, StrokeCap.Round)
        }
        Spacer(Modifier.height(6.dp))
        Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    }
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

private fun tokens(n: Long) = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1_000_000f)
    n >= 1000 -> "${n / 1000}k"
    else -> "$n"
}
