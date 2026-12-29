package com.spizganed.mtty.ui.kit

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The lengths of the motion, and how much of it the user wants. The springs and fades are [UiMotion]. */
object Motion {
    const val PRESS = 100
    const val SMALL = 140
    const val SCREEN = 200
    const val FADE_IN = 220 // the rise of the new letters of a streaming reply
    const val REVEAL_CPS = 80 // the steady pace of a streaming reply, in characters a second
    const val REVEAL_LAG = 300 // a reply that falls behind speeds up: it is never more than about this many ms behind
    const val PULSE = 1200 // one turn of the working ring
    const val VIEW = 420 // the switch between the chat and the terminal
    const val PAGE = 380 // a screen in or out (a push)
    const val JIGGLE = 140 // half a wobble of a row in an Edit (reorder) mode
    const val SEARCH_DEBOUNCE_MS = 300L // the pause in typing before a search goes to mttyd
    const val SIGNED_IN_MS = 1000L // a finished sign-in dialog stays this long, then closes
    const val SIGNED_IN_READ_MS = 3500L // the same, when it names what the agent uses now: time to read it
    private var cachedReduced by mutableStateOf<Boolean?>(null)
    fun refreshReduced(context: android.content.Context) {
        cachedReduced = android.provider.Settings.Global.getFloat(
            context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
        ) == 0f
    }
    /** True when nothing may move: Motion is Off (Settings, Look), or the animations of the phone are off. */
    @Composable
    fun off(): Boolean {
        if (AppTheme.motion == MotionLevel.Off) return true
        cachedReduced?.let { return it }
        val r = androidx.compose.ui.platform.LocalContext.current.contentResolver
        return (android.provider.Settings.Global.getFloat(r, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f).also { cachedReduced = it }
    }
    /** True with Motion Less too: no slides of whole screens, no rising text, no bounce. Short fades and the working marks stay. */
    @Composable
    fun reduced(): Boolean = AppTheme.motion != MotionLevel.Full || off()
    /** A new bubble: a spring with a small overshoot. */
    fun <T> pop() = spring<T>(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow)
}
