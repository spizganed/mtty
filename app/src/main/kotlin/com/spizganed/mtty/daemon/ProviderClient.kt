package com.spizganed.mtty.daemon

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** A provider of the user. The key itself never comes back: only [keySet] and its last 4 characters. */
data class OwnProvider(val id: String, val name: String, val baseUrl: String, val models: List<String>, val agents: List<String>, val keySet: Boolean, val last4: String?, val format: String = "openai")

/** The answer to `providers`, `provider-save` ([saved]) and `provider-remove`. */
data class ProviderList(val list: List<OwnProvider>, val op: String, val saved: String?, val error: String?)

data class ProviderModels(val models: List<String>, val error: String?)

data class ProviderTest(val ok: Boolean, val text: String)

private fun JSONArray?.strings() = if (this == null) emptyList() else List(length()) { getString(it) }
private fun JSONObject.str(k: String) = if (isNull(k)) null else optString(k).ifEmpty { null }

/** The user's own providers (OpenAI or Anthropic format) (docs/PROTOCOL.md, `providers`). A null answer: still waiting. */
class ProviderClient(private val mttyd: Mttyd) {
    val list = MutableStateFlow<ProviderList?>(null)
    val models = MutableStateFlow<ProviderModels?>(null)
    val test = MutableStateFlow<ProviderTest?>(null)

    fun load() = mttyd.send("providers")
    /** [key] empty keeps the saved one. */
    fun save(id: String, name: String, baseUrl: String, key: String, format: String, models: List<String>) {
        list.value = null
        mttyd.send("provider-save", "id" to id, "name" to name, "baseUrl" to baseUrl, "key" to key, "format" to format, "models" to JSONArray(models))
    }
    private var removing = ""
    fun remove(id: String) { list.value = null; removing = id; mttyd.send("provider-remove", "id" to id) }
    fun fetchModels(id: String, baseUrl: String, key: String, format: String) { models.value = null; mttyd.send("provider-models", "id" to id, "baseUrl" to baseUrl, "key" to key, "format" to format) }
    fun test(id: String, baseUrl: String, key: String, format: String, model: String) { test.value = null; mttyd.send("provider-test", "id" to id, "baseUrl" to baseUrl, "key" to key, "format" to format, "model" to model) }

    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "providers" -> {
                val a = m.getJSONArray("list")
                list.value = ProviderList(
                    List(a.length()) { i ->
                        val o = a.getJSONObject(i)
                        OwnProvider(o.getString("id"), o.optString("name"), o.optString("baseUrl"), o.optJSONArray("models").strings(), o.optJSONArray("agents").strings(), o.optBoolean("keySet"), o.str("last4"), o.str("format") ?: "openai")
                    },
                    m.optString("op"), m.str("saved"), m.str("error"),
                ).also { l ->
                    // A saved key moves from the file of mttyd into the vault. A removed provider takes its key along.
                    if (l.op == "provider-save" && l.saved != null) mttyd.keys.providers(saved = l.saved)
                    if (l.op == "provider-remove" && l.error == null && removing.isNotEmpty() && l.list.none { it.id == removing }) mttyd.keys.providers(removed = removing)
                }
            }
            "provider-models" -> models.value = ProviderModels(m.optJSONArray("models").strings(), m.str("error"))
            "provider-test" -> test.value = ProviderTest(m.optBoolean("ok"), m.optString("text"))
            else -> return false
        }
        return true
    }
}
