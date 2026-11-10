package com.spizganed.meowtty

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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource

/**
 * The History screen of the Glass style: earlier chats, newest first. A tap resumes one (the chat opens when its session shows up).
 * Same rules as the Chats screen: a large title, one list on solid black under a glass back button, and a scroll edge fade.
 */
@Composable
fun GlassHistory(agentd: Agentd, launch: LaunchPrefs, onBack: () -> Unit, onResumed: () -> Unit) {
    val p = glassPalette()
    val list by agentd.history.collectAsState()
    val haze = LocalGlassHaze.current
    LaunchedEffect(Unit) { agentd.send("history") }
    Box(Modifier.fillMaxSize().background(p.content)) {
        LazyColumn(
            Modifier.fillMaxSize().let { m -> if (haze != null) m.hazeSource(haze) else m },
            contentPadding = PaddingValues(start = GlassTokens.margin, end = GlassTokens.margin, top = 96.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item { Text("History", Modifier.padding(top = GlassTokens.gap, bottom = GlassTokens.margin), style = GlassTokens.largeTitle, color = p.label) }
            if (list == null) item { Text("Loading", style = GlassTokens.body, color = p.secondary) }
            else if (list.orEmpty().isEmpty()) item { Text("No earlier chat yet.", style = GlassTokens.body, color = p.secondary) }
            items(list.orEmpty(), key = { "${it.harness}:${it.id}" }) { e ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight).clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                        .clickable {
                            agentd.send("new", "cwd" to e.cwd, "harness" to e.harness, "resume" to e.id, *(if (launch.headlessFor(e.harness)) arrayOf("headless" to true) else emptyArray()))
                            onResumed()
                        }.padding(horizontal = 4.dp, vertical = GlassTokens.gap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    brandOfHarness(e.harness)?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, p.accent, 24.dp); Spacer(Modifier.width(GlassTokens.gap)) }
                    Column(Modifier.weight(1f)) {
                        Text(e.title.ifBlank { "Chat" }, style = GlassTokens.body, color = p.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${agentName(e.harness)} · ${e.cwd.substringAfterLast('/').ifEmpty { "root" }} · ${ago(e.modified)}", style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(80.dp).align(Alignment.TopCenter).background(Brush.verticalGradient(listOf(p.content.copy(alpha = 0.92f), p.content.copy(alpha = 0f)))))
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = GlassTokens.margin, vertical = 8.dp)) {
            GlassIconButton(Icons.Rounded.ArrowBack, "Back to the chats", onBack)
        }
    }
}
