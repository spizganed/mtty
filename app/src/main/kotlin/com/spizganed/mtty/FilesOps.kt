package com.spizganed.mtty

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.zip.GZIPInputStream

/**
 * File operations of the Files screen, on the folders of the Linux system as the app sees them (files/<distro>/).
 * The Files screen lists with mttyd; these functions change files on disk, and the screen lists again after.
 */
object FilesOps {
    /** The file in the app's storage for the path [path] of the Linux system. */
    fun host(root: File, path: String): File {
        // A link in the Linux system with an absolute target (/data/x) must stay inside the root: resolve each folder link here.
        // The last name stays as it is, so a delete removes the link and not its target.
        val done = ArrayList<String>()
        val todo = ArrayDeque(path.split('/').filter { it.isNotEmpty() && it != "." })
        var links = 0
        try {
            while (todo.isNotEmpty()) {
                val name = todo.removeFirst()
                if (name == "..") { if (done.isNotEmpty()) done.removeAt(done.size - 1); continue }
                if (todo.isNotEmpty()) {
                    val p = File(root, (done + name).joinToString("/")).toPath()
                    if (Files.isSymbolicLink(p)) {
                        if (++links > 40) break
                        val target = Files.readSymbolicLink(p).toString()
                        if (target.startsWith("/")) done.clear()
                        todo.addAll(0, target.split('/').filter { it.isNotEmpty() && it != "." })
                        continue
                    }
                }
                done += name
            }
        } catch (_: IOException) { }
        return File(root, (done + todo).joinToString("/"))
    }

    fun displayName(context: Context, uri: Uri): String =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }?.replace('/', '_') ?: "file"

    fun isTar(name: String) = name.endsWith(".tar") || name.endsWith(".tar.gz") || name.endsWith(".tgz")

    fun copyIn(context: Context, uri: Uri, dest: File) {
        (context.contentResolver.openInputStream(uri) ?: throw IOException("Android did not open the file.")).use { input -> dest.outputStream().use { input.copyTo(it, 1 shl 16) } }
    }

    /** Unpacks a tar or tar.gz from [uri] into [dir]. Files with the same name are replaced. */
    fun unpack(context: Context, uri: Uri, name: String, dir: File) {
        val tar = ProcessBuilder("/system/bin/tar", "-x", "-o", "-C", dir.path).redirectErrorStream(true).start()
        val drain = Thread { tar.inputStream.readBytes() }.also { it.start() }
        try {
            (context.contentResolver.openInputStream(uri) ?: throw IOException("Android did not open the file.")).use { raw ->
                val input: InputStream = if (name.endsWith(".tar")) raw else GZIPInputStream(raw, 1 shl 16)
                tar.outputStream.use { input.copyTo(it, 1 shl 16) }
            }
        } catch (e: IOException) {
            tar.destroy()
            throw e
        } finally {
            drain.join()
        }
        if (tar.waitFor() != 0) throw IOException("tar stopped with code ${tar.exitValue()}")
    }

    /** A file as it is; a folder as a tar. */
    fun export(src: File, out: OutputStream) {
        if (!src.isDirectory) { src.inputStream().use { it.copyTo(out, 1 shl 16) }; return }
        val tar = ProcessBuilder("/system/bin/tar", "-c", "-C", src.path, ".").redirectError(File("/dev/null")).start()
        tar.inputStream.use { it.copyTo(out, 1 shl 16) }
        if (tar.waitFor() != 0) throw IOException("tar stopped with code ${tar.exitValue()}")
    }

    /** Deletes a file or a folder. A link is deleted, never followed. */
    fun delete(f: File) {
        val p = f.toPath()
        if (Files.isSymbolicLink(p) || !Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) { Files.delete(p); return }
        Files.walkFileTree(p, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                dir.toFile().setWritable(true) // the distro unpack leaves some folders read-only
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult { Files.delete(file); return FileVisitResult.CONTINUE }
            override fun postVisitDirectory(dir: Path, e: IOException?): FileVisitResult { Files.delete(dir); return FileVisitResult.CONTINUE }
        })
    }
}
