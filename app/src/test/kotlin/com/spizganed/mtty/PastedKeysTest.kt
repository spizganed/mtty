package com.spizganed.mtty

import com.spizganed.mtty.keys.SshKeys
import com.spizganed.mtty.keys.pastedKeys
import com.spizganed.mtty.ui.kit.SessionScreenState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.Random

class PastedKeysTest {
    private val random = Random(7)
    private fun some(n: Int, from: String = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789") = String(CharArray(n) { from[random.nextInt(from.length)] })
    private fun names(text: String) = pastedKeys("", text).map { it.name }

    @Test fun realShapesAreFound() {
        val hex = "0123456789abcdef"
        val keys = listOf(
            "OPENROUTER_API_KEY" to "sk-or-v1-" + some(64, hex), "ANTHROPIC_API_KEY" to "sk-ant-api03-" + some(93) + "AA", "ANTHROPIC_API_KEY" to "sk-ant-oat01-" + some(95),
            "OPENAI_API_KEY" to "sk-proj-" + some(74) + "T3BlbkFJ" + some(74), "API_KEY" to "sk-" + some(48), "API_KEY" to "sk-" + some(32, hex),
            "GITHUB_TOKEN" to "ghp_" + some(36), "GITHUB_TOKEN" to "gho_" + some(36), "GITHUB_TOKEN" to "github_pat_" + some(22) + "_" + some(59), "GITLAB_TOKEN" to "glpat-" + some(20),
            "GOOGLE_API_KEY" to "AIza" + some(35), "GROQ_API_KEY" to "gsk_" + some(52), "XAI_API_KEY" to "xai-" + some(80), "HF_TOKEN" to "hf_" + some(34),
            "PERPLEXITY_API_KEY" to "pplx-" + some(48), "REPLICATE_API_TOKEN" to "r8_" + some(37), "STRIPE_API_KEY" to "sk_live_" + some(24), "STRIPE_API_KEY" to "rk_test_" + some(99),
            "NPM_TOKEN" to "npm_" + some(36), "PYPI_TOKEN" to "pypi-" + some(160), "LINEAR_API_KEY" to "lin_api_" + some(40), "SENDGRID_API_KEY" to "SG." + some(22) + "." + some(43),
            "SLACK_TOKEN" to "xoxb-1234567890-1234567890-" + some(24), "TAILSCALE_KEY" to "tskey-auth-" + some(12) + "-" + some(32),
        )
        for ((name, key) in keys) for (text in listOf(key, "use $key.", "TOKEN=$key\n", "{\"k\": \"$key\"}", "curl -H 'Authorization: Bearer $key' https://x.y")) {
            assertEquals(text, listOf(name to key), pastedKeys("", text).map { it.name to it.secret })
        }
        val aws = some(39, "ABCDEFGHIJKabcdefghijk0123456789/+") + "Z"
        assertEquals(listOf(aws), pastedKeys("", "aws_secret_access_key = $aws\n").map { it.secret })
        val ssh = SshKeys.create("x")
        assertEquals(listOf(ssh.trim()), pastedKeys("", "my key:\n$ssh\nthanks").onEach { assertTrue(it.ssh) }.map { it.secret })
        assertEquals(2, pastedKeys("", keys[6].second + " " + keys[14].second).size)
    }

    @Test fun normalTextIsNoKey() {
        val image = Base64.getEncoder().encodeToString(ByteArray(300_000).also(random::nextBytes))
        for (text in listOf(
            "2f17d35e9362f6ac881c1e2076fd66c8944bf1cf", "git show 2f17d35e9362f6ac881c1e2076fd66c8944bf1cf", "123e4567-e89b-12d3-a456-426614174000", "data:image/png;base64,$image", image,
            "/root/projects/mtty/app/src/main/kotlin/com/spizganed/mtty/ui/settings/AgentTools.kt", "/root/.cache/sk-" + some(40) + "/file", "https://example.com/a/sk-" + some(40),
            "ghp_xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx", "ghp_" + "a".repeat(36), "sk-ant-api03-...", "export OPENAI_API_KEY=your-key-here", "npm_config_registry_and_a_long_name_here",
            "sha512-" + Base64.getEncoder().encodeToString(ByteArray(64).also(random::nextBytes)), "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIB" + some(42) + " me@phone",
            "-----BEGIN PRIVATE KEY-----\n...\n-----END PRIVATE KEY-----", "-----BEGIN PUBLIC KEY-----\n" + some(120) + "\n-----END PUBLIC KEY-----", "The quick brown fox jumps over the lazy dog. ".repeat(50),
        )) assertEquals(text.take(80), emptyList<String>(), names(text))
    }

    @Test fun onlyAPasteCounts() {
        val key = "ghp_" + some(36)
        // Typed letter by letter, and an edit beside a key that was left.
        assertTrue((1..key.length).all { pastedKeys(key.take(it - 1), key.take(it)).isEmpty() })
        assertTrue(pastedKeys("$key ", "$key and some more pasted words").isEmpty())
        assertEquals(1, pastedKeys("before after", "before $key after").size)
        assertEquals(1, pastedKeys("x".repeat(500), key).size) // over a selection
    }

    @Test fun theDraftWaitsWhileTheUserDecides() {
        val s = SessionScreenState("s")
        val key = "ghp_" + some(36)
        s.pasted = pastedKeys(s.draft, "push with $key"); s.draft = "push with $key"
        assertEquals(1, s.undecided.size); assertEquals(null, s.toSave())
        s.draft = "push with"; assertTrue(s.undecided.isEmpty()) // deleted by hand, or sent
        s.draft = "push with $key"; s.pasted = emptyList(); assertEquals("push with $key", s.toSave()!!.text) // Leave
    }
}
