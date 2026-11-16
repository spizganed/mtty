package com.spizganed.meowtty

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** An agent (harness) that a person can install or remove. [busy] is "install" or "remove" while a job runs; [line] is its last output line. */
data class Agent(val id: String, val name: String, val about: String, val installed: Boolean, val busy: String?, val line: String, val error: String?, val log: List<String> = emptyList(), val caps: Caps? = null)

/** One limit of a model group of Antigravity: [pct] is what remains; [note] is the reset time or "Quota available". */
data class AgyLimit(val label: String, val pct: Double?, val note: String)
data class AgyGroup(val name: String, val limits: List<AgyLimit>)

/** The answer of `/usage` in agy: [error] is set when it could not read the panel ("Sign in first"). */
data class AgyUsage(val account: String, val groups: List<AgyGroup>, val error: String?)

/** The state of the "update everything" run. */
/** The update of the Linux system and the agents: [step] of [steps] done, and the last lines of its output. */
data class SystemUpdate(
    val running: Boolean = false, val line: String = "", val error: String? = null,
    val step: Int = 0, val steps: Int = 0, val log: List<String> = emptyList(),
)

/**
 * The agents (installed or not) and the update of the Linux system. The screens call these functions. meowttyd answers with
 * "agents" and "system", which [handle] reads.
 */
class AgentSetupClient(private val meowttyd: Meowttyd) {
    val agents = MutableStateFlow<List<Agent>>(emptyList())
    val system = MutableStateFlow(SystemUpdate())
    val agyUsage = MutableStateFlow<AgyUsage?>(null)
    val agyLoading = MutableStateFlow(false)

    /** Asks meowttyd to read the quotas of Antigravity. It takes up to a minute: [agyLoading] is true until the answer. */
    fun checkAgyUsage() { agyLoading.value = true; meowttyd.send("agy-usage") }

    fun refreshAgents() = meowttyd.send("agents")
    fun refreshSystem() = meowttyd.send("system")
    fun install(id: String) = meowttyd.send("agent-install", "id" to id)
    fun remove(id: String) = meowttyd.send("agent-remove", "id" to id)

    /** Updates the Linux system, then each installed agent. Progress comes as "system". */
    fun updateAll() = meowttyd.send("system-update")

    /** Reads a message of meowttyd. True when this client owns it. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "system" -> system.value = SystemUpdate(
                m.getBoolean("running"), m.optString("line"), m.text("error"), m.optInt("step"), m.optInt("steps"),
                m.optJSONArray("log")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(),
            )
            "agy-usage" -> {
                agyLoading.value = false
                agyUsage.value = AgyUsage(
                    m.optString("account"),
                    m.optJSONArray("groups")?.let { g -> List(g.length()) { i ->
                        val o = g.getJSONObject(i); val l = o.getJSONArray("limits")
                        AgyGroup(o.getString("name"), List(l.length()) { j -> l.getJSONObject(j).let { AgyLimit(it.optString("label"), if (it.isNull("pct")) null else it.getDouble("pct"), it.optString("note")) } })
                    } }.orEmpty(),
                    if (m.optBoolean("ok")) null else m.optString("error", "Failed"),
                )
            }
            "agents" -> {
                val list = m.getJSONArray("list")
                agents.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    Agent(o.getString("id"), o.getString("name"), o.getString("about"), o.getBoolean("installed"), o.text("busy"), o.optString("line"), o.text("error"),
                        o.optJSONArray("log")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(), Caps.from(o.optJSONObject("caps")))
                }
            }
            else -> return false
        }
        return true
    }
}
