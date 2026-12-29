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

/** A Claude Code account: [harness] is "claude" for the main one and "claude_<id>" for the others. */
data class ClaudeAccount(val id: String, val harness: String, val name: String, val signedIn: Boolean)

/**
 * An account of another agent (mttyd accounts.go). One of each agent is [active]. [id] is "" for a key from the environment
 * (OpenCode), [signedIn] null when only the agent knows. [service]: the service of an OpenCode account.
 */
data class AgentAccount(val id: String, val name: String, val signedIn: Boolean?, val active: Boolean, val service: String = "", val serviceName: String = "")

/** The accounts that a chat or a new chat can move to: not the one in use, and not one that is signed out. */
fun switchTargets(list: List<AgentAccount>) = list.filter { !it.active && it.id.isNotEmpty() && it.signedIn != false }

/** The services of OpenCode, or the one agent, where there is more than one account to pick. */
fun pickableAccounts(list: List<AgentAccount>) =
    list.filter { it.id.isNotEmpty() }.groupBy { it.service }.values.filter { g -> g.size > 1 }.flatten()

/**
 * The accounts of the agents. The screens call these functions. mttyd answers with "claude-accounts", which [handle] reads.
 */
class AccountSetupClient(private val mttyd: Mttyd) {
    /** The Claude Code accounts. The first is the main one. */
    val claudeAccounts = MutableStateFlow<List<ClaudeAccount>>(emptyList())

    fun refreshClaude() = mttyd.send("claude-accounts")
    fun addClaude(name: String) = mttyd.send("claude-account-add", "name" to name)
    fun removeClaude(id: String) = mttyd.send("claude-account-remove", "id" to id)
    fun renameClaude(id: String, name: String) = mttyd.send("claude-account-rename", "id" to id, "name" to name)

    /** The accounts of the other agents, by agent. An agent is not in the map until mttyd answered. */
    val agentAccounts = MutableStateFlow<Map<String, List<AgentAccount>>>(emptyMap())

    fun refresh(agent: String) = mttyd.send("agent-accounts", "agent" to agent)
    fun add(agent: String, name: String) = mttyd.send("agent-account-add", "agent" to agent, "name" to name)
    fun rename(agent: String, a: AgentAccount, name: String) = mttyd.send("agent-account-rename", "agent" to agent, "id" to a.id, "name" to name)
    fun remove(agent: String, a: AgentAccount) = mttyd.send("agent-account-remove", "agent" to agent, "id" to a.id, "service" to a.service)
    fun use(agent: String, a: AgentAccount) = mttyd.send("agent-account-use", "agent" to agent, "id" to a.id, "service" to a.service)
    /** The chat in front goes on under [a]: mttyd starts its program again. */
    fun switchChat(a: AgentAccount) = mttyd.send("account", "to" to a.id, "service" to a.service)

    /** Reads a message of mttyd. True when this client owns it. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "claude-accounts" -> {
                val list = m.getJSONArray("list")
                claudeAccounts.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    ClaudeAccount(o.getString("id"), o.getString("harness"), o.getString("name"), o.getBoolean("signedIn"))
                }
                ClaudeAccountNames.byHarness = claudeAccounts.value.associate { it.harness to it.name }
            }
            "agent-accounts" -> {
                val list = m.getJSONArray("list")
                agentAccounts.value = agentAccounts.value + (m.getString("agent") to (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    AgentAccount(
                        o.getString("id"), o.getString("name"), if (o.isNull("signedIn")) null else o.getBoolean("signedIn"), o.getBoolean("active"),
                        o.optString("service"), o.optString("serviceName"),
                    )
                })
            }
            else -> return false
        }
        return true
    }
}
