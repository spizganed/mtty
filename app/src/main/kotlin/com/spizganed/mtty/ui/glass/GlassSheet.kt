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

import androidx.compose.foundation.selection.selectable

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Ours: the drag area of a sheet and the grabber drawn in it. */
private val GRABBER_AREA = 28.dp
private val GRABBER_WIDTH = 40.dp
private val GRABBER_HEIGHT = 5.dp

/**
 * A sheet of the Glass style (Apple, HIG Sheets): a scoped task over the current screen. It has a grabber, two detents (medium and
 * large) and a swipe down that closes it. It is inset from the screen edge so the content peeks through, it has a large corner
 * radius, and at full height it turns more opaque to keep the focus on the task. [content] gets `expanded`.
 */
@Composable
fun GlassSheet(visible: Boolean, onDismiss: () -> Unit, content: @Composable (expanded: Boolean) -> Unit) {
    var expanded by remember(visible) { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = visible, onBack = onDismiss)
    val p = glassPaletteOf()
    val screen = LocalConfiguration.current.screenHeightDp.dp
    val height by animateDpAsState(if (expanded) screen * 0.9f else screen * 0.58f, GlassMotion.settle(), label = "detent")
    val opaque by animateFloatAsState(if (expanded) 0.82f else 0.30f, GlassMotion.fade(Motion.SCREEN), label = "opaque")
    AnimatedVisibility(visible, enter = fadeIn(GlassMotion.fade(Motion.SCREEN)), exit = fadeOut(GlassMotion.fade(Motion.SCREEN))) {
        // The dim part covers the bars: the shared menu button hides under it.
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize().background(GlassTokens.scrim)
                    .clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close the sheet", onClick = onDismiss)
                    .semantics { contentDescription = "Close the sheet" }, // a screen reader names the dim area (T-37)
            )
            Column(
                Modifier.align(Alignment.BottomCenter)
                    .animateEnterExit(enter = slideInVertically(GlassMotion.settle()) { it }, exit = slideOutVertically(GlassMotion.fade(Motion.SCREEN)) { it })
                    .padding(horizontal = Space.sm).navigationBarsPadding().padding(bottom = Space.sm)
                    // The sheet is as tall as its content, up to the detent: a short sheet leaves no empty glass (the user asked).
                    .fillMaxWidth().heightIn(max = height).animateContentSize(GlassMotion.settle())
                    .glass(RoundedCornerShape(GlassTokens.sheetRadius)).background(p.content.copy(alpha = opaque)),
            ) {
                // The grabber and its drag area.
                var drag by remember { mutableStateOf(0f) }
                Box(
                    Modifier.fillMaxWidth().height(GRABBER_AREA).pointerInput(expanded) {
                        detectVerticalDragGestures(
                            onDragStart = { drag = 0f },
                            onDragEnd = {
                                when {
                                    drag < -60f -> expanded = true
                                    drag > 60f -> if (expanded) expanded = false else onDismiss()
                                }
                            },
                        ) { _, dy -> drag += dy }
                    },
                    contentAlignment = Alignment.Center,
                ) { Box(Modifier.width(GRABBER_WIDTH).height(GRABBER_HEIGHT).clip(RoundedCornerShape(50)).background(p.secondary)) }
                content(expanded)
            }
        }
    }
}

/** The harness id of a plain shell (mttyd: "new" with harness "shell"). */
internal const val SHELL = "shell"
