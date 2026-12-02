package com.spizganed.mtty.ui.glass
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlin.math.roundToInt

/** The shortest time between two reads of the scroll position during a drag: about 16 reads each second. */
private const val READ_GAP_MS = 60L
/** While the pane is scrolled back, the position is read this often: new output moves it. */
private const val POLL_MS = 250L
/** The shortest time between two jumps that a thumb drag sends to tmux. */
private const val JUMP_GAP_MS = 33L

/**
 * A position indicator at the right edge of the terminal: where the view is in the scrollback.
 * A tmux session keeps the history in tmux, so the indicator reads the position from mttyd (`scrollbar`) during a scroll,
 * at most every [READ_GAP_MS], and keeps reading while the pane is scrolled back; a thumb drag jumps there (`scroll-to`).
 * A PTY host session scrolls the history of the view itself: the indicator follows [Term.localScroll] and a drag scrolls the view.
 * Touches on the rest of the track go to the terminal.
 */
@Composable
fun TermSlider(mttyd: Mttyd, term: Term, modifier: Modifier = Modifier) {
    val tmuxBar by mttyd.scrollbar.collectAsState()
    val local by term.localScroll.collectAsState()
    // The view's own history wins while it is scrolled back: a tmux session never scrolls it (tmux has the mouse).
    val bar = if (local.first > 0) Scrollbar(true, local.first, local.second, 0) else tmuxBar
    val isLocal = local.first > 0
    LaunchedEffect(Unit) {
        var last = 0L
        term.wheel.collectLatest {
            // A throttle, not a debounce: the thumb moves during the drag, not only after it.
            val wait = READ_GAP_MS - (System.currentTimeMillis() - last)
            if (wait > 0) delay(wait)
            last = System.currentTimeMillis()
            mttyd.send("scrollbar")
            do { delay(POLL_MS); mttyd.send("scrollbar") } while (mttyd.scrollbar.value.mode)
        }
    }
    // The line that a thumb drag asks for. A state flow keeps only the newest one.
    val jump = remember { MutableStateFlow<Int?>(null) }
    LaunchedEffect(Unit) { jump.filterNotNull().collect { mttyd.send("scroll-to", "pos" to it); delay(JUMP_GAP_MS) } }
    // While the finger is on the thumb, the thumb follows the finger, not the replies.
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    var dragLocal by remember { mutableStateOf(false) }
    AnimatedVisibility(
        (bar.mode && bar.hist > 0) || dragFraction != null, modifier.fillMaxHeight(),
        enter = fadeIn(GlassMotion.fade()), exit = fadeOut(GlassMotion.collapse()),
    ) {
        var trackPx by remember { mutableStateOf(0) }
        val thumbHeight = 96.dp // tall and wide: a finger must catch it
        val touchWidth = 72.dp
        val thumbPx = with(androidx.compose.ui.platform.LocalDensity.current) { thumbHeight.toPx() }
        val room = (trackPx - thumbPx).coerceAtLeast(1f)
        // The top is the oldest line (pos = hist). The bottom is the live screen (pos = 0).
        val read = (1f - bar.pos.toFloat() / bar.hist.coerceAtLeast(1)).coerceIn(0f, 1f)
        val fraction by animateFloatAsState(dragFraction ?: read, if (dragFraction != null) snap() else tween(READ_GAP_MS.toInt()), label = "thumb")
        Box(Modifier.fillMaxHeight().width(touchWidth).onSizeChanged { trackPx = it.height }) {
            // The touch area is 72 x 96 dp; the drawn thumb is a bar in the accent colour at its right edge.
            Box(
                Modifier
                    .offset { IntOffset(0, (fraction * room).roundToInt()) }
                    .width(touchWidth).height(thumbHeight)
                    .semantics { contentDescription = "Scroll position" }
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragStart = { dragFraction = fraction; dragLocal = isLocal },
                            onDragEnd = {
                                // At the bottom the pane leaves the scrollback, so the keys go to the program again.
                                if (dragFraction == 1f) { if (dragLocal) term.scrollTo(0) else mttyd.send("scroll-end") }
                                dragFraction = null
                            },
                            onDragCancel = { dragFraction = null },
                        ) { change, dy ->
                            change.consume()
                            val f = ((dragFraction ?: fraction) + dy / room).coerceIn(0f, 1f)
                            dragFraction = f
                            // At the bottom the view is live again (rows 0), so a local drag keeps the size of the view's history.
                            val rows = ((1f - f) * (if (dragLocal) local.second else bar.hist)).roundToInt()
                            if (dragLocal) term.scrollTo(rows) else jump.value = rows
                        }
                    },
            ) {
                Box(
                    Modifier.align(Alignment.CenterEnd).padding(end = Space.xs).width(10.dp).fillMaxHeight()
                        .background(
                            MaterialTheme.colorScheme.primary.copy(alpha = if (dragFraction != null) 1f else 0.75f),
                            Corners.small,
                        ),
                )
            }
        }
    }
}
