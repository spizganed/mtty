package com.spizganed.meowtty

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/**
 * The git accounts (GitHub, GitLab) and the Claude Code accounts. The screens call these functions. agentd answers with
 * "accounts" and "claude-accounts", which [handle] reads.
 */
class AccountSetupClient(private val agentd: Agentd) {
    val accounts = MutableStateFlow<List<Account>>(emptyList())

    /** The Claude Code accounts. The first is the main one. */
    val claudeAccounts = MutableStateFlow<List<ClaudeAccount>>(emptyList())

    fun refresh() = agentd.send("accounts")
    fun refreshClaude() = agentd.send("claude-accounts")
    fun installGit() = agentd.send("account-install")
    fun login(id: String) = agentd.send("account-login", "id" to id)
    fun loginWithToken(id: String, token: String) = agentd.send("account-token", "id" to id, "token" to token)
    fun logout(id: String) = agentd.send("account-logout", "id" to id)
    fun cancel(id: String) = agentd.send("account-cancel", "id" to id)
    fun addClaude(name: String) = agentd.send("claude-account-add", "name" to name)
    fun removeClaude(id: String) = agentd.send("claude-account-remove", "id" to id)

    /** Reads a message of agentd. True when this client owns it. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "accounts" -> {
                val list = m.getJSONArray("list")
                accounts.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    Account(
                        o.getString("id"), o.getString("name"), o.getString("host"), o.getBoolean("installed"), o.text("user"),
                        o.getString("state"), o.text("code"), o.text("url"), o.text("error"),
                    )
                }
            }
            "claude-accounts" -> {
                val list = m.getJSONArray("list")
                claudeAccounts.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    ClaudeAccount(o.getString("id"), o.getString("harness"), o.getString("name"), o.getBoolean("signedIn"))
                }
                ClaudeAccountNames.byHarness = claudeAccounts.value.associate { it.harness to it.name }
            }
            else -> return false
        }
        return true
    }

    private fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).ifBlank { null }
}
