package com.spizganed.mtty.backup
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.platform.*

import android.content.Context
import android.os.BatteryManager
import android.provider.DocumentsContract
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.time.LocalDateTime

/**
 * The small backup: settings, agent files, chat transcripts and unpushed work of the repos. It is a plain `.tar.gz`
 * with a restore note. Logins, keys and tokens are not in it: the encrypted backup ([Backup]) holds those.
 * [SECRETS] leaves them out by class (file name), [skipped] by what is in a file, and [run] lists the archive and refuses it when a secret got in.
 * It goes to the folder of the encrypted backup (`backupDir`). The newest [KEEP] files stay.
 * Unpushed work of each repo in `~/projects`: a git bundle of the commits and a patch of the open changes.
 */
object SmallBackup {
    enum class Mode { Off, Manual, Auto }

    const val KEEP = 7
    private const val PREFIX = "mtty-small-"
    private const val EVERY_MS = 22L * 60 * 60 * 1000
    private const val MODE = "smallBackup.mode"
    private const val LAST = "smallBackup.last"

    /**
     * File names (tar globs, any folder) that hold a login, a key or a token: the auth files of the agents, the `.env`
     * key files of mtty, token and credential files, private keys, the key store of Oh My Pi (`agent.db`) and the
     * provider files of pi and Oh My Pi (`models.json`, `models.yml`), which hold a key for each custom provider, and
     * `.claude.json`, which holds the API key of Claude Code when it signs in with a key (`primaryApiKey`).
     */
    val SECRETS = listOf(
        "auth.json", "auth.json.lock", "*.env", ".env", "*token*", "*credential*", "*secret*", ".netrc", ".git-credentials",
        "*.pem", "*.key", "id_rsa*", "id_ed25519*", "id_ecdsa*", "agent.db", "models.json", "models.yml", ".claude.json",
    )
    private val PROJECT_NAME = Regex("""\.claude[^/]*/projects/(.*/)?|\.cache/mtty-small/git/[^/]+""")
    private val SECRET_RE = Regex(SECRETS.joinToString("|") { g -> g.split('*').joinToString("[^/]*") { Regex.escape(it) } }, RegexOption.IGNORE_CASE)

    /** True when the last part of [path] (a name in the archive) is a secret by [SECRETS]. */
    fun isSecret(path: String): Boolean {
        if (PROJECT_NAME.matches(path)) return false // the name of a project, not of a key
        val name = path.trimEnd('/').substringAfterLast('/')
        return SECRET_RE.matches(name)
    }

    private fun prefs(c: Context) = c.getSharedPreferences("mtty", Context.MODE_PRIVATE)
    fun mode(c: Context) = Mode.entries.firstOrNull { it.name == prefs(c).getString(MODE, null) } ?: Mode.Off
    fun setMode(c: Context, m: Mode) = prefs(c).edit().putString(MODE, m.name).apply()
    fun last(c: Context) = prefs(c).getLong(LAST, 0L)

    /** True when the phone charges and the last backup is old enough: the nightly run. */
    fun due(c: Context, now: Long = System.currentTimeMillis()): Boolean {
        if (mode(c) != Mode.Auto || now - last(c) < EVERY_MS || (c.applicationContext as App).userland.halted) return false
        return charging(c)
    }

    internal fun charging(c: Context): Boolean {
        val battery = c.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        return battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)?.let { it != 0 } == true
    }

    private val PACKED = listOf(".config/mtty", ".local/share/mtty", ".claude", ".codex", ".opencode", ".omp", ".pi", ".gitconfig", ".config/opencode", ".cache/mtty-small")

    /** The paths of the home in the system [root] that the new backup leaves out with its sign-ins off: programs, caches, and settings files with a key. */
    internal fun skipped(root: File, stat: (File) -> Stat?): List<String> {
        val tops = PACKED.mapTo(HashSet()) { it.substringBefore('/') } - ".cache" // our own work folder is in it
        val home = File(root, "root")
        val rest = home.list().orEmpty().filter { it !in tops }.mapTo(hashSetOf("home")) { "root/$it" }
        // Of .config and .local only some folders are packed: the walk reads no others.
        fun others(dir: String) { for (n in File(home, dir).list().orEmpty()) { val p = "$dir/$n"; if (p !in PACKED) if (PACKED.any { it.startsWith("$p/") }) others(p) else rest += "root/$p" } }
        for (t in tops) if (t !in PACKED) others(t)
        val out = ArrayList<String>()
        BackupWalk(root, BackupRules(false, rest), stat).walk({ _, _, _, _ -> }, { rel, why -> if (why != Why.You && rel.startsWith("root/")) out += rel.removePrefix("root/") }, etc = false)
        return out
    }

    /** Prints the settings files of agents that git does not track in the repos of the user, below the home. [holdsKey] picks those for keys.txt. */
    internal val ASK = """
        cd "${'$'}HOME/projects" 2>/dev/null || exit 0
        for d in */ */*/; do
          [ -d "${'$'}d.git" ] && git -C "${'$'}d" -c core.quotePath=false ls-files -o --exclude-standard -- ${BackupRules.AGENT_SETTINGS.joinToString(" ") { "':(glob)**/$it'" }} 2>/dev/null | while IFS= read -r f; do printf '%s\n' "projects/${'$'}d${'$'}f"; done
        done; true
    """.trimIndent()

    /** True when the settings file [rel] of [ASK] stays out: a key is in it, or it cannot be read. */
    internal fun holdsKey(home: File, rel: String) = runCatching { BackupRules.holdsKey(File(home, rel)) }.getOrDefault(true)

    /** It finds the list of [skipped] in skip.txt of its work folder, and the new files of repos that hold a key in keys.txt. */
    internal val SCRIPT = """
        cd "${'$'}HOME" || exit 1
        out="${'$'}HOME/.cache/mtty-small"
        mkdir -p "${'$'}out/git"
        for d in "${'$'}HOME"/projects/*/ "${'$'}HOME"/projects/*/*/; do # a group folder holds repos too
          [ -d "${'$'}d.git" ] || continue
          n=${'$'}{d#"${'$'}HOME"/projects/}; n=${'$'}{n%/}; n=${'$'}{n//\//__}
          # The commits that no remote has, also of a branch with no upstream and of a repo that was never pushed.
          if [ -n "${'$'}(git -C "${'$'}d" rev-list -n 1 --branches HEAD --not --remotes 2>/dev/null)" ]; then
            git -C "${'$'}d" bundle create "${'$'}out/git/${'$'}n.bundle" --branches HEAD --not --remotes >/dev/null 2>&1
          fi
          git -C "${'$'}d" diff --binary HEAD > "${'$'}out/git/${'$'}n.patch" 2>/dev/null
          [ -s "${'$'}out/git/${'$'}n.patch" ] || rm -f "${'$'}out/git/${'$'}n.patch"
          # New files that git does not track yet, up to 10 MB each.
          (cd "${'$'}d" && git ls-files -o --exclude-standard -z | find -files0-from - -maxdepth 0 -type f -size -10M -print0 2>/dev/null > "${'$'}out/new"
            r=${'$'}{d#"${'$'}HOME"/}
            while IFS= read -r k; do case ${'$'}k in "${'$'}r"*) printf '%s\n' "${'$'}{k#"${'$'}r"}" ;; esac; done < "${'$'}out/keys.txt" > "${'$'}out/drop"
            [ ! -s "${'$'}out/drop" ] || { grep -zvxF -f "${'$'}out/drop" "${'$'}out/new" > "${'$'}out/new2"; mv "${'$'}out/new2" "${'$'}out/new"; }
            [ ! -s "${'$'}out/new" ] || tar -czf "${'$'}out/git/${'$'}n.new.tar.gz" --ignore-case ${SECRETS.joinToString(" ") { "--exclude='$it'" }} --null -T "${'$'}out/new" 2>/dev/null)
          rm -f "${'$'}out/new" "${'$'}out/drop"
        done
        cat > "${'$'}out/RESTORE.txt" <<'NOTE'
        mtty small backup. Restore: tar -xzf <this file> -C /root
        The folder .cache/mtty-small/git holds, for each repo, a .bundle (unpushed commits), a .patch (open changes) and a .new.tar.gz (new files). A repo in a folder: <folder>__<repo>.
        In the repo: git fetch <name>.bundle 'refs/heads/*:refs/heads/saved/*', then git apply <name>.patch and tar -xzf <name>.new.tar.gz.
        A repo that was never pushed: git clone <name>.bundle. Stashes and new files over 10 MB are not in it.
        This backup has no logins, no keys and no tokens (auth files, .env files, provider model files of pi and Oh My Pi, settings files with a key in them).
        Sign in again, or restore the encrypted backup.
        NOTE
        present=()
        for p in ${PACKED.joinToString(" ")}; do
          [ -e "${'$'}p" ] && present+=("${'$'}p")
        done
        # A chat folder of Claude Code has the name of its project: "my-token-app" is no secret. There only files count. The saved work of a repo has its name too.
        find "${'$'}{present[@]}" \( ${SECRETS.joinToString(" -o ") { "-iname '$it'" }} \) \( ! -type d -o ! -path '.claude*/projects/*' \) ! -path '.cache/mtty-small/git/*' > "${'$'}out/secrets.txt"
        cat "${'$'}out/skip.txt" >> "${'$'}out/secrets.txt"
        tar -czf "${'$'}out/backup.tar.gz" \
          --exclude='.claude*/cache' --exclude='.claude*/downloads' --exclude='.claude*/telemetry' --exclude='.claude*/shell-snapshots' \
          --exclude='.claude*/paste-cache' --exclude='.claude*/session-env' \
          --exclude='.opencode/bin' --exclude='.opencode/node_modules' --exclude='.omp/natives' --exclude='.omp/logs' \
          --exclude='.local/share/mtty/cache' --exclude='.local/share/mtty/lfm3/node' --exclude='.cache/mtty-small/backup.tar.gz' \
          --exclude='.cache/mtty-small/secrets.txt' --anchored --no-wildcards --exclude-from="${'$'}out/secrets.txt" \
          "${'$'}{present[@]}"
        st=${'$'}?
        [ "${'$'}st" -le 1 ]
    """.trimIndent()

    /**
     * Packs the small backup into the Linux system (`~/.cache/mtty-small/backup.tar.gz`) and checks it for secrets.
     * Returns the archive, or a short message. The caller deletes `~/.cache/mtty-small` when it is done.
     */
    fun pack(c: Context): Pair<File?, String?> {
        val userland = (c.applicationContext as App).userland
        val distro = userland.installed.value ?: return null to "Ubuntu is not installed yet."
        if (userland.halted) return null to "Ubuntu is stopped. Restart the app."
        val home = File(userland.root(distro), "root")
        val work = File(home, ".cache/mtty-small").apply { deleteRecursively(); mkdirs() }
        File(work, "run.sh").writeText(SCRIPT + "\n")
        File(work, "skip.txt").writeText((skipped(userland.root(distro), PhoneBackup::stat) + listOf("run.sh", "skip.txt", "keys.txt").map { ".cache/mtty-small/$it" }).joinToString("\n", postfix = "\n"))
        val keys = ArrayList<String>()
        if (userland.runIn(distro, ASK) { if (holdsKey(home, it)) keys += it } != 0) return null to "The pack failed: git gave no list of the new files."
        File(work, "keys.txt").writeText(keys.joinToString("") { "$it\n" })
        var tail = ""
        val code = userland.runIn(distro, "bash ~/.cache/mtty-small/run.sh") { tail = it }
        val archive = File(home, ".cache/mtty-small/backup.tar.gz")
        if (code != 0 || !archive.isFile) return null to "The pack failed" + if (tail.isNotBlank()) ": $tail" else "."
        // The last check: no secret leaves the phone, also when a new agent puts a key in a new place.
        val leaked = mutableListOf<String>()
        val listed = userland.runIn(distro, "tar -tzf ~/.cache/mtty-small/backup.tar.gz") { if (isSecret(it)) leaked += it }
        // A listing that fails has not looked at all of the file: it is no proof that no secret is in it.
        if (listed != 0) {
            File(home, ".cache/mtty-small").deleteRecursively()
            return null to "Stopped: the backup could not be checked for keys (tar exit $listed). Nothing was saved."
        }
        if (leaked.isNotEmpty()) {
            File(home, ".cache/mtty-small").deleteRecursively()
            return null to "Stopped: the backup held a key file (${leaked.first()}). Nothing was saved."
        }
        return archive to null
    }

    /** Makes one backup now. Returns null when it worked, or a short message. Call it off the main thread. */
    fun run(c: Context): String? = synchronized(this) { runNow(c) } // the cloud backup packs in the same folder

    private fun runNow(c: Context): String? {
        val tree = prefs(c).getString("backupDir", null)?.let(android.net.Uri::parse) ?: return "Pick a backup folder first."
        if (c.contentResolver.persistedUriPermissions.none { it.uri == tree && it.isWritePermission }) return "The backup folder is not writable. Pick it again."
        val (archive, error) = pack(c)
        if (archive == null) return error
        return runCatching {
            val r = c.contentResolver
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val name = PREFIX + LocalDateTime.now().toString().take(16).replace(':', '-') + ".tar.gz"
            val file = DocumentsContract.createDocument(r, parent, "application/gzip", name) ?: return "The folder does not take a new file."
            try {
                r.openOutputStream(file)!!.use { out -> archive.inputStream().use { it.copyTo(out) } }
            } catch (e: Exception) {
                // A half file would count as one of the newest [KEEP].
                Logs.tryLog("Backup", "delete of the half file") { DocumentsContract.deleteDocument(r, file) }
                throw e
            }
            prune(c, tree)
            prefs(c).edit().putLong(LAST, System.currentTimeMillis()).apply()
            archive.parentFile!!.deleteRecursively()
            null
        }.getOrElse { it.message ?: it.toString() }
    }

    /** True when [head] (the first bytes of a file) starts a gzip file: a small backup. The encrypted backup starts with MEOWBAK. */
    fun isSmall(head: ByteArray) = head.size >= 2 && head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte()

    /**
     * Restores the small backup that [open] opens into the home folder of [distro]: a first pass checks all of it, then
     * [beforeWrite] stops the Linux system. Files with the same name are replaced. Returns null, or a warning that names the
     * entries that could not be written.
     */
    fun restore(c: Context, distro: Distro, open: () -> InputStream, beforeWrite: () -> Unit): String? {
        val home = File((c.applicationContext as App).userland.root(distro), "root")
        open().use { check(GZIPInputStream(it, 1 shl 16), home) }
        beforeWrite()
        // Android can end the app while it writes: the mark says so at the next start. A mark of a full restore stays.
        val mark = Backup.unfinishedMark(c)
        val mine = mark.createNewFile()
        val failed = Backup.write { open().use { TarExtract.extract(GZIPInputStream(it, 1 shl 16), home, emptyList(), lenient = true) } }
        if (mine) mark.delete()
        return if (failed.isEmpty()) null else "${failed.size} entries could not be written, for example ${failed.first().take(160)}"
    }

    /** Reads all of [tar] before a restore into [home]: throws when it is damaged, does not fit, or is no small backup. */
    internal fun check(tar: InputStream, home: File) {
        val note = File(home, NOTE)
        var small = false
        Backup.check(tar, home) { if (it == note) small = true }
        if (!small) throw java.io.IOException("This file is not a mtty small backup. Nothing changed.")
    }
    /** The restore note of [SCRIPT]: every small backup holds it. */
    private const val NOTE = ".cache/mtty-small/RESTORE.txt"

    /** Which of the small backups in [names] go: all but the newest [KEEP]. A name holds its time, so a name sort is a time sort. */
    internal fun old(names: List<String>) = names.filter { it.startsWith(PREFIX) }.sortedDescending().drop(KEEP)

    /** Deletes the oldest small backups: the newest [KEEP] stay. The file name holds the time, so a name sort is a time sort. */
    private fun prune(c: Context, tree: android.net.Uri) {
        val r = c.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val found = mutableListOf<Pair<String, String>>()
        r.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            while (it.moveToNext()) found += it.getString(0) to it.getString(1)
        }
        val gone = old(found.map { it.second }).toSet()
        found.filter { it.second in gone }.forEach { (id, _) ->
            Logs.tryLog("Backup", "delete of an old small backup") { DocumentsContract.deleteDocument(r, DocumentsContract.buildDocumentUriUsingTree(tree, id)) }
        }
    }
}
