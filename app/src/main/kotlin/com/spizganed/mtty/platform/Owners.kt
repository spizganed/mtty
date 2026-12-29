package com.spizganed.mtty.platform
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*

import android.system.Os
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * The stored owners of sidepod and the mark of a system that keeps the modes of its files (packages/sidepod/docs/GAPS.md).
 * sidepod keeps the owner that chown sets in the xattr user.fr.owner. A file with one has the shared group of the app
 * (all_aNNN) as its group. toybox tar keeps no xattrs, and TarExtract leaves owners out: a backup writes the stored owners
 * to a list in the system, and a restore puts them back.
 */
object Owners {
    // The names on disk are those of fastroot, as the engine had until 0.2: files of old systems and backups have them. Never rename them.
    private const val XATTR = "user.fr.owner"
    private val markGid get() = 50000 + android.os.Process.myUid() % 100000 - 10000

    /** This file exists when the unpack kept the modes. sidepod then checks the rights of fake users (POD_DAC=1). */
    fun modesFile(root: File) = File(root, "var/lib/fastroot/modes-kept")
    private fun listFile(root: File) = File(root, "var/lib/fastroot/owners")

    fun markModesKept(root: File) = modesFile(root).run { parentFile?.mkdirs(); writeText("") }

    /** Writes the list of [root]: one line "path<TAB>uid:gid" for each file with the mark group. Symbolic links are not followed. */
    fun save(root: File) {
        if (!modesFile(root).exists()) return
        val mark = markGid
        val base = root.path.length
        val out = StringBuilder()
        Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult { visit(dir); return FileVisitResult.CONTINUE }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult { if (!attrs.isSymbolicLink) visit(file); return FileVisitResult.CONTINUE }
            override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE
            fun visit(p: Path) {
                val s = p.toString()
                if ('\n' in s || '\t' in s) return
                try {
                    if (Os.lstat(s).st_gid != mark) return
                    out.append(s.substring(base)).append('\t').append(String(Os.getxattr(s, XATTR))).append('\n')
                } catch (_: Exception) { }
            }
        })
        listFile(root).run { parentFile?.mkdirs(); writeText(out.toString()) }
    }

    /** The stored owner of [f], a file or folder, when it is not root. */
    fun set(f: File, uid: Int, gid: Int) {
        if (uid == 0 && gid == 0) return
        try { Os.setxattr(f.path, XATTR, "$uid:$gid".toByteArray(), 0); Os.chown(f.path, -1, markGid) } catch (_: Exception) { }
    }

    /** Puts the stored owners of the list of [root] back, then deletes the list. */
    fun restore(root: File) {
        val list = listFile(root)
        if (!list.exists()) return
        val mark = markGid
        for (line in list.readLines()) {
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val path = root.path + line.substring(0, tab)
            try { Os.setxattr(path, XATTR, line.substring(tab + 1).toByteArray(), 0); Os.chown(path, -1, mark) } catch (_: Exception) { }
        }
        list.delete()
    }
}
