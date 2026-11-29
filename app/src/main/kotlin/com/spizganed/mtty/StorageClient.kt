package com.spizganed.mtty

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** One child of a scanned folder, with its size in bytes. */
data class StorageEntry(val name: String, val path: String, val bytes: Long, val dir: Boolean)
/** A folder scan: it grows until [done]. [total] and [free] are the bytes of the phone storage. */
/** [at]: when the oldest size in it was measured (ms since 1970). mttyd keeps the sizes until a fresh scan. */
data class StorageDir(val path: String, val parent: String?, val entries: List<StorageEntry>, val done: Boolean, val total: Long, val free: Long, val error: String?, val at: Long = 0)
data class CacheItem(val path: String, val label: String, val project: String?, val bytes: Long)
data class Caches(val items: List<CacheItem>, val done: Boolean, val at: Long = 0)
/**
 * One project of ~/projects. [loading]: git and size are not known yet. [branch] and [changed] are null for a folder with no repo;
 * a folder that holds [repos] repos sums their changes. [last] is the ms of the last activity.
 */
data class ProjectInfo(val name: String, val path: String, val bytes: Long, val branch: String?, val changed: Int?, val repos: Int, val last: Long, val loading: Boolean)
data class ProjectList(val items: List<ProjectInfo>, val done: Boolean)
/** A clean that is safe: [id] goes to mttyd, which finds the paths itself. */
data class SafeClean(val id: String, val label: String, val detail: String, val count: Int, val bytes: Long)
data class SafeCleans(val items: List<SafeClean>, val done: Boolean)
/** One run of the auto clean of /tmp: what it removed, when (ms) and why (hourly, closed, manual). */
data class TmpCleanRun(val count: Int, val bytes: Long, val at: Long, val why: String)
/** The auto clean of /tmp (mttyd tmpclean.js): [off] stops it, [running] while a clean runs, [last] its last run. */
data class TmpClean(val off: Boolean, val running: Boolean, val last: TmpCleanRun?)

/**
 * The storage screen: the scanned folder, the build caches and the deletes. The screen calls these functions; it does not send
 * messages itself. mttyd answers with "storage", "storage-caches" and "storage-deleted", which [handle] reads.
 */
class StorageClient(private val mttyd: Mttyd) {
    val scan = MutableStateFlow<StorageDir?>(null)
    val caches = MutableStateFlow<Caches?>(null)
    val projects = MutableStateFlow<ProjectList?>(null)
    val safe = MutableStateFlow<SafeCleans?>(null)
    /** The bytes that the last safe clean freed, with its id: the page says it in a short note. */
    val cleaned = MutableStateFlow<Pair<String, Long>?>(null)

    /** The folder of the Space tab ("" is the home folder). It lives here, so the tab keeps it while another tab shows. */
    val overviewPath = MutableStateFlow("")
    private var requested: String? = null

    /**
     * Scans a folder ("" is the home folder). [fresh] measures again; mttyd keeps the old sizes otherwise.
     * The same folder again (the tab came back) keeps the list on screen and sends nothing. A fresh scan keeps the old
     * list until the new sizes come. Only a new folder clears the list.
     */
    fun scanFolder(path: String, fresh: Boolean) {
        if (!fresh && path == requested && scan.value != null) return
        scan.value = if (path == requested) scan.value?.copy(done = false) else null
        requested = path
        mttyd.send("storage-scan", "path" to path, "fresh" to fresh)
    }

    /** Lists the build caches. It sends only when no list is known, or when [fresh] is set. */
    fun scanCaches(fresh: Boolean = false) {
        if (fresh) caches.value = null
        if (fresh || caches.value == null) mttyd.send("storage-caches", *(if (fresh) arrayOf("fresh" to true) else emptyArray()))
    }

    /** Lists the projects. The list that shows stays until the new facts come. [fresh] measures the sizes again. */
    fun scanProjects(fresh: Boolean = false) {
        mttyd.send("storage-projects", "fresh" to fresh)
    }

    /** Lists the safe cleans: it asks each time, because what is old changes. */
    fun scanSafe() { mttyd.send("storage-safe") }
    /** The auto clean of /tmp: ask its state, turn it on or off, or clean now. */
    val tmpClean = MutableStateFlow<TmpClean?>(null)
    fun tmpCleanState() { mttyd.send("tmp-clean-state") }
    fun tmpCleanOff(off: Boolean) { mttyd.send("tmp-clean", "off" to off) }
    fun tmpCleanNow() { mttyd.send("tmp-clean", "now" to true) }

    fun clean(id: String) { cleaned.value = null; mttyd.send("storage-clean", "id" to id) }

    fun delete(paths: List<String>) = paths.forEach { mttyd.send("storage-delete", "path" to it) }

    /** Reads a message of mttyd. True when it was a storage message. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "storage" -> {
                // A scan of the folder before streams on for a moment: only the folder asked for counts ("" is /root).
                val want = requested?.ifEmpty { "/root" }?.trimEnd('/')
                if (want != null && m.getString("path").trimEnd('/') != want) return true
                val l = m.getJSONArray("entries")
                scan.value = StorageDir(
                    m.getString("path"), m.optString("parent").takeIf { m.has("parent") && !m.isNull("parent") && it.isNotEmpty() },
                    (0 until l.length()).map { i -> l.getJSONObject(i).let { StorageEntry(it.getString("name"), it.getString("path"), it.optLong("bytes"), it.optBoolean("dir")) } },
                    m.optBoolean("done"), m.optLong("total"), m.optLong("free"), m.text("error"), m.optLong("at"),
                )
            }
            "storage-caches" -> {
                val l = m.getJSONArray("items")
                caches.value = Caches(
                    (0 until l.length()).map { i -> l.getJSONObject(i).let { CacheItem(it.getString("path"), it.getString("label"), it.text("project"), it.optLong("bytes")) } },
                    m.optBoolean("done"), m.optLong("at"),
                )
            }
            "storage-projects" -> {
                val l = m.getJSONArray("items")
                // A project that is not measured yet keeps the facts of the last list: the row does not go back to grey bars.
                val before = projects.value?.items.orEmpty().associateBy { it.path }
                projects.value = ProjectList(
                    (0 until l.length()).map { i ->
                        l.getJSONObject(i).let {
                            val path = it.getString("path")
                            if (it.optBoolean("loading") && path in before) before.getValue(path)
                            else ProjectInfo(
                                it.getString("name"), path, it.optLong("bytes"), it.text("branch"),
                                if (it.isNull("changed")) null else it.optInt("changed"), it.optInt("repos"), it.optLong("last"), it.optBoolean("loading"),
                            )
                        }
                    },
                    m.optBoolean("done"),
                )
            }
            "storage-safe" -> {
                val l = m.getJSONArray("items")
                safe.value = SafeCleans(
                    (0 until l.length()).map { i -> l.getJSONObject(i).let { SafeClean(it.getString("id"), it.getString("label"), it.optString("detail"), it.optInt("count"), it.optLong("bytes")) } },
                    m.optBoolean("done"),
                )
            }
            "tmp-clean" -> tmpClean.value = TmpClean(
                m.optBoolean("off"), m.optBoolean("running"),
                m.optJSONObject("last")?.let { TmpCleanRun(it.optInt("count"), it.optLong("bytes"), it.optLong("at"), it.optString("why")) },
            )
            "storage-cleaned" -> {
                val id = m.getString("id")
                cleaned.value = id to m.optLong("freed")
                safe.value = safe.value?.let { c -> c.copy(items = c.items.filterNot { it.id == id }) }
                // The sizes of the Space page are older than this clean.
                scanSafe()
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
