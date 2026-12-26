package com.spizganed.mtty.daemon
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.util.Base64
import android.view.View
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * The body of one session: the terminal with its slider, zoom lock, search and keys row. The main screen and the bubble show it
 * for the terminal of a chat or a shell; the chat is [UiChat].
 */
@Composable
internal fun ColumnScope.SessionPane(mttyd: Mttyd, term: Term, launch: LaunchPrefs, wanted: String?, terminal: Boolean, snackbar: SnackbarHostState, covered: Boolean = false) {
    // The height of the shown terminal with the keyboard down. Under the chat the terminal keeps it: one size in both
    // views, so a switch does not resize tmux, and the input bar of Claude Code stays where it is.
    var termHeight by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val imeShown = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    Box(
        Modifier.weight(1f).fillMaxWidth().clipToBounds()
            .onSizeChanged { if (terminal && !imeShown && it.height > 0) termHeight = it.height },
    ) {
        if (wanted != null) {
            // The terminal stays laid out under the chat, so the session stays attached. Under the chat it has a
            // fixed height: the keyboard or the prompt card must not shrink tmux, or Claude Code cuts its dialogs.
            val screenHeight = windowHeightDp()
            val underHeight = with(androidx.compose.ui.platform.LocalDensity.current) { if (termHeight > 0) termHeight.toDp() else screenHeight * 0.7f }
            // INVISIBLE keeps the size for tmux but stops the drawing on each byte while the chat or a screen covers it.
            val shown = terminal && !covered
            // A hardware keyboard types into the terminal at once, with no tap first. The focus alone opens no screen keyboard.
            LaunchedEffect(shown, wanted) { if (shown) term.view.post { if (!term.finding.value) term.view.requestFocus() } }
            AndroidView(
                { term.hostView() },
                update = { it.visibility = if (shown) View.VISIBLE else View.INVISIBLE },
                // The terminal keeps a dark ground in every theme: its default text is white.
                modifier = if (terminal) Modifier.fillMaxSize().background(LocalAppColors.current.terminal).padding(horizontal = UiTokens.termPad, vertical = Space.xs)
                else Modifier.align(Alignment.TopStart).fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
                    .requiredHeight(underHeight).padding(horizontal = UiTokens.termPad, vertical = Space.xs),
            )
            // A tab switch in Glass: the picture of the old terminal slides out, the live terminal slides in (SwitchMemory.shot).
            TermSwitchSlide(term, Modifier.fillMaxSize().padding(horizontal = UiTokens.termPad, vertical = Space.xs))
            if (terminal) TermSlider(term, Modifier.align(Alignment.CenterEnd))
            if (terminal) ToEnd(term, Modifier.align(Alignment.BottomCenter))
            if (terminal) ZoomLock(term, Modifier.align(Alignment.TopEnd))
            if (terminal) TermFindBar(term, Modifier.align(Alignment.TopCenter))
            // The search belongs to the terminal on screen: a switch to the chat or another session ends it.
            LaunchedEffect(terminal, wanted) { if (term.finding.value) { term.finding.value = false; term.view.findClear() } }
            // The switch to the terminal: the chat sinks back while the terminal rolls down from the top, as an old
            // screen that warms up, with a glowing line at its lower edge. The switch back: the chat comes forward.
            val roll = remember { androidx.compose.animation.core.Animatable(if (terminal) 1f else 0f) }
            val reduced = Motion.reduced()
            LaunchedEffect(terminal) {
                if (!terminal) roll.snapTo(0f)
                else if (reduced) roll.snapTo(1f)
                else { roll.snapTo(0f); roll.animateTo(1f, tween(Motion.VIEW, easing = androidx.compose.animation.core.CubicBezierEasing(0.3f, 0.8f, 0.2f, 1f))) }
            }
            if (terminal && roll.value < 1f) {
                val glow = MaterialTheme.colorScheme.primary
                val ground = MaterialTheme.colorScheme.background
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                    val edge = size.height * roll.value
                    // Covers the part of the terminal that is not rolled down yet.
                    drawRect(ground, androidx.compose.ui.geometry.Offset(0f, edge), androidx.compose.ui.geometry.Size(size.width, size.height - edge))
                    val line = 3.dp.toPx()
                    drawRect(
                        androidx.compose.ui.graphics.Brush.verticalGradient(listOf(glow.copy(alpha = 0f), glow.copy(alpha = 0.9f * (1f - roll.value))), edge - 24.dp.toPx(), edge),
                        androidx.compose.ui.geometry.Offset(0f, edge - 24.dp.toPx()), androidx.compose.ui.geometry.Size(size.width, 24.dp.toPx()),
                    )
                    drawRect(glow.copy(alpha = 1f - roll.value), androidx.compose.ui.geometry.Offset(0f, edge - line / 2), androidx.compose.ui.geometry.Size(size.width, line))
                }
            }
        }
        UiSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    // The keys row belongs to a shown terminal: the empty screen has none (a window with no session counts as terminal).
    // Only a fade: a height animation would resize the terminal on each frame, and tmux would redraw each time.
    AnimatedVisibility(terminal && wanted != null, enter = fadeIn(UiMotion.fade()), exit = fadeOut(UiMotion.fade(Motion.PRESS))) {
        KeysRow(term, launch.keys.keys.collectAsState().value)
    }
}

/** Scrolled up in the history: a pill that goes back to the live end. */
@Composable
private fun ToEnd(term: Term, modifier: Modifier) {
    val scroll by term.localScroll.collectAsState()
    androidx.compose.animation.AnimatedVisibility(scroll.first > 0, modifier.padding(Space.md), enter = fadeIn(UiMotion.fade()), exit = fadeOut(UiMotion.fade())) {
        UiButton("End", Modifier.glass(Corners.pill), icon = Icons.Rounded.KeyboardArrowDown) { term.scrollTo(0) }
    }
}

/** The zoom lock: a small chip that shows for 3 s after a pinch (also one that the lock ignored), and is gone the rest of the time. */
@Composable
private fun ZoomLock(term: Term, modifier: Modifier) {
    val locked by term.zoomLocked.collectAsState()
    val stamp by term.zoomStamp.collectAsState()
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(stamp) { if (stamp > 0) { shown = true; kotlinx.coroutines.delay(3000); shown = false } }
    androidx.compose.animation.AnimatedVisibility(shown, modifier.padding(Space.md), enter = fadeIn(UiMotion.fade()), exit = fadeOut(UiMotion.fade())) {
        UiButton(if (locked) "Zoom locked" else "Lock zoom", Modifier.glass(Corners.pill), icon = UiIcons.Lock) { term.lockZoom(!locked) }
    }
}

/**
 * Ours: a switch between two terminal tabs (Glass). The old session's screen stays as a picture ([SwitchMemory.shot]); the one
 * terminal view shows the new session at once. The picture slides out and the view slides in, with the spring of a chat switch:
 * the bar stays.
 */
@Composable
private fun TermSwitchSlide(term: Term, modifier: Modifier) {
    val slide = remember { androidx.compose.animation.core.Animatable(1f) }
    val reduced = Motion.reduced()
    val memory = LocalSwitchMemory.current
    val shot = memory.shot
    LaunchedEffect(memory.serial) {
        if (memory.shot == null) return@LaunchedEffect
        if (!reduced) { slide.snapTo(0f); slide.animateTo(1f, UiMotion.reveal()) }
        term.view.translationX = 0f
        memory.shot = null
    }
    if (shot == null) return
    val sign = if (memory.forward) 1f else -1f
    // The live view moves in from the side of the new tab; the picture leaves to the other side.
    val at = slide.value // read here, so each frame of the slide composes again
    androidx.compose.runtime.SideEffect { term.view.translationX = (1f - at) * term.view.width * sign }
    androidx.compose.foundation.Image(
        shot, null, modifier.graphicsLayer { translationX = -slide.value * size.width * sign },
        contentScale = androidx.compose.ui.layout.ContentScale.FillBounds,
    )
}
