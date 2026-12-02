package com.spizganed.mtty

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrandsTest {
    @Test fun shortGemini4Names() {
        for (n in listOf("4 neon", "4 Carbon", "4 HYDROGEN", "4 argon", "Gemini 4 Neon")) assertEquals(n, "gemini", brandOfModel(n))
    }

    @Test fun knownModels() {
        assertEquals("claude", brandOfModel("claude-sonnet-4"))
        assertEquals("openai", brandOfModel("gpt-5"))
        assertEquals("deepseek", brandOfModel("DeepSeek V3"))
        assertEquals("meta", brandOfModel("meta/llama-4"))
    }

    @Test fun unknown() {
        assertNull(brandOfModel("4 neons of light x"))
        assertNull(brandOfModel("something else"))
    }
}
