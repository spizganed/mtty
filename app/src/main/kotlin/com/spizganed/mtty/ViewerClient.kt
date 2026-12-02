package com.spizganed.mtty

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** A text file for the viewer. [text] is empty for a binary file; [truncated] means mttyd cut it at 1 MB. [mtime]: epoch ms, for the save check. */
data class FileView(val path: String, val size: Long, val binary: Boolean, val truncated: Boolean, val text: String, val mtime: Long = 0, val utf8: Boolean = true)

/** The state of the file viewer. mttyd answers "cat" with "file" and "save" with "saved" or "save-error"; [handle] reads them. */
class ViewerClient {
    val file = MutableStateFlow<FileView?>(null)
    /** The answer to a save of the editor: (path, new mtime). */
    val saved = MutableStateFlow<Pair<String, Long>?>(null)
    val saveError = MutableStateFlow<String?>(null)

    /** Reads a message of mttyd. True when this client owns it. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "file" -> file.value = FileView(
                m.getString("path"), m.getLong("size"), m.getBoolean("binary"), m.optBoolean("truncated"), m.getString("text"), m.optLong("mtime"), m.optBoolean("utf8", true),
            )
            "saved" -> saved.value = m.getString("path") to m.optLong("mtime")
            "save-error" -> saveError.value = m.optString("error")
            else -> return false
        }
        return true
    }
}
