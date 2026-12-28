package com.spizganed.mtty.ui.kit
import androidx.compose.runtime.rememberUpdatedState
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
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
import androidx.compose.runtime.Composable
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
import kotlin.math.roundToInt

/** The thumb eases to a new place in this time while the finger is away from it. */
private const val THUMB_MS = 60

/**
 * A position indicator at the right edge of the terminal: where the view is in its history ([Term.localScroll]). A drag of the
 * thumb scrolls the view. Touches on the rest of the track go to the terminal.
 */
@Composable
fun TermSlider(term: Term, modifier: Modifier = Modifier) {
    val local by term.localScroll.collectAsState() // rows scrolled back to rows of history
    val (rows, history) = local
    // While the finger is on the thumb, the thumb follows the finger, not the replies.
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    AnimatedVisibility(
        rows > 0 || dragFraction != null, modifier.fillMaxHeight(),
        enter = fadeIn(UiMotion.fade()), exit = fadeOut(UiMotion.collapse()),
    ) {
        var trackPx by remember { mutableStateOf(0) }
        val thumbHeight = 96.dp // tall and wide: a finger must catch it
        val touchWidth = 72.dp
        val thumbPx = with(androidx.compose.ui.platform.LocalDensity.current) { thumbHeight.toPx() }
        val room = (trackPx - thumbPx).coerceAtLeast(1f)
        // The top is the oldest line. The bottom is the live screen.
        val read = (1f - rows.toFloat() / history.coerceAtLeast(1)).coerceIn(0f, 1f)
        val fraction by animateFloatAsState(dragFraction ?: read, if (dragFraction != null) snap() else UiMotion.fade(THUMB_MS), label = "thumb")
        // The drag lives on through new output and a new height of the track: it reads the values of now.
        val fractionNow by rememberUpdatedState(fraction)
        val roomNow by rememberUpdatedState(room)
        val historyNow by rememberUpdatedState(history)
        Box(Modifier.fillMaxHeight().width(touchWidth).onSizeChanged { trackPx = it.height }) {
            // The touch area is 72 x 96 dp; the drawn thumb is a slim bar at its right edge that grows under the finger.
            val held = dragFraction != null
            val width by androidx.compose.animation.core.animateDpAsState(if (held) 10.dp else 5.dp, UiMotion.settle(), label = "thumbWidth")
            val ink by androidx.compose.animation.animateColorAsState(uiPaletteOf().let { if (held) it.accent else it.label.copy(alpha = 0.4f) }, UiMotion.fade(), label = "thumbInk")
            Box(
                Modifier
                    .offset { IntOffset(0, (fraction * room).roundToInt()) }
                    .width(touchWidth).height(thumbHeight)
                    .semantics { contentDescription = "Scroll position" }
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragStart = { dragFraction = fractionNow },
                            onDragEnd = { dragFraction = null },
                            onDragCancel = { dragFraction = null },
                        ) { change, dy ->
                            change.consume()
                            val f = ((dragFraction ?: fractionNow) + dy / roomNow).coerceIn(0f, 1f)
                            dragFraction = f
                            term.scrollTo(((1f - f) * historyNow).roundToInt())
                        }
                    },
            ) {
                Box(
                    Modifier.align(Alignment.CenterEnd).padding(vertical = Space.lg).padding(end = Space.xs).width(width).fillMaxHeight()
                        .background(ink, Corners.pill),
                )
            }
        }
    }
}
