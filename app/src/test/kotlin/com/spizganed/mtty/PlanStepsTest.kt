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

/** TodoWrite (Claude Code, OpenCode, and the checklists that mttyd maps from Codex and the ACP agents) is a checklist card. */
class PlanStepsTest {
    private fun tool(name: String, todos: String?) = ChatItem.Tool("t", name, todos?.let { mapOf("todos" to it) } ?: emptyMap())

    @Test fun todoWriteGivesTheSteps() = assertEquals(
        listOf(PlanStep("Read", "completed"), PlanStep("Write", "in_progress")),
        planSteps(tool("TodoWrite", """[{"content":"Read","status":"completed","activeForm":"Reading"},{"content":"Write","status":"in_progress"},{"content":""}]""")),
    )

    @Test fun otherToolsAndBadInputAreNoPlan() {
        assertNull(planSteps(tool("Bash", "[]")))
        assertNull(planSteps(tool("TodoWrite", null)))
        assertNull(planSteps(tool("TodoWrite", "not json")))
    }
}
