package com.spizganed.mtty
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.userland.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class BackupRestoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val sqlite = "SQLite format 3\u0000".toByteArray() + ByteArray(100)

    /** A tar.gz of [files]. [end] false leaves out the end mark of the tar, as a tar that Android killed between two files. */
    private fun archive(vararg files: Pair<String, ByteArray>, end: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gz ->
            for ((name, data) in files) {
                val h = ByteArray(512)
                name.toByteArray().copyInto(h)
                "0000644".toByteArray().copyInto(h, 100)
                "%011o".format(data.size).toByteArray().copyInto(h, 124)
                h[156] = '0'.code.toByte()
                gz.write(h); gz.write(data); gz.write(ByteArray((512 - data.size % 512) % 512))
            }
            if (end) gz.write(ByteArray(1024))
        }
        return out.toByteArray()
    }

    private fun check(b: ByteArray, root: File) = GZIPInputStream(b.inputStream()).let { TarExtract.check(it, root) }

    @Test fun checkWritesNothingAndCountsTheGrowth() {
        val root = tmp.newFolder()
        val b = archive("./a" to ByteArray(5000), "./b" to ByteArray(10))
        assertEquals((8192 + 4096 + 4096 + 4096).toLong(), check(b, root))
        assertTrue(root.list()!!.isEmpty())
        // The same files are there already: the restore needs no more space.
        File(root, "a").writeBytes(ByteArray(5000)); File(root, "b").writeBytes(ByteArray(10))
        assertEquals(0L, check(b, root))
    }

    @Test fun checkFindsACutOrDamagedFile() {
        val root = tmp.newFolder()
        val good = archive("a" to ByteArray(5000) { (it * 31 % 251).toByte() })
        assertThrows(IOException::class.java) { check(good.copyOf(good.size / 2), root) }
        // The checksum at the end of the gzip file.
        val sum = good.copyOf().also { it[it.size - 6] = (it[it.size - 6] + 1).toByte() }
        assertThrows(IOException::class.java) { check(sum, root) }
        assertThrows(IOException::class.java) { check(archive("a" to ByteArray(10), end = false), root) }
    }

    @Test fun restoredDatabaseLosesTheOldJournals() {
        val root = tmp.newFolder()
        for (n in listOf("x.db-wal", "x.db-shm", "x.db-journal", "notes-journal")) File(root, n).writeText("old")
        TarExtract.extract(GZIPInputStream(archive("x.db" to sqlite, "notes" to "text".toByteArray()).inputStream()), root, emptyList(), lenient = true)
        assertEquals(setOf("x.db", "notes", "notes-journal"), root.list()!!.toSet())
    }

    @Test fun journalOfTheArchiveStays() {
        for (order in listOf(listOf("s.sqlite", "s.sqlite-wal"), listOf("s.sqlite-wal", "s.sqlite"))) {
            val root = tmp.newFolder()
            File(root, "s.sqlite-wal").writeText("old")
            val files = order.map { it to if (it == "s.sqlite") sqlite else "new".toByteArray() }.toTypedArray()
            TarExtract.extract(GZIPInputStream(archive(*files).inputStream()), root, emptyList(), lenient = true)
            assertEquals("new", File(root, "s.sqlite-wal").readText())
        }
    }

    @Test fun onlyTarCodes0And1AreABackup() {
        assertNull(Backup.tarResult(0) { "" })
        assertTrue(Backup.tarResult(1) { "x: Permission denied" }!!.contains("Permission denied"))
        for (code in listOf(2, 137, 143)) assertThrows(IOException::class.java) { Backup.tarResult(code) { "" } }
    }

    @Test fun downloadsAreExactNames() {
        val names = Backup.downloads()
        assertTrue(names.containsAll(listOf("./ubuntu.tar.gz", "./ubuntu.tar.gz.part", "./ubuntu.sums", "./archlinux.sums")))
        assertFalse(names.any { '*' in it })
    }

    /** Runs the prune line in bash with a fake rclone. Returns the names it deletes. */
    private fun pruned(kind: String, name: String, there: List<String>): List<String> {
        val fake = "rclone() { case \$1 in lsf) for f in ${there.joinToString(" ")}; do [[ \$f == \$5 ]] && echo \$f; done;; deletefile) echo \"\${2#r:d/}\";; esac; }"
        val p = ProcessBuilder("bash", "-c", "$fake\n${CloudBackup.prune("'r:d'", "'$kind'", "'$name'")}").start()
        return p.inputStream.bufferedReader().readLines().also { p.waitFor() }
    }

    @Test fun pruneKeepsFullAndSmallApart() {
        val small = (1..7).map { "mtty-small-2026-12-0${it}T03-00.tar.gz" }
        val full = (1..2).map { "mtty-2026-12-0${it}T12-00.mttybak" }
        assertEquals(emptyList<String>(), pruned(CloudBackup.FULL, full.last(), small + full))
        val nine = (1..9).map { "mtty-2026-12-0${it}T12-00.mttybak" }
        assertEquals(nine.take(2).reversed(), pruned(CloudBackup.FULL, nine.last(), small + nine))
        // A wrong clock: the file just uploaded has the oldest name and still stays.
        assertEquals(listOf(nine[2], nine[1]), pruned(CloudBackup.FULL, nine.first(), nine))
    }
}
