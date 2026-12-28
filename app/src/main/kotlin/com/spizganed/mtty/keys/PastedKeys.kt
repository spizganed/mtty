package com.spizganed.mtty.keys

/** A key in a pasted text. */
data class PastedKey(val name: String, val secret: String, val ssh: Boolean = false)

/** [hint]: a text without it is not searched. The key is group 1. */
private class KeyShape(val name: String, val hint: String, pattern: String) {
    val regex = Regex("(?<![A-Za-z0-9_/+.-])$pattern(?![A-Za-z0-9_/+-])")
}

// Written from the public docs of each service. A shape that is not listed is left alone: a false alarm on normal text is worse.
private val SHAPES = listOf(
    KeyShape("OPENROUTER_API_KEY", "sk-or-", "(sk-or-v1-[0-9a-f]{64})"),
    KeyShape("ANTHROPIC_API_KEY", "sk-ant-", "(sk-ant-[a-z]+[0-9]{2}-[A-Za-z0-9_-]{80,120})"),
    KeyShape("OPENAI_API_KEY", "sk-", "(sk-(?:proj|svcacct|admin)-[A-Za-z0-9_-]{40,200})"),
    KeyShape("API_KEY", "sk-", "(sk-[A-Za-z0-9]{32,64})"),
    KeyShape("GITHUB_TOKEN", "gh", "(gh[pousr]_[A-Za-z0-9]{36,255})"),
    KeyShape("GITHUB_TOKEN", "github_pat_", "(github_pat_[A-Za-z0-9]{22}_[A-Za-z0-9]{59})"),
    KeyShape("GITLAB_TOKEN", "glpat-", "(glpat-[A-Za-z0-9_-]{20,64}(?:\\.[a-z0-9]{2}\\.[a-z0-9]{7,9})?)"),
    KeyShape("GOOGLE_API_KEY", "AIza", "(AIza[A-Za-z0-9_-]{35})"),
    KeyShape("GROQ_API_KEY", "gsk_", "(gsk_[A-Za-z0-9]{52})"),
    KeyShape("XAI_API_KEY", "xai-", "(xai-[A-Za-z0-9]{80})"),
    KeyShape("HF_TOKEN", "hf_", "(hf_[A-Za-z0-9]{34})"),
    KeyShape("PERPLEXITY_API_KEY", "pplx-", "(pplx-[A-Za-z0-9]{48})"),
    KeyShape("REPLICATE_API_TOKEN", "r8_", "(r8_[A-Za-z0-9]{37})"),
    KeyShape("STRIPE_API_KEY", "k_", "((?:sk|rk)_(?:live|test)_[A-Za-z0-9]{24,247})"),
    KeyShape("NPM_TOKEN", "npm_", "(npm_[A-Za-z0-9]{36})"),
    KeyShape("PYPI_TOKEN", "pypi-", "(pypi-[A-Za-z0-9_-]{80,250})"),
    KeyShape("LINEAR_API_KEY", "lin_api_", "(lin_api_[A-Za-z0-9]{40})"),
    KeyShape("SENDGRID_API_KEY", "SG.", "(SG\\.[A-Za-z0-9_-]{22}\\.[A-Za-z0-9_-]{43})"),
    KeyShape("SLACK_TOKEN", "xox", "(xox[abprs]-[A-Za-z0-9-]{24,200})"),
    KeyShape("TAILSCALE_KEY", "tskey-", "(tskey-[a-z]+-[A-Za-z0-9]+-[A-Za-z0-9]{20,64})"),
    KeyShape("AWS_SECRET_ACCESS_KEY", "ecret", "[\"']?(?:AWS_SECRET_ACCESS_KEY|aws_secret_access_key|SecretAccessKey)[\"']?\\s*[:=]\\s*[\"']?([A-Za-z0-9/+]{40})"),
)
private val PRIVATE_KEY = Regex("""-----BEGIN ((?:[A-Z0-9]+ )*)PRIVATE KEY-----([\s\S]*?)-----END \1PRIVATE KEY-----""")

/** More characters at once than a keyboard types: a paste. */
private const val PASTE = 15
private const val PRIVATE_MIN = 64
private const val DISTINCT = 10

/** The keys that the change from [old] to [new] put into the text. None when it was typed. */
internal fun pastedKeys(old: String, new: String): List<PastedKey> {
    if (new.length <= PASTE) return emptyList()
    val most = minOf(old.length, new.length)
    var start = 0
    while (start < most && old[start] == new[start]) start++
    var tail = 0
    while (tail < most - start && old[old.length - 1 - tail] == new[new.length - 1 - tail]) tail++
    val end = new.length - tail
    if (end - start <= PASTE) return emptyList()
    return keysIn(new).filter { (at, _) -> at.first < end && at.last >= start }.map { it.second }.distinct()
}

private fun keysIn(text: String): List<Pair<IntRange, PastedKey>> {
    val found = ArrayList<Pair<IntRange, PastedKey>>()
    if ("PRIVATE KEY-----" in text) PRIVATE_KEY.findAll(text).forEach { m ->
        if (m.groupValues[2].count { !it.isWhitespace() } >= PRIVATE_MIN) found += m.range to PastedKey("SSH_KEY", m.value, ssh = true)
    }
    SHAPES.forEach { s ->
        if (s.hint in text) s.regex.findAll(text).forEach { m ->
            val g = m.groups[1]!!
            if (random(g.value) && found.none { g.range.first in it.first }) found += m.range to PastedKey(s.name, g.value)
        }
    }
    return found
}

/** An example such as "ghp_xxxxxxxx" is no key: a real one mixes many signs. */
private fun random(key: String): Boolean {
    val body = key.takeLast(32)
    return body.toSet().size >= DISTINCT && (body.any { it.isDigit() } && body.any { it.isLetter() } || body.any { it.isUpperCase() } && body.any { it.isLowerCase() })
}
