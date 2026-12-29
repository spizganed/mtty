package com.spizganed.mtty.backup

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.DocumentsContract
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.ErrnoException
import android.system.Os
import android.util.Base64
import com.spizganed.mtty.App
import com.spizganed.mtty.BuildConfig
import com.spizganed.mtty.LinkService
import com.spizganed.mtty.Notify
import com.spizganed.mtty.daemon.Agent
import com.spizganed.mtty.devApp
import com.spizganed.mtty.platform.Logs
import com.spizganed.mtty.platform.Owners
import com.spizganed.mtty.ui.settings.BackupJob
import com.spizganed.mtty.ui.settings.FIRST_START_GUIDE_DONE
import com.spizganed.mtty.userland.Distro
import com.spizganed.mtty.userland.Step
import com.spizganed.mtty.userland.TarExtract
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The backup: one file, `mtty-backup.tar.gz` or with a password `mtty-backup.zip`, in Download/mtty of the phone. It holds what cannot
 * be downloaded again ([BackupRules]); a restore installs a fresh system and its packages. The old one stays until the new one is
 * written, read back and proven. [tick] makes it every night and copies it to the PC and Google Drive. The older backups are [Backup] and
 * [SmallBackup]: [restore] reads them too.
 */
object PhoneBackup {
    private const val PLAIN = "mtty-backup.tar.gz"
    private const val LOCKED = "mtty-backup.zip"
    private const val PART = ".part"
    private const val OLD = ".old"
    private const val WORK = "root/.cache/mtty-backup"
    private const val SPARE = 300L shl 20
    private const val EVERY_MS = 22L * 3600 * 1000
    private const val RETRY_MS = 6L * 3600 * 1000

    // Settings --------------------------------------------------------------------------------------------------

    private fun prefs(c: Context) = c.getSharedPreferences("mtty", Context.MODE_PRIVATE)
    fun last(c: Context) = prefs(c).getLong("phoneBackup.last", 0L)
    fun size(c: Context) = prefs(c).getLong("phoneBackup.size", 0L)
    fun nightly(c: Context) = prefs(c).getBoolean("phoneBackup.nightly", false)
    fun setNightly(c: Context, on: Boolean) = prefs(c).edit().putBoolean("phoneBackup.nightly", on).apply()
    fun signIns(c: Context) = prefs(c).getBoolean("phoneBackup.signIns", false)
    fun setSignIns(c: Context, on: Boolean) = prefs(c).edit().putBoolean("phoneBackup.signIns", on).apply()
    /** The keys of own providers go into a backup with no password, as plain text. */
    fun providerKeys(c: Context) = prefs(c).getBoolean("phoneBackup.providerKeys", false)
    fun setProviderKeys(c: Context, on: Boolean) = prefs(c).edit().putBoolean("phoneBackup.providerKeys", on).apply()
    fun unticked(c: Context): Set<String> = prefs(c).getStringSet("phoneBackup.unticked", null).orEmpty()
    fun setUnticked(c: Context, v: Set<String>) = prefs(c).edit().putStringSet("phoneBackup.unticked", v).apply()
    /** The programs that the last restore could not install, or null. */
    fun notInstalled(c: Context) = prefs(c).getString("phoneBackup.notInstalled", null)
    /** The lists of a restore of which something failed, for [installAgain]. */
    private fun again(c: Context) = File(c.filesDir, "mtty-backup-again")
    fun canInstallAgain(c: Context) = again(c).isDirectory
    fun installAgain(app: App) {
        packages(app).parentFile!!.mkdirs()
        if (again(app).renameTo(packages(app))) tick(app)
    }

    fun hasPassword(c: Context) = prefs(c).getBoolean("phoneBackup.password", false)

    /**
     * The nightly run needs the password, so it is stored: encrypted with a key of the Android key store, in a file of its own that no
     * backup holds. After a restore on another phone [hasPassword] is true and the password is gone: [password] throws then, and no
     * open file is written by surprise.
     */
    fun setPassword(c: Context, p: String?) {
        val own = c.getSharedPreferences("phone-backup", Context.MODE_PRIVATE)
        if (p == null) own.edit().clear().commit() else {
            val aes = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, storeKey()) }
            own.edit().putString("password", Base64.encodeToString(aes.iv + aes.doFinal(p.toByteArray()), Base64.NO_WRAP)).commit()
        }
        prefs(c).edit().putBoolean("phoneBackup.password", p != null).commit()
    }

    private fun password(c: Context): CharArray? {
        if (!hasPassword(c)) return null
        return runCatching {
            val b = Base64.decode(c.getSharedPreferences("phone-backup", Context.MODE_PRIVATE).getString("password", null)!!, Base64.NO_WRAP)
            val aes = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, storeKey(), GCMParameterSpec(128, b, 0, 12)) }
            String(aes.doFinal(b, 12, b.size - 12)).toCharArray()
        }.getOrElse { throw IOException("Set the backup password again. This phone does not have it.") }
    }

    /** The AES key [alias] of the Android key store. The first call makes it. */
    internal fun storeKey(alias: String = "phone-backup"): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    // The place of the file -------------------------------------------------------------------------------------

    /** Where the file lies. Order: [clean], [begin], [read], [commit]. Before [commit] the old backup is not touched. */
    private interface Place {
        /** Removes what a killed run left. */
        fun clean()
        fun begin(name: String): OutputStream
        fun free(): Long
        fun read(): InputStream
        fun commit()
        /** The finished file for another app. */
        fun uri(c: Context): Uri?
    }

    private class FilePlace(val dir: File) : Place {
        private lateinit var name: String
        private val part get() = File(dir, name + PART)
        override fun clean() { for (n in listOf(PLAIN, LOCKED)) File(dir, n + PART).delete() }
        override fun begin(name: String): OutputStream {
            this.name = name
            dir.mkdirs()
            return try { FileOutputStream(part) } catch (e: IOException) { throw IOException("The Download folder does not take the file.", e) }
        }
        override fun free() = dir.usableSpace
        override fun read(): InputStream = part.inputStream()
        override fun commit() {
            java.io.RandomAccessFile(part, "rw").use { it.fd.sync() }
            Os.rename(part.path, File(dir, name).path) // atomic: it takes the place of the old one
            File(dir, other(name)).delete() // the one backup changed its form
        }
        fun file() = listOf(PLAIN, LOCKED).map { File(dir, it) }.filter { it.isFile }.maxByOrNull { it.lastModified() }
        override fun uri(c: Context) = file()?.let { androidx.core.content.FileProvider.getUriForFile(c, "${c.packageName}.share", it) }
    }

    /** A folder that the user picked. Its files cannot be replaced in one step: the old one gets another name first, and goes last. */
    private class TreePlace(private val c: Context, private val tree: Uri) : Place {
        private val r = c.contentResolver
        private lateinit var name: String
        private var part: Uri? = null
        private fun files(): Map<String, Uri> {
            val out = HashMap<String, Uri>()
            r.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)), arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { while (it.moveToNext()) out[it.getString(1)] = DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)) }
            return out
        }
        private fun delete(u: Uri?) { if (u != null) Logs.tryLog("Backup", "delete in the folder") { DocumentsContract.deleteDocument(r, u) } }
        override fun clean() {
            val there = files()
            for (n in listOf(PLAIN, LOCKED)) {
                delete(there[n + PART])
                val old = there[n + OLD] ?: continue
                if (n in there || other(n) in there) delete(old) else DocumentsContract.renameDocument(r, old, n) // killed between the two names
            }
        }
        override fun begin(name: String): OutputStream {
            this.name = name
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            part = DocumentsContract.createDocument(r, parent, "application/octet-stream", name + PART)
            return part?.let { r.openOutputStream(it) } ?: throw IOException("The folder does not take a new file. Pick another folder.")
        }
        override fun free() = runCatching { r.openFileDescriptor(part!!, "r")!!.use { Os.fstatvfs(it.fileDescriptor).let { s -> s.f_bavail * s.f_frsize } } }.getOrDefault(Long.MAX_VALUE)
        override fun read(): InputStream = r.openInputStream(part!!) ?: throw IOException("The new backup cannot be read back.")
        override fun commit() {
            val there = files()
            val old = there[name]?.let { DocumentsContract.renameDocument(r, it, name + OLD) ?: throw IOException("The old backup stays: the folder did not let it go.") }
            DocumentsContract.renameDocument(r, part!!, name) ?: throw IOException("The new backup did not get its name.")
            delete(old); delete(there[other(name)])
        }
        override fun uri(c: Context) = files().let { it[PLAIN] ?: it[LOCKED] }
    }

    private fun other(name: String) = if (name == PLAIN) LOCKED else PLAIN

    /** The name of the folder in Download. Only the real app has "mtty": no other build may touch the real backup. */
    val FOLDER = if (BuildConfig.APPLICATION_ID == "com.spizganed.mtty") "mtty" else "mtty-dev-test"

    private fun place(c: Context): Place? {
        if (allFiles() && !ownFolder(c)) return FilePlace(File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER))
        val tree = prefs(c).getString("backupDir", null)?.let(Uri::parse) ?: return null
        return if (c.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }) TreePlace(c, tree) else null
    }

    /** Android 11 and later: "All files access". Before it the user picks a folder. */
    fun allFiles() = Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()

    fun hasPlace(c: Context) = place(c) != null

    private const val OWN_FOLDER = "phoneBackup.ownFolder"
    /** The user picked a folder in place of Download/[FOLDER]. */
    fun ownFolder(c: Context) = prefs(c).getBoolean(OWN_FOLDER, false)
    /** [tree]: a folder with lasting access, or null for Download/[FOLDER]. The last backup stays where it is. */
    fun setFolder(c: Context, tree: Uri?) {
        prefs(c).edit().putBoolean(OWN_FOLDER, tree != null).apply { if (tree != null) putString("backupDir", tree.toString()) }.apply()
    }
    /** Where the backup goes, for people: "Download/mtty". Null: no place yet. */
    fun folderName(c: Context): String? = when {
        allFiles() && !ownFolder(c) -> "Download/$FOLDER"
        !hasPlace(c) -> null
        else -> prefs(c).getString("backupDir", null)?.let { DocumentsContract.getTreeDocumentId(Uri.parse(it)) }?.let { id -> id.substringAfter(':').ifEmpty { id.substringBefore(':') } }
    }
    /** The name of the archive that the next run writes. */
    fun fileName(c: Context) = if (hasPassword(c)) LOCKED else PLAIN

    /** The backup in its folder, also the one of an earlier install of mtty. */
    fun file(c: Context): Uri? = runCatching { place(c)?.uri(c) }.getOrNull()

    fun shareIntent(c: Context): Intent? {
        val uri = file(c) ?: return null
        val send = Intent(Intent.ACTION_SEND).setType("application/octet-stream").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri("mtty backup", uri)
        return Intent.createChooser(send, "Share the backup")
    }

    // Back up ---------------------------------------------------------------------------------------------------

    internal fun stat(f: File): Stat? = try {
        Os.lstat(f.path).let { 
            // A file with a stored owner has the shared group of the app and not its own (Owners). Only then the slow look at the attribute.
            val owner = if (it.st_gid != it.st_uid && it.st_mode and 0xF000 != BackupWalk.LINK) try { String(Os.getxattr(f.path, "user.fr.owner")) } catch (_: ErrnoException) { null } else null
            Stat(it.st_mode, it.st_size, it.st_mtime, if (it.st_nlink > 1 && it.st_mode and 0xF000 == BackupWalk.FILE) "${it.st_dev}:${it.st_ino}" else null, owner)
        }
    } catch (_: ErrnoException) { null }

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private fun walk(app: App, d: Distro, unticked: Set<String>) =
        BackupWalk(app.userland.root(d), BackupRules(signIns(app), unticked) { askGit(app, d, it) }, ::stat)

    /** One program in Linux asks git about all of [folders]. A repo that git cannot read gives no answer. */
    private fun askGit(app: App, d: Distro, folders: Map<String, String>): Map<String, GitSays> {
        val began = System.nanoTime()
        val list = File(app.userland.root(d), "$GIT_WORK.json").apply { parentFile!!.mkdirs(); writeText(gitQuestion(folders)) }
        val script = File(list.path.removeSuffix("json") + "py").apply { writeText(ASK_GIT) }
        var said = emptyMap<String, GitSays>()
        try { app.userland.runIn(d, "python3 -I /$GIT_WORK.py /$GIT_WORK.json 2>/dev/null") { l -> if (l.startsWith("{")) said = gitAnswer(l) } }
        finally { list.delete(); script.delete() }
        Logs.i("Backup", "git: ${folders.size} folders, ${said.size} answers, ${(System.nanoTime() - began) / 1_000_000} ms")
        return said
    }
    private const val GIT_WORK = "root/.cache/mtty-backup-git"

    internal fun gitQuestion(folders: Map<String, String>) = JSONObject().also { o ->
        folders.entries.groupBy({ it.value }, { it.key }).forEach { (top, all) -> o.put("/$top", JSONArray(all.map { "/$it" })) }
    }.toString()

    internal fun gitAnswer(line: String): Map<String, GitSays> = JSONObject(line).let { o ->
        o.keys().asSequence().associate { k -> k.removePrefix("/") to o.getString(k).let { GitSays('t' in it, 'i' in it, 'p' in it) } }
    }

    /** Reads {top: [folder]} and prints {folder: letters}: t holds files of the repo, i ignored itself, p the folder over it is ignored. */
    internal val ASK_GIT = """
        import json, os, subprocess, sys
        said = {}
        for top, dirs in json.load(open(sys.argv[1])).items():
            def git(*a, **k):
                r = subprocess.run(['git', '-c', 'core.fsmonitor=false', '-C', top, *a], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, **k)
                if r.returncode > 1: raise OSError
                return set(os.fsdecode(r.stdout).split('\0')[:-1])
            try:
                rel = {d: os.path.relpath(d, top) for d in dirs}
                asked = set(rel.values()) | {os.path.dirname(r) for r in rel.values()} - {''}
                ignored = git('check-ignore', '-z', '--stdin', input=os.fsencode(''.join(r + '\0' for r in asked)))
                tracked = set()
                names = list(rel.values())
                for i in range(0, len(names), 500):
                    for f in git('--literal-pathspecs', 'ls-files', '-z', '--', *names[i:i + 500]):
                        while '/' in f:
                            f = os.path.dirname(f)
                            if f in tracked: break
                            tracked.add(f)
                for d, r in rel.items():
                    said[d] = 't' * (r in tracked) + 'i' * (r in ignored) + 'p' * (os.path.dirname(r) in ignored)
            except OSError: pass
        print(json.dumps(said))
    """.trimIndent() + "\n"

    /** What is in the backup now, for "What's inside": the unticked folders have their size too. */
    fun look(app: App): BackupWalk.Scan = walk(app, system(app), emptySet()).scan()

    private fun system(app: App): Distro {
        if (app.userland.halted) throw IOException("Ubuntu is stopped. Restart the app.")
        return app.userland.installed.value ?: throw IOException("Install Ubuntu first.")
    }

    /** Makes the backup. Returns a line for the screen. Call it in [BackupJob]. */
    fun run(app: App): String {
        val d = system(app)
        val place = place(app) ?: throw IOException("Open Backup and tap Back Up Now to allow the Download folder.")
        val password = password(app)
        val root = app.userland.root(d)
        val work = File(root, WORK)
        val wake = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mtty:backup")
        wake.acquire(3 * 3600 * 1000L)
        try {
            place.clean()
            BackupJob.progress("Looking at your files")
            val began = System.nanoTime()
            val walk = walk(app, d, unticked(app))
            val scan = walk.scan { if (it % 5000 == 0) BackupJob.progress("Looking at your files · $it") }
            Logs.i("Backup", "looked at ${scan.files} files in ${(System.nanoTime() - began) / 1_000_000} ms")
            work.deleteRecursively()
            val snapshots = prepare(app, d, work, scan.databases)
            val ours = HashMap<String, ByteArray>()
            ours[Manifest.PREFS] = Backup.prefsToJson(prefs(app), all = true).toString().toByteArray()
            File(work, "packages").listFiles()?.filter { it.length() > 0 }?.forEach { ours["${Manifest.PACKAGES}/${it.name}"] = it.readBytes() }
            if (Owners.modesFile(root).exists()) ours["${d.name.lowercase()}/${BackupWalk.OWNERS}"] = scan.owners.toString().toByteArray()
            val agents = agents(app)?.filter { it.installed }?.map { it.id }.orEmpty()
            if (agents.isNotEmpty()) ours[AGENTS] = agents.joinToString("\n", postfix = "\n").toByteArray()
            Backup.keysOf(app.keys.vault, password, providerKeys(app))?.let { ours[Manifest.KEYS] = it }
            val signIns = signIns(app)
            val manifest = Manifest(BuildConfig.VERSION_NAME, System.currentTimeMillis(), d.name, signIns, scan.files, scan.bytes, scan.workLeft, scan.left)

            val out = place.begin(if (password == null) PLAIN else LOCKED)
            // Text and code shrink to less than half, pictures not at all: 60 % is a careful guess. The writing stops in time when it is wrong.
            val missing = scan.bytes * 6 / 10 + SPARE - place.free()
            if (missing > 0) { out.close(); throw IOException("Not enough free space. Free ${(missing shr 20) + 1} MB, or untick folders in What's Inside.") }
            var looked = 0L
            var size = 0L
            val (entries, notes) = BackupArchive.write(Backup.Counting(out) { size = it }, password, manifest, walk, ours, snapshots, ::stat) { done ->
                BackupJob.progress("Writing the backup · ${percent(done, scan.bytes)}%")
                if (done - looked > 128L shl 20) { looked = done; if (place.free() < SPARE / 2) throw IOException("The phone is full. The old backup is still there. Free some space, or untick folders in What's Inside.") }
            }
            place.read().use { s -> BackupArchive.prove(Backup.Counting.reader(s) { BackupJob.progress("Checking the backup · ${percent(it, size)}%") }, password, d.name.lowercase(), signIns, entries) }
            place.commit()
            prefs(app).edit().putLong("phoneBackup.last", System.currentTimeMillis()).putLong("phoneBackup.size", size).commit()
            notes.firstOrNull()?.let { Logs.w("Backup", "${notes.size} files changed while the backup read them") }
            return listOfNotNull(
                "The backup is done and checked.",
                if (notes.isEmpty()) null else "${notes.size} files changed while it ran. The list is in the backup.",
                scan.left.count { it.second == Why.KeyInside }.let { n -> if (n == 0) null else "$n settings file${if (n == 1) "" else "s"} with a key left out: see What's Inside." },
                if (scan.databases.size > snapshots.size) "${scan.databases.size - snapshots.size} databases were in use and are plain copies." else null,
                if (ours.keys.none { it.startsWith(Manifest.PACKAGES) && it != AGENTS }) "The list of your programs is missing: Linux did not answer." else null,
                if (agents.isEmpty()) "No agent is in the list of programs." else null,
            ).joinToString(" ")
        } finally {
            password?.fill('\u0000')
            work.deleteRecursively()
            Logs.tryLog("Backup", "clean up") { place.clean() }
            if (wake.isHeld) wake.release()
        }
    }

    private fun percent(n: Long, all: Long) = if (all <= 0) 100 else (n * 100 / all).coerceAtMost(100)

    /**
     * Two things that need Linux: a copy of each database with the backup call of SQLite (a plain copy of a file in use is broken), and the
     * names of the installed packages. When Linux does not run, nothing writes to the databases: their files go in as they are.
     */
    private fun prepare(app: App, d: Distro, work: File, databases: List<String>): Map<String, File> {
        val db = File(work, "db").apply { mkdirs() }
        File(work, "packages").mkdirs()
        File(work, "list.json").writeText(JSONArray(databases.map { "/$it" }).toString())
        File(work, "run.sh").writeText(PREPARE)
        val done = HashMap<String, File>()
        app.userland.runIn(d, "bash /$WORK/run.sh", BackupJob::started) { l ->
            BackupJob.progress("Reading databases and programs")
            if (l.startsWith("db ")) l.substring(3).toIntOrNull()?.let { i -> databases.getOrNull(i)?.let { done[it] = File(db, "$i") } }
        }
        return done.filterValues { it.isFile }
    }

    private val PREPARE = """
        cd /$WORK || exit 1
        export PATH="${'$'}HOME/.cargo/bin:${'$'}PATH"
        python3 - <<'P'
        import json, os, sqlite3, urllib.parse
        for i, p in enumerate(json.load(open('list.json'))):
            to = 'db/%d' % i
            try:
                a = sqlite3.connect('file:' + urllib.parse.quote(p) + '?mode=ro', uri=True, timeout=10)
                b = sqlite3.connect(to)
                a.backup(b)
                b.close(); a.close()
                print('db %d' % i, flush=True)
            except Exception:
                if os.path.exists(to): os.unlink(to)
        P
        cd packages
        if command -v apt-mark >/dev/null; then apt-mark showmanual > apt.txt 2>/dev/null
        elif command -v pacman >/dev/null; then pacman -Qqen > pacman.txt 2>/dev/null
        elif command -v dnf >/dev/null; then dnf -q repoquery --userinstalled --qf '%{name}\n' > dnf.txt 2>/dev/null; fi
        npm ls -g --depth=0 --json 2>/dev/null | python3 -c 'import json,sys
        for n, v in json.load(sys.stdin).get("dependencies", {}).items(): print(n + "@" + v["version"] if "version" in v else n)' > npm.txt 2>/dev/null
        python3 -m pip list --user --format=freeze > pip.txt 2>/dev/null
        cargo install --list 2>/dev/null | sed -n 's/^\([^ ]*\) v\([^ :]*\):${'$'}/\1@\2/p' > cargo.txt
        exit 0
    """.trimIndent() + "\n"

    // Every night, and the copies -------------------------------------------------------------------------------

    /** From LinkService, every 30 minutes: the packages of a restore, else the nightly backup, else a copy that still waits. */
    fun tick(app: App) {
        if (app.userland.halted || app.userland.installed.value == null || BackupJob.state.value.busy) return
        val now = System.currentTimeMillis()
        when {
            packages(app).isDirectory -> if (online(app)) BackupJob.start(app, "Installing your programs") { installPackages(app) }
            !SmallBackup.charging(app) -> {}
            nightly(app) && now - last(app) >= EVERY_MS && now - prefs(app).getLong("phoneBackup.failed", 0L) >= RETRY_MS -> BackupJob.start(app, "Writing the backup", canCancel = true) {
                try { runAndCopy(app) } catch (e: Exception) {
                    prefs(app).edit().putLong("phoneBackup.failed", System.currentTimeMillis()).apply()
                    if (!BackupJob.cancelled) Notify.backupFailed(app, e.message ?: e.toString())
                    throw e
                }
            }
            CopyTo.entries.any { waits(app, it) } -> BackupJob.start(app, "Copying the backup", canCancel = true) { runCatching { copyAll(app) }; "The backup is done and checked." }
        }
    }

    /** The other places of the backup. A PC that is off is normal: the copy waits for it, with no alert. */
    enum class CopyTo(val key: String) { Pc("phoneBackup.pc"), Drive("phoneBackup.drive") }

    fun copies(c: Context, to: CopyTo) = prefs(c).getBoolean(to.key, false)
    fun setCopies(c: Context, to: CopyTo, on: Boolean) = prefs(c).edit().putBoolean(to.key, on).remove(to.key + ".state").apply()
    private fun waits(c: Context, to: CopyTo) = copies(c, to) && last(c) > prefs(c).getLong(to.key + ".done", 0L)
    fun copied(c: Context, to: CopyTo) = prefs(c).getLong(to.key + ".done", 0L)
    /** What the page says of [to]: why the last copy waits, or null when nothing is wrong. */
    fun copyState(c: Context, to: CopyTo) = prefs(c).getString(to.key + ".state", null)

    fun pcHost(c: Context) = prefs(c).getString("phoneBackup.pc.host", "")!!
    fun pcUser(c: Context) = prefs(c).getString("phoneBackup.pc.user", "")!!
    fun pcFolder(c: Context) = prefs(c).getString("phoneBackup.pc.folder", "mtty-backup")!!
    fun setPc(c: Context, host: String, user: String, folder: String) =
        prefs(c).edit().putString("phoneBackup.pc.host", host.trim()).putString("phoneBackup.pc.user", user.trim()).putString("phoneBackup.pc.folder", folder.trim().trim('/')).remove("phoneBackup.pc.done").apply()

    /** The backup, then its copies. A cancel of a copy keeps the backup, and the copy waits. */
    fun runAndCopy(app: App): String = run(app).also { runCatching { copyAll(app) } }

    /** Copies the newest backup to each place that does not have it. A failure is a line on the page, not an error. */
    fun copyAll(app: App) {
        for (to in CopyTo.entries.filter { waits(app, it) }) {
            val made = last(app)
            val state = try { copy(app, to) } catch (e: Exception) { Logs.w("Backup", "copy to $to", e); BackupJob.progress("Copying"); "The copy did not work. mtty tries again." }
            prefs(app).edit().apply { if (state == null) putLong(to.key + ".done", made).remove(to.key + ".state") else putString(to.key + ".state", state) }.commit()
        }
    }

    private fun copy(app: App, to: CopyTo): String? {
        val d = app.userland.installed.value ?: return "Waits for Linux"
        val place = place(app) as? FilePlace ?: return "Needs All files access"
        val file = place.file() ?: return "No backup yet"
        val net = app.getSystemService(ConnectivityManager::class.java)
        if (net.activeNetwork == null || net.isActiveNetworkMetered) return "Waits for Wi-Fi"
        val lines = ArrayDeque<String>()
        val command = if (to == CopyTo.Pc) pcCommand(pcHost(app), pcUser(app), pcFolder(app), file.name, other(file.name)) ?: return "Check the address of your PC"
            else "rclone copyto $BOUND/${file.name} $DRIVE:mtty/${file.name} --stats 2s --stats-one-line -v 2>&1 && { rclone deletefile $DRIVE:mtty/${other(file.name)} >/dev/null 2>&1; true; }"
        val where = if (to == CopyTo.Pc) "your PC" else "Google Drive"
        BackupJob.progress("Copying to $where")
        val code = app.userland.runIn(d, command, BackupJob::started, extra = listOf("${place.dir.path}:$BOUND")) { l ->
            lines += l; if (lines.size > 40) lines.removeFirst()
            BackupJob.progress("Copying to $where" + (Regex("""\b(\d+)%""").find(l)?.let { " · ${it.groupValues[1]}%" } ?: ""))
        }
        BackupJob.progress("Copying to $where") // throws after a cancel
        return if (code == 0) null else if (to == CopyTo.Pc) pcTrouble(lines.joinToString("\n")) else driveTrouble(lines.joinToString("\n"))
    }

    /** The folder of the backup in the Linux system while a copy runs. */
    private const val BOUND = "/mnt/mtty-backup"
    /** The name of our sign-in in the config of the tool. The tool keeps the login: mtty never reads it. */
    private const val DRIVE = "mtty-drive"

    /** Sends [file] with sftp under another name first, so a cut copy never takes the place of the good one. Null: a bad address. */
    internal fun pcCommand(host: String, user: String, folder: String, file: String, other: String): String? {
        if (!Regex("""[A-Za-z0-9][A-Za-z0-9.:_%-]*""").matches(host) || !Regex("""[A-Za-z0-9_][A-Za-z0-9._\\@ -]*""").matches(user) || folder.any { it < ' ' }) return null
        fun s(p: String) = "\"" + p.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val parts = folder.split('/').filter { it.isNotEmpty() }
        val dir = (if (folder.startsWith("/")) "/" else "") + parts.joinToString("/")
        val at = if (dir.isEmpty()) "" else "$dir/"
        val batch = parts.indices.map { "-mkdir " + s((if (folder.startsWith("/")) "/" else "") + parts.take(it + 1).joinToString("/")) } +
            listOf("put ${s("$BOUND/$file")} ${s("$at$file$PART")}", "-rm ${s("$at$file$OLD")}", "-rename ${s("$at$file")} ${s("$at$file$OLD")}", "rename ${s("$at$file$PART")} ${s("$at$file")}", "-rm ${s("$at$file$OLD")}", "-rm ${s("$at$other")}")
        return "printf '%s\\n' ${batch.joinToString(" ") { q(it) }} | sftp -b - -o BatchMode=yes -o ConnectTimeout=12 -o ServerAliveInterval=15 -o StrictHostKeyChecking=accept-new -o ${q("User=$user")} ${q(if (':' in host) "[$host]" else host)} 2>&1"
    }

    internal fun pcTrouble(said: String) = when {
        "IDENTIFICATION HAS CHANGED" in said || "Host key verification failed" in said -> "This is another PC than before. Check the address"
        "Permission denied (" in said || "Too many authentication failures" in said -> "Your PC does not know the key yet"
        "command not found" in said -> "Install openssh-client in Linux"
        "dest open" in said || "No such file" in said || "write remote" in said || "Couldn't rename" in said -> "Your PC did not take the file. Check the folder and its free space"
        else -> "Waits for your PC"
    }

    internal fun driveTrouble(said: String) = when {
        "storageQuotaExceeded" in said || "storage quota" in said -> "Google Drive is full"
        "invalid_grant" in said || "couldn't find section" in said || "didn't find section" in said || "empty token" in said || "token expired" in said -> "Sign in to Google Drive again"
        "rateLimitExceeded" in said || "userRateLimit" in said -> "Google is busy. mtty tries again"
        "accessNotConfigured" in said || "SERVICE_DISABLED" in said -> "Turn on the Drive API in your Google project"
        "invalid_client" in said || "unauthorized_client" in said || "deleted_client" in said -> "Sign in with your own Google key"
        "command not found" in said -> "Turn it on again"
        else -> "Waits for the internet"
    }

    /** The public half of the SSH key of this phone. [make]: makes a key when there is none. Only the .pub file is read. */
    fun publicKey(app: App, make: Boolean): String? {
        val d = app.userland.installed.value ?: return null
        val ssh = File(app.userland.root(d), "root/.ssh")
        fun there() = listOf("id_ed25519.pub", "id_ecdsa.pub", "id_rsa.pub").map { File(ssh, it) }.firstOrNull { it.isFile }?.readText()?.trim()
        there()?.let { return it }
        if (!make) return null
        app.userland.runIn(d, "mkdir -p -m 700 ~/.ssh && [ -e ~/.ssh/id_ed25519 ] || ssh-keygen -q -t ed25519 -N '' -C mtty -f ~/.ssh/id_ed25519") {}
        return there()
    }

    /** The sign-in at Google goes through a client of the user: Google ends the one that all users of the tool shared (2026).
     *  The tool keeps its ID and secret, mtty does not. True: it has them from the last sign-in. */
    fun ownDrive(c: Context) = prefs(c).getBoolean("phoneBackup.drive.own", false)
    internal val CLIENT_ID = Regex("""[0-9]+-[a-z0-9]+\.apps\.googleusercontent\.com""")
    internal val CLIENT_SECRET = Regex("""[A-Za-z0-9_-]{8,}""")

    /** An empty [id]: the client of the last sign-in. */
    internal fun driveSignIn(id: String, secret: String) =
        if (id.isEmpty()) "rclone config update $DRIVE config_is_local=true config_refresh_token=true"
        else "rclone config create $DRIVE drive scope=drive.file config_is_local=true client_id=${q(id)} client_secret=${q(secret)}"

    /** Turns the copy to Google Drive on: installs what it needs, then the sign-in in the browser. It may see only files that mtty made. */
    fun signInToDrive(app: App, id: String, secret: String, open: (String) -> Unit): String {
        val d = system(app)
        if (!CloudBackup.installed(app)) {
            BackupJob.progress("Getting ready")
            if (CloudBackup.install(app) { BackupJob.progress("Getting ready") } != null) throw IOException("Google Drive could not be set up. Check the internet, then try again.")
        }
        BackupJob.progress("Waiting for the sign-in in your browser")
        var opened = false
        // The app opens the address in the browser of the phone: the tool must not open one in Linux too.
        val code = app.userland.runIn(d, "b=\$(mktemp -d) && ln -s /bin/true \$b/xdg-open && PATH=\$b:\$PATH timeout 600 ${driveSignIn(id, secret)} 2>&1", BackupJob::started) { l ->
            BackupJob.progress("Waiting for the sign-in in your browser")
            if (!opened) Regex("""http://127\.0\.0\.1:\d+/auth\S*""").find(l)?.let { opened = true; open(it.value) }
        }
        BackupJob.progress("Signed in")
        if (code != 0) throw IOException("The sign-in did not finish. Check the client ID and the secret.")
        prefs(app).edit().putBoolean("phoneBackup.drive.own", true).apply()
        setCopies(app, CopyTo.Drive, true)
        copyAll(app)
        return copyState(app, CopyTo.Drive) ?: "Google Drive has the backup."
    }

    // Restore ---------------------------------------------------------------------------------------------------

    /** What a picked file is. [password]: it asks for one. */
    enum class Kind(val password: Boolean = false) { New, Locked(true), Small, OldPlain, OldLocked(true), Unknown }

    fun kind(open: () -> InputStream): Kind = runCatching {
        val head = open().use { s -> ByteArray(8).also { var n = 0; while (n < 8) { val r = s.read(it, n, 8 - n); if (r < 0) break; n += r } } }
        when {
            AesZipInput.isZip(head) -> Kind.Locked
            SmallBackup.isSmall(head) -> if (open().use { Manifest.read(BackupArchive.open(it, null).tar) } != null) Kind.New else Kind.Small
            Backup.isPlain(head) -> Kind.OldPlain
            String(head, Charsets.ISO_8859_1).startsWith("MEOWBAK") -> Kind.OldLocked
            else -> Kind.Unknown
        }
    }.getOrDefault(Kind.Unknown)

    /** Restores [open], of any [kind]. The app must start again after it. Returns a line for the screen. Call it in [BackupJob]. */
    suspend fun restore(app: App, kind: Kind, open: () -> InputStream, typed: String): String {
        val d = app.userland.installed.value
        fun stop() {
            if (app.userland.running.value) throw IOException("Wait until the install ends, then restore.")
            app.stopLinux()
        }
        val warn = when (kind) {
            Kind.New -> restoreNew(app, open, null, ::stop)
            Kind.Locked -> restoreNew(app, open, typed.toCharArray(), ::stop)
            Kind.Small -> SmallBackup.restore(app, d ?: throw IOException("Install Ubuntu first, then restore this backup."), open, ::stop)
            Kind.OldPlain, Kind.OldLocked -> Backup.import(app, d, open, if (kind == Kind.OldPlain) CharArray(0) else Backup.passphraseFor(open, typed), ::stop) { pass, n -> BackupJob.progress("$pass · ${n shr 20} MB") }
            Kind.Unknown -> throw IOException("This file is not a mtty backup.")
        }
        return "Restored. Restart the app." + (warn?.let { " $it" } ?: "")
    }

    private suspend fun restoreNew(app: App, open: () -> InputStream, password: CharArray?, stop: () -> Unit): String? {
        val dir = app.filesDir
        val m = open().use { Manifest.read(BackupArchive.open(it, password).tar) } ?: throw IOException("This file is not a mtty backup.")
        if (m.format > Manifest.FORMAT) throw IOException("This backup is from a newer mtty. Update the app first.")
        val d = Distro.entries.firstOrNull { it.name == m.system } ?: throw IOException("This mtty has no ${m.system}. Update the app first.")
        // It holds the homes and changed files of /etc, not a whole system: it needs the same system under it.
        if (d != Distro.Ubuntu && !app.userland.isInstalled(d)) throw IOException("This backup needs ${d.label}, and mtty installs only Ubuntu now. Nothing changed. Open the file on a PC to copy your files out of it.")
        val tops = setOf(d.name.lowercase(), Manifest.OURS, "fonts") // fonts: in backups of 3.10.0 and older
        // The hard links of the Linux system go into its store. The other folders have none.
        val linux = app.userland.root(d)
        val system = { f: File -> linux.takeIf { f.path.startsWith(it.path + "/") } }
        open().use { s ->
            val o = BackupArchive.open(Backup.Counting.reader(s) { BackupJob.progress("Checking the backup · ${it shr 20} MB") }, password)
            Backup.check(o.tar, dir, system) { if (it.path.removePrefix(dir.path + "/").substringBefore('/') !in tops) throw IOException("The backup file is damaged.") }
            o.prove()
        }
        val mark = Backup.unfinishedMark(app)
        if (!app.userland.isInstalled(d)) {
            if (app.userland.running.value) throw IOException("Wait until the install ends, then restore.")
            if (!LinkService.running) app.startForegroundService(Intent(app, LinkService::class.java))
            BackupJob.progress("Installing ${d.label}")
            if (!app.userland.install(d)) throw IOException("${d.label} could not be installed, so nothing was restored. " + app.userland.steps.value.firstOrNull { it.state == Step.State.Failed }?.detail.orEmpty())
        }
        stop()
        mark.createNewFile()
        return Backup.write {
            File(dir, Manifest.OURS).deleteRecursively()
            again(app).deleteRecursively()
            val accounts = Accounts(File(linux, "etc"))
            val failed = open().use { s ->
                TarExtract.extract(BackupArchive.open(Backup.Counting.reader(s) { BackupJob.progress("Restoring · ${it shr 20} MB") }, password).tar, dir, emptyList(), lenient = true, linkTarget = { Backup.moveLink(it, app.packageName) }, system = system)
            }
            val root = app.userland.root(d)
            app.userland.fixRootMode(root)
            accounts.merge()
            Owners.restore(root)
            File(dir, Manifest.PREFS).takeIf { it.isFile }?.let { Backup.jsonToPrefs(JSONObject(it.readText()), prefs(app), all = true); it.delete() }
            prefs(app).edit().putBoolean(FIRST_START_GUIDE_DONE, true).commit() // no setup guide over a restored system
            // The Dev app must not take the network identity of the release app: its Tailscale stays off until the user turns it on.
            if (devApp) prefs(app).edit().putBoolean("ts", false).commit()
            val keys = Backup.takeKeys(app.keys.vault, File(dir, Manifest.KEYS), password)
            app.userland.use(d)
            mark.delete()
            listOfNotNull(if (failed.isEmpty()) null else "${failed.size} files could not be written, for example ${failed.first().take(160)}", keys).joinToString(" ").ifEmpty { null }
        }
    }

    /** The package lists of a restore, until they are installed. */
    private fun packages(c: Context) = File(c.filesDir, Manifest.PACKAGES)

    /** After a restore and a restart: installs what the lists name. A program that fails never fails the restore: [notInstalled] names it. */
    private suspend fun installPackages(app: App): String {
        val d = system(app)
        val lists = packages(app)
        val work = File(app.userland.root(d), WORK).apply { deleteRecursively(); mkdirs() }
        lists.listFiles()?.filter { it.name != File(AGENTS).name }?.forEach { f -> File(work, f.name).writeText(f.readLines().filter { PACKAGE.matches(it) }.joinToString("") { "$it\n" }) }
        File(work, "run.sh").writeText(INSTALL)
        val failed = ArrayList<String>()
        app.userland.runIn(d, "bash /$WORK/run.sh", BackupJob::started) { l ->
            if (l.startsWith("failed: ")) failed += l.substring(8)
            if (l.startsWith("why: ") && failed.size <= 5) Logs.w("Backup", "not installed: " + l.substring(5).take(400)) // often one reason for all
            if (l.startsWith("now: ")) BackupJob.progress("Installing your programs · ${l.substring(5)}")
        }
        val agents = File(app.filesDir, AGENTS).takeIf { it.isFile }?.readLines()?.filter { it.isNotBlank() }.orEmpty()
        if (agents.isNotEmpty()) failed += installAgents(app, agents)
        prefs(app).edit().apply { if (failed.isEmpty()) remove("phoneBackup.notInstalled") else putString("phoneBackup.notInstalled", failed.joinToString(", ")) }.commit()
        work.deleteRecursively()
        again(app).deleteRecursively()
        if (failed.isNotEmpty()) lists.renameTo(again(app))
        lists.parentFile!!.deleteRecursively()
        return if (failed.isEmpty()) "Your programs are back." else "Your programs are back, but not ${failed.size} of them."
    }

    /** The ids of the agents that were installed. Their installers are in mttyd (apAgentDefs), and npm, apt and pip do not know most of them. */
    private const val AGENTS = "${Manifest.PACKAGES}/agents.txt"

    /** The agents of mttyd as they are now, or null when it does not answer. */
    private fun agents(app: App, seconds: Int = 10): List<Agent>? = runBlocking {
        val setup = app.mttyd.agentSetup
        withTimeoutOrNull(seconds * 1000L) {
            app.mttyd.connected.first { it }
            val seen = setup.agentLists.value
            setup.refreshAgents()
            setup.agentLists.first { it > seen }
            setup.agents.value
        }
    }

    /** Lets mttyd install each of [ids] that is missing, one after the other, as Settings, Agents does. Returns the names of those that failed. */
    private suspend fun installAgents(app: App, ids: List<String>): List<String> {
        // Before the lists are deleted: the next check tries again.
        val there = agents(app, 180) ?: throw IOException("Your agents are not back yet. mtty tries again.")
        val setup = app.mttyd.agentSetup
        return ids.filter { id ->
            val a = there.firstOrNull { it.id == id } ?: return@filter true
            if (a.installed) return@filter false
            BackupJob.progress("Installing your programs · ${a.name}")
            setup.install(id)
            fun now(l: List<Agent>) = l.firstOrNull { it.id == id }
            withTimeoutOrNull(15_000) { setup.agents.first { now(it)?.busy != null } }
            val end = withTimeoutOrNull(30 * 60_000L) { setup.agents.first { l -> now(l)?.let { it.busy == null } == true } }
            end?.let(::now)?.installed != true
        }.map { id -> there.firstOrNull { it.id == id }?.name ?: id }
    }

    /** A package name, with a version for npm, pip and cargo. No option can look like one. */
    internal val PACKAGE = Regex("""[@A-Za-z0-9][A-Za-z0-9@/._+:=~!-]*""")

    private val INSTALL = """
        cd /$WORK || exit 1
        export PATH="${'$'}HOME/.cargo/bin:${'$'}PATH" DEBIAN_FRONTEND=noninteractive
        exec </dev/null
        # All at once is fast. When one name is gone, each alone.
        all() { # <list> <command...>
          [ -s "${'$'}1" ] || return 0
          mapfile -t p < "${'$'}1"; shift
          echo "now: ${'$'}{#p[@]}"
          "${'$'}@" "${'$'}{p[@]}" >/dev/null 2>&1 && return 0
          for x in "${'$'}{p[@]}"; do echo "now: ${'$'}x"; "${'$'}@" "${'$'}x" >why.txt 2>&1 || { echo "failed: ${'$'}x"; echo "why: ${'$'}x: ${'$'}(tail -n 3 why.txt | tr '\n' ' ')"; }; done
        }
        if [ -s apt.txt ] && command -v apt-get >/dev/null; then
          echo "now: package lists"
          # mttyd installs its own tools at the first start: wait until it is done, for the lists and for the packages.
          for i in ${'$'}(seq 120); do apt-get -o APT::Update::Error-Mode=any update >why.txt 2>&1 && break; grep -q 'Could not get lock' why.txt || break; sleep 5; done
          dpkg-query -W -f '${'$'}{Package}\n' 2>/dev/null | sort -u > have; sort -u apt.txt | comm -23 - have > want
          all want apt-get install -y -o DPkg::Lock::Timeout=1800 -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold
        fi
        command -v pacman >/dev/null && all pacman.txt pacman -Sy --noconfirm --needed
        command -v dnf >/dev/null && all dnf.txt dnf install -y
        all npm.txt npm install -g
        all pip.txt python3 -m pip install --user --break-system-packages
        all cargo.txt cargo install
        exit 0
    """.trimIndent() + "\n"

    private fun online(c: Context) = c.getSystemService(ConnectivityManager::class.java).activeNetwork != null
}
