package com.spizganed.mtty
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.userland.TarExtract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** The backup over 4 GB. It takes about a minute, so only a release runs it (scripts/check.sh), or MTTY_BIG=1 with --tests '*BigArchive*'. */
class BigArchiveTest {
    private val pass = "correct horse 7".toCharArray()

    /** 4.1 GB of zeros in both layers, with no file and little memory. The sizes need zip64 and more than 32 bits. */
    @Test fun moreThan4GbGoesThroughBothLayers() {
        org.junit.Assume.assumeTrue(System.getProperty("mtty.big") == "1")
        val size = (4L shl 30) + (100 shl 20)
        class Zeros(var left: Long) : InputStream() {
            override fun read() = if (left-- > 0) 0 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int { if (left <= 0) return -1; val n = minOf(len.toLong(), left).toInt(); b.fill(0, off, off + n); left -= n; return n }
        }
        val pipeIn = java.io.PipedInputStream(1 shl 20)
        val pipeOut = java.io.PipedOutputStream(pipeIn)
        var tail = ByteArray(0)
        val writer = Thread {
            val spy = object : OutputStream() {
                override fun write(b: Int) = pipeOut.write(b)
                override fun write(b: ByteArray, off: Int, len: Int) { pipeOut.write(b, off, len); tail = b.copyOfRange(off, off + len) }
                override fun close() = pipeOut.close()
            }
            AesZipOutput(spy, pass, "x").use { zip -> TarWriter(zip).run { assertTrue(file("big", Stat(0x8000 or 420, size, 1), Zeros(size))); finish() } }
        }.apply { start() }
        val zip = AesZipInput(pipeIn, pass)
        var seen = 0L
        TarExtract.extract(zip, File("/b"), emptyList(), dry = { _, n, _ -> seen = n })
        val rest = ByteArray(1 shl 16); while (zip.read(rest) >= 0) { }
        writer.join()
        assertTrue(zip.proven)
        assertEquals(size, seen)
        // The zip64 end record says where the directory starts: behind 4 GB.
        val end = java.nio.ByteBuffer.wrap(tail).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertTrue(end.getLong(tail.size - 22 - 20 - 8) > size)
    }
}
