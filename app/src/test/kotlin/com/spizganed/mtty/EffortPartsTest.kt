package com.spizganed.mtty

import com.spizganed.mtty.ui.kit.effortParts
import org.junit.Assert.assertEquals
import org.junit.Test

class EffortPartsTest {
    @Test fun theRingHasAPartForEachLevelOfTheModel() {
        val five = listOf("low", "medium", "high", "xhigh", "max")
        assertEquals(2 to 5, effortParts("medium", five))
        assertEquals(5 to 5, effortParts("max", five))
        // DeepSeek: two levels and its own default, which is no level.
        assertEquals(1 to 2, effortParts("high", listOf("default", "high", "max")))
        assertEquals(2 to 2, effortParts("max", listOf("default", "high", "max")))
        assertEquals(0 to 3, effortParts("off", listOf("off", "low", "medium", "high")))
        // A level that the list does not name, and no list at all.
        assertEquals(1 to 2, effortParts("medium", listOf("low", "high")))
        assertEquals(3 to 5, effortParts("high", emptyList()))
        assertEquals(null, effortParts("default", five))
    }
}
