package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Resolves [path] (absolute inside a rootfs, "/" is [root]) to a real file. Symbolic links are followed by hand:
 * an absolute target starts again at [root], never at the phone "/". A ".." in a link target stops at [root], as in a chroot.
 * Returns null for a ".." in [path], a link loop (more than [LINK_LIMIT] links) or a bad name.
 * [followLast] false keeps a link in the last name as the link itself (delete, rename, move).
 */
fun resolveInRoot(root: File, path: String, followLast: Boolean = true): File? {
    val todo = ArrayDeque(path.split('/'))
    if (todo.any { it == ".." || it.contains('\u0000') }) return null
    val stack = ArrayList<String>()
    var links = 0
    while (todo.isNotEmpty()) {
        val name = todo.removeFirst()
        if (name.isEmpty() || name == ".") continue
        if (name == "..") { if (stack.isNotEmpty()) stack.removeAt(stack.size - 1); continue }
        stack.add(name)
        val p = File(root, stack.joinToString("/")).toPath()
        if (!Files.isSymbolicLink(p)) continue
        if (todo.none { it.isNotEmpty() && it != "." } && !followLast) continue
        if (++links > LINK_LIMIT) return null
        stack.removeAt(stack.size - 1)
        val target = Files.readSymbolicLink(p).toString()
        if (target.startsWith("/")) stack.clear()
        target.split('/').asReversed().forEach { todo.addFirst(it) }
    }
    return if (stack.isEmpty()) root else File(root, stack.joinToString("/"))
}

const val LINK_LIMIT = 40

/**
 * The files of the app in the system Files app (docs/ARCHITECTURE.md, "Files in the system Files app").
 * A document id is "area:/path": the area is "linux" (the rootfs) or "logs" (files/logs); the path is inside the area.
 */
class MttyDocumentsProvider : DocumentsProvider() {
    private val authority get() = BuildConfig.APPLICATION_ID + ".documents"
    private val main = Handler(Looper.getMainLooper())

    private class Area(val id: String, val dir: File)

    private fun areas(): List<Area> {
        val ctx = context!!
        val u = (ctx.applicationContext as App).userland
        val d = u.installed.value
        return listOfNotNull(
            d?.let { Area("linux", u.root(it)) },
            Area("logs", File(ctx.filesDir, "logs").apply { mkdirs() }),
        )
    }

    private class Ref(val area: Area, val path: String)

    /** Splits and normalises an id: one "/" before each name, no "." or empty names. Throws for ".." or an unknown area. */
    private fun parse(id: String): Ref {
        val i = id.indexOf(':')
        if (i < 0) throw FileNotFoundException(id)
        val area = areas().firstOrNull { it.id == id.substring(0, i) } ?: throw FileNotFoundException(id)
        val names = id.substring(i + 1).split('/').filter { it.isNotEmpty() && it != "." }
        if (names.any { it == ".." }) throw SecurityException("Bad path $id")
        return Ref(area, "/" + names.joinToString("/"))
    }

    private fun idOf(r: Ref) = r.area.id + ":" + r.path
    private fun childId(r: Ref, name: String) = r.area.id + ":" + (if (r.path == "/") "" else r.path) + "/" + name
    private fun parentOf(r: Ref) = Ref(r.area, r.path.substringBeforeLast('/').ifEmpty { "/" })

    private fun file(id: String, followLast: Boolean = true): File {
        val r = parse(id)
        return resolveInRoot(r.area.dir, r.path, followLast) ?: throw SecurityException("Path leaves the area: $id")
    }

    private fun existing(id: String): File = file(id).also { if (!it.exists()) throw FileNotFoundException(id) }

    private fun title(r: Ref) = if (r.path != "/") r.path.substringAfterLast('/') else if (r.area.id == "linux") "mtty Linux" else "mtty output"

    private fun checkName(n: String): String {
        if (n.isEmpty() || n == "." || n == ".." || n.contains('/') || n.contains('\u0000')) throw IllegalArgumentException("Bad name")
        return n
    }

    private fun mimeOf(f: File): String {
        if (f.isDirectory) return Document.MIME_TYPE_DIR
        val ext = f.name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    /** [known]: the file of [id] when the caller already resolved it (a plain child of a resolved folder), so no path walk repeats. */
    private fun addRow(c: MatrixCursor, id: String, known: File? = null) {
        val r = parse(id)
        val f = known ?: resolveInRoot(r.area.dir, r.path) ?: throw FileNotFoundException(id)
        if (!f.exists()) throw FileNotFoundException(id)
        val flags = Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME or Document.FLAG_SUPPORTS_COPY or
            Document.FLAG_SUPPORTS_MOVE or (if (f.isDirectory) Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE)
        c.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, idOf(r))
            .add(Document.COLUMN_DISPLAY_NAME, title(r))
            .add(Document.COLUMN_SIZE, if (f.isDirectory) null else f.length())
            .add(Document.COLUMN_MIME_TYPE, mimeOf(f))
            .add(Document.COLUMN_LAST_MODIFIED, f.lastModified())
            .add(Document.COLUMN_FLAGS, flags)
    }

    private fun changed(parent: Ref) {
        context!!.contentResolver.notifyChange(android.provider.DocumentsContract.buildChildDocumentsUri(authority, idOf(parent)), null)
    }

    /** A name that is free in [dir]: "a.txt", then "a (1).txt", "a (2).txt". */
    private fun freeName(dir: File, name: String): String {
        if (!File(dir, name).exists() && !Files.isSymbolicLink(File(dir, name).toPath())) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        var n = 1
        while (true) {
            val c = name.substring(0, dot) + " ($n)" + name.substring(dot)
            if (!File(dir, c).exists() && !Files.isSymbolicLink(File(dir, c).toPath())) return c
            n++
        }
    }

    override fun onCreate() = true

    override fun queryRoots(projection: Array<String>?): Cursor {
        val c = MatrixCursor(projection ?: ROOT_COLUMNS)
        val base = Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD or Root.FLAG_SUPPORTS_SEARCH
        val have = areas().map { it.id }
        fun add(rootId: String, title: String, summary: String, docId: String) = c.newRow()
            .add(Root.COLUMN_ROOT_ID, rootId).add(Root.COLUMN_FLAGS, base).add(Root.COLUMN_TITLE, title)
            .add(Root.COLUMN_SUMMARY, summary).add(Root.COLUMN_DOCUMENT_ID, docId).add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
        if ("linux" in have) {
            add("linux", "mtty Linux", "The whole Linux system", "linux:/")
            add("home", "mtty Home", "Home folder of the Linux system", "linux:/root")
        }
        add("logs", "mtty output", "Logs of the app", "logs:/")
        return c
    }

    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor =
        MatrixCursor(projection ?: DOC_COLUMNS).also { addRow(it, documentId) }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<String>?, sortOrder: String?): Cursor {
        val c = MatrixCursor(projection ?: DOC_COLUMNS)
        val r = parse(parentDocumentId)
        val dir = existing(parentDocumentId)
        if (!dir.isDirectory) throw FileNotFoundException("Not a folder: $parentDocumentId")
        for (n in dir.list().orEmpty()) {
            // The folder is resolved once. A plain child needs no path walk; a link goes through resolveInRoot (it can leave the area).
            val child = File(dir, n)
            val known = child.takeUnless { Files.isSymbolicLink(it.toPath()) }
            try { addRow(c, childId(r, n), known) } catch (_: FileNotFoundException) { /* a dangling link or a link out of the area: not shown */ } catch (_: SecurityException) { }
        }
        c.setNotificationUri(context!!.contentResolver, android.provider.DocumentsContract.buildChildDocumentsUri(authority, idOf(r)))
        return c
    }

    override fun getDocumentType(documentId: String): String = mimeOf(existing(documentId))

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val p = parse(parentDocumentId)
        val d = parse(documentId)
        if (p.area.id != d.area.id || !(if (p.path == "/") d.path != "/" else d.path.startsWith(p.path + "/"))) return false
        // A grant on a folder must not reach, through a link in it, a file outside that folder.
        return p.path == "/" || within(file(documentId), file(parentDocumentId))
    }

    /** True when [f] is inside [dir]. Both are resolved ([resolveInRoot]). */
    private fun within(f: File, dir: File) = f.toPath().startsWith(dir.toPath())

    /** True when [target] is [source] or below it by name. */
    private fun below(source: String, target: String): Boolean {
        val s = parse(source)
        val t = parse(target)
        return s.area.id == t.area.id && (s.path == "/" || t.path == s.path || t.path.startsWith(s.path + "/"))
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val f = file(documentId)
        // A FIFO (/tmp/mtty-sound) blocks the open until a writer comes, and holds a thread of the provider.
        if (f.exists() && !f.isFile) throw FileNotFoundException("Not a file: $documentId")
        val bits = ParcelFileDescriptor.parseMode(mode)
        if (mode.contains('w')) {
            val parent = parentOf(parse(documentId))
            return ParcelFileDescriptor.open(f, bits, main) { changed(parent) }
        }
        if (!f.exists()) throw FileNotFoundException(documentId)
        return ParcelFileDescriptor.open(f, bits)
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val r = parse(parentDocumentId)
        val dir = existing(parentDocumentId)
        if (!dir.isDirectory) throw FileNotFoundException("Not a folder: $parentDocumentId")
        val name = freeName(dir, checkName(displayName))
        val f = File(dir, name)
        val ok = if (mimeType == Document.MIME_TYPE_DIR) f.mkdir() else f.createNewFile()
        if (!ok) throw FileNotFoundException("Cannot create $name")
        changed(r)
        return childId(r, name)
    }

    override fun deleteDocument(documentId: String) {
        val r = parse(documentId)
        if (r.path == "/") throw SecurityException("The root cannot be deleted")
        val f = file(documentId, followLast = false)
        if (!Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)) throw FileNotFoundException(documentId)
        deleteTree(f)
        changed(parentOf(r))
    }

    override fun renameDocument(documentId: String, displayName: String): String? {
        val r = parse(documentId)
        if (r.path == "/") throw SecurityException("The root cannot be renamed")
        val name = checkName(displayName)
        val src = file(documentId, followLast = false)
        val dst = File(src.parentFile, name)
        if (dst.name == src.name) return null
        if (Files.exists(dst.toPath(), LinkOption.NOFOLLOW_LINKS)) throw IllegalStateException("$name exists")
        Files.move(src.toPath(), dst.toPath())
        changed(parentOf(r))
        return childId(parentOf(r), name)
    }

    override fun moveDocument(sourceDocumentId: String, sourceParentDocumentId: String, targetParentDocumentId: String): String {
        val s = parse(sourceDocumentId)
        val tp = parse(targetParentDocumentId)
        if (s.path == "/") throw SecurityException("The root cannot be moved")
        if (below(sourceDocumentId, targetParentDocumentId)) throw IllegalArgumentException("Cannot move a folder into itself")
        val src = file(sourceDocumentId, followLast = false)
        val dir = existing(targetParentDocumentId)
        val name = freeName(dir, src.name)
        Files.move(src.toPath(), File(dir, name).toPath())
        changed(parentOf(s)); changed(tp)
        return childId(tp, name)
    }

    override fun copyDocument(sourceDocumentId: String, targetParentDocumentId: String): String {
        val tp = parse(targetParentDocumentId)
        val src = existing(sourceDocumentId)
        val dir = existing(targetParentDocumentId)
        // The resolved folders count too: a link in the target can point back into the source.
        if (below(sourceDocumentId, targetParentDocumentId) || (src.isDirectory && within(dir, src))) throw IllegalArgumentException("Cannot copy a folder into itself")
        val name = freeName(dir, parse(sourceDocumentId).path.substringAfterLast('/').ifEmpty { src.name })
        copyTree(src.toPath(), File(dir, name).toPath())
        changed(tp)
        return childId(tp, name)
    }

    /** Name match, case-insensitive, breadth first, never through a link; at most [SEARCH_DEPTH] levels, [SEARCH_HITS] hits and [SEARCH_VISITS] entries. */
    override fun querySearchDocuments(rootId: String, query: String, projection: Array<String>?): Cursor {
        val c = MatrixCursor(projection ?: DOC_COLUMNS)
        val start = when (rootId) { "linux" -> "linux:/"; "home" -> "linux:/root"; "logs" -> "logs:/"; else -> throw FileNotFoundException(rootId) }
        val q = query.lowercase()
        val queue = ArrayDeque<Pair<String, Int>>().apply { add(start to 0) }
        var hits = 0
        var visits = 0
        while (queue.isNotEmpty() && hits < SEARCH_HITS && visits < SEARCH_VISITS) {
            val (id, depth) = queue.removeFirst()
            val r = parse(id)
            val dir = resolveInRoot(r.area.dir, r.path) ?: continue
            for (n in dir.list().orEmpty()) {
                if (++visits > SEARCH_VISITS || hits >= SEARCH_HITS) break
                val cid = childId(r, n)
                val real = File(dir, n)
                if (n.lowercase().contains(q)) { try { addRow(c, cid); hits++ } catch (_: FileNotFoundException) { } }
                if (depth + 1 < SEARCH_DEPTH && !Files.isSymbolicLink(real.toPath()) && real.isDirectory) queue.add(cid to depth + 1)
            }
        }
        return c
    }

    private fun deleteTree(f: File) {
        val p = f.toPath()
        if (!Files.isSymbolicLink(p) && f.isDirectory) f.list().orEmpty().forEach { deleteTree(File(f, it)) }
        if (!f.delete()) throw java.io.IOException("Cannot delete ${f.name}")
    }

    /** Copies a link as a link, so a copy never reads outside the rootfs. */
    private fun copyTree(src: Path, dst: Path) {
        if (!Files.isSymbolicLink(src) && Files.isDirectory(src)) {
            Files.createDirectory(dst)
            src.toFile().list().orEmpty().forEach { copyTree(src.resolve(it), dst.resolve(it)) }
        } else {
            Files.copy(src, dst, LinkOption.NOFOLLOW_LINKS)
        }
    }

    private companion object {
        const val SEARCH_DEPTH = 6
        const val SEARCH_HITS = 100
        const val SEARCH_VISITS = 5000
        val ROOT_COLUMNS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_ICON, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY, Root.COLUMN_DOCUMENT_ID)
        val DOC_COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE, Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)
    }
}

/** Tells open Files apps that the roots changed (a Linux system was installed or switched), so they refresh at once. */
internal fun notifySystemFilesRoots(context: Context) {
    context.contentResolver.notifyChange(DocumentsContract.buildRootsUri("${context.packageName}.documents"), null)
}

/**
 * Opens the root [rootId] ("linux", "home" or "logs") in the system Files app (DocumentsUI). The intent names the package of the
 * app that picks documents: with no package Android shows a chooser. False when no Files app takes it.
 */
internal fun openSystemFiles(context: Context, rootId: String = "home"): Boolean {
    val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
    val files = context.packageManager.resolveActivity(picker, 0)?.activityInfo?.packageName
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(
        DocumentsContract.buildRootUri(BuildConfig.APPLICATION_ID + ".documents", rootId), Root.MIME_TYPE_ITEM,
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (files != null) intent.setPackage(files)
    return try { context.startActivity(intent); true } catch (e: ActivityNotFoundException) { false }
}
