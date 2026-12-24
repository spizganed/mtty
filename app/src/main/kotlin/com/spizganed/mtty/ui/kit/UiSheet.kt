package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.selection.selectable

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import kotlinx.coroutines.launch
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Ours: the drag area of a sheet and the grabber drawn in it. */
private val GRABBER_AREA = 20.dp
private val GRABBER_WIDTH = 40.dp
private val GRABBER_HEIGHT = 4.dp

/** Ours: a pull this far down closes the sheet, a fling faster than this (in dp a second) too. A pull this far up makes it tall. */
private val PULL_CLOSE = 90.dp
private val PULL_FLING = 700.dp
private val PULL_UP = 16.dp

/**
 * A modal sheet (Apple, HIG Sheets): a scoped task over the current screen. It has a grabber, two detents (medium and large) and a
 * swipe down that closes it: the sheet follows the finger, from the grabber or from the top of its list. It is inset from the screen edge and has a large corner radius. Its ground is solid with a 1 dp border,
 * over a dark scrim: the text and chips under it never show through (docs/DESIGN.md). [content] gets `expanded`.
 */
@Composable
fun UiSheet(visible: Boolean, onDismiss: () -> Unit, content: @Composable (expanded: Boolean) -> Unit) {
    var expanded by remember(visible) { mutableStateOf(false) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    // How far the finger pulled the sheet down, in px.
    var pull by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    androidx.compose.runtime.LaunchedEffect(visible) {
        if (visible) {
            pull = 0f
            focus.clearFocus(force = true)
            keyboard?.hide()
        }
    }
    if (visible) CoversBottomBar()
    androidx.activity.compose.BackHandler(enabled = visible, onBack = onDismiss)
    val p = uiPaletteOf()
    val screen = windowHeightDp()
    val height by animateDpAsState(if (expanded) screen * 0.9f else screen * 0.58f, UiMotion.settle(), label = "detent")
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val back = UiMotion.settle<Float>()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val dismiss by androidx.compose.runtime.rememberUpdatedState(onDismiss)
    val hand = remember(visible) {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            private var rest: kotlinx.coroutines.Job? = null
            private var up = 0f
            fun move(dy: Float) {
                rest?.cancel()
                up = if (dy < 0 && pull == 0f) up + dy else 0f
                if (up < -with(density) { PULL_UP.toPx() }) expanded = true
                pull = (pull + dy).coerceAtLeast(0f)
            }
            fun release(velocity: Float) {
                up = 0f
                val far = with(density) { PULL_CLOSE.toPx() }
                val fast = velocity > with(density) { PULL_FLING.toPx() }
                if (fast || pull > far) {
                    if (!expanded || fast || pull > far * 3) { dismiss(); return }
                    expanded = false
                }
                rest = scope.launch { androidx.compose.animation.core.animate(pull, 0f, animationSpec = back) { v, _ -> pull = v } }
            }
            // The list of the sheet scrolls first. At its top the finger takes the sheet; on the way back the sheet comes first.
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (pull <= 0f || available.y >= 0f) return androidx.compose.ui.geometry.Offset.Zero
                val take = maxOf(available.y, -pull)
                move(take)
                return androidx.compose.ui.geometry.Offset(0f, take)
            }
            override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (available.y <= 0f || source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) return androidx.compose.ui.geometry.Offset.Zero
                move(available.y)
                return androidx.compose.ui.geometry.Offset(0f, available.y)
            }
            override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                if (pull <= 0f) return androidx.compose.ui.unit.Velocity.Zero
                release(available.y)
                return available
            }
        }
    }
    val ground = p.sheet
    val edge = p.edge
    val shape = RoundedCornerShape(UiTokens.sheetRadius)
    AnimatedVisibility(visible, enter = fadeIn(UiMotion.fade(Motion.SCREEN)), exit = fadeOut(UiMotion.fade(Motion.SCREEN))) {
        // The dim part covers the bars: the shared menu button hides under it.
        // Once [visible] flips false, drop click/drag interception immediately so taps pass straight through to the screen below while the sheet slides out.
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize().background(UiTokens.sheetScrim)
                    .then(
                        if (visible) Modifier
                            .clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close the sheet", onClick = onDismiss)
                            .semantics { contentDescription = "Close the sheet" }
                        else Modifier,
                    ),
            )
            Column(
                Modifier.align(Alignment.BottomCenter)
                    .animateEnterExit(enter = slideInVertically(UiMotion.settle()) { it }, exit = slideOutVertically(UiMotion.fade(Motion.SCREEN)) { it })
                    .graphicsLayer { translationY = pull }.then(if (visible) Modifier.nestedScroll(hand) else Modifier)
                    // Landscape: the side navigation bar and the camera cutout, as in UiFrame.
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = Space.sm).statusBarsPadding().imePadding().navigationBarsPadding().padding(bottom = Space.sm)
                    // The sheet is as tall as its content, up to the detent: a short sheet leaves no empty glass (the user asked).
                    .fillMaxWidth().heightIn(max = height).animateContentSize(UiMotion.settle())
                    .clip(shape).background(ground).border(UiTokens.sheetBorderWidth, edge, shape)
                    // The sheet takes its own taps: one on its side padding went to the scrim and closed it.
                    .then(if (visible) Modifier.pointerInput(Unit) {} else Modifier),
            ) {
                // The grabber and its drag area.
                Box(
                    Modifier.fillMaxWidth().height(GRABBER_AREA).draggable(
                        rememberDraggableState { hand.move(it) }, Orientation.Vertical, enabled = visible, onDragStopped = { hand.release(it) },
                    ),
                    contentAlignment = Alignment.Center,
                ) { Box(Modifier.width(GRABBER_WIDTH).height(GRABBER_HEIGHT).clip(Corners.pill).background(p.secondary)) }
                content(expanded)
            }
        }
    }
}

/** The harness id of a plain shell (mttyd: "new" with harness "shell"). */
internal const val SHELL = "shell"
