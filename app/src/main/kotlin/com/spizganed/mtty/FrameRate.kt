package com.spizganed.mtty

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.preferredFrameRate

/**
 * The refresh rate policy of the app (Android 15 and later). The app asks for the fastest rate only while the user touches the
 * screen and for [AFTER_TOUCH_MS] after: a scroll, a fling, the drawer and a screen change move at 120 Hz. At other times the
 * system picks the rate (60 Hz on this phone, lower when nothing draws): an idle chat, a streaming reply and the working mark
 * do not keep the screen at 120 Hz. A hot phone gets no 120 Hz vote ([rememberPhoneHot]).
 * Was: the app pinned the 120 Hz mode for every frame. Is: [fastVote] on the root of each screen.
 * The category "high" maps to 90 Hz on this phone, so the vote is a rate, not a category.
 */
internal object FrameRatePolicy {
    var touching by mutableStateOf(false)
        private set
    private val main = Handler(Looper.getMainLooper())
    private val end = Runnable { touching = false }

    /** Call from Activity.dispatchTouchEvent for every event. */
    fun onTouch(e: MotionEvent) {
        main.removeCallbacks(end)
        touching = true
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) main.postDelayed(end, AFTER_TOUCH_MS)
    }

    /** Ours: a fling and the screen change after a tap end in this time. */
    private const val AFTER_TOUCH_MS = 1500L
    /** The rate of motion: the fastest mode of the phone screens mtty runs on. The system takes the nearest mode it has. */
    const val FAST_HZ = 120f
}

/** The vote of [FrameRatePolicy] for a whole screen: put it on the root. Compose passes it down to every layer. */
@Composable
internal fun Modifier.fastVote(): Modifier {
    if (Build.VERSION.SDK_INT < 35) return this
    val fast = FrameRatePolicy.touching && !rememberPhoneHot()
    return if (fast) preferredFrameRate(FrameRatePolicy.FAST_HZ) else preferredFrameRate(FrameRateCategory.Default)
}
