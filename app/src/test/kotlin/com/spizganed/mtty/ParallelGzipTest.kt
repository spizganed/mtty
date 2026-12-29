package com.spizganed.mtty

import com.spizganed.mtty.backup.ParallelGzip
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Random
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class ParallelGzipTest {
    /** Half text, half noise. */
    private fun data(n: Int) = ByteArray(n).also { b -> val r = Random(n.toLong()); for (i in b.indices) b[i] = if (i / 100_000 % 2 == 0) ("line ${i / 40}\n").let { it[i % it.length].code.toByte() } else r.nextInt().toByte() }
    private fun pack(d: ByteArray, threads: Int, step: Int) = ByteArrayOutputStream().also { o -> ParallelGzip(o, 3, threads).use { z -> var i = 0; while (i < d.size) { val k = minOf(step, d.size - i); z.write(d, i, k); i += k } } }.toByteArray()

    @Test fun anyReaderReadsIt() {
        val block = 512 * 1024
        for (n in listOf(0, 1, block - 1, block, block + 1, 2 * block, 9 * block + 77)) for (threads in listOf(1, 4)) {
            val d = data(n)
            val z = pack(d, threads, 60_001)
            // A source that never says how much is available, as the zip with a password: it must be one gzip file, not many.
            val shy = object : InputStream() { val s = z.inputStream(); override fun read() = s.read(); override fun read(b: ByteArray, off: Int, len: Int) = s.read(b, off, len); override fun available() = 0 }
            assertArrayEquals("$n bytes, $threads threads", d, GZIPInputStream(shy, 1 shl 16).readBytes())
        }
    }

    @Test fun itIsNotBiggerThanBefore() {
        val d = data(6_000_000)
        val old = ByteArrayOutputStream().also { o -> object : GZIPOutputStream(o) { init { def.setLevel(3) } }.use { it.write(d) } }.size()
        val now = pack(d, 4, 1 shl 16).size
        assertTrue("$old -> $now", now < old * 1.005)
    }

    @Test(timeout = 20_000) fun aFullDiskStopsItAndItsThreadsEnd() {
        val before = Thread.getAllStackTraces().keys.count { it.name == "gzip" }
        var room = 2_000_000
        val full = object : OutputStream() { override fun write(b: Int) = write(ByteArray(1)); override fun write(b: ByteArray, off: Int, len: Int) { room -= len; if (room < 0) throw IOException("full") } }
        assertThrows(IOException::class.java) { ParallelGzip(full, 3, 4).use { it.write(data(20_000_000)) } }
        assertEquals(before, Thread.getAllStackTraces().keys.count { it.name == "gzip" })
    }
}
