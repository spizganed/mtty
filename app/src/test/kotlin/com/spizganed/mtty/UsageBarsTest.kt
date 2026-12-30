package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cache bar stays in 0 to 100 %, also with an old clock (finding T-17 of the wipe test). */
class UsageBarsTest {
    @Test fun cacheBarNeverPasses100() {
        val u = Usage.EMPTY.copy(model = "m", cache = Cache("5m", expiresAt = 1_000 + 564, hitRatio = null, coldTokens = null))
        assertEquals(100f, usageBars(u, now = 1_000).first { it.key == "cache" }.percent)
        assertEquals(50f, usageBars(u, now = 1_000 + 414).first { it.key == "cache" }.percent)
    }

    /** The pace mark is the part of the window that is over: 1 h of 5 h is 20 %. */
    @Test fun paceIsThePartOfTheWindowThatIsOver() {
        val u = Usage.EMPTY.copy(model = "m", fiveHour = Limit(30f, resetsAt = 1_000 + 4 * 3600))
        assertEquals(20f, usageBars(u, now = 1_000).first { it.key == "5h" }.pace!!, 0.01f)
    }

    @Test fun forecastOfALimit() {
        // 1 hour of 5 over, 30 % used: 100 % after 3 h 20 min, before the reset in 4 h.
        assertEquals(1_000L + 3600 + 8400, runsOutAt(30f, 1_000L + 3600 + 4 * 3600, 5 * 3600L, 1_000L + 3600))
        // 10 % used after 1 hour: it lasts until the reset.
        assertEquals(null, runsOutAt(10f, 1_000L + 3600 + 4 * 3600, 5 * 3600L, 1_000L + 3600))
        // Too early to tell, and nothing used.
        assertEquals(null, runsOutAt(50f, 1_000L + 5 * 3600 - 60, 5 * 3600L, 1_000L))
        assertEquals(null, runsOutAt(0f, 1_000L + 4 * 3600, 5 * 3600L, 1_000L + 3600))
    }

    /** The even rate has words only when the use is ahead of it. */
    @Test fun paceHasWordsOnlyWhenAhead() {
        fun words(used: Float) = paceWords(usageBars(Usage.EMPTY.copy(model = "m", fiveHour = Limit(used, resetsAt = 1_000 + 4 * 3600)), now = 1_000).first { it.key == "5h" }, 1_000)
        assertEquals(null, words(10f))
        assertEquals(null, words(20f))
        assertTrue(words(30f)!!.startsWith("10% ahead of an even rate · runs out "))
    }

    @Test fun untouchedLimitWithNoResetIsNotUsedYet() {
        val u = Usage.EMPTY.copy(model = "m", windows = listOf(Window("Claude/GPT 5 hours", Limit(0f, resetsAt = 0L))))
        val bar = usageBars(u, now = 1_000).first { it.key == "w:Claude/GPT 5 hours" }
        assertEquals("Not used yet", bar.detail)
        assertEquals(null, bar.pace)
        assertEquals(null, bar.runsOut)
    }

    @Test fun contextIsWordsAndNoBar() {
        val u = Usage.EMPTY.copy(context = Context(30f, 300_000, 1_000_000))
        assertEquals("300k/1M", contextWords(u))
        assertEquals(null, contextWords(Usage.EMPTY))
        assertEquals(emptyList<String>(), usageBars(u, now = 1_000).map { it.key })
    }

    @Test fun onlyALimitNearItsEndShows() {
        val at = 1_000L + 3600
        val u = Usage.EMPTY.copy(model = "m", fiveHour = Limit(89f, at), sevenDay = Limit(95f, at))
        assertEquals("7d", highLimit(u, 1_000)?.key)
        assertEquals(null, highLimit(u, 1_000, setOf("7d")))
        assertEquals(null, highLimit(u, at + 1)) // its window is over
    }

    @Test fun effortsOfOneModelAreOneEntry() {
        fun t(n: Long) = UsageTotals(n, 0, 0, 0, 0.0, 1)
        assertEquals("gemini-4-neon" to "high", splitEffort("gemini-4-neon-high"))
        assertEquals("Gemini Neon" to "low", splitEffort("Gemini Neon (Low)"))
        assertEquals("claude-opus-5-6" to null, splitEffort("claude-opus-5-6"))
        val l = modelUse(mapOf("gemini-4-neon-high" to t(5), "gemini-4-neon-low" to t(3), "claude-opus-5-6" to t(6)))
        assertEquals(listOf("4 Neon" to 8L, "Opus 5.6" to 6L), l.map { it.name to it.total.fresh })
        assertEquals(listOf("low" to 3L, "high" to 5L), l[0].efforts)
        assertEquals(emptyList<Pair<String, Long>>(), l[1].efforts)
    }

    /** OpenCode knows no end of its cache: a share, no countdown, and never the question about a cold cache. */
    @Test fun aCacheWithNoClockShowsItsShare() {
        val u = Usage.EMPTY.copy(context = Context(50f, 500_000, 1_000_000), cache = Cache("", 0, 0.98, null))
        assertEquals("98%", usageBars(u, now = 1_000).first { it.key == "cache" }.let { it.value ?: "${it.percent.toInt()}%" })
        org.junit.Assert.assertNull(coldCacheTokens(u, 1_000))
    }
}
