package com.spizganed.mtty
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.userland.TarExtract

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.FileTime
import java.util.zip.GZIPInputStream

/** The new backup ([PhoneBackup]) without a phone: the rules, the tar, the zip, and a round trip that real tools open. */
class PhoneBackupTest {
    @get:Rule val tmp = TemporaryFolder()

    private val pass = "correct horse 7".toCharArray()

    /** Os.lstat is a stub in unit tests. */
    private fun stat(f: File): Stat? = runCatching {
        val a = Files.readAttributes(f.toPath(), "unix:mode,size,lastModifiedTime,nlink,ino,dev", LinkOption.NOFOLLOW_LINKS)
        Stat(a["mode"] as Int, a["size"] as Long, (a["lastModifiedTime"] as FileTime).toMillis() / 1000, if (a["nlink"] as Int > 1 && !f.isDirectory) "${a["dev"]}:${a["ino"]}" else null)
    }.getOrNull()

    private fun put(root: File, path: String, text: String = "x"): File = File(root, path).apply { parentFile!!.mkdirs(); writeText(text) }

    private class Made(val bytes: ByteArray, val entries: Int, val notes: List<String>, val scan: BackupWalk.Scan)

    private fun make(root: File, password: CharArray? = null, rules: BackupRules = BackupRules(false), snapshots: Map<String, File> = emptyMap(), stat: (File) -> Stat? = ::stat): Made {
        val walk = BackupWalk(root, rules, stat)
        val scan = walk.scan()
        val m = Manifest("3.9.0", 1_800_000_000_000, "Ubuntu", rules.signIns, scan.files, scan.bytes, scan.workLeft, scan.left)
        val out = ByteArrayOutputStream()
        val (n, notes) = BackupArchive.write(out, password, m, walk, mapOf(Manifest.PREFS to "{}".toByteArray()), snapshots, stat) {}
        return Made(out.toByteArray(), n, notes, scan)
    }

    private fun names(b: ByteArray): List<String> {
        val base = File("/b")
        return ArrayList<String>().also { l -> TarExtract.check(GZIPInputStream(b.inputStream()), base) { f, _ -> l += f.path.removePrefix("/b/") } }
    }

    private fun has(tool: String) = System.getenv("PATH").orEmpty().split(':').any { File(it, tool).canExecute() }
    private fun sh(dir: File, vararg cmd: String): Pair<Int, String> {
        val p = ProcessBuilder(*cmd).directory(dir).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        return p.waitFor() to out
    }

    /** A home with one of everything. */
    private fun home(): File {
        val root = tmp.newFolder()
        put(root, "root/projects/app/src/main.kt", "fun main() {}")
        put(root, "root/projects/app/run.sh", "#!/bin/sh").setExecutable(true)
        put(root, "root/projects/app/žluťoučký kůň 🐈.txt", "cat")
        put(root, "root/projects/" + "long-folder-name/".repeat(12) + "file with a long name.md", "deep")
        File(root, "root/projects/app/empty").mkdirs()
        Files.createSymbolicLink(File(root, "root/projects/app/link").toPath(), java.nio.file.Paths.get("src/main.kt"))
        Files.createLink(File(root, "root/projects/app/twin.kt").toPath(), File(root, "root/projects/app/src/main.kt").toPath())
        put(root, "root/.claude/projects/-root-projects-my-token-app/5e2f.jsonl", "chat")
        return root
    }

    @Test fun realTarGetsEverythingBack() {
        assumeTrue(has("tar"))
        val root = home()
        val made = make(root)
        val dir = tmp.newFolder()
        val file = File(dir, "b.tar.gz").apply { writeBytes(made.bytes) }
        val (code, list) = sh(dir, "tar", "-tzf", file.path)
        assertEquals(list, 0, code)
        assertTrue(list.startsWith("mtty-backup/manifest.json"))
        assertEquals("", sh(dir, "tar", "-xpzf", file.path).second)
        val app = File(dir, "ubuntu/root/projects/app")
        assertEquals("cat", File(app, "žluťoučký kůň 🐈.txt").readText())
        assertEquals("deep", File(dir, "ubuntu/root/projects/" + "long-folder-name/".repeat(12) + "file with a long name.md").readText())
        assertTrue(File(app, "empty").isDirectory)
        assertEquals("src/main.kt", Files.readSymbolicLink(File(app, "link").toPath()).toString())
        assertEquals(stat(File(app, "twin.kt"))!!.node, stat(File(app, "src/main.kt"))!!.node)
        for (p in listOf("run.sh", "src/main.kt", "empty")) assertEquals(p, stat(File(root, "root/projects/app/$p"))!!.mode, stat(File(app, p))!!.mode)
        assertEquals(stat(File(root, "root/projects/app/run.sh"))!!.mtime, stat(File(app, "run.sh"))!!.mtime)
    }

    @Test fun ourExtractGetsTheFilesBack() {
        val made = make(home(), pass)
        val dir = tmp.newFolder()
        // Os is a stub here, so TarExtract makes no symbolic link and sets no mode: realTarGetsEverythingBack looks at those.
        TarExtract.extract(BackupArchive.open(made.bytes.inputStream(), pass).tar, dir, emptyList(), lenient = true)
        assertEquals("fun main() {}", File(dir, "ubuntu/root/projects/app/twin.kt").readText())
        assertEquals("cat", File(dir, "ubuntu/root/projects/app/žluťoučký kůň 🐈.txt").readText())
        assertTrue(File(dir, "ubuntu/root/projects/app/empty").isDirectory)
    }

    @Test fun sevenZipOpensTheLockedBackup() {
        assumeTrue(has("7z"))
        val made = make(home(), pass)
        val dir = tmp.newFolder()
        val file = File(dir, "b.zip").apply { writeBytes(made.bytes) }
        val (code, said) = sh(dir, "7z", "t", "-p" + String(pass), file.path)
        assertTrue(said, code == 0 && "Everything is Ok" in said)
        assertTrue(sh(dir, "7z", "l", "-slt", file.path).second.contains("AES-256"))
        assertTrue(sh(dir, "7z", "t", "-pwrong", file.path).first != 0)
        assertEquals(0, sh(dir, "7z", "x", "-p" + String(pass), file.path).first)
        assertTrue(names(File(dir, "mtty-backup.tar.gz").readBytes()).contains("ubuntu/root/projects/app/src/main.kt"))
        if (has("python3")) assertEquals("mtty-backup.tar.gz", sh(dir, "python3", "-I", "-c", "import zipfile,sys; print(zipfile.ZipFile(sys.argv[1]).namelist()[0])", file.path).second.trim())
    }

    @Test fun proveFindsEveryDamage() {
        for (p in listOf(null, pass)) {
            val made = make(home(), p)
            fun prove(b: ByteArray, n: Int = made.entries) = BackupArchive.prove(b.inputStream(), p, "ubuntu", false, n)
            prove(made.bytes)
            assertThrows(IOException::class.java) { prove(made.bytes, made.entries + 1) }
            for (cut in listOf(1, 5, 200, made.bytes.size / 2)) assertThrows("cut $cut", IOException::class.java) { prove(made.bytes.copyOf(made.bytes.size - cut)) }
            for (at in listOf(made.bytes.size / 3, made.bytes.size / 2)) {
                val hurt = made.bytes.copyOf().also { it[at] = (it[at] + 1).toByte() }
                // A gzip can say the same bytes in more than one way: now and then a changed one still gives the same files, and that is no damage.
                fun tar(b: ByteArray) = java.util.zip.GZIPInputStream(b.inputStream()).readBytes()
                if (p == null && runCatching { tar(hurt).contentEquals(tar(made.bytes)) }.getOrDefault(false)) prove(hurt)
                else assertThrows("byte $at", IOException::class.java) { prove(hurt) }
            }
        }
        val locked = make(home(), pass).bytes
        assertEquals("Wrong password.", assertThrows(IOException::class.java) { BackupArchive.open(locked.inputStream(), "not this one".toCharArray()) }.message)
    }

    @Test fun kindsAndManifest() {
        val open = make(home()); val locked = make(home(), pass)
        assertEquals(PhoneBackup.Kind.New, PhoneBackup.kind { open.bytes.inputStream() })
        assertEquals(PhoneBackup.Kind.Locked, PhoneBackup.kind { locked.bytes.inputStream() })
        assertEquals(PhoneBackup.Kind.OldLocked, PhoneBackup.kind { "MEOWBAK2....".byteInputStream() })
        assertEquals(PhoneBackup.Kind.OldPlain, PhoneBackup.kind { "MTTYPLN1....".byteInputStream() })
        assertEquals(PhoneBackup.Kind.Unknown, PhoneBackup.kind { "hi".byteInputStream() })
        val small = ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { TarWriter(it).run { bytes(".cache/mtty-small/RESTORE.txt", ByteArray(3)); finish() } } }.toByteArray()
        assertEquals(PhoneBackup.Kind.Small, PhoneBackup.kind { small.inputStream() })
        val m = Manifest.read(BackupArchive.open(locked.bytes.inputStream(), pass).tar)!!
        assertEquals("Ubuntu", m.system); assertEquals(1, m.format); assertFalse(m.signIns)
        assertEquals(m.json().toString(), Manifest.of(JSONObject(m.json().toString())).json().toString())
        val bad = ByteArray(512).apply {
            Manifest.NAME.toByteArray(Charsets.US_ASCII).copyInto(this, 0)
            "-1".toByteArray(Charsets.US_ASCII).copyInto(this, 124)
        }
        assertNull(Manifest.read(bad.inputStream()))
    }

    @Test fun moreThan8GbHasTheRightHeader() {
        val out = ByteArrayOutputStream()
        class Stop : RuntimeException()
        val size = 20L shl 30
        assertThrows(Stop::class.java) { TarWriter(out).file("big", Stat(0x8000, size, 1), object : InputStream() { override fun read(): Int = throw Stop() }) }
        var seen = 0L
        runCatching { TarExtract.extract(out.toByteArray().inputStream(), File("/b"), emptyList(), dry = { _, n, _ -> seen = n }) }
        assertEquals(size, seen)
    }

    @Test fun aFileThatChangesWhileItIsReadKeepsTheArchiveWhole() {
        val root = tmp.newFolder()
        put(root, "root/projects/a", "12345"); put(root, "root/projects/b", "12345"); put(root, "root/projects/c", "last")
        val lie = { f: File -> stat(f)?.let { s -> when (f.name) { "a" -> Stat(s.mode, 9, s.mtime); "b" -> Stat(s.mode, 2, s.mtime); else -> s } } }
        val made = make(root, stat = lie)
        assertEquals(2, made.notes.size)
        BackupArchive.prove(made.bytes.inputStream(), null, "ubuntu", false, made.entries)
        val dir = tmp.newFolder()
        TarExtract.extract(GZIPInputStream(made.bytes.inputStream()), dir, emptyList(), lenient = true)
        assertArrayEquals("12345".toByteArray() + ByteArray(4), File(dir, "ubuntu/root/projects/a").readBytes())
        assertEquals("12", File(dir, "ubuntu/root/projects/b").readText())
        assertEquals("last", File(dir, "ubuntu/root/projects/c").readText())
        assertTrue(File(dir, "mtty-backup/changed.txt").readText().contains("root/projects/a"))
    }

    @Test fun foldersThatToolsMakeAgainStayOut() {
        val root = tmp.newFolder()
        for (p in listOf("node_modules/x.js", ".venv/a", "sub/__pycache__/a.pyc", ".gradle/a", "myenv/pyvenv.cfg", "target/debug/a", "ui/dist/a")) put(root, "root/projects/a/$p")
        put(root, "root/projects/a/Cargo.toml"); put(root, "root/projects/a/ui/package.json")
        put(root, "root/projects/a/wintarget/CACHEDIR.TAG", "Signature: 8a477f597d28d172789f06886806bc55\n# cargo"); put(root, "root/projects/a/wintarget/big")
        put(root, "root/projects/a/notes/CACHEDIR.TAG", "my own text"); put(root, "root/projects/a/notes/n")
        // The same names with no build file beside them, and no repo: they are the user's.
        for (n in BackupRules.BUILD_NAMES) put(root, "root/projects/b/$n/own.txt")
        val made = make(root)
        val got = names(made.bytes).map { it.removePrefix("ubuntu/root/projects/") }
        for (n in BackupRules.BUILD_NAMES) assertTrue(n, "b/$n/own.txt" in got)
        assertTrue("a/notes/n" in got)
        for (n in listOf("node_modules", ".venv", "__pycache__", ".gradle", "myenv", "target", "dist", "wintarget")) {
            assertFalse(n, got.any { it.startsWith("a/") && "/$n" in it })
            assertTrue("$n is in the list of what is left out", made.scan.left.any { it.first.endsWith("/$n") })
        }
    }

    @Test fun gitDecidesOverABuildFolderInARepo() {
        fun out(g: GitSays?, siblings: Set<String> = emptySet()) = BackupRules(false, git = { f -> if (g == null) emptyMap() else f.mapValues { g } }).run {
            assertTrue(mustAsk("root/projects/a/build", true))
            ask(mapOf("root/projects/a/build" to "root/projects/a"))
            why("root/projects/a/build", setOf("x"), siblings, true) == Why.Rebuild
        }
        assertTrue(out(GitSays(tracked = false, ignored = true, parentIgnored = false)))
        assertFalse(out(GitSays(tracked = true, ignored = true, parentIgnored = false)))
        assertFalse(out(GitSays(tracked = false, ignored = false, parentIgnored = false), setOf("package.json")))
        // In the private notes of a project all is ignored: that proves nothing.
        assertFalse(out(GitSays(tracked = false, ignored = true, parentIgnored = true)))
        assertTrue(out(GitSays(tracked = false, ignored = true, parentIgnored = true), setOf("Cargo.toml")))
        assertFalse(out(null, setOf("Cargo.toml"))) // git cannot run
        // A branch of that name.
        assertNull(BackupRules(false).why("root/projects/a/.git/refs/heads/build", setOf("x"), setOf("package.json"), true))
    }

    /** A repo with each kind of build folder, and the real git with the real script. */
    @Test fun oneStartOfGitAnswersForAllRepos() {
        assumeTrue(has("git") && has("python3"))
        val root = tmp.newFolder()
        for (repo in listOf("one", "two")) {
            put(root, "root/projects/$repo/.gitignore", "local/\nbuild/\n")
            for (p in listOf("build/a", "src/build/kept.kt", "local/tool/out/mine", "local/rust/target/a", "local/rust/Cargo.toml", "dist/new.txt")) put(root, "root/projects/$repo/$p", "12345")
            sh(File(root, "root/projects/$repo"), "git", "init", "-q", "."); sh(File(root, "root/projects/$repo"), "git", "add", "-f", "src/build/kept.kt")
        }
        var starts = 0
        val made = make(root, rules = BackupRules(false, git = { folders ->
            starts++
            val dir = tmp.newFolder()
            File(dir, "ask.py").writeText(PhoneBackup.ASK_GIT)
            // The script sees the paths of the Linux system: here they are below the test folder.
            File(dir, "ask.json").writeText(PhoneBackup.gitQuestion(folders.map { (f, top) -> "$root/$f".drop(1) to "$root/$top".drop(1) }.toMap()))
            val said = sh(dir, "python3", "-I", "ask.py", "ask.json").second
            PhoneBackup.gitAnswer(said).mapKeys { it.key.removePrefix("$root/".drop(1)) }
        }))
        assertEquals(1, starts)
        val got = names(made.bytes)
        for (repo in listOf("one", "two")) {
            for (p in listOf("src/build/kept.kt", "local/tool/out/mine", "dist/new.txt")) assertTrue(p, "ubuntu/root/projects/$repo/$p" in got)
            for (p in listOf("build", "local/rust/target")) { assertFalse(p, "ubuntu/root/projects/$repo/$p" in got); assertTrue(p, "root/projects/$repo/$p" to Why.Rebuild in made.scan.left) }
        }
        // A folder that waited for git counts in the folders over it.
        assertEquals(made.scan.bytes, made.scan.folders["root"])
    }

    @Test fun agentsLoseTheirProgramAndKeepTheirData() {
        val r = BackupRules(false)
        val out = mapOf(
            Why.Program to listOf(".hermes/hermes-agent", ".hermes/hermes-agent.broken-20261227-100000", ".hermes/installs", ".hermes/tools", ".local/share/claude", ".opencode/bin", ".local/share/cursor-agent",
                ".grok/bin", ".gemini/antigravity-cli/bin", ".gemini/antigravity-cli/builtin", ".config/mtty/pi-agent/bin", ".local/lib"),
            Why.Cache to listOf(".hermes/cache", ".gemini/antigravity-cli/log", ".gemini/antigravity-cli/cache", ".codex/tmp", ".codex/log"),
        )
        for ((why, all) in out) for (p in all) assertEquals(p, why, r.why("root/$p", emptySet(), emptySet(), false))
        val data = listOf(".hermes", ".hermes/memories", ".hermes/skills", ".hermes/skills/tools", ".hermes/skills/auth", ".hermes/sessions", ".hermes/cron", ".hermes/hooks", ".cursor", ".grok", ".grok/sessions", ".codex/sessions", ".codex/skills",
            ".gemini/antigravity-cli", ".gemini/antigravity-cli/brain", ".gemini/antigravity-cli/conversations", ".gemini/config/skills/login", ".config/mtty/pi-agent/sessions", ".dsh")
        for (p in data) assertNull(p, r.why("root/$p", emptySet(), emptySet(), false))
        for (p in listOf(".hermes/config.yaml", ".hermes/SOUL.md", ".hermes/state.db", ".hermes/skills/auth/token-help.md", ".hermes/memories/MEMORY.md", ".gemini/antigravity-cli/settings.json", ".gemini/antigravity-cli/conversation_summaries.db"))
            assertNull(p, r.why("root/$p", null, emptySet(), false))
        for (p in listOf(".hermes/.env", ".hermes/auth.json", ".gemini/antigravity-cli/antigravity-oauth-token")) assertEquals(p, Why.SignIn, r.why("root/$p", null, emptySet(), false))
    }

    @Test fun theStoredOwnersOfTheFilesInTheBackupAreListed() {
        val root = tmp.newFolder()
        put(root, "root/projects/a"); put(root, "root/.cache/b"); put(root, "usr/bin/c")
        val scan = BackupWalk(root, BackupRules(false)) { f -> stat(f)?.let { Stat(it.mode, it.size, it.mtime, it.node, if (f.isFile) "33:33" else null) } }.scan()
        assertEquals("/root/projects/a\t33:33\n", scan.owners.toString())
    }

    @Test fun cachesProgramsAndUntickedFolders() {
        val r = BackupRules(true, setOf("root/projects/nyxov/local/tmp"))
        fun why(p: String) = r.why(p, emptySet(), emptySet(), false)
        for (p in listOf("root/.cache", "root/.npm", "root/.cargo/registry", "root/.claude-second/telemetry")) assertEquals(p, Why.Cache, why(p))
        for (p in listOf("root/.rustup", "root/android-sdk", "root/ndk", "root/go/pkg", "root/.local/share/claude", "home/me/.nvm")) assertEquals(p, Why.Program, why(p))
        assertEquals(Why.You, why("root/projects/nyxov/local/tmp"))
        assertEquals(Why.System, r.why("root/.config/mtty/token", null, emptySet(), false))
        for (p in listOf("root", "root/projects", "root/.config", "root/.claude/projects", "root/projects/app/ndk", "root/go", "root/.ssh")) assertNull(p, why(p))
    }

    private val logins = listOf(
        ".claude/.credentials.json", ".claude.json", ".codex/auth.json", ".gemini/oauth_creds.json", ".config/mtty/omp.env", ".config/mtty/web.json", ".config/mtty/pi-agent/models.json",
        ".local/share/opencode/auth.json", ".hermes/.env", ".ssh/id_ed25519", ".ssh/work", ".gnupg/pubring.kbx", ".npmrc", ".pypirc", ".netrc", ".config/gh/hosts.yml", ".config/rclone/rclone.conf",
        ".docker/config.json", ".local/share/tailscale/tailscaled.state", ".aws/config", ".kube/config", ".config/mtty-release/keystore.properties", ".config/mtty-release/release.jks", ".modal.toml",
        ".config/lenny-keys/a", ".git-credentials", ".android/adbkey", ".mozilla/firefox/x/cookies.sqlite", ".claude/projects/-root-x/token.txt",
        "projects/app/.env", "projects/app/.env.local", "projects/app/prod.env", "projects/app/release.keystore", "projects/app/server.pem", "projects/app/id_rsa", "projects/app/client_secret.json",
        "projects/app/token", "projects/app/.ssh/deploy", "projects/app/credentials.json",
    )
    private val kept = listOf(
        ".ssh/config", ".ssh/known_hosts", ".ssh/id_ed25519.pub", ".gitconfig", ".bashrc", ".config/mtty/services.toml", ".codex/config.toml", ".claude/settings.json",
        ".claude/projects/-root-projects-my-token-app/5e2f.jsonl", ".claude/skills/auth/SKILL.md", ".claude/commands/login.md", ".codex/sessions/2026/token-fix.jsonl", ".local/share/opencode/opencode.db",
        "projects/app/tokens.css", "projects/app/secret_test.go", "projects/app/src/TokenStore.kt", "projects/app/tokenizer.json", "projects/app/.env.example", "projects/app/env.ts", "projects/app/src/credentials.ts",
        "projects/app/secrets/readme.md", "projects/app/.git/refs/heads/fix-token", "projects/app/.git/refs/heads/secrets", "projects/bare.git/refs/heads/token", "projects/app/id_rsa.pub",
    )

    @Test fun signInsStayOutUnlessTheSwitchIsOn() {
        val root = tmp.newFolder()
        (logins + kept).forEach { put(root, "root/$it") }
        put(root, "root/projects/app/.git/config", "url = https://me:abc@github.com/x"); put(root, "root/projects/ok/.git/config", "url = git@github.com:x\nurl = https://github.com/x")
        put(root, "etc/shadow"); put(root, "etc/my.conf"); put(root, "etc/ssh/ssh_host_ed25519_key")
        val off = make(root)
        val got = names(off.bytes).toSet()
        for (p in logins) assertFalse(p, "ubuntu/root/$p" in got)
        for (p in kept) assertTrue(p, "ubuntu/root/$p" in got)
        assertFalse("ubuntu/root/projects/app/.git/config" in got); assertTrue("ubuntu/root/projects/ok/.git/config" in got)
        assertFalse("ubuntu/etc/shadow" in got); assertFalse("ubuntu/etc/ssh/ssh_host_ed25519_key" in got); assertTrue("ubuntu/etc/my.conf" in got)
        // The user sees how many of the projects are missing: those of the list, the chat file, and the git config.
        assertEquals(logins.count { it.startsWith("projects/") || it.startsWith(".claude/projects/") } + 1, off.scan.workLeft)
        // Each one is in the list, by itself or by its folder.
        for (p in logins) assertTrue(p, off.scan.left.any { (l, _) -> "root/$p" == l || "root/$p".startsWith("$l/") })
        BackupArchive.prove(off.bytes.inputStream(), null, "ubuntu", false, off.entries)

        val on = make(root, rules = BackupRules(true))
        val all = names(on.bytes).toSet()
        for (p in logins + kept) assertTrue(p, "ubuntu/root/$p" in all)
        // The check of the finished file finds each leak: here the file of the other switch.
        assertThrows(IOException::class.java) { BackupArchive.prove(on.bytes.inputStream(), null, "ubuntu", false, on.entries) }
        for (p in logins) {
            val leak = ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { TarWriter(it).run { bytes("ubuntu/root/$p", ByteArray(1)); finish() } } }.toByteArray()
            assertThrows(p, IOException::class.java) { BackupArchive.prove(leak.inputStream(), null, "ubuntu", false, 1) }
        }
    }

    @Test fun everyLoginOfTheSmallBackupIsOneHereToo() {
        for (n in SmallBackup.SECRETS.map { it.replace("*", "x") }) assertTrue(n, BackupRules.isSignIn("root/.config/tool/$n", false))
    }

    @Test fun onlyChangedFilesOfEtc() {
        val root = tmp.newFolder()
        fun md5(s: String) = java.security.MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
        put(root, "etc/same.conf", "a"); put(root, "etc/changed.conf", "b2"); put(root, "etc/mine.conf"); put(root, "etc/plain", "p"); put(root, "etc/plain2", "edited"); put(root, "etc/ld.so.cache")
        put(root, "etc/alternatives/vi"); put(root, "etc/apt/sources.list.d/x.list"); put(root, "usr/share/keyrings/x.gpg"); put(root, "usr/share/keyrings/ubuntu.gpg")
        put(root, "var/lib/dpkg/status", "Package: x\nConffiles:\n /etc/same.conf ${md5("a")}\n /etc/changed.conf ${md5("b")}\nDescription: y\n /etc/no\n")
        put(root, "var/lib/dpkg/info/x.list", "/etc\n/etc/same.conf\n/etc/changed.conf\n/etc/plain\n/etc/plain2\n/usr/share/keyrings/ubuntu.gpg\n")
        put(root, "var/lib/dpkg/info/x.md5sums", "${md5("p")}  etc/plain\n${md5("q")}  etc/plain2\n")
        assertEquals(listOf("etc/apt/sources.list.d/x.list", "etc/changed.conf", "etc/mine.conf", "etc/plain2", "usr/share/keyrings/x.gpg"), BackupRules.changedEtc(root))
    }

    @Test fun aDatabaseGoesInAsItsSnapshot() {
        val root = tmp.newFolder()
        val head = "SQLite format 3\u0000".padEnd(600, 'x')
        put(root, "root/.local/share/opencode/opencode.db", head + "live"); put(root, "root/.local/share/opencode/opencode.db-wal", "wal"); put(root, "root/.local/share/opencode/opencode.db-shm", "shm")
        put(root, "root/projects/a/notes.db", "no database")
        val snap = put(tmp.newFolder(), "0", head + "snapshot")
        val db = "root/.local/share/opencode/opencode.db"
        val made = make(root, snapshots = mapOf(db to snap))
        assertEquals(listOf(db), made.scan.databases)
        val dir = tmp.newFolder()
        TarExtract.extract(GZIPInputStream(made.bytes.inputStream()), dir, emptyList(), lenient = true)
        assertTrue(File(dir, "ubuntu/$db").readText().endsWith("snapshot"))
        assertFalse(File(dir, "ubuntu/$db-wal").exists()); assertFalse(File(dir, "ubuntu/$db-shm").exists())
        // With no snapshot (Linux does not run) the journals go with it: the newest rows are in them.
        assertTrue("ubuntu/$db-wal" in names(make(root).bytes))
    }

    @Test fun aHardLinkOfSidepodIsAFile() {
        // Only the text of the link: when the tests run under sidepod itself, it hides such links.
        assertEquals(File("/u/.l2s/.l2s.i42"), BackupWalk.store("../../.l2s/.l2s.i42", File("/u/root/projects")))
        assertEquals(File("/data/x/.l2s.a0001"), BackupWalk.store("/data/x/.l2s.a0001", File("/u/root")))
        assertNull(BackupWalk.store("../lib/tool.js", File("/u/root")))
    }

    @Test fun bigFoldersShowOnceAsDeepAsTheySitTogether() {
        val g = 1L shl 30
        val rows = BackupArchive.rows(mapOf("root" to 20 * g, "root/projects" to 12 * g, "root/projects/nyxov" to 11 * g, "root/projects/nyxov/local" to 10 * g, "root/projects/nyxov/local/tmp" to 10 * g, "root/projects/a" to 5L, "root/.claude" to 4 * g, "root/none" to 0L))
        assertEquals(listOf("root/projects/nyxov", "root/projects/nyxov/local/tmp", "root/.claude", "root/projects/a"), rows.map { it.first })
    }

    @Test fun driveSignsInWithTheClientOfTheUser() {
        val id = "1234-abc.apps.googleusercontent.com"
        assertTrue(PhoneBackup.driveSignIn(id, "kkkkkkkk").endsWith(" client_id='$id' client_secret='kkkkkkkk'"))
        assertTrue("config update" in PhoneBackup.driveSignIn("", "")) // keeps the client that is there
        assertTrue(PhoneBackup.CLIENT_ID.matches(id))
        for (bad in listOf("", "abc", "$id x", "https://$id")) assertFalse(PhoneBackup.CLIENT_ID.matches(bad))
        assertEquals("Turn on the Drive API in your Google project", PhoneBackup.driveTrouble("googleapi: Error 403: Google Drive API has not been used, accessNotConfigured"))
    }

    @Test fun troubleOfACopySaysWhatToDoAndNamesNoTool() {
        assertEquals("Waits for your PC", PhoneBackup.pcTrouble("ssh: connect to host pc port 22: No route to host\nConnection closed"))
        assertEquals("Your PC does not know the key yet", PhoneBackup.pcTrouble("me@pc: Permission denied (publickey)."))
        assertEquals("Google Drive is full", PhoneBackup.driveTrouble("googleapi: Error 403: storageQuotaExceeded"))
        assertEquals("Waits for the internet", PhoneBackup.driveTrouble("rclone: dial tcp: lookup www.googleapis.com: no such host"))
        for (bad in listOf("-oProxyCommand=x", "a b", "", "pc;ls")) assertNull(PhoneBackup.pcCommand(bad, "me", "f", "a", "b"))
        for (l in listOf("-y", "--config=x", "a b", "")) assertFalse(PhoneBackup.PACKAGE.matches(l))
        for (l in listOf("git", "@openai/codex@0.1.2", "libstdc++6", "foo:arm64", "black==24.1")) assertTrue(PhoneBackup.PACKAGE.matches(l))
        val c = PhoneBackup.pcCommand("pc", "me", "back up/it's", "x.zip", "x.tar.gz")!!.replace(Regex("\\| sftp.*"), "")
        assumeTrue(has("bash"))
        assertEquals(listOf("-mkdir \"back up\"", "-mkdir \"back up/it's\"", "put \"/mnt/mtty-backup/x.zip\" \"back up/it's/x.zip.part\"", "-rm \"back up/it's/x.zip.old\"", "-rename \"back up/it's/x.zip\" \"back up/it's/x.zip.old\"", "rename \"back up/it's/x.zip.part\" \"back up/it's/x.zip\"", "-rm \"back up/it's/x.zip.old\"", "-rm \"back up/it's/x.tar.gz\""),
            sh(tmp.root, "bash", "-c", c).second.trim().lines())
    }

    private val settingsWithAKey = mapOf(
        ".claude/settings.json" to """{"env":{"ANTHROPIC_AUTH_TOKEN":"made-up-123"}}""",
        ".codex/config.toml" to "[mcp_servers.x.env]\nAPI_KEY=\"made-up-456\"",
        ".cursor/mcp.json" to """{"mcpServers":{"x":{"url":"https://x.example/mcp","headers":{"Authorization":"Bearer made-up-789"}}}}""",
        ".config/opencode/opencode.json" to """{"mcp":{"x":{"command":["x","--api-key","made-up-1"]}}}""",
        ".config/mtty/agy-mcp.json" to """{"x":{"env":{"FAL_KEY": "made-up-2"}}}""",
        ".hermes/config.yaml" to "model:\n  api_key: made-up-3\n",
        ".dsh/cordis.patch.yml" to "url: https://x.example/mcp?key=made-up-4",
        ".grok/config.toml" to "http_headers = { \"X-Api-Key\" = \"made-up-5\" }",
        ".gemini/config/mcp_config.json" to """{"args":["--header","Authorization: made-up-6"]}""",
        ".codex/config.toml.bak" to "secret_key = 'made-up-7'",
        ".claude/backups/.claude.json.backup.17" to """{"primaryApiKey":"made-up-8"}""",
        ".bashrc" to "alias a=b\nexport OPENAI_API_KEY=made-up-9",
        ".zshrc" to "X=${'$'}(curl -H 'Authorization: Bearer made-up-12' https://x.example)",
        "projects/app/.mcp.json" to """{"env":{"GITHUB_TOKEN":"made-up-10"}}""",
        "projects/app/.claude/settings.local.json" to """{"allow":["Bash(curl -H \\"Authorization: Bearer made-up-11\\" x)"]}""",
    )
    private val settingsWithNoKey = mapOf(
        ".claude-second/settings.json" to """{"apiKeyHelper":"~/bin/key","env":{"CLAUDE_CODE_MAX_OUTPUT_TOKENS":"64000","GITHUB_TOKEN":"${'$'}{GITHUB_TOKEN}","A_KEY":"${'$'}A_KEY"},"permissions":{"allow":["Bash(git push:*)"]}}""",
        ".codex-2/config.toml" to "env_key = \"OPENAI_API_KEY\"\nbearer_token_env_var = \"GITHUB_TOKEN\"\nmodel_max_output_tokens = 128000",
        ".config/opencode/opencode.jsonc" to """{"provider":{"x":{"options":{"apiKey":"{env:MTTY_KEY_X}"}}},"headers":{"Authorization":"Bearer ${'$'}{X_TOKEN}"}}""",
        ".config/mtty/pi-agent/mcp.json" to """{"mcpServers":{"mtty":{"url":"http://127.0.0.1:8767/mcp","headers":{"X-Mtty-Token":"kkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkk","X-Mtty-Session":"${'$'}{MTTY_SESSION}"}}}}""",
        ".config/mtty/prices.json" to """{"m":{"input_cost_per_token":0.0000015,"output_cost_per_token": 1.5e-06}}""",
        ".hermes-2/config.yaml" to "api_key: ''\nemail: me@x.example\nurl: https://x.example/\n",
        ".profile" to "export PATH=~/bin:${'$'}PATH\nexport GH_TOKEN=${'$'}(pass github/token)\nexport A_KEY=`pass a-long-name`",
        "projects/app/config.json" to """{"token":"of-the-user-0"}""",
        "projects/app/src/settings.json" to """{"token":"of-the-user-1"}""",
        ".claude/projects/-root-x/a.json" to """{"token":"in-a-chat-0"}""",
    )

    @Test fun aSwitchIsNoKeyAndAnEnvrcCanHoldOne() {
        for (t in listOf("""{"show_token":false}""", """{"a":[{"require_password":true}]}""", """{"use_api_key":null}""")) assertFalse(t, BackupRules.holdsKey(t))
        assertTrue(BackupRules.holdsKey("""{"password":"falsework"}"""))
        assertTrue(BackupRules.mayHoldKey("root/projects/app/.envrc"))
    }

    @Test fun aSettingsFileWithAKeyStaysOutAndIsListed() {
        val root = tmp.newFolder()
        (settingsWithAKey + settingsWithNoKey).forEach { (p, text) -> put(root, "root/$p", text) }
        val off = make(root)
        val got = names(off.bytes).toSet()
        for (p in settingsWithAKey.keys) { assertFalse(p, "ubuntu/root/$p" in got); assertTrue(p, "root/$p" to Why.KeyInside in off.scan.left) }
        for (p in settingsWithNoKey.keys) assertTrue(p, "ubuntu/root/$p" in got)
        assertFalse("made-up" in String(GZIPInputStream(off.bytes.inputStream()).readBytes(), Charsets.ISO_8859_1))
        assertEquals(settingsWithAKey.size, Manifest.read(GZIPInputStream(off.bytes.inputStream()))!!.left.count { it.second == Why.KeyInside })
        val on = names(make(root, rules = BackupRules(true)).bytes).toSet()
        for (p in settingsWithAKey.keys) assertTrue(p, "ubuntu/root/$p" in on)
    }

    /** The browser of mtty-browser is a download, and it holds no login. */
    @Test fun theBrowserStaysOutWithSignInsToo() {
        for (on in listOf(true, false)) assertEquals(Why.Program, BackupRules(on).why("root/.local/share/mtty/browser", setOf("browsers", "node_modules"), emptySet(), false))
    }

    /** The real script of the older small backup. */
    @Test fun theSmallBackupHasNoProgramsAndNoTokens() {
        assumeTrue(has("bash") && has("tar") && has("git"))
        val root = tmp.newFolder()
        val home = File(root, "root")
        val out = listOf(".local/share/mtty/browser/browsers/chrome", ".local/share/mtty/browser/node_modules/x.js", ".codex/packages/bin/codex", ".config/mtty/pi-agent/bin/tool", ".claude/.credentials.json")
        val stay = listOf(".claude/CLAUDE.md", ".codex/config.toml", ".config/mtty/services.toml", ".claude/projects/-root-my-token-app/a.jsonl")
        (out + stay).forEach { put(home, it) }
        put(home, ".claude/settings.json", settingsWithAKey.getValue(".claude/settings.json"))
        put(home, "other/big/file")
        val work = File(home, ".cache/mtty-small").apply { mkdirs() }
        val skip = SmallBackup.skipped(root, ::stat)
        assertFalse(skip.any { it.startsWith("other") || it == ".cache" })
        File(work, "skip.txt").writeText((skip + ".cache/mtty-small/skip.txt").joinToString("\n", postfix = "\n"))
        fun bash(script: String): String {
            val p = ProcessBuilder("bash", "-c", script).directory(home).redirectErrorStream(true).apply { environment()["HOME"] = home.path }.start()
            return p.inputStream.bufferedReader().readText().also { assertEquals(it, 0, p.waitFor()) }
        }
        // New files of a repo, also one in a folder: a settings file with a key stays out, one with none stays.
        for (repo in listOf("app", "group/other app")) {
            put(home, "projects/$repo/.mcp.json", settingsWithAKey.getValue(".claude/settings.json"))
            put(home, "projects/$repo/sub/.mcp.json", "{}")
            put(home, "projects/$repo/new.txt")
            bash("git init -q 'projects/$repo'")
        }
        val keys = bash(SmallBackup.ASK).lines().filter { it.isNotEmpty() && SmallBackup.holdsKey(home, it) }
        assertEquals(setOf("projects/app/.mcp.json", "projects/group/other app/.mcp.json"), keys.toSet())
        File(work, "keys.txt").writeText(keys.joinToString("") { "$it\n" })
        bash(SmallBackup.SCRIPT)
        for (n in listOf("app", "group__other app")) assertEquals(setOf("sub/.mcp.json", "new.txt"), names(File(work, "git/$n.new.tar.gz").readBytes()).toSet())
        val got = names(File(work, "backup.tar.gz").readBytes())
        for (f in stay + ".cache/mtty-small/RESTORE.txt") assertTrue(f, f in got)
        for (f in out + ".claude/settings.json" + ".cache/mtty-small/skip.txt") assertFalse(f, f in got)
    }
}
