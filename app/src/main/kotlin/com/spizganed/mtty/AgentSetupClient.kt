package com.spizganed.mtty

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** An agent (harness) that a person can install or remove. [busy] is "install" or "remove" while a job runs; [line] is its last output line. */
/** [login]: mttyd has a sign-in page for the agent (a device code: AgentSignInCard). */
data class Agent(val id: String, val name: String, val about: String, val installed: Boolean, val busy: String?, val line: String, val error: String?, val log: List<String> = emptyList(), val caps: Caps? = null, val login: Boolean = false)

/**
 * A step of an agent sign-in: [kind] is wait, link, done, error or none. [code] is null when the agent shows only a link.
 * [input] "code": the agent waits for a code that the page shows (Antigravity).
 */
data class AgentLogin(val id: String, val kind: String, val url: String?, val code: String?, val text: String?, val input: String? = null)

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
 * The agents (installed or not) and the update of the Linux system. The screens call these functions. mttyd answers with
 * "agents" and "system", which [handle] reads.
 */
class AgentSetupClient(private val mttyd: Mttyd) {
    val agents = MutableStateFlow<List<Agent>>(emptyList())
    val system = MutableStateFlow(SystemUpdate())
    val agyUsage = MutableStateFlow<AgyUsage?>(null)
    val agyLoading = MutableStateFlow(false)
    /** The step of the agent sign-in that runs now (null before the first answer). */
    val login = MutableStateFlow<AgentLogin?>(null)

    fun startLogin(id: String) { login.value = null; mttyd.send("agent-login-start", "id" to id) }
    fun refreshLogin(id: String) = mttyd.send("agent-login-state", "id" to id)
    fun cancelLogin() = mttyd.send("agent-login-cancel")
    fun sendLoginCode(code: String) = mttyd.send("agent-login-text", "text" to code)

    /** Asks mttyd to read the quotas of Antigravity. It takes up to a minute: [agyLoading] is true until the answer. */
    fun checkAgyUsage() { agyLoading.value = true; mttyd.send("agy-usage") }

    fun refreshAgents() = mttyd.send("agents")
    fun refreshSystem() = mttyd.send("system")
    fun install(id: String) = mttyd.send("agent-install", "id" to id)
    fun remove(id: String) = mttyd.send("agent-remove", "id" to id)

    /** Updates the Linux system, then each installed agent. Progress comes as "system". */
    fun updateAll() = mttyd.send("system-update")

    /** Reads a message of mttyd. True when this client owns it. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "system" -> system.value = SystemUpdate(
                m.getBoolean("running"), m.optString("line"), m.text("error"), m.optInt("step"), m.optInt("steps"),
                m.optJSONArray("log")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(),
            )
            "agent-login" -> login.value = AgentLogin(m.getString("id"), m.getString("kind"), m.text("url"), m.text("code"), m.text("text"), m.text("input"))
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
                        o.optJSONArray("log")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(), Caps.from(o.optJSONObject("caps")), o.optBoolean("login"))
                }
            }
            else -> return false
        }
        return true
    }
}
