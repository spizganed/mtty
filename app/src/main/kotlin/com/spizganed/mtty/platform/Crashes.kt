package com.spizganed.mtty.platform
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*

import androidx.compose.ui.Modifier
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import java.io.File
import kotlin.system.exitProcess

/**
 * The crashes of the app. An uncaught exception on any thread writes a report to `files/crashes/`, then the app stops as
 * before. At the next start [CrashDialog] shows the newest report that was not shown yet: copy it or share it.
 */
internal object Crashes {
    /** The reports kept on the phone. An older one goes when a new one comes. */
    private const val KEEP = 10

    /** A report is cut to this size: a share intent must stay well under the binder limit. */
    private const val MAX_CHARS = 48_000

    private const val PREFIX = "crash-"
    private const val NEW = ".txt"
    private const val SEEN = ".seen.txt"

    fun dir(context: Context) = File(context.filesDir, "crashes")

    /** Call once, first in [App.onCreate]. The handler before (Android's) still runs: it ends the process. */
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            // A failed write must not hide the crash itself.
            runCatching { write(app, thread.name, e) }
            runCatching { Logs.e("Crash", "uncaught on ${thread.name}", e) }
            if (previous != null) previous.uncaughtException(thread, e)
            else { android.os.Process.killProcess(android.os.Process.myPid()); exitProcess(10) }
        }
    }

    /** The text of a report. Pure, for tests. */
    internal fun report(thread: String, e: Throwable, app: String, version: String, android: String, at: Long): String = buildString {
        appendLine("mtty crash report")
        appendLine("Time: ${java.time.Instant.ofEpochMilli(at)}")
        appendLine("App: $app $version")
        appendLine("Android: $android")
        appendLine("Thread: $thread")
        appendLine()
        append(e.stackTraceToString())
    }.take(MAX_CHARS)

    private fun write(context: Context, thread: String, e: Throwable) {
        val dir = dir(context).apply { mkdirs() }
        val now = System.currentTimeMillis()
        val android = "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}"
        val version = "${BuildConfig.VERSION_NAME} ${BuildConfig.BUILD_TYPE}"
        File(dir, "$PREFIX$now$NEW").writeText(report(thread, e, context.packageName, version, android, now))
        reports(context).drop(KEEP).forEach { it.delete() }
    }

    /** All reports, newest first. */
    fun reports(context: Context): List<File> =
        dir(context).listFiles { f -> f.name.startsWith(PREFIX) }?.sortedByDescending { it.lastModified() }.orEmpty()

    /** The newest report that the dialog has not shown yet, or null. */
    fun unseen(context: Context): File? = reports(context).firstOrNull { it.name.endsWith(NEW) && !it.name.endsWith(SEEN) }

    /** Marks every report as shown: the dialog shows one crash once. */
    fun markSeen(context: Context) {
        reports(context).filter { !it.name.endsWith(SEEN) }.forEach { it.renameTo(File(it.parentFile, it.name.removeSuffix(NEW) + SEEN)) }
    }
}

/** "mtty stopped": the newest crash report of the last run, once. Copy and Share give the whole report. */
@Composable
internal fun CrashDialog() {
    val context = LocalContext.current
    var file by remember { mutableStateOf(Crashes.unseen(context)) }
    val f = file ?: return
    // Shared and copied text goes without keys and tokens, as the logs do.
    val text = remember(f) { runCatching { Logs.redact(f.readText()) }.getOrDefault("The report could not be read.") }
    // The cause: the first line of the stack trace (the exception and its message).
    val cause = remember(text) { text.substringAfter("\n\n", text).lineSequence().firstOrNull().orEmpty() }
    fun close() { Crashes.markSeen(context); file = null }
    AlertDialog(
        onDismissRequest = { close() },
        title = { Text("mtty stopped") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                Text("An error stopped the app. The report stays on this phone. Share it to report the bug.")
                Text(cause, style = UiTokens.caption1, fontFamily = FontFamily.Monospace, maxLines = 4)
            }
        },
        confirmButton = {
            UiAlertButton("Share", main = true) {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "mtty crash report").putExtra(Intent.EXTRA_TEXT, text)
                context.startActivity(Intent.createChooser(send, null))
                close()
            }
        },
        dismissButton = {
            Row {
                Box(Modifier.weight(1f)) {
                    UiAlertButton("Copy") {
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("mtty crash report", text))
                        close()
                    }
                }
                Box(Modifier.weight(1f)) { UiAlertButton("Close") { close() } }
            }
        },
    )
}
