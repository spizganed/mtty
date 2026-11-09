package com.spizganed.meowtty

import android.content.Context
import android.os.BatteryManager
import android.provider.DocumentsContract
import java.io.File
import java.time.LocalDateTime

/**
 * The small backup: settings, agent files, chat transcripts and unpushed work of the repos. It is a plain `.tar.gz`
 * with a restore note. Logins and keys are not in it: the encrypted backup ([Backup]) holds those.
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
        This backup has no logins and no keys. Sign in again, or restore the encrypted backup.
        NOTE
        present=()
        for p in .config/meowtty .local/share/meowtty .claude .claude.json .codex .opencode .omp .pi .gitconfig .config/opencode .cache/meowtty-small; do
          [ -e "${'$'}p" ] && present+=("${'$'}p")
        done
        tar -czf "${'$'}out/backup.tar.gz" \
          --exclude='.claude*/cache' --exclude='.claude*/downloads' --exclude='.claude*/telemetry' --exclude='.claude*/shell-snapshots' \
          --exclude='.claude*/paste-cache' --exclude='.claude*/session-env' --exclude='.claude*/.credentials.json' \
          --exclude='.codex/auth.json' --exclude='.opencode/bin' --exclude='.opencode/node_modules' --exclude='.omp/natives' \
          --exclude='.local/share/meowtty/cache' --exclude='.config/meowtty/token' --exclude='.cache/meowtty-small/backup.tar.gz' \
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
