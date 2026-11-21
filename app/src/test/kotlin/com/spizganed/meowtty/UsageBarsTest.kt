package com.spizganed.meowtty

import org.junit.Assert.assertEquals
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
}
