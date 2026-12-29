package com.spizganed.mtty.platform
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*

import android.content.Context
import android.content.Intent
import android.os.Build
import java.io.File
import java.time.Instant

/**
 * The logs of the app (docs/LOGS.md). Each part writes its own file in `files/logs`: `app.log` (this object), `mttyd.log`
 * (the output of mttyd, see Userland) and `sidepod.log` (POD_LOG). The folder is outside the Linux system, so the logs
 * stay when the system is broken. One line: "<UTC time> <E|W|I> <part>: <text>". A file over [MAX] bytes becomes
 * `<name>.1` (one old copy) at the next line of `app.log` or app start.
 */
internal object Logs {
    const val MAX = 1_000_000L

    /** The tail of each file in a shared bundle: a share must stay small enough for a mail or an issue. */
    private const val BUNDLE_TAIL = 200_000

    @Volatile private var dir: File? = null

    /** Call once, early in [App.onCreate]. */
    fun init(context: Context) {
        val d = File(context.filesDir, "logs").apply { mkdirs() }
        dir = d
        // The name up to 3.9.0. The old text goes on in the new file.
        for (end in listOf("", ".1")) { val old = File(d, "fastroot.log$end"); val new = File(d, "sidepod.log$end"); if (old.exists() && (new.exists() || !old.renameTo(new))) old.delete() }
        for (name in listOf("app.log", "mttyd.log", "sidepod.log")) rotate(File(d, name))
    }

    fun file(context: Context, name: String) = File(File(context.filesDir, "logs").apply { mkdirs() }, name)

    private fun rotate(f: File) { if (f.length() > MAX) f.renameTo(File(f.path + ".1")) }

    /** As [rotate], for a file that a running program appends to: it keeps the file open, so the file is emptied and not moved. */
    internal fun empty(f: File) {
        if (f.length() <= MAX) return
        f.copyTo(File(f.path + ".1"), overwrite = true)
        java.io.FileOutputStream(f).close()
    }

    /** One log line. Pure, for tests. A throwable adds its stack, each line indented. */
    internal fun line(level: Char, part: String, text: String, t: Throwable?, at: Long): String = buildString {
        append(Instant.ofEpochMilli(at)).append(' ').append(level).append(' ').append(part).append(": ")
        append(text.replace('\n', ' '))
        if (t != null) {
            append(": ").append(t.toString().replace('\n', ' '))
            t.stackTrace.take(12).forEach { append("\n    at ").append(it) }
            t.cause?.let { append("\n    caused by ").append(it.toString().replace('\n', ' ')) }
        }
        append('\n')
    }

    @Synchronized private fun write(level: Char, part: String, text: String, t: Throwable?) {
        val prio = when (level) { 'E' -> android.util.Log.ERROR; 'W' -> android.util.Log.WARN; else -> android.util.Log.INFO }
        android.util.Log.println(prio, part, if (t != null) "$text\n${t.stackTraceToString()}" else text)
        val f = File(dir ?: return, "app.log")
        runCatching { for (name in listOf("mttyd.log", "sidepod.log")) empty(File(f.parentFile, name)) }
        runCatching { rotate(f); f.appendText(line(level, part, text, t, System.currentTimeMillis())) }
    }

    fun e(part: String, text: String, t: Throwable? = null) = write('E', part, text, t)

    /**
     * Runs [block] and gives its value. A failure gives null and writes a warning line: "[what] failed". Use it for a step that
     * can fail with no harm to the caller. A probe (a port check, a parse with a fallback) and a `close()` need no log line.
     */
    inline fun <T> tryLog(part: String, what: String, block: () -> T): T? =
        runCatching(block).onFailure { w(part, "$what failed", it) }.getOrNull()
    fun w(part: String, text: String, t: Throwable? = null) = write('W', part, text, t)
    fun i(part: String, text: String) = write('I', part, text, null)

    /** Keys and tokens that a log line can hold. [redact] puts "[removed]" in their place. */
    private val SECRETS = listOf(
        Regex("""sk-[A-Za-z0-9_-]{16,}"""), // Anthropic and OpenAI keys
        Regex("""\b(?:ghp|gho|ghu|ghs|ghr|github_pat)_[A-Za-z0-9_]{20,}"""),
        Regex("""\bglpat-[A-Za-z0-9_-]{20,}"""),
        Regex("""\bxox[abpr]-[A-Za-z0-9-]{10,}"""),
        Regex("""\bAIza[A-Za-z0-9_-]{30,}"""),
        Regex("""\btskey-[A-Za-z0-9-]{10,}"""),
        Regex("""\b(?:hf|npm)_[A-Za-z0-9]{20,}"""), // Hugging Face and npm tokens
        Regex("""\b(?:AKIA|ASIA)[A-Z0-9]{16}\b"""), // AWS key ids
        Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}"""), // a JWT
        Regex("""(?s)-----BEGIN [A-Z ]*PRIVATE KEY-----.*?(?:-----END [A-Z ]*PRIVATE KEY-----|$)"""),
        Regex("""(?i)(://[^/\s:@]+:)[^/\s@]{3,}(?=@)"""), // a password in a link: https://user:password@host
        Regex("""(?i)(bearer\s+)[A-Za-z0-9._~+/=-]{12,}"""),
        Regex("""(?i)((?:token|password|passphrase|secret|api[_-]?key)["']?\s*[:=]\s*["']?)(?!(?:true|false|null)\b)[^\s"',;]{6,}"""),
    )

    /** [text] with keys and tokens removed. Pure, for tests. */
    internal fun redact(text: String): String = SECRETS.fold(text) { acc, r ->
        r.replace(acc) { m -> if (m.groupValues.size > 1 && m.groupValues[1].isNotEmpty()) m.groupValues[1] + "[removed]" else "[removed]" }
    }

    private fun tail(f: File): String {
        if (!f.isFile) return ""
        val n = f.length()
        if (n <= BUNDLE_TAIL) return f.readText()
        f.inputStream().use { s ->
            s.skip(n - BUNDLE_TAIL)
            return "[first ${n - BUNDLE_TAIL} bytes cut]\n" + String(s.readBytes())
        }
    }

    /**
     * Writes one text file with the facts of the app and the phone and the tail of each log, keys and tokens removed, and
     * opens the share sheet. [systemErrors] is `errors.log` of mttyd (in the Linux system), or null.
     */
    fun share(context: Context, distro: String?, systemErrors: File?) {
        val d = File(context.filesDir, "logs")
        val text = buildString {
            appendLine("mtty logs, ${Instant.now()}")
            appendLine("App: ${context.packageName} ${com.spizganed.mtty.buildName} ${BuildConfig.BUILD_TYPE}")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Ubuntu: ${distro ?: "none"}")
            val parts = listOf("app.log", "mttyd.log", "sidepod.log").flatMap { listOf(File(d, "$it.1"), File(d, it)) } +
                listOfNotNull(systemErrors) + Crashes.reports(context).take(3)
            for (f in parts) {
                val body = tail(f)
                if (body.isBlank()) continue
                appendLine().appendLine("===== ${f.name} =====").append(body)
                if (!body.endsWith('\n')) appendLine()
            }
        }
        val dir = File(context.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, "mtty-logs.txt").apply { writeText(redact(text)) }
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.share", out)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "mtty logs").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share logs").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
}

/** Reads and drops everything, so that the program behind the pipe never waits for a reader. (`nullOutputStream` needs Android 13.) */
internal fun java.io.InputStream.drain() { val b = ByteArray(8192); while (read(b) >= 0) Unit }
