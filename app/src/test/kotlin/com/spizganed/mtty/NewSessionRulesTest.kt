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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewSessionRulesTest {
    private fun models(vararg ids: String, efforts: List<String> = emptyList(), ready: Boolean = true) =
        Models(ids.map { Model(it, it) }, efforts, ready)

    @Test fun onlyClaudeModelsTakeEffort() {
        assertTrue(takesEffort(null))
        assertTrue(takesEffort("claude-opus-4-1"))
        assertTrue(takesEffort("sonnet"))
        assertFalse(takesEffort("glm-4.6"))
    }

    @Test fun sourceLabelNamesWhereTheModelRuns() {
        val m = Model("x", "X", group = "Go plan")
        assertEquals("Claude", sourceLabel("claude", m))
        assertEquals("Go plan", sourceLabel("opencode", m))
        assertEquals("OpenCode", sourceLabel("opencode", Model("y", "Y")))
    }

    @Test fun realHarnessPicksTheSourceWithTheModelAndALogin() {
        val all = mapOf(
            "claude" to models("glm-5", ready = false),
            "openrouter" to models("glm-5", ready = true),
        )
        assertEquals("openrouter", realHarness("claude", "glm-5", all))
        assertEquals("claude", realHarness("claude", "unknown", all))
        assertEquals("opencode", realHarness("opencode", null, all))
    }

    @Test fun effortsFollowTheHarnessAndTheModel() {
        val all = mapOf(
            "claude" to models("claude-opus-4-1", efforts = listOf("low", "high")),
            "pi" to models("a", efforts = listOf("minimal")),
        )
        assertEquals(listOf("low", "high"), effortsFor("claude", "claude-opus-4-1", all))
        assertEquals(listOf("low", "high"), effortsFor("claude_2", null, all))
        assertEquals(emptyList<String>(), effortsFor("claude", "glm-5", all))
        assertEquals(listOf("minimal"), effortsFor("pi", "a", all))
        assertEquals(listOf("high", "low"), effortsFor("grok", "grok-4.7", all + ("grok" to models("grok-4.7", efforts = listOf("high", "low")))))
        val agy = Models(
            listOf(
                Model("gemini-4-neon", "Gemini 4 Neon", efforts = listOf("low", "medium", "high", "xhigh"), hasEfforts = true),
                Model("gemini-pro-orchestrator-neon", "Orchestrator (Neon)", efforts = emptyList(), hasEfforts = true),
            ),
            listOf("low", "medium", "high", "xhigh"),
            true,
        )
        assertEquals(listOf("low", "medium", "high", "xhigh"), effortsFor("antigravity", "gemini-4-neon", mapOf("antigravity" to agy)))
        assertEquals(emptyList<String>(), effortsFor("antigravity", "gemini-pro-orchestrator-neon", mapOf("antigravity" to agy)))
    }

    @Test fun sessionEffortsFollowTheCaps() {
        val all = mapOf(
            "claude" to models("claude-opus-4-1", efforts = listOf("low", "high")),
            "codex" to Models(listOf(Model("gpt-5", "gpt-5", efforts = listOf("minimal"))), listOf("low"), true),
            "hermes" to models("x", efforts = listOf("low")),
        )
        val on = Caps(setOf("effort"))
        val off = Caps(emptySet())
        assertEquals(listOf("low", "high"), sessionEfforts("claude_2", on, "claude-opus-4-1", all))
        assertEquals(emptyList<String>(), sessionEfforts("claude", off, "claude-opus-4-1", all))
        assertEquals(listOf("minimal"), sessionEfforts("codex", on, "gpt-5", all))
        assertEquals(emptyList<String>(), sessionEfforts("hermes", off, "x", all))
        assertEquals(emptyList<String>(), sessionEfforts(null, on, null, all))
    }

    @Test fun newChatListsNoSecondDefault() {
        val m = mapOf("opencode" to models("a", efforts = listOf("default", "none", "low")))
        org.junit.Assert.assertEquals(listOf("none", "low"), newChatEfforts("opencode", "a", m))
        org.junit.Assert.assertEquals(listOf("default", "none", "low"), effortsFor("opencode", "a", m))
    }

    @Test fun modelNameComesFromTheList() {
        val list = listOf(Model("gpt-6-luna", "GPT-6-Luna"), Model("DeepSeek-V4.1-Flash", "DeepSeek V4.1 Flash"), Model("opencode/deepseek-v4.1-flash-free", "DeepSeek V4.1 Flash Free"))
        org.junit.Assert.assertEquals("GPT-6-Luna", modelShownName("gpt-6-luna", list))
        org.junit.Assert.assertEquals("DeepSeek V4.1 Flash", modelShownName("custom:DeepSeek-V4.1-Flash", list))
        org.junit.Assert.assertEquals("DeepSeek V4.1 Flash Free", modelShownName("deepseek-v4.1-flash-free", list))
        org.junit.Assert.assertNull(modelShownName("other", list))
        org.junit.Assert.assertNull(modelShownName("gpt-6-luna", null))
    }
}
