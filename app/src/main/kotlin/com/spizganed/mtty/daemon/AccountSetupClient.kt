package com.spizganed.mtty.daemon
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** A Claude Code account: [harness] is "claude" for the main one and "claude_<id>" for the others. */
data class ClaudeAccount(val id: String, val harness: String, val name: String, val signedIn: Boolean)

/**
 * The Claude Code accounts. The screens call these functions. mttyd answers with "claude-accounts", which [handle] reads.
 */
class AccountSetupClient(private val mttyd: Mttyd) {
    /** The Claude Code accounts. The first is the main one. */
    val claudeAccounts = MutableStateFlow<List<ClaudeAccount>>(emptyList())

    fun refreshClaude() = mttyd.send("claude-accounts")
    fun addClaude(name: String) = mttyd.send("claude-account-add", "name" to name)
    fun removeClaude(id: String) = mttyd.send("claude-account-remove", "id" to id)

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
            else -> return false
        }
        return true
    }
}
