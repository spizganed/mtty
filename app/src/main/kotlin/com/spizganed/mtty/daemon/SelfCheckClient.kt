package com.spizganed.mtty.daemon

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** The daemon half of "Check mtty" (`self-check`): the parts that answered, by part name; an agent is "agent:<id>". */
class SelfCheckClient(private val mttyd: Mttyd) {
    val parts = MutableStateFlow<Map<String, JSONObject>>(emptyMap())

    fun run() { parts.value = emptyMap(); mttyd.send("self-check") }

    fun handle(type: String, m: JSONObject): Boolean {
        if (type != "self-check") return false
        val part = m.optString("part")
        parts.value = parts.value + ((if (part == "agent") "agent:${m.optString("id")}" else part) to m)
        return true
    }
}
