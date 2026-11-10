package com.spizganed.meowtty

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

/**
 * The Tools tab of the Glass style: the agents (install, remove), the modules (whiskerADB, Android app builds) and the desktop.
 * Same actions as Settings, Agents and Developer tools; the layout is Glass: a large title and grouped rows with one capsule button each.
 */
@Composable
fun GlassTools(agentd: Agentd, onBack: () -> Unit, onDesktop: () -> Unit) {
    val p = glassPalette()
    val haze = LocalGlassHaze.current
    val agents by agentd.agentSetup.agents.collectAsState()
    val userland = (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).userland
    val distro by userland.installed.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var line by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(MODULES.filter { userland.moduleInstalled(it) }.map { it.id }.toSet()) }
    var removing by remember { mutableStateOf<Agent?>(null) }
    LaunchedEffect(Unit) { agentd.agentSetup.refreshAgents() }
    Box(Modifier.fillMaxSize().background(p.content)) {
        LazyColumn(
            Modifier.fillMaxSize().let { m -> if (haze != null) m.hazeSource(haze) else m },
            contentPadding = PaddingValues(start = GlassTokens.margin, end = GlassTokens.margin, top = 96.dp, bottom = 130.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { Text("Tools", Modifier.padding(top = GlassTokens.gap, bottom = GlassTokens.gap), style = GlassTokens.largeTitle, color = p.label) }
            item { Text("Agents", style = GlassTokens.footnote, color = p.secondary) }
            agents.forEach { a ->
                item(key = "agent-${a.id}") {
                    ToolRow(
                        title = a.name, about = a.about.substringBefore(". ").trimEnd('.'),
                        brand = brandOfHarness(a.id), busy = a.busy != null, busyText = if (a.busy == "install") "Installing" else "Removing",
                        done = a.installed, action = if (a.installed) "Remove" else "Install", destructive = a.installed,
                        progress = a.line.takeIf { a.busy != null }.orEmpty(),
                    ) { if (a.installed) removing = a else agentd.agentSetup.install(a.id) }
                }
            }
            item { Text("Modules", Modifier.padding(top = GlassTokens.gap), style = GlassTokens.footnote, color = p.secondary) }
            MODULES.forEach { m ->
                item(key = "module-${m.id}") {
                    val fits = distro?.let { it in m.distros } ?: false
                    ToolRow(
                        title = m.label, about = if (fits) m.line else "Needs ${m.distros.joinToString(" or ") { it.label }}.", brand = null,
                        busy = busy == m.id, busyText = line, done = m.id in done, action = if (m.id in done) "Update" else "Install", destructive = false,
                        progress = "", enabled = fits && busy == null,
                    ) {
                        error = null; busy = m.id; line = "Starting"
                        scope.launch { error = userland.installModule(m) { line = it.take(60) }; done = MODULES.filter { userland.moduleInstalled(it) }.map { it.id }.toSet(); busy = null }
                    }
                }
            }
            error?.let { e -> item { Text(e, style = GlassTokens.footnote, color = Color(0xFFFF453A)) } }
            item { Text("Desktop", Modifier.padding(top = GlassTokens.gap), style = GlassTokens.footnote, color = p.secondary) }
            item {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight).clip(RoundedCornerShape(16.dp)).background(p.group).clickable(role = Role.Button, onClick = onDesktop)
                        .padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.DesktopWindows, null, Modifier.size(24.dp), tint = p.accent)
                    Spacer(Modifier.width(GlassTokens.gap))
                    Column(Modifier.weight(1f)) {
                        Text("Linux desktop", style = GlassTokens.body, color = p.label)
                        Text("KDE Plasma or XFCE. Install and open it in Settings.", style = GlassTokens.footnote, color = p.secondary, maxLines = 2)
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(80.dp).align(Alignment.TopCenter).background(Brush.verticalGradient(listOf(p.content.copy(alpha = 0.92f), p.content.copy(alpha = 0f)))))
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = GlassTokens.margin, vertical = 8.dp)) {
            GlassIconButton(Icons.Rounded.ArrowBack, "Back to the chats", onBack)
        }
    }
    // Apple: an alert for an action that destroys. Two buttons, the destructive one in red, and Cancel.
    removing?.let { a ->
        GlassSheet(true, onDismiss = { removing = null }) { _ ->
            Column(Modifier.fillMaxSize().padding(horizontal = GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(GlassTokens.gap)) {
                Text("Remove ${a.name}?", style = GlassTokens.headline, color = p.label)
                Text("The program goes. Your chats and logins stay.", style = GlassTokens.footnote, color = p.secondary)
                Box(
                    Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).background(Color(0xFFFF453A).copy(alpha = 0.9f))
                        .clickable(role = Role.Button) { agentd.agentSetup.remove(a.id); removing = null }, contentAlignment = Alignment.Center,
                ) { Text("Remove", style = GlassTokens.headline, color = Color.White) }
                Box(
                    Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.10f))
                        .clickable(role = Role.Button) { removing = null }, contentAlignment = Alignment.Center,
                ) { Text("Cancel", style = GlassTokens.headline, color = p.label) }
            }
        }
    }
}

/** One row: a mark, a title, one line of text, and a capsule button (or a progress line while it works). */
@Composable
private fun ToolRow(
    title: String, about: String, brand: String?, busy: Boolean, busyText: String, done: Boolean, action: String, destructive: Boolean,
    progress: String, enabled: Boolean = true, onAction: () -> Unit,
) {
    val p = glassPalette()
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.group).padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            brand?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, p.accent, 24.dp); Spacer(Modifier.width(GlassTokens.gap)) }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, style = GlassTokens.body, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (done && !busy) Icon(Icons.Rounded.Check, "Installed", Modifier.size(16.dp), tint = p.accent)
                }
                Text(about, style = GlassTokens.footnote, color = p.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(GlassTokens.gap))
            if (!busy) Text(
                action, Modifier.heightIn(min = GlassTokens.hit - 8.dp).clip(RoundedCornerShape(50))
                    .background(if (destructive) p.label.copy(alpha = 0.10f) else p.accent.copy(alpha = if (enabled) 0.9f else 0.35f))
                    .clickable(enabled = enabled, role = Role.Button, onClick = onAction).padding(horizontal = GlassTokens.margin, vertical = 9.dp),
                style = GlassTokens.subhead.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = if (destructive) p.label else Color.Black,
            )
        }
        AnimatedVisibility(busy, enter = fadeIn(GlassMotion.fade()), exit = fadeOut(GlassMotion.fade())) {
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.accent, trackColor = p.label.copy(alpha = 0.12f))
                Text(busyText.ifBlank { progress }, style = GlassTokens.caption1, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
