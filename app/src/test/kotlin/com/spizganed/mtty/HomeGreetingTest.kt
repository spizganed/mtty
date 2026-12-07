package com.spizganed.mtty
import com.spizganed.mtty.ui.glass.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class HomeGreetingTest {
    @Test fun poolsHaveTheSpecSizes() {
        assertEquals(listOf(20, 20, 20, 20, 15, 15), listOf(GREET_MORNING, GREET_AFTERNOON, GREET_EVENING, GREET_NIGHT, GREET_ANYTIME, GREET_RARE).map { it.distinct().size })
    }

    @Test fun eachHourPicksFromItsPoolOrAnytimeOrRare() {
        val pools = mapOf(3 to GREET_NIGHT, 5 to GREET_MORNING, 11 to GREET_MORNING, 12 to GREET_AFTERNOON, 17 to GREET_AFTERNOON, 18 to GREET_EVENING, 22 to GREET_EVENING, 23 to GREET_NIGHT)
        val r = Random(7)
        for ((hour, pool) in pools) repeat(200) {
            val g = homeGreeting(hour, r)
            assertTrue("$hour: $g", g in pool || g in GREET_ANYTIME || g in GREET_RARE)
        }
    }

    @Test fun rareGreetingsAreAboutFivePercent() {
        val r = Random(42)
        val rare = (1..20_000).count { homeGreeting(9, r) in GREET_RARE }
        assertTrue("$rare", rare in 800..1200)
    }
}
