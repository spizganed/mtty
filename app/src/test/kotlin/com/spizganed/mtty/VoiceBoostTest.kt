package com.spizganed.mtty

import com.spizganed.mtty.platform.DooshaStreamPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceBoostTest {
    @Test fun boostIsLinearThenSoft() {
        val pcm = shortArrayOf(0, 1000, -1000, 30000, -30000, Short.MIN_VALUE)
        DooshaStreamPlayer.boost(pcm, pcm.size, 2f)
        assertEquals(0, pcm[0].toInt())
        assertEquals(2000.0, pcm[1].toDouble(), 2.0)
        assertEquals(-2000.0, pcm[2].toDouble(), 2.0)
        // A loud sample bends under full scale and keeps its sign.
        assertTrue(pcm[3] in 26000..32767 && pcm[4] in -32767..-26000 && pcm[5] < 0)
    }
}
