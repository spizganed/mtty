package com.spizganed.meowtty

import androidx.compose.material.icons.rounded.ContentCopy
import android.content.ClipData
import android.content.ClipboardManager
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The tabs of Storage. */
private val STORAGE_TABS = listOf("Files", "Overview", "Cleanup")

/**
 * Storage in the Glass style: a large title, a segmented control for Files, Overview and Cleanup, and grouped lists. A file opens as a
 * push. A long press on a row shows its actions (Apple: a context menu). The state and the file work stay in FilesScreen.
 */
@Composable
internal fun GlassStorage(
    tab: Int, onTab: (Int) -> Unit, meowttyd: Meowttyd, listing: DirListing?, system: Boolean, onSystem: (Boolean) -> Unit,
    open: FileView?, onOpen: (FileEntry) -> Unit, busy: Boolean, message: String?, canEdit: Boolean,
    onNewFile: () -> Unit, onImport: () -> Unit, onExport: (FileEntry) -> Unit, onDelete: (FileEntry) -> Unit,
) {
    val reduced = Motion.reduced()
    var editing by remember { mutableStateOf(false) }
    AnimatedContent(open, transitionSpec = { GlassMotion.push(forward = targetState != null, reduced) }, label = "glassFile") { f ->
        if (f != null) GlassFileViewer(f, canEdit, onExport = { onExport(FileEntry(f.path.substringAfterLast('/'), false, f.size)) }, onDelete = { onDelete(FileEntry(f.path.substringAfterLast('/'), false, f.size)) })
        else {
        val folder = listing?.path?.trimEnd('/')?.substringAfterLast('/')?.ifEmpty { "/" }?.takeIf { it != "root" && it != PROJECTS_ROOT }
        GlassPage(
            if (tab == 0) folder ?: "Storage" else "Storage", copy = tab != 0 || folder == null,
            subtitle = if (tab == 0) listing?.path?.let(::shortPath) else null,
            actions = if (tab == 0 && canEdit && listing != null) ({
                if (busy) GlassSpinner()
                GlassIconButton(Icons.Rounded.Add, "New file", onNewFile)
                GlassIconButton(Icons.Rounded.Download, "Import files", onImport)
                // Apple: the actions of a row also live in the main interface. Edit shows them on every row.
                androidx.compose.material3.TextButton({ editing = !editing }) { Text(if (editing) "Done" else "Edit", style = GlassTokens.headline, color = glassPaletteOf().label) }
            }) else null,
        ) {
            GlassSegmented(STORAGE_TABS, STORAGE_TABS[tab]) { onTab(STORAGE_TABS.indexOf(it)) }
            Spacer(Modifier.height(GlassTokens.margin))
            when (tab) {
                0 -> GlassFilesList(listing, system, onSystem, onOpen, message, busy, canEdit && editing, canEdit, onExport, onDelete)
                1 -> StorageOverview(meowttyd)
                else -> StorageCleanup(meowttyd)
            }
        }
        }
    }
}

@Composable
private fun GlassFilesList(
    listing: DirListing?, system: Boolean, onSystem: (Boolean) -> Unit, onOpen: (FileEntry) -> Unit, message: String?, busy: Boolean,
    editing: Boolean, canEdit: Boolean, onExport: (FileEntry) -> Unit, onDelete: (FileEntry) -> Unit,
) {
    GlassSegmented(listOf("Projects", "System"), if (system) "System" else "Projects") { onSystem(it == "System") }
    Spacer(Modifier.height(GlassTokens.margin))
    message?.let { GlassNote(it, error = !busy) }
    if (listing == null) { GlassNote("Loading"); return }
    if (listing.entries.isEmpty()) { GlassNote("This folder is empty."); return }
    var menuFor by remember { mutableStateOf<String?>(null) }
    val rows = listing.entries.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
    GlassGroup(footer = "Back goes up one folder. Edit, or hold a row, for its actions.") {
        rows.forEach { e ->
            row {
                Box {
                    GlassRow(
                        e.name, copy = false, icon = if (e.dir) Icons.Rounded.Folder else Icons.Rounded.Description, value = if (e.dir || editing) null else sizeText(e.size),
                        chevron = e.dir && !editing, onLongClick = if (canEdit) ({ menuFor = e.name }) else null,
                        trailing = if (editing) ({
                            androidx.compose.material3.IconButton({ onExport(e) }) { androidx.compose.material3.Icon(Icons.Rounded.Download, if (e.dir) "Export ${e.name} as .tar" else "Export ${e.name}", tint = glassPaletteOf().label) }
                            androidx.compose.material3.IconButton({ onDelete(e) }) { androidx.compose.material3.Icon(Icons.Rounded.Delete, "Delete ${e.name}", tint = MaterialTheme.colorScheme.error) }
                        }) else null,
                        onClick = { onOpen(e) },
                    )
                    DropdownMenu(menuFor == e.name, { menuFor = null }) {
                        DropdownMenuItem({ Text(if (e.dir) "Export as .tar" else "Export") }, { menuFor = null; onExport(e) }, leadingIcon = { androidx.compose.material3.Icon(Icons.Rounded.Download, null) })
                        DropdownMenuItem({ Text("Delete", color = MaterialTheme.colorScheme.error) }, { menuFor = null; onDelete(e) }, leadingIcon = { androidx.compose.material3.Icon(Icons.Rounded.Delete, null, tint = MaterialTheme.colorScheme.error) })
                    }
                }
            }
        }
    }
}

/** A file as a page: the name as the title, the path under it, copy buttons, then the text (a Markdown file opens rendered). */
@Composable
private fun GlassFileViewer(f: FileView, canEdit: Boolean, onExport: () -> Unit, onDelete: () -> Unit) {
    val p = glassPaletteOf()
    val view = LocalView.current
    fun copy(label: String, text: String) {
        view.context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }
    val markdown = f.path.substringAfterLast('.', "").lowercase() in setOf("md", "markdown")
    var source by remember(f.path) { mutableStateOf(!markdown) }
    GlassPage(f.path.substringAfterLast('/'), copy = false, subtitle = shortPath(f.path) + if (f.binary) "" else " · ${lineCount(f)}", scroll = false) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassButton("Copy path", icon = androidx.compose.material.icons.Icons.Rounded.ContentCopy) { copy("Path", f.path) }
            if (!f.binary) GlassButton("Copy all", icon = androidx.compose.material.icons.Icons.Rounded.ContentCopy) { copy("File", f.text) }
            if (canEdit) GlassButton("Export", icon = androidx.compose.material.icons.Icons.Rounded.Download, onClick = onExport)
            if (canEdit) GlassButton("Delete", icon = androidx.compose.material.icons.Icons.Rounded.Delete, onClick = onDelete)
        }
        Spacer(Modifier.height(GlassTokens.gap))
        if (markdown && !f.binary) { GlassSegmented(listOf("Rendered", "Source"), if (source) "Source" else "Rendered") { source = it == "Source" }; Spacer(Modifier.height(GlassTokens.gap)) }
        when {
            f.binary -> GlassNote("This file is not text: ${sizeText(f.size)}.")
            !source -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { Markdown(f.text) }
            else -> {
                val colors = syntaxColors()
                val text = f.text + if (f.truncated) "\n\n[Cut at 256 KB of ${sizeText(f.size)}]" else ""
                val styled = remember(text, f.path, colors) { highlight(text, f.path.substringAfterLast('.', "").lowercase(), colors) }
                val lines = (text.count { it == '\n' } + if (text.endsWith("\n")) 0 else 1).coerceAtLeast(1)
                val mono = GlassTokens.footnote.copy(fontFamily = FontFamily.Monospace, lineHeight = 17.sp)
                Row(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Text((1..lines).joinToString("\n"), Modifier.padding(end = 10.dp), style = mono, color = p.secondary.copy(alpha = 0.6f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    SelectionContainer { Text(styled, Modifier.horizontalScroll(rememberScrollState()), style = mono, color = p.label, softWrap = false) }
                }
            }
        }
    }
}
