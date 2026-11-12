package com.spizganed.meowtty

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** One row of a folder listing in the Files screen. */
data class FileEntry(val name: String, val dir: Boolean, val size: Long)

/** A folder as meowttyd lists it. [parent] is null at the root. */
data class DirListing(val path: String, val parent: String?, val entries: List<FileEntry>)

/** A text file for the viewer. [text] is empty for a binary file; [truncated] means meowttyd cut it at 256 KB. */
data class FileView(val path: String, val size: Long, val binary: Boolean, val truncated: Boolean, val text: String)

/**
 * The file browser: the listing of a folder and the view of a file. The screen asks with [list];
 * meowttyd answers with "dir" and "file", which [handle] reads.
 */
class FilesClient(private val meowttyd: Meowttyd) {
    val dir = MutableStateFlow<DirListing?>(null)
    val file = MutableStateFlow<FileView?>(null)

    fun list(path: String) = meowttyd.send("ls", "path" to path)

    /** Reads a message of meowttyd. True when this client owns it. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "dir" -> {
                val list = m.getJSONArray("entries")
                dir.value = DirListing(
                    m.getString("path"), m.text("parent"),
                    (0 until list.length()).map {
                        val o = list.getJSONObject(it)
                        FileEntry(o.getString("name"), o.getBoolean("dir"), o.getLong("size"))
                    },
                )
            }
            "file" -> file.value = FileView(
                m.getString("path"), m.getLong("size"), m.getBoolean("binary"), m.optBoolean("truncated"), m.getString("text"),
            )
            else -> return false
        }
        return true
    }
}
