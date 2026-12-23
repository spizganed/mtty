package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One log entry: a line of a log file, with the indented lines that follow it (a stack). [at] is an ISO time, or "" when the file has none. */
internal data class LogEntry(val at: String, val level: Char, val source: String, val file: String, val text: String, val seq: Int)

/** The log files the screen reads, in the filter order: the name on the pill, and the file of the app's `files/logs`. */
private val LOG_FILES = listOf("App" to "app.log", "mttyd" to "mttyd.log", "fastroot" to "fastroot.log")
private const val ERRORS = "Errors"
private const val LEVEL_ALL = "All"
private val LEVELS = listOf(LEVEL_ALL, "Error", "Warn", "Info")
/** The newest entries kept for each file: the screen must stay light. */
private const val PER_FILE = 400
private const val TAIL_BYTES = 300_000L

private val LINE = Regex("""^(\d{4}-\d\d-\d\dT\S+)\s+([EWI])\s+([^\s:]+):\s?(.*)$""")
private val ERROR_LINE = Regex("""^(\d{4}-\d\d-\d\dT\S+)\s+(.*)$""")

/** The entries of the text of one log file, oldest first. Pure, for tests. [errorsFile] true: every line is an error (`errors.log` of mttyd). */
internal fun parseLog(text: String, file: String, errorsFile: Boolean = false): List<LogEntry> {
    val out = mutableListOf<LogEntry>()
    var last = ""
    for (raw in text.lineSequence()) {
        if (raw.isBlank()) continue
        val m = LINE.matchEntire(raw)
        val e = ERROR_LINE.matchEntire(raw)
        when {
            // An indented line belongs to the entry above it (a stack trace).
            raw[0].isWhitespace() && out.isNotEmpty() -> out[out.lastIndex] = out.last().let { it.copy(text = it.text + "\n" + raw.trimEnd()) }
            m != null && !errorsFile -> { last = m.groupValues[1]; out += LogEntry(last, m.groupValues[2][0], m.groupValues[3], file, m.groupValues[4], out.size) }
            e != null -> { last = e.groupValues[1]; out += LogEntry(last, 'E', file, file, e.groupValues[2], out.size) }
            else -> out += LogEntry(last, if (errorsFile) 'E' else 'I', file, file, raw.trimEnd(), out.size)
        }
    }
    return out.takeLast(PER_FILE)
}

private fun tailOf(f: File): String {
    if (!f.isFile) return ""
    val n = f.length()
    if (n <= TAIL_BYTES) return f.readText()
    f.inputStream().use { it.skip(n - TAIL_BYTES); return String(it.readBytes()).substringAfter('\n') }
}

/** Every entry of the app logs and the errors of mttyd, newest first. */
private fun loadLogs(context: android.content.Context, errors: File?): List<LogEntry> {
    val all = mutableListOf<LogEntry>()
    for ((name, file) in LOG_FILES) {
        val text = tailOf(Logs.file(context, "$file.1")).let { old -> if (old.isEmpty()) "" else old + "\n" } + tailOf(Logs.file(context, file))
        all += parseLog(Logs.redact(text), name)
    }
    errors?.let { all += parseLog(Logs.redact(tailOf(it)), ERRORS, errorsFile = true) }
    return all.sortedWith(compareByDescending<LogEntry> { it.at }.thenByDescending { it.seq })
}

private val TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
private fun timeOf(at: String) = runCatching { TIME.format(Instant.parse(at)) }.getOrDefault(at.take(19))

private fun entryText(e: LogEntry) = "${e.at} ${e.level} ${e.source}: ${e.text}".trim()

/**
 * The logs of the app and of mttyd on one screen (Settings, Logs): level and source pills, a search field and one
 * card for each entry in monospace. The bar copies every shown entry, shares the bundle for a bug report and clears the logs.
 */
@Composable
internal fun LogsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val p = uiPaletteOf()
    val distro = app.userland.installed.collectAsState().value
    val errorsFile = remember(distro) { distro?.let { File(app.userland.root(it), "root/.config/mtty/errors.log") } }
    var entries by remember { mutableStateOf<List<LogEntry>?>(null) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(reload, errorsFile) { entries = withContext(Dispatchers.IO) { loadLogs(context, errorsFile) } }
    var level by rememberSaveable { mutableStateOf(LEVEL_ALL) }
    var source by rememberSaveable { mutableStateOf(LEVEL_ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var clearing by remember { mutableStateOf(false) }
    val sources = remember(entries) { listOf(LEVEL_ALL) + (LOG_FILES.map { it.first } + ERRORS).filter { s -> entries?.any { it.file == s } == true } }
    val shown = remember(entries, level, source, query) {
        entries.orEmpty().filter { e ->
            (level == LEVEL_ALL || e.level == level[0]) && (source == LEVEL_ALL || e.file == source) &&
                (query.isBlank() || e.text.contains(query.trim(), ignoreCase = true) || e.source.contains(query.trim(), ignoreCase = true))
        }
    }
    if (clearing) AlertDialog(
        onDismissRequest = { clearing = false },
        title = { Text("Clear Logs?") },
        text = { Text("This deletes the log files of the app, mttyd and fastroot.") },
        confirmButton = {
            UiAlertButton("Clear", destructive = true) {
                clearing = false
                // Cut to nothing, not deleted: mttyd holds mttyd.log open, and its lines go nowhere after a delete.
                for ((_, f) in LOG_FILES) { Logs.file(context, f).takeIf { it.exists() }?.writeText(""); Logs.file(context, "$f.1").delete() }
                errorsFile?.takeIf { it.exists() }?.writeText("")
                reload++
            }
        },
        dismissButton = { UiAlertButton("Cancel") { clearing = false } },
    )
    UiFrame(
        "Logs", subtitle = entries?.let { "${shown.size} of ${it.size}" }, onBack = onBack,
        actions = {
            UiIconButton(Icons.Rounded.ContentCopy, "Copy all", {
                val text = shown.joinToString("\n") { entryText(it) }
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("mtty logs", text))
            })
            UiIconButton(Icons.Rounded.Share, "Share logs", { Logs.share(context, distro?.label, errorsFile) })
            UiIconButton(Icons.Rounded.Delete, "Clear", { clearing = true }, tint = MaterialTheme.colorScheme.error)
        },
    ) {
        Column(Modifier.padding(horizontal = UiTokens.margin), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
            UiField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search logs") }, singleLine = true, leadingIcon = { androidx.compose.material3.Icon(Icons.Rounded.Search, null, tint = p.secondary) })
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                LEVELS.forEach { UiChip(it, level == it, null, null) { level = it } }
            }
            if (sources.size > 2) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                sources.forEach { UiChip(it, source == it, null, null) { source = it } }
            }
        }
        when {
            entries == null -> Column(Modifier.fillMaxSize().padding(UiTokens.margin), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) { UiSpinner() }
            shown.isEmpty() -> Text(
                if (entries.orEmpty().isEmpty()) "No log lines yet." else "No line matches. Change the filter or the search.",
                Modifier.padding(UiTokens.margin), style = UiTokens.footnote, color = p.secondary,
            )
            else -> LazyColumn(
                Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(UiTokens.margin), verticalArrangement = Arrangement.spacedBy(UiTokens.gap),
            ) { items(shown, key = { "${it.file}:${it.seq}" }) { LogCard(it) } }
        }
    }
}

/** One entry: the level, the source and the time on a line, then the text in monospace (selectable). */
@Composable
private fun LogCard(e: LogEntry) {
    val p = uiPaletteOf()
    val tone = when (e.level) { 'E' -> PillTone.Bad; 'W' -> PillTone.Act; else -> PillTone.Neutral }
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(UiTokens.fieldRadius)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(p.group, shape).border(BorderStroke(UiTokens.hairline, p.label.copy(alpha = 0.10f)), shape).padding(UiTokens.margin),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(UiTokens.gap), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            UiPill(when (e.level) { 'E' -> "Error"; 'W' -> "Warn"; else -> "Info" }, tone)
            Text(e.source, Modifier.weight(1f), style = UiTokens.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (e.at.isNotEmpty()) Text(timeOf(e.at), style = UiTokens.caption1.copy(fontFeatureSettings = "tnum"), color = p.secondary)
        }
        SelectionContainer {
            Text(e.text, style = UiTokens.caption1.copy(fontFamily = FontFamily.Monospace), color = p.label)
        }
    }
}
