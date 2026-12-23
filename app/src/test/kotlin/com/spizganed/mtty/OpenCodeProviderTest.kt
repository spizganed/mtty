package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Slugification and protocol parsing for custom OpenCode BYOK providers. */
class OpenCodeProviderTest {
    @Test fun slugifiesProviderNames() {
        assertEquals("token-harbor", slugifyProviderId("Token Harbor"))
        assertEquals("my_proxy.v2", slugifyProviderId("  My_Proxy.v2!! "))
        assertEquals("a-b", slugifyProviderId("A   ---   B"))
        assertEquals("", slugifyProviderId("   "))
    }

    @Test fun parsesProviderListPayload() {
        val payload = JSONObject().put(
            "providers",
            JSONArray().put(
                JSONObject()
                    .put("id", "tokenharbor")
                    .put("name", "Token Harbor")
                    .put("npm", "@ai-sdk/openai-compatible")
                    .put("baseUrl", "https://api.tokenharbor.ai/v1")
                    .put("hasKey", true)
                    .put("models", JSONArray().put(JSONObject().put("id", "deepseek-v4.1-flash:free").put("name", "DeepSeek Flash"))),
            ),
        ).put("saved", "tokenharbor")

        val state = OpenCodeAuthClient.parseProviders(payload)
        assertNull(state.error)
        assertEquals("tokenharbor", state.saved)
        assertEquals(1, state.providers.size)
        val p = state.providers.first()
        assertEquals("Token Harbor", p.name)
        assertTrue(p.hasKey)
        assertEquals(listOf(OcModel("deepseek-v4.1-flash:free", "DeepSeek Flash")), p.models)
    }

    @Test fun parsesProviderTestPayload() {
        val okPayload = JSONObject()
            .put("id", "tokenharbor")
            .put("ok", true)
            .put("latencyMs", 215L)
            .put("models", JSONArray().put("deepseek-v4.1-flash:free").put("qwen3-coder"))
        val ok = OpenCodeAuthClient.parseTest(okPayload)
        assertTrue(ok.ok)
        assertEquals(215L, ok.latencyMs)
        assertEquals(listOf("deepseek-v4.1-flash:free", "qwen3-coder"), ok.models)
        assertNull(ok.error)

        val errPayload = JSONObject()
            .put("id", "tokenharbor")
            .put("ok", false)
            .put("latencyMs", 88L)
            .put("models", JSONArray())
            .put("error", "Authentication failed (HTTP 401).")
        val err = OpenCodeAuthClient.parseTest(errPayload)
        assertFalse(err.ok)
        assertEquals("Authentication failed (HTTP 401).", err.error)
    }
}
