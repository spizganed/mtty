package com.spizganed.mtty.term

import kotlin.math.abs
import kotlin.math.exp

/** One number that glides to its target like a spring that never swings past it. [speed]: a higher one is there sooner (45 is about 0.1 s). */
class Glide(private val speed: Float) {
    var at = 0f
        private set
    private var pace = 0f

    fun jump(to: Float) { at = to; pace = 0f }

    /** Moves on by [dt] seconds. True while it is still on its way. */
    fun step(to: Float, dt: Float): Boolean {
        val gap = at - to
        val k = (pace + speed * gap) * dt
        val fade = exp(-speed * dt)
        at = to + (gap + k) * fade
        pace = (pace - speed * k) * fade
        if (abs(at - to) > 0.3f || abs(pace) > 8f) return true
        jump(to)
        return false
    }
}

/**
 * A text cursor that glides. Its front edge is ahead of its back edge, so it stretches a little on its way. The terminal and the message box
 * use the same one. All in px.
 */
class GlideCursor {
    private val front = Glide(48f)
    private val back = Glide(26f)
    private val line = Glide(40f)
    private var placed = false
    val left get() = minOf(front.at, back.at)
    /** How far it is stretched. */
    val stretch get() = abs(front.at - back.at)
    val top get() = line.at

    /** The next [step] puts it in its place at once: the text under it is another one. */
    fun lift() { placed = false }

    fun step(x: Float, y: Float, dt: Float): Boolean {
        if (!placed) { front.jump(x); back.jump(x); line.jump(y); placed = true; return false }
        val a = front.step(x, dt); val b = back.step(x, dt); val c = line.step(y, dt)
        return a || b || c
    }
}
