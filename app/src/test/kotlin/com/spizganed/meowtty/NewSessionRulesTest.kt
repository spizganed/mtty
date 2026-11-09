package com.spizganed.meowtty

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
        assertEquals("On this phone", sourceLabel("local", m))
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
        assertEquals(emptyList<String>(), effortsFor("local", "a", all))
    }
}
