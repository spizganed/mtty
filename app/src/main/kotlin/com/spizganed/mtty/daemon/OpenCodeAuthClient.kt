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

/**
 * The OpenCode accounts that OpenCode lists. The sign-in itself runs on the shared sign-in page (AgentSignIn, id "opencode").
 * mttyd answers "oc-auth-list" with "ocauth-list", which [handle] reads.
 */
class OpenCodeAuthClient(private val mttyd: Mttyd) {
    /** The accounts that OpenCode lists (null until asked). */
    val accounts = MutableStateFlow<List<String>?>(null)

    fun listAccounts() = mttyd.send("oc-auth-list")

    /** Reads a message of mttyd. True when it was an OpenCode sign-in message. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "ocauth-list" -> accounts.value = m.getJSONArray("lines").let { a -> (0 until a.length()).map { a.getString(it) } }
            else -> return false
        }
        return true
    }
}
