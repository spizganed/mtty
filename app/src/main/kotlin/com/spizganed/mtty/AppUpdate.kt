package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Update
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The in-app updater: it reads the GitHub Releases of mtty, and offers a newer release once. Two channels (docs/RELEASES.md):
 * Stable reads the releases `v<x.y.z>`; Beta also reads the pre-releases `v<x.y.z>-beta.<N>` and takes the newest
 * of both. "Newer" compares version codes ([versionCode]), as Android does: it refuses an older code. The download goes to
 * cache/update (a FileProvider path), and the Android installer installs it over this app (same key). The Dev build never
 * checks: it is not a release build.
 * A release also has the dex metadata of the APK (`mtty-<v>.dm`, `mtty-<v>-api28.dm` for Android 9 to 11, from the build): the
 * install session takes it next to the APK, so Android compiles the start-up code at the install. Without it the app ran
 * interpreted until the phone compiled it while idle and charging, and its first frames took 2 to 4 times as long.
 */
object AppUpdate {
    private const val RELEASES = "https://api.github.com/repos/spizganed/mtty/releases?per_page=40"
    const val KEY_AUTO = "updateAutoCheck"
    const val KEY_CHANNEL = "updateChannel"
    private const val KEY_LAST = "updateLastCheck"
    private const val KEY_ANNOUNCED = "updateAnnounced"
    private const val INTERVAL_MS = 30 * 60 * 1000L

    /** [code]: the version code of the release ([versionCode]). [beta]: a pre-release of the Beta channel. */
    data class Release(val tag: String, val apkUrl: String, val notes: String, val code: Long, val beta: Boolean, val dmUrl: String? = null) {
        val version get() = tag.removePrefix("v")
    }

    private val STABLE = Regex("""^v?(\d+)\.(\d+)\.(\d+)$""")
    private val BETA = Regex("""^v?(\d+)\.(\d+)\.(\d+)-beta\.(\d{1,4})$""")

    /**
     * The version code of a version name or tag, the same number as app/build.gradle.kts gives the build:
     * (x * 10000 + y * 100 + z) * 10000 + n. n is 9999 for a stable "x.y.z" and N (1 to 9998) for "x.y.z-beta.N".
     * So a beta is above the stable before it and under the stable of its own version. Null: not a version of mtty.
     */
    fun versionCode(name: String): Long? {
        STABLE.matchEntire(name.trim())?.let { m ->
            val (x, y, z) = m.destructured
            return base(x.toLong(), y.toLong(), z.toLong()) + 9999
        }
        BETA.matchEntire(name.trim())?.let { m ->
            val (x, y, z, b) = m.destructured
            val n = b.toLong()
            if (n !in 1..9998) return null
            return base(x.toLong(), y.toLong(), z.toLong()) + n
        }
        return null
    }

    private fun base(x: Long, y: Long, z: Long) = (x * 10000 + y * 100 + z) * 10000

    /** The newest release of the channel in a GitHub release list: Stable reads only stable releases; Beta reads both. */
    fun newest(list: JSONArray, beta: Boolean = false): Release? =
        (0 until list.length()).mapNotNull { list.optJSONObject(it)?.let(::release) }.filter { beta || !it.beta }.maxByOrNull { it.code }

    private fun release(json: JSONObject): Release? {
        val tag = json.optString("tag_name")
        if (json.optBoolean("draft")) return null
        val beta = BETA.matches(tag)
        // A stable release is never a pre-release; a beta always is.
        if (!(STABLE.matches(tag) && !json.optBoolean("prerelease")) && !(beta && json.optBoolean("prerelease"))) return null
        val code = versionCode(tag) ?: return null
        val assets = json.optJSONArray("assets") ?: return null
        val urls = (0 until assets.length()).map { assets.getJSONObject(it).optString("browser_download_url") }.filter { it.startsWith("https://") }
        val apk = urls.firstOrNull { it.endsWith(".apk", ignoreCase = true) } ?: return null
        return Release(tag, apk, json.optString("body").takeIf { it != "null" }.orEmpty(), code, beta, dmFor(urls, android.os.Build.VERSION.SDK_INT))
    }

    /** The dex metadata of [urls] for Android [sdk]: `-api28.dm` for Android 9 to 11 (API 28 to 30), the plain `.dm` from 12 on. */
    fun dmFor(urls: List<String>, sdk: Int): String? {
        val dms = urls.filter { it.endsWith(".dm", ignoreCase = true) }
        return if (sdk < 31) dms.firstOrNull { it.endsWith("-api28.dm", ignoreCase = true) } else dms.firstOrNull { !it.endsWith("-api28.dm", ignoreCase = true) }
    }

    /** The channel that the user picked in Settings, Updates (Stable by default). "nightly", the old pre-release channel, counts as Beta. */
    fun betaChannel(context: Context) = context.getSharedPreferences("mtty", Context.MODE_PRIVATE).getString(KEY_CHANNEL, "stable") != "stable"

    /** The code of this build. */
    val installedCode: Long get() = BuildConfig.VERSION_CODE.toLong()

    /** The newest release of the channel on GitHub. Blocking: it throws on a network failure. */
    fun fetch(beta: Boolean): Release? {
        val conn = java.net.URL(RELEASES).openConnection() as java.net.HttpURLConnection
        try {
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            // 404: the repo has no public releases (it is private or not made yet). That is no release, not a failure.
            if (conn.responseCode == 404) return null
            if (conn.responseCode !in 200..299) throw IllegalStateException("GitHub answered ${conn.responseCode}")
            return newest(JSONArray(conn.inputStream.bufferedReader().use { it.readText() }), beta)
        } finally {
            conn.disconnect()
        }
    }

    /** True when the update check may run now: a release build, the switch on, the last check older than 30 min. */
    fun due(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        if (devApp) return false
        val prefs = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_AUTO, true) && now - prefs.getLong(KEY_LAST, 0L) >= INTERVAL_MS
    }

    /** The check of the app start: a newer release that was not offered before, or null. It never throws. */
    suspend fun startCheck(context: Context): Release? = withContext(Dispatchers.IO) {
        if (!due(context)) return@withContext null
        val r = runCatching { fetch(betaChannel(context)) }.getOrElse { Logs.w("AppUpdate", "check failed: ${it.message}"); return@withContext null }
        val prefs = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)
        prefs.edit().putLong(KEY_LAST, System.currentTimeMillis()).apply()
        r?.takeIf { it.code > installedCode && prefs.getString(KEY_ANNOUNCED, null) != it.tag }
    }

    /** The user answered the offer of [release], or its installer has it: the start check does not offer it again. */
    fun announced(context: Context, release: Release) =
        context.getSharedPreferences("mtty", Context.MODE_PRIVATE).edit().putString(KEY_ANNOUNCED, release.tag).apply()

    /** The installer screen that waits until the app is on screen again. */
    @Volatile internal var waiting: Intent? = null

    /** Opens the installer screen [confirm]. Android blocks that from the background: then a notification has it, and [waiting] for the return of the user. */
    internal fun confirm(context: Context, confirm: Intent) {
        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if ((context.applicationContext as App).onScreen > 0) { waiting = null; context.startActivity(confirm) }
        else { waiting = confirm; Notify.updateReady(context, confirm) }
    }

    /** The APK of a release and its dex metadata (null: the release has none, or its download failed). */
    class Download(val apk: File, val dm: File?)

    /** Downloads [release] into cache/update and reports 0 to 100 (-1: size unknown). Blocking. The dex metadata is optional. */
    fun download(context: Context, release: Release, onProgress: (Int) -> Unit): Download {
        // The files of earlier updates go.
        val dir = File(context.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val apk = fetchFile(release.apkUrl, File(dir, "mtty-${release.version}.apk"), onProgress)
        val dm = release.dmUrl?.let { url ->
            runCatching { fetchFile(url, File(dir, "mtty-${release.version}.dm")) {} }.onFailure { Logs.w("AppUpdate", "no dex metadata: ${it.message}") }.getOrNull()
        }
        return Download(apk, dm)
    }

    private fun fetchFile(url: String, out: File, onProgress: (Int) -> Unit): File {
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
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

    /**
     * Installs [d] over this app in an install session: the APK as base.apk and the dex metadata as base.dm. Android asks the user
     * to confirm ([InstallResultReceiver]). If the session cannot start, the Android installer opens the APK alone. Android asks
     * once for the right to install apps from mtty.
     */
    fun install(context: Context, d: Download) {
        runCatching { installSession(context, d.apk, d.dm) }.onFailure {
            Logs.w("AppUpdate", "install session failed: ${it.message}")
            installView(context, d.apk)
        }
    }

    internal fun installSession(context: Context, apk: File, dm: File?) {
        val installer = context.packageManager.packageInstaller
        val params = android.content.pm.PackageInstaller.SessionParams(android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply { setAppPackageName(context.packageName) }
        val id = installer.createSession(params)
        try { installer.openSession(id).use { s ->
            fun put(name: String, f: File) = s.openWrite(name, 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            put("base.apk", apk)
            dm?.let { put("base.dm", it) }
            val result = Intent(context, InstallResultReceiver::class.java).setPackage(context.packageName).putExtra(InstallResultReceiver.EXTRA_APK, apk.path)
            // Mutable: the installer adds the status and the confirm intent to it.
            val pending = android.app.PendingIntent.getBroadcast(context, id, result, android.app.PendingIntent.FLAG_MUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            s.commit(pending.intentSender)
        } } catch (e: Exception) {
            // A session that is only closed stays on the phone with its copy of the APK.
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    /** Opens the Android installer for [apk] alone. */
    internal fun installView(context: Context, apk: File) {
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.share", apk)
        confirm(context, Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
}

/** The state of the update dialog: the release on offer, and the download (null: not started; -1: size unknown). */
private class UpdateUi {
    var release by mutableStateOf<AppUpdate.Release?>(null)
    var progress by mutableStateOf<Int?>(null)
    var error by mutableStateOf<String?>(null)
}

/** One for the process: a download goes on when Android makes the activity again. [AppUpdateOnStart] draws its dialog. */
private val updateUi = UpdateUi()

/** The update check when the app comes to the front, and its dialog: "mtty 1.2.0 Is Ready", the notes, Download or Not Now. */
@Composable
fun AppUpdateOnStart() {
    val context = LocalContext.current
    val ui = updateUi
    val scope = rememberCoroutineScope()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START) {
                AppUpdate.waiting?.let { AppUpdate.confirm(context, it) }
                if (ui.release == null) scope.launch { AppUpdate.startCheck(context.applicationContext)?.let { if (ui.release == null) ui.release = it } }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    UpdateDialog(ui)
}

/** The dialog for [ui]: the offer, then the download with its progress, then the installer. */
@Composable
private fun UpdateDialog(ui: UpdateUi) {
    val release = ui.release ?: return
    val context = LocalContext.current.applicationContext
    val scope = (context as App).scope // not of the activity: the download outlives it
    val close = { AppUpdate.announced(context, release); ui.release = null; ui.progress = null; ui.error = null }
    val downloading = ui.progress != null && ui.error == null
    AlertDialog(
        onDismissRequest = { if (!downloading) close() },
        title = { Text(if (release.beta) "Beta ${release.version} Ready" else "mtty ${release.version} Ready") },
        text = {
            Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                val line = when {
                    ui.error != null -> "The download failed: ${ui.error}. Try again later."
                    ui.progress == -1 -> "Downloading…"
                    ui.progress != null -> "Downloading: ${ui.progress}%"
                    else -> "This phone has ${BuildConfig.VERSION_NAME}. Your chats and the Linux system stay."
                }
                if (downloading) {
                    androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                        DownloadArrowMark(20.dp, uiPaletteOf().accent)
                        Text(line)
                    }
                } else {
                    Text(line)
                }
                if (ui.progress == null && release.notes.isNotBlank()) Text(release.notes.take(1500), Modifier.heightIn(min = 0.dp))
            }
        },
        confirmButton = {
            if (!downloading) UiAlertButton(if (ui.error != null) "Try Again" else "Download", main = true) {
                ui.error = null
                ui.progress = 0
                scope.launch {
                    val apk = withContext(Dispatchers.IO) {
                        runCatching { AppUpdate.download(context, release) { p -> scope.launch { ui.progress = p } } }
                    }
                    // The install session copies the files: off the main thread.
                    apk.onSuccess { d -> withContext(Dispatchers.IO) { AppUpdate.install(context, d) }; close() }
                        .onFailure { ui.error = it.message ?: "no answer" }
                }
            }
        },
        dismissButton = { if (!downloading) UiAlertButton("Not Now", onClick = close) },
    )
}

/** Settings, Updates: the version, a check now, the switch and the channel, and the notes of the newest release. */
@Composable
internal fun UpdatesPage() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var beta by remember { mutableStateOf(AppUpdate.betaChannel(context)) }
    var auto by remember { mutableStateOf(prefs.getBoolean(AppUpdate.KEY_AUTO, true)) }
    var newest by remember { mutableStateOf<AppUpdate.Release?>(null) }
    var line by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf<List<String>?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    /** [quiet]: nobody asked, so a failure says nothing. */
    fun check(quiet: Boolean = false) {
        job?.cancel()
        line = null; failed = null
        job = scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { AppUpdate.fetch(beta) } }
            r.onSuccess { newest = it; line = checkLine(it, beta) }
                .onFailure { if (!quiet) failed = it.stackTraceToString().trimEnd().lines() }
            job = null
        }
    }
    LaunchedEffect(Unit) { if (auto && !devApp) check(quiet = true) }
    val newer = newest?.takeIf { it.code > AppUpdate.installedCode }
    UiGroup {
        row { UiRow("Version", value = BuildConfig.VERSION_NAME) }
        newer?.let { r -> row { UiActionRow("Download ${r.version}", icon = Icons.Rounded.Download) { updateUi.release = r } } }
        row {
            val log = failed
            if (log != null) UiFailedRow("Update Check", log, "Check the network.", "Check Again") { check() }
            else UiRow("Check Now", icon = Icons.Rounded.Refresh, detail = if (job != null) "Checking GitHub…" else line, trailing = { if (job != null) UiSpinner() }) { if (job == null) check() }
        }
    }
    UiGroup {
        row {
            UiToggleRow("Check for Updates", "Asks GitHub when the app opens. Nothing else is sent.", auto, icon = Icons.Rounded.Update) {
                auto = it
                prefs.edit().putBoolean(AppUpdate.KEY_AUTO, it).apply()
            }
        }
        row {
            UiChoiceRow(
                "Update Channel", UiIcons.Branch, listOf("Stable", "Beta"), if (beta) "Beta" else "Stable",
                detail = if (beta) "The newest work, before it is tested. It can break." else null,
            ) {
                val now = it == "Beta"
                if (now == beta) return@UiChoiceRow
                beta = now
                prefs.edit().putString(AppUpdate.KEY_CHANNEL, if (beta) "beta" else "stable").apply()
                newest = null
                check()
            }
        }
    }
    newest?.takeIf { it.notes.isNotBlank() }?.let { r ->
        UiGroup(header = "New in ${r.version}") { row { Box(Modifier.padding(UiTokens.margin)) { MarkdownDocument(r.notes) } } }
    }
    UiGroup { row { UiRow("All Releases", icon = Icons.Rounded.NewReleases, chevron = true) { openLink(context, "https://github.com/spizganed/mtty/releases") } } }
}

/** The line after Check Now, or null when [rel] is an update to offer. */
internal fun checkLine(rel: AppUpdate.Release?, beta: Boolean, installed: Long = AppUpdate.installedCode, version: String = BuildConfig.VERSION_NAME): String? = when {
    rel != null && rel.code > installed -> null
    // A beta build on the Stable channel: Android refuses an older version, so the next stable release comes as the update.
    rel != null && !beta && version.contains("-beta.") -> "This phone runs the beta $version. Stable ${rel.version} is older, and Android cannot go back. The next stable release comes as an update."
    else -> "mtty $version is the newest version${if (beta) " on the Beta channel" else ""}."
}

/**
 * The answer of an install session ([AppUpdate.installSession]). Android first asks the user to confirm: this opens its screen.
 * A failure opens the Android installer with the APK alone, so the update still goes on.
 */
class InstallResultReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, android.content.pm.PackageInstaller.STATUS_FAILURE)
        when (status) {
            android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = (if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)) ?: return
                AppUpdate.confirm(context, confirm)
            }
            // The user said no: nothing more.
            android.content.pm.PackageInstaller.STATUS_SUCCESS, android.content.pm.PackageInstaller.STATUS_FAILURE_ABORTED -> AppUpdate.waiting = null
            else -> {
                Logs.w("AppUpdate", "install failed ($status): ${intent.getStringExtra(android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                intent.getStringExtra(EXTRA_APK)?.let { File(it) }?.takeIf { it.isFile }?.let { AppUpdate.installView(context, it) }
            }
        }
    }

    companion object { const val EXTRA_APK = "apk" }
}
