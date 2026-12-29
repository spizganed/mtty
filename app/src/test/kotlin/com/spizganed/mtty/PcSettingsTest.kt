package com.spizganed.mtty

import com.spizganed.mtty.ui.settings.PcSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The question of a PC about a setting: one tap, one answer, for that question only. */
class PcSettingsTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    @After fun end() = scope.cancel()

    private val answers = ArrayList<JSONObject>()
    private val pc = PcSettings(scope) { answers += it }
    private fun ask(req: Int, set: String) = pc.take(JSONObject(mapOf("t" to "key-ask", "req" to req, "tag" to "tag$req", "what" to "pc-setting", "pc" to "Firefox\u202e on Linux", "set" to set)))
    private fun last() = answers.last().let { listOf<Any>(it.getInt("req"), it.getString("tag"), it.optBoolean("ok")) }

    @Test fun aQuestionWaitsAndIsAnsweredOnce() {
        ask(1, "guard")
        assertTrue(answers.single().getBoolean("wait"))
        val a = pc.asks.value.single()
        assertEquals("Firefox on Linux", a.pc)
        pc.allow(a); pc.allow(a); pc.refuse(a)
        assertEquals(2, answers.size)
        assertEquals(listOf<Any>(1, "tag1", true), last())
        ask(2, "checkpoints")
        pc.refuse(pc.asks.value.single())
        assertEquals(listOf<Any>(2, "tag2", false), last())
    }

    @Test fun aQuestionThatIsGoneTakesNoAnswer() {
        ask(1, "tool")
        val a = pc.asks.value.single()
        pc.take(JSONObject(mapOf("what" to "pc-gone", "gone" to 1, "tag" to "another")))
        assertEquals(1, pc.asks.value.size)
        pc.take(JSONObject(mapOf("what" to "pc-gone", "gone" to 1, "tag" to "tag1")))
        pc.allow(a)
        assertEquals(1, answers.size)
    }

    @Test fun anUnknownSettingIsRefused() {
        ask(1, "permissions")
        assertTrue(pc.asks.value.isEmpty())
        assertFalse(answers.single().getBoolean("ok"))
    }
}
