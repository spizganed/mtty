package com.spizganed.mtty

import com.spizganed.mtty.platform.VoicePauses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePausesTest {
    private fun run(p: VoicePauses, pcm: ShortArray): List<Short> =
        pcm.toList().chunked(1_920).flatMap { c -> val n = p.feed(c.toShortArray(), c.size); p.out.take(n) }
    private fun ms(n: Int, v: Short) = ShortArray(n * 24) { v }

    @Test fun aLongPauseIsCutAndSpeechStays() {
        val p = VoicePauses(24_000)
        val out = run(p, ms(130, 0) + ms(500, 5_000) + ms(350, 0) + ms(500, 6_000) + ms(900, 0) + ms(300, 7_000) + ms(650, 0))
        assertEquals(500 * 24, out.count { it == 5_000.toShort() })
        assertEquals(500 * 24, out.count { it == 6_000.toShort() })
        assertEquals(300 * 24, out.count { it == 7_000.toShort() })
        assertEquals((130 + 350 + 420 + 280) * 24, out.count { it == 0.toShort() })
    }

    @Test fun theSoftStartOfAWordStays() {
        val soft = ShortArray(100 * 24) { (it % 90 + 1).toShort() }
        val out = run(VoicePauses(24_000), ms(200, 5_000) + ms(600, 0) + soft + ms(200, 5_000))
        assertTrue(out.joinToString(",").contains(soft.joinToString(",")))
    }

    @Test fun nothingOfTheLastTextComesInTheNext() {
        val p = VoicePauses(24_000)
        run(p, ms(200, 5_000) + ms(600, 1))
        p.next()
        assertEquals(0, run(p, ms(130, 0) + ms(100, 5_000)).count { it == 1.toShort() })
    }
}
