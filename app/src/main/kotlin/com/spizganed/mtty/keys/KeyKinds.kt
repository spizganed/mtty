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

/** A service or a shape. It only prefills a form. [icon]: a brand mark. [words]: what else a person may type for it. A field with an empty file name waits for a file. */
class KeyKind(val id: String, val title: String, val icon: String?, val words: String, val fields: List<KeyField>)

/** What an entry can be. A new service is one line. */
object KeyKinds {
    const val OTHER = "other"
    const val SSH = "ssh"

    private fun s(label: String, variable: String) = KeyField(label, variable)
    /** Shown in clear. */
    private fun c(label: String, variable: String) = KeyField(label, variable, secret = false)
    private fun f(label: String, variable: String) = KeyField(label, variable, file = "")
    private fun kind(id: String, title: String, words: String, vararg fields: KeyField, icon: String? = null) = KeyKind(id, title, icon, words, fields.toList())
    private fun token(id: String, title: String, variable: String, icon: String? = null, words: String = "") = kind(id, title, "token api key $words", s("Token", variable), icon = icon)

    val all: List<KeyKind> = listOf(
        token("github", "GitHub", "GITHUB_TOKEN", "github", "git"),
        kind("gitlab", "GitLab", "token git", s("Token", "GITLAB_TOKEN"), c("Address of your own server", "GITLAB_HOST"), icon = "gitlab"),
        token("huggingface", "Hugging Face", "HF_TOKEN", words = "hf"),
        token("npm", "npm", "NPM_TOKEN"),
        token("pypi", "PyPI", "PYPI_TOKEN", words = "python"),
        kind("docker", "Docker Hub", "token container", c("User", "DOCKER_USERNAME"), s("Token", "DOCKER_PASSWORD")),
        kind("cloudflare", "Cloudflare", "token", s("Token", "CLOUDFLARE_API_TOKEN"), c("Account ID", "CLOUDFLARE_ACCOUNT_ID")),
        token("vercel", "Vercel", "VERCEL_TOKEN"),
        token("netlify", "Netlify", "NETLIFY_AUTH_TOKEN"),
        kind("supabase", "Supabase", "token database", c("Project address", "SUPABASE_URL"), s("Service key", "SUPABASE_SERVICE_ROLE_KEY"), s("Access token", "SUPABASE_ACCESS_TOKEN")),
        token("firebase", "Firebase", "FIREBASE_TOKEN", words = "google"),
        token("stripe", "Stripe", "STRIPE_API_KEY", words = "payment"),
        token("telegram", "Telegram bot", "TELEGRAM_BOT_TOKEN"),
        token("discord", "Discord bot", "DISCORD_BOT_TOKEN"),
        token("slack", "Slack", "SLACK_TOKEN", words = "bot"),
        token("tailscale", "Tailscale", "TS_AUTHKEY", words = "vpn"),
        token("openai", "OpenAI", "OPENAI_API_KEY", "openai", "gpt codex"),
        token("anthropic", "Anthropic", "ANTHROPIC_API_KEY", "claude", "claude"),
        token("gemini", "Google Gemini", "GEMINI_API_KEY", "gemini", "ai studio"),
        token("google", "Google API key", "GOOGLE_API_KEY", words = "maps"),
        token("openrouter", "OpenRouter", "OPENROUTER_API_KEY", "openrouter"),
        token("deepseek", "DeepSeek", "DEEPSEEK_API_KEY", "deepseek"),
        token("groq", "Groq", "GROQ_API_KEY"),
        token("mistral", "Mistral", "MISTRAL_API_KEY", "mistral"),
        token("xai", "xAI", "XAI_API_KEY", "xai", "grok"),
        token("perplexity", "Perplexity", "PERPLEXITY_API_KEY"),
        token("elevenlabs", "ElevenLabs", "ELEVENLABS_API_KEY", words = "voice"),
        token("replicate", "Replicate", "REPLICATE_API_TOKEN"),
        token("fal", "fal", "FAL_KEY", words = "image"),
        token("tavily", "Tavily", "TAVILY_API_KEY", words = "search"),
        token("brave", "Brave Search", "BRAVE_API_KEY"),
        token("sentry", "Sentry", "SENTRY_AUTH_TOKEN"),
        token("linear", "Linear", "LINEAR_API_KEY"),
        token("notion", "Notion", "NOTION_TOKEN"),
        token("sendgrid", "SendGrid", "SENDGRID_API_KEY", words = "mail"),

        kind("aws", "AWS", "amazon cloud", c("Access key ID", "AWS_ACCESS_KEY_ID"), s("Secret access key", "AWS_SECRET_ACCESS_KEY"), c("Region", "AWS_REGION")),
        kind("s3", "S3 storage", "bucket r2 minio backblaze wasabi", c("Endpoint", "S3_ENDPOINT"), c("Bucket", "S3_BUCKET"), c("Access key ID", "S3_ACCESS_KEY_ID"), s("Secret access key", "S3_SECRET_ACCESS_KEY")),
        kind("twilio", "Twilio", "sms phone", c("Account SID", "TWILIO_ACCOUNT_SID"), s("Auth token", "TWILIO_AUTH_TOKEN")),
        kind("login", "Login", "website user password account", c("Address", "LOGIN_URL"), c("User", "LOGIN_USER"), s("Password", "LOGIN_PASSWORD")),
        kind("database-url", "Database URL", "postgres mysql redis mongodb sql", s("URL", "DATABASE_URL")),
        kind("database", "Database", "postgres mysql mariadb sql", c("Host", "DB_HOST"), c("Port", "DB_PORT"), c("Name", "DB_NAME"), c("User", "DB_USER"), s("Password", "DB_PASSWORD")),
        kind("email", "E-mail", "smtp mail", c("SMTP host", "SMTP_HOST"), c("Port", "SMTP_PORT"), c("User", "SMTP_USER"), s("Password", "SMTP_PASSWORD")),
        kind("oauth", "OAuth app", "client id secret sign in", c("Client ID", "CLIENT_ID"), s("Client secret", "CLIENT_SECRET")),
        kind("webdav", "WebDAV", "nextcloud files", c("Address", "WEBDAV_URL"), c("User", "WEBDAV_USER"), s("Password", "WEBDAV_PASSWORD")),
        kind("wifi", "Wi-Fi", "wlan network", c("Network", "WIFI_SSID"), s("Password", "WIFI_PASSWORD")),

        kind("signing", "App signing", "android keystore jks apk", f("Keystore file", "KEYSTORE_FILE"), c("Alias", "KEY_ALIAS"), s("Store password", "KEYSTORE_PASSWORD"), s("Key password", "KEY_PASSWORD")),
        kind("google-service", "Google service account", "json cloud gcp play firebase", f("JSON file", "GOOGLE_APPLICATION_CREDENTIALS")),
        kind("certificate", "Certificate", "pem p12 pfx tls ssl", f("File", "CERT_FILE"), s("Password", "CERT_PASSWORD")),
        kind("wireguard", "WireGuard", "vpn conf", f("Config file", "WIREGUARD_CONFIG")),
        kind("apple", "Apple key", "p8 app store connect ios", f("Key file (.p8)", "APPLE_KEY_FILE"), c("Key ID", "APPLE_KEY_ID"), c("Issuer ID", "APPLE_ISSUER_ID")),
        kind("kubernetes", "Kubeconfig", "kubernetes k8s kubectl", f("Config file", "KUBECONFIG")),
        kind("file", "Any file", "upload", f("File", "KEY_FILE")),

        kind(SSH, "SSH key", "git server private", KeyField("Private key", KeyField.SSH)),
        kind(OTHER, "Other", "custom password secret", s("Key", "KEY")),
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
