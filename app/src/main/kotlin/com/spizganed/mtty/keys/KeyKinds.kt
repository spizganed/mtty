package com.spizganed.mtty.keys

/**
 * A field of an entry. [variable]: its name for the command that `mtty-key run` starts. [secret] false: a user name or an address,
 * which the page shows and the output of a command keeps. [file]: the name of the file that it holds; null: a text.
 */
data class KeyField(val label: String, val variable: String, val secret: Boolean = true, val file: String? = null) {
    val ssh get() = variable == SSH

    companion object {
        /** The variable of an SSH key: no program gets it, so it is no name for one. */
        const val SSH = "ssh"
    }
}

/** A service or a shape. It only prefills a form. [icon]: a brand mark in `assets/brands.json` or a name in [KeyKinds.GENERAL_ICONS]. [words]: what else a person may type for it. [hosts]: known https hosts for its secret tokens (exact or `*.name`). A field with an empty file name waits for a file. */
class KeyKind(val id: String, val title: String, val icon: String, val words: String, val fields: List<KeyField>, val hosts: List<String> = emptyList())

/** What an entry can be. A new service is one line. */
object KeyKinds {
    const val OTHER = "other"
    const val SSH = "ssh"

    /** General icon names drawn by `KeyIcon` when a kind has no brand mark in `assets/brands.json`. */
    val GENERAL_ICONS = setOf(
        "chat", "cloud", "bolt", "image", "search", "mail", "phone", "storage",
        "login", "database", "oauth", "folder", "wifi", "certificate", "file", "ssh", "computer", "key",
    )

    private fun s(label: String, variable: String) = KeyField(label, variable)
    /** Shown in clear. */
    private fun c(label: String, variable: String) = KeyField(label, variable, secret = false)
    private fun f(label: String, variable: String) = KeyField(label, variable, file = "")
    private fun kind(id: String, title: String, icon: String, words: String, vararg fields: KeyField, hosts: List<String> = emptyList()) = KeyKind(id, title, icon, words, fields.toList(), hosts)
    private fun token(id: String, title: String, variable: String, icon: String, words: String = "", hosts: List<String> = emptyList()) = kind(id, title, icon, "token api key $words", s("Token", variable), hosts = hosts)

    val all: List<KeyKind> = listOf(
        token("github", "GitHub token", "GITHUB_TOKEN", "github", "git pat gh", listOf("api.github.com", "github.com", "uploads.github.com", "raw.githubusercontent.com", "ghcr.io", "*.pkg.github.com")),
        kind("gitlab", "GitLab token", "gitlab", "token git pat", s("Token", "GITLAB_TOKEN"), c("Address of your own server", "GITLAB_HOST"), hosts = listOf("gitlab.com", "registry.gitlab.com")),
        token("huggingface", "Hugging Face token", "HF_TOKEN", "huggingface", "hf models", listOf("huggingface.co", "*.huggingface.co")),
        token("npm", "npm token", "NPM_TOKEN", "npm", "node package registry", listOf("registry.npmjs.org")),
        token("pypi", "PyPI token", "PYPI_TOKEN", "pypi", "python pip twine package", listOf("upload.pypi.org", "pypi.org", "test.pypi.org")),
        kind("docker", "Docker Hub login", "docker", "token container registry", c("User", "DOCKER_USERNAME"), s("Token", "DOCKER_PASSWORD"), hosts = listOf("auth.docker.io", "registry-1.docker.io", "hub.docker.com", "index.docker.io")),
        kind("cloudflare", "Cloudflare token (Workers, DNS, R2)", "cloudflare", "token worker workers dns r2 wrangler pages", s("Token", "CLOUDFLARE_API_TOKEN"), c("Account ID", "CLOUDFLARE_ACCOUNT_ID"), hosts = listOf("api.cloudflare.com")),
        token("vercel", "Vercel token", "VERCEL_TOKEN", "vercel", "deploy hosting", listOf("api.vercel.com")),
        token("netlify", "Netlify token", "NETLIFY_AUTH_TOKEN", "netlify", "deploy hosting", listOf("api.netlify.com")),
        kind("supabase", "Supabase keys", "supabase", "token database postgres", c("Project address", "SUPABASE_URL"), s("Service key", "SUPABASE_SERVICE_ROLE_KEY"), s("Access token", "SUPABASE_ACCESS_TOKEN"), hosts = listOf("api.supabase.com")),
        token("firebase", "Firebase token", "FIREBASE_TOKEN", "firebase", "google app", listOf("*.googleapis.com")),
        token("stripe", "Stripe API key", "STRIPE_API_KEY", "stripe", "payment billing", listOf("api.stripe.com", "files.stripe.com")),
        token("telegram", "Telegram bot token", "TELEGRAM_BOT_TOKEN", "telegram", "chat botfather", listOf("api.telegram.org")),
        token("discord", "Discord bot token", "DISCORD_BOT_TOKEN", "discord", "chat webhook", listOf("discord.com", "discordapp.com")),
        token("slack", "Slack token", "SLACK_TOKEN", "chat", "bot chat workspace webhook", listOf("slack.com", "api.slack.com", "files.slack.com")),
        token("tailscale", "Tailscale auth key", "TS_AUTHKEY", "tailscale", "vpn tailnet"),
        token("openai", "OpenAI API key", "OPENAI_API_KEY", "openai", "gpt codex chatgpt", listOf("api.openai.com")),
        token("anthropic", "Anthropic API key", "ANTHROPIC_API_KEY", "claude", "claude", listOf("api.anthropic.com")),
        token("gemini", "Google Gemini API key", "GEMINI_API_KEY", "gemini", "ai studio", listOf("generativelanguage.googleapis.com")),
        token("google", "Google API key", "GOOGLE_API_KEY", "google", "maps youtube cloud", listOf("*.googleapis.com")),
        token("openrouter", "OpenRouter API key", "OPENROUTER_API_KEY", "openrouter", "ai models", listOf("openrouter.ai")),
        token("deepseek", "DeepSeek API key", "DEEPSEEK_API_KEY", "deepseek", "ai", listOf("api.deepseek.com")),
        token("groq", "Groq API key", "GROQ_API_KEY", "bolt", "ai inference", listOf("api.groq.com")),
        token("mistral", "Mistral API key", "MISTRAL_API_KEY", "mistral", "ai", listOf("api.mistral.ai")),
        token("xai", "xAI API key", "XAI_API_KEY", "xai", "grok", listOf("api.x.ai")),
        token("perplexity", "Perplexity API key", "PERPLEXITY_API_KEY", "perplexity", "ai search", listOf("api.perplexity.ai")),
        token("elevenlabs", "ElevenLabs API key", "ELEVENLABS_API_KEY", "elevenlabs", "voice speech tts", listOf("api.elevenlabs.io")),
        token("replicate", "Replicate API token", "REPLICATE_API_TOKEN", "replicate", "ai models", listOf("api.replicate.com")),
        token("fal", "fal API key", "FAL_KEY", "image", "image video ai", listOf("fal.run", "queue.fal.run", "*.fal.ai")),
        token("tavily", "Tavily API key", "TAVILY_API_KEY", "search", "search web", listOf("api.tavily.com")),
        token("brave", "Brave Search API key", "BRAVE_API_KEY", "brave", "search web", listOf("api.search.brave.com")),
        token("sentry", "Sentry auth token", "SENTRY_AUTH_TOKEN", "sentry", "errors crash monitoring", listOf("sentry.io", "*.sentry.io")),
        token("linear", "Linear API key", "LINEAR_API_KEY", "linear", "issues tracker", listOf("api.linear.app")),
        token("notion", "Notion token", "NOTION_TOKEN", "notion", "docs wiki notes", listOf("api.notion.com")),
        token("sendgrid", "SendGrid API key", "SENDGRID_API_KEY", "mail", "mail email smtp", listOf("api.sendgrid.com")),

        kind("aws", "AWS access keys", "cloud", "amazon cloud s3 iam", c("Access key ID", "AWS_ACCESS_KEY_ID"), s("Secret access key", "AWS_SECRET_ACCESS_KEY"), c("Region", "AWS_REGION")),
        kind("s3", "S3 storage keys", "storage", "bucket r2 minio backblaze wasabi cloud", c("Endpoint", "S3_ENDPOINT"), c("Bucket", "S3_BUCKET"), c("Access key ID", "S3_ACCESS_KEY_ID"), s("Secret access key", "S3_SECRET_ACCESS_KEY")),
        kind("twilio", "Twilio credentials", "phone", "sms phone voice", c("Account SID", "TWILIO_ACCOUNT_SID"), s("Auth token", "TWILIO_AUTH_TOKEN"), hosts = listOf("api.twilio.com", "*.twilio.com")),
        kind("login", "Website login", "login", "website user password account sign in", c("Address", "LOGIN_URL"), c("User", "LOGIN_USER"), s("Password", "LOGIN_PASSWORD")),
        kind("database-url", "Database URL", "database", "postgres mysql redis mongodb sql connection", s("URL", "DATABASE_URL")),
        kind("database", "Database login", "database", "postgres mysql mariadb sql host", c("Host", "DB_HOST"), c("Port", "DB_PORT"), c("Name", "DB_NAME"), c("User", "DB_USER"), s("Password", "DB_PASSWORD")),
        kind("email", "E-mail (SMTP)", "mail", "smtp mail email", c("SMTP host", "SMTP_HOST"), c("Port", "SMTP_PORT"), c("User", "SMTP_USER"), s("Password", "SMTP_PASSWORD")),
        kind("oauth", "OAuth app", "oauth", "client id secret sign in", c("Client ID", "CLIENT_ID"), s("Client secret", "CLIENT_SECRET")),
        kind("webdav", "WebDAV login", "folder", "nextcloud files", c("Address", "WEBDAV_URL"), c("User", "WEBDAV_USER"), s("Password", "WEBDAV_PASSWORD")),
        kind("wifi", "Wi-Fi password", "wifi", "wlan network ssid", c("Network", "WIFI_SSID"), s("Password", "WIFI_PASSWORD")),

        kind("signing", "App signing", "android", "android keystore jks apk release debug", f("Keystore file", "KEYSTORE_FILE"), c("Alias", "KEY_ALIAS"), s("Store password", "KEYSTORE_PASSWORD"), s("Key password", "KEY_PASSWORD")),
        kind("google-service", "Google service account", "googlecloud", "json cloud gcp play firebase", f("JSON file", "GOOGLE_APPLICATION_CREDENTIALS")),
        kind("certificate", "TLS certificate", "certificate", "pem p12 pfx tls ssl", f("File", "CERT_FILE"), s("Password", "CERT_PASSWORD")),
        kind("wireguard", "WireGuard config", "wireguard", "vpn conf tunnel", f("Config file", "WIREGUARD_CONFIG")),
        kind("apple", "Apple signing key", "apple", "p8 app store connect ios", f("Key file (.p8)", "APPLE_KEY_FILE"), c("Key ID", "APPLE_KEY_ID"), c("Issuer ID", "APPLE_ISSUER_ID")),
        kind("kubernetes", "Kubernetes config", "kubernetes", "kubeconfig k8s kubectl", f("Config file", "KUBECONFIG")),
        kind("file", "Any file", "file", "upload secret file", f("File", "KEY_FILE")),

        kind(SSH, "SSH key", "ssh", "git server private device computer", KeyField("Private key", KeyField.SSH)),
        kind(OTHER, "Other", "key", "custom password secret", s("Key", "KEY")),
    )

    private val byId = all.associateBy { it.id }
    val other = byId.getValue(OTHER)
    /** "android" is what the scan of mttyd says of a keystore. */
    fun of(id: String): KeyKind = byId[if (id == "android") "signing" else id] ?: other

    /** The kind that a program means with [word]: its id or its title. */
    fun named(word: String): KeyKind? = word.trim().let { w -> all.firstOrNull { it.id.equals(w, true) || it.title.equals(w, true) } }

    /** The kind of an entry that has the fields [variables]: each of them is one of its fields, and its first secret is there. */
    fun by(variables: Collection<String>): KeyKind? =
        all.firstOrNull { k -> k.id != OTHER && variables.isNotEmpty() && k.fields.first { it.secret }.variable in variables && k.fields.map { it.variable }.containsAll(variables) }
}

private const val VARIABLE_MAX = 48
private val VARIABLE = Regex("[A-Z_][A-Z0-9_]{0,63}")

/** Names that Linux, a shell or a loader uses: a command that gets one of them would break, or run other code. */
private val TAKEN = setOf("PATH", "HOME", "USER", "LOGNAME", "SHELL", "PWD", "OLDPWD", "IFS", "ENV", "BASH_ENV", "PS1", "PS4", "PROMPT_COMMAND", "TERM", "LANG", "TMPDIR", "SHELLOPTS", "BASHOPTS", "PYTHONPATH", "PYTHONSTARTUP", "NODE_OPTIONS", "PERL5OPT", "RUBYOPT", "JAVA_TOOL_OPTIONS", "GIT_SSH_COMMAND", "GIT_ASKPASS", "EDITOR", "PAGER", "UID", "EUID")
private fun taken(name: String) = name in TAKEN || name.startsWith("LD_") || name.startsWith("GIT_CONFIG")

/** What is wrong with [name] as a variable, or null. */
internal fun variableProblem(name: String): String? = when {
    !VARIABLE.matches(name) -> "A variable name has only A-Z, 0-9 and _."
    taken(name) -> "Linux uses the name $name. Pick another one."
    else -> null
}

/** [text], for example the label of an agent, as a variable name that is not in [among]. */
internal fun variableOf(text: String, among: Collection<String> = emptyList()): String {
    val clean = text.uppercase(java.util.Locale.ROOT).replace(Regex("[^A-Z0-9]+"), "_").trim('_').take(VARIABLE_MAX).trim('_')
    val name = clean.ifEmpty { "KEY" }.let { if (it[0].isDigit() || taken(it)) "KEY_$it" else it }
    return generateSequence(1) { it + 1 }.map { if (it == 1) name else "${name}_$it" }.first { it !in among }
}

private const val FILE_NAME_MAX = 80

/** [text] as the name of the file that a command gets: one name with no path in it, that no shell command reads as an option. */
internal fun safeFileName(text: String): String = text.substringAfterLast('/').replace(Regex("""[^\p{L}\p{N}._@+ -]"""), "_").trim().take(FILE_NAME_MAX).trim()
    .let { if (it.startsWith("-")) "_" + it.drop(1) else it }.takeIf { it.isNotEmpty() && it.any { c -> c != '.' } } ?: "file"

private val ADDRESS_HOST_VARS = setOf("GITLAB_HOST", "SUPABASE_URL", "LOGIN_URL", "WEBDAV_URL")
private val LOCAL_TLDS = setOf("local", "localhost", "internal", "lan", "home", "arpa", "localdomain")
private val HOST_CHARS = Regex("[a-z0-9.-]+")

/** A public DNS name from [address], or null for IPs, local names, ports other than 443, and malformed text. */
internal fun publicHost(address: String): String? {
    val raw = address.trim().substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
    if (raw.isEmpty() || raw.startsWith("[")) return null
    val colon = raw.indexOf(':')
    val host = if (colon >= 0) {
        if (raw.substring(colon + 1) != "443") return null
        raw.substring(0, colon)
    } else raw
    val h = host.lowercase(java.util.Locale.ROOT).trimEnd('.')
    if (h.length > 253 || '.' !in h || !HOST_CHARS.matches(h)) return null
    val labels = h.split('.')
    if (labels.any { it.isEmpty() || it.length > 63 || it.startsWith('-') || it.endsWith('-') }) return null
    if (labels.last() in LOCAL_TLDS || labels.all { it.all(Char::isDigit) }) return null
    return h
}

/** Whether [host] matches an exact name or `*.suffix` [pattern]. */
internal fun hostMatches(host: String, pattern: String): Boolean {
    val h = host.lowercase(java.util.Locale.ROOT).trimEnd('.')
    val p = pattern.lowercase(java.util.Locale.ROOT).trimEnd('.')
    return if (p.startsWith("*.")) {
        val suffix = p.drop(1)
        h.endsWith(suffix) && h.length > suffix.length
    } else h == p
}

/** The https hosts for the secret tokens of [key], including any public address field in [contents]. */
internal fun hostsFor(key: StoredKey, contents: KeyContents): List<String> {
    val out = LinkedHashSet(KeyKinds.of(key.service).hosts)
    key.fields.forEachIndexed { i, f ->
        if (!f.secret && f.file == null && f.variable in ADDRESS_HOST_VARS && i < contents.values.size) {
            publicHost(String(contents.values[i]))?.let(out::add)
        }
    }
    return out.toList()
}
