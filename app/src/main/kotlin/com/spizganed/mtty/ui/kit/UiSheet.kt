package com.spizganed.mtty.ui.kit
import androidx.compose.animation.core.animateDpAsState
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*


import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import kotlinx.coroutines.launch
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Ours: the drag area of a sheet and the grabber drawn in it. */
private val GRABBER_AREA = 20.dp
private val GRABBER_WIDTH = 40.dp
private val GRABBER_HEIGHT = 4.dp

/** Ours: a pull this far down closes the sheet, a fling faster than this (in dp a second) too. A pull this far up makes it tall. */
private val PULL_CLOSE = 90.dp
private val PULL_FLING = 700.dp
private val PULL_UP = 16.dp
/** Ours: the speed of a sheet that a tap opens or closes, in sheet heights a second. It moves at full speed in its first frame, with no overshoot. */
private const val SHEET_KICK = 24f
/** The height of a sheet at most, as a share of the window: at first, and pulled up. */
private const val SHEET_MEDIUM = 0.58f
private const val SHEET_LARGE = 0.9f

/**
 * Where a sheet is: [at] goes from 0 (under the edge) to 1 (open). The slide, the dim part and the finger all use this one value, so
 * nothing waits for another animation. Only the draw layer reads it: a frame of the slide composes and lays out nothing.
 */
private class SheetMove(private val scope: kotlinx.coroutines.CoroutineScope) {
    var at by androidx.compose.runtime.mutableFloatStateOf(0f)
        private set
    val gone by androidx.compose.runtime.derivedStateOf { at <= 0f }
    var tall by mutableStateOf(false)
    lateinit var spec: androidx.compose.animation.core.AnimationSpec<Float>
    /** The height of the sheet in px. */
    var height = 1f
    /** The speed of the finger that closed the sheet: the close goes on with it. */
    var thrown = 0f
    private var move: kotlinx.coroutines.Job? = null

    fun go(open: Boolean, speed: Float) {
        move?.cancel()
        move = scope.launch {
            androidx.compose.animation.core.animate(at, if (open) 1f else 0f, speed, spec) { v, _ -> at = v.coerceIn(0f, 1f) }
            if (!open) tall = false
        }
    }

    fun drag(dy: Float) { move?.cancel(); at = (at - dy / height).coerceIn(0f, 1f) }
}

/**
 * A modal sheet (Apple, HIG Sheets): a scoped task over the current screen. It has a grabber, two detents (medium and large) and a
 * swipe down that closes it: the sheet follows the finger, from the grabber or from the top of its list. It is inset from the screen edge and has a large corner radius. Its ground is solid with a 1 dp border,
 * over a dark scrim: the text and chips under it never show through (docs/DESIGN.md). [content] gets `expanded`.
 */
@Composable
fun UiSheet(visible: Boolean, onDismiss: () -> Unit, content: @Composable (expanded: Boolean) -> Unit) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val sheet = remember { SheetMove(scope) }
    sheet.spec = UiMotion.drawerClose()
    LaunchedEffect(visible) {
        if (visible) { focus.clearFocus(force = true); keyboard?.hide() }
        if (visible || !sheet.gone) sheet.go(visible, if (visible) SHEET_KICK else -maxOf(SHEET_KICK, sheet.thrown))
        sheet.thrown = 0f
    }
    if (visible) CoversBottomBar()
    androidx.activity.compose.BackHandler(enabled = visible, onBack = onDismiss)
    if (!visible && sheet.gone) return
    val p = uiPaletteOf()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val dismiss by androidx.compose.runtime.rememberUpdatedState(onDismiss)
    val hand = remember(visible) {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            private var up = 0f
            fun move(dy: Float) {
                up = if (dy < 0 && sheet.at >= 1f) up + dy else 0f
                if (up < -with(density) { PULL_UP.toPx() }) sheet.tall = true
                sheet.drag(dy)
            }
            fun release(velocity: Float) {
                up = 0f
                val pull = (1f - sheet.at) * sheet.height
                val far = with(density) { PULL_CLOSE.toPx() }
                val fast = velocity > with(density) { PULL_FLING.toPx() }
                if (fast || pull > far) {
                    if (!sheet.tall || fast || pull > far * 3) { sheet.thrown = velocity / sheet.height; dismiss(); return }
                    sheet.tall = false
                }
                sheet.go(true, -velocity / sheet.height)
            }
            // The list of the sheet scrolls first. At its top the finger takes the sheet; on the way back the sheet comes first.
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (sheet.at >= 1f || available.y >= 0f || source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) return androidx.compose.ui.geometry.Offset.Zero
                val take = maxOf(available.y, -(1f - sheet.at) * sheet.height)
                move(take)
                return androidx.compose.ui.geometry.Offset(0f, take)
            }
            override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (available.y <= 0f || source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) return androidx.compose.ui.geometry.Offset.Zero
                move(available.y)
                return androidx.compose.ui.geometry.Offset(0f, available.y)
            }
            override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                if (sheet.at >= 1f) return androidx.compose.ui.unit.Velocity.Zero
                release(available.y)
                return available
            }
        }
    }
    val detent by animateDpAsState(windowHeightDp() * if (sheet.tall) SHEET_LARGE else SHEET_MEDIUM, UiMotion.drawerClose(), label = "detent")
    val shape = RoundedCornerShape(UiTokens.sheetRadius)
    // The room under the sheet: the slide ends under the edge of the screen, and starts right at it.
    val under = WindowInsets.navigationBars.getBottom(density) + with(density) { Space.sm.toPx() }
    // The dim part covers the bars: the shared menu button hides under it.
    // Once [visible] flips false, drop click/drag interception immediately so taps pass straight through to the screen below while the sheet slides out.
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().graphicsLayer { alpha = sheet.at }.background(UiTokens.sheetScrim)
                .then(
                    if (visible) Modifier
                        .clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close the sheet") { dismiss() }
                        .semantics { contentDescription = "Close the sheet" }
                    else Modifier,
                ),
        )
        Column(
            Modifier.align(Alignment.BottomCenter)
                .then(if (visible) Modifier.nestedScroll(hand) else Modifier)
                // Landscape: the side navigation bar and the camera cutout, as in UiFrame.
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = Space.sm).statusBarsPadding().imePadding().navigationBarsPadding().padding(bottom = Space.sm)
                .graphicsLayer { sheet.height = size.height + under; translationY = (1f - sheet.at) * sheet.height }
                // The sheet is as tall as its content, up to the detent: a short sheet leaves no empty glass (the user asked).
                // It stands on its bottom edge. A part that opens or closes moves its own height, and the sheet has that height in each
                // frame: a second animation here moved the bottom edge first and the sheet after it.
                .fillMaxWidth().heightIn(max = detent)
                .clip(shape).background(p.sheet).border(UiTokens.sheetBorderWidth, p.edge, shape)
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
            content(sheet.tall)
        }
    }
}

/** The harness id of a plain shell (mttyd: "new" with harness "shell"). */
internal const val SHELL = "shell"
