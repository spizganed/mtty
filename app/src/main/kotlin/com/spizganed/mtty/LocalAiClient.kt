package com.spizganed.mtty

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/**
 * Local AI: the models that run on this phone, their live stats, and the pi harness with its providers. The screens call
 * these functions. mttyd answers with "local", "local-gone", "local-stats" and "pi-providers", which [handle] reads.
 */
data class LocalAi(val name: String, val size: String, val state: String, val line: String = "", val custom: Boolean = false)

/** The live stats of one Local AI model. The speeds are averages in tokens a second since the server started. */
data class LocalStats(val running: Boolean, val promptTps: Double = 0.0, val genTps: Double = 0.0, val busy: Boolean = false, val rssMb: Int = 0)

/** The pi harness for cloud providers: [installed], a running install ([installing], [line]) and the provider keys. */
data class PiProviders(val installed: Boolean, val installing: Boolean, val line: String, val list: List<PiProvider>)

data class PiProvider(val id: String, val name: String, val hasKey: Boolean)

class LocalAiClient(private val mttyd: Mttyd) {
    /** The models by id, in the order mttyd sends them. */
    val models = MutableStateFlow<Map<String, LocalAi>>(emptyMap())

    /** The live stats by model id. */
    val stats = MutableStateFlow<Map<String, LocalStats>>(emptyMap())

    /** The state of the pi harness; null until mttyd answers. */
    val pi = MutableStateFlow<PiProviders?>(null)

    /** Asks for the state of the models and of pi. */
    fun refresh() { mttyd.send("local-status"); mttyd.send("pi-status") }
    fun install(model: String) = mttyd.send("local-install", "model" to model)
    fun remove(model: String) = mttyd.send("local-remove", "model" to model)
    fun pollStats() = mttyd.send("local-stats")
    fun installPi() = mttyd.send("pi-install")
    fun setPiKey(provider: String, key: String) = mttyd.send("pi-key", "provider" to provider, "key" to key)
    fun setOpenRouterKey(key: String) = mttyd.send("openrouter-key", "key" to key)

    /** Reads a message of mttyd. True when this client owns it. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "local" -> {
                models.value += m.getString("model") to LocalAi(
                    m.getString("name"), m.getString("size"), m.getString("state"), m.optString("line"), m.optBoolean("custom"),
                )
                if (m.getString("state") == "ready") mttyd.send("models", "harness" to "local")
            }
            "local-gone" -> { models.value -= m.getString("model"); mttyd.send("models", "harness" to "local") }
            "pi-providers" -> {
                val l = m.getJSONArray("list")
                pi.value = PiProviders(
                    m.getBoolean("installed"), m.getBoolean("installing"), m.optString("line"),
                    (0 until l.length()).map { l.getJSONObject(it).let { o -> PiProvider(o.getString("id"), o.getString("name"), o.getBoolean("hasKey")) } },
                )
                if (m.getBoolean("installed")) mttyd.send("models", "harness" to "pi")
                mttyd.send("models", "harness" to "pimono") // pi uses the same keys
            }
            "local-stats" -> stats.value += m.getString("model") to LocalStats(
                m.getBoolean("running"), m.optDouble("promptTps"), m.optDouble("genTps"), m.optInt("busy") > 0, m.optInt("rssMb"),
            )
            else -> return false
        }
        return true
    }
}
