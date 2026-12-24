package com.spizganed.mtty.backup
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.io.File
import java.time.LocalDateTime

/**
 * Cloud backup with rclone, inside the Linux system. rclone holds the logins of the remotes: mtty never reads `rclone.conf`
 * or a token. It finds the remotes only with `rclone listremotes`, and uploads with `rclone copyto` and `rclone copy`.
 * Any remote type works (Google Drive, Nextcloud, WebDAV, S3, SMB, SFTP, Dropbox, OneDrive).
 *
 * "Back up now" uploads the full `.mttybak` (encrypted with the passphrase the user types, as in a folder backup).
 * The overnight job has no passphrase, so it uploads the small backup ([SmallBackup], no logins and no keys).
 * [CloudBackupJob] runs it once a day, on an unmetered network, while the phone charges.
 */
object CloudBackup {
    const val DEFAULT_DIR = "mtty-backups"
    const val KEEP = 7
    private const val JOB_ID = 4021
    private const val WORK = ".cache/mtty-cloud"
    private const val SMALL_PREFIX = "mtty-small-"
    /** The names of the full backups. The small ones start with "mtty-" too, so the ending counts. */
    internal const val FULL = "mtty-*.mttybak"

    /** The repo folders that rclone leaves out. A pattern without a leading slash matches at any depth. */
    private val REPO_EXCLUDES = listOf(".git/objects/tmp/**", "build/**", "node_modules/**", ".venv*/**")

    private fun prefs(c: Context) = c.getSharedPreferences("mtty", Context.MODE_PRIVATE)
    fun remote(c: Context) = prefs(c).getString("cloud.remote", null)
    fun setRemote(c: Context, v: String) = prefs(c).edit().putString("cloud.remote", v).apply()
    fun dir(c: Context) = prefs(c).getString("cloud.dir", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_DIR
    fun setDir(c: Context, v: String) = prefs(c).edit().putString("cloud.dir", v.trim()).apply()
    fun repos(c: Context) = prefs(c).getBoolean("cloud.repos", false)
    fun setRepos(c: Context, v: Boolean) = prefs(c).edit().putBoolean("cloud.repos", v).apply()
    fun auto(c: Context) = prefs(c).getBoolean("cloud.auto", false)
    fun last(c: Context) = prefs(c).getLong("cloud.last", 0L)

    /** True when rclone is in the Linux system in use. */
    fun installed(c: Context): Boolean {
        val u = (c.applicationContext as App).userland
        val d = u.installed.value ?: return false
        return listOf("usr/bin/rclone", "usr/local/bin/rclone").any { File(u.root(d), it).exists() }
    }

    /** The remote names (`gdrive:`) that `rclone listremotes` prints. Empty when rclone is missing. Call off the main thread. */
    fun listRemotes(c: Context): List<String> {
        val u = (c.applicationContext as App).userland
        val d = u.installed.value ?: return emptyList()
        val out = mutableListOf<String>()
        u.runIn(d, "rclone listremotes 2>/dev/null") { if (it.endsWith(":") && ' ' !in it) out += it }
        return out
    }

    /** Installs rclone from the Linux system's packages. Returns an error text, or null. */
    fun install(c: Context, onLine: (String) -> Unit): String? {
        val u = (c.applicationContext as App).userland
        val d = u.installed.value ?: return "No Linux system yet."
        val code = u.runIn(d, "(apt-get update && apt-get install -y rclone) 2>&1 || (dnf install -y rclone 2>&1) || (pacman -Sy --noconfirm rclone 2>&1)", onLine = onLine)
        return if (code == 0 && installed(c)) null else "The install of rclone failed. Run it in a terminal: apt install rclone"
    }

    /** One argument for `bash -c`: single quotes, so a name with a space or a quote stays one word. */
    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    /** `remote:folder` with a trailing slash cut. [sub] is an optional path under the folder. */
    private fun target(c: Context, sub: String = ""): String {
        val base = remote(c)!!.trimEnd('/') + dir(c).trim('/')
        return if (sub.isEmpty()) base else "$base/$sub"
    }

    /**
     * Uploads [file] (in the home folder of the Linux system, path relative to it), deletes the local copy, keeps the newest [KEEP]
     * files of its [kind] (a name pattern) in the target folder, and syncs the repos when the user asked. Returns null, or a short message.
     */
    private fun upload(c: Context, rel: String, kind: String, started: (Process) -> Unit, onLine: (String) -> Unit): String? {
        val u = (c.applicationContext as App).userland
        val d = u.installed.value ?: return "No Linux system yet."
        if (remote(c) == null) return "Pick a remote first."
        val name = rel.substringAfterLast('/')
        val excludes = REPO_EXCLUDES.joinToString(" ") { "--exclude ${q(it)}" }
        val script = buildString {
            appendLine("cd \"\$HOME\" || exit 1")
            appendLine("rclone copyto ${q(rel)} ${q(target(c, name))} --stats-one-line -v 2>&1; st=\$?")
            appendLine("rm -f ${q(rel)}")
            appendLine("[ \$st = 0 ] || exit \$st")
            appendLine(prune(q(target(c)), q(kind), q(name)))
            if (repos(c)) appendLine("rclone copy \"\$HOME/projects\" ${q(target(c, "projects"))} $excludes --stats-one-line -v 2>&1")
        }
        val code = u.runIn(d, script, started, onLine)
        return if (code == 0) null else "The upload failed (rclone exit $code). Check the remote in a terminal: rclone lsd ${remote(c)}"
    }

    /**
     * The shell line that deletes the old backups that match [kind]. [name], the file just uploaded, always stays, and the newest
     * [KEEP] - 1 others: names carry the time, so a name sort is a time sort. The arguments come quoted for the shell.
     */
    internal fun prune(target: String, kind: String, name: String) =
        "rclone lsf $target --files-only --include $kind 2>/dev/null | grep -Fxv -- $name | sort -r | tail -n +$KEEP | while read -r f; do rclone deletefile $target/\"\$f\"; done"

    /** The full backup now: exports the `.mttybak` into the Linux system, uploads it, and removes the local copy. */
    fun backUpNow(c: Context, passphrase: CharArray?, progress: (String) -> Unit): String {
        val u = (c.applicationContext as App).userland
        val d = u.installed.value ?: error("Install a Linux system first.")
        if (remote(c) == null) error("Pick a remote first.")
        val name = "mtty-${LocalDateTime.now().toString().take(16).replace(':', '-')}.mttybak"
        val file = File(File(u.root(d), "root"), "$WORK/$name").also { it.parentFile!!.mkdirs() }
        try {
            val warn = file.outputStream().use { out -> Backup.export(c, out, passphrase) { progress("Writing the backup · ${it / (1 shl 20)} MB") } }
            progress("Uploading to ${remote(c)}")
            upload(c, "$WORK/$name", FULL, BackupJob::started, { progress(it.take(120)) })?.let { error(it) }
            prefs(c).edit().putLong("cloud.last", System.currentTimeMillis()).apply()
            return "Uploaded $name to ${target(c)}." + (warn?.let { " $it" } ?: "")
        } finally {
            file.delete() // no half file stays in the Linux system
        }
    }

    /** The overnight run: the small backup goes to the cloud. Returns null, or a short message. Call off the main thread. */
    fun runOvernight(c: Context, started: (Process) -> Unit = {}): String? {
        if (remote(c) == null) return "Pick a remote first."
        val name = SMALL_PREFIX + LocalDateTime.now().toString().take(16).replace(':', '-') + ".tar.gz"
        val u = (c.applicationContext as App).userland
        val home = File(u.root(u.installed.value ?: return "No Linux system yet."), "root")
        val moved = File(home, "$WORK/$name").also { it.parentFile!!.mkdirs() }
        return try {
            // The folder backup packs in the same work folder.
            synchronized(SmallBackup) {
                val (archive, error) = SmallBackup.pack(c)
                if (archive == null) return error
                if (!archive.renameTo(moved)) archive.copyTo(moved, overwrite = true)
                archive.parentFile?.deleteRecursively()
            }
            upload(c, "$WORK/$name", "$SMALL_PREFIX*", started) {}.also { if (it == null) prefs(c).edit().putLong("cloud.last", System.currentTimeMillis()).apply() }
        } finally {
            moved.delete()
        }
    }

    /**
     * Sets the overnight job to the switch. A job (JobScheduler) is part of Android: no new library, no boot receiver, no
     * restricted permission. Android drops it at a reboot; the app sets it again when it starts ([App.onCreate]).
     */
    fun schedule(c: Context, on: Boolean = auto(c)) {
        prefs(c).edit().putBoolean("cloud.auto", on).apply()
        val js = c.getSystemService(JobScheduler::class.java)
        if (!on) { js.cancel(JOB_ID); return }
        if (js.getPendingJob(JOB_ID) != null) return // keep the period it already runs
        js.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(c, CloudBackupJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setRequiresCharging(true)
                .setPeriodic(24L * 60 * 60 * 1000).build(),
        )
    }
}

/** The overnight job of [CloudBackup]: Wi-Fi (unmetered) and charging, once a day. A failure shows a notification. */
class CloudBackupJob : JobService() {
    @Volatile private var process: Process? = null
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        Thread {
            val error = runCatching { CloudBackup.runOvernight(this) { process = it; if (stopped) end() } }.getOrElse { it.message ?: it.toString() }
            // Android stopped the job: it runs again later, so there is nothing to report.
            if (!stopped) {
                error?.let { Logs.w("CloudBackup", it); Notify.backupFailed(this, it) }
                jobFinished(params, false)
            }
        }.apply { isDaemon = true; start() }
        return true
    }

    // The upload ends with the job: a second run must not overlap it.
    override fun onStopJob(params: JobParameters): Boolean { stopped = true; end(); return true }

    private fun end() {
        val p = process ?: return
        val app = application as App
        Thread { app.userland.killTree(p) }.start()
    }
}
