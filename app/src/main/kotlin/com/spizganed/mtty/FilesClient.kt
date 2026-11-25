package com.spizganed.mtty

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** One row of a folder listing in the Files screen. */
data class FileEntry(val name: String, val dir: Boolean, val size: Long, val mtime: Long = 0)

/** A folder as mttyd lists it. [parent] is null at the root. */
data class DirListing(val path: String, val parent: String?, val entries: List<FileEntry>)

/** A text file for the viewer. [text] is empty for a binary file; [truncated] means mttyd cut it at 1 MB. [mtime]: epoch ms, for the save check. */
data class FileView(val path: String, val size: Long, val binary: Boolean, val truncated: Boolean, val text: String, val mtime: Long = 0, val utf8: Boolean = true)

/** One hit of a text search: the file (relative to the folder), the line number and the line text. */
data class FileHit(val file: String, val line: Int, val text: String)

/** The answer to a text search in a folder. [more]: mttyd cut the list. [error]: a bad query. */
data class FileSearch(val path: String, val q: String, val case: Boolean, val hits: List<FileHit>, val more: Boolean, val error: String?, val seq: Long = 0)

/**
 * The file browser: the listing of a folder and the view of a file. The screen asks with [list];
 * mttyd answers with "dir" and "file", which [handle] reads.
 */
class FilesClient(private val mttyd: Mttyd) {
    val dir = MutableStateFlow<DirListing?>(null)
    val file = MutableStateFlow<FileView?>(null)
    /** The answer to a save of the editor: (path, new mtime). */
    val saved = MutableStateFlow<Pair<String, Long>?>(null)
    val saveError = MutableStateFlow<String?>(null)
    val search = MutableStateFlow<FileSearch?>(null)
    /** Counts the answers: two equal answers are still two (a StateFlow drops an equal value). */
    private var searchSeq = 0L

    fun list(path: String) = mttyd.send("ls", "path" to path)

    /** Reads a message of mttyd. True when this client owns it. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "dir" -> {
                val list = m.getJSONArray("entries")
                dir.value = DirListing(
                    m.getString("path"), m.text("parent"),
                    (0 until list.length()).map {
                        val o = list.getJSONObject(it)
                        FileEntry(o.getString("name"), o.getBoolean("dir"), o.getLong("size"), o.optLong("mtime"))
                    },
                )
            }
            "file" -> file.value = FileView(
                m.getString("path"), m.getLong("size"), m.getBoolean("binary"), m.optBoolean("truncated"), m.getString("text"), m.optLong("mtime"), m.optBoolean("utf8", true),
            )
            "saved" -> saved.value = m.getString("path") to m.optLong("mtime")
            "save-error" -> saveError.value = m.optString("error")
            "file-search" -> {
                val list = m.optJSONArray("hits") ?: org.json.JSONArray()
                search.value = FileSearch(
                    m.optString("path"), m.optString("q"), m.optBoolean("case"),
                    (0 until list.length()).map { list.getJSONObject(it).let { o -> FileHit(o.getString("file"), o.optInt("line"), o.optString("text")) } },
                    m.optBoolean("more"), m.text("error"), ++searchSeq,
                )
            }
            else -> return false
        }
        return true
    }
}
