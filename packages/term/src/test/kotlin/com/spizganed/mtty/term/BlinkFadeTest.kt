package com.spizganed.mtty.term

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlinkFadeTest {
    /** The values that one fade draws when a frame comes every [dt] seconds. */
    private fun fade(from: Float, to: Float, dt: Float) = generateSequence(blinkFade(from, to, 0.4f)) { if (it == to) null else blinkFade(it, to, dt) }.toList()

    @Test fun aFadeIsFourEvenSteps() {
        for ((from, to) in listOf(1f to 0f, 0f to 1f)) {
            val steps = fade(from, to, 1 / 30f)
            assertEquals(4, steps.size)
            assertEquals(to, steps.last())
            (listOf(from) + steps).zipWithNext { a, b -> assertTrue("$a to $b", kotlin.math.abs(a - b) < 0.3f && (b > a) == (to > from)) }
        }
    }

    @Test fun aFadeTakesTheSameTimeAtEveryFrameRate() {
        for (hz in listOf(60, 90, 120)) assertTrue("$hz", fade(1f, 0f, 1f / hz).size.toFloat() / hz in 0.08f..0.15f)
    }
}
