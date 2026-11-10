package com.spizganed.meowtty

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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * A sheet of the Glass style (Apple, HIG Sheets): a scoped task over the current screen. It has a grabber, two detents (medium and
 * large) and a swipe down that closes it. It is inset from the screen edge so the content peeks through, it has a large corner
 * radius, and at full height it turns more opaque to keep the focus on the task. [content] gets `expanded`.
 */
@Composable
fun GlassSheet(visible: Boolean, onDismiss: () -> Unit, content: @Composable (expanded: Boolean) -> Unit) {
    var expanded by remember(visible) { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = visible, onBack = onDismiss)
    val screen = LocalConfiguration.current.screenHeightDp.dp
    val height by animateDpAsState(if (expanded) screen * 0.9f else screen * 0.58f, GlassMotion.settle(), label = "detent")
    val opaque by animateFloatAsState(if (expanded) 0.82f else 0.30f, GlassMotion.fade(Motion.SCREEN), label = "opaque")
    AnimatedVisibility(visible, enter = fadeIn(GlassMotion.fade(Motion.SCREEN)), exit = fadeOut(GlassMotion.fade(Motion.SCREEN))) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))
                    .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
            )
            Column(
                Modifier.align(Alignment.BottomCenter)
                    .animateEnterExit(enter = slideInVertically(GlassMotion.settle()) { it }, exit = slideOutVertically(GlassMotion.fade(Motion.SCREEN)) { it })
                    .padding(horizontal = 8.dp).navigationBarsPadding().padding(bottom = 8.dp)
                    .fillMaxWidth().height(height)
                    .glass(RoundedCornerShape(32.dp)).background(Color.Black.copy(alpha = opaque)),
            ) {
                // The grabber and its drag area.
                var drag by remember { mutableStateOf(0f) }
                Box(
                    Modifier.fillMaxWidth().height(28.dp).pointerInput(expanded) {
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
                ) { Box(Modifier.width(40.dp).height(5.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.4f))) }
                content(expanded)
            }
        }
    }
}

/** One row of a grouped pick list: an optional brand mark, a title, an optional detail line, and a checkmark on the picked row. */
@Composable
internal fun GlassPickRow(shape: androidx.compose.ui.graphics.Shape, last: Boolean, on: Boolean, title: String, detail: String?, brand: String?, onClick: () -> Unit) {
    val p = glassPaletteOf()
    Column(Modifier.fillMaxWidth().clip(shape).background(p.group)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight).selectable(on, role = Role.RadioButton, onClick = onClick)
                .padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            brand?.let { brandOfHarness(it) }?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, p.label, 22.dp); Spacer(Modifier.width(GlassTokens.gap)) }
            Column(Modifier.weight(1f)) {
                Text(title, style = GlassTokens.body, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                detail?.let { Text(it, style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            androidx.compose.animation.AnimatedVisibility(on, enter = fadeIn(GlassMotion.fade()), exit = fadeOut(GlassMotion.fade())) {
                Icon(Icons.Rounded.Check, "Picked", Modifier.size(22.dp), tint = p.label)
            }
        }
        if (!last) Box(Modifier.padding(start = GlassTokens.margin).fillMaxWidth().height(0.5.dp).background(p.separator))
    }
}

/** The harness id of a plain shell (agentd: "new" with harness "shell"). */
internal const val SHELL = "shell"
