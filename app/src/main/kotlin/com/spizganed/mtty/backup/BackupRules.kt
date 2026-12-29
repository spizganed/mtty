package com.spizganed.mtty.backup

import com.spizganed.mtty.platform.Logs
import java.io.File
import java.security.MessageDigest

/** Why something is not in the backup. [label] is what "What's inside" shows. */
enum class Why(val label: String) {
    Rebuild("Rebuilt by their tools"),
    Cache("Caches"),
    Program("Programs and SDKs"),
    SignIn("Sign-ins and keys"),
    KeyInside("Settings with a key"),
    You("Unticked by you"),
    System("Part of Ubuntu"),
    Unread("Could not be read"),
}

/** What git says of a folder: it holds files of the repo, a rule ignores the folder itself, a rule ignores the folder over it. */
class GitSays(val tracked: Boolean, val ignored: Boolean, val parentIgnored: Boolean)

/**
 * What goes into the backup ([PhoneBackup]). Every path is relative to the root of the Linux system ("root/projects/app").
 * [git] answers for many folders in repos at once: the folder to the top of its repo gives the folder to what git says. A folder with no
 * answer (git cannot run) stays in.
 *
 * It runs for each of some 500,000 files, and a regex is slow on Android: a cheap look at the text comes before each one.
 */
class BackupRules(val signIns: Boolean, private val unticked: Set<String> = emptySet(), private val git: (Map<String, String>) -> Map<String, GitSays> = { emptyMap() }) {
    /** The answers of [git]: the scan and the writing decide the same. */
    private val asked = HashMap<String, GitSays?>()

    /** True when only git can say if the folder [rel] of a repo is build output, and it was not asked yet: [ask] comes before [why]. */
    fun mustAsk(rel: String, inRepo: Boolean) = inRepo && rel.substringAfterLast('/') in BUILD_NAMES && rel !in asked && rel !in unticked && !inGitDir(rel)

    /** Asks git for all of [folders] (each with the top of its repo). One start of a program in Linux takes as long as thousands of files. */
    fun ask(folders: Map<String, String>) { val said = git(folders); for (f in folders.keys) asked[f] = said[f] }

    /**
     * The reason to leave [rel] out, or null. [names]: what is in it when it is a folder, else null. [siblings]: the names beside it.
     * [inRepo]: a folder over it holds a .git.
     */
    fun why(rel: String, names: Set<String>?, siblings: Set<String>, inRepo: Boolean): Why? {
        if (rel in unticked) return Why.You
        val h = homePath(rel)
        val name = rel.substringAfterLast('/')
        if (h != null && h in OWN_STATE) return Why.System
        if (inGitDir(rel)) return null // a branch can have any name
        if (names != null) {
            if (name in REBUILD || "pyvenv.cfg" in names) return Why.Rebuild
            if (name in BUILD_NAMES && isBuildOutput(rel, siblings, inRepo)) return Why.Rebuild
            if (h != null && h.isNotEmpty()) {
                if (h in PROGRAMS || '/' !in h && SDK.matches(h) || h.startsWith(".hermes/") && HERMES_PROGRAM.matches(h)) return Why.Program
                if (h in CACHES || h.startsWith(".claude") && CLAUDE_CACHE.matches(h)) return Why.Cache
            }
        }
        // The folders over it were asked before: the walk does not enter one that stays out.
        return if (!signIns && named(rel, names != null)) Why.SignIn else null
    }

    /** A folder named build, target, dist or out goes only with proof: a real source folder can have that name. */
    private fun isBuildOutput(rel: String, siblings: Set<String>, inRepo: Boolean): Boolean {
        val beside = siblings.any { it in BUILD_FILES }
        if (!inRepo) return beside
        val g = asked[rel] ?: return false
        // Below an ignored folder (the private notes of a project) "ignored" says nothing about this one.
        return !g.tracked && if (g.parentIgnored) beside else g.ignored
    }

    companion object {
        val REBUILD = setOf("node_modules", ".venv", "__pycache__", ".gradle")
        val BUILD_NAMES = setOf("build", "target", "dist", "out")
        private val BUILD_FILES = setOf(
            "Cargo.toml", "build.gradle", "build.gradle.kts", "package.json", "CMakeLists.txt", "pom.xml", "pyproject.toml", "setup.py",
            "pubspec.yaml", "meson.build", "build.sbt",
        )
        /** The link of this install: a restore must not bring the one of another phone. */
        private val OWN_STATE = setOf(".config/mtty/token", ".config/mtty/mttyd.port")
        private val PROGRAMS = setOf(
            ".rustup", ".cargo/bin", ".nvm", ".volta", ".bun", ".deno", ".pyenv", ".sdkman", ".fnm", "go/pkg", "go/bin", "Android/Sdk", ".local/lib",
            ".local/pipx", ".local/share/pipx", ".local/share/uv", ".local/share/pnpm", ".local/share/claude", ".opencode/bin", ".omp/natives",
            ".vscode-server", ".cursor-server", ".local/share/mtty/lfm3", ".local/share/mtty/browser",
            // The agents that mtty installs (apAgentDefs in mttyd): what their installers and updaters bring back. npm has the others.
            ".local/share/cursor-agent", ".grok/bin", ".grok/downloads", ".codex/packages", ".local/share/opencode/bin",
            ".gemini/antigravity-cli/bin", ".gemini/antigravity-cli/builtin", ".gemini/antigravity-cli/updater",
            ".config/mtty/omp-agent/natives", ".config/mtty/omp-agent/bin", ".config/mtty/pi-agent/bin", ".omp/agent/bin", ".pi/agent/bin",
        )
        /** Its program, its Python and its tools. Settings, memories, skills, sessions and state.db stay in. */
        private val HERMES_PROGRAM = Regex("""\.hermes/(hermes-agent(\.broken-.*)?|installs|tools)""")
        private val SDK = Regex("android-(sdk|ndk)[^/]*|ndk")
        private val CACHES = setOf(
            ".cache", ".npm", ".cargo/registry", ".cargo/git", ".m2/repository", ".pnpm-store", ".yarn/cache", ".local/share/Trash", ".local/share/mtty/cache",
            ".config/mtty/logs", ".omp/logs", ".hermes/cache", ".codex/tmp", ".codex/.tmp", ".codex/log", ".local/share/opencode/log",
            ".gemini/antigravity-cli/cache", ".gemini/antigravity-cli/log", ".gemini/antigravity-cli/crashes",
        )
        private val CLAUDE_CACHE = Regex("""\.claude[^/]*/(cache|downloads|telemetry|shell-snapshots|paste-cache|session-env)""")

        /** The path in a home folder: "root/x" and "home/me/x" give "x". Null outside a home folder. */
        internal fun homePath(rel: String): String? = when {
            rel == "root" -> ""
            rel.startsWith("root/") -> rel.substring(5)
            rel.startsWith("home/") -> rel.substring(5).substringAfter('/', "")
            else -> null
        }

        /** In the folder of a git repo: .git, or a bare one (app.git). Its names are branches and hashes, never logins. */
        internal fun inGitDir(rel: String) = ".git/" in rel || rel.endsWith("/.git") || rel == ".git"

        /** The files of people, where a name with "token" in it is mostly code: every folder of the home without a dot, and the texts of the agents. */
        internal fun isWork(rel: String): Boolean {
            val h = homePath(rel) ?: return false
            return h.isNotEmpty() && !h.startsWith(".") || AGENT_TEXTS.containsMatchIn(h)
        }
        private val AGENT_TEXTS = Regex("""^\.(claude[^/]*|codex|gemini(/config)?|omp|pi|opencode|hermes|agents|config/opencode|config/mtty/(omp|pi)-agent)/(agent/)?(projects|skills|plugins|agents|commands|prompts|rules|sessions|memories)/.""")

        /** Names that hold a login or a key in every folder. */
        private val LOGIN_FILES = setOf(
            ".netrc", ".npmrc", ".pypirc", ".git-credentials", ".claude.json", "auth.json", "auth.json.lock", "agent.db", "keystore.properties", ".htpasswd",
            ".dev.vars", ".vault-token", ".pgpass", ".modal.toml", "oauth_creds.json",
        )
        private val SSH_KEY = Regex("""id_(rsa|dsa|ecdsa|ed25519)[^.]*(\.(bak|old))?""")
        private val KEY_FILES = setOf("pem", "key", "p8", "p12", "pfx", "jks", "keystore", "ppk", "kdbx")
        /** [name] in small letters. */
        private fun isPrivateKey(name: String) = name.lastIndexOf('.') > 0 && name.substringAfterLast('.') in KEY_FILES || name.startsWith("id_") && SSH_KEY.matches(name)
        private val ENV = Regex("""\.env(\..+)?|.+\.env""", RegexOption.IGNORE_CASE)
        private val ENV_SAMPLE = Regex(""".*\.(example|sample|template|dist)""", RegexOption.IGNORE_CASE)
        private val LOGIN_FOLDERS = setOf(".gnupg", ".aws", ".azure", ".kube", ".password-store")

        /** In a project a name with one of these words is a login only when the file holds data, not code. */
        private val WORK_WORDS = setOf("token", "tokens", "secret", "secrets", "credential", "credentials")
        private val DATA = setOf("", "txt", "json", "yml", "yaml", "toml", "ini", "cfg", "conf", "properties", "enc", "b64", "dat", "bin", "tfvars") + WORK_WORDS

        /** In the dot folders of the home every name with one of these words goes. */
        private val HOME_WORDS = WORK_WORDS + setOf("oauth", "auth", "cookie", "cookies", "password", "passwords", "key", "keys", "apikey", "apikeys", "keystore", "keyring", "keyrings", "login", "logins")

        /** Folders and files of the home that hold logins under a name that does not say so. */
        private val LOGIN_PATHS = Regex(
            """\.docker/config\.json|\.wrangler|\.cloudflared|\.kaggle|\.yarnrc\.yml|\.my\.cnf|\.s3cfg|\.boto|\.databrickscfg|\.fly|\.terraform\.d|\.mozilla|\.thunderbird|\.pki|\.vnc|""" +
                """\.smbcredentials|\.android/adbkey.*|\.m2/settings.*\.xml|\.gemini/google_accounts\.json|\.local/state/tailscale|""" +
                """\.local/share/(tailscale|keyrings|python_keyring|kwalletd)|""" +
                """\.config/(gcloud|rclone|gh/hosts\.yml|hub|glab-cli|op|containers|cloudflare|\.wrangler|configstore|kaggle|colab-cli|chromium|google-chrome[^/]*|BraveSoftware|discord|mtty/web\.json)""",
            RegexOption.IGNORE_CASE,
        )
        private val ETC_LOGINS = Regex("""g?shadow-?|ssh/ssh_host_.*_key|ssl/private|apt/auth\.conf(\.d)?|wireguard|NetworkManager/system-connections""")

        /**
         * True when [rel], or a folder over it, is a login, a key or a token by its name: the class list of the small backup
         * ([SmallBackup.SECRETS]) and more. The finished archive is checked with it again. [folders]: the answers so far, for many files.
         */
        fun isSignIn(rel: String, dir: Boolean, folders: MutableMap<String, Boolean> = HashMap()): Boolean {
            if (inGitDir(rel)) return false
            val over = rel.substringBeforeLast('/', "")
            return over.isNotEmpty() && folders.getOrPut(over) { isSignIn(over, true, folders) } || named(rel, dir)
        }

        private fun named(rel: String, dir: Boolean): Boolean {
            val name = rel.substringAfterLast('/')
            val h = homePath(rel)
            if (h == null) return rel.startsWith("etc/") && (ETC_LOGINS.matches(rel.substring(4)) || !dir && (isPrivateKey(name.lowercase()) || SmallBackup.isSecret(name)))
            if (h.isEmpty() || rel == "home") return false
            // Of .ssh only what is no key by its name: a private key can have any name.
            if (rel.regionMatches(rel.length - name.length - 6, "/.ssh/", 0, 6)) return !(name == "config" || name.startsWith("known_hosts") || name == "authorized_keys" || name.endsWith(".pub"))
            if (dir && name in LOGIN_FOLDERS) return true
            val small = name.lowercase()
            if (!dir && (small in LOGIN_FILES || isPrivateKey(small) || ".env" in small && ENV.matches(small) && !ENV_SAMPLE.matches(small))) return true
            if (isWork(rel)) return !dir && small.substringAfterLast('.', "") in DATA && hasWord(small, WORK_WORDS)
            return LOGIN_PATHS.matches(h) || hasWord(small, HOME_WORDS) || SmallBackup.isSecret(if (dir) "$h/" else h)
        }

        /** True when one of the parts of [name] between other signs than a-z and 0-9 is in [words]. */
        private fun hasWord(name: String, words: Set<String>): Boolean {
            var from = 0
            for (i in 0..name.length) {
                if (i < name.length && (name[i] in 'a'..'z' || name[i] in '0'..'9')) continue
                if (i > from && name.substring(from, i) in words) return true
                from = i + 1
            }
            return false
        }

        /** A git config can hold a login in the address of a remote (https://me:token@host) or in a header. */
        internal fun mayHoldUrlLogin(rel: String) = rel.endsWith("/.gitconfig") || rel.endsWith("/.config/git/config") || rel.endsWith("/config") && inGitDir(rel)
        private val URL_LOGIN = Regex("""https?://[^/\s@]+@|extraheader""", RegexOption.IGNORE_CASE)
        internal fun holdsUrlLogin(f: File) = f.length() < 1 shl 20 && URL_LOGIN.containsMatchIn(f.readText())

        /** Settings, also a copy of them ("config.toml.bak"), and what a shell reads at its start. */
        private val SETTINGS = Regex("""(.+\.)?(json[c5]?|toml|ya?ml|ini|cfg|conf|config|properties|fish)([.~-].*)?|\.(bash(rc|_profile|_login|_aliases)|profile|zsh(rc|env)|zprofile|zlogin|envrc)([.~-].*)?""")
        /** The settings of an agent in a project. */
        internal val AGENT_SETTINGS = setOf(".mcp.json", "opencode.json", "opencode.jsonc", "mcp.json", "settings.json", "settings.local.json", "config.toml", ".envrc")

        /** True when [rel] is a settings file, where a person or a tool can put a key: [holdsKey] looks into it. Chats and the code of projects are not asked. */
        internal fun mayHoldKey(rel: String): Boolean {
            val h = homePath(rel) ?: return false
            val name = h.substringAfterLast('/')
            val agent = name in AGENT_SETTINGS
            if (!agent && (!h.startsWith(".") || !SETTINGS.matches(name.lowercase())) || inGitDir(rel)) return false
            if (isWork(rel)) return agent && (name.startsWith(".") || name.startsWith("opencode") || h.substringBeforeLast('/', "").substringAfterLast('/').startsWith("."))
            return !h.startsWith(".local/") && h.count { it == '/' } < 5
        }

        /** What names a key and holds none: a variable, the start of a command, a number, and the token of mtty, which works only in this install. */
        private val NO_KEY = Regex(
            """\$\{\w+(:-)?\}|\$\(|(?<==)`|\{(env|file):[^}]*\}|(?<=["'=:\s])\$(env:)?[A-Za-z_]\w*(?=["'\s,}]|$)|X-Mtty-Token["']?\s*[:=]\s*["']?[^\s"',}]*|[:=]\s*-?\d[\d.eE+-]*(?=\s*([,}\]]|$))""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE),
        )
        private const val VALUE = """["']?\s*[:=]\s*["']?[^\s"',;}\]]{6,}"""
        /** More than the words of [Logs.redact]. */
        private val KEYS = listOf(
            Regex("""authorization["']?\s*[:=,]\s*["']?((bearer|basic|token|bot)\s+)?+[^\s"',;}\]]{6,}""", RegexOption.IGNORE_CASE),
            Regex("""(private|secret|access|auth|encryption|signing)[_-]?key$VALUE""", RegexOption.IGNORE_CASE),
            Regex("""_(KEY|PAT|PASS|PASSWD|PWD)$VALUE"""),
            Regex("""--?[\w-]{0,40}(token|secret|password|passwd|api-?key)["']?(\s*[,=]\s*|\s+)["']?(?!-)[^\s"',;\]]{6,}""", RegexOption.IGNORE_CASE),
            Regex("""https?://[^/\s@"',]+@|[?&](key|auth|sig)=[^\s"'&]{6,}""", RegexOption.IGNORE_CASE),
        )
        internal fun holdsKey(f: File) = f.length() < 4 shl 20 && holdsKey(f.readText())
        internal fun holdsKey(settings: String): Boolean {
            val text = NO_KEY.replace(settings.replace("\\\"", "\""), "\"\"")
            return KEYS.any { it.containsMatchIn(text) } || Logs.redact(text) != text
        }

        /** Made by Linux itself or by the app at each start: they do not belong on another system. */
        private val ETC_MADE = Regex(
            """ld\.so\.cache|mtab|resolv\.conf|hosts|hostname|machine-id|\.pwd\.lock|(passwd|group|shadow|gshadow|subuid|subgid)-|alternatives(/.*)?|ssl/certs(/.*)?|ca-certificates\.conf|rc.\.d(/.*)?|.*\.(dpkg|ucf)-[^/]*""",
        )

        /**
         * The files of /etc (and the keys of package sources) that the user or a program changed or added: a file whose sum differs from
         * its package, and a file of no package. It reads the lists of dpkg, so it works when Linux does not start. A system without
         * dpkg gives all of /etc.
         */
        fun changedEtc(root: File): List<String> {
            val sums = HashMap<String, String>()
            val owned = HashSet<String>()
            File(root, "var/lib/dpkg/status").takeIf { it.isFile }?.useLines { lines ->
                var conf = false
                for (l in lines) {
                    if (!l.startsWith(" ")) { conf = l == "Conffiles:"; continue }
                    if (conf) l.trim().split(' ').let { if (it.size > 1) sums[it[0].trimStart('/')] = it[1] }
                }
            }
            File(root, "var/lib/dpkg/info").listFiles()?.forEach { f ->
                if (f.name.endsWith(".list")) f.forEachLine { if (it.startsWith("/etc/") || it.startsWith("/usr/share/keyrings/")) owned += it.substring(1) }
                if (f.name.endsWith(".md5sums")) f.forEachLine { l -> l.substringAfter("  ", "").let { if (it.startsWith("etc/")) sums[it] = l.substringBefore(' ') } }
            }
            val out = ArrayList<String>()
            fun visit(rel: String) {
                if (rel.startsWith("etc/") && ETC_MADE.matches(rel.substring(4))) return
                val f = File(root, rel)
                val link = java.nio.file.Files.isSymbolicLink(f.toPath())
                if (!link && f.isDirectory) { f.list()?.sorted()?.forEach { visit("$rel/$it") }; return }
                val sum = sums[rel]
                if (if (sum != null && !link) f.isFile && md5(f) != sum else sum == null && rel !in owned) out += rel
            }
            visit("etc")
            if (owned.isNotEmpty()) visit("usr/share/keyrings")
            return out
        }

        private fun md5(f: File): String? = runCatching {
            MessageDigest.getInstance("MD5").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        }.getOrNull()
    }
}
