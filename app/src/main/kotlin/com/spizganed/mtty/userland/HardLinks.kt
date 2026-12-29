package com.spizganed.mtty.userland

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * Hard links as sidepod keeps them (packages/sidepod/docs/ARCHITECTURE.md, "Hard links"): Android forbids link() to an app, so the file is in
 * the store of its Linux system and each name is a symbolic link to it. For the app side, while no program of that system runs.
 */
object HardLinks {
    /** A test gives it another name: a test run in the Linux system of mtty must not make links into the real store. */
    internal var store = ".l2s"
    private const val COUNT = "user.fr.nlink" // the old name of the engine: it stays (Owners)

    /** Makes [to], which does not exist, a second name of the file [src]. Both are in the Linux system [root]. */
    fun link(root: File, src: File, to: File) {
        val dir = File(root, store)
        val hidden = if (isLink(src)) File(dir, target(src)) else {
            if (!dir.isDirectory) { dir.mkdirs(); Os.chmod(dir.path, 448) }
            val inode = "$store.i" + java.lang.Long.toHexString(Files.getAttribute(src.toPath(), "unix:ino") as Long)
            // A restore brings names of other inodes: the first free one, as sidepod does.
            val free = generateSequence(0) { it + 1 }.map { File(dir, if (it == 0) inode else inode + "_%02d".format(it)) }.first { !Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
            setCount(src, 1)
            Files.move(src.toPath(), free.toPath())
            try { name(src, free) } catch (e: Exception) { Files.move(free.toPath(), src.toPath()); throw e }
            free
        }
        // The count first: one that is too high only leaves a file in the store, one that is too low loses data. None: the sweep sets it.
        // A symbolic link takes no xattr: its count is on the file "<hidden>.n" beside it.
        val counter = if (Files.isSymbolicLink(hidden.toPath())) File(dir, hidden.name + ".n") else hidden
        runCatching { String(Os.getxattr(counter.path, COUNT)).toInt() }.getOrNull()?.let { setCount(counter, it + 1) }
        name(to, hidden)
    }

    /** An xattr needs w on the file: a file of mode 0444 (git objects) gets it for the moment. */
    private fun setCount(f: File, count: Int) {
        val v = "$count".toByteArray()
        try { Os.setxattr(f.path, COUNT, v, 0) } catch (e: ErrnoException) {
            if (e.errno != OsConstants.EACCES) throw e
            val mode = Os.stat(f.path).st_mode and 4095
            Os.chmod(f.path, mode or 128)
            try { Os.setxattr(f.path, COUNT, v, 0) } finally { Os.chmod(f.path, mode) }
        }
    }

    /** True when [f] is a name of a file in the store. */
    fun isLink(f: File) = Files.isSymbolicLink(f.toPath()) && "/$store/$store.i" in "/" + Files.readSymbolicLink(f.toPath())

    private fun target(f: File) = Files.readSymbolicLink(f.toPath()).toString().substringAfterLast('/')
    private fun name(f: File, hidden: File) = Files.createSymbolicLink(f.toPath(), f.parentFile!!.canonicalFile.toPath().relativize(hidden.parentFile!!.canonicalFile.toPath()).resolve(hidden.name))
}
