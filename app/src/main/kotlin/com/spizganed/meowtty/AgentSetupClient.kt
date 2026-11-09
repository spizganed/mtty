package com.spizganed.meowtty

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** An agent (harness) that a person can install or remove. [busy] is "install" or "remove" while a job runs; [line] is its last output line. */
data class Agent(val id: String, val name: String, val about: String, val installed: Boolean, val busy: String?, val line: String, val error: String?, val log: List<String> = emptyList())

/** The state of the "update everything" run. */
/** The update of the Linux system and the agents: [step] of [steps] done, and the last lines of its output. */
data class SystemUpdate(
    val running: Boolean = false, val line: String = "", val error: String? = null,
    val step: Int = 0, val steps: Int = 0, val log: List<String> = emptyList(),
)

/**
 * The agents (installed or not) and the update of the Linux system. The screens call these functions. agentd answers with
 * "agents" and "system", which [handle] reads.
 */
class AgentSetupClient(private val agentd: Agentd) {
    val agents = MutableStateFlow<List<Agent>>(emptyList())
    val system = MutableStateFlow(SystemUpdate())

    fun refreshAgents() = agentd.send("agents")
    fun refreshSystem() = agentd.send("system")
    fun install(id: String) = agentd.send("agent-install", "id" to id)
    fun remove(id: String) = agentd.send("agent-remove", "id" to id)

    /** Updates the Linux system, then each installed agent. Progress comes as "system". */
    fun updateAll() = agentd.send("system-update")

    /** Reads a message of agentd. True when this client owns it. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "system" -> system.value = SystemUpdate(
                m.getBoolean("running"), m.optString("line"), m.text("error"), m.optInt("step"), m.optInt("steps"),
                m.optJSONArray("log")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(),
            )
            "agents" -> {
                val list = m.getJSONArray("list")
                agents.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    Agent(o.getString("id"), o.getString("name"), o.getString("about"), o.getBoolean("installed"), o.text("busy"), o.optString("line"), o.text("error"),
                        o.optJSONArray("log")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty())
                }
            }
            else -> return false
        }
        return true
    }
}
