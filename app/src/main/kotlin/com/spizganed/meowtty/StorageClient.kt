package com.spizganed.meowtty

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** One child of a scanned folder, with its size in bytes. */
data class StorageEntry(val name: String, val path: String, val bytes: Long, val dir: Boolean)
/** A folder scan: it grows until [done]. [total] and [free] are the bytes of the phone storage. */
/** [at]: when the oldest size in it was measured (ms since 1970). meowttyd keeps the sizes until a fresh scan. */
data class StorageDir(val path: String, val parent: String?, val entries: List<StorageEntry>, val done: Boolean, val total: Long, val free: Long, val error: String?, val at: Long = 0)
data class CacheItem(val path: String, val label: String, val project: String?, val bytes: Long)
data class Caches(val items: List<CacheItem>, val done: Boolean, val at: Long = 0)

/**
 * The storage screen: the scanned folder, the build caches and the deletes. The screen calls these functions; it does not send
 * messages itself. meowttyd answers with "storage", "storage-caches" and "storage-deleted", which [handle] reads.
 */
class StorageClient(private val meowttyd: Meowttyd) {
    val scan = MutableStateFlow<StorageDir?>(null)
    val caches = MutableStateFlow<Caches?>(null)

    /** Scans a folder ("" is the home folder). [fresh] measures again; meowttyd keeps the old sizes otherwise. */
    fun scanFolder(path: String, fresh: Boolean) {
        scan.value = null
        meowttyd.send("storage-scan", "path" to path, "fresh" to fresh)
    }

    /** Lists the build caches. It sends only when no list is known, or when [fresh] is set. */
    fun scanCaches(fresh: Boolean = false) {
        if (fresh) caches.value = null
        if (fresh || caches.value == null) meowttyd.send("storage-caches", *(if (fresh) arrayOf("fresh" to true) else emptyArray()))
    }

    fun delete(paths: List<String>) = paths.forEach { meowttyd.send("storage-delete", "path" to it) }

    /** Reads a message of meowttyd. True when it was a storage message. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "storage" -> {
                val l = m.getJSONArray("entries")
                scan.value = StorageDir(
                    m.getString("path"), m.optString("parent").takeIf { m.has("parent") && !m.isNull("parent") && it.isNotEmpty() },
                    (0 until l.length()).map { i -> l.getJSONObject(i).let { StorageEntry(it.getString("name"), it.getString("path"), it.optLong("bytes"), it.optBoolean("dir")) } },
                    m.optBoolean("done"), m.optLong("total"), m.optLong("free"), m.optString("error").ifEmpty { null }, m.optLong("at"),
                )
            }
            "storage-caches" -> {
                val l = m.getJSONArray("items")
                caches.value = Caches(
                    (0 until l.length()).map { i -> l.getJSONObject(i).let { CacheItem(it.getString("path"), it.getString("label"), it.optString("project").ifEmpty { null }, it.optLong("bytes")) } },
                    m.optBoolean("done"), m.optLong("at"),
                )
            }
            "storage-deleted" -> {
                val p = m.getString("path")
                caches.value = caches.value?.let { c -> c.copy(items = c.items.filterNot { it.path == p }) }
                scan.value = scan.value?.let { d -> d.copy(entries = d.entries.filterNot { it.path == p }) }
            }
            else -> return false
        }
        return true
    }
}
