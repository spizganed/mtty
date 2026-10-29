package com.spizganed.meowtty

import android.content.ClipData
import android.content.ClipboardManager
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.KeyboardArrowUp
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

private fun sizeText(bytes: Long) = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "${bytes / (1024 * 1024)} MB"
}

/**
 * The Files screen: the folders of the Linux system, then a text viewer for a file.
 * It starts in the folder of the open session, or in the home folder.
 */
@Composable
fun FilesScreen(agentd: Agentd, start: String?, onBack: () -> Unit) {
    val listing by agentd.dir.collectAsState()
    val file by agentd.file.collectAsState()
    var viewing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { agentd.send("ls", "path" to (start ?: "")) }

    val open = file?.takeIf { viewing }
    val up = listing?.parent
    BackHandler {
        when {
            viewing -> viewing = false
            up != null -> agentd.send("ls", "path" to up)
            else -> onBack()
        }
    }

    if (open != null) {
        ScreenFrame(open.path.substringAfterLast('/'), { viewing = false }) { FileViewer(open) }
        return
    }
    ScreenFrame("Files", onBack) {
        val dir = listing ?: return@ScreenFrame
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).heightIn(min = 48.dp)
                .clip(RoundedCornerShape(16.dp)).clickable(enabled = up != null) { up?.let { agentd.send("ls", "path" to it) } },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.KeyboardArrowUp, if (up != null) "Up one folder" else null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Text(
                dir.path.replace(Regex("^/root"), "~"), Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                color = MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 1,
            )
        }
        if (dir.entries.isEmpty()) {
            Text("This folder is empty.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            items(dir.entries, key = { it.name }) { e ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp).heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable {
                            val path = dir.path.trimEnd('/') + "/" + e.name
                            if (e.dir) agentd.send("ls", "path" to path) else {
                                agentd.file.value = null
                                viewing = true
                                agentd.send("cat", "path" to path)
                            }
                        }.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (e.dir) Icons.Rounded.Folder else Icons.Rounded.Description, null,
                        tint = if (e.dir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(16.dp))
                    Text(
                        e.name, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (!e.dir) Text(sizeText(e.size), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.FileViewer(f: FileView) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            f.path.replace(Regex("^/root"), "~"), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        CopyText("Copy path", f.path)
        if (!f.binary) CopyText("Copy all", f.text)
    }
    when {
        f.binary -> Text("Binary file, ${sizeText(f.size)}.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        else -> {
            val markdown = f.path.substringAfterLast('.', "").lowercase() in setOf("md", "markdown")
            // A Markdown file opens rendered. A tap on the chip shows the source.
            var source by remember(f.path) { mutableStateOf(!markdown) }
            if (markdown) Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Rendered", !source) { source = false }
                Chip("Source", source) { source = true }
            }
            if (source) {
                val colors = syntaxColors()
                val text = f.text + if (f.truncated) "\n\n[Cut at 256 KB of ${sizeText(f.size)}]" else ""
                val styled = remember(text, f.path, colors) { highlight(text, f.path.substringAfterLast('.', "").lowercase(), colors) }
                SelectionContainer(Modifier.weight(1f)) {
                    Text(
                        styled,
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp, softWrap = false,
                    )
                }
            } else {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) { Markdown(f.text) }
            }
        }
    }
}

/** A text button that copies [text] to the clipboard. */
@Composable
internal fun CopyText(label: String, text: String) {
    val view = LocalView.current
    TextButton({
        view.context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }) { Text(label) }
}
