package com.spizganed.mtty

import com.spizganed.mtty.platform.VoiceLevels
import com.spizganed.mtty.platform.VoiceState
import com.spizganed.mtty.ui.kit.VoiceFloor
import com.spizganed.mtty.ui.kit.VoiceVisualEngine
import com.spizganed.mtty.ui.kit.pixelTone
import com.spizganed.mtty.ui.kit.voiceBarHalf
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
        assertEquals(VoiceFloor.DOOSHA, voiceFloorOf(VoiceState.SPEAKING, 0f, 0.4f, micOff = false))
        assertEquals(VoiceFloor.DOOSHA, voiceFloorOf(VoiceState.SPEAKING, 0f, 0f, micOff = false))
        // Real talk-over: both active at once takes precedence over single-speaker states.
        assertEquals(VoiceFloor.BOTH, voiceFloorOf(VoiceState.SPEAKING, 0.3f, 0.45f, micOff = false))
        assertEquals(VoiceFloor.BOTH, voiceFloorOf(VoiceState.HEARING, 0.5f, 0.2f, micOff = false))
        // Muted user never claims the floor even if a residual level is passed.
        assertEquals(VoiceFloor.DOOSHA, voiceFloorOf(VoiceState.SPEAKING, 0.5f, 0.4f, micOff = true))
        assertEquals(VoiceFloor.QUIET, voiceFloorOf(VoiceState.LISTENING, 0.5f, 0f, micOff = true))
        assertEquals(VoiceFloor.THINKING, voiceFloorOf(VoiceState.THINKING, 0f, 0f, micOff = false))
        assertEquals(VoiceFloor.LOADING, voiceFloorOf(VoiceState.LOADING, 0f, 0f, micOff = false))
    }

    @Test fun eachVoiceShowsAloneInTalkOverAndAfterTheHandOver() {
        val engine = VoiceVisualEngine()
        repeat(20) { engine.step(0.016f, VoiceState.LISTENING, 0f, 0f, micOff = false) }

        repeat(40) { engine.step(0.016f, VoiceState.SPEAKING, 0f, 0.7f, micOff = false) }
        assertEquals(VoiceFloor.DOOSHA, engine.floor)
        assertTrue(engine.dooshaBar(0, 12) > 0.4f)
        assertTrue(engine.userBar(0, 12) < 0.02f)

        // User talks over Doosha: both are there.
        repeat(12) { engine.step(0.016f, VoiceState.SPEAKING, 0.65f, 0.65f, micOff = false) }
        assertEquals(VoiceFloor.BOTH, engine.floor)
        assertTrue(engine.dooshaBar(0, 12) > 0.3f)
        assertTrue(engine.userBar(0, 12) > 0.3f)

        // Hand-over completes to user: Doosha fades.
        repeat(45) { engine.step(0.016f, VoiceState.HEARING, 0.7f, 0f, micOff = false) }
        assertEquals(VoiceFloor.USER, engine.floor)
        assertTrue(engine.userBar(0, 12) > 0.4f)
        assertTrue(engine.dooshaBar(0, 12) < 0.05f)
    }

    @Test fun muteSuppressesUserBarsWhileDooshaStillShows() {
        val engine = VoiceVisualEngine()
        repeat(40) { engine.step(0.016f, VoiceState.SPEAKING, 0.8f, 0.6f, micOff = true) }
        assertEquals(VoiceFloor.DOOSHA, engine.floor)
        assertTrue(engine.muteBlend > 0.95f)
        assertEquals(0f, engine.userBar(0, 10), 0.005f)
        assertTrue(engine.dooshaBar(0, 10) > 0.35f)
    }

    @Test fun thinkingAndLoadingFlowFromSameBarsWithoutVoiceInput() {
        val engine = VoiceVisualEngine()
        repeat(40) { engine.step(0.016f, VoiceState.THINKING, 0f, 0f, micOff = false) }
        assertEquals(VoiceFloor.THINKING, engine.floor)
        val thinkHeights = (-10..10).map { engine.dooshaBar(it, 10) }
        assertTrue("thinking crest should rise", thinkHeights.max() > 0.35f)
        assertTrue("thinking crest should be focused, not flat", thinkHeights.max() - thinkHeights.min() > 0.25f)

        // Loading has its own gentler symmetric breathing shape.
        val loader = VoiceVisualEngine()
        repeat(30) { loader.step(0.016f, VoiceState.LOADING, 0f, 0f, micOff = false) }
        assertEquals(VoiceFloor.LOADING, loader.floor)
        val loadCenter = loader.dooshaBar(0, 10)
        val loadEdge = loader.dooshaBar(10, 10)
        assertTrue("loading center=$loadCenter edge=$loadEdge", loadCenter > loadEdge)
        assertTrue(loadCenter in 0.04f..0.4f)
    }

    @Test fun reducedMotionStandsStillAndShowsWhoTalks() {
        val engine = VoiceVisualEngine()
        engine.setReduced(VoiceState.HEARING, micOff = false)
        assertEquals(VoiceFloor.USER, engine.floor)
        assertTrue(engine.userBar(0, 10) > 0.35f)
        assertEquals(0f, engine.dooshaBar(0, 10), 0.001f)

        engine.setReduced(VoiceState.SPEAKING, micOff = false)
        assertEquals(VoiceFloor.DOOSHA, engine.floor)
        assertTrue(engine.dooshaBar(0, 10) > 0.35f)
        assertEquals(0f, engine.userBar(0, 10), 0.001f)

        engine.setReduced(VoiceState.THINKING, micOff = false)
        assertEquals(VoiceFloor.THINKING, engine.floor)
        assertTrue((-10..10).maxOf { engine.dooshaBar(it, 10) } > 0.3f)
    }

    @Test fun aLoudVoiceFillsTheColumnFromTheMiddle() {
        fun column(h: Float) = (0 until 11).map { pixelTone(h, it, 5f, 0.5f) }
        assertEquals(List(11) { 0 }, column(0f))
        val loud = column(1f)
        assertEquals(3, loud[5]); assertTrue(loud.all { it > 0 }); assertEquals(loud, loud.reversed())
        val soft = column(0.3f)
        assertEquals(2, soft[5]); assertEquals(0, soft[0]); assertTrue(soft.count { it > 0 } in 3..5)
    }

    @Test fun gridAndAccessibilityHelpersHandleEdgeCases() {
        assertEquals(1, voiceBarHalf(0f, 8f))
        assertEquals(1, voiceBarHalf(200f, 0f))
        assertTrue(voiceBarHalf(320f, 8f) >= 15)
        assertEquals("Microphone muted", voiceWaveDescription(VoiceState.LISTENING, micOff = true, quiet = false))
        assertEquals("Doosha speaking, talk to interrupt", voiceWaveDescription(VoiceState.SPEAKING, micOff = false, quiet = false))
        val levels = VoiceLevels(0.2f, 0.8f)
        assertEquals(0.2f, levels.user, 0.001f)
        assertEquals(0.8f, levels.doosha, 0.001f)
    }
}
