package com.spizganed.mtty
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.userland.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.GZIPOutputStream

/** Export to the encrypted format and back over a changed tree, and the cases that must not write. */
class BackupRoundTripTest {
    @get:Rule val tmp = TemporaryFolder()

    private val pass = "correct horse".toCharArray()

    private fun tarGz(files: Map<String, ByteArray>): ByteArray {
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
            gz.write(ByteArray(1024))
        }
        return out.toByteArray()
    }

    private fun encrypted(plain: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        Backup.Encrypt(out, pass).use { it.write(plain) }
        return out.toByteArray()
    }

    private val files = mapOf("a.txt" to "old".toByteArray(), "dir/b.bin" to ByteArray(3_000_000) { (it * 31 % 251).toByte() })

    @Test fun roundTripOverAChangedTree() {
        val file = encrypted(tarGz(files))
        val root = tmp.newFolder()
        File(root, "a.txt").writeText("changed")
        File(root, "new.txt").writeText("stays")
        val (tar, full) = Backup.unpacked(file.inputStream(), pass)
        TarExtract.extract(tar, root, emptyList(), lenient = true)
        assertTrue(full)
        assertEquals("old", File(root, "a.txt").readText())
        assertEquals("stays", File(root, "new.txt").readText())
        assertTrue(files.getValue("dir/b.bin").contentEquals(File(root, "dir/b.bin").readBytes()))
    }

    @Test fun wrongPassphraseAndCutFileFailTheCheck() {
        val file = encrypted(tarGz(files))
        val root = tmp.newFolder()
        assertThrows(IOException::class.java) { Backup.unpacked(file.inputStream(), "wrong horse!".toCharArray()) }
        assertThrows(IOException::class.java) { TarExtract.check(Backup.unpacked(file.copyOf(file.size - 20).inputStream(), pass).first, root) }
        assertTrue(root.list()!!.isEmpty())
    }

    @Test fun onlyASmallBackupPassesItsCheck() {
        val home = tmp.newFolder()
        fun check(files: Map<String, ByteArray>) = SmallBackup.check(java.util.zip.GZIPInputStream(tarGz(files).inputStream()), home)
        check(mapOf(".cache/mtty-small/RESTORE.txt" to "note".toByteArray()))
        assertThrows(IOException::class.java) { check(files) }
    }

    @Test fun pruneKeepsTheNewestAndForeignFiles() {
        val names = (1..9).map { "mtty-small-2026-12-0$it" + "T03-00.tar.gz" } + "mtty-2026-01-01T00-00.mttybak"
        assertEquals(names.take(2).reversed(), SmallBackup.old(names.shuffled()))
    }
}
