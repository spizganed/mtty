package com.spizganed.meowtty

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource

/**
 * The Files tab of the Glass style: a folder as one list under a large title with the folder name. A tap on a folder goes in; the glass back
 * button goes up, and at the top of the tree it leaves the tab. A tap on a file opens its text in a sheet. Same data as the Classic Files.
 */
@Composable
fun GlassFiles(agentd: Agentd, onBack: () -> Unit) {
    val p = glassPalette()
    val listing by agentd.files.dir.collectAsState()
    val file by agentd.files.file.collectAsState()
    val haze = LocalGlassHaze.current
    var viewing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { agentd.files.list("/root") }
    val up = listing?.parent
    val goBack = { if (viewing) viewing = false else if (up != null) agentd.files.list(up) else onBack() }
    BackHandler(onBack = goBack)
    Box(Modifier.fillMaxSize().background(p.content)) {
        LazyColumn(
            Modifier.fillMaxSize().let { m -> if (haze != null) m.hazeSource(haze) else m },
            contentPadding = PaddingValues(start = GlassTokens.margin, end = GlassTokens.margin, top = 96.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item {
                Text(
                    listing?.path?.trimEnd('/')?.substringAfterLast('/')?.ifEmpty { "Files" } ?: "Files",
                    Modifier.padding(top = GlassTokens.gap, bottom = GlassTokens.margin), style = GlassTokens.largeTitle, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            val rows = listing?.entries.orEmpty().sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
            if (listing != null && rows.isEmpty()) item { Text("This folder is empty.", style = GlassTokens.body, color = p.secondary) }
            items(rows, key = { "${listing?.path}/${it.name}" }) { e ->
                Row(
                    Modifier.animateItem(fadeInSpec = GlassMotion.fade(Motion.SCREEN), placementSpec = GlassMotion.settle(), fadeOutSpec = GlassMotion.fade())
                        .fillMaxWidth().heightIn(min = GlassTokens.hit + 8.dp).clip(RoundedCornerShape(16.dp))
                        .clickable {
                            val full = listing!!.path.trimEnd('/') + "/" + e.name
                            if (e.dir) agentd.files.list(full) else { agentd.send("cat", "path" to full); viewing = true }
                        }.padding(horizontal = 4.dp, vertical = GlassTokens.gap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(if (e.dir) Icons.Rounded.Folder else Icons.Rounded.Description, null, Modifier.size(26.dp), tint = if (e.dir) p.accent else p.secondary)
                    Spacer(Modifier.width(GlassTokens.gap))
                    Text(e.name, Modifier.weight(1f), style = GlassTokens.body, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!e.dir) Text(glassSizeText(e.size), style = GlassTokens.footnote, color = p.secondary)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(80.dp).align(Alignment.TopCenter).background(Brush.verticalGradient(listOf(p.content.copy(alpha = 0.92f), p.content.copy(alpha = 0f)))))
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = GlassTokens.margin, vertical = 8.dp)) {
            GlassIconButton(Icons.Rounded.ArrowBack, if (up != null) "Up one folder" else "Back to the chats", goBack)
        }
        GlassSheet(viewing, onDismiss = { viewing = false }) {
            Column(Modifier.fillMaxSize().padding(horizontal = GlassTokens.margin)) {
                Text(file?.path?.substringAfterLast('/').orEmpty(), style = GlassTokens.headline, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = GlassTokens.gap))
                val f = file
                Text(
                    when { f == null -> "Loading"; f.binary -> "This file is not text."; else -> f.text },
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    style = GlassTokens.footnote.copy(fontFamily = FontFamily.Monospace), color = p.label,
                )
                if (file?.truncated == true) Text("The rest of the file is not shown.", style = GlassTokens.caption1, color = p.secondary, modifier = Modifier.padding(vertical = 8.dp))
            }
        }
    }
}

private fun glassSizeText(b: Long) = when {
    b >= 1 shl 20 -> "%.1f MB".format(b / 1048576.0)
    b >= 1 shl 10 -> "%.0f KB".format(b / 1024.0)
    else -> "$b B"
}
