package com.spizganed.meowtty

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
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.automirrored.rounded.NoteAdd
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
fun FilesScreen(agentd: Agentd, start: String?, openFile: String? = null, fromLink: Boolean = false, startTab: Int = 0, active: Boolean = true, onBack: () -> Unit) {
    var tab by remember { mutableStateOf(startTab) } // 0 Files, 1 Overview, 2 Cleanup
    val listing by agentd.files.dir.collectAsState()
    val file by agentd.files.file.collectAsState()
    var viewing by remember { mutableStateOf(false) }
    // Two tabs: the projects folder, and the whole Linux system. The screen opens on the tab that holds the start folder.
    var system by remember { mutableStateOf(start != null && !start.contains("/projects")) }
    LaunchedEffect(Unit) {
        val folder = start?.takeIf { it.isNotBlank() } ?: PROJECTS_ROOT
        agentd.files.list(folder)
        if (openFile != null) {
            agentd.files.file.value = null
            viewing = true
            agentd.send("cat", "path" to openFile)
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
    fun refresh() = listing?.let { agentd.files.list(it.path) }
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
            up != null -> agentd.files.list(up)
            else -> onBack()
        }
    }

    if (LocalGlassStyle.current) {
        if (distro != null) listing?.let { FileDialogs(it, ::hostOf, context, newFile, { newFile = it }, deleting, { deleting = it }, incoming, { incoming = it }, ::work) }
        GlassStorage(
            tab, { tab = it }, agentd, listing, system, { sys -> system = sys; agentd.send("ls", "path" to if (sys) "/" else PROJECTS_ROOT) },
            open, onOpen = { e ->
                val path = listing!!.path.trimEnd('/') + "/" + e.name
                if (e.dir) agentd.files.list(path) else { agentd.files.file.value = null; viewing = true; agentd.send("cat", "path" to path) }
            },
            busy, message, canEdit = distro != null, onNewFile = { newFile = true }, onImport = { importPicker.launch(arrayOf("*/*")) },
            onExport = { e -> exporting = e; exportPicker.launch(if (e.dir) e.name + ".tar" else e.name) }, onDelete = { deleting = it },
        )
        return
    }
    if (open != null) {
        // The top right corner shows the number of lines of a text file.
        ScreenFrame(
            open.path.substringAfterLast('/'), { viewing = false },
            action = if (open.binary) null else ({ Text(lineCount(open), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small, fontFamily = FontFamily.Monospace) }),
        ) { FileViewer(open) }
        return
    }
    ScreenFrame("Storage", onBack, icon = Icons.Rounded.Folder) {
        Row(Modifier.fillMaxWidth().padding(start = Space.lg, end = Space.lg, top = Space.sm), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            Chip("Files", tab == 0) { tab = 0 }
            Chip("Overview", tab == 1) { tab = 1 }
            Chip("Cleanup", tab == 2) { tab = 2 }
        }
        if (tab != 0) {
            Column(Modifier.weight(1f).padding(horizontal = Space.lg)) { if (tab == 1) StorageOverview(agentd) else StorageCleanup(agentd) }
            return@ScreenFrame
        }
        // One row: the two places at the left, the file actions as icons at the right.
        Row(Modifier.fillMaxWidth().padding(start = Space.lg, end = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
            // Plain text toggles: the tabs above are the chips, so only one thing looks selected.
            for ((label, isSystem) in listOf("Projects" to false, "System" to true)) {
                Text(
                    label, Modifier.heightIn(min = 48.dp).clip(Corners.medium).clickable { system = isSystem; agentd.send("ls", "path" to if (isSystem) "/" else PROJECTS_ROOT) }
                        .padding(horizontal = Space.md).wrapContentHeight(Alignment.CenterVertically),
                    color = if (system == isSystem) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (system == isSystem) FontWeight.Bold else FontWeight.Normal,
                )
            }
            Spacer(Modifier.weight(1f))
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            if (distro != null && listing != null) {
                IconButton({ newFile = true }, enabled = !busy) { Icon(Icons.AutoMirrored.Rounded.NoteAdd, "New file", tint = MaterialTheme.colorScheme.primary) }
                IconButton({ importPicker.launch(arrayOf("*/*")) }, enabled = !busy) { Icon(Icons.Rounded.Download, "Import files", tint = MaterialTheme.colorScheme.primary) }
            }
        }
        val dir = listing ?: return@ScreenFrame
        if (distro != null) FileDialogs(dir, ::hostOf, context, newFile, { newFile = it }, deleting, { deleting = it }, incoming, { incoming = it }, ::work)
        message?.let { Text(it, Modifier.padding(horizontal = Space.lg, vertical = Space.xs), color = if (busy) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error, fontSize = TextSize.small) }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.xs).heightIn(min = 48.dp)
                .clip(Corners.large).clickable(enabled = up != null) { up?.let { agentd.files.list(it) } },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, if (up != null) "Up one folder" else null, tint = MaterialTheme.colorScheme.primary.copy(alpha = if (up != null) 1f else 0.38f))
            Spacer(Modifier.width(Space.md))
            Text(
                dir.path.replace(Regex("^/root"), "~"), Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                color = MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace, fontSize = TextSize.small, maxLines = 1,
            )
        }
        if (dir.entries.isEmpty()) {
            Text("This folder is empty.", Modifier.padding(Space.lg), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = Space.lg)) {
            items(dir.entries, key = { it.name }) { e ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp).heightIn(min = 56.dp).clip(Corners.large)
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable {
                            val path = dir.path.trimEnd('/') + "/" + e.name
                            if (e.dir) agentd.files.list(path) else {
                                agentd.files.file.value = null
                                viewing = true
                                agentd.send("cat", "path" to path)
                            }
                        }.padding(horizontal = Space.lg),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (e.dir) Icons.Rounded.Folder else Icons.Rounded.Description, null,
                        tint = if (e.dir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(Space.lg))
                    Text(
                        e.name, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (!e.dir) Text(sizeText(e.size), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
                    if (distro != null) androidx.compose.foundation.layout.Box {
                        IconButton({ menuFor = e.name }) { Icon(Icons.Rounded.MoreVert, "Actions for ${e.name}", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                        DropdownMenu(menuFor == e.name, { menuFor = null }) {
                            DropdownMenuItem(
                                { Text(if (e.dir) "Export as .tar" else "Export") },
                                { menuFor = null; exporting = e; exportPicker.launch(if (e.dir) e.name + ".tar" else e.name) },
                            )
                            DropdownMenuItem({ Text("Delete", color = MaterialTheme.colorScheme.error) }, { menuFor = null; deleting = e })
                        }
                    }
                }
            }
        }
    }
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
            confirmButton = { TextButton({ onNewFile(false); work("Saving $name…") { File(folder, name).writeText(text) } }, enabled = valid) { Text("Save") } },
            dismissButton = { TextButton({ onNewFile(false) }) { Text("Cancel") } },
        )
    }
    deleting?.let { e ->
        AlertDialog(
            onDismissRequest = { onDeleting(null) },
            title = { Text("Delete ${e.name}?") },
            text = { Text(if (e.dir) "The folder and everything in it is deleted. This cannot be undone." else "The file is deleted. This cannot be undone.") },
            confirmButton = {
                TextButton({ onDeleting(null); work("Deleting ${e.name}…") { FilesOps.delete(File(folder, e.name)) } }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ onDeleting(null) }) { Text("Cancel") } },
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
                if (tar) TextButton({ onIncoming(emptyList()); work("Unpacking ${names[0]}…") { FilesOps.unpack(context, incoming[0], names[0], folder) } }) { Text("Unpack") }
                else TextButton({ onIncoming(emptyList()); copyAll() }) { Text("Import") }
            },
            dismissButton = {
                Row {
                    if (tar) TextButton({ onIncoming(emptyList()); copyAll() }) { Text("Copy as file") }
                    TextButton({ onIncoming(emptyList()) }) { Text("Cancel") }
                }
            },
        )
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.FileViewer(f: FileView) {
    Row(Modifier.fillMaxWidth().padding(start = Space.lg), verticalAlignment = Alignment.CenterVertically) {
        Text(
            f.path.replace(Regex("^/root"), "~"), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = TextSize.caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        CopyText("Copy path", f.path)
        if (!f.binary) CopyText("Copy all", f.text)
    }
    when {
        f.binary -> Text("Binary file, ${sizeText(f.size)}.", Modifier.padding(Space.lg), color = MaterialTheme.colorScheme.onSurfaceVariant)
        else -> {
            val markdown = f.path.substringAfterLast('.', "").lowercase() in setOf("md", "markdown")
            // A Markdown file opens rendered. A tap on the chip shows the source.
            var source by remember(f.path) { mutableStateOf(!markdown) }
            if (markdown) Row(Modifier.padding(horizontal = Space.lg, vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                Chip("Rendered", !source) { source = false }
                Chip("Source", source) { source = true }
            }
            if (source) {
                val colors = syntaxColors()
                val text = f.text + if (f.truncated) "\n\n[Cut at 256 KB of ${sizeText(f.size)}]" else ""
                val styled = remember(text, f.path, colors) { highlight(text, f.path.substringAfterLast('.', "").lowercase(), colors) }
                // The line numbers sit in their own column, so a copy of the code has none. Both scroll up and down together.
                val lines = (text.count { it == '\n' } + if (text.endsWith("\n")) 0 else 1).coerceAtLeast(1)
                Row(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = Space.lg)) {
                    Text(
                        (1..lines).joinToString("\n"),
                        Modifier.padding(start = Space.md, end = 10.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        fontFamily = FontFamily.Monospace, fontSize = TextSize.caption, lineHeight = 17.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    )
                    SelectionContainer {
                        Text(
                            styled,
                            Modifier.horizontalScroll(rememberScrollState()).padding(end = Space.lg),
                            color = MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace, fontSize = TextSize.caption, lineHeight = 17.sp, softWrap = false,
                        )
                    }
                }
            } else {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(Space.lg)) { Markdown(f.text) }
            }
        }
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
    if (wide) OutlinedButton(copy, androidx.compose.ui.Modifier.fillMaxWidth()) { Text(label) }
    else TextButton(copy) { Text(label) }
}
