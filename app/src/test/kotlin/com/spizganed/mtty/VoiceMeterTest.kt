package com.spizganed.mtty

import com.spizganed.mtty.platform.VoiceBands
import com.spizganed.mtty.platform.VoiceMeter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class VoiceMeterTest {
    private fun tone(hz: Double, loud: Int) = ShortArray(16_000) { if (it < 4_000) 0 else (sin(2 * PI * hz * it / 16_000) * loud).toInt().toShort() }
    private fun bands(pcm: ShortArray): List<FloatArray> = buildList { VoiceBands(16_000).feed(pcm, pcm.size) { _, b -> add(b) } }

    @Test fun eachToneHasItsBand() {
        val low = bands(tone(170.0, 6_000))
        assertTrue(low.size in 85..95)
        assertTrue(low.take(20).all { b -> b.all { it == 0f } })
        val b = low[30]
        assertTrue("${b.toList()}", b[0] > 0.8f)
        // A quiet voice fills the range too.
        assertTrue(bands(tone(950.0, 700))[30][2] > 0.8f)
    }

    @Test fun meterWaitsForTheSound() {
        val m = VoiceMeter(); val out = FloatArray(1)
        m.put(100, floatArrayOf(0.4f)); m.put(110, floatArrayOf(0.9f)); m.put(120, floatArrayOf(0.2f)); m.put(300, floatArrayOf(1f))
        m.read(50, out); assertEquals(0f, out[0])
        m.read(125, out); assertEquals(0.9f, out[0])
        m.read(130, out); assertEquals(0.2f, out[0])
        m.read(250, out); assertEquals(0f, out[0])
        m.clear(); m.read(400, out); assertEquals(0f, out[0])
    }
}
