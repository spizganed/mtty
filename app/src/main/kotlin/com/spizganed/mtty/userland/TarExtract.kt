package com.spizganed.mtty.userland
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.system.Os
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.zip.ZipException

/**
 * Unpacks a tar stream (ustar, pax, GNU long names) into a folder with plain file calls of the app. No program of the
 * Linux system runs, so the unpack works before the system exists.
 * Left out: owners, times of folders, device nodes, special mode bits. A file keeps its time and its mode (with u+rw).
 * A hard link becomes one in the store of fastroot ([HardLinks]) when [system] gives the Linux system of its place, else a copy with the same time.
 * [skip] holds paths (no leading "./") that the unpack leaves out with everything below them.
 * [lenient]: an entry that fails (a symlink over a full folder, a file that cannot open) does not stop the unpack;
 * the result lists the failures. A restore over an existing system uses it. Otherwise the first failure throws.
 * [linkTarget] maps the target of each symlink (a restore from the other app moves absolute links to its own folder).
 * [owners]: a file or folder whose owner in the archive is not root gets it as a stored owner of fastroot (the tarball of a
 * new system: /etc/shadow belongs to the group shadow). Not for a backup: its archive holds the uid of the app.
 * [fixModes]: writes no file. A file at mode 0600 gets the mode of the archive, and its owner when [owners]. A folder gets its
 * owner. [onFixed] gets true for each file it fixed, and false for a fixed file that differs from the archive in size or time
 * (a newer tarball: the mode is a guess by path).
 * [dry]: writes nothing. It gets the place and the size of each entry (see [check]).
 */
object TarExtract {
    /**
     * Reads a whole backup and writes nothing: a damaged or cut one throws. Returns the most free bytes that an unpack into
     * [root] needs at one time: a file that replaces another one frees the old one first. [onEntry] gets the place of each entry, and true for a folder.
     */
    fun check(input: InputStream, root: File, system: (File) -> File? = { null }, onEntry: (File, Boolean) -> Unit = { _, _ -> }): Long {
        var grown = 0L
        var most = 0L
        try {
            extract(input, root, emptyList(), system = system, dry = { f, size, folder ->
                onEntry(f, folder)
                val old = runCatching { Files.readAttributes(f.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS) }.getOrNull()
                grown += onDisk(size) - (old?.let { onDisk(if (it.isRegularFile) it.size() else 0L) } ?: 0L)
                most = maxOf(most, grown)
            })
            // The checksum of a gzip file comes after the end mark of the tar: read to the end, so gzip compares it.
            val rest = ByteArray(1 shl 16)
            while (input.read(rest) >= 0) { }
        } catch (e: EOFException) {
            throw IOException("The backup file is cut short.", e)
        } catch (e: ZipException) {
            throw IOException("The backup file is damaged.", e)
        }
        return most
    }

    /** The space of a file of [size] bytes: whole blocks of 4 KB, and one for its inode. */
    private fun onDisk(size: Long) = (size + 4095) / 4096 * 4096 + 4096

    /** The files that SQLite keeps beside a database. */
    private val JOURNALS = listOf("-wal", "-shm", "-journal")

    private fun isDatabase(f: File) = f.inputStream().use { s -> ByteArray(16).also { s.read(it) } }.contentEquals("SQLite format 3\u0000".toByteArray())

    fun extract(input: InputStream, root: File, skip: List<String>, lenient: Boolean = false, linkTarget: (String) -> String = { it }, owners: Boolean = false, fixModes: Boolean = false, system: (File) -> File? = { null }, dry: ((File, Long, Boolean) -> Unit)? = null, onFixed: (Boolean) -> Unit = {}, onEntry: () -> Unit = {}): List<String> {
        val failed = mutableListOf<String>()
        val rootPath = root.canonicalPath
        val safe = HashSet<String>()
        val journals = HashSet<String>() // the journal files that this archive brought
        val header = ByteArray(512)
        val buf = ByteArray(1 shl 16)
        var longName: String? = null
        var longLink: String? = null
        var pax = mapOf<String, String>()
        val sizes = HashMap<String, Long>() // [dry]: a hard link that becomes a copy takes the size of its file

        /** Makes [dir] and checks that it stays inside [root]: an absolute symlink in the archive must not lead out. */
        fun ensureDir(dir: File) {
            if (dir.path in safe) return
            // Check the deepest existing ancestor before mkdirs: a symlink in the archive must not make us create folders outside.
            var anc: File = dir
            while (!anc.exists()) anc = anc.parentFile ?: break
            val ac = anc.canonicalPath
            if (ac != rootPath && !ac.startsWith("$rootPath/")) throw java.io.IOException("The archive leaves its folder: ${dir.path}")
            dir.mkdirs()
            // A read-only folder of an existing system (Go modules, for example): the files in it must be replaced.
            if (!dir.canWrite()) Os.chmod(dir.path, (Os.stat(dir.path).st_mode and 511) or 448)
            val c = dir.canonicalPath
            if (c != rootPath && !c.startsWith("$rootPath/")) throw java.io.IOException("The archive leaves its folder: ${dir.path}")
            safe += dir.path
        }

        while (true) {
            if (!readBlock(input, header)) {
                if (dry != null) throw EOFException("The archive has no end mark")
                break
            }
            if (header.all { it == 0.toByte() }) break
            onEntry()
            var name = str(header, 0, 100)
            val prefix = str(header, 345, 155)
            if (prefix.isNotEmpty() && str(header, 257, 5) == "ustar") name = "$prefix/$name"
            val type = header[156].toInt().toChar()
            var size = number(header, 124, 12)
            var link = str(header, 157, 100)
            val mode = number(header, 100, 8).toInt()
            val uid = number(header, 108, 8).toInt()
            val gid = number(header, 116, 8).toInt()

            when (type) {
                'x' -> { pax = parsePax(readBytes(input, size)); skipFully(input, buf, pad(size)); continue }
                'L' -> { longName = String(readBytes(input, size), Charsets.UTF_8).trimEnd('\u0000'); skipFully(input, buf, pad(size)); continue }
                'K' -> { longLink = String(readBytes(input, size), Charsets.UTF_8).trimEnd('\u0000'); skipFully(input, buf, pad(size)); continue }
                'g' -> { skipFully(input, buf, size + pad(size)); continue }
            }
            pax["path"]?.let { name = it }
            longName?.let { name = it }
            pax["linkpath"]?.let { link = it }
            longLink?.let { link = it }
            pax["size"]?.toLongOrNull()?.let { size = it }
            val mtime = pax["mtime"]?.toDoubleOrNull()?.toLong() ?: number(header, 136, 12)
            pax = emptyMap(); longName = null; longLink = null

            val rel = name.removePrefix("./").trimStart('/').trimEnd('/')
            val data = if (type == '0' || type == '\u0000' || type == '7') size else 0L
            val leave = rel.isEmpty() || rel.split('/').any { it == ".." } || skip.any { rel == it || rel.startsWith("$it/") }
            if (leave) { skipFully(input, buf, data + pad(data)); continue }

            val f = File(root, rel)
            if (dry != null) {
                val own = if (type == '1' && system(f) == null) sizes[link.removePrefix("./").trimStart('/')] ?: 0L else data
                if (own >= 4096) sizes[rel] = own
                dry(f, own, type == '5'); skipFully(input, buf, data + pad(data)); continue
            }
            if (fixModes) {
                skipFully(input, buf, data + pad(data))
                try {
                    val st = Os.lstat(f.path)
                    val t = st.st_mode and 0xF000
                    if (t == 0x4000 && type == '5') { if (owners) Owners.set(f, uid, gid) }
                    else if (t == 0x8000 && data == size && st.st_mode and 511 == 384) {
                        // A file of a newer tarball (other size or time) gets the mode of its path too: the path keeps its kind.
                        val same = st.st_size == size && st.st_mtime == mtime
                        if ((mode and 511) or 384 != 384) { Os.chmod(f.path, (mode and 511) or 384); onFixed(true); if (!same) onFixed(false) }
                        if (owners) Owners.set(f, uid, gid)
                    }
                } catch (_: Exception) { }
                continue
            }
            try { when (type) {
                '5' -> { ensureDir(f); Os.chmod(f.path, (mode and 511) or 448); if (owners) Owners.set(f, uid, gid) }
                '2' -> { ensureDir(f.parentFile!!); f.delete(); Os.symlink(linkTarget(link), f.path); safe.clear() } // a link in the place of a checked folder can lead out
                '1' -> {
                    ensureDir(f.parentFile!!)
                    val linkRel = link.removePrefix("./").trimStart('/')
                    val src = File(root, linkRel)
                    if (linkRel.split('/').none { it == ".." } && src.isFile) {
                        // The source can sit behind a symlink of the archive that leads out of the root.
                        if (!src.canonicalPath.startsWith("$rootPath/")) throw java.io.IOException("The archive links outside its folder: $rel")
                        ensureDir(src.parentFile!!)
                        val sys = system(f)
                        // A source that is a symbolic link of its own (no hard link) has no inode to share: a copy.
                        if (File(f.parentFile!!.canonicalFile, f.name) == File(src.parentFile!!.canonicalFile, src.name)) { } // one name by two ways (bin is a link to usr/bin)
                        else if (sys != null && system(src) == sys && (HardLinks.isLink(src) || !Files.isSymbolicLink(src.toPath()))) { f.delete(); HardLinks.link(sys, src, f) }
                        else { f.delete(); src.copyTo(f); Files.setPosixFilePermissions(f.toPath(), Files.getPosixFilePermissions(src.toPath())); f.setLastModified(src.lastModified()) }
                    } else if (lenient) failed += "$rel: its file $linkRel is missing"
                }
                '0', '\u0000', '7' -> {
                    val stream = try { ensureDir(f.parentFile!!); f.delete(); FileOutputStream(f) } catch (e: Exception) {
                        if (!lenient) throw e
                        failed += "$rel: ${e.message}"; skipFully(input, buf, size + pad(size)); continue
                    }
                    stream.use { out ->
                        var left = size
                        while (left > 0) {
                            val r = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                            if (r < 0) throw EOFException("The archive ends inside $rel")
                            out.write(buf, 0, r)
                            left -= r
                        }
                    }
                    skipFully(input, buf, pad(size))
                    // A new file is 0600: the mode of the archive, plus u+rw so that the app can change and delete it.
                    if ((mode and 511) or 384 != 384) Os.chmod(f.path, (mode and 511) or 384)
                    if (owners) Owners.set(f, uid, gid)
                    // SQLite would replay the journal of the old database into the new one. A journal of this archive stays.
                    if (JOURNALS.any { f.name.endsWith(it) }) journals += f.path
                    for (j in JOURNALS) File(f.path + j).let { if (it.path !in journals && it.exists() && isDatabase(f)) it.delete() }
                    // The time of the file: a cache that compares it (the plugin cache of VLC) stays valid after a restore.
                    if (mtime > 0) f.setLastModified(mtime * 1000)
                }
                else -> skipFully(input, buf, data + pad(data))
            } } catch (e: Exception) {
                // A failure inside the data of a file (a full disk) puts the stream out of step: that one always stops.
                if (!lenient || e is EOFException || data > 0) throw e
                failed += "$rel: ${e.message}"
            }
        }
        return failed
    }

    private fun pad(size: Long) = (512 - size % 512) % 512

    private fun readBlock(input: InputStream, b: ByteArray): Boolean {
        var n = 0
        while (n < b.size) {
            val r = input.read(b, n, b.size - n)
            if (r < 0) { if (n == 0) return false; throw EOFException("The archive ends inside a header") }
            n += r
        }
        return true
    }

    private fun readBytes(input: InputStream, size: Long): ByteArray {
        // A name or a pax record is short: a size beyond 1 MB is a damaged archive, not a reason to run out of memory.
        if (size < 0 || size > (1 shl 20)) throw java.io.IOException("The archive has a damaged header")
        val b = ByteArray(size.toInt())
        var n = 0
        while (n < b.size) {
            val r = input.read(b, n, b.size - n)
            if (r < 0) throw EOFException("The archive ends inside a header")
            n += r
        }
        return b
    }

    private fun skipFully(input: InputStream, buf: ByteArray, count: Long) {
        var left = count
        while (left > 0) {
            val r = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (r < 0) throw EOFException("The archive ends inside an entry")
            left -= r
        }
    }

    private fun str(b: ByteArray, off: Int, len: Int): String {
        var end = off
        while (end < off + len && b[end] != 0.toByte()) end++
        return String(b, off, end - off, Charsets.UTF_8)
    }

    /** Octal text, or base 256 when the top bit of the first byte is set (GNU, for sizes of 8 GB and more). */
    private fun number(b: ByteArray, off: Int, len: Int): Long {
        if (b[off].toInt() and 0x80 != 0) {
            var v = (b[off].toInt() and 0x7f).toLong()
            for (k in 1 until len) v = (v shl 8) or (b[off + k].toLong() and 0xff)
            return v
        }
        return str(b, off, len).trim().toLongOrNull(8) ?: 0L
    }

    /** Pax records: "<length> <key>=<value>\n", where length counts the whole record. */
    private fun parsePax(b: ByteArray): Map<String, String> {
        val out = HashMap<String, String>()
        var p = 0
        while (p < b.size) {
            var sp = p
            while (sp < b.size && b[sp] != ' '.code.toByte()) sp++
            val len = String(b, p, sp - p, Charsets.UTF_8).toIntOrNull() ?: break
            if (len <= sp - p + 1 || p + len > b.size) break
            val rec = String(b, sp + 1, p + len - sp - 2, Charsets.UTF_8)
            val eq = rec.indexOf('=')
            if (eq > 0) out[rec.substring(0, eq)] = rec.substring(eq + 1)
            p += len
        }
        return out
    }
}
