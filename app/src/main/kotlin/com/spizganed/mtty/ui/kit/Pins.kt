package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The pinned chats: the chat list shows them first, open or not. A key is the conversation id of the agent (an open session
 * with no id yet uses its session name). On this phone only, in the prefs of the app.
 */
class Pins(private val prefs: SharedPreferences) {
    val keys = MutableStateFlow(prefs.getStringSet(KEY, emptySet())!!.toSet())

    fun toggle(key: String) {
        keys.value = if (key in keys.value) keys.value - key else keys.value + key
        prefs.edit().putStringSet(KEY, keys.value).apply()
    }

    fun take(next: Set<String>) {
        if (next == keys.value) return
        keys.value = next
        prefs.edit().putStringSet(KEY, next).apply()
    }

    /** A new chat was pinned by its session name. Its chat id takes the place of the name, so the pin stays with the chat. */
    fun adopt(sessions: List<Session>) {
        val next = adoptPins(keys.value, sessions)
        if (next == keys.value) return
        keys.value = next
        prefs.edit().putStringSet(KEY, next).apply()
    }

    companion object {
        private const val KEY = "pins"
        /** The key of an open session: its chat id, else its name. */
        fun of(s: Session) = s.chat ?: s.name
    }
}

internal fun adoptPins(keys: Set<String>, sessions: List<Session>): Set<String> =
    sessions.fold(keys) { out, s -> val chat = s.chat; if (chat != null && chat != s.name && s.name in out) out - s.name + chat else out }

/**
 * The names that the user gave to chats, by chat id. They win over the title of the agent, for every agent the same way: [Mttyd] puts them
 * into each session and each earlier chat that it reads.
 */
internal object ChatNames {
    private const val KEY = "chat_names"
    private var prefs: SharedPreferences? = null
    @Volatile private var names: Map<String, String> = emptyMap()

    fun load(p: SharedPreferences) {
        prefs = p
        names = runCatching { org.json.JSONObject(p.getString(KEY, "{}")!!).let { o -> o.keys().asSequence().associateWith(o::getString) } }.getOrDefault(emptyMap())
    }

    fun of(chat: String?): String? = chat?.let(names::get)

    fun all(): Map<String, String> = names

    /** All names, after a PC gave one. */
    fun take(all: Map<String, String>) {
        names = all
        prefs?.edit()?.putString(KEY, org.json.JSONObject(all).toString())?.apply()
    }

    /** A blank [name] gives the title of the agent back. */
    fun set(chat: String, name: String) {
        names = if (name.isBlank()) names - chat else names + (chat to name.trim())
        prefs?.edit()?.putString(KEY, org.json.JSONObject(names).toString())?.apply()
    }
}
