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
import org.junit.Test

class ModelNameTest {
    @Test fun claudeIds() {
        assertEquals("Sonnet 5.5", modelName("claude-sonnet-5-5"))
        assertEquals("Sonnet 5.5", modelName("anthropic/claude-sonnet-5-5"))
        assertEquals("Opus 4.1", modelName("claude-opus-4-1-20250805"))
        assertEquals("Sonnet 5.5", modelName("claude-sonnet-5-5[1m]"))
    }
    @Test fun tieredGemini() {
        assertEquals("Hydrogen 4", modelName("gemini-4-hydrogen-tiered-high"))
        assertEquals("Hydrogen 4", modelName("google/gemini-4-hydrogen-tiered"))
        assertEquals("2.5 Pro", modelName("gemini-2.5-pro"))
        assertEquals("2.5 Pro", modelName("Gemini 2.5 Pro"))
        assertEquals("Sonnet 4.5", modelName("Claude Sonnet 4.5"))
    }
    @Test fun agyIds() {
        assertEquals("Helium High", modelName("gemini-helium-high"))
        assertEquals("Helium Xhigh", modelName("gemini-helium-xhigh"))
        assertEquals("4 Neon High", modelName("gemini-4-neon-high"))
        assertEquals("4 Carbon Medium", modelName("gemini-4-carbon-medium"))
        assertEquals("Pro Orchestrator Neon", modelName("gemini-pro-orchestrator-neon"))
        assertEquals("Opus 5.5 High", modelName("claude-opus-5-5-high"))
        assertEquals("Sonnet 5.5 Low", modelName("claude-sonnet-5-5-low"))
    }
    @Test fun otherIds() {
        assertEquals("gpt-5", modelName("openai/gpt-5"))
        assertEquals("qwen3:8b", modelName("qwen3:8b"))
    }
}
