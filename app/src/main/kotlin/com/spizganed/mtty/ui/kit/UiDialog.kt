package com.spizganed.mtty.ui.kit

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/** Ours: how small a dialog starts, as a share of its size. */
private const val DIALOG_FROM = 0.94f

/** Where a [UiDialog] stands: under the title bar or on the message box of its chat, at what was tapped. [Middle]: a screen that has neither. */
enum class DialogAt { Middle, Bar, Box }

/** The bottom edge of the title bar and the top edge of the message box of the chat on screen, in px of the window. */
internal class DialogSpots {
    var bar by mutableFloatStateOf(0f)
    var box by mutableFloatStateOf(0f)
}
internal val LocalDialogSpots = staticCompositionLocalOf<DialogSpots?> { null }

/** Inside a [UiDialog], which draws the only box: a [UiGroup] draws bare rows there. A page over the dialog ([UiFrame]) has its boxes again. */
internal val LocalInDialog = staticCompositionLocalOf { false }

/**
 * A quick look or a pick over the current screen: a box as wide as the message box and as tall as its content, over a dark scrim. It grows out of
 * the place that opened it ([at]). A tap beside it or Back closes it. It lies in the window of its screen, so the screen keeps its state.
 * The dialog scrolls [content] and pads it; the rows of a [UiGroup] go from edge to edge. What is too long for a dialog is a page of its own ([UiCover]). A question with buttons is a [UiAlert], a list of
 * actions a [UiDropdownMenu].
 */
@Composable
fun UiDialog(visible: Boolean, onDismiss: () -> Unit, at: DialogAt = DialogAt.Middle, content: @Composable ColumnScope.() -> Unit) = Cover(visible, onDismiss) { part ->
    val spots = LocalDialogSpots.current
    @Suppress("NAME_SHADOWING") val at = when {
        // Not laid out yet, or voice mode in the place of the message box.
        spots == null || at == DialogAt.Bar && spots.bar <= 0f || at == DialogAt.Box && spots.box <= 0f -> DialogAt.Middle
        else -> at
    }
    val density = LocalDensity.current
    var ground by remember { mutableStateOf(Rect.Zero) }
    // The room that the title bar or the message box takes. It follows the keyboard: the message box moves with it.
    val room = with(density) {
        when (at) {
            DialogAt.Bar -> PaddingValues(top = (spots!!.bar - ground.top).coerceAtLeast(0f).toDp() + Space.xs)
            DialogAt.Box -> PaddingValues(bottom = (ground.bottom - spots!!.box).coerceAtLeast(0f).toDp() + Space.sm)
            DialogAt.Middle -> PaddingValues(vertical = UiTokens.margin)
        }
    }
    // A swipe across stays in the dialog: it does not open the side menu behind it.
    Box(
        Modifier.fillMaxSize().onGloballyPositioned { ground = it.boundsInRoot() }
            .then(if (visible) Modifier.pointerInput(Unit) { detectHorizontalDragGestures { c, _ -> c.consume() } } else Modifier),
        contentAlignment = when (at) { DialogAt.Bar -> Alignment.TopCenter; DialogAt.Box -> Alignment.BottomCenter; DialogAt.Middle -> Alignment.Center },
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer { alpha = part() }.background(UiTokens.sheetScrim).then(
                // A dialog that closes takes no touch: a tap goes to the screen under it.
                if (visible) Modifier.clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close", onClick = onDismiss).semantics { contentDescription = "Close" } else Modifier,
            ),
        )
        Column(
            // The insets of the side that has no bar and no message box.
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(when (at) {
                DialogAt.Bar -> WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
                DialogAt.Box -> WindowInsetsSides.Horizontal + WindowInsetsSides.Top
                DialogAt.Middle -> WindowInsetsSides.Horizontal + WindowInsetsSides.Vertical
            })).padding(room).padding(horizontal = UiTokens.margin).widthIn(max = UiTokens.readWidth).fillMaxWidth()
                .graphicsLayer {
                    alpha = part(); scaleX = DIALOG_FROM + (1f - DIALOG_FROM) * part(); scaleY = scaleX
                    transformOrigin = TransformOrigin(0.5f, when (at) { DialogAt.Bar -> 0f; DialogAt.Box -> 1f; DialogAt.Middle -> 0.5f })
                }
                .glass()
                // Its own taps: one on the side padding must not close it.
                .then(if (visible) Modifier.pointerInput(Unit) {} else Modifier)
                .verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin).padding(top = UiTokens.gap, bottom = Space.sm),
        ) { CompositionLocalProvider(LocalInDialog provides true) { content() } }
    }
}

/** A page of its own over the current screen, with its [title], one scroll and Back: for what is too long for a [UiDialog]. */
@Composable
fun UiCover(visible: Boolean, title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) = Cover(visible, onDismiss) { at ->
    Box(Modifier.fillMaxSize().graphicsLayer { translationX = (1f - at()) * size.width }.background(uiPaletteOf().content).then(if (visible) Modifier.pointerInput(Unit) {} else Modifier)) {
        CompositionLocalProvider(LocalPageMenu provides null) {
            UiFrame(title, onBack = onDismiss) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin).navigationBarsPadding().padding(bottom = UiTokens.margin)) { content() }
            }
        }
    }
}

/** What a dialog and a page over a screen share: the keyboard goes, the bottom bar hides, Back closes, and [draw] stays until the way out ended. */
@Composable
private fun Cover(visible: Boolean, onDismiss: () -> Unit, draw: @Composable (at: () -> Float) -> Unit) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    // The first frame is closed, so an opening always moves.
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(visible) { if (visible) { focus.clearFocus(force = true); keyboard?.hide() }; open = visible }
    val at = animateFloatAsState(if (open) 1f else 0f, UiMotion.drawerClose(), label = "cover")
    if (visible) CoversBottomBar()
    BackHandler(enabled = visible, onBack = onDismiss)
    if (visible || at.value > 0f) draw { at.value }
}

/** The harness id of a plain shell (mttyd: "new" with harness "shell"). */
internal const val SHELL = "shell"
