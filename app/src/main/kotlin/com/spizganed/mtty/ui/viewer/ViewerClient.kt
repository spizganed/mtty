package com.spizganed.mtty.ui.viewer
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** A text file for the viewer. [text] is empty for a binary file; [truncated] means mttyd cut it at 1 MB. [mtime]: epoch ms, for the save check. */
data class FileView(val path: String, val size: Long, val binary: Boolean, val truncated: Boolean, val text: String, val mtime: Long = 0, val utf8: Boolean = true)

/** Edits that are not saved: the editor text and the mtime of the file that it started from. */
class FileDraft(val value: androidx.compose.ui.text.input.TextFieldValue, val mtime: Long)

/** The state of the file viewer. mttyd answers "cat" with "file", "ls" with "ls" and "save" with "saved" or "save-error"; [handle] reads them. */
class ViewerClient {
    val file = MutableStateFlow<FileView?>(null)
    /** The pictures of the folder that was listed last, by name. */
    val pictures = MutableStateFlow<List<String>>(emptyList())
    /** The answer to a save of the editor: (path, new mtime). */
    val saved = MutableStateFlow<Pair<String, Long>?>(null)
    val saveError = MutableStateFlow<String?>(null)
    /** By path. Another screen can open over the editor at any time (an alert, a share): the text must survive it. Main thread only. */
    val drafts = HashMap<String, FileDraft>()

    /** Reads a message of mttyd. True when this client owns it. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "file" -> file.value = FileView(
                m.getString("path"), m.getLong("size"), m.getBoolean("binary"), m.optBoolean("truncated"), m.getString("text"), m.optLong("mtime"), m.optBoolean("utf8", true),
            )
            "ls" -> pictures.value = m.getJSONArray("entries").let { l -> (0 until l.length()).map { l.getJSONObject(it) } }
                .filter { !it.getBoolean("isDir") && it.getString("name").substringAfterLast('.', "").lowercase() in IMAGE_EXT }
                .map { m.getString("path").trimEnd('/') + "/" + it.getString("name") }
            "saved" -> saved.value = m.getString("path") to m.optLong("mtime")
            "save-error" -> saveError.value = m.optString("error")
            else -> return false
        }
        return true
    }
}
