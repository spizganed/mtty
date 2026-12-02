package com.spizganed.mtty
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class TarExtractTest {
    /** One ustar entry of a regular file: 512 byte header, the data, padding, two empty end blocks. */
    private fun tar(name: String, text: String, mtime: Long): ByteArray {
        val h = ByteArray(512)
        fun put(off: Int, s: String) = s.toByteArray().copyInto(h, off)
        put(0, name); put(100, "0000644\u0000"); put(108, "0000000\u0000"); put(116, "0000000\u0000")
        put(124, "%011o\u0000".format(text.length)); put(136, "%011o\u0000".format(mtime)); put(148, "        "); h[156] = '0'.code.toByte()
        put(257, "ustar\u0000"); put(263, "00")
        put(148, "%06o\u0000 ".format(h.sumOf { it.toInt() and 255 }))
        val data = text.toByteArray().copyOf((text.length + 511) / 512 * 512)
        return h + data + ByteArray(1024)
    }

    @Test fun fileKeepsItsTime() {
        val dir = kotlin.io.path.createTempDirectory("tar").toFile()
        try {
            val failed = TarExtract.extract(ByteArrayInputStream(tar("a.txt", "hello", 1_700_000_000L)), dir, emptyList())
            assertEquals(emptyList<String>(), failed)
            assertEquals("hello", File(dir, "a.txt").readText())
            assertEquals(1_700_000_000_000L, File(dir, "a.txt").lastModified())
        } finally { dir.deleteRecursively() }
    }
}
