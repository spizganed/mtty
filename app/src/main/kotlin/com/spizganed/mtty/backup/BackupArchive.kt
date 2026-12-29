package com.spizganed.mtty.backup

import com.spizganed.mtty.userland.TarExtract
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/*
 * The file of the backup ([PhoneBackup]) with plain Java only: it opens and restores when Linux is broken.
 * No password: a .tar.gz. With one: a ZIP with that .tar.gz in it, stored and encrypted with AES-256 (WinZip AE-2).
 */

/** What the walk reads of a file. [mode]: all of st_mode. [node]: the same for all names of one hard link, null for a file with one name. [owner]: the "uid:gid" that sidepod stored. */
class Stat(val mode: Int, val size: Long, val mtime: Long, val node: Any? = null, val owner: String? = null) {
    val type get() = mode and 0xF000
}

/** Writes a tar: ustar, and a pax header for what does not fit (long or non-ASCII names, 8 GB and more). */
class TarWriter(private val out: OutputStream) {
    private val buf = ByteArray(1 shl 16)

    fun folder(name: String, st: Stat) = header("$name/", '5', st.mode, st.mtime, 0)
    fun symlink(name: String, st: Stat, target: String) = header(name, '2', 511, st.mtime, 0, target)
    fun hardLink(name: String, st: Stat, first: String) = header(name, '1', st.mode, st.mtime, 0, first)
    fun bytes(name: String, data: ByteArray) { header(name, '0', 384, System.currentTimeMillis() / 1000, data.size.toLong()); out.write(data); pad(data.size.toLong()) }

    /**
     * Writes exactly the size of [st]: the header is out before the data. False when the file had another size by then: a shorter
     * one is filled with zeros, a longer one is cut.
     */
    fun file(name: String, st: Stat, input: InputStream): Boolean {
        header(name, '0', st.mode, st.mtime, st.size)
        var left = st.size
        var whole = true
        while (left > 0) {
            val r = if (whole) try { input.read(buf, 0, minOf(left, buf.size.toLong()).toInt()) } catch (_: IOException) { -1 } else -1
            if (r < 0) { if (whole) { whole = false; buf.fill(0) }; val n = minOf(left, buf.size.toLong()).toInt(); out.write(buf, 0, n); left -= n; continue }
            out.write(buf, 0, r)
            left -= r
        }
        pad(st.size)
        return whole && runCatching { input.read() < 0 }.getOrDefault(false)
    }

    /** The end mark. The caller closes the stream. */
    fun finish() = out.write(ByteArray(1024))

    private fun pad(size: Long) = out.write(ByteArray(((512 - size % 512) % 512).toInt()))

    private fun header(name: String, type: Char, mode: Int, mtime: Long, size: Long, link: String = "") {
        val pax = ByteArrayOutputStream()
        fun fits(s: String) = s.length <= 100 && s.all { it.code in 32..126 }
        if (!fits(name)) pax.write(record("path", name))
        if (!fits(link)) pax.write(record("linkpath", link))
        if (size > MAX_OCTAL) pax.write(record("size", "$size"))
        if (pax.size() > 0) { block("mtty-pax", 'x', 420, 0, pax.size().toLong(), ""); out.write(pax.toByteArray()); pad(pax.size().toLong()) }
        block(name, type, mode, mtime, size, link)
    }

    /** "<length> <key>=<value>\n", where length counts the whole record. */
    private fun record(key: String, value: String): ByteArray {
        val body = " $key=$value\n".toByteArray()
        var n = body.size + 1
        while (n != body.size + "$n".length) n = body.size + "$n".length
        return "$n".toByteArray() + body
    }

    private fun block(name: String, type: Char, mode: Int, mtime: Long, size: Long, link: String) {
        val h = ByteArray(512)
        fun put(off: Int, len: Int, text: String) = text.toByteArray().let { it.copyInto(h, off, 0, minOf(it.size, len)) }
        fun octal(off: Int, len: Int, v: Long) = put(off, len, java.lang.Long.toOctalString(v).padStart(len - 1, '0'))
        put(0, 100, name); octal(100, 8, (mode and 4095).toLong()); octal(108, 8, 0); octal(116, 8, 0)
        if (size <= MAX_OCTAL) octal(124, 12, size) else { h[124] = 0x80.toByte(); for (i in 0 until 8) h[135 - i] = (size shr (8 * i)).toByte() } // base 256
        octal(136, 12, mtime.coerceIn(0, MAX_OCTAL))
        h[156] = type.code.toByte()
        put(157, 100, link); put(257, 8, "ustar\u000000"); put(265, 32, "root"); put(297, 32, "root")
        for (i in 148 until 156) h[i] = 32
        put(148, 8, "%06o\u0000 ".format(h.sumOf { it.toInt() and 255 }))
        out.write(h)
    }

    private companion object { const val MAX_OCTAL = 0x1FFFFFFFFL }
}

/** The AES of a WinZip archive: counter mode with a little-endian counter that starts at 1, then HMAC-SHA1 over the encrypted bytes. */
private class ZipAes(password: CharArray, salt: ByteArray) {
    val check: ByteArray
    private val mac = Mac.getInstance("HmacSHA1")
    private val aes = Cipher.getInstance("AES/ECB/NoPadding")
    private val counters = ByteArray(1 shl 16)
    private val pad = ByteArray(1 shl 16)
    private var at = pad.size
    private var n = 0L

    init {
        val spec = PBEKeySpec(password, salt, 1000, (32 + 32 + 2) * 8)
        val k = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded } finally { spec.clearPassword() }
        aes.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, 0, 32, "AES"))
        mac.init(SecretKeySpec(k, 32, 32, "HmacSHA1"))
        check = k.copyOfRange(64, 66)
    }

    fun crypt(b: ByteArray, off: Int, len: Int) {
        for (i in off until off + len) {
            if (at == pad.size) {
                for (c in pad.indices step 16) { n++; for (k in 0 until 8) counters[c + k] = (n shr (8 * k)).toByte() }
                aes.doFinal(counters, 0, counters.size, pad, 0)
                at = 0
            }
            b[i] = (b[i].toInt() xor pad[at++].toInt()).toByte()
        }
    }
    fun sign(b: ByteArray, off: Int, len: Int) = mac.update(b, off, len)
    fun signature(): ByteArray = mac.doFinal().copyOf(10)
}

private const val AES_EXTRA = 11
private const val ZIP64_EXTRA = 20
private fun le(size: Int, fill: ByteBuffer.() -> Unit): ByteArray = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()
/** Data descriptor, central directory with one entry, and the three end records. Always the zip64 form, so its size is known before the data. */
private fun zipTail(name: Int) = 24 + 46 + name + ZIP64_EXTRA + AES_EXTRA + 56 + 20 + 22

/** A ZIP with one entry [name] whose size nobody knows yet. It needs no seek and no temp file. */
class AesZipOutput(private val out: OutputStream, password: CharArray, name: String) : OutputStream() {
    private val name = name.toByteArray()
    private val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
    private val aes = ZipAes(password, salt)
    private val buf = ByteArray(1 shl 16)
    private var size = 0L
    private var closed = false
    private val time = java.time.LocalDateTime.now().let { (it.year - 1980 shl 25) or (it.monthValue shl 21) or (it.dayOfMonth shl 16) or (it.hour shl 11) or (it.minute shl 5) or it.second / 2 }

    /** Extra field: AE-2, AES-256, the data is stored. */
    private fun ByteBuffer.aesExtra() { putShort(0x9901.toShort()); putShort(7); putShort(2); put('A'.code.toByte()); put('E'.code.toByte()); put(3); putShort(0) }
    private fun ByteBuffer.zip64Extra(plain: Long, packed: Long) { putShort(1); putShort(16); putLong(plain); putLong(packed) }

    init {
        out.write(le(30 + this.name.size + ZIP64_EXTRA + AES_EXTRA) {
            putInt(0x04034b50); putShort(51); putShort(9); putShort(99); putInt(time); putInt(0); putInt(-1); putInt(-1)
            putShort(this@AesZipOutput.name.size.toShort()); putShort((ZIP64_EXTRA + AES_EXTRA).toShort()); put(this@AesZipOutput.name); zip64Extra(0, 0); aesExtra()
        })
        out.write(salt); out.write(aes.check)
    }

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        var o = off
        while (o < off + len) {
            val n = minOf(buf.size, off + len - o)
            System.arraycopy(b, o, buf, 0, n)
            aes.crypt(buf, 0, n); aes.sign(buf, 0, n)
            out.write(buf, 0, n)
            size += n; o += n
        }
    }

    override fun flush() = out.flush()

    override fun close() {
        if (closed) return
        closed = true
        out.write(aes.signature())
        val packed = size + 16 + 2 + 10
        val start = 30L + name.size + ZIP64_EXTRA + AES_EXTRA + packed + 24
        val dir = 46L + name.size + ZIP64_EXTRA + AES_EXTRA
        out.write(le(zipTail(name.size)) {
            putInt(0x08074b50); putInt(0); putLong(packed); putLong(size)
            putInt(0x02014b50); putShort((3 shl 8 or 51).toShort()); putShort(51); putShort(9); putShort(99); putInt(time); putInt(0); putInt(-1); putInt(-1)
            putShort(name.size.toShort()); putShort((ZIP64_EXTRA + AES_EXTRA).toShort()); putShort(0); putShort(0); putShort(0); putInt(33152 shl 16); putInt(0) // 0100600
            put(name); zip64Extra(size, packed); aesExtra()
            putInt(0x06064b50); putLong(44); putShort((3 shl 8 or 51).toShort()); putShort(51); putInt(0); putInt(0); putLong(1); putLong(1); putLong(dir); putLong(start)
            putInt(0x07064b50); putInt(0); putLong(start + dir); putInt(1)
            putInt(0x06054b50); putShort(0); putShort(0); putShort(1); putShort(1); putInt(-1); putInt(-1); putShort(0)
        })
        out.close()
    }
}

/** Reads what [AesZipOutput] wrote, from front to back. A wrong password throws at once. [proven] turns true after the signature at the end. */
class AesZipInput(input: InputStream, password: CharArray) : InputStream() {
    private val inp = DataInputStream(input)
    private val aes: ZipAes
    /** What follows the data: the size is fixed, so the reader keeps that many bytes back and needs no size of the file. */
    private val tail: Int
    private val buf: ByteArray
    private var from = 0
    private var to = 0 // decrypted and signed up to here
    private var filled = 0
    private var size = 0L
    var proven = false
        private set

    init {
        try {
            val h = ByteBuffer.wrap(ByteArray(30).also { inp.readFully(it) }).order(ByteOrder.LITTLE_ENDIAN)
            val name = h.getShort(26).toInt() and 0xFFFF
            val extra = ByteArray(h.getShort(28).toInt() and 0xFFFF)
            if (h.getInt(0) != 0x04034b50 || h.getShort(8).toInt() != 99 || h.getShort(6).toInt() != 9 || extra.size != ZIP64_EXTRA + AES_EXTRA || name > 1000) throw IOException(NOT_OURS)
            inp.readFully(ByteArray(name)); inp.readFully(extra)
            if (extra[ZIP64_EXTRA + 8].toInt() != 3) throw IOException(NOT_OURS)
            aes = ZipAes(password, ByteArray(16).also { inp.readFully(it) })
            if (!ByteArray(2).also { inp.readFully(it) }.contentEquals(aes.check)) throw IOException(WRONG_PASSWORD)
            tail = 10 + zipTail(name)
            buf = ByteArray((1 shl 16) + tail)
        } catch (e: EOFException) { throw IOException(CUT, e) }
    }

    override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (from == to) {
            if (proven) return -1
            System.arraycopy(buf, from, buf, 0, filled - from)
            filled -= from; from = 0; to = 0
            val r = inp.read(buf, filled, buf.size - filled)
            if (r < 0) { prove(); return -1 }
            filled += r
            to = maxOf(0, filled - tail)
            aes.sign(buf, 0, to); aes.crypt(buf, 0, to)
            size += to
        }
        val n = minOf(len, to - from)
        System.arraycopy(buf, from, b, off, n)
        from += n
        return n
    }

    private fun prove() {
        if (filled != tail || !MessageDigest.isEqual(aes.signature(), buf.copyOf(10))) throw IOException(CUT)
        if (ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).getLong(10 + 16) != size) throw IOException(CUT)
        proven = true
    }

    override fun close() = inp.close()

    companion object {
        const val WRONG_PASSWORD = "Wrong password."
        private const val CUT = "The backup file is damaged or cut short."
        private const val NOT_OURS = "This zip is not a mtty backup."
        fun isZip(head: ByteArray) = head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && head[2].toInt() == 3 && head[3].toInt() == 4
    }
}

/** The first file of the backup: what it is, and what it does not hold. */
class Manifest(val app: String, val made: Long, val system: String, val signIns: Boolean, val files: Int, val bytes: Long, val workLeft: Int, val left: List<Pair<String, Why>>, val format: Int = FORMAT) {
    fun json() = JSONObject().put("format", format).put("app", app).put("date", java.time.Instant.ofEpochMilli(made).toString()).put("system", system)
        .put("signIns", signIns).put("files", files).put("bytes", bytes).put("projectLoginsLeftOut", workLeft)
        .put("leftOut", JSONObject().also { o -> left.groupBy({ it.second }, { it.first }).forEach { (w, p) -> o.put(w.name, JSONArray(p)) } })

    companion object {
        const val FORMAT = 1
        /** The folder of the files that mtty adds. The Linux system is beside it, under its own name (ubuntu/root/projects/...). */
        const val OURS = "mtty-backup"
        const val NAME = "$OURS/manifest.json"
        const val PREFS = "$OURS/app-settings.json"
        /** The keys of the vault ([Backup.keysOf]). */
        const val KEYS = "$OURS/keys"
        const val PACKAGES = "$OURS/packages"

        fun of(o: JSONObject): Manifest {
            val left = o.optJSONObject("leftOut")?.let { l -> l.keys().asSequence().flatMap { k -> val w = Why.entries.firstOrNull { it.name == k } ?: Why.System; l.getJSONArray(k).let { a -> (0 until a.length()).map { a.getString(it) to w } } }.toList() }.orEmpty()
            return Manifest(o.getString("app"), java.time.Instant.parse(o.getString("date")).toEpochMilli(), o.getString("system"), o.getBoolean("signIns"), o.getInt("files"), o.getLong("bytes"), o.optInt("projectLoginsLeftOut"), left, o.getInt("format"))
        }

        /** Reads the manifest at the start of [tar], or null when the archive is another one. */
        fun read(tar: InputStream): Manifest? {
            val h = ByteArray(512)
            val d = DataInputStream(tar)
            try {
                d.readFully(h)
                if (String(h, 0, 100, Charsets.US_ASCII).trimEnd('\u0000') != NAME) return null
                val size = String(h, 124, 11, Charsets.US_ASCII).toLongOrNull(8)?.takeIf { it in 0L until (1L shl 26) } ?: return null
                return of(JSONObject(String(ByteArray(size.toInt()).also { d.readFully(it) })))
            } catch (_: EOFException) { return null } catch (_: org.json.JSONException) { return null }
        }
    }
}

/** One walk over the files of a Linux system that belong in the backup. The scan and the writing use the same walk. */
class BackupWalk(private val root: File, private val rules: BackupRules, private val stat: (File) -> Stat?) {
    /** What a scan finds. [folders]: the bytes of each folder that counts for "What's inside". [databases]: the SQLite files. [owners]: the list for Owners.restore. */
    class Scan { val owners = StringBuilder(); var files = 0; var bytes = 0L; var workLeft = 0; val left = ArrayList<Pair<String, Why>>(); val folders = HashMap<String, Long>(); val databases = ArrayList<String>() }

    /** [beside]: the names in its folder. */
    fun interface Visit { fun on(rel: String, file: File, st: Stat, beside: Set<String>) }

    fun scan(progress: (Int) -> Unit = {}): Scan {
        val s = Scan()
        walk({ rel, f, st, beside ->
            s.files++
            if (st.type == FILE) { s.bytes += st.size; if (isDatabase(rel, f, st, beside)) s.databases += rel }
            if (st.owner != null && '\n' !in rel && '\t' !in rel) s.owners.append('/').append(rel).append('\t').append(st.owner).append('\n')
            progress(s.files)
        }, { rel, why -> s.left += rel to why; if (why == Why.SignIn && BackupRules.isWork(rel)) s.workLeft++ }, { rel, n -> if (n >= BIG || rel.count { it == '/' } <= 2) s.folders[rel] = n })
        // Not a silent gap: the rest of the system comes back with its packages.
        root.list()?.sorted()?.filter { it !in setOf("root", "home", "etc") && !it.startsWith(".") }?.forEach { s.left += it to Why.System }
        return s
    }

    /** [etc]: also the changed files of /etc. */
    fun walk(on: Visit, left: (String, Why) -> Unit, folder: (String, Long) -> Unit = { _, _ -> }, etc: Boolean = true) {
        class Later(val rel: String, val siblings: Set<String>, val repo: String)
        /** The folders that git must judge. They wait, so one start of git answers for all of them. */
        var later = ArrayList<Later>()
        val sums = HashMap<String, Long>()
        /** [repo]: the top of the repo around it. */
        fun visit(rel: String, siblings: Set<String>, repo: String?): Long {
            var f = File(root, rel)
            var st = stat(f) ?: run { left(rel, Why.Unread); return 0 }
            if (st.type == LINK) store(Files.readSymbolicLink(f.toPath()).toString(), f.parentFile!!)?.let { real -> // sidepod keeps a hard link as a link to its store
                f = real; st = stat(real)?.let { Stat(it.mode, it.size, it.mtime, real.path, it.owner) } ?: run { left(rel, Why.Unread); return 0 }
            }
            if (st.type != FOLDER && st.type != FILE && st.type != LINK) return 0 // a socket or a pipe lives only while its program runs
            val names = if (st.type == FOLDER) f.list()?.toSortedSet() ?: run { left(rel, Why.Unread); return 0 } else null
            if (names != null && repo != null && rules.mustAsk(rel, true)) { later += Later(rel, siblings, repo); return 0 }
            val why = rules.why(rel, names, siblings, repo != null) ?: when {
                names != null && "CACHEDIR.TAG" in names && isCacheTag(File(f, "CACHEDIR.TAG")) -> Why.Cache
                !rules.signIns && st.type == FILE && BackupRules.mayHoldUrlLogin(rel) && runCatching { BackupRules.holdsUrlLogin(f) }.getOrDefault(true) -> Why.SignIn
                !rules.signIns && st.type == FILE && BackupRules.mayHoldKey(rel) && runCatching { BackupRules.holdsKey(f) }.getOrDefault(true) -> Why.KeyInside
                st.type == FILE && rel.contains("/.local/bin/") && isProgram(f) -> Why.Program
                else -> null
            }
            if (why != null) { left(rel, why); return 0 }
            on.on(rel, f, st, siblings)
            if (names == null) return if (st.type == FILE) st.size else 0
            var sum = 0L
            for (n in names) sum += visit("$rel/$n", names, if (".git" in names) rel else repo)
            sums[rel] = sum
            return sum
        }
        for (top in listOf("root", "home")) if (stat(File(root, top))?.type == FOLDER) visit(top, emptySet(), null)
        while (later.isNotEmpty()) {
            val now = later
            later = ArrayList()
            rules.ask(now.associate { it.rel to it.repo })
            for (l in now) {
                val n = visit(l.rel, l.siblings, l.repo)
                var over = l.rel.substringBeforeLast('/', "")
                while (over.isNotEmpty()) { sums[over] = (sums[over] ?: 0) + n; over = over.substringBeforeLast('/', "") }
            }
        }
        sums.forEach(folder)
        if (etc) for (rel in BackupRules.changedEtc(root)) {
            val f = File(root, rel)
            val st = stat(f) ?: continue
            if (st.type != FILE && st.type != LINK) continue
            if (!rules.signIns && BackupRules.isSignIn(rel, false)) left(rel, Why.SignIn) else on.on(rel, f, st, emptySet())
        }
    }

    private fun head(f: File, n: Int) = runCatching { f.inputStream().use { s -> ByteArray(n).also { s.read(it) } } }.getOrDefault(ByteArray(n))
    private fun isProgram(f: File) = head(f, 4).contentEquals(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
    private fun isCacheTag(f: File) = String(head(f, 43), Charsets.ISO_8859_1) == "Signature: 8a477f597d28d172789f06886806bc55"
    private fun isDatabase(rel: String, f: File, st: Stat, beside: Set<String>) = st.size >= 512 && (rel.substringAfterLast('.', "").lowercase() in DB || JOURNALS.any { rel.substringAfterLast('/') + it in beside }) && String(head(f, 16), Charsets.ISO_8859_1) == "SQLite format 3\u0000"

    companion object {
        const val FILE = 0x8000
        const val FOLDER = 0x4000
        const val LINK = 0xA000
        const val BIG = 200L shl 20
        /** The list that Owners.restore reads. It has the old name of the engine, and that stays. Old backups have it, and older versions of the app look for it. */
        const val OWNERS = "var/lib/fastroot/owners"
        private val DB = setOf("db", "sqlite", "sqlite3", "db3", "vscdb")
        val JOURNALS = listOf("-wal", "-shm", "-journal")

        /** The file in the store of sidepod (/.l2s) that a link in [folder] with the text [to] stands for, or null for a real symbolic link. */
        internal fun store(to: String, folder: File): File? =
            if (!to.substringAfterLast('/').startsWith(".l2s.")) null else (if (to.startsWith("/")) File(to) else File(folder, to)).normalize()
    }
}

/** Writes and proves the archive. */
object BackupArchive {
    private fun plain(out: OutputStream, password: CharArray?) = if (password == null) out else AesZipOutput(out, password, "mtty-backup.tar.gz")

    /**
     * Writes all of [walk] to [out] and closes it. [system]: the name of the folder of the Linux system in the archive. [ours]: more files for
     * [Manifest.OURS]. [snapshots]: the copy of each SQLite file; its journals stay out. Returns the number of entries, and what
     * changed or went away while it was read.
     */
    fun write(out: OutputStream, password: CharArray?, manifest: Manifest, walk: BackupWalk, ours: Map<String, ByteArray>, snapshots: Map<String, File>, stat: (File) -> Stat?, progress: (Long) -> Unit): Pair<Int, List<String>> {
        val system = manifest.system.lowercase()
        val notes = ArrayList<String>()
        val first = HashMap<Any, String>()
        var entries = 0
        var done = 0L
        plain(out, password).use { file ->
            // Level 3: twice as fast as the default, and a few percent bigger.
            ParallelGzip(file, 3).use { gz ->
                val tar = TarWriter(gz)
                tar.bytes(Manifest.NAME, manifest.json().toString(1).toByteArray())
                ours.forEach { (name, data) -> tar.bytes(name, data) }
                entries += 1 + ours.size
                walk.walk({ rel, live, at, _ ->
                    val snap = snapshots[rel]
                    val base = BackupWalk.JOURNALS.firstOrNull { rel.endsWith(it) }?.let { rel.removeSuffix(it) }
                    if (base != null && base in snapshots) return@walk
                    val f = snap ?: live
                    val st = if (snap == null) at else Stat(at.mode, snap.length(), at.mtime)
                    val name = "$system/$rel"
                    try {
                        when (st.type) {
                            BackupWalk.FOLDER -> tar.folder(name, st)
                            BackupWalk.LINK -> tar.symlink(name, st, Files.readSymbolicLink(f.toPath()).toString())
                            else -> {
                                val same = st.node?.let { first.putIfAbsent(it, name) }
                                if (same != null) tar.hardLink(name, st, same)
                                else (try { f.inputStream() } catch (e: IOException) { st.node?.let { first.remove(it) }; notes += "$rel: not read"; return@walk }).use { input ->
                                    // The size of now: the walk read it a moment ago, and a chat grows all the time.
                                    val now = if (snap == null) stat(f)?.let { Stat(st.mode, it.size, st.mtime) } ?: st else st
                                    if (!tar.file(name, now, input)) notes += "$rel: changed while it was read"
                                    done += now.size
                                }
                            }
                        }
                    } catch (e: java.nio.file.NoSuchFileException) { notes += "$rel: gone"; return@walk }
                    entries++
                    progress(done)
                }, { _, _ -> })
                if (notes.isNotEmpty()) { tar.bytes("${Manifest.OURS}/changed.txt", notes.joinToString("\n", postfix = "\n").toByteArray()); entries++ }
                tar.finish()
            }
        }
        return entries to notes
    }

    /** The tar in the backup [input]. */
    class Opened(val tar: InputStream, private val zip: AesZipInput?) {
        /** After the tar was read to its end: the signature of the zip comes after it. */
        fun prove() { if (zip != null) { val rest = ByteArray(1 shl 16); while (zip.read(rest) >= 0) { }; if (!zip.proven) throw IOException("The backup file is damaged.") } }
    }

    fun open(input: InputStream, password: CharArray?): Opened {
        val zip = password?.let { AesZipInput(input, it) }
        return try { Opened(GZIPInputStream(zip ?: input, 1 shl 16), zip) }
        catch (e: java.util.zip.ZipException) { throw IOException(if (zip != null) AesZipInput.WRONG_PASSWORD else "The backup file is damaged.", e) } // the check of a zip is 2 bytes: 1 wrong password of 65536 gets here
        catch (e: EOFException) { throw IOException("The backup file is cut short.", e) }
    }

    /**
     * Reads the whole file back: the checksums, each tar entry, and no sign-in when [signIns] is off. Throws when anything is wrong.
     * [entries]: how many the writer wrote.
     */
    fun prove(input: InputStream, password: CharArray?, system: String, signIns: Boolean, entries: Int) {
        val base = File("/backup-check") // nothing is written
        var n = 0
        val o = open(input, password)
        val folders = HashMap<String, Boolean>()
        TarExtract.check(o.tar, base) { f, folder ->
            n++
            val name = f.path.removePrefix(base.path + "/")
            if (!signIns && name.startsWith("$system/") && BackupRules.isSignIn(name.removePrefix("$system/"), folder, folders)) throw IOException("Stopped: a sign-in got into the backup. Nothing was saved.")
        }
        o.prove()
        if (n != entries) throw IOException("The backup is not complete. Try again.")
    }

    /**
     * The folders for "What's inside", the biggest first: what is directly in the home and in the projects, and each big folder
     * below, as deep as nearly all of its size goes.
     */
    fun rows(folders: Map<String, Long>): List<Pair<String, Long>> {
        fun direct(p: String) = p.startsWith("root/") && p.count { it == '/' } == 1 && p != "root/projects" || p.startsWith("root/projects/") && p.count { it == '/' } == 2
        val under = folders.keys.groupBy { it.substringBeforeLast('/', "") }
        return folders.filter { (p, n) -> p.startsWith("root/") && p != "root/projects" && (direct(p) && n > 0 || n >= BackupWalk.BIG && under[p].orEmpty().none { folders.getValue(it) >= n * 9 / 10 }) }
            .toList().sortedByDescending { it.second }
    }
}
