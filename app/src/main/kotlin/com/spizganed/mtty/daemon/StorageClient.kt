package com.spizganed.mtty.daemon
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

data class CacheItem(val path: String, val label: String, val project: String?, val bytes: Long)
data class Caches(val items: List<CacheItem>, val done: Boolean, val at: Long = 0)
/** A clean that is safe: [id] goes to mttyd, which finds the paths itself. [paths]: what a clean of single files would delete, to show first. */
data class SafeClean(val id: String, val label: String, val detail: String, val count: Int, val bytes: Long, val paths: List<String> = emptyList())
data class SafeCleans(val items: List<SafeClean>, val done: Boolean)
/** One run of the auto clean of /tmp: what it removed, when (ms) and why (hourly, closed, manual). */
data class TmpCleanRun(val count: Int, val bytes: Long, val at: Long, val why: String)
/** The auto clean of /tmp (mttyd tmpclean.js): [off] stops it, [running] while a clean runs, [last] its last run. */
data class TmpClean(val off: Boolean, val running: Boolean, val last: TmpCleanRun?)

/**
 * The page Free up space: the safe cleans, the build caches and the deletes. The screen calls these functions; it does not send
 * messages itself. mttyd answers with "storage-safe", "storage-caches" and "storage-deleted", which [handle] reads.
 */
class StorageClient(private val mttyd: Mttyd) {
    val caches = MutableStateFlow<Caches?>(null)
    val safe = MutableStateFlow<SafeCleans?>(null)
    /** The bytes that the cleans since the last confirm freed, with the id of the last one: the page says it in a short note. */
    val cleaned = MutableStateFlow<Pair<String, Long>?>(null)

    /** Lists the build caches. It sends only when no list is known, or when [fresh] is set. */
    fun scanCaches(fresh: Boolean = false) {
        if (fresh) caches.value = null
        if (fresh || caches.value == null) mttyd.send("storage-caches", *(if (fresh) arrayOf("fresh" to true) else emptyArray()))
    }

    /** Lists the safe cleans: it asks each time, because what is old changes. */
    fun scanSafe() { mttyd.send("storage-safe") }
    /** The auto clean of /tmp: ask its state, turn it on or off. */
    val tmpClean = MutableStateFlow<TmpClean?>(null)
    fun tmpCleanState() { mttyd.send("tmp-clean-state") }
    fun tmpCleanOff(off: Boolean) { mttyd.send("tmp-clean", "off" to off) }

    fun clean(id: String) { mttyd.send("storage-clean", "id" to id) }

    fun delete(paths: List<String>) = paths.forEach { mttyd.send("storage-delete", "path" to it) }

    /** Reads a message of mttyd. True when it was a storage message. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "storage-caches" -> {
                val l = m.getJSONArray("items")
                caches.value = Caches(
                    (0 until l.length()).map { i -> l.getJSONObject(i).let { CacheItem(it.getString("path"), it.getString("label"), it.text("project"), it.optLong("bytes")) } },
                    m.optBoolean("done"), m.optLong("at"),
                )
            }
            "storage-safe" -> {
                val l = m.getJSONArray("items")
                safe.value = SafeCleans(
                    (0 until l.length()).map { i -> l.getJSONObject(i).let { SafeClean(it.getString("id"), it.getString("label"), it.optString("detail"), it.optInt("count"), it.optLong("bytes"), it.optJSONArray("paths")?.let { p -> List(p.length()) { k -> p.getString(k) } }.orEmpty()) } },
                    m.optBoolean("done"),
                )
            }
            "tmp-clean" -> tmpClean.value = TmpClean(
                m.optBoolean("off"), m.optBoolean("running"),
                m.optJSONObject("last")?.let { TmpCleanRun(it.optInt("count"), it.optLong("bytes"), it.optLong("at"), it.optString("why")) },
            )
            "storage-cleaned" -> {
                val id = m.getString("id")
                cleaned.value = id to (cleaned.value?.second ?: 0L) + m.optLong("freed")
                safe.value = safe.value?.let { c -> c.copy(items = c.items.filterNot { it.id == id }) }
                // The sizes of the Space page are older than this clean.
                scanSafe()
            }
            "storage-deleted" -> {
                val p = m.getString("path")
                cleaned.value = p to (cleaned.value?.second ?: 0L) + m.optLong("freed")
                caches.value = caches.value?.let { c -> c.copy(items = c.items.filterNot { it.path == p }) }
            }
            else -> return false
        }
        return true
    }
}
