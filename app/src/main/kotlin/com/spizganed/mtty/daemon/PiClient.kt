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

/** The pi harness for cloud providers: [installed], a running install ([installing], [line]) and the provider keys. */
data class PiProviders(val installed: Boolean, val installing: Boolean, val line: String, val list: List<PiProvider>)

data class PiProvider(val id: String, val name: String, val hasKey: Boolean)

/**
 * The pi harness and its providers. The screens call these functions. mttyd answers with "pi-providers", which [handle] reads.
 */
class PiClient(private val mttyd: Mttyd) {
    /** The state of the pi harness; null until mttyd answers. */
    val pi = MutableStateFlow<PiProviders?>(null)

    /** Asks for the state of pi. */
    fun refresh() { mttyd.send("pi-status") }
    fun installPi() = mttyd.send("pi-install")
    fun setPiKey(provider: String, key: String) = mttyd.send("pi-key", "provider" to provider, "key" to key)
    fun setOpenRouterKey(key: String) = mttyd.send("openrouter-key", "key" to key)

    /** Reads a message of mttyd. True when this client owns it. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "pi-providers" -> {
                val l = m.getJSONArray("list")
                pi.value = PiProviders(
                    m.getBoolean("installed"), m.getBoolean("installing"), m.optString("line"),
                    (0 until l.length()).map { l.getJSONObject(it).let { o -> PiProvider(o.getString("id"), o.getString("name"), o.getBoolean("hasKey")) } },
                )
                if (m.getBoolean("installed")) mttyd.send("models", "harness" to "pi")
                mttyd.send("models", "harness" to "pimono") // pi uses the same keys
            }
            else -> return false
        }
        return true
    }
}
