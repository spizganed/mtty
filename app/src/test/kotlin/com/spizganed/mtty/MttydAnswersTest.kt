package com.spizganed.mtty

import com.spizganed.mtty.daemon.Mttyd
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** A new mttyd counts its requests from 1 again: an answer goes only to the link that asked. */
class MttydAnswersTest {
    private class Link : WebSocket {
        val got = ArrayList<JSONObject>()
        override fun send(text: String) = got.add(JSONObject(text))
        override fun send(bytes: ByteString) = false
        override fun close(code: Int, reason: String?) = true
        override fun cancel() {}
        override fun queueSize() = 0L
        override fun request() = Request.Builder().url("http://x/").build()
    }

    private val old = Link()
    private val new = Link()
    private val mttyd = Mttyd("ws://127.0.0.1:1")
    private fun ask(text: String) = JSONObject().put("req", 1).put("text", text).put("cmd", text)

    @Test fun anAnswerGoesToTheLinkThatAsked() {
        // The answer to the first question comes after the second one was asked over the new link.
        mttyd.onApi = { _, text, _, _ -> if (text == "weather") mttyd.api(ask("delete"), new); JSONObject().put("text", "yes to $text") }
        mttyd.onServices = { cmd, _, _, _, _ -> JSONObject().put("text", cmd) }
        mttyd.api(ask("weather"), old)
        mttyd.svc(ask("list"), old)
        assertEquals(listOf("yes to weather", "list"), old.got.map { it.getString("text") })
        assertEquals(listOf("yes to delete"), new.got.map { it.getString("text") })
    }

    /** mttyd sends null for what the page left out: a new server has no id, not the id "null". */
    @Test fun theFormOfAServerComesWithNoId() {
        mttyd.onServices = { _, id, _, _, entry -> JSONObject().put("text", "$id ${entry?.optString("port")}") }
        mttyd.svc(ask("save").put("id", JSONObject.NULL).put("entry", JSONObject().put("port", "8002")), old)
        mttyd.svc(ask("details").put("id", "a").put("entry", JSONObject.NULL), old)
        assertEquals(listOf("null 8002", "a null"), old.got.map { it.getString("text") })
    }

    @Test fun theCommandsOfALinkEndWithIt() {
        val outs = ArrayList<(JSONObject) -> Unit>()
        val stopped = ArrayList<String>()
        mttyd.onRun = { m, out, stop -> outs += out; stop { stopped += m.getString("text") } }
        mttyd.run(ask("one"), old)
        mttyd.run(ask("two"), new)
        mttyd.stopRuns(old)
        assertEquals(listOf("one"), stopped)
        outs[0](JSONObject().put("done", true)) // the killed one says its end late
        mttyd.run(JSONObject().put("req", 1).put("cancel", true), new)
        assertEquals(listOf("one", "two"), stopped)
        assertEquals(1 to 0, old.got.size to new.got.size)
    }

    @Test fun aCommandThatWaitedDoesNotStartForNobody() {
        val ran = ArrayList<String>()
        val stopped = ArrayList<String>()
        mttyd.onRun = { m, _, stop -> ran += m.getString("text"); if (m.getString("text") == "late") mttyd.stopRuns(new); stop { stopped += m.getString("text") } }
        mttyd.stopRuns(old)
        mttyd.run(ask("on a dead link"), old)
        mttyd.run(JSONObject().put("req", 7).put("cancel", true), new)
        mttyd.run(ask("cancelled").put("req", 7), new)
        assertEquals(emptyList<String>(), ran)
        mttyd.run(ask("late"), new) // the link goes while the command starts
        assertEquals(listOf("late"), stopped)
    }
}
