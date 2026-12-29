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
import org.junit.Test

class NewSessionRulesTest {
    private fun models(vararg ids: String, efforts: List<String>? = null, ready: Boolean = true) =
        Models(ids.map { Model(it, it, efforts = efforts.orEmpty(), hasEfforts = efforts != null) }, emptyList(), ready)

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

    @Test fun effortsAreThoseOfTheModel() {
        val all = mapOf(
            "claude" to Models(
                listOf(Model("claude-opus-5-5", "Opus 5.5", efforts = listOf("low", "turbo"), hasEfforts = true), Model("claude-haiku-5-5", "Haiku 5.5", hasEfforts = true)),
                listOf("low"), true,
            ),
            "openrouter" to models("glm-5"),
            "opencode" to models("mine/x", efforts = listOf("high", "low")),
        )
        assertEquals(listOf("low", "turbo"), effortsFor("claude", "claude-opus-5-5", all))
        assertEquals(listOf("low", "turbo"), effortsFor("claude_2", "claude-opus-5-5[1m]", all))
        assertEquals(listOf("high", "low"), effortsFor("opencode", "mine/x", all))
        // The model in the settings of the agent.
        assertEquals(listOf("low"), effortsFor("claude", null, all))
        // No levels, not told, not in the list, no list.
        assertEquals(emptyList<String>(), effortsFor("claude", "claude-haiku-5-5-20260901", all))
        assertEquals(emptyList<String>(), effortsFor("openrouter", "glm-5", all))
        assertEquals(emptyList<String>(), effortsFor("claude", "claude-new", all))
        assertEquals(emptyList<String>(), effortsFor("codex", "gpt-5", all))
    }

    @Test fun sessionEffortsFollowTheCapsAndTheSession() {
        val all = mapOf("claude" to models("claude-opus-4-1", efforts = listOf("low", "high")), "pi" to models("p/x", efforts = listOf("minimal")))
        val on = Caps(setOf("effort"))
        val off = Caps(emptySet())
        assertEquals(listOf("low", "high"), sessionEfforts("claude_2", on, "claude-opus-4-1", all))
        assertEquals(emptyList<String>(), sessionEfforts("claude", off, "claude-opus-4-1", all))
        assertEquals(listOf("minimal"), sessionEfforts("pi", on, "p/x", all))
        assertEquals(listOf("turbo"), sessionEfforts("pi", on, "p/x", all, listOf("turbo")))
        assertEquals(emptyList<String>(), sessionEfforts("pi", on, "p/x", all, emptyList()))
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

    /** Each agent starts in its own last pick. Bypass of Claude Code stands for the full access of the others, where they have one. */
    @Test fun aNewChatStartsInAModeOfItsAgent() {
        val hermes = listOf(AgentMode("default", "Default", "ask"), AgentMode("yolo", "YOLO", "full"))
        val open = listOf(AgentMode("build", "Build", ""), AgentMode("plan", "Plan", "plan"))
        assertEquals("yolo", startMode("hermes", hermes, null, "bypassPermissions"))
        assertEquals("default", startMode("hermes", hermes, "default", "bypassPermissions"))
        assertEquals(null, startMode("hermes", hermes, "gone", "auto"))
        assertEquals(null, startMode("opencode", open, null, "bypassPermissions"))
        assertEquals("plan", startMode("opencode", open, "plan", "auto"))
        assertEquals("bypassPermissions", startMode("claude", emptyList(), null, "bypassPermissions"))
    }
}
