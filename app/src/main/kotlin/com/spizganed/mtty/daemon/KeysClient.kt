package com.spizganed.mtty.daemon

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** A file of Linux that holds keys: names and places only. [service]: a kind of key when mttyd knows it. [what]: what it is, in words. [names]: the variables, hosts or profiles in it. [title], [detail], [icon]: row text and icon id from mttyd. */
data class LinuxKey(
    val path: String,
    val service: String,
    val what: String,
    val names: List<String>,
    val title: String = "",
    val detail: String = "",
    val icon: String = "",
)

class KeysClient(private val mttyd: Mttyd) {
    /** Null until mttyd answers. */
    val inLinux = MutableStateFlow<List<LinuxKey>?>(null)

    /** A `key-ask` of mttyd. Set on the main link only: a bubble link stays silent. */
    var onAsk: ((JSONObject) -> Unit)? = null
        set(v) {
            field = v
            // Each new link: mttyd keeps the keys of the own providers only in memory.
            if (v != null) CoroutineScope(Dispatchers.Default).launch { mttyd.connected.collect { if (it) providers() } }
        }

    /** Hands the keys of the own providers to mttyd. [saved], [removed]: the id of the one that the user just changed. */
    fun providers(saved: String = "", removed: String = "") { onAsk?.invoke(JSONObject().put("what", "providers").put("saved", saved).put("removed", removed)) }

    /** Tells the pages of the PCs that the keys or the questions changed: they ask again. */
    fun news() { mttyd.answerKey(JSONObject().put("t", "key-answer").put("news", true)) }

    fun scan() { mttyd.send("keys-scan") }

    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "key-ask" -> onAsk?.invoke(m)
            "keys-scan" -> {
                val found = m.optJSONArray("found") ?: JSONArray()
                inLinux.value = List(found.length()) { i ->
                    val o = found.getJSONObject(i)
                    val names = o.optJSONArray("names") ?: JSONArray()
                    LinuxKey(
                        o.optString("path"),
                        o.optString("service"),
                        o.optString("what"),
                        List(names.length()) { names.getString(it) },
                        o.optString("title"),
                        o.optString("detail"),
                        o.optString("icon"),
                    )
                }
            }
            else -> return false
        }
        return true
    }
}
