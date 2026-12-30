package com.spizganed.mtty
import com.spizganed.mtty.ui.settings.*

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SelfCheckTest {
    @Test fun aPartWithNoAnswerFailsOnlyWhenTheTimeIsOver() {
        assertEquals(null, partLine("Engine", null, false, "good", "bad", ENGINE).ok)
        assertEquals(CheckLine("Engine", false, "bad", ENGINE), partLine("Engine", null, true, "good", "bad", ENGINE))
        assertEquals(CheckLine("Engine", true, "good"), partLine("Engine", JSONObject("""{"ok":true}"""), false, "good", "bad", ENGINE))
    }

    @Test fun anAgentSaysWhatToDo() {
        assertEquals(true, agentLine("Codex", JSONObject("""{"version":"1.2","signedIn":true}""")).ok)
        // Not signed in is said, and is no issue.
        assertEquals(CheckLine("Codex", true, "1.2 · not signed in", "Agents", quiet = true), agentLine("Codex", JSONObject("""{"version":"1.2","signedIn":false}""")))
        assertEquals(true, agentLine("OpenCode", JSONObject("""{"version":"1.2","signedIn":false}"""), free = true).ok)
        // mtty cannot tell for every agent: that is no problem.
        assertEquals(true, agentLine("Hermes", JSONObject("""{"version":"1.2","signedIn":null}""")).ok)
        assertEquals("Agents", agentLine("Codex", JSONObject("""{"version":null,"signedIn":null}""")).fix)
    }

    @Test fun theReportNamesEachProblem() {
        val r = checkReport("3.2.0", "17", listOf(CheckLine("Engine", true, "It answers"), CheckLine("Battery", false, "Limited", "Permissions")))
        assertEquals("mtty 3.2.0, Android 17\nok  Engine: It answers\nPROBLEM  Battery: Limited", r)
        assertFalse(r.contains("Permissions"))
    }

    @Test fun thePickedModelsComeFirst() {
        assertEquals(listOf("mine", "a-1", "a-2"), shownModels(listOf("a-1", "b", "a-2", "mine"), listOf("mine"), "a-"))
        assertEquals(31, shownModels((1..99).map { "m$it" }, listOf("x"), "").size)
    }
}
