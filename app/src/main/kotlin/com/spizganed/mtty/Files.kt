package com.spizganed.mtty

import androidx.compose.material.icons.rounded.ContentCopy
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.ClipData
import android.content.ClipboardManager
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.automirrored.rounded.NoteAdd
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** "412 lines". A file that was cut at the size limit shows "412+ lines". */
internal fun lineCount(f: FileView): String {
    val n = if (f.text.isEmpty()) 0 else f.text.count { it == '\n' } + if (f.text.endsWith("\n")) 0 else 1
    return "$n${if (f.truncated) "+" else ""} ${if (n == 1) "line" else "lines"}"
}

/** The preference with the recent files of the Files screen, one path a line. */
private const val RECENT_FILES = "files_recent"

/** The projects folder inside the Linux system. */
internal const val PROJECTS_ROOT = "projects"

internal fun sizeText(bytes: Long) = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "${bytes / (1024 * 1024)} MB"
}

/**
 * The Files screen: the folders of the Linux system, then a text viewer for a file.
 * It starts in the folder of the open session, or in the home folder.
 */
@Composable
fun FilesScreen(mttyd: Mttyd, start: String?, openFile: String? = null, openLine: Int? = null, fromLink: Boolean = false, startTab: Int = 0, active: Boolean = true, menu: (() -> Unit)? = null, onBack: () -> Unit) {
    var tab by remember { mutableStateOf(startTab) } // 0 Files (Projects or the whole Linux system), 1 Space
    val listing by mttyd.files.dir.collectAsState()
    val file by mttyd.files.file.collectAsState()
    var viewing by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    // The text search keeps its text and case while a hit is open.
    var searchQuery by remember { mutableStateOf("") }
    var searchCase by remember { mutableStateOf(false) }
    // The line to open the next file at: a link "file:42" or a search hit.
    var jump by remember { mutableStateOf(openFile?.let { f -> openLine?.let { f to it } }) }
    // Two tabs: the projects folder, and the whole Linux system. The screen opens on the tab that holds the start folder.
    var system by remember { mutableStateOf(start != null && !start.contains("/projects")) }
    LaunchedEffect(Unit) {
        val folder = start?.takeIf { it.isNotBlank() } ?: PROJECTS_ROOT
        mttyd.files.list(folder)
        if (openFile != null) {
            mttyd.files.file.value = null
            viewing = true
            mttyd.send("cat", "path" to openFile)
        }
    }

    val open = file?.takeIf { viewing }
    // The Projects tab stops at the projects folder: Up and Back do not leave it. The System tab goes up to /.
    val atProjectsRoot = listing?.path?.trimEnd('/')?.let { !it.contains("/projects/") } == true
    val up = listing?.parent?.takeUnless { !system && atProjectsRoot }

    // Import, export, delete and new file work on the files of the Linux system in the app's storage.
    val context = LocalContext.current
    val userland = remember { (context.applicationContext as App).userland }
    val distro = userland.installed.collectAsState().value
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var newFile by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<FileEntry?>(null) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf<FileEntry?>(null) }
    var incoming by remember { mutableStateOf<List<Uri>>(emptyList()) }
    fun hostOf(path: String) = FilesOps.host(userland.root(distro!!), path)
    fun refresh() = listing?.let { mttyd.files.list(it.path) }
    fun work(label: String, job: () -> Unit) {
        busy = true; message = label
        scope.launch {
            try {
                withContext(Dispatchers.IO) { job() }
                message = null
            } catch (e: Exception) {
                message = e.message ?: e.toString()
            } finally {
                busy = false
                refresh()
            }
        }
    }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { incoming = it }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val e = exporting ?: return@rememberLauncherForActivityResult
        val dir = listing ?: return@rememberLauncherForActivityResult
        if (uri != null) work("Exporting ${e.name}…") {
            context.contentResolver.openOutputStream(uri)!!.use { FilesOps.export(hostOf(dir.path.trimEnd('/') + "/" + e.name), it) }
        }
        exporting = null
    }
    BackHandler(enabled = active) { // Glass keeps Storage as a tab: only the tab in view takes Back
        when {
            // Opened from a path in a chat: Back returns to the chat at once.
            fromLink -> onBack()
            viewing -> viewing = false
            searching -> searching = false
            up != null -> mttyd.files.list(up)
            else -> onBack()
        }
    }

    if (distro != null) listing?.let { FileDialogs(it, ::hostOf, context, newFile, { newFile = it }, deleting, { deleting = it }, incoming, { incoming = it }, ::work) }
    // The recent files: the last 10 that opened, newest first.
    val prefs = remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
    var recent by remember { mutableStateOf(prefs.getString(RECENT_FILES, "").orEmpty().split('\n').filter { it.isNotBlank() }) }
    fun showFile(path: String, line: Int? = null) {
        jump = line?.let { path to it }
        recent = (listOf(path) + recent.filter { it != path }).take(10)
        prefs.edit().putString(RECENT_FILES, recent.joinToString("\n")).apply()
        mttyd.files.file.value = null; viewing = true; mttyd.send("cat", "path" to path)
    }
    GlassStorage(
        tab, { tab = it }, mttyd, listing, system, { sys -> system = sys; mttyd.send("ls", "path" to if (sys) "/" else PROJECTS_ROOT) },
        open, onOpen = { e ->
            val path = listing!!.path.trimEnd('/') + "/" + e.name
            if (e.dir) mttyd.files.list(path) else showFile(path)
        },
        busy, message, canEdit = distro != null, onNewFile = { newFile = true }, onImport = { importPicker.launch(arrayOf("*/*")) },
        onExport = { e -> exporting = e; exportPicker.launch(if (e.dir) e.name + ".tar" else e.name) }, onDelete = { deleting = it },
        recent = recent, onOpenPath = ::showFile, startLine = { f -> jump?.takeIf { it.first == f }?.second },
        searching = searching, onSearch = { searching = it }, onSearchHit = { path, line -> showFile(path, line) },
        searchQuery = searchQuery, onSearchQuery = { searchQuery = it }, searchCase = searchCase, onSearchCase = { searchCase = it },
        // The menu button only at the top folder of the home page: deeper, the back arrow goes up one folder.
        onMenu = menu?.takeIf { !fromLink && (up == null || tab != 0) },
    )
}

/** The dialogs of the Files screen: new file, delete, and what to do with the files picked for import. */
@Composable
private fun FileDialogs(
    dir: DirListing, host: (String) -> File, context: android.content.Context,
    newFile: Boolean, onNewFile: (Boolean) -> Unit,
    deleting: FileEntry?, onDeleting: (FileEntry?) -> Unit,
    incoming: List<Uri>, onIncoming: (List<Uri>) -> Unit,
    work: (String, () -> Unit) -> Unit,
) {
    val folder = host(dir.path)
    if (newFile) {
        var name by remember { mutableStateOf("") }
        var text by remember { mutableStateOf("") }
        val clash = name.isNotBlank() && File(folder, name).exists()
        val valid = name.isNotBlank() && '/' !in name && name != "." && name != ".." && !clash
        AlertDialog(
            onDismissRequest = { onNewFile(false) },
            title = { Text("New file") },
            text = {
                Column {
                    OutlinedTextField(
                        name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name (notes.md, Main.kt)") },
                        singleLine = true, isError = clash, supportingText = if (clash) ({ Text("A file with this name exists.") }) else null,
                    )
                    OutlinedTextField(
                        text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 280.dp).padding(top = Space.sm),
                        label = { Text("Text") }, textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = TextSize.small),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    )
                }
            },
            confirmButton = { GlassAlertButton("Save", main = true, enabled = valid) { onNewFile(false); work("Saving $name…") { File(folder, name).writeText(text) } } },
            dismissButton = { GlassAlertButton("Cancel") { onNewFile(false) } },
        )
    }
    deleting?.let { e ->
        AlertDialog(
            onDismissRequest = { onDeleting(null) },
            title = { Text("Delete ${e.name}?") },
            text = { Text(if (e.dir) "The folder and everything in it is deleted. This cannot be undone." else "The file is deleted. This cannot be undone.") },
            confirmButton = {
                GlassAlertButton("Delete", destructive = true) { onDeleting(null); work("Deleting ${e.name}…") { FilesOps.delete(File(folder, e.name)) } }
            },
            dismissButton = { GlassAlertButton("Cancel") { onDeleting(null) } },
        )
    }
    if (incoming.isNotEmpty()) {
        val names = incoming.map { FilesOps.displayName(context, it) }
        val clashes = names.filter { File(folder, it).exists() }
        val tar = incoming.size == 1 && FilesOps.isTar(names[0])
        fun copyAll() = work("Importing…") { incoming.forEachIndexed { i, u -> FilesOps.copyIn(context, u, File(folder, names[i])) } }
        AlertDialog(
            onDismissRequest = { onIncoming(emptyList()) },
            title = { Text(if (tar) names[0] else "Import ${names.size} ${if (names.size == 1) "file" else "files"}?") },
            text = {
                Text(buildString {
                    if (tar) append("Unpack the archive into this folder, or copy it as a file.\n")
                    if (clashes.isNotEmpty()) append("Files with the same name are replaced: ${clashes.take(3).joinToString(", ")}${if (clashes.size > 3) " and ${clashes.size - 3} more" else ""}.")
                    else if (!tar) append("The files go into ${dir.path.replace(Regex("^/root"), "~")}.")
                })
            },
            confirmButton = {
                if (tar) GlassAlertButton("Unpack", main = true) { onIncoming(emptyList()); work("Unpacking ${names[0]}…") { FilesOps.unpack(context, incoming[0], names[0], folder) } }
                else GlassAlertButton("Import", main = true) { onIncoming(emptyList()); copyAll() }
            },
            dismissButton = {
                Column {
                    if (tar) GlassAlertButton("Copy as file") { onIncoming(emptyList()); copyAll() }
                    GlassAlertButton("Cancel") { onIncoming(emptyList()) }
                }
            },
        )
    }
}

/** A text button that copies [text] to the clipboard. */
@Composable
internal fun CopyText(label: String, text: String, wide: Boolean = false) {
    val view = LocalView.current
    val copy: () -> Unit = {
        view.context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }
    GlassButton(label, if (wide) androidx.compose.ui.Modifier.fillMaxWidth() else androidx.compose.ui.Modifier, icon = androidx.compose.material.icons.Icons.Rounded.ContentCopy, onClick = copy)
}
