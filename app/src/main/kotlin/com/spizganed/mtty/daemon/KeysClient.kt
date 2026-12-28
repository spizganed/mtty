package com.spizganed.mtty.daemon

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** The keys that mttyd found in Linux: names and places only. */
data class LinuxKeys(val ssh: List<LinuxSshKey>, val gpg: List<String>, val keystores: List<String>)
data class LinuxSshKey(val path: String, val type: String, val fingerprint: String, val comment: String)

class KeysClient(private val mttyd: Mttyd) {
    /** Null until mttyd answers. */
    val inLinux = MutableStateFlow<LinuxKeys?>(null)

    /** A `key-ask` of mttyd. Set on the main link only: a bubble link stays silent. */
    var onAsk: ((JSONObject) -> Unit)? = null

    fun scan() { mttyd.send("keys-scan") }

    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "key-ask" -> onAsk?.invoke(m)
            "keys-scan" -> {
                fun <T> list(key: String, read: (JSONObject) -> T) = (m.optJSONArray(key) ?: JSONArray()).let { a -> List(a.length()) { read(a.getJSONObject(it)) } }
                inLinux.value = LinuxKeys(
                    list("ssh") { LinuxSshKey(it.getString("path"), it.optString("type"), it.optString("fingerprint"), it.optString("comment")) },
                    list("gpg") { it.optString("name").ifBlank { it.optString("id") } },
                    list("keystores") { it.getString("path") },
                )
            }
            else -> return false
        }
        return true
    }
}
