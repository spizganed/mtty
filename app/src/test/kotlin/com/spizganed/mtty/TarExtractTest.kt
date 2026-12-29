package com.spizganed.mtty
import com.spizganed.mtty.userland.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    private val big = ByteArray(300_000) { 7 }
    private fun linked() = tar { o -> entry(o, "sys/a", '0', big); for (i in 1..5) entry(o, "sys/d/l$i", '1', link = "sys/a") }

    /** A copy of a hard link takes its full size: the check counts it, so a restore that does not fit stops before it writes. */
    @Test fun checkCountsWhatTheUnpackWrites() {
        val root = tmp.newFolder("check")
        assertTrue(TarExtract.check(linked(), root) >= 6L * big.size)
        assertTrue(TarExtract.check(linked(), root, { File(root, "sys") }) in big.size.toLong()..big.size + 50_000L)
    }

    @Test fun hardLinksBecomeLinks() {
        val root = tmp.newFolder("links")
        HardLinks.store = ".test-store"
        try { TarExtract.extract(linked(), root, emptyList(), lenient = true, system = { File(root, "sys") }).let { assertEquals(emptyList<String>(), it) } } finally { HardLinks.store = ".l2s" }
        for (n in listOf("a", "d/l1", "d/l5")) assertTrue(n, File(root, "sys/$n").readBytes().contentEquals(big))
        assertEquals(1, File(root, "sys/.test-store").list()!!.size)
        File(root, "sys/d/l1").appendText("x")
        assertEquals(big.size + 1L, File(root, "sys/a").length()) // one file
    }

    @Test fun copiedHardLinkKeepsItsTime() {
        val root = tmp.newFolder("copies")
        File(root, "a").apply { writeText("x"); setLastModified(1_577_836_800_000) }
        TarExtract.extract(tar { entry(it, "b", '1', link = "a") }, root, emptyList())
        assertEquals(1_577_836_800_000, File(root, "b").lastModified())
        assertEquals(listOf("c: its file gone is missing"), TarExtract.extract(tar { entry(it, "c", '1', link = "gone") }, root, emptyList(), lenient = true))
    }

    @Test fun logTailReadsOnlyTheEnd() {
        val f = File(tmp.root, "log").apply { writeText((1..200_000).joinToString("\n") { "line $it" } + "\n") }
        assertEquals("line 199999\nline 200000", DesktopHost.lastLines(f, 2))
        f.writeText("one\ntwo")
        assertEquals("one\ntwo", DesktopHost.lastLines(f, 60))
    }

    /** "bin" is a link to "usr/bin": both names are one file, which must not go. */
    @Test fun aHardLinkToItselfKeepsTheFile() {
        val root = tmp.newFolder("self")
        val t = tar { entry(it, "usr/bin/x", '0', "hello".toByteArray()); entry(it, "bin", '2', link = "usr/bin"); entry(it, "bin/x", '1', link = "usr/bin/x") }
        assertEquals(emptyList<String>(), TarExtract.extract(t, root, emptyList(), lenient = true))
        assertEquals("hello", File(root, "usr/bin/x").readText())
    }
}
