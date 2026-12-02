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

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class RootfsPathTest {
    private lateinit var base: File
    private lateinit var root: File
    private lateinit var outside: File

    @Before fun tree() {
        base = Files.createTempDirectory("rootfs").toFile()
        root = File(base, "ubuntu").apply { mkdirs() }
        outside = File(base, "outside").apply { mkdirs() }
        File(root, "usr/lib").mkdirs()
        File(root, "root").mkdirs()
        File(root, "root/a.txt").writeText("a")
        link("lib", "usr/lib")                      // relative link
        link("abs", "/usr/lib")                     // absolute link: means <root>/usr/lib
        link("root/up", "../usr")                   // ".." in a target
        link("root/top", "../../../../../..")       // ".." above the root stops at the root
        link("out", outside.path)                   // absolute target of the phone: means <root>/<phone path>
        link("loop1", "/loop2")
        link("loop2", "/loop1")
        link("dangling", "/nothing")
    }

    private fun link(name: String, target: String) = Files.createSymbolicLink(File(root, name).toPath(), java.nio.file.Paths.get(target))

    @Test fun plainPath() {
        assertEquals(File(root, "root/a.txt"), resolveInRoot(root, "/root/a.txt"))
        assertEquals(root, resolveInRoot(root, "/"))
        assertEquals(File(root, "root/a.txt"), resolveInRoot(root, "//root/./a.txt/"))
    }

    @Test fun dotDotInTheIdIsRefused() {
        assertNull(resolveInRoot(root, "/root/../../outside"))
        assertNull(resolveInRoot(root, "/.."))
    }

    @Test fun relativeLink() {
        assertEquals(File(root, "usr/lib"), resolveInRoot(root, "/lib"))
        assertEquals(File(root, "usr"), resolveInRoot(root, "/root/up"))
    }

    @Test fun absoluteLinkStartsAtTheRootfs() {
        assertEquals(File(root, "usr/lib"), resolveInRoot(root, "/abs"))
        assertEquals(File(root, "usr/lib"), resolveInRoot(root, "/abs/"))
        // The link to the phone path stays inside: <root>/<base>/outside/...
        val r = resolveInRoot(root, "/out/x")!!
        assertEquals(File(root, outside.path.trimStart('/') + "/x"), r)
    }

    @Test fun dotDotInALinkTargetStopsAtTheRoot() {
        assertEquals(root, resolveInRoot(root, "/root/top"))
        assertEquals(File(root, "usr"), resolveInRoot(root, "/root/top/usr"))
    }

    @Test fun linkLoopIsRefused() {
        assertNull(resolveInRoot(root, "/loop1"))
        assertNull(resolveInRoot(root, "/loop1/x"))
    }

    @Test fun lastLinkCanStayALink() {
        assertEquals(File(root, "lib"), resolveInRoot(root, "/lib", followLast = false))
        assertEquals(File(root, "usr/lib/x"), resolveInRoot(root, "/lib/x", followLast = false))
        assertEquals(File(root, "dangling"), resolveInRoot(root, "/dangling", followLast = false))
    }

    @Test fun danglingLinkResolvesInsideTheRoot() {
        assertEquals(File(root, "nothing"), resolveInRoot(root, "/dangling"))
    }
}
