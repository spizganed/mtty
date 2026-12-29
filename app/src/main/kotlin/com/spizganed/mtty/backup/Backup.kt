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
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Backup and restore of everything in the app, in one file: each Linux system (programs, projects, agent chats,
 * logins, keys), and the app settings. A fresh install restores it and needs no download.
 * The file holds the logins, so the user picks: encrypted with a passphrase, or plain (anyone with the file can read it).
 *
 * Encrypted file: MAGIC, salt, PBKDF2 iterations, then chunks of AES-256-GCM. Inside: gzip of a tar.
 * Plain file: [MAGIC_PLAIN], then the gzip of the same tar.
 * MEOWBAK2 (now): a tar of the app data folder (filesDir), without caches and temp files.
 * MEOWBAK1 (older versions): a tar of the home folder of one Linux system. A restore still reads it.
 */
object Backup {
    private const val MAGIC = "MEOWBAK2"
    private const val MAGIC_HOME = "MEOWBAK1"
    private const val MAGIC_PLAIN = "MTTYPLN1"
    /** The app settings, in the data folder while a backup or a restore runs. */
    private const val ALL_PREFS = "app-prefs.json"
    private const val ITERATIONS = 200_000
    private const val MAX_ITERATIONS = 10_000_000
    const val MIN_PASS = 8
    private const val CHUNK = 1 shl 20
    private const val LAST = 1 shl 31
    /** The keys of the vault ([keysOf]), in the data folder while a backup or a restore runs. */
    private const val KEYS = "keys-in-backup"
    /** Where a home backup (MEOWBAK1) keeps the app settings. */
    private const val PREFS_FILE = ".config/mtty/app-prefs.json"
    // Prefs that belong to one install: the distro.
    private val OWN_PREFS = setOf("distro")

    private fun home(context: Context, distro: Distro) = File(Userland(context).root(distro), "root")

    /**
     * Writes everything of the app to [out]. [passphrase] null writes a plain file.
     * [progress] gets the bytes written; it can throw to stop the backup.
     * Returns null, or a warning when tar could not read some files (the backup holds all the others).
     */
    fun export(context: Context, out: OutputStream, passphrase: CharArray?, progress: (Long) -> Unit): String? {
        if (passphrase != null && passphrase.size < MIN_PASS) throw IOException("Type a password of $MIN_PASS characters or more first.")
        val dir = context.filesDir
        val prefsFile = File(dir, ALL_PREFS)
        val keysFile = File(dir, KEYS)
        prefsFile.writeText(prefsToJson(context.getSharedPreferences("mtty", Context.MODE_PRIVATE), all = true).toString())
        try {
            keysOf((context.applicationContext as App).keys.vault, passphrase, PhoneBackup.providerKeys(context))?.let(keysFile::writeBytes)
            // toybox tar keeps no xattrs: the stored owners of fastroot go into a list in each system.
            for (d in Distro.entries) File(dir, d.name.lowercase()).takeIf { it.isDirectory }?.let { Owners.save(it) }
            val skip = mutableListOf("./shm", "./restore-unfinished", "./speech") // speech: a download
            skip += downloads()
            // The vault itself opens only on this phone.
            skip += listOf("", ".part", ".broken*").map { "./${com.spizganed.mtty.keys.KeyVault.FILE}$it" }
            for (d in Distro.entries) {
                if (!File(dir, d.name.lowercase()).isDirectory) continue
                val r = "./${d.name.lowercase()}"
                // storage and sdcard: the mount points of the phone storage (fastroot binds), not files of the system.
                skip += listOf("$r/tmp", "$r/var/cache", "$r/var/tmp", "$r/root/.cache", "$r/root/.npm", "$r/storage", "$r/sdcard") +
                    listOf(".config/mtty/token", ".config/mtty/mttyd.port").map { "$r/root/$it" }
            }
            // A SQLite WAL and its shm file belong to the db file of the same moment. A copy of a live db pairs them wrongly
            // and the restored db is "malformed" (OpenCode). Without them the db opens at its last checkpoint.
            // So the newest rows go from the WAL into the db first.
            val open = Distro.entries.filter { File(dir, "${it.name.lowercase()}/root").isDirectory }.flatMap { flushDatabases(context, it) }
            skip += listOf("*-wal", "*-shm")
            val err = File(context.cacheDir, "backup-tar.err")
            // The key comes first: tar starts only when the encryption can take its output.
            val enc = if (passphrase != null) Encrypt(Counting(out, progress), passphrase)
                else Counting(out, progress).also { it.write(MAGIC_PLAIN.toByteArray()) }
            val tar = ProcessBuilder(listOf("/system/bin/tar", "-c", "-C", dir.path) + skip.map { "--exclude=$it" } + ".")
                .redirectError(err).start()
            try {
                enc.use { GZIPOutputStream(it, 1 shl 16).use { gz -> tar.inputStream.use { it.copyTo(gz, 1 shl 16) } } }
            } catch (e: Exception) {
                tar.destroy()
                throw e
            }
            return listOfNotNull(
                tarResult(tar.waitFor()) { err.readLines().firstOrNull().orEmpty() },
                if (open.isEmpty()) null else "The newest entries of ${open.joinToString(", ")} are not in the backup: a program used the file. Close the chats and back up again to get them.",
            ).joinToString("\n").ifEmpty { null }
        } finally {
            prefsFile.delete()
            keysFile.delete()
            passphrase?.fill('\u0000')
        }
    }

    /** Writes the WAL of each SQLite database in the home of [d] into its db file. Gives the names of those that kept one. */
    private fun flushDatabases(context: Context, d: Distro): List<String> {
        val left = mutableListOf<String>()
        runCatching {
            (context.applicationContext as App).userland.runIn(d, FLUSH) { if (it.startsWith(LEFT)) left += it.removePrefix(LEFT).substringAfterLast('/').removeSuffix("-wal") }
        }.onFailure { Logs.w("Backup", "flush the databases", it) }
        return left.distinct()
    }
    private const val LEFT = "left:"
    private const val FLUSH = """cd ~ && find . -xdev \( -name node_modules -o -path ./projects -o -path ./.cache \) -prune -o -name '*-wal' -size +0 -print 2>/dev/null | while IFS= read -r w; do
        python3 - "${'$'}{w%-wal}" <<'P' 2>/dev/null || echo "left:${'$'}w"
import sqlite3, sys
c = sqlite3.connect(sys.argv[1], timeout=5)
sys.exit(c.execute("PRAGMA wal_checkpoint(TRUNCATE)").fetchone()[0])
P
        done"""

    /**
     * The downloads of an install (DistroInstaller) at the top of the data folder. Exact names: in the toybox tar of Android 9
     * to 13 a "*" also matches "/", so a pattern for the top folder left out the files of the user too.
     */
    internal fun downloads() = Distro.entries.flatMap { d -> "./${d.name.lowercase()}".let { listOf("$it.tar.gz", "$it.tar.gz.part", "$it.sums") } } + "./archlinux.sums"

    /**
     * Null, or a warning. tar goes on after a file it cannot read and exits with 1 at the end. Any other [code] (137: Android
     * killed it) means a cut backup: it throws, and the caller deletes the file.
     */
    internal fun tarResult(code: Int, error: () -> String): String? = when (code) {
        0 -> null
        1 -> "Some files could not be read: " + error().take(160)
        else -> throw IOException("tar stopped with code $code: the backup is not complete. Try again.")
    }

    /**
     * The passphrase that opens the file: the typed text, else the text without the spaces at its ends, else that text with
     * one space after it. A phone keyboard adds a space after a word, so a backup can carry one the user did not mean.
     * Only the header and the first chunk are read for each try.
     */
    fun passphraseFor(open: () -> InputStream, typed: String): CharArray {
        val tries = listOf(typed, typed.trim(), typed.trim() + " ").distinct()
        for (t in tries) {
            val ok = runCatching { open().use { Decrypt(it, t.toCharArray()).open() } }.isSuccess
            if (ok) return t.toCharArray()
        }
        return typed.toCharArray()
    }

    /** True when [head] (the first 8 bytes of a file) starts a plain full backup: it needs no passphrase. */
    fun isPlain(head: ByteArray) = head.size >= MAGIC_PLAIN.length && String(head, 0, MAGIC_PLAIN.length, Charsets.ISO_8859_1) == MAGIC_PLAIN

    /**
     * Restores the file that [open] opens. A full backup goes into the app data folder; an old home backup goes into the home
     * folder of [distro]. It reads the file two times: the first pass checks all of it and the free space, and changes nothing.
     * [beforeWrite] runs between the two: it stops the Linux system. Start the app again after it. Returns null, or a warning
     * that names the entries that could not be written. [passphrase] is ignored for a plain file. [progress] gets the name of
     * the pass and the bytes read.
     */
    fun import(context: Context, distro: Distro?, open: () -> InputStream, passphrase: CharArray, beforeWrite: () -> Unit, progress: (String, Long) -> Unit): String? =
        try { importAll(context, distro, open, passphrase, beforeWrite, progress) } finally { passphrase.fill('\u0000') }

    /** The marks of the finished install steps (Userland.mark), at the top of a full backup. */
    private val STEP_MARK = Regex("[a-z]+\\.step\\d+")
    /** The free space that a restore leaves: the Linux system still runs during the check. */
    private const val SPARE = 200L shl 20

    /** Reads all of [tar] before a restore into [dir] writes anything: throws when it is damaged or does not fit. */
    internal fun check(tar: InputStream, dir: File, system: (File) -> File? = { null }, onEntry: (File) -> Unit = {}) {
        val missing = TarExtract.check(tar, dir, system) { f, _ -> onEntry(f) } + SPARE - dir.usableSpace
        if (missing > 0) throw IOException("Not enough free space. Free ${(missing shr 20) + 1} MB, then restore again.")
    }

    /** Runs the part of a restore that writes. An error in it leaves old and new files mixed: the text says so. */
    internal fun <T> write(work: () -> T): T = try { work() } catch (e: Exception) {
        throw IOException("The restore did not finish, so old and new files are mixed. Restore again. ${e.message ?: e}", e)
    }

    private fun importAll(context: Context, distro: Distro?, open: () -> InputStream, passphrase: CharArray, beforeWrite: () -> Unit, progress: (String, Long) -> Unit): String? {
        fun folder(full: Boolean) = if (full) context.filesDir else home(context, distro ?: throw IOException("This backup is from an older version: install Ubuntu first, then restore it."))
        val marks = mutableListOf<File>()
        open().use { input ->
            val (tar, full) = unpacked(Counting.reader(input) { progress("Checking", it) }, passphrase)
            val dir = folder(full)
            check(tar, dir) { if (full && it.parentFile == dir && STEP_MARK.matches(it.name)) marks += it }
        }
        beforeWrite()
        // Android can end the app while it writes. The mark stays then, and the next start says so ([unfinished]).
        val mark = unfinishedMark(context).apply { createNewFile() }
        return write {
            open().use { input ->
                val (tar, full) = unpacked(Counting.reader(input) { progress("Restoring", it) }, passphrase)
                writeAll(context, tar, full, folder(full), marks, passphrase)
            }.also { mark.delete() }
        }
    }

    /** The keys for a backup: all of them under its [password]. With none, only those of the own providers, as plain text, when the user wants it ([plain]). */
    internal fun keysOf(vault: com.spizganed.mtty.keys.KeyVault, password: CharArray?, plain: Boolean): ByteArray? =
        if (password != null) vault.export(password) else if (plain) vault.exportProviders() else null

    /** Adds the keys of a restored backup to the vault and deletes [file]. Null, or a line for the user: a bad key list does not stop the restore. */
    internal fun takeKeys(vault: com.spizganed.mtty.keys.KeyVault, file: File, password: CharArray?): String? {
        if (!file.isFile) return null
        return try {
            val data = file.readBytes()
            if (data.firstOrNull() == '['.code.toByte()) vault.import(data, null) else if (password != null) vault.import(data, password)
            null
        } catch (e: IOException) { "The keys are not back. ${e.message}" } finally { file.delete() }
    }

    /** The Settings page of the backup, by its name there. */
    const val PAGE = "Backup"

    internal fun unfinishedMark(context: Context) = File(context.filesDir, "restore-unfinished")

    /** True when the last restore stopped while it wrote: old and new files are mixed until a restore runs to its end. */
    fun unfinished(context: Context) = unfinishedMark(context).exists()

    /** The tar in the backup file [input], and true for a full backup or false for an old home backup. */
    internal fun unpacked(input: InputStream, passphrase: CharArray): Pair<InputStream, Boolean> {
        val counted = java.io.PushbackInputStream(input, MAGIC_PLAIN.length)
        val head = ByteArray(MAGIC_PLAIN.length)
        var got = 0
        while (got < head.size) { val r = counted.read(head, got, head.size - got); if (r < 0) break; got += r }
        val plain = got == head.size && isPlain(head)
        val dec: InputStream = if (plain) counted else {
            counted.unread(head, 0, got)
            Decrypt(counted, passphrase).also { it.open() }
        }
        return GZIPInputStream(dec, 1 shl 16) to (plain || (dec as Decrypt).magic == MAGIC)
    }

    private fun writeAll(context: Context, tar: InputStream, full: Boolean, dir: File, marks: List<File>, passphrase: CharArray): String? {
        // Our own unpack, not toybox tar: toybox stops at a read-only folder of the old system and follows its absolute symlinks.
        val failed = TarExtract.extract(tar, dir, marks.map { it.name }, lenient = true, linkTarget = { moveLink(it, context.packageName) })
        val keys = if (full) takeKeys((context.applicationContext as App).keys.vault, File(dir, KEYS), passphrase) else null
        val prefs = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)
        val prefsFile = File(dir, if (full) ALL_PREFS else PREFS_FILE)
        if (prefsFile.exists()) {
            jsonToPrefs(JSONObject(prefsFile.readText()), prefs, all = full)
            prefsFile.delete()
        }
        // The Dev app must not take the network identity of the release app (a restore brings the Tailscale node key):
        // its Tailscale stays off until the user turns it on.
        if (devApp) prefs.edit().putBoolean("ts", false).commit()
        if (full) for (d in Distro.entries) {
            // The backup leaves /tmp out. It must exist with the sticky bit (see Userland.unpack).
            val root = File(dir, d.name.lowercase())
            if (root.isDirectory) File(root, "tmp").apply { mkdirs(); android.system.Os.chmod(path, 1023) }
            // The backup has no entry for "/": the folder keeps 0700, and a fake user such as nobody cannot enter it.
            if (root.isDirectory) android.system.Os.chmod(root.path, 493)
            if (root.isDirectory) Owners.restore(root)
            // tar keeps no counts of hard links either: without them the last rm of a name left its file in the store.
            if (root.isDirectory) (context.applicationContext as App).userland.sweep(d, "counts")
        }
        // Last: with its marks a system counts as installed, and Install skips its steps.
        marks.forEach { it.createNewFile() }
        return listOfNotNull(if (failed.isEmpty()) null else "${failed.size} entries could not be written, for example ${failed.first().take(160)}", keys).joinToString(" ").ifEmpty { null }
    }

    // The earlier app name too (Migration): a backup of it restores here.
    private val OTHER_APP_FILES = Regex("^/data/(?:data|user/0)/com\\.spizganed\\.(?:mtty|meowtty)(?:\\.dev)?/files/")

    /** A hard link (link2symlink) of an old system holds the absolute path of the app that made it: a restore from the other app moves it here. */
    internal fun moveLink(target: String, pkg: String) = OTHER_APP_FILES.replaceFirst(target, "/data/data/$pkg/files/")

    /** Each pref as [type, value], so an Int comes back as an Int. */
    internal fun prefsToJson(p: android.content.SharedPreferences, all: Boolean) = JSONObject().also { o ->
        for ((k, v) in p.all) {
            if (!all && k in OWN_PREFS) continue
            o.put(k, when (v) {
                is Boolean -> JSONArray(listOf("b", v))
                is Int -> JSONArray(listOf("i", v))
                is Long -> JSONArray(listOf("l", v))
                is Float -> JSONArray(listOf("f", v.toDouble()))
                is String -> JSONArray(listOf("s", v))
                is Set<*> -> JSONArray(listOf("set", JSONArray(v.toList())))
                else -> continue
            })
        }
    }

    internal fun jsonToPrefs(o: JSONObject, p: android.content.SharedPreferences, all: Boolean) {
        val e = p.edit()
        for (k in o.keys()) {
            if (!all && k in OWN_PREFS) continue
            // One bad entry must not stop the restore of the others.
            val a = o.optJSONArray(k) ?: continue
            runCatching { when (a.getString(0)) {
                "b" -> e.putBoolean(k, a.getBoolean(1))
                "i" -> e.putInt(k, a.getInt(1))
                "l" -> e.putLong(k, a.getLong(1))
                "f" -> e.putFloat(k, a.getDouble(1).toFloat())
                "s" -> e.putString(k, a.getString(1))
                "set" -> e.putStringSet(k, a.getJSONArray(1).let { s -> (0 until s.length()).map { s.getString(it) }.toSet() })
            } }
        }
        e.commit()
    }

    private fun key(passphrase: CharArray, salt: ByteArray, iterations: Int) =
        PBEKeySpec(passphrase, salt, iterations, 256).let { spec ->
            try { SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES") }
            finally { spec.clearPassword() }
        }

    /** The nonce is the chunk number. The header word (size and last-chunk flag) is authenticated, so a cut file is found. */
    private fun cipher(mode: Int, key: SecretKeySpec, n: Long, header: Int) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, key, GCMParameterSpec(128, ByteArray(12).also { b -> for (i in 0 until 8) b[11 - i] = (n shr (8 * i)).toByte() }))
        updateAAD(byteArrayOf((header ushr 24).toByte(), (header ushr 16).toByte(), (header ushr 8).toByte(), header.toByte()))
    }

    internal class Encrypt(out: OutputStream, passphrase: CharArray) : OutputStream() {
        private val out = DataOutputStream(out)
        private val key: SecretKeySpec
        private val buf = ByteArray(CHUNK)
        private var n = 0
        private var chunk = 0L

        init {
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            key = key(passphrase, salt, ITERATIONS)
            this.out.write(MAGIC.toByteArray())
            this.out.write(salt)
            this.out.writeInt(ITERATIONS)
        }

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var left = len
            while (left > 0) {
                if (n == CHUNK) emit(false) // a full chunk is written only when more data follows: the last one carries the flag
                val c = minOf(left, CHUNK - n)
                System.arraycopy(b, o, buf, n, c)
                n += c; o += c; left -= c
            }
        }

        private fun emit(last: Boolean) {
            val header = (n + 16) or (if (last) LAST else 0)
            val data = cipher(Cipher.ENCRYPT_MODE, key, chunk++, header).doFinal(buf, 0, n)
            out.writeInt(header)
            out.write(data)
            n = 0
        }

        private var closed = false

        override fun close() {
            if (closed) return
            closed = true
            emit(true)
            out.close()
        }
    }

    internal class Decrypt(input: InputStream, private val passphrase: CharArray) : InputStream() {
        private val inp = DataInputStream(input)
        private var key: SecretKeySpec? = null
        /** The format of the file: [MAGIC] or [MAGIC_HOME]. Set by [open]. */
        var magic = ""

        /** Reads the header and the first chunk: a wrong passphrase fails here. */
        fun open() { if (key == null) next() }
        private var buf = ByteArray(0)
        private var pos = 0
        private var chunk = 0L
        private var done = false

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            while (pos == buf.size) {
                if (done) return -1
                next()
            }
            val c = minOf(len, buf.size - pos)
            System.arraycopy(buf, pos, b, off, c)
            pos += c
            return c
        }

        private fun next() {
            try {
                if (key == null) {
                    magic = String(ByteArray(MAGIC.length).also { inp.readFully(it) })
                    if (magic != MAGIC && magic != MAGIC_HOME) throw IOException("This is not a mtty backup.")
                    val salt = ByteArray(16).also { inp.readFully(it) }
                    val iterations = inp.readInt()
                    // The count comes from the file: a huge or negative one must not hang the app or crash it.
                    if (iterations !in 1..MAX_ITERATIONS) throw IOException("The backup file is damaged.")
                    key = key(passphrase, salt, iterations)
                }
                val header = inp.readInt()
                val size = header and LAST.inv()
                if (size < 16 || size > CHUNK + 16) throw IOException("The backup file is damaged.")
                val data = ByteArray(size).also { inp.readFully(it) }
                buf = cipher(Cipher.DECRYPT_MODE, key!!, chunk++, header).doFinal(data)
                pos = 0
                done = header and LAST != 0
            } catch (e: javax.crypto.AEADBadTagException) {
                throw IOException(if (chunk == 1L) "Wrong password, or the file is damaged." else "The backup file is damaged.")
            } catch (e: java.io.EOFException) {
                throw IOException("The backup file is cut short.")
            }
        }
    }

    internal class Counting(private val out: OutputStream, private val progress: (Long) -> Unit) : OutputStream() {
        private var total = 0L
        override fun write(b: Int) { out.write(b); total++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); total += len; progress(total) }
        override fun close() = out.close()

        companion object {
            fun reader(input: InputStream, progress: (Long) -> Unit) = object : InputStream() {
                private var total = 0L
                override fun read(): Int = input.read().also { if (it >= 0) total++ }
                override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also { if (it > 0) { total += it; progress(total) } }
                override fun close() = input.close()
            }
        }
    }
}
