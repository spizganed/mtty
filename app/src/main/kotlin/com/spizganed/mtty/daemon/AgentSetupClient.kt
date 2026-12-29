package com.spizganed.mtty.daemon
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** An agent (harness) that a person can install or remove. [busy] is "install" or "remove" while a job runs; [line] is its last output line. */
/** [login]: mttyd has a sign-in page for the agent (a device code: AgentSignInCard). */
/** [key]: the env var of the API key of an agent with no sign-in (DeepSeek Harness), [hasKey]: it is set. [signedIn] is null when mttyd cannot tell. */
data class Agent(val id: String, val name: String, val about: String, val installed: Boolean, val busy: String?, val line: String, val error: String?, val log: List<String> = emptyList(), val caps: Caps? = null, val login: Boolean = false, val key: String? = null, val hasKey: Boolean = false, val signedIn: Boolean? = null, val modes: List<AgentMode> = emptyList())

/**
 * What mttyd knows about an installed agent or module, for Settings, Agents and Developer Tools. [version] and [latest] are null when unknown;
 * [update] is true when [latest] is higher. [signedIn] is null when mttyd cannot tell. [bytes] is the size on disk.
 */
data class ToolInfo(val id: String, val module: Boolean, val version: String?, val latest: String?, val update: Boolean, val signedIn: Boolean?, val bytes: Long)

/**
 * A step of an agent sign-in: [kind] is wait, choice, text, link, done, error or none. A choice has [title], [options] and
 * [selected]; a text has [title] and [secret] (a key). [code] is null when the agent shows only a link. [input] "code": the agent
 * waits for a code that the page shows.
 */
data class AgentLogin(
    val id: String, val kind: String, val url: String?, val code: String?, val text: String?, val input: String? = null,
    val title: String? = null, val options: List<String> = emptyList(), val selected: Int = 0, val secret: Boolean = false,
    /** A text prompt with a default: an empty answer keeps it. */
    val optional: Boolean = false,
)

/** One limit of a model group of Antigravity: [pct] is what remains; [note] is the reset time or "Not used yet". */
data class AgyLimit(val label: String, val pct: Double?, val note: String)
data class AgyGroup(val name: String, val limits: List<AgyLimit>)

/** The answer of `/usage` in agy: [error] is set when it could not read the panel ("Sign in first"). */
data class AgyUsage(val account: String, val groups: List<AgyGroup>, val error: String?)

/** Antigravity Orchestrator planner and executor models in ~/.gemini/antigravity-cli/settings.json. */
data class AgyOrchestrator(val planner: String, val executor: String, val planners: List<String>, val executors: List<String>)

/** One agent on the MCP & Skills page. [url], [sse]: the web servers it takes. [error]: its settings do not read, or the last change failed. */
data class HubAgent(val id: String, val url: Boolean, val sse: Boolean, val error: String?)

/** What an agent has of a server or skill: on, off, other (another one with this name), shared (from the folder of another agent), no (it cannot take it: [why]) or error. */
data class HubTick(val state: String, val why: String)

/** A server with its settings, and the agents that have it. The same name with other settings is a server of its own; [of] tells them apart. */
data class HubServer(val server: McpServer, val of: String, val ticks: Map<String, HubTick>)
data class HubSkill(val skill: SkillInfo, val ticks: Map<String, HubTick>)

/** The servers and skills of all agents (mttyd `hub`). [at]: the [HubServer.of] or the path after the last change, which can move it. */
data class AgentHub(val agents: List<HubAgent>, val servers: List<HubServer>, val skills: List<HubSkill>, val ok: Boolean, val error: String?, val at: String?)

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
    /** Counts the lists that came: a new one can be equal to the last. */
    val agentLists = MutableStateFlow(0)
    val system = MutableStateFlow(SystemUpdate())
    val agyUsage = MutableStateFlow<AgyUsage?>(null)
    val agyLoading = MutableStateFlow(false)
    val agyOrchestrator = MutableStateFlow<AgyOrchestrator?>(null)
    /** The step of the agent sign-in that runs now (null before the first answer). */
    val login = MutableStateFlow<AgentLogin?>(null)
    /** The answers of `tools-info`, by agent or module id. An id that is not in the map has no answer yet. */
    val tools = MutableStateFlow<Map<String, ToolInfo>>(emptyMap())

    /** [target] and [action]: the service of OpenCode, and "login" or "logout". */
    fun startLogin(id: String, target: String? = null, action: String? = null) {
        login.value = null
        mttyd.send("agent-login-start", "id" to id, *listOfNotNull(target?.let { "target" to it }, action?.let { "action" to it }).toTypedArray())
    }
    /** The answer to [saveKey]: null while it waits, else (ok, error). */
    val keyResult = MutableStateFlow<Pair<Boolean, String?>?>(null)
    /** Saves the API key of an agent with no sign-in (mttyd `agent-key`). */
    fun saveKey(id: String, key: String) { keyResult.value = null; mttyd.send("agent-key", "id" to id, "key" to key) }

    /** Asks mttyd to read the quotas of Antigravity via `agy -p /usage`. [agyLoading] is true until the answer. */
    fun checkAgyUsage() { agyLoading.value = true; mttyd.send("agy-usage") }
    /** Reads the Antigravity Orchestrator planner/executor models from settings.json. */
    fun loadAgyOrchestrator() = mttyd.send("agy-orchestrator")
    /** Saves the Antigravity Orchestrator planner and/or executor model to settings.json. */
    fun setAgyOrchestrator(planner: String? = null, executor: String? = null) = mttyd.send(
        "agy-orchestrator-set",
        *listOfNotNull(planner?.let { "planner" to it }, executor?.let { "executor" to it }).toTypedArray(),
    )

    val hub = MutableStateFlow<AgentHub?>(null)
    /** Counts the answers: a new one can be equal to the last. */
    val hubAnswers = MutableStateFlow(0)
    /** Asks for the servers and skills of all agents, or changes one: mttyd-go `handleHub`. */
    fun hub(action: String = "list", vararg fields: Pair<String, Any?>) = mttyd.send("hub", "action" to action, *fields)

    fun refreshAgents() = mttyd.send("agents")
    /** Asks for the version, update, sign-in and size of every installed agent and module. [fresh] asks mttyd to look again. */
    fun refreshTools(fresh: Boolean = false) = mttyd.send("tools-info", "fresh" to fresh)
    fun refreshSystem() = mttyd.send("system")
    fun install(id: String) = mttyd.send("agent-install", "id" to id)
    fun remove(id: String) = mttyd.send("agent-remove", "id" to id)

    /** The packages of Ubuntu with an update: null before the first answer. The second value is an error. */
    val packages = MutableStateFlow<Pair<List<String>, String?>?>(null)
    /** Asks for [packages]. [refresh] loads the package lists first. */
    fun checkPackages(refresh: Boolean) { packages.value = null; mttyd.send("system-check", "refresh" to refresh) }
    /** Updates the packages of Ubuntu, or each installed agent. Progress comes as "system". */
    fun updatePackages() = mttyd.send("system-update", "what" to "packages")
    fun updateAgents() = mttyd.send("system-update", "what" to "agents")

    /** Reads a message of mttyd. True when this client owns it. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "system" -> system.value = SystemUpdate(
                m.getBoolean("running"), m.optString("line"), m.text("error"), m.optInt("step"), m.optInt("steps"),
                m.optJSONArray("log")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(),
            )
            "system-packages" -> packages.value = m.getJSONArray("list").let { a -> List(a.length()) { a.getString(it) } } to m.text("error")
            "agent-login" -> login.value = AgentLogin(
                m.getString("id"), m.getString("kind"), m.text("url"), m.text("code"), m.text("text"), m.text("input"),
                m.text("title"), m.optJSONArray("options")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(), m.optInt("selected"), m.optBoolean("secret"),
                m.optBoolean("optional"),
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
            "agy-orchestrator" -> {
                fun list(k: String) = m.optJSONArray(k)?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
                agyOrchestrator.value = AgyOrchestrator(
                    m.optString("planner"), m.optString("executor"), list("planners"), list("executors"),
                )
            }
            "tools-info" -> {
                val id = m.getString("id")
                tools.value = tools.value + (id to ToolInfo(
                    id, m.optString("kind") == "module", m.text("version"), m.text("latest"), m.optBoolean("update"),
                    if (m.isNull("signedIn")) null else m.optBoolean("signedIn"), m.optLong("bytes"),
                ))
            }
            "hub" -> {
                fun <T> list(o: JSONObject, k: String, of: (JSONObject) -> T) = o.optJSONArray(k)?.let { a -> List(a.length()) { of(a.getJSONObject(it)) } }.orEmpty()
                fun strs(o: JSONObject, k: String) = o.optJSONArray(k)?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
                fun ticks(o: JSONObject) = o.getJSONObject("agents").let { a -> a.keys().asSequence().associateWith { id -> a.getJSONObject(id).let { HubTick(it.getString("state"), it.optString("why")) } } }
                hub.value = AgentHub(
                    list(m, "agents") { HubAgent(it.getString("id"), it.optBoolean("url"), it.optBoolean("sse"), it.text("error")) },
                    list(m, "servers") { o ->
                        HubServer(
                            McpServer(o.getString("name"), o.optString("transport", "stdio"), o.optBoolean("enabled"), false, o.text("command"), strs(o, "args"), o.text("url"), strs(o, "env"), strs(o, "headers")),
                            o.getString("of"), ticks(o),
                        )
                    },
                    list(m, "skills") { o -> HubSkill(SkillInfo(o.getString("name"), o.optString("description"), o.getString("path"), o.text("group"), o.optBoolean("commandOnly"), o.optLong("modified")), ticks(o)) },
                    m.optBoolean("ok"), m.text("error"), m.text("at") ?: hub.value?.at,
                )
                hubAnswers.value++
            }
            "agent-key" -> keyResult.value = m.optBoolean("ok") to m.text("error")
            "agents" -> {
                val list = m.getJSONArray("list")
                agents.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    Agent(o.getString("id"), o.getString("name"), o.getString("about"), o.getBoolean("installed"), o.text("busy"), o.optString("line"), o.text("error"),
                        o.optJSONArray("log")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(), Caps.from(o.optJSONObject("caps")), o.optBoolean("login"), o.text("key"), o.optBoolean("hasKey"),
                        if (o.isNull("signedIn")) null else o.optBoolean("signedIn"), modes = AgentMode.list(o.optJSONArray("modes")))
                }
                agentLists.value++
            }
            else -> return false
        }
        return true
    }
}
