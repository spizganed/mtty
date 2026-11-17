package com.spizganed.meowtty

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
 * [SECRETS] leaves them out by class (file name), and [run] lists the archive and refuses it when a secret got in.
 * Was: a list of the Claude Code and Codex login files only, so the keys of pi, Oh My Pi and OpenCode went into the file.
 * It goes to the folder of the encrypted backup (`backupDir`). The newest [KEEP] files stay.
 * Unpushed work of each repo in `~/projects`: a git bundle of the commits and a patch of the open changes.
 */
object SmallBackup {
    enum class Mode { Off, Manual, Auto }

    const val KEEP = 7
    private const val PREFIX = "meowtty-small-"
    private const val EVERY_MS = 22L * 60 * 60 * 1000
    private const val MODE = "smallBackup.mode"
    private const val LAST = "smallBackup.last"

    /**
     * File names (tar globs, any folder) that hold a login, a key or a token: the auth files of the agents, the `.env`
     * key files of MeowTTY, token and credential files, private keys, the key store of Oh My Pi (`agent.db`) and the
     * provider files of pi and Oh My Pi (`models.json`, `models.yml`), which hold a key for each custom provider, and
     * `.claude.json`, which holds the API key of Claude Code when it signs in with a key (`primaryApiKey`).
     */
    val SECRETS = listOf(
        "auth.json", "auth.json.lock", "*.env", ".env", "*token*", "*credential*", "*secret*", ".netrc", ".git-credentials",
        "*.pem", "*.key", "id_rsa*", "id_ed25519*", "id_ecdsa*", "agent.db", "models.json", "models.yml", ".claude.json",
    )
    private val SECRET_RES = SECRETS.map { g -> Regex(g.split('*').joinToString("[^/]*") { Regex.escape(it) }) }

    /** True when the last part of [path] (a name in the archive) is a secret by [SECRETS]. */
    fun isSecret(path: String): Boolean {
        val name = path.trimEnd('/').substringAfterLast('/')
        return SECRET_RES.any { it.matches(name) }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("meowtty", Context.MODE_PRIVATE)
    fun mode(c: Context) = Mode.entries.firstOrNull { it.name == prefs(c).getString(MODE, null) } ?: Mode.Off
    fun setMode(c: Context, m: Mode) = prefs(c).edit().putString(MODE, m.name).apply()
    fun last(c: Context) = prefs(c).getLong(LAST, 0L)

    /** True when the phone charges and the last backup is old enough: the nightly run. */
    fun due(c: Context, now: Long = System.currentTimeMillis()): Boolean {
        if (mode(c) != Mode.Auto || now - last(c) < EVERY_MS) return false
        val battery = c.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        return battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)?.let { it != 0 } == true
    }

    private val SCRIPT = """
        cd "${'$'}HOME" || exit 1
        out="${'$'}HOME/.cache/meowtty-small"
        rm -rf "${'$'}out"; mkdir -p "${'$'}out/git"
        for d in "${'$'}HOME"/projects/*/; do
          [ -d "${'$'}d.git" ] || continue
          n=${'$'}(basename "${'$'}d")
          if [ "${'$'}(git -C "${'$'}d" rev-list --count '@{u}..HEAD' 2>/dev/null || echo 0)" != 0 ]; then
            git -C "${'$'}d" bundle create "${'$'}out/git/${'$'}n.bundle" '@{u}..HEAD' >/dev/null 2>&1
          fi
          git -C "${'$'}d" diff HEAD > "${'$'}out/git/${'$'}n.patch" 2>/dev/null
          [ -s "${'$'}out/git/${'$'}n.patch" ] || rm -f "${'$'}out/git/${'$'}n.patch"
        done
        cat > "${'$'}out/RESTORE.txt" <<'NOTE'
        MeowTTY small backup. Restore: tar -xzf <this file> -C /root
        The folder .cache/meowtty-small/git holds, for each repo, a .bundle (unpushed commits) and a .patch (open changes).
        In the repo: git pull <name>.bundle HEAD, then git apply <name>.patch.
        This backup has no logins, no keys and no tokens (auth files, .env files, provider model files of pi and Oh My Pi).
        Sign in again, or restore the encrypted backup.
        NOTE
        present=()
        for p in .config/meowtty .local/share/meowtty .claude .codex .opencode .omp .pi .gitconfig .config/opencode .cache/meowtty-small; do
          [ -e "${'$'}p" ] && present+=("${'$'}p")
        done
        tar -czf "${'$'}out/backup.tar.gz" \
          --exclude='.claude*/cache' --exclude='.claude*/downloads' --exclude='.claude*/telemetry' --exclude='.claude*/shell-snapshots' \
          --exclude='.claude*/paste-cache' --exclude='.claude*/session-env' \
          --exclude='.opencode/bin' --exclude='.opencode/node_modules' --exclude='.omp/natives' --exclude='.omp/logs' \
          --exclude='.local/share/meowtty/cache' --exclude='.local/share/meowtty/lfm3/node' --exclude='.cache/meowtty-small/backup.tar.gz' \
          ${SECRETS.joinToString(" ") { "--exclude='$it'" }} \
          "${'$'}{present[@]}"
        st=${'$'}?
        [ "${'$'}st" -le 1 ]
    """.trimIndent()

    /** Makes one backup now. Returns null when it worked, or a short message. Call it off the main thread. */
    fun run(c: Context): String? {
        val userland = (c.applicationContext as App).userland
        val distro = userland.installed.value ?: return "No Linux system yet."
        val tree = prefs(c).getString("backupDir", null)?.let(android.net.Uri::parse) ?: return "Pick a backup folder first."
        if (c.contentResolver.persistedUriPermissions.none { it.uri == tree && it.isWritePermission }) return "The backup folder is not writable. Pick it again."
        val home = File(userland.root(distro), "root")
        File(home, ".cache/meowtty-small").mkdirs()
        File(home, ".cache/meowtty-small/run.sh").writeText(SCRIPT + "\n")
        var tail = ""
        val code = userland.runIn(distro, "bash ~/.cache/meowtty-small/run.sh") { tail = it }
        val archive = File(home, ".cache/meowtty-small/backup.tar.gz")
        if (code != 0 || !archive.isFile) return "The pack failed" + if (tail.isNotBlank()) ": $tail" else "."
        // The last check: no secret leaves the phone, also when a new agent puts a key in a new place.
        val leaked = mutableListOf<String>()
        userland.runIn(distro, "tar -tzf ~/.cache/meowtty-small/backup.tar.gz") { if (isSecret(it)) leaked += it }
        if (leaked.isNotEmpty()) {
            File(home, ".cache/meowtty-small").deleteRecursively()
            return "Stopped: the backup held a key file (${leaked.first()}). Nothing was saved."
        }
        return runCatching {
            val r = c.contentResolver
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val name = PREFIX + LocalDateTime.now().toString().take(16).replace(':', '-') + ".tar.gz"
            val file = DocumentsContract.createDocument(r, parent, "application/gzip", name) ?: return "The folder does not take a new file."
            r.openOutputStream(file)!!.use { out -> archive.inputStream().use { it.copyTo(out) } }
            prune(c, tree)
            prefs(c).edit().putLong(LAST, System.currentTimeMillis()).apply()
            File(home, ".cache/meowtty-small").deleteRecursively()
            null
        }.getOrElse { it.message ?: it.toString() }
    }

    /** True when [head] (the first bytes of a file) starts a gzip file: a small backup. The encrypted backup starts with MEOWBAK. */
    fun isSmall(head: ByteArray) = head.size >= 2 && head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte()

    /**
     * Restores a small backup from [input] into the home folder of [distro]. [beforeWrite] stops the Linux system first.
     * Files with the same name are replaced. Returns null, or a warning that names the entries that could not be written.
     */
    fun restore(c: Context, distro: Distro, input: InputStream, beforeWrite: () -> Unit): String? {
        val home = File((c.applicationContext as App).userland.root(distro), "root")
        beforeWrite()
        val failed = GZIPInputStream(input, 1 shl 16).use { TarExtract.extract(it, home, emptyList(), lenient = true) }
        return if (failed.isEmpty()) null else "${failed.size} entries could not be written, for example ${failed.first().take(160)}"
    }

    /** Deletes the oldest small backups: the newest [KEEP] stay. The file name holds the time, so a name sort is a time sort. */
    private fun prune(c: Context, tree: android.net.Uri) {
        val r = c.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val found = mutableListOf<Pair<String, String>>()
        r.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            while (it.moveToNext()) if (it.getString(1).startsWith(PREFIX)) found += it.getString(0) to it.getString(1)
        }
        found.sortedByDescending { it.second }.drop(KEEP).forEach { (id, _) ->
            runCatching { DocumentsContract.deleteDocument(r, DocumentsContract.buildDocumentUriUsingTree(tree, id)) }
        }
    }
}
