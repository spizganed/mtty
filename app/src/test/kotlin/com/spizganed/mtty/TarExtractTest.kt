package com.spizganed.mtty
import com.spizganed.mtty.userland.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

class TarExtractTest {
    @get:Rule val tmp = TemporaryFolder()

    /** One ustar entry: a 512-byte header, then the data padded to 512. The extractor does not check the header sum. */
    private fun entry(out: ByteArrayOutputStream, name: String, type: Char, data: ByteArray = ByteArray(0), link: String = "") {
        val h = ByteArray(512)
        fun put(off: Int, text: String) = text.toByteArray().copyInto(h, off)
        put(0, name)
        put(100, "0000644")
        put(124, "%011o".format(data.size))
        h[156] = type.code.toByte()
        put(157, link)
        out.write(h)
        out.write(data)
        out.write(ByteArray(((512 - data.size % 512) % 512)))
    }

    private fun tar(build: (ByteArrayOutputStream) -> Unit): ByteArrayInputStream {
        val out = ByteArrayOutputStream()
        build(out)
        out.write(ByteArray(1024))
        return ByteArrayInputStream(out.toByteArray())
    }

    /** A root folder, and an outside folder that holds a file "secret". The link root/a points to outside (made with Files: Os is a stub in unit tests). */
    private fun setup(): Pair<File, File> {
        val root = tmp.newFolder("root")
        val outside = tmp.newFolder("outside")
        File(outside, "secret").writeText("secret")
        Files.createSymbolicLink(File(root, "a").toPath(), outside.toPath())
        return root to outside
    }

    @Test fun fileBehindSymlinkDoesNotEscape() {
        val (root, outside) = setup()
        val input = tar { entry(it, "a/escape/file", '0', "abc".toByteArray()) }
        try { TarExtract.extract(input, root, emptyList()); fail("expected an exception") } catch (_: IOException) { } catch (_: SecurityException) { }
        assertFalse(File(outside, "escape").exists())
    }

    @Test fun folderBehindSymlinkDoesNotEscape() {
        val (root, outside) = setup()
        val input = tar { entry(it, "a/made/", '5') }
        try { TarExtract.extract(input, root, emptyList()); fail("expected an exception") } catch (_: IOException) { } catch (_: SecurityException) { }
        assertFalse(File(outside, "made").exists())
    }

    @Test fun hardLinkThroughSymlinkDoesNotCopyOutsideFile() {
        val (root, _) = setup()
        val input = tar { entry(it, "stolen", '1', link = "a/secret") }
        try { TarExtract.extract(input, root, emptyList()); fail("expected an exception") } catch (_: IOException) { } catch (_: SecurityException) { }
        assertFalse(File(root, "stolen").exists())
    }

    @Test fun plainFilesStillExtract() {
        val root = tmp.newFolder("plain")
        val input = tar {
            entry(it, "d/", '5')
            entry(it, "d/f", '0', "hello".toByteArray())
        }
        TarExtract.extract(input, root, emptyList())
        assertEquals("hello", File(root, "d/f").readText())
    }
}
