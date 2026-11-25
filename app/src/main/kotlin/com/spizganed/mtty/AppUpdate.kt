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
 * The in-app updater: it reads the GitHub Releases of mtty, and offers a newer release once. Two channels (docs/RELEASES.md):
 * Stable reads the releases `v<x.y.z>`; Nightly also reads the pre-releases `v<x.y.z>-nightly.<YYYYMMDD>` and takes the newest
 * of both. "Newer" compares version codes ([versionCode]), as Android does: it refuses an older code. The download goes to
 * cache/share (the FileProvider path), and the Android installer installs it over this app (same key). The Dev build never
 * checks: it is not a release build.
 */
object AppUpdate {
    private const val RELEASES = "https://api.github.com/repos/spizganed/mtty/releases?per_page=40"
    const val KEY_AUTO = "updateAutoCheck"
    const val KEY_CHANNEL = "updateChannel"
    private const val KEY_LAST = "updateLastCheck"
    private const val KEY_ANNOUNCED = "updateAnnounced"
    private const val INTERVAL_MS = 6 * 60 * 60 * 1000L

    /** [code]: the version code of the release ([versionCode]). [nightly]: a pre-release of the Nightly channel. */
    data class Release(val tag: String, val apkUrl: String, val notes: String, val code: Long, val nightly: Boolean) {
        val version get() = tag.removePrefix("v")
    }

    private val STABLE = Regex("""^v?(\d+)\.(\d+)\.(\d+)$""")
    private val NIGHTLY = Regex("""^v?(\d+)\.(\d+)\.(\d+)-nightly\.(\d{8})$""")
    private val DAY_ZERO: java.time.LocalDate = java.time.LocalDate.of(2026, 1, 1)

    /**
     * The version code of a version name or tag, the same number as app/build.gradle.kts gives the build:
     * (x * 10000 + y * 100 + z) * 10000 + n. n is 9999 for a stable "x.y.z" and the days from 2026-01-01 for "x.y.z-nightly.YYYYMMDD".
     * So a nightly is above the stable before it and under the stable of its own version. Null: not a version of mtty.
     */
    fun versionCode(name: String): Long? {
        STABLE.matchEntire(name.trim())?.let { m ->
            val (x, y, z) = m.destructured
            return base(x.toLong(), y.toLong(), z.toLong()) + 9999
        }
        NIGHTLY.matchEntire(name.trim())?.let { m ->
            val (x, y, z, d) = m.destructured
            val day = runCatching { java.time.LocalDate.parse(d, java.time.format.DateTimeFormatter.BASIC_ISO_DATE) }.getOrNull() ?: return null
            val n = java.time.temporal.ChronoUnit.DAYS.between(DAY_ZERO, day)
            if (n !in 0..9998) return null
            return base(x.toLong(), y.toLong(), z.toLong()) + n
        }
        return null
    }

    private fun base(x: Long, y: Long, z: Long) = (x * 10000 + y * 100 + z) * 10000

    /** The newest release of the channel in a GitHub release list: Stable reads only stable releases; Nightly reads both. */
    fun newest(list: JSONArray, nightly: Boolean = false): Release? =
        (0 until list.length()).mapNotNull { list.optJSONObject(it)?.let(::release) }.filter { nightly || !it.nightly }.maxByOrNull { it.code }

    private fun release(json: JSONObject): Release? {
        val tag = json.optString("tag_name")
        if (json.optBoolean("draft")) return null
        val nightly = NIGHTLY.matches(tag)
        // A stable release is never a pre-release; a nightly always is.
        if (!(STABLE.matches(tag) && !json.optBoolean("prerelease")) && !(nightly && json.optBoolean("prerelease"))) return null
        val code = versionCode(tag) ?: return null
        val assets = json.optJSONArray("assets") ?: return null
        val apk = (0 until assets.length()).map { assets.getJSONObject(it).optString("browser_download_url") }
            .firstOrNull { it.startsWith("https://") && it.endsWith(".apk", ignoreCase = true) } ?: return null
        return Release(tag, apk, json.optString("body").takeIf { it != "null" }.orEmpty(), code, nightly)
    }

    /** The channel that the user picked in About (Stable by default). */
    fun nightlyChannel(context: Context) = context.getSharedPreferences("mtty", Context.MODE_PRIVATE).getString(KEY_CHANNEL, "stable") == "nightly"

    /** The code of this build. */
    val installedCode: Long get() = BuildConfig.VERSION_CODE.toLong()

    /** The newest release of the channel on GitHub. Blocking: it throws on a network failure. */
    fun fetch(nightly: Boolean): Release? {
        val conn = java.net.URL(RELEASES).openConnection() as java.net.HttpURLConnection
        try {
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            // 404: the repo has no public releases (it is private or not made yet). That is no release, not a failure.
            if (conn.responseCode == 404) return null
            if (conn.responseCode !in 200..299) throw IllegalStateException("GitHub answered ${conn.responseCode}")
            return newest(JSONArray(conn.inputStream.bufferedReader().use { it.readText() }), nightly)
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
        val r = runCatching { fetch(nightlyChannel(context)) }.getOrElse { Logs.w("AppUpdate", "check failed: ${it.message}"); return@withContext null }
        val prefs = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)
        prefs.edit().putLong(KEY_LAST, System.currentTimeMillis()).apply()
        r?.takeIf { it.code > installedCode && prefs.getString(KEY_ANNOUNCED, null) != it.tag }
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
        title = { Text(if (release.nightly) "Nightly ${release.version} Is Ready" else "mtty ${release.version} Is Ready") },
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

/** The rows of About: the update channel, the switch for the start check, and a check now. */
fun GlassGroupScope.appUpdateRows() {
    row {
        val context = LocalContext.current
        val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
        var channel by remember { mutableStateOf(prefs.getString(AppUpdate.KEY_CHANNEL, "stable") ?: "stable") }
        GlassChoiceRow(
            "Update Channel", Icons.Rounded.Update, listOf("Stable", "Nightly"), if (channel == "nightly") "Nightly" else "Stable",
            detail = if (channel == "nightly") "A build of each night with new work. It can break. It offers a stable release when that is newer."
            else "Tested releases only.",
        ) {
            channel = it.lowercase()
            prefs.edit().putString(AppUpdate.KEY_CHANNEL, channel).apply()
        }
    }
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
        val context = LocalContext.current
        val ui = remember { UpdateUi() }
        val co = rememberCoroutineScope()
        var state by remember { mutableStateOf<String?>(null) }
        GlassRow("Check Now", icon = Icons.Rounded.Refresh, detail = state, trailing = { if (state == CHECKING) GlassSpinner() }) {
            if (state == CHECKING) return@GlassRow
            state = CHECKING
            co.launch {
                val nightly = AppUpdate.nightlyChannel(context)
                val r = withContext(Dispatchers.IO) { runCatching { AppUpdate.fetch(nightly) } }
                state = r.fold(
                    { rel -> checkLine(rel, nightly) ?: run { ui.release = rel; null } },
                    { "The check failed: ${it.message ?: "no answer"}. Check the network." },
                )
            }
        }
        UpdateDialog(ui)
    }
}

/** The line after Check Now, or null when [rel] is an update to offer. */
internal fun checkLine(rel: AppUpdate.Release?, nightly: Boolean, installed: Long = AppUpdate.installedCode, version: String = BuildConfig.VERSION_NAME): String? = when {
    rel != null && rel.code > installed -> null
    // A nightly build on the Stable channel: Android refuses an older version, so the next stable release comes as the update.
    rel != null && !nightly && version.contains("-nightly.") -> "This phone runs the nightly $version. Stable ${rel.version} is older, and Android cannot go back. The next stable release comes as an update."
    else -> "mtty $version is the newest version${if (nightly) " on the Nightly channel" else ""}."
}

private const val CHECKING = "Checking GitHub."
