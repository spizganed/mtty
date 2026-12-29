package com.spizganed.mtty

import androidx.compose.ui.graphics.Color
import com.spizganed.mtty.platform.VoiceLevels
import com.spizganed.mtty.platform.VoiceState
import com.spizganed.mtty.ui.kit.VoiceFloor
import com.spizganed.mtty.ui.kit.VoiceVisualEngine
import com.spizganed.mtty.ui.kit.oppositeOf
import com.spizganed.mtty.ui.kit.targetHorizonOf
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

    @Test fun horizonShiftsForSpeakerTalkOverAndHandOver() {
        val engine = VoiceVisualEngine()
        // Silence stays centred.
        repeat(20) { engine.step(0.016f, VoiceState.LISTENING, 0f, 0f, micOff = false) }
        assertEquals(0.50f, engine.horizon, 0.01f)

        // Speaking pushes horizon down so upper bars get headroom.
        repeat(40) { engine.step(0.016f, VoiceState.SPEAKING, 0f, 0.7f, micOff = false) }
        assertEquals(VoiceFloor.VOICE, engine.floor)
        assertTrue("horizon=${engine.horizon}", engine.horizon > 0.65f)
        assertTrue(engine.voiceBar(0, 12) > 0.4f)
        assertTrue(engine.userBar(0, 12) < 0.02f)

        // User talks over the voice: both bars active, horizon pulls back toward middle.
        repeat(12) { engine.step(0.016f, VoiceState.SPEAKING, 0.65f, 0.65f, micOff = false) }
        assertEquals(VoiceFloor.BOTH, engine.floor)
        assertTrue("horizon=${engine.horizon}", engine.horizon in 0.35f..0.68f)
        assertTrue(engine.voiceBar(0, 12) > 0.3f)
        assertTrue(engine.userBar(0, 12) > 0.3f)

        // Hand-over completes to user: the voice fades, horizon glides up to give user headroom.
        repeat(45) { engine.step(0.016f, VoiceState.HEARING, 0.7f, 0f, micOff = false) }
        assertEquals(VoiceFloor.USER, engine.floor)
        assertTrue("horizon=${engine.horizon}", engine.horizon < 0.35f)
        assertTrue(engine.userBar(0, 12) > 0.4f)
        assertTrue(engine.voiceBar(0, 12) < 0.05f)
    }

    @Test fun muteSuppressesUserBarsWhileTheVoiceStillShows() {
        val engine = VoiceVisualEngine()
        repeat(40) { engine.step(0.016f, VoiceState.SPEAKING, 0.8f, 0.6f, micOff = true) }
        assertEquals(VoiceFloor.VOICE, engine.floor)
        assertTrue(engine.muteBlend > 0.95f)
        assertEquals(0f, engine.userBar(0, 10), 0.005f)
        assertTrue(engine.voiceBar(0, 10) > 0.35f)
    }

    @Test fun thinkingAndLoadingFlowFromSameBarsWithoutVoiceInput() {
        val engine = VoiceVisualEngine()
        repeat(40) { engine.step(0.016f, VoiceState.THINKING, 0f, 0f, micOff = false) }
        assertEquals(VoiceFloor.THINKING, engine.floor)
        val thinkHeights = (-10..10).map { engine.voiceBar(it, 10) }
        assertTrue("thinking crest should rise", thinkHeights.max() > 0.35f)
        assertTrue("thinking crest should be focused, not flat", thinkHeights.max() - thinkHeights.min() > 0.25f)

        // Loading has its own gentler symmetric breathing shape.
        val loader = VoiceVisualEngine()
        repeat(30) { loader.step(0.016f, VoiceState.LOADING, 0f, 0f, micOff = false) }
        assertEquals(VoiceFloor.LOADING, loader.floor)
        val loadCenter = loader.voiceBar(0, 10)
        val loadEdge = loader.voiceBar(10, 10)
        assertTrue("loading center=$loadCenter edge=$loadEdge", loadCenter > loadEdge)
        assertTrue(loadCenter in 0.04f..0.4f)
    }

    @Test fun reducedMotionStandsStillAndShowsWhoTalks() {
        val engine = VoiceVisualEngine()
        engine.setReduced(VoiceState.HEARING, micOff = false)
        assertEquals(VoiceFloor.USER, engine.floor)
        assertTrue(engine.horizon < 0.35f)
        assertTrue(engine.userBar(0, 10) > 0.35f)
        assertEquals(0f, engine.voiceBar(0, 10), 0.001f)

        engine.setReduced(VoiceState.SPEAKING, micOff = false)
        assertEquals(VoiceFloor.VOICE, engine.floor)
        assertTrue(engine.horizon > 0.65f)
        assertTrue(engine.voiceBar(0, 10) > 0.35f)
        assertEquals(0f, engine.userBar(0, 10), 0.001f)

        engine.setReduced(VoiceState.THINKING, micOff = false)
        assertEquals(VoiceFloor.THINKING, engine.floor)
        assertEquals(0.50f, engine.horizon, 0.001f)
        assertTrue((-10..10).maxOf { engine.voiceBar(it, 10) } > 0.3f)
    }

    @Test fun aColumnMovesOnlyWithTheSound() {
        val engine = VoiceVisualEngine()
        repeat(60) { engine.step(0.016f, VoiceState.HEARING, 0.5f, 0f, micOff = false) }
        val before = (-12..12).map { engine.userBar(it, 12) }
        repeat(20) { engine.step(0.016f, VoiceState.HEARING, 0.5f, 0f, micOff = false) }
        before.forEachIndexed { k, h -> assertEquals(h, engine.userBar(k - 12, 12), 0.01f) }
        for (i in 1..12) assertEquals(engine.userBar(i, 12), engine.userBar(-i, 12), 0.001f)
    }

    @Test fun theUserHasTheOppositeColor() {
        val blue = oppositeOf(Color(0xFFF2B155), Color.White)
        assertTrue(blue.blue > blue.green && blue.green > blue.red)
        assertEquals(Color.White, oppositeOf(Color(0xFF888888), Color.White))
    }

    @Test fun gridAndAccessibilityHelpersHandleEdgeCases() {
        assertEquals(1, voiceBarHalf(0f, 8f))
        assertEquals(1, voiceBarHalf(200f, 0f))
        assertTrue(voiceBarHalf(320f, 8f) >= 15)
        assertEquals(0.50f, targetHorizonOf(VoiceFloor.BOTH, 0.5f, 0.5f), 0.001f)
        assertTrue(targetHorizonOf(VoiceFloor.BOTH, 0.1f, 0.9f) in 0.50f..0.62f)
        assertEquals("Microphone muted", voiceWaveDescription(VoiceState.LISTENING, micOff = true, quiet = false))
        assertEquals("Speaking, talk to interrupt", voiceWaveDescription(VoiceState.SPEAKING, micOff = false, quiet = false))
        val levels = VoiceLevels(0.2f, 0.8f)
        assertEquals(0.2f, levels.user, 0.001f)
        assertEquals(0.8f, levels.voice, 0.001f)
    }
}
