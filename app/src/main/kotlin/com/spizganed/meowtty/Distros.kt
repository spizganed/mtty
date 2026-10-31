package com.spizganed.meowtty

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a confirm dialog of the Linux systems page asks for. */
private sealed interface DistroAsk {
    data class Install(val d: Distro) : DistroAsk
    data class Use(val d: Distro) : DistroAsk
    data class Remove(val d: Distro) : DistroAsk
}

/**
 * Settings, Linux systems: each distro side by side in its own folder. One is in use. Install another, switch to it
 * (all sessions end and the app starts again), remove one that is not in use, or copy files from one to the one in use.
 */
@Composable
internal fun ColumnScope.LinuxSystemsPanel() {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val userland = app.userland
    val inUse by userland.installed.collectAsState()
    val running by userland.running.collectAsState()
    val steps by userland.steps.collectAsState()
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf<DistroAsk?>(null) }
    var installing by remember { mutableStateOf<Distro?>(null) }
    var copyLine by remember { mutableStateOf<String?>(null) }
    var copyBusy by remember { mutableStateOf(false) }
    // A remove or an install changes the state on disk: count to read it again.
    var changes by remember { mutableIntStateOf(0) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val installedSet = remember(changes, running) { Distro.entries.filter { userland.isInstalled(it) }.toSet() }

    Text(
        "Each Linux system has its own files, programs and agent logins. One is in use: the sessions, services, Syncthing and " +
            "Tailscale run in it. Install another one to try it; the one in use keeps working until you switch.",
        Modifier.padding(top = Space.sm), color = muted, fontSize = TextSize.small,
    )
    Spacer(Modifier.height(Space.md))
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        Distro.entries.forEach { d ->
            val installed = d in installedSet
            val now = d == inUse
            Column(Modifier.fillMaxWidth().clip(Corners.large).background(MaterialTheme.colorScheme.surface).padding(Space.lg)) {
                Text(d.label, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        now -> "In use"
                        installing == d && running -> "Installing…"
                        installed -> "Installed"
                        else -> "${d.line} ${d.size} MB download."
                    },
                    color = if (now) MaterialTheme.colorScheme.primary else muted, fontSize = TextSize.caption,
                )
                if (!now) Row(Modifier.padding(top = Space.sm), horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
                    when {
                        installed -> {
                            Button({ ask = DistroAsk.Use(d) }, enabled = !running && !copyBusy) { Text("Use this one") }
                            TextButton({ ask = DistroAsk.Remove(d) }) { Text("Remove") }
                        }
                        installing == d && running -> {}
                        else -> OutlinedButton({ ask = DistroAsk.Install(d) }, enabled = !running) { Text("Install") }
                    }
                }
                if (installing == d && steps.isNotEmpty() && (running || steps.any { it.state == Step.State.Failed })) {
                    Column(Modifier.padding(top = Space.md), verticalArrangement = Arrangement.spacedBy(Space.md)) { steps.forEach { StepRow(it) } }
                }
            }
        }
    }

    // Copy from another installed system into the one in use.
    val others = installedSet.filter { it != inUse }
    val target = inUse
    if (others.isNotEmpty() && target != null) {
        SectionTitle("Copy files")
        Text(
            "Copy files from another installed system into ${target.label}. Files with the same name are replaced.",
            color = muted, fontSize = TextSize.small,
        )
        others.forEach { from ->
            Row(Modifier.padding(top = Space.sm), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                listOf(false to "Projects from ${from.label}", true to "Agent logins").forEach { (logins, label) ->
                    OutlinedButton({
                        copyBusy = true
                        scope.launch {
                            val error = userland.copyHome(from, target, logins) { copyLine = it }
                            copyLine = error ?: "Done."
                            copyBusy = false
                        }
                    }, enabled = !copyBusy) { Text(label) }
                }
            }
        }
        copyLine?.let { Text(it, Modifier.padding(top = Space.sm), color = muted, fontSize = TextSize.caption) }
    }

    ask?.let { a ->
        val (title, text, ok) = when (a) {
            is DistroAsk.Install -> Triple(
                "Install ${a.d.label}?",
                "It downloads about ${a.d.size} MB and installs the basic programs: 5 to 20 minutes. ${inUse?.label ?: "The system in use"} keeps working.",
                "Install",
            )
            is DistroAsk.Use -> Triple(
                "Use ${a.d.label}?",
                "All sessions end, and the app starts again on ${a.d.label}. Its files, agents and logins are its own: copy them here first if you need them.",
                "Use and restart",
            )
            is DistroAsk.Remove -> Triple("Remove ${a.d.label}?", "All its files are deleted, also the projects in it.", "Remove")
        }
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text(title) },
            text = { Text(text) },
            confirmButton = {
                TextButton({
                    ask = null
                    when (a) {
                        is DistroAsk.Install -> { installing = a.d; app.install(a.d) }
                        is DistroAsk.Use -> scope.launch {
                            withContext(Dispatchers.IO) {
                                app.services.stopAll()
                                app.agentd.close()
                                userland.stopAll()
                                userland.use(a.d)
                            }
                            restartApp(context)
                        }
                        is DistroAsk.Remove -> scope.launch { userland.remove(a.d); changes++ }
                    }
                }) { Text(ok) }
            },
            dismissButton = { TextButton({ ask = null }) { Text("Cancel") } },
        )
    }
}

/** Starts the app again in a fresh process: every part reads the system in use at its start. */
private fun restartApp(context: Context) {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    context.startActivity(Intent.makeRestartActivityTask(intent.component))
    Runtime.getRuntime().exit(0)
}

/** Settings, Help, Setup guide: the keep-alive page of the first start, to check the permissions again. */
@Composable
internal fun ColumnScope.SetupGuidePanel(onLinux: () -> Unit) {
    Spacer(Modifier.height(Space.sm))
    Text("Keep the agents running", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
    Spacer(Modifier.height(Space.sm))
    KeepAliveItems()
    SectionTitle("Linux system")
    Text("Install another Linux system or switch to it in Settings, Linux systems.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
    TextButton(onLinux) { Text("Open Linux systems") }
}
