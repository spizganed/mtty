package com.spizganed.mtty

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Update
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The in-app updater: it reads the GitHub Releases of mtty, and offers a newer release once. A release is a tag `v<x.y.z>`
 * with an `.apk` asset; a pre-release does not count. The download goes to cache/share (the FileProvider path), and the
 * Android installer installs it over this app (same key). The Dev build never checks: it is not a release build.
 */
object AppUpdate {
    private const val RELEASES = "https://api.github.com/repos/spizganed/mtty/releases?per_page=20"
    const val KEY_AUTO = "updateAutoCheck"
    private const val KEY_LAST = "updateLastCheck"
    private const val KEY_ANNOUNCED = "updateAnnounced"
    private const val INTERVAL_MS = 6 * 60 * 60 * 1000L

    data class Release(val tag: String, val apkUrl: String, val notes: String) {
        val version get() = tag.removePrefix("v")
    }

    /** True when [remote] ("v1.2.0") is newer than [local] ("1.1.9"). A suffix after "-" does not count. */
    fun isNewer(remote: String, local: String): Boolean {
        val a = remote.trim().removePrefix("v").substringBefore('-').split('.')
        val b = local.trim().removePrefix("v").substringBefore('-').split('.')
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrNull(i)?.toIntOrNull() ?: 0
            val y = b.getOrNull(i)?.toIntOrNull() ?: 0
            if (x != y) return x > y
        }
        return false
    }

    /** The newest app release in a GitHub release list (newest first), or null. */
    fun newest(list: JSONArray): Release? {
        for (i in 0 until list.length()) {
            val r = list.optJSONObject(i) ?: continue
            release(r)?.let { return it }
        }
        return null
    }

    private fun release(json: JSONObject): Release? {
        val tag = json.optString("tag_name")
        if (!Regex("""^v\d+(\.\d+)*$""").matches(tag) || json.optBoolean("prerelease") || json.optBoolean("draft")) return null
        val assets = json.optJSONArray("assets") ?: return null
        val apk = (0 until assets.length()).map { assets.getJSONObject(it).optString("browser_download_url") }
            .firstOrNull { it.startsWith("https://") && it.endsWith(".apk", ignoreCase = true) } ?: return null
        return Release(tag, apk, json.optString("body").takeIf { it != "null" }.orEmpty())
    }

    /** The newest release on GitHub. Blocking: it throws on a network failure. */
    fun fetch(): Release? {
        val conn = java.net.URL(RELEASES).openConnection() as java.net.HttpURLConnection
        try {
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            // 404: the repo has no public releases (it is private or not made yet). That is no release, not a failure.
            if (conn.responseCode == 404) return null
            if (conn.responseCode !in 200..299) throw IllegalStateException("GitHub answered ${conn.responseCode}")
            return newest(JSONArray(conn.inputStream.bufferedReader().use { it.readText() }))
        } finally {
            conn.disconnect()
        }
    }

    /** True when the start check may run now: a release build, the switch on, the last check older than 6 h. */
    fun due(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        if (BuildConfig.DEBUG) return false
        val prefs = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_AUTO, true) && now - prefs.getLong(KEY_LAST, 0L) >= INTERVAL_MS
    }

    /** The check of the app start: a newer release that was not offered before, or null. It never throws. */
    suspend fun startCheck(context: Context): Release? = withContext(Dispatchers.IO) {
        if (!due(context)) return@withContext null
        val r = runCatching { fetch() }.getOrElse { Logs.w("AppUpdate", "check failed: ${it.message}"); return@withContext null }
        val prefs = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)
        prefs.edit().putLong(KEY_LAST, System.currentTimeMillis()).apply()
        r?.takeIf { isNewer(it.tag, BuildConfig.VERSION_NAME) && prefs.getString(KEY_ANNOUNCED, null) != it.tag }
            ?.also { prefs.edit().putString(KEY_ANNOUNCED, it.tag).apply() }
    }

    /** Downloads [release] into cache/share and reports 0 to 100 (-1: size unknown). Blocking. */
    fun download(context: Context, release: Release, onProgress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val out = File(dir, "mtty-${release.version}.apk")
        val conn = java.net.URL(release.apkUrl).openConnection() as java.net.HttpURLConnection
        try {
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            if (conn.responseCode !in 200..299) throw IllegalStateException("The download answered ${conn.responseCode}")
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var last = -2
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else -1
                        if (pct != last) { last = pct; onProgress(pct) }
                    }
                    if (total > 0 && done != total) throw java.io.IOException("The download ended early")
                }
            }
        } catch (e: Exception) {
            out.delete()
            throw e
        } finally {
            conn.disconnect()
        }
        return out
    }

    /** Opens the Android installer for [apk]. Android asks once for the right to install apps from mtty. */
    fun install(context: Context, apk: File) {
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.share", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/** The state of the update dialog: the release on offer, and the download (null: not started; -1: size unknown). */
private class UpdateUi {
    var release by mutableStateOf<AppUpdate.Release?>(null)
    var progress by mutableStateOf<Int?>(null)
    var error by mutableStateOf<String?>(null)
}

/** The check of the app start and its dialog: "mtty 1.2.0 Is Ready", the notes, Download or Not Now. */
@Composable
fun AppUpdateOnStart() {
    val context = LocalContext.current
    val ui = remember { UpdateUi() }
    LaunchedEffect(Unit) { ui.release = AppUpdate.startCheck(context.applicationContext) }
    UpdateDialog(ui)
}

/** The dialog for [ui]: the offer, then the download with its progress, then the installer. */
@Composable
private fun UpdateDialog(ui: UpdateUi) {
    val release = ui.release ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val close = { ui.release = null; ui.progress = null; ui.error = null }
    val downloading = ui.progress != null && ui.error == null
    AlertDialog(
        onDismissRequest = { if (!downloading) close() },
        title = { Text("mtty ${release.version} Is Ready") },
        text = {
            Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                val line = when {
                    ui.error != null -> "The download failed: ${ui.error}. Try again later."
                    ui.progress == -1 -> "Downloading."
                    ui.progress != null -> "Downloading: ${ui.progress} %."
                    else -> "This phone has ${BuildConfig.VERSION_NAME}. Your chats and the Linux system stay."
                }
                Text(line)
                if (ui.progress == null && release.notes.isNotBlank()) Text(release.notes.take(1500), Modifier.heightIn(min = 0.dp))
            }
        },
        confirmButton = {
            if (!downloading) TextButton({
                ui.error = null
                ui.progress = 0
                scope.launch {
                    val apk = withContext(Dispatchers.IO) {
                        runCatching { AppUpdate.download(context, release) { p -> scope.launch { ui.progress = p } } }
                    }
                    apk.onSuccess { AppUpdate.install(context, it); close() }
                        .onFailure { ui.error = it.message ?: "no answer" }
                }
            }) { Text(if (ui.error != null) "Try Again" else "Download") }
        },
        dismissButton = { if (!downloading) TextButton(close) { Text("Not Now") } },
    )
}

/** The rows of About: the switch for the start check, and a check now. */
fun GlassGroupScope.appUpdateRows() {
    row {
        val context = LocalContext.current
        val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
        var auto by remember { mutableStateOf(prefs.getBoolean(AppUpdate.KEY_AUTO, true)) }
        GlassToggleRow("Check for Updates on Start", detail = "Asks GitHub every 6 hours at most. Nothing else is sent.", checked = auto, icon = Icons.Rounded.Update) {
            auto = it
            prefs.edit().putBoolean(AppUpdate.KEY_AUTO, it).apply()
        }
    }
    row {
        val ui = remember { UpdateUi() }
        val co = rememberCoroutineScope()
        var state by remember { mutableStateOf<String?>(null) }
        GlassRow("Check Now", icon = Icons.Rounded.Refresh, detail = state, trailing = { if (state == CHECKING) GlassSpinner() }) {
            if (state == CHECKING) return@GlassRow
            state = CHECKING
            co.launch {
                val r = withContext(Dispatchers.IO) { runCatching { AppUpdate.fetch() } }
                state = r.fold(
                    { rel -> if (rel != null && AppUpdate.isNewer(rel.tag, BuildConfig.VERSION_NAME)) { ui.release = rel; null } else "mtty ${BuildConfig.VERSION_NAME} is the newest version." },
                    { "The check failed: ${it.message ?: "no answer"}. Check the network." },
                )
            }
        }
        UpdateDialog(ui)
    }
}

private const val CHECKING = "Checking GitHub."
