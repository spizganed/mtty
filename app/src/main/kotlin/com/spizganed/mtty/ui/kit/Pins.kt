package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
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
 * A saved start of New Chat: the agent (the real harness, a Claude account included), the folder, the model and its source,
 * and the effort. New Chat shows the newest [PRESETS_MAX] as chips; one tap starts that chat.
 */
data class Preset(val harness: String, val cwd: String, val model: String?, val source: String?, val effort: String?) {
    fun json(): org.json.JSONObject = org.json.JSONObject().put("harness", harness).put("cwd", cwd).put("model", model).put("source", source).put("effort", effort)

    companion object {
        fun from(o: org.json.JSONObject) = Preset(o.getString("harness"), o.getString("cwd"), o.text("model"), o.text("source"), o.text("effort"))
    }
}

/** Ours: the presets that New Chat keeps and shows. */
internal const val PRESETS_MAX = 3

/** [list] with [p] first: an equal preset moves to the front, the list keeps at most [PRESETS_MAX]. */
internal fun pushPreset(list: List<Preset>, p: Preset): List<Preset> = (listOf(p) + list.filter { it != p }).take(PRESETS_MAX)
