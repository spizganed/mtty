package com.spizganed.meowtty

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt

/**
 * A position indicator at the right edge of the terminal: where the view is in the scrollback of the pane.
 * It is only a picture: touches pass through. tmux keeps the history, so the indicator reads the position from
 * agentd (`scrollbar`) after each wheel event, and keeps reading while the pane is scrolled back.
 */
@Composable
fun TermSlider(agentd: Agentd, term: Term, modifier: Modifier = Modifier) {
    val bar by agentd.scrollbar.collectAsState()
    LaunchedEffect(Unit) {
        term.wheel.collectLatest {
            do {
                delay(120)
                agentd.send("scrollbar")
                delay(150)
            } while (agentd.scrollbar.value.mode)
        }
    }
    AnimatedVisibility(bar.mode && bar.hist > 0, modifier.fillMaxHeight(), enter = fadeIn(tween(Motion.SMALL)), exit = fadeOut(tween(Motion.SCREEN))) {
        var trackPx by remember { mutableStateOf(0) }
        val thumbPx = with(LocalDensity.current) { 48.dp.toPx() }
        // The top is the oldest line (pos = hist). The bottom is the live screen (pos = 0).
        val fraction = (1f - bar.pos.toFloat() / bar.hist.coerceAtLeast(1)).coerceIn(0f, 1f)
        Box(Modifier.fillMaxHeight().width(Space.sm + Space.xs).onSizeChanged { trackPx = it.height }) {
            Box(
                Modifier
                    .offset { IntOffset(0, (fraction * (trackPx - thumbPx).coerceAtLeast(0f)).roundToInt()) }
                    .padding(end = Space.xs).width(Space.sm).height(48.dp)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f), RoundedCornerShape(Space.xs)),
            )
        }
    }
}
