package com.spizganed.mtty.daemon

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** A file of Linux that holds keys: names and places only. [service]: a kind of key when mttyd knows it. [what]: what it is, in words. [names]: the variables, hosts or profiles in it. */
data class LinuxKey(val path: String, val service: String, val what: String, val names: List<String>)

class KeysClient(private val mttyd: Mttyd) {
    /** Null until mttyd answers. */
    val inLinux = MutableStateFlow<List<LinuxKey>?>(null)

    /** A `key-ask` of mttyd. Set on the main link only: a bubble link stays silent. */
    var onAsk: ((JSONObject) -> Unit)? = null

    fun scan() { mttyd.send("keys-scan") }

    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "key-ask" -> onAsk?.invoke(m)
            "keys-scan" -> {
                val found = m.optJSONArray("found") ?: JSONArray()
                inLinux.value = List(found.length()) { i ->
                    val o = found.getJSONObject(i)
                    val names = o.optJSONArray("names") ?: JSONArray()
                    LinuxKey(o.optString("path"), o.optString("service"), o.optString("what"), List(names.length()) { names.getString(it) })
                }
            }
            else -> return false
        }
        return true
    }
}
