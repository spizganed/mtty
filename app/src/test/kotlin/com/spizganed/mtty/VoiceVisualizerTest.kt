package com.spizganed.mtty

import com.spizganed.mtty.platform.VoiceState
import com.spizganed.mtty.ui.kit.VoiceFloor
import com.spizganed.mtty.ui.kit.VoiceVisualEngine
import com.spizganed.mtty.ui.kit.voiceFloorOf
import com.spizganed.mtty.ui.kit.voiceWaveDescription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceVisualizerTest {
    @Test fun floorIdentifiesSilenceSingleSpeakerTalkOverAndStates() {
        assertEquals(VoiceFloor.QUIET, voiceFloorOf(VoiceState.LISTENING, 0f, 0f, micOff = false))
        assertEquals(VoiceFloor.USER, voiceFloorOf(VoiceState.LISTENING, 0.35f, 0f, micOff = false))
        assertEquals(VoiceFloor.USER, voiceFloorOf(VoiceState.HEARING, 0f, 0f, micOff = false))
        assertEquals(VoiceFloor.VOICE, voiceFloorOf(VoiceState.SPEAKING, 0f, 0.4f, micOff = false))
        assertEquals(VoiceFloor.VOICE, voiceFloorOf(VoiceState.SPEAKING, 0f, 0f, micOff = false))
        // Real talk-over: both active at once takes precedence over single-speaker states.
        assertEquals(VoiceFloor.BOTH, voiceFloorOf(VoiceState.SPEAKING, 0.3f, 0.45f, micOff = false))
        assertEquals(VoiceFloor.BOTH, voiceFloorOf(VoiceState.HEARING, 0.5f, 0.2f, micOff = false))
        // Muted user never claims the floor even if a residual level is passed.
        assertEquals(VoiceFloor.VOICE, voiceFloorOf(VoiceState.SPEAKING, 0.5f, 0.4f, micOff = true))
        assertEquals(VoiceFloor.QUIET, voiceFloorOf(VoiceState.LISTENING, 0.5f, 0f, micOff = true))
        assertEquals(VoiceFloor.THINKING, voiceFloorOf(VoiceState.THINKING, 0f, 0f, micOff = false))
        assertEquals(VoiceFloor.LOADING, voiceFloorOf(VoiceState.LOADING, 0f, 0f, micOff = false))
    }

    private fun VoiceVisualEngine.run(state: VoiceState, user: Float = 0f, voice: Float = 0f, micOff: Boolean = false, frames: Int = 60) = apply { repeat(frames) { step(0.016f, state, FloatArray(24) { user }, FloatArray(24) { voice }, micOff) } }
    private fun VoiceVisualEngine.line() = (-50..50).map { heightAt(it / 50f) }
    private fun VoiceVisualEngine.accent() = (-50..50).map { accentAt(it / 50f) }

    @Test fun theUserHasTheirColorAndTheVoiceTheAccent() {
        val engine = VoiceVisualEngine().run(VoiceState.HEARING, user = 0.7f)
        assertTrue(engine.line().max() > 0.5f)
        assertTrue(engine.accent().max() < 0.02f && engine.live > 0.95f)

        // The accent starts in the middle and goes to the ends.
        engine.run(VoiceState.SPEAKING, voice = 0.7f, frames = 14)
        assertTrue(engine.accentAt(0f) > 0.9f && engine.accentAt(1f) < 0.2f)
        engine.run(VoiceState.SPEAKING, voice = 0.7f)
        assertTrue(engine.accent().min() > 0.9f)

        // Talk-over: the louder one has the line.
        engine.run(VoiceState.SPEAKING, user = 0.8f, voice = 0.3f)
        assertEquals(VoiceFloor.BOTH, engine.floor)
        assertTrue(engine.accent().max() < 0.05f)
    }

    @Test fun aQuietLineIsFlatAndAMutedUserMovesNothing() {
        assertEquals(0f, VoiceVisualEngine().run(VoiceState.LISTENING).line().max(), 0.001f)
        val muted = VoiceVisualEngine().run(VoiceState.LISTENING, user = 0.8f, micOff = true)
        assertEquals(0f, muted.line().max(), 0.001f)
        assertEquals(0f, muted.live, 0.001f)
    }

    @Test fun thinkingWalksFromSideToSideAndLoadingRunsAlong() {
        val think = VoiceVisualEngine().run(VoiceState.THINKING)
        val places = (1..200).map { think.run(VoiceState.THINKING, frames = 1); think.line().let { l -> l.indexOf(l.max()) } }
        assertTrue("from ${places.min()} to ${places.max()}", places.min() < 30 && places.max() > 70)
        assertTrue(think.line().max() > 0.3f && think.accent().min() > 0.9f)

        val load = VoiceVisualEngine().run(VoiceState.LOADING)
        val lights = (1..100).map { load.run(VoiceState.LOADING, frames = 1); load.accent().max() }
        assertTrue(lights.max() > 0.9f && load.line().max() < 0.2f)
    }

    @Test fun eachSoundHasAShapeOfItsOwn() {
        fun shape(of: IntRange) = VoiceVisualEngine().apply { repeat(30) { step(0.016f, VoiceState.SPEAKING, FloatArray(24), FloatArray(24) { if (it in of) 0.8f else 0f }, false) } }
        val low = shape(0..5); val high = shape(19..23)
        assertTrue(low.heightAt(0f) > 0.5f && low.heightAt(0.74f) < 0.05f)
        assertTrue(high.heightAt(0f) < 0.05f && high.line().takeLast(25).max() > 0.4f)
    }

    @Test fun onlyTheSoundMovesAHill() {
        val engine = VoiceVisualEngine().run(VoiceState.HEARING, user = 0.5f)
        val before = engine.line()
        engine.run(VoiceState.HEARING, user = 0.5f, frames = 20)
        before.zip(engine.line()).forEach { (a, b) -> assertEquals(a, b, 0.01f) }
    }

    @Test fun slopeAndPerFrameJumpStayBoundedOnSuddenBursts() {
        val engine = VoiceVisualEngine()
        val zero = FloatArray(24)
        val burst = FloatArray(24) { 1f }
        val high = FloatArray(24) { if (it >= 16) 1f else 0f }
        var prev = engine.line()
        var maxSlope = 0f
        var maxJump = 0f
        val dx = 2f / 100f
        for (f in 0 until 80) {
            val input = when {
                f < 25 -> burst
                f < 45 -> zero
                f < 65 -> high
                else -> zero
            }
            engine.step(0.016f, VoiceState.SPEAKING, zero, input, false)
            val cur = engine.line()
            for (i in 0 until cur.lastIndex) {
                maxSlope = maxOf(maxSlope, kotlin.math.abs(cur[i + 1] - cur[i]) / dx)
            }
            for (i in cur.indices) {
                maxJump = maxOf(maxJump, kotlin.math.abs(cur[i] - prev[i]))
            }
            prev = cur
        }
        assertTrue("maxSlope=$maxSlope", maxSlope < 5.0f)
        assertTrue("maxJump=$maxJump", maxJump < 0.07f)
    }

    @Test fun reducedMotionStandsStillAndShowsWhoTalks() {
        val engine = VoiceVisualEngine()
        engine.setReduced(VoiceState.HEARING, micOff = false)
        assertTrue(engine.line().max() > 0.35f && engine.accent().max() == 0f)
        engine.setReduced(VoiceState.SPEAKING, micOff = false)
        assertTrue(engine.line().max() > 0.35f && engine.accent().min() > 0.9f)
        engine.setReduced(VoiceState.THINKING, micOff = false)
        assertTrue(engine.line().max() > 0.3f)
    }

    @Test fun accessibilityHelpers() {
        assertEquals("Microphone muted", voiceWaveDescription(VoiceState.LISTENING, micOff = true, quiet = false))
        assertEquals("Speaking, talk to interrupt", voiceWaveDescription(VoiceState.SPEAKING, micOff = false, quiet = false))
    }
}
