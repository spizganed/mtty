package com.spizganed.mtty.ui.kit

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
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

/**
 * A quick look or a pick over the current screen: a box in the middle, as tall as its content, over a dark scrim. A tap beside it or Back
 * closes it. It lies in the window of its screen, so the screen keeps its state. [content] scrolls by itself. What is too long for a dialog is
 * a page of its own ([UiCover]). A question with buttons is a [UiAlert], a list of actions a [UiDropdownMenu].
 */
@Composable
fun UiDialog(visible: Boolean, onDismiss: () -> Unit, content: @Composable () -> Unit) = Cover(visible, onDismiss) { at ->
    // A swipe across stays in the dialog: it does not open the side menu behind it.
    Box(Modifier.fillMaxSize().then(if (visible) Modifier.pointerInput(Unit) { detectHorizontalDragGestures { c, _ -> c.consume() } } else Modifier), contentAlignment = Alignment.Center) {
        Box(
            Modifier.fillMaxSize().graphicsLayer { alpha = at() }.background(UiTokens.sheetScrim).then(
                // A dialog that closes takes no touch: a tap goes to the screen under it.
                if (visible) Modifier.clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close", onClick = onDismiss).semantics { contentDescription = "Close" } else Modifier,
            ),
        )
        Column(
            Modifier.safeDrawingPadding().imePadding().padding(UiTokens.margin).widthIn(max = UiTokens.readWidth).fillMaxWidth()
                .graphicsLayer { alpha = at(); scaleX = DIALOG_FROM + (1f - DIALOG_FROM) * at(); scaleY = scaleX }
                .glass()
                // Its own taps: one on the side padding must not close it.
                .then(if (visible) Modifier.pointerInput(Unit) {} else Modifier)
                .padding(top = UiTokens.margin),
        ) { content() }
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
