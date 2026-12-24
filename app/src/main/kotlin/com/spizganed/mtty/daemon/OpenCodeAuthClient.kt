package com.spizganed.mtty.daemon
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** One model configured under a custom OpenCode BYOK provider in `~/.config/opencode/opencode.json`. */
data class OcModel(val id: String, val name: String = id)

/** One custom OpenCode provider (BYOK). Raw API keys never leave mttyd; [hasKey] tells whether a key is stored. */
data class OcProvider(
    val id: String,
    val name: String,
    val npm: String,
    val baseUrl: String,
    val hasKey: Boolean,
    val models: List<OcModel>,
)

/** Latest list of custom OpenCode providers from mttyd (`oc-providers`), with optional [error] or [saved] id. */
data class OcProviderState(
    val providers: List<OcProvider>,
    val saved: String? = null,
    val error: String? = null,
)

/** Live connectivity and model-discovery result from `oc-provider-test`. */
data class OcProviderTest(
    val id: String,
    val ok: Boolean,
    val latencyMs: Long,
    val models: List<String>,
    val error: String? = null,
)

/**
 * The OpenCode accounts that OpenCode lists, plus custom BYOK providers (`~/.config/opencode/opencode.json` and
 * `~/.local/share/opencode/auth.json`). The sign-in itself runs on the shared sign-in page (AgentSignIn, id "opencode").
 * mttyd answers "oc-auth-list" with "ocauth-list", "oc-providers" / "oc-provider-save" / "oc-provider-remove" with
 * "oc-providers", and "oc-provider-test" with "oc-provider-test", which [handle] reads.
 */
class OpenCodeAuthClient(private val mttyd: Mttyd) {
    /** The accounts that OpenCode lists (null until asked). */
    val accounts = MutableStateFlow<List<String>?>(null)

    /** Custom BYOK providers from `~/.config/opencode/opencode.json` (null until asked). */
    val providers = MutableStateFlow<OcProviderState?>(null)

    /** Result of the most recent live connection test, or null. */
    val testResult = MutableStateFlow<OcProviderTest?>(null)

    /** True while a live connection test is in flight. */
    val testing = MutableStateFlow(false)

    fun listAccounts() = mttyd.send("oc-auth-list")

    fun listProviders() = mttyd.send("oc-providers")

    fun saveProvider(
        id: String,
        oldId: String?,
        name: String,
        npm: String,
        baseUrl: String,
        apiKey: String?,
        models: List<OcModel>,
    ) {
        val arr = JSONArray()
        models.forEach { m ->
            arr.put(JSONObject().put("id", m.id).put("name", m.name.ifBlank { m.id }))
        }
        mttyd.send(
            "oc-provider-save",
            "id" to id,
            "oldId" to oldId?.takeIf { it.isNotBlank() },
            "name" to name,
            "npm" to npm,
            "baseUrl" to baseUrl,
            "apiKey" to apiKey?.takeIf { it.isNotBlank() },
            "models" to arr,
        )
    }

    fun removeProvider(id: String) = mttyd.send("oc-provider-remove", "id" to id)

    fun testProvider(id: String, baseUrl: String, npm: String, apiKey: String?) {
        testResult.value = null
        testing.value = true
        mttyd.send(
            "oc-provider-test",
            "id" to id,
            "baseUrl" to baseUrl,
            "npm" to npm,
            "apiKey" to apiKey?.takeIf { it.isNotBlank() },
        )
    }

    fun clearTest() {
        testResult.value = null
        testing.value = false
    }

    /** Reads a message of mttyd. True when it was an OpenCode sign-in or provider message. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "ocauth-list" -> accounts.value = m.getJSONArray("lines").let { a -> (0 until a.length()).map { a.getString(it) } }
            "oc-providers" -> providers.value = parseProviders(m)
            "oc-provider-test" -> {
                testing.value = false
                testResult.value = parseTest(m)
            }
            else -> return false
        }
        return true
    }

    companion object {
        fun parseProviders(m: JSONObject): OcProviderState {
            val arr = m.optJSONArray("providers")
            val list = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val modelsArr = o.optJSONArray("models")
                val models = if (modelsArr == null) emptyList() else (0 until modelsArr.length()).mapNotNull { j ->
                    val mo = modelsArr.optJSONObject(j) ?: return@mapNotNull null
                    val mid = mo.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    OcModel(mid, mo.optString("name").ifBlank { mid })
                }
                OcProvider(
                    id = id,
                    name = o.optString("name").ifBlank { id },
                    npm = o.optString("npm").ifBlank { "@ai-sdk/openai-compatible" },
                    baseUrl = o.optString("baseUrl"),
                    hasKey = o.optBoolean("hasKey", false),
                    models = models,
                )
            }
            return OcProviderState(
                providers = list,
                saved = m.optString("saved").takeIf { it.isNotBlank() },
                error = m.optString("error").takeIf { it.isNotBlank() },
            )
        }

        fun parseTest(m: JSONObject): OcProviderTest {
            val arr = m.optJSONArray("models")
            val models = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
                arr.optString(i).takeIf { it.isNotBlank() }
            }
            return OcProviderTest(
                id = m.optString("id"),
                ok = m.optBoolean("ok", false),
                latencyMs = m.optLong("latencyMs", 0L),
                models = models,
                error = m.optString("error").takeIf { it.isNotBlank() },
            )
        }
    }
}
