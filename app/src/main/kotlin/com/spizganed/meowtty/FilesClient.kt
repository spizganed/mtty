package com.spizganed.meowtty

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/**
 * The file browser: the listing of a folder and the view of a file. The screen asks with [list];
 * agentd answers with "dir" and "file", which [handle] reads.
 */
class FilesClient(private val agentd: Agentd) {
    val dir = MutableStateFlow<DirListing?>(null)
    val file = MutableStateFlow<FileView?>(null)

    fun list(path: String) = agentd.send("ls", "path" to path)

    /** Reads a message of agentd. True when this client owns it. */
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

    private fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).ifBlank { null }
}
