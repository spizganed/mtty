package com.spizganed.meowtty

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/**
 * One step of the OpenCode sign-in window. [kind]: "choice" (options), "text" (a box, [secret] for a key), "link" (a page and
 * maybe a [code]), "wait", "done", "error" or "none" (no window).
 */
data class OcAuth(
    val kind: String, val title: String? = null, val options: List<String> = emptyList(), val selected: Int = 0, val secret: Boolean = false,
    val url: String? = null, val code: String? = null, val hint: String? = null, val text: String? = null,
)

/**
 * The sign-in of OpenCode accounts: agentd runs a sign-in window and sends its step. The screen calls these functions.
 * agentd answers with "ocauth-state" and "ocauth-list", which [handle] reads.
 */
class OpenCodeAuthClient(private val agentd: Agentd) {
    /** The step of the sign-in (null until asked). */
    val step = MutableStateFlow<OcAuth?>(null)

    /** The accounts that OpenCode lists (null until asked). */
    val accounts = MutableStateFlow<List<String>?>(null)

    /** Starts a sign-in or a sign-out for a service. */
    fun start(target: String, signOut: Boolean) {
        step.value = null
        agentd.send("oc-auth-start", "target" to target, "action" to if (signOut) "logout" else "login")
    }

    fun listAccounts() = agentd.send("oc-auth-list")
    fun refresh() = agentd.send("oc-auth-state")
    fun choose(index: Int) = agentd.send("oc-auth-choose", "index" to index)
    fun enterText(text: String) = agentd.send("oc-auth-text", "text" to text)
    fun cancel() = agentd.send("oc-auth-cancel")

    /** Reads a message of agentd. True when it was an OpenCode sign-in message. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "ocauth-state" -> step.value = OcAuth(
                m.getString("kind"), m.text("title"),
                m.optJSONArray("options")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
                m.optInt("selected"), m.optBoolean("secret"), m.text("url"), m.text("code"), m.text("hint"), m.text("text"),
            )
            "ocauth-list" -> accounts.value = m.getJSONArray("lines").let { a -> (0 until a.length()).map { a.getString(it) } }
            else -> return false
        }
        return true
    }

    private fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).ifBlank { null }
}
