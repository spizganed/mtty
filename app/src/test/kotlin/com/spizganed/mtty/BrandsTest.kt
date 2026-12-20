package com.spizganed.mtty
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrandsTest {
    @Test fun shortGemini4Names() {
        for (n in listOf("gemini-4-neon-high", "gemini-helium-low", "gemini-pro-orchestrator", "Gemini 4 Neon")) assertEquals(n, "gemini", brandOfModel(n))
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
