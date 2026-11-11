package com.spizganed.meowtty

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
import android.os.SystemClock
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameMillis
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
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


/** The link that loads images for the chat. */
internal val LocalAgentd = staticCompositionLocalOf<Agentd?> { null }

/** Opens the image viewer on one image source. */
internal val LocalOpenImage =staticCompositionLocalOf<(String) -> Unit> { {} }

/** Every image source of the chat, in chat order, for the viewer. */
internal fun imageSources(items: List<ChatItem>) = items.flatMap { item ->
    when (item) {
        is ChatItem.Image -> listOf(item.src)
        is ChatItem.Tool -> item.images
        is ChatItem.Reply -> blocks(item.text).filterIsInstance<Block.Picture>().map { it.src }
        is ChatItem.User, is ChatItem.Failure, is ChatItem.Notice, is ChatItem.Thinking -> emptyList()
    }
}.distinct()

/** The conversation as native UI. The newest item stays in view while the user is at the end. */
@Composable
fun ChatView(agentd: Agentd, items: List<ChatItem>, busy: Boolean, cwd: String?, localStats: Map<String, LocalStats> = emptyMap(), ready: Boolean = true, working: Working? = null, scroll: ChatScroll = remember { ChatScroll() }) {
    CompositionLocalProvider(LocalAgentd provides agentd) { Chat(items, busy, cwd, localStats, ready, working, scroll) }
}

/**
 * The scroll place of a chat and its pin to the end. The session screen keeps it while the terminal covers the chat,
 * so the chat comes back where the user left it, or at the end when it followed the end.
 */
class ChatScroll {
    val list = androidx.compose.foundation.lazy.LazyListState()
    var pinned by mutableStateOf(true)
}

@Composable
private fun Chat(items: List<ChatItem>, busy: Boolean, cwd: String?, localStats: Map<String, LocalStats> = emptyMap(), ready: Boolean = true, working: Working? = null, scroll: ChatScroll) {
    val sources = remember(items) { imageSources(items) }
    var viewing by remember { mutableStateOf<String?>(null) }
    // A tap on a path in a reply opens it in the Files screen. Any other link goes to the browser.
    val agentd = LocalAgentd.current
    val system = androidx.compose.ui.platform.LocalUriHandler.current
    val handler = remember(agentd, cwd, system) {
        object : androidx.compose.ui.platform.UriHandler {
            override fun openUri(uri: String) {
                if (uri.startsWith(FILE_SCHEME)) agentd?.send("open", "path" to uri.removePrefix(FILE_SCHEME), "cwd" to cwd)
                else system.openUri(uri)
            }
        }
    }
    CompositionLocalProvider(LocalOpenImage provides { viewing = it }, androidx.compose.ui.platform.LocalUriHandler provides handler) { ChatList(items, busy, cwd, localStats, ready, working, scroll) }
    viewing?.let { src -> ImageViewer(sources, sources.indexOf(src).coerceAtLeast(0)) { viewing = null } }
}

@Composable
private fun ChatList(items: List<ChatItem>, busy: Boolean, cwd: String?, localStats: Map<String, LocalStats> = emptyMap(), ready: Boolean = true, working: Working? = null, scroll: ChatScroll) {
    val list = scroll.list
    // A reset with no items can come for a moment: a status write, a transcript that is not written yet. The rows
    // stay for 600 ms, so the chat does not blink to the mark and back.
    var shown by remember { mutableStateOf(items) }
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(600); settled = true }
    // Keys of the rows that pop in. A row leaves the set when its pop ends. The first load and a bulk load add none.
    val pops = remember { mutableSetOf<String>() }
    LaunchedEffect(items) {
        if (items.isEmpty()) delay(600)
        val added = items.map { it.key }.toSet() - shown.map { it.key }.toSet()
        if (shown.isNotEmpty() && added.size <= 3) pops += added
        shown = items
    }
    // The chat follows the end while it is pinned. A drag of the user unpins it at once. When a scroll of the user ends,
    // the chat is pinned again only if it rests at the end. A scroll of the app (the follow, a jump) does not change the
    // flag: new rows can come while it runs, and its end would unpin the chat. A send pins it.
    var pinned by scroll::pinned
    LaunchedEffect(list) {
        var dragged = false
        launch {
            list.interactionSource.interactions.collect {
                if (it is androidx.compose.foundation.interaction.DragInteraction.Start) { dragged = true; pinned = false }
            }
        }
        snapshotFlow { list.isScrollInProgress }.collect { moving ->
            if (!moving && dragged) { dragged = false; pinned = !list.canScrollForward }
        }
    }
    var count by remember { mutableIntStateOf(0) }
    LaunchedEffect(shown.size) {
        val last = shown.lastOrNull()
        if (last is ChatItem.User && last.id.startsWith(PENDING) && shown.size > count) pinned = true
        if (pinned && shown.isNotEmpty()) {
            if (shown.size - count > 3) list.scrollToItem(shown.size) else list.animateScrollToItem(shown.size)
        }
        count = shown.size
    }
    // A streaming reply grows the last row with no new item, and the keyboard makes the list shorter: follow the end
    // while pinned. The flow also fires when a scroll ends, so growth during a scroll is not lost.
    LaunchedEffect(list) {
        // Scroll by the gap, not to an item: a jump to an item lays out every row again, and the rows fade in (a flash).
        // Was: scrollToItem(Int.MAX_VALUE), and the chat flashed when the message box grew or a tool call opened.
        snapshotFlow { list.canScrollForward && pinned && !list.isScrollInProgress }.collect { if (it) list.scrollBy(1_000_000f) }
    }
    // The empty screen and the list cross-fade, so the first message does not snap.
    androidx.compose.animation.Crossfade(shown.isEmpty(), animationSpec = tween(Motion.SCREEN), label = "chat-empty") { empty ->
    if (empty) {
        if (!ready) { StartingUp(); return@Crossfade }
        // A chat that loads shows nothing for a moment, not "No messages yet".
        if (!settled) return@Crossfade
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("No messages yet. Write one below.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (busy) {
                Spacer(Modifier.height(Space.lg))
                WorkingSpinner(22)
            }
        }
        return@Crossfade
    }
    // Images that the user sends one after another show in one row. The first image of a run holds the whole run;
    // the other images of the run show nothing.
    val imageRuns = remember(shown) {
        val runs = mutableMapOf<String, List<String>>()
        var first: String? = null
        for (item in shown) {
            if (item is ChatItem.Image) {
                if (first == null) { first = item.key; runs[item.key] = listOf(item.src) }
                else runs[first!!] = runs.getValue(first!!) + item.src
            } else first = null
        }
        runs
    }
    // Compact tool steps: a run of two or more tool cards in a row shows as one card. A thinking reply ends the run. The first item of the
    // run holds the whole run; the other items of the run show nothing.
    val compact = AppTheme.toolSteps == ToolSteps.Compact
    val toolRuns = remember(shown, compact) {
        val runs = mutableMapOf<String, List<ChatItem>>()
        if (compact) {
            var run = mutableListOf<ChatItem>()
            fun close() { if (run.count { it is ChatItem.Tool } >= 2) runs[run.first().key] = run; run = mutableListOf() }
            for (item in shown) if (item is ChatItem.Tool) run += item else close()
            close()
        }
        runs
    }
    val inRun = remember(toolRuns) { toolRuns.values.flatMap { r -> r.drop(1).map { it.key } }.toSet() }
    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(horizontal = Space.md, vertical = Space.sm)) {
        items(shown, key = { it.key }) { item ->
            // A new row fades in and the rows around it settle into place. Rows of the first load do not animate.
            val pop = remember { item.key in pops }
            // A new tool step fades in too, so a call that starts is seen.
            Box(Modifier.animateItem(fadeInSpec = if (item is ChatItem.Tool) androidx.compose.animation.core.tween(Motion.SMALL) else null, fadeOutSpec = null, placementSpec = Motion.settle()).then(if (item is ChatItem.Tool) Modifier.animateContentSize(Motion.settle()) else Modifier).popIn(pop && (item is ChatItem.User || item is ChatItem.Reply), item is ChatItem.User) { pops -= item.key }) {
            ChatTextScale {
            when (item) {
                is ChatItem.User -> UserBubble(item.text, item.ts, pending = item.id.startsWith(PENDING))
                is ChatItem.Reply -> REACTION.matchEntire(item.text.trim())?.let { ReactionMark(it.groupValues[1].trim()) }
                    ?: Reply(item.text, item.ts, item.speed, live = item.id == "live")
                is ChatItem.Image -> imageRuns[item.key]?.let { srcs -> ImageRow(srcs) }
                // A call and a run of calls share one slot: the size glides and the content cross-fades, so the row never jumps.
                is ChatItem.Tool -> if (item.key !in inRun) androidx.compose.animation.Crossfade(toolRuns[item.key], animationSpec = tween(Motion.SMALL), label = "toolRun") { run ->
                    if (run != null) ToolGroup(run, busy, cwd) else ToolCard(item, running = busy && item.result == null, cwd = cwd)
                }
                is ChatItem.Failure -> FailureCard(item.text, item.ts)
                is ChatItem.Notice -> NoticeLine(item.text, item.ts)
                is ChatItem.Thinking -> Reply(item.text, item.ts, live = busy && item.id == "live-think") // some models write their narration here: it reads as a reply
            }
            }
            }
        }
        item(key = "working") {
            // One working row for every harness, below the chats. No bubble shows its own spinner.
            // The row carries the word of the spinner, the time of the turn, the tokens or the speed.
            AnimatedVisibility(busy, exit = fadeOut(tween(Motion.PRESS))) {
                Row(Modifier.padding(vertical = Space.md), verticalAlignment = Alignment.CenterVertically) {
                    WorkingSpinner()
                    val speed = localStats.values.firstOrNull { it.running }
                    val speedSuffix = if (speed != null && speed.genTps > 0) "  ${"%.1f".format(speed.genTps)} tok/s" else ""
                    val label = when {
                        !ready -> "Starting up…"
                        else -> workingLabel(working) ?: speedSuffix.trim()
                    }
                    if (label.isNotEmpty()) {
                        Spacer(Modifier.width(10.dp))
                        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    // The Stop button is the icon in the chat box: it takes the place of Send while the agent works.
                }
            }
        }
    }
    // Scrolled up: a button above the chat box goes back to the newest message. A long way jumps near the end at
    // once, then the last rows scroll in, so the trip is fast but the eye still sees the direction.
    val scope = rememberCoroutineScope()
    AnimatedVisibility(
        !pinned && list.canScrollForward, Modifier.align(Alignment.BottomCenter).padding(bottom = Space.sm),
        enter = fadeIn(tween(Motion.SMALL)) + scaleIn(tween(Motion.SMALL), 0.6f), exit = fadeOut(tween(Motion.PRESS)) + scaleOut(tween(Motion.PRESS), 0.6f),
    ) {
        androidx.compose.material3.FilledTonalIconButton({
            pinned = true
            scope.launch {
                val end = list.layoutInfo.totalItemsCount - 1
                if (end - list.firstVisibleItemIndex > JUMP_ROWS) list.scrollToItem(end - JUMP_ROWS)
                list.animateScrollToItem(end)
            }
        }) { Icon(Icons.Rounded.KeyboardArrowDown, "Go to the newest message", tint = MaterialTheme.colorScheme.primary) }
    }
    }
    }
}

/** The jump to the newest message scrolls the last rows; rows before them it skips at once. */
private const val JUMP_ROWS = 6

/**
 * A new bubble pops in like a message in Messenger: it grows from the bottom corner next to its side (right for the
 * user, left for a reply), rises a little and fades in, with a small overshoot. Reduced motion: a fade only.
 */
@Composable
private fun Modifier.popIn(on: Boolean, fromRight: Boolean, done: () -> Unit): Modifier {
    if (!on) return this
    val still = Motion.reduced()
    val p = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(Unit) {
        if (still) p.animateTo(1f, tween(Motion.SMALL)) else p.animateTo(1f, Motion.pop())
        done()
    }
    val rise = with(androidx.compose.ui.platform.LocalDensity.current) { Space.lg.toPx() }
    return graphicsLayer {
        alpha = (p.value * 2f).coerceIn(0f, 1f)
        if (!still) {
            val k = 0.7f + 0.3f * p.value
            scaleX = k; scaleY = k
            translationY = (1f - p.value) * rise
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(if (fromRight) 1f else 0f, 1f)
        }
    }
}

/** The spinner of a working turn: one style for every harness and every place. */
@Composable
internal fun WorkingSpinner(size: Int = 18) {
    if (LocalGlassStyle.current) { GlassSpinner(size.dp); return }
    CircularProgressIndicator(
        Modifier.size(size.dp).semantics { contentDescription = "Working" },
        strokeWidth = 2.dp,
        color = MaterialTheme.colorScheme.primary,
    )
}

/**
 * The line of a working Claude Code window: "Cascading… 1m 44s · ↓ 5.9k tokens". agentd sends the word, the time
 * and the tokens when they change; the app counts the time on from the moment of the message.
 */
@Composable
internal fun workingLabel(working: Working?): String? {
    if (working == null) return null
    var now by remember { mutableLongStateOf(working.at) }
    LaunchedEffect(working.at, working.elapsedMs) {
        while (true) { now = System.currentTimeMillis(); delay(500) }
    }
    val elapsed = working.elapsedMs?.let { it + (now - working.at).coerceAtLeast(0) }
    return buildList {
        add("${working.verb}…")
        if (elapsed != null) add(shortDuration(elapsed))
        if (working.tokens != null) add("↓ ${tokenCount(working.tokens)} tokens")
    }.joinToString(" ")
}

/** "12s", "1m 44s" or "1h 2m". */
private fun shortDuration(ms: Long): String {
    val s = ms / 1000
    return when {
        s < 60 -> "${s}s"
        s < 3600 -> "${s / 60}m ${s % 60}s"
        else -> "${s / 3600}h ${s % 3600 / 60}m"
    }
}

/** "5.9k" for 5900, as Claude Code writes it. */
private fun tokenCount(n: Long) = if (n >= 1000) "%.1fk".format(n / 1000.0) else "$n"

/** New characters of a streaming reply fade in over [Motion.FADE_IN] ms. Text that was there at the first frame does not fade. */
@Composable
private fun fadeIn(text: AnnotatedString, color: Color): AnnotatedString {
    val still = Motion.reduced()
    class Mark(val start: Int, val end: Int, val at: Long)
    val marks = remember { ArrayList<Mark>() }
    val last = remember { intArrayOf(text.length) }
    var now by remember { mutableLongStateOf(0L) }
    if (text.length > last[0]) marks.add(Mark(last[0], text.length, SystemClock.uptimeMillis()))
    last[0] = text.length
    LaunchedEffect(text.length) {
        while (marks.isNotEmpty()) {
            withFrameMillis { }
            now = SystemClock.uptimeMillis()
            marks.removeAll { now - it.at >= Motion.FADE_IN }
        }
    }
    if (still || marks.isEmpty()) return text
    val t = maxOf(now, marks.last().at)
    return buildAnnotatedString {
        append(text)
        for (m in marks) {
            val a = ((t - m.at).toFloat() / Motion.FADE_IN).coerceIn(0f, 1f)
            if (a < 1f && m.start < m.end && m.end <= text.length) addStyle(SpanStyle(color = color.copy(alpha = a)), m.start, m.end)
        }
    }
}

/** The agent is loading. The spinner turns and one line says what happens. */
@Composable
private fun StartingUp() {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Waking up the agent", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.title)
        Spacer(Modifier.height(Space.xs))
        Text("You can write as soon as it is ready.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
        Spacer(Modifier.height(Space.lg))
        WorkingSpinner(28)
    }
}

/** Scrolls the card into view once it has opened: its text must not run below the screen. A card taller than the screen shows its top. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.revealOnOpen(open: Boolean): Modifier {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(open) {
        if (open) {
            delay(Motion.SMALL + 40L) // the card has grown by then
            requester.bringIntoView()
        }
    }
    return bringIntoViewRequester(requester)
}

/** One muted line for a system event (a background task finished, a monitor event, a schedule): it explains the turn that follows. */
@Composable
private fun NoticeLine(text: String, ts: Long? = null) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Schedule, null, Modifier.size(14.dp), tint = muted)
        Spacer(Modifier.width(Space.sm))
        Text(text, Modifier.weight(1f), color = muted, fontSize = TextSize.caption, maxLines = 2, overflow = TextOverflow.Ellipsis)
        ts?.let { Spacer(Modifier.width(Space.sm)); Text(formatTime(it), color = muted, fontSize = TextSize.caption) }
    }
}

/** The agent answers "[react: 👍]" when a message needs no full answer (Settings, Appearance, Quick reactions). */
internal val REACTION = Regex("""\[react:([^\]]{1,16})]""")

/** The reaction sits under the user's bubble, on its side. */
@Composable
private fun ReactionMark(emoji: String) {
    Box(Modifier.fillMaxWidth().padding(end = Space.sm), contentAlignment = Alignment.CenterEnd) {
        Text(
            emoji, Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = Space.md, vertical = Space.xs),
            fontSize = TextSize.reading,
        )
    }
}

/** A failed turn. The text is the error of the provider. The red edge and the label say it is an error. */
@Composable
private fun FailureCard(text: String, ts: Long? = null) {
    val red = MaterialTheme.colorScheme.error
    SelectionContainer {
        Column(
            Modifier.fillMaxWidth().padding(vertical = Space.sm).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface)
                .border(1.dp, red.copy(alpha = 0.6f), RoundedCornerShape(14.dp)).padding(14.dp),
        ) {
            Text("The model returned an error", color = red, fontWeight = FontWeight.SemiBold, fontSize = TextSize.small)
            Spacer(Modifier.height(Space.xs))
            Text(text, color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.small)
            ts?.let { Spacer(Modifier.height(Space.xs)); Text(formatTime(it), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption) }
        }
    }
}

@Composable
private fun UserBubble(raw: String, ts: Long? = null, pending: Boolean = false) {
    CountRedraws("UserBubble")
    val text = remember(raw) { cleanPaste(raw) }
    if (AppTheme.chatStyle == ChatStyle.Terminal) { TerminalUserLine(text, ts, pending); return }
    Box(Modifier.fillMaxWidth().padding(top = Space.lg, bottom = Space.sm), contentAlignment = Alignment.CenterEnd) {
        Column(horizontalAlignment = Alignment.End) {
            // On the accent bubble a selection is the dark text colour: the accent wash would vanish.
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.foundation.text.selection.LocalTextSelectionColors provides androidx.compose.foundation.text.selection.TextSelectionColors(
                    MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.3f),
                ),
            ) {
                MessageActions(text, Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.primary)) {
                    Text(
                        text,
                        Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        fontSize = TextSize.reading,
                    )
                }
            }
            // A mark says whether the agent has the message yet: a clock while it is on its way, a check after that.
            Row(Modifier.padding(top = Space.xxs, end = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (pending) Icons.Rounded.Schedule else Icons.Rounded.Check, if (pending) "Sending" else "Sent",
                    Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(Space.xs))
                Text(if (pending) "Sending" else ts?.let { formatTime(it) } ?: "Sent", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
            }
        }
    }
}

@Composable
private fun Reply(text: String, ts: Long? = null, speed: Double? = null, live: Boolean = false) {
    val terminal = AppTheme.chatStyle == ChatStyle.Terminal
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        if (terminal) Row(Modifier.fillMaxWidth().padding(horizontal = Space.xs)) {
            // The mark of an agent line in the Claude Code TUI.
            Text("● ", color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.reading)
            MessageActions(text, Modifier.weight(1f)) { Markdown(text, live, selectable = false) }
        } else MessageActions(text, Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
            // The spinner of a working turn stays in the row below the chats, never inside a bubble.
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) { Markdown(text, live, selectable = false) }
        }
        if (!live) Row(verticalAlignment = Alignment.CenterVertically) {
            CopyButton(text, "Copy reply")
            ts?.let { Text(formatTime(it), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption, modifier = Modifier.padding(start = Space.xs)) }
            speed?.let { Text("${"%.1f".format(it)} tok/s", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption, modifier = Modifier.padding(start = Space.xs)) }
        }
    }
}

/** The command of a Bash tool in one line, for the chip and the sheet. */
private fun shellName(t: ChatItem.Tool) =
    (t.input["description"] ?: t.input["command"] ?: "").lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "Bash" }

/** One chip next to the model and the mode: the shells that Claude left in the background. A tap lists them. */
@Composable
internal fun ShellPill(shells: List<ChatItem.Tool>, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.padding(start = Space.xs).heightIn(min = 48.dp).clip(Corners.pill)
            .background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onClick).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Terminal, null, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(6.dp))
        Text(
            if (shells.size == 1) shellName(shells.first()) else "${shells.size} shells",
            color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The shells that Claude left in the background. A tap lists them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShellSheet(shells: List<ChatItem.Tool>, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = Space.lg).padding(bottom = Space.xl)) {
            Text("Shells in the background", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(Space.sm))
            if (shells.isEmpty()) Text("No shell runs in the background.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            shells.forEach { t ->
                val running = t.result == null
                Column(
                    Modifier.fillMaxWidth().padding(vertical = Space.xs).clip(Corners.medium)
                        .background(MaterialTheme.colorScheme.surfaceVariant).padding(Space.md),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Terminal, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(6.dp))
                        Text(shellName(t), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (running) listOfNotNull("Running", toolElapsed(t.ts)).joinToString(" · ") else "In the background",
                            color = if (running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption,
                        )
                    }
                    Text(
                        "$ ${t.input["command"] ?: ""}", Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurface,
                        fontFamily = FontFamily.Monospace, fontSize = TextSize.caption, maxLines = 4, overflow = TextOverflow.Ellipsis,
                    )
                    t.result?.let { r ->
                        Text(r, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption, maxLines = 6, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Claude Code wraps a long paste in `<pasted_content id=...>` tags. The chat shows the text only, with no blank edge lines. */
private val PASTE_TAG = Regex("</?pasted_content[^>]*>")

/** The marks that Claude Code puts in the text for each attached image. The images show below the bubble. */
private val IMAGE_TAG = Regex("""\[Image #\d+]""")

/** The text of a user message as the bubble shows it: no paste tags, no image marks, no empty lines at the ends. */
internal fun cleanPaste(text: String) = text.replace(PASTE_TAG, "").replace(IMAGE_TAG, "")
    .lines().joinToString("\n") { it.trimEnd() }.replace(Regex("\n{3,}"), "\n\n").trim()

/**
 * A message the user can select with the normal long press and drag of Android. The copy button below a reply copies the
 * whole message. [text] is kept so every caller passes the text it shows.
 */
@Composable
private fun MessageActions(@Suppress("UNUSED_PARAMETER") text: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier) { SelectionContainer { content() } }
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
/**
 * A run of tool steps as one card, as the agent TUI shows it. Folded, it shows the newest step and the count; the line
 * changes in place while the agent works. A tap unfolds every step as its own card.
 */
@Composable
private fun ToolGroup(run: List<ChatItem>, busy: Boolean, cwd: String?) {
    var open by rememberSaveable(run.first().key) { mutableStateOf(false) }
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(Motion.SMALL), label = "fold")
    val tools = run.filterIsInstance<ChatItem.Tool>()
    val last = tools.last()
    val failed = tools.count { it.error }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(if (AppTheme.chatStyle == ChatStyle.Terminal) 4.dp else 12.dp))
            .background(MaterialTheme.colorScheme.surface),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { open = !open }.padding(horizontal = Space.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("${tools.size} steps", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.small)
            Spacer(Modifier.width(Space.sm))
            // The newest step: it changes in place while the agent works.
            AnimatedContent(last.id, Modifier.weight(1f), transitionSpec = { fadeIn(tween(Motion.SMALL)) togetherWith fadeOut(tween(Motion.PRESS)) }, label = "step") { _ ->
                Text(
                    "${last.name} · ${summary(last, cwd)}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (failed > 0) Icon(Icons.Rounded.ErrorOutline, "$failed failed", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
            Icon(Icons.Rounded.ExpandMore, if (open) "Fold" else "Show all steps", Modifier.padding(start = Space.xs).size(20.dp).rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedVisibility(open, enter = expandVertically(tween(Motion.SMALL)) + fadeIn(tween(Motion.SMALL)),
            exit = shrinkVertically(tween(Motion.PRESS)) + fadeOut(tween(Motion.PRESS))) {
            Column(Modifier.padding(horizontal = Space.sm).padding(bottom = Space.sm)) {
                run.forEach { item ->
                    when (item) {
                        is ChatItem.Tool -> ToolCard(item, running = busy && item.result == null, cwd = cwd)
                        is ChatItem.Thinking -> Reply(item.text, item.ts, live = busy && item.id == "live-think")
                        else -> {}
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolCard(tool: ChatItem.Tool, running: Boolean, cwd: String?) {
    CountRedraws("ToolCard")
    var open by rememberSaveable(tool.id) { mutableStateOf(false) }
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(Motion.SMALL), label = "fold")
    Column(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).revealOnOpen(open).clip(RoundedCornerShape(if (AppTheme.chatStyle == ChatStyle.Terminal) 4.dp else 12.dp))
            .background(MaterialTheme.colorScheme.surface),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { open = !open }.padding(horizontal = Space.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // A running call shows a breathing dot. It fades and shrinks away when the call ends. Reduce Motion: a steady dot.
            androidx.compose.animation.AnimatedVisibility(
                running,
                enter = androidx.compose.animation.fadeIn(tween(Motion.SMALL)) + androidx.compose.animation.expandHorizontally(tween(Motion.SMALL)),
                exit = androidx.compose.animation.fadeOut(tween(Motion.PRESS)) + androidx.compose.animation.shrinkHorizontally(tween(Motion.PRESS)),
            ) {
                val breathe = if (!Motion.reduced()) androidx.compose.animation.core.rememberInfiniteTransition(label = "toolRun").animateFloat(
                    1f, 0.35f, androidx.compose.animation.core.infiniteRepeatable(tween(Motion.PULSE / 2), androidx.compose.animation.core.RepeatMode.Reverse), label = "toolRunAlpha",
                ).value else 1f
                Box(
                    Modifier.padding(end = Space.sm).size(6.dp).graphicsLayer { alpha = breathe }
                        .clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                )
            }
            Text(tool.name, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.small)
            Spacer(Modifier.width(Space.sm))
            Text(
                summary(tool, cwd),
                Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = TextSize.small,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // A Bash tool with run_in_background keeps its shell after the turn: the card says so.
            if (tool.input["run_in_background"] == "true") {
                Text("background", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption, modifier = Modifier.padding(end = Space.sm))
            }
            // An image that the tool returned shows in the folded row, so the user sees it without opening the card.
            if (tool.images.isNotEmpty()) Row(Modifier.padding(start = Space.sm), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Image, "Images", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                if (tool.images.size > 1) {
                    Text("${tool.images.size}", Modifier.padding(start = 3.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
                }
            }
            // The spinner and the time of a running turn stay in the row below the chats, never in a card.
            if (!running && tool.error) Icon(Icons.Rounded.ErrorOutline, "Failed", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
            Icon(
                Icons.Rounded.ExpandMore,
                if (open) "Fold" else "Open",
                Modifier.padding(start = Space.xs).size(20.dp).rotate(turn),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(open, enter = expandVertically(tween(Motion.SMALL)) + fadeIn(tween(Motion.SMALL)),
            exit = shrinkVertically(tween(Motion.PRESS)) + fadeOut(tween(Motion.PRESS))) {
            Column(Modifier.padding(start = Space.md, end = Space.md, bottom = Space.md)) {
                ToolInput(tool)
                tool.result?.takeIf { it.isNotBlank() }?.let { r ->
                    Spacer(Modifier.height(Space.sm))
                    Mono(r, if (tool.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                tool.images.forEach { src ->
                    Spacer(Modifier.height(Space.sm))
                    ChatImage(src, "Image from ${tool.name}")
                }
            }
        }
    }
}

/** The time a running tool has taken, counted from the moment its line reached the transcript. */
@Composable
private fun toolElapsed(since: Long?): String? {
    if (since == null) return null
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) {
        while (true) { now = System.currentTimeMillis(); delay(1000) }
    }
    val s = (now - since) / 1000
    return if (s >= 1) shortDuration(s * 1000) else null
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
private fun Diff(old: String, new: String) = NoStretch {
    Column(Modifier.fillMaxWidth().clip(Corners.small).heightIn(max = 360.dp).verticalScroll(rememberScrollState())
        .horizontalScroll(rememberScrollState())) {
        if (old.isNotEmpty()) old.lines().forEach { DiffLine("- $it", LocalAppColors.current.diffRemove) }
        new.lines().forEach { DiffLine("+ $it", LocalAppColors.current.diffAdd) }
    }
}

/**
 * A scroll box inside the chat: no stretch effect. The stretch eats the rest of a drag at the end of the box, so the chat
 * did not take it over and the finger seemed locked. Without it, the rest goes to the chat.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoStretch(content: @Composable () -> Unit) =
    CompositionLocalProvider(androidx.compose.foundation.LocalOverscrollFactory provides null, content = content)

@Composable
private fun DiffLine(text: String, bg: Color) {
    Text(
        text,
        Modifier.background(bg).padding(horizontal = Space.sm).widthIn(min = 600.dp),
        color = MaterialTheme.colorScheme.onSurface,
        fontFamily = FontFamily.Monospace,
        fontSize = TextSize.caption,
        softWrap = false,
    )
}

@Composable
private fun Mono(text: String, color: Color) = NoStretch {
    SelectionContainer {
        Text(
            text,
            Modifier.fillMaxWidth().heightIn(max = 300.dp).clip(Corners.small)
                .background(MaterialTheme.colorScheme.surfaceVariant).verticalScroll(rememberScrollState()).padding(Space.sm),
            color = color,
            fontFamily = FontFamily.Monospace,
            fontSize = TextSize.caption,
        )
    }
}

// Markdown: the subset Claude Code writes. Code fences, headings, lists, quotes, rules, tables, and inline code,
// bold, italic and links.

internal sealed interface Block {
    data class Code(val text: String, val lang: String) : Block
    data class Heading(val level: Int, val text: String) : Block
    data class Item(val marker: String, val indent: Int, val text: String) : Block
    data class Quote(val text: String) : Block
    /** [header] is null when the table has no separator row. [end] is true for a column that aligns to the end ("---:"). */
    data class Table(val header: List<String>?, val rows: List<List<String>>, val end: List<Boolean>) : Block
    data class Para(val text: String) : Block
    data class Picture(val alt: String, val src: String) : Block
    data object Rule : Block
}

private val HEADING = Regex("^(#{1,6})\\s+(.*)")
private val PICTURE = Regex("^!\\[([^\\]]*)]\\(([^)\\s]+)\\)$")
private val ITEM = Regex("^(\\s*)([-*+]|\\d+[.)])\\s+(.*)")

private val TABLE_SEPARATOR = Regex("^:?-+:?$")

/** The cells of one table row: the outer pipes go, and an escaped pipe ("\\|") stays in its cell. */
private fun cells(row: String): List<String> {
    val body = row.trim().removePrefix("|").let { if (it.endsWith("|") && !it.endsWith("\\|")) it.dropLast(1) else it }
    return body.split(Regex("(?<!\\\\)\\|")).map { it.trim().replace("\\|", "|") }
}

internal fun table(lines: List<String>): Block {
    val rows = lines.map(::cells)
    val separator = rows.getOrNull(1)?.takeIf { r -> r.isNotEmpty() && r.all { TABLE_SEPARATOR.matches(it) } }
    val header = if (separator != null) rows[0] else null
    val body = if (separator != null) rows.drop(2) else rows
    return Block.Table(header, body, separator?.map { it.endsWith(":") && !it.startsWith(":") } ?: emptyList())
}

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
                val rows = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith("|")) rows += lines[i++]
                out += table(rows)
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
internal fun Markdown(md: String, live: Boolean = false, selectable: Boolean = true) {
    CountRedraws("Markdown")
    val color = MaterialTheme.colorScheme.onSurface
    val parts = remember(md) { blocks(md) }
    val wrap: @Composable (@Composable () -> Unit) -> Unit = { if (selectable) SelectionContainer { it() } else it() }
    wrap {
        Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            for (b in parts) when (b) {
                is Block.Code -> CodeBlock(b.text, b.lang)
                is Block.Heading -> LinkText(
                    inline(b.text), color = color, fontWeight = FontWeight.SemiBold,
                    fontSize = if (b.level <= 2) TextSize.heading else TextSize.reading,
                )
                is Block.Item -> Row(Modifier.padding(start = (b.indent * 16).dp)) {
                    Text(if (b.marker[0].isDigit()) b.marker else "•", Modifier.width(22.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.reading)
                    LinkText(if (live && b === parts.last()) fadeIn(inline(b.text), color) else inline(b.text), color = color, fontSize = TextSize.reading)
                }
                is Block.Quote -> LinkText(
                    inline(b.text),
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(start = Space.md, top = Space.xs, bottom = Space.xs),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.reading,
                )
                is Block.Table -> TableBlock(b, color)
                is Block.Para -> LinkText(if (live && b === parts.last()) fadeIn(inline(b.text), color) else inline(b.text), color = color, fontSize = TextSize.reading, lineHeight = 22.sp)
                Block.Rule -> HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                is Block.Picture -> ChatImage(b.src, b.alt.ifBlank { b.src })
            }
        }
    }
}

/**
 * A table as a grid. Each column takes the width of its widest cell, at most [Sizes.tableColumn]; a longer cell wraps.
 * When the columns do not fit the bubble, the widest ones get narrower, down to [Sizes.tableColumnMin]. A table that
 * still does not fit scrolls sideways. The header row is bold, and a hairline separates the rows.
 */
@Composable
private fun TableBlock(t: Block.Table, color: Color) {
    val rows = listOfNotNull(t.header) + t.rows
    val cols = rows.maxOf { it.size }.coerceAtLeast(1)
    val line = MaterialTheme.colorScheme.outlineVariant
    // The row bottoms of the last layout, for the hairlines.
    val bottoms = remember { mutableListOf<Int>() }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
    val room = constraints.maxWidth
    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Layout(
            content = {
                rows.forEachIndexed { r, row ->
                    for (c in 0 until cols) LinkText(
                        inline(row.getOrElse(c) { "" }),
                        Modifier.padding(horizontal = Space.sm, vertical = Space.xs),
                        color = color, fontSize = TextSize.small,
                        fontWeight = if (r == 0 && t.header != null) FontWeight.SemiBold else null,
                        textAlign = if (t.end.getOrElse(c) { false }) TextAlign.End else TextAlign.Start,
                    )
                }
            },
            modifier = Modifier.clip(Corners.medium).background(MaterialTheme.colorScheme.surface).drawBehind {
                val w = 1.dp.toPx()
                for (y in bottoms.dropLast(1)) drawRect(line, Offset(0f, y - w / 2), Size(size.width, w))
            },
        ) { measurables, _ ->
            val cap = Sizes.tableColumn.roundToPx()
            val widths = IntArray(cols) { c -> rows.indices.maxOf { r -> measurables[r * cols + c].maxIntrinsicWidth(Constraints.Infinity) }.coerceAtMost(cap) }
            fitColumns(widths, room, Sizes.tableColumnMin.roundToPx())
            val placeables = measurables.mapIndexed { i, m -> m.measure(Constraints.fixedWidth(widths[i % cols])) }
            val heights = IntArray(rows.size) { r -> (0 until cols).maxOf { placeables[r * cols + it].height } }
            bottoms.clear()
            heights.fold(0) { y, h -> (y + h).also { bottoms += it } }
            layout(widths.sum(), heights.sum()) {
                var y = 0
                for (r in rows.indices) {
                    var x = 0
                    for (c in 0 until cols) { placeables[r * cols + c].placeRelative(x, y); x += widths[c] }
                    y += heights[r]
                }
            }
        }
    }
    }
}

/**
 * Makes the widest columns narrower, one pixel step at a time from the top, until the sum fits [room]. No column goes
 * under [min] or under its own width. The sum can stay over [room]: then the table scrolls.
 */
internal fun fitColumns(widths: IntArray, room: Int, min: Int) {
    var over = widths.sum() - room
    while (over > 0) {
        val top = widths.max()
        if (top <= min) return
        // The columns at the top width shrink together, down to the next width (or the floor).
        val next = maxOf(widths.filter { it < top }.maxOrNull() ?: 0, min)
        val n = widths.count { it == top }
        val cut = minOf(top - next, (over + n - 1) / n)
        for (i in widths.indices) if (widths[i] == top) widths[i] -= cut
        over -= cut * n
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
    textAlign: TextAlign? = null,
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
                view.context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Link", url.removePrefix(FILE_SCHEME)))
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                Toast.makeText(view.context, if (url.startsWith(FILE_SCHEME)) "Path copied" else "Link copied", Toast.LENGTH_SHORT).show()
            }
        },
        color = color, fontSize = fontSize, fontWeight = fontWeight, lineHeight = lineHeight, textAlign = textAlign,
        onTextLayout = { layout = it },
    )
}

private val INLINE = Regex("`([^`]+)`|\\*\\*(.+?)\\*\\*|\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)|(?<![\\w*])\\*([^*\\s][^*]*?)\\*(?!\\w)|(?<!\\w)_([^_\\s][^_]*?)_(?!\\w)|(https?://[^\\s<>]*[^\\s<>.,;:!?)\\]'\"*_])")

/** A path that an agent names: absolute, with ~ or ./, with a file extension, or with two folders. Dates and "and/or" do not match. */
private val PATH = Regex("""(?<![\w/.~:@-])(?:~/|\.{1,2}/|/)?[\w@.-]+(?:/[\w@.-]+)+/?(?::\d+(?::\d+)?)?""")

private fun looksLikePath(t: String): Boolean {
    if ("://" in t || t.length < 2 || t.any { it.isWhitespace() }) return false
    val body = t.replace(Regex(":\\d+(:\\d+)?$"), "")
    if (!body.any { it.isLetter() }) return false
    val rooted = body.startsWith("/") || body.startsWith("~/") || body.startsWith("./") || body.startsWith("../")
    val ext = Regex("""\.[A-Za-z0-9]{1,8}$""").containsMatchIn(body.trimEnd('/'))
    return rooted || ext || body.count { it == '/' } >= 2
}

private const val FILE_SCHEME = "meowtty-file:"

@Composable
private fun inline(text: String): AnnotatedString {
    val code = MaterialTheme.colorScheme.primary
    return remember(text, code) {
        val link = TextLinkStyles(SpanStyle(color = code))
        buildAnnotatedString {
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
                    g[2].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(g[2]) }
                    g[3].isNotEmpty() -> withLink(LinkAnnotation.Url(g[4], link)) { append(g[3]) }
                    g[7].isNotEmpty() -> withLink(LinkAnnotation.Url(g[7], link)) { append(g[7]) }
                    else -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(g[5].ifEmpty { g[6] }) }
                }
                at = m.range.last + 1
            }
            plain(at, text.length)
        }
    }
}

/** The images of one user message: one image at [Sizes.image], two or more as square thumbnails in a row at the right. */
@Composable
private fun ImageRow(srcs: List<String>) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = Space.xs).horizontalScroll(rememberScrollState(), reverseScrolling = true),
        horizontalArrangement = Arrangement.spacedBy(Space.xs, Alignment.End),
    ) {
        srcs.forEach { ChatImage(it, "Image you sent", thumb = srcs.size > 1, max = Sizes.image) }
    }
}

/**
 * An image in the chat, at most [max] high and wide (320 dp by default), or a square thumbnail. A tap opens the viewer on it.
 * While it loads, a box of the final height holds its place.
 */
@Composable
private fun ChatImage(src: String, label: String, thumb: Boolean = false, max: Dp = 320.dp) {
    val agentd = LocalAgentd.current ?: return
    val open = LocalOpenImage.current
    LaunchedEffect(src) { agentd.image(src) }
    when (val pic = agentd.images[src] ?: Pic.Loading) {
        Pic.Loading -> Box(
            (if (thumb) Modifier.size(Sizes.thumbnail) else Modifier.size(200.dp, 160.dp)).clip(Corners.medium).background(MaterialTheme.colorScheme.surface),
            contentAlignment = Alignment.Center,
        ) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
        is Pic.Failed -> Text(
            "Cannot show $src: ${pic.error}",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = TextSize.small,
        )
        is Pic.Ready -> {
            if (thumb) Image(
                pic.bitmap,
                label,
                Modifier.size(Sizes.thumbnail).clip(Corners.medium).clickable { open(src) },
                contentScale = ContentScale.Crop,
            ) else Image(
                pic.bitmap,
                label,
                Modifier.heightIn(max = max).widthIn(max = max).clip(Corners.medium).clickable { open(src) },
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
internal fun ImageViewer(sources: List<String>, start: Int, onClose: () -> Unit) {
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
                Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(Space.sm),
                horizontalArrangement = Arrangement.spacedBy(Space.sm),
            ) {
                val pic = agentd.images[sources[pager.currentPage]] as? Pic.Ready
                ViewerButton(Icons.Rounded.Download, "Save image", enabled = pic != null) {
                    pic?.let { saveImage(context, it.bitmap, sources[pager.currentPage]) }
                }
                ViewerButton(Icons.Rounded.Close, "Close", onClick = onClose)
            }
            if (sources.size > 1) {
                Row(
                    Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(Space.lg),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.lg),
                ) {
                    ViewerButton(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous image", enabled = pager.currentPage > 0) {
                        scope.launch { pager.animateScrollToPage(pager.currentPage - 1) }
                    }
                    Text("${pager.currentPage + 1} / ${sources.size}", color = Color.White, fontSize = TextSize.body)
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
    Column(Modifier.fillMaxWidth().clip(Corners.medium).background(MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(start = Space.md), verticalAlignment = Alignment.CenterVertically) {
            Text(lang.ifEmpty { "code" }, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
            CopyButton(code, "Copy code")
        }
        Text(
            code,
            Modifier.horizontalScroll(rememberScrollState()).padding(start = Space.md, end = Space.md, bottom = Space.md),
            color = MaterialTheme.colorScheme.onSurface,
            fontFamily = FontFamily.Monospace,
            fontSize = TextSize.small,
            softWrap = false,
        )
    }
}

/** One bar of the usage sheet. [warm] is set for the prompt cache only. */
internal data class UsageBar(val key: String, val label: String, val percent: Float, val detail: String, val value: String? = null, val warm: Boolean? = null)

internal fun usageBars(u: Usage, now: Long, memory: Pair<Long, Long>? = null): List<UsageBar> = buildList {
    u.fiveHour?.let { add(UsageBar("5h", "5 hours", it.percent, "resets in ${left(it.resetsAt)}")) }
    u.sevenDay?.let { add(UsageBar("7d", "7 days", it.percent, "resets in ${left(it.resetsAt)}")) }
    u.windows.forEach { add(UsageBar("w:${it.label}", it.label, it.limit.percent, "resets in ${left(it.limit.resetsAt)}")) }
    // No usage yet: the ring shows 0 of 0. A usage with no context (OpenCode) has no context bar.
    if (u.context != null || u.model == null) add(UsageBar("context", "Context", u.context?.percent ?: 0f, "${tokens(u.context?.used ?: 0)} of ${tokens(u.context?.size ?: 0)}"))
    u.cache?.let { c ->
        val remaining = (c.expiresAt - now).coerceAtLeast(0)
        val warm = remaining > 0
        val detail = when {
            warm -> "cheap rate until it ends"
            else -> c.coldTokens?.let { "next message caches ${tokens(it)} again" } ?: "next message caches again"
        }
        add(UsageBar("cache", if (warm) "Cache warm" else "Cache cold", 100f * remaining / (if (c.ttl == "1h") 3600f else 300f), detail, "%d:%02d".format(remaining / 60, remaining % 60), warm))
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

    fun load(context: Context): List<String> = keys.value ?: (context.getSharedPreferences("meowtty", Context.MODE_PRIVATE)
        .getString(PREF, "").orEmpty().split(',').filter { it.isNotEmpty() }).also { keys.value = it }

    fun save(context: Context, order: List<String>) {
        keys.value = order
        context.getSharedPreferences("meowtty", Context.MODE_PRIVATE).edit().putString(PREF, order.joinToString(",")).apply()
    }

    /** A bar that has no place yet keeps its usual place after the ones that have one. */
    fun sort(bars: List<UsageBar>, order: List<String>) = bars.sortedBy { b -> order.indexOf(b.key).let { if (it < 0) Int.MAX_VALUE else it } }
}

@Composable
internal fun rememberNow(active: Boolean): State<Long> {
    val now = remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(active) { while (active) { now.longValue = System.currentTimeMillis() / 1000; delay(1000) } }
    return now
}

@Composable
internal fun rememberUsageOrder(): List<String> {
    val context = LocalContext.current
    remember { UsageOrder.load(context) }
    return UsageOrder.keys.collectAsState().value.orEmpty()
}

/** The top bar of the usage sheet as a ring. A tap opens the usage sheet. */
@Composable
fun UsageRing(usage: Usage, onClick: () -> Unit) {
    val now by rememberNow(usage.cache != null)
    val order = rememberUsageOrder()
    val memory by rememberMemory(order.firstOrNull() == "memory")
    val top = UsageOrder.sort(usageBars(usage, now, memory), order).firstOrNull()
    val percent = top?.percent ?: 0f
    val sweep by animateFloatAsState(percent / 100f, Motion.settle(), label = "ring")
    // The fill shows the level: the arc keeps the accent at every level.
    val color by animateColorAsState(MaterialTheme.colorScheme.primary, tween(Motion.SMALL), label = "ring-color")
    val track = MaterialTheme.colorScheme.outlineVariant
    val label = top?.let { "Usage: ${it.label} ${it.value ?: "${percent.toInt()} percent"}" } ?: "Usage"
    IconButton(onClick, Modifier.semantics { contentDescription = label }) {
        Canvas(Modifier.size(24.dp)) {
            val stroke = Stroke(3.dp.toPx(), cap = StrokeCap.Round)
            drawArc(track, 0f, 360f, false, style = stroke)
            drawArc(color, -90f, 360f * sweep.coerceIn(0f, 1f), false, style = stroke)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageSheet(usage: Usage, localStats: Map<String, LocalStats> = emptyMap(), onDismiss: () -> Unit) {
    // Open all the way at once: the half-open sheet hid the cache bar. BubbleActivity uses this sheet too.
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Space.lg).padding(bottom = Space.xxl), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text(usage.model ?: "Usage", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            UsageBars(usage)
            // What the chat cost so far: OpenCode and pi report it. A plan or a free model shows $0.
            usage.cost?.let { cost ->
                Column {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("Cost of this chat", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                        Text(if (cost >= 0.01 || cost == 0.0) "$${"%.2f".format(cost)}" else "$${"%.4f".format(cost)}", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    }
                    usage.tokens?.let { Text("${tokens(it)} tokens", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small) }
                }
            }
            val stats = usage.modelId?.let { localStats[it] } ?: localStats.values.firstOrNull()
            stats?.let { s ->
                if (s.running) {
                    Spacer(Modifier.height(Space.sm))
                    Text("Speed: read ${"%.0f".format(s.promptTps)} · write ${"%.1f".format(s.genTps)} tokens/s", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
                    Text("RAM: ${s.rssMb} MB", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
                }
            }
            if (usage.fiveHour == null && usage.sevenDay == null && usage.windows.isEmpty() && usage.cost == null) {
                if (usage.context != null) Text("This harness reports the context window only.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                else Text("No usage limits reported for this harness.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** The usage sheet as rings, three in a row. A hold and a drag moves a ring: the first ring shows on the chat bar. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UsageBars(usage: Usage) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val now by rememberNow(true)
    val memory by rememberMemory(true)
    val bars = UsageOrder.sort(usageBars(usage, now, memory), rememberUsageOrder())
    val bounds = remember { mutableStateMapOf<String, androidx.compose.ui.geometry.Rect>() }
    var dragKey by remember { mutableStateOf<String?>(null) }
    var drag by remember { mutableStateOf(Offset.Zero) }
    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
        FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = 3, horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalArrangement = Arrangement.spacedBy(Space.md)) {
            for (b in bars) key(b.key) {
                val color = when (b.warm) {
                    true -> MaterialTheme.colorScheme.primary
                    false -> MaterialTheme.colorScheme.outline
                    null -> if (b.key == "memory") MaterialTheme.colorScheme.primary else levelColor(b.percent)
                }
                val lifted = dragKey == b.key
                UsageTile(
                    b, color,
                    Modifier.weight(1f)
                        .onGloballyPositioned { bounds[b.key] = it.boundsInRoot() }
                        .zIndex(if (lifted) 1f else 0f)
                        .graphicsLayer { if (lifted) { translationX = drag.x; translationY = drag.y; scaleX = 1.08f; scaleY = 1.08f } }
                        .pointerInput(b.key) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); dragKey = b.key; drag = Offset.Zero },
                                onDrag = { change, amount -> change.consume(); drag += amount },
                                onDragEnd = {
                                    val from = bounds[b.key]
                                    val target = from?.let { f -> bounds.entries.firstOrNull { it.key != b.key && it.value.contains(f.center + drag) }?.key }
                                    if (target != null) {
                                        val keys = bars.map { it.key }.toMutableList()
                                        keys.remove(b.key)
                                        keys.add(keys.indexOf(target).let { if (bars.indexOfFirst { x -> x.key == target } > bars.indexOfFirst { x -> x.key == b.key }) it + 1 else it }, b.key)
                                        UsageOrder.save(context, keys)
                                    }
                                    dragKey = null; drag = Offset.Zero
                                },
                                onDragCancel = { dragKey = null; drag = Offset.Zero },
                            )
                        },
                )
            }
            // Fill the last row so the rings keep one width.
            repeat((3 - bars.size % 3) % 3) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/** The memory of the phone in use (used, total in bytes), read every 2 s while [active]. */
@Composable
internal fun rememberMemory(active: Boolean): State<Pair<Long, Long>?> {
    val context = LocalContext.current
    val am = remember { context.getSystemService(ActivityManager::class.java) }
    val memory = remember { mutableStateOf<Pair<Long, Long>?>(null) }
    LaunchedEffect(active) {
        while (active) {
            val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            memory.value = (mem.totalMem - mem.availMem) to mem.totalMem
            delay(2000)
        }
    }
    return memory
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UsageTile(bar: UsageBar, color: Color, modifier: Modifier) {
    val track = MaterialTheme.colorScheme.outline
    val value = bar.value ?: "${bar.percent.toInt()} %"
    Column(
        modifier.heightIn(min = 48.dp).clip(Corners.medium)
            .semantics(mergeDescendants = true) { contentDescription = "${bar.label} $value. ${bar.detail}" },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = Stroke(5.dp.toPx(), cap = StrokeCap.Round)
                val inset = stroke.width / 2
                val box = androidx.compose.ui.geometry.Size(size.width - stroke.width, size.height - stroke.width)
                drawArc(track, 0f, 360f, false, topLeft = Offset(inset, inset), size = box, style = stroke)
                drawArc(color, -90f, 360f * (bar.percent / 100f).coerceIn(0f, 1f), false, topLeft = Offset(inset, inset), size = box, style = stroke)
            }
            Text(value, color = color, fontSize = TextSize.small, fontWeight = FontWeight.SemiBold)
        }
        Text(bar.label, color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.caption, maxLines = 1)
        Text(bar.detail, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption, textAlign = TextAlign.Center, minLines = 2, maxLines = 2)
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

internal fun formatTime(ts: Long): String {
    val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    return fmt.format(Date(ts))
}

internal fun tokens(n: Long) = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1_000_000f)
    n >= 1000 -> "${n / 1000}k"
    else -> "$n"
}

/** Scales the text of the chat rows by the Chat text setting (Appearance). Sizes in dp stay: touch targets keep 48 dp. */
@Composable
internal fun ChatTextScale(content: @Composable () -> Unit) {
    val d = androidx.compose.ui.platform.LocalDensity.current
    val scale = AppTheme.chatText.scale
    // The terminal style sets every chat text in monospace.
    val styled: @Composable () -> Unit = if (AppTheme.chatStyle == ChatStyle.Terminal) {
        { androidx.compose.material3.ProvideTextStyle(androidx.compose.material3.LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace), content) }
    } else content
    if (scale == 1f) styled()
    else CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, d.fontScale * scale), content = styled)
}

/** A message of the user in the terminal style: an accent bar and "›", full width, as in the agent's own prompt. */
@Composable
private fun TerminalUserLine(text: String, ts: Long?, pending: Boolean) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = Space.lg, bottom = Space.sm)) {
        Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min).clip(RoundedCornerShape(4.dp)).background(cs.surface)) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(cs.primary))
            Text("› ", Modifier.padding(start = Space.sm, top = Space.sm), color = cs.primary, fontSize = TextSize.reading, fontWeight = FontWeight.Bold)
            MessageActions(text, Modifier.weight(1f).padding(top = Space.sm, bottom = Space.sm, end = 10.dp)) {
                Text(text, color = cs.onSurface, fontSize = TextSize.reading)
            }
        }
        Text(
            if (pending) "Sending" else ts?.let { formatTime(it) } ?: "Sent",
            Modifier.padding(top = Space.xxs, start = Space.xs), color = cs.onSurfaceVariant, fontSize = TextSize.caption,
        )
    }
}
