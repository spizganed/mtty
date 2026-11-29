package com.spizganed.mtty

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Ours: the drag to the right that opens the menu drawer, at the least; half of it is enough with a fast fling. */
internal val DRAWER_SWIPE = 96.dp
/** Ours: the speed of a fling that opens the drawer with half of [DRAWER_SWIPE], in dp per second. */
internal const val DRAWER_FLING_DP = 1200f
/** Ours: a drawer swipe moves at least this many times more across than down, so a scroll never opens it. */
internal const val DRAWER_SLANT = 2.5f

/**
 * The open state of the menu drawer of a session screen. The chat provides it, so a swipe on the chat ([drawerSwipe]) and the
 * sessions button of the bar ([GlassSessionTop]) open the same drawer. Null: the bar keeps its own state.
 */
internal val LocalDrawerOpen = staticCompositionLocalOf<MutableState<Boolean>?> { null }

/**
 * A swipe to the right on the screen opens the menu drawer (the user asked). It is tuned not to fire by accident:
 * - it reads the events after the children (the Main pass), so a row swipe (pin, close), a code block that scrolls across,
 *   the title pill (next chat) or a text field keeps its drag: a drag that a child consumed is never a drawer swipe;
 * - the drag must go right, at least [DRAWER_SLANT] times more across than down, and [DRAWER_SWIPE] far (or half of it with a
 *   fling of [DRAWER_FLING_DP]);
 * - two fingers cancel it.
 * A haptic tick marks the point where a release opens the drawer.
 */
@androidx.compose.runtime.Composable
internal fun Modifier.drawerSwipe(enabled: Boolean = true, onOpen: () -> Unit): Modifier {
    if (!enabled) return this
    val view = androidx.compose.ui.platform.LocalView.current
    // The newest callback without a restart of the detector: a chat recomposes often, and a restart drops a drag in progress.
    val open by androidx.compose.runtime.rememberUpdatedState(onOpen)
    return pointerInput(Unit) {
    val far = DRAWER_SWIPE.toPx()
    val fling = DRAWER_FLING_DP * density
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
        val velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
        var dx = 0f
        var dy = 0f
        // null: not decided yet; true: a drawer swipe; false: something else (the rest of the gesture is left alone).
        var mine: Boolean? = null
        var ticked = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Main)
            val c = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!c.pressed) break
            if (event.changes.count { it.pressed } > 1 || (mine != true && c.isConsumed)) { mine = false; break }
            val d = c.positionChange()
            dx += d.x; dy += d.y
            velocity.addPosition(c.uptimeMillis, c.position)
            if (mine == null && (abs(dx) > slop || abs(dy) > slop)) mine = dx > 0 && abs(dx) > abs(dy) * DRAWER_SLANT
            if (mine == false) break
            if (mine == true) {
                c.consume()
                if (!ticked && dx >= far) { ticked = true; Haptic.threshold(view) }
            }
        }
        if (mine == true && abs(dx) > abs(dy) * DRAWER_SLANT) {
            val v = velocity.calculateVelocity().x
            if (dx >= far || (dx >= far / 2 && v >= fling)) open()
        }
    }
    }
}
