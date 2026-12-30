package com.spizganed.mtty.term

import kotlin.math.abs

/** The next step of a blink that fades from [at] to [to] in about 0.1 s, [dt] seconds after the last one. A step after a pause is a quarter. */
internal fun blinkFade(at: Float, to: Float, dt: Float): Float {
    val step = if (dt > 0.1f) 0.25f else dt * 7f
    val next = if (to > at) at + step else at - step
    // The end comes with the last step, not in one more frame that nobody sees.
    return if (abs(to - at) <= step + 0.1f) to else next
}
