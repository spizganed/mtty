package com.spizganed.mtty.daemon

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** One group of the tools that agents get ("alerts", "clipboard"). */
data class AgentToolGroup(val id: String, val on: Boolean)

/** [prompt]: what an agent is told now, [chars] long. */
data class AgentToolsState(val groups: List<AgentToolGroup>, val prompt: String, val chars: Int)

class AgentToolsClient(private val mttyd: Mttyd) {
    /** Null until mttyd answers. */
    val state = MutableStateFlow<AgentToolsState?>(null)

    fun ask() { mttyd.send("agent-tools") }

    /** The switch shows [on] at once. The question after the change brings it back when mttyd says no. */
    fun turn(id: String, on: Boolean) {
        if (!mttyd.send("agent-tools-set", "id" to id, "on" to on)) return
        state.value = state.value?.let { s -> s.copy(groups = s.groups.map { if (it.id == id) it.copy(on = on) else it }) }
        ask()
    }

    fun handle(type: String, m: JSONObject): Boolean {
        if (type != "agent-tools") return false
        val groups = m.getJSONArray("groups")
        val prompt = m.optString("prompt")
        state.value = AgentToolsState(
            List(groups.length()) { i -> groups.getJSONObject(i).let { AgentToolGroup(it.getString("id"), it.getBoolean("on")) } },
            prompt, m.optInt("promptChars", prompt.length),
        )
        return true
    }
}
