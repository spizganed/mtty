package com.spizganed.mtty

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * mtty sync in the Linux system: the daemon `mtty-sync` (assets/mtty-sync, from github.com/spizganed/mtty-sync), its
 * start and stop, and its local API (JSON over HTTP on 127.0.0.1, with the token of ~/.config/mtty-sync/token).
 * It runs while the app runs, when the user turned it on (pref "mtty-sync"). It is not a service of services.toml.
 */
class MttySync(private val app: App) {
    private val userland get() = app.userland
    private val prefs = app.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)

    var wanted: Boolean
        get() = prefs.getBoolean(PREF, false)
        set(v) = prefs.edit().putBoolean(PREF, v).apply()

    private fun root(): File? = userland.installed.value?.let { userland.root(it) }

    /** Unpacks the daemon into /usr/local/bin when the APK has a newer one. */
    private fun install(root: File) {
        val bytes = app.assets.open("mtty-sync").use { it.readBytes() }
        val bin = File(root, "usr/local/bin/mtty-sync")
        if (bin.exists() && bin.length() == bytes.size.toLong() && bin.readBytes().contentEquals(bytes)) return
        bin.parentFile?.mkdirs()
        val tmp = File(bin.path + ".new")
        tmp.writeBytes(bytes)
        android.system.Os.chmod(tmp.path, 493)
        tmp.renameTo(bin)
    }

    fun running(): Boolean = userland.serviceRunning(ID)

    /** Starts the daemon. Returns an error text, or null. */
    fun start(): String? {
        val root = root() ?: return "Install a Linux system first."
        if (running()) return null
        if (app.syncNetwork.blocked()) { app.syncNetwork.wait("mtty-sync"); return SyncNetwork.WAIT_TEXT }
        runCatching { install(root) }.onFailure { return "The daemon did not unpack: ${it.message}" }
        // The name the user gave the phone (Settings, About), else maker and model.
        val name = android.provider.Settings.Global.getString(app.contentResolver, android.provider.Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() }
            ?: "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
        val cmd = "MTTY_SYNC_API_PORT=${BuildConfig.MTTY_SYNC_API_PORT} MTTY_SYNC_PEER_PORT=${BuildConfig.MTTY_SYNC_PEER_PORT} " +
            "MTTY_SYNC_NAME=${userland.sh(name)} exec /usr/local/bin/mtty-sync run > /tmp/mtty-sync.log 2>&1"
        val p = userland.serviceProcess(SvcEntry(ID, "mtty sync", cmd, "/root", BuildConfig.MTTY_SYNC_API_PORT, false, false, emptyMap()))
            ?: return "The Linux system is not ready."
        Thread { runCatching { p.inputStream.copyTo(java.io.OutputStream.nullOutputStream()) } }.apply { isDaemon = true }.start()
        repeat(40) {
            val s = status().getOrNull()
            if (s != null) {
                // A config from before MTTY_SYNC_NAME has the host name of the Linux system: use the phone model.
                if (s.name.startsWith("localhost") || s.name == android.os.Build.MODEL) act("rename", "name" to name)
                return null
            }
            if (!p.isAlive) return "The daemon stopped: ${log().lines().lastOrNull { it.isNotBlank() } ?: "no output"}"
            Thread.sleep(250)
        }
        return "The daemon does not answer. Its log: /tmp/mtty-sync.log"
    }

    fun stop() = userland.killService(ID)

    /** Starts the daemon at the start of the app, when the user turned it on. */
    fun startIfWanted() {
        if (wanted && root() != null && !running()) start()
    }

    fun log(): String = root()?.let { File(it, "tmp/mtty-sync.log") }?.takeIf { it.exists() }?.readText()?.takeLast(4000).orEmpty()

    private fun request(method: String, path: String, body: String? = null): String {
        val token = root()?.let { File(it, "root/.config/mtty-sync/token") }?.takeIf { it.exists() }?.readText()?.trim()
            ?: error("The daemon has not started yet.")
        val c = URL("http://127.0.0.1:${BuildConfig.MTTY_SYNC_API_PORT}$path").openConnection() as HttpURLConnection
        c.connectTimeout = 2000
        c.readTimeout = 10000
        c.requestMethod = method
        c.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
        if (code != 200) error(runCatching { JSONObject(text).getString("error") }.getOrDefault("The daemon answered $code."))
        return text
    }

    fun status(): Result<SyncStatus> = runCatching { SyncStatus.parse(JSONObject(request("GET", "/status"))) }

    /** Sends one action (sync_core::api::Action): `t` and its fields. */
    fun act(t: String, vararg fields: Pair<String, Any>): Result<Unit> = runCatching {
        val o = JSONObject().put("t", t)
        fields.forEach { (k, v) -> o.put(k, v) }
        request("POST", "/action", o.toString())
        Unit
    }

    companion object {
        const val ID = "mtty-sync"
        const val PREF = "mtty-sync"
    }
}

/** The state of the daemon, as GET /status gives it (sync_core::api::Status). */
data class SyncStatus(
    val id: String, val name: String, val projects: String, val git: Boolean,
    val peers: List<SyncPeer>, val folders: List<SyncFolderState>, val conflicts: List<SyncConflict>,
    val nearby: List<SyncNearby>, val asks: List<SyncNearby>, val asked: List<SyncNearby>, val offers: List<SyncOffer>, val agentsNew: List<SyncAgent>, val log: List<String>,
) {
    companion object {
        private fun <T> JSONArray?.list(f: (JSONObject) -> T): List<T> = if (this == null) emptyList() else (0 until length()).map { f(getJSONObject(it)) }
        private fun kindOf(o: JSONObject?): String? = o?.takeIf { it.optString("type") == "agent" }?.optString("profile")

        fun parse(o: JSONObject) = SyncStatus(
            o.getString("id"), o.getString("name"), o.optString("projects"), o.optBoolean("git", true),
            o.optJSONArray("peers").list { SyncPeer(it.getString("id"), it.getString("name"), it.optBoolean("online"), it.optString("addr")) },
            o.optJSONArray("folders").list { f ->
                SyncFolderState(
                    f.getString("id"), f.getString("label"), kindOf(f.optJSONObject("kind")), f.optString("path"), f.optBoolean("paused"),
                    f.optString("state"), f.optString("error"), f.optLong("files"), f.optLong("bytes"), f.optLong("need"),
                    f.optJSONArray("repos").list { r -> SyncRepo(r.optString("path"), r.optString("branch"), r.optString("holder"), r.optString("holder_name"), r.optLong("waiting")) },
                )
            },
            o.optJSONArray("conflicts").list { SyncConflict(it.getString("id"), it.getString("folder"), it.getString("path"), it.optString("kept_by"), it.optString("saved_by")) },
            o.optJSONArray("nearby").list { SyncNearby(it.getString("id"), it.getString("name"), it.optString("addr"), it.optString("code")) },
            o.optJSONArray("asks").list { SyncNearby(it.getString("id"), it.getString("name"), it.optString("addr"), it.optString("code")) },
            o.optJSONArray("asked").list { SyncNearby(it.getString("id"), it.getString("name"), it.optString("addr"), it.optString("code")) },
            o.optJSONArray("offers").list { SyncOffer(it.getString("peer"), it.optString("peer_name"), it.getString("id"), it.getString("label"), kindOf(it.optJSONObject("kind")), it.optString("suggested")) },
            o.optJSONArray("agents_new").list { SyncAgent(it.getString("profile"), it.getString("name"), it.optString("path")) },
            o.optJSONArray("log").let { a -> if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) } },
        )
    }
}

data class SyncPeer(val id: String, val name: String, val online: Boolean, val addr: String)
data class SyncRepo(val path: String, val branch: String, val holder: String, val holderName: String, val waiting: Long)
data class SyncFolderState(
    val id: String, val label: String, val agent: String?, val path: String, val paused: Boolean, val state: String, val error: String,
    val files: Long, val bytes: Long, val need: Long, val repos: List<SyncRepo>,
)
data class SyncConflict(val id: String, val folder: String, val path: String, val keptBy: String, val savedBy: String)
/** [code]: the pairing code of this device and that one (mtty sync 0.2 and newer; empty before). Both screens show it. */
data class SyncNearby(val id: String, val name: String, val addr: String, val code: String = "")
data class SyncOffer(val peer: String, val peerName: String, val id: String, val label: String, val agent: String?, val suggested: String)
data class SyncAgent(val profile: String, val name: String, val path: String)
