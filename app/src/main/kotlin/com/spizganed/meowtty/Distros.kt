package com.spizganed.meowtty

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableLongStateOf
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
    data class Copy(val from: Distro, val what: CopyWhat) : DistroAsk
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
    val log by userland.log.collectAsState()
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf<DistroAsk?>(null) }
    var installing by remember { mutableStateOf<Distro?>(null) }
    var fixing by remember { mutableStateOf<Distro?>(null) }
    var fixDone by remember { mutableStateOf<Pair<Distro, String>?>(null) }
    var copyLine by remember { mutableStateOf<String?>(null) }
    var copyBusy by remember { mutableStateOf(false) }
    var copyFiles by remember { mutableIntStateOf(0) }
    var copyStarted by remember { mutableLongStateOf(0L) }
    var copyNow by remember { mutableLongStateOf(0L) }
    // The clock of the copy: one tick a second, so the user sees that it runs.
    LaunchedEffect(copyBusy) { while (copyBusy) { copyNow = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
    // A remove or an install changes the state on disk: count to read it again.
    var changes by remember { mutableIntStateOf(0) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val installedSet = remember(changes, running) { Distro.entries.filter { userland.isInstalled(it) }.toSet() }

    var fast by remember { mutableStateOf(userland.fastrootChosen) }
    fun setFast(on: Boolean) {
        fast = on
        scope.launch {
            withContext(Dispatchers.IO) { app.services.stopAll(); app.meowttyd.close(); userland.stopAll(); userland.fastrootChosen = on }
            restartApp(context)
        }
    }
    if (LocalGlassStyle.current) {
        GlassGroup(footer = "Fast files runs the Linux systems on fastroot. A change restarts the app.") { row { GlassToggleRow("Fast files (fastroot)", checked = fast, onChange = ::setFast) } }
        GlassGroup(header = "Systems") {
            Distro.ordered.filter { it.listed || it in installedSet }.forEach { d ->
                val installed = d in installedSet
                val now = d == inUse
                row {
                    Column {
                        GlassRow(
                            d.label + if (d == Distro.RECOMMENDED) " (recommended)" else "",
                            detail = when { now -> "In use"; installing == d && running -> "Installing"; installed -> d.line; else -> "${d.size} MB" },
                            onLongClick = if (installed && !now && !running && !copyBusy) ({ ask = DistroAsk.Remove(d) }) else null,
                            trailing = {
                                when {
                                    now -> Icon(Icons.Rounded.CheckCircle, "In use", tint = glassPaletteOf().label)
                                    installing == d && running -> WorkingSpinner()
                                    installed -> GlassButton("Use", enabled = !running && !copyBusy) { ask = DistroAsk.Use(d) }
                                    else -> GlassButton("Install", enabled = !running) { ask = DistroAsk.Install(d) }
                                }
                            },
                        )
                        if (installed && !(fixing == d && running) && remember(changes, running) { userland.needsModeFix(d) }) {
                            GlassNote("An older version installed this system with wrong file modes. Fix them so that other users in it get the access of Linux. Downloads ${d.size} MB.")
                            Box(Modifier.padding(start = GlassTokens.margin, bottom = GlassTokens.gap)) {
                                GlassButton("Fix file modes", enabled = !running && !copyBusy) {
                                    fixing = d; fixDone = null
                                    scope.launch { val n = userland.fixModes(d); if (n != null) { fixDone = d to "Fixed $n files. New sessions use the new modes."; fixing = null }; changes++ }
                                }
                            }
                        }
                        if ((fixing == d || installing == d) && steps.isNotEmpty() && (running || steps.any { it.state == Step.State.Failed })) {
                            Column(Modifier.padding(GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(Space.md)) { steps.forEach { StepRow(it) }; if (log.isNotEmpty()) LogBox(log) }
                        }
                        fixDone?.takeIf { it.first == d }?.let { (_, msg) -> GlassNote(msg) }
                    }
                }
                // Apple: a hidden action (the hold) also lives in the main interface.
                if (installed && !now) row { GlassActionRow("Remove ${d.label}", destructive = true, enabled = !running && !copyBusy) { ask = DistroAsk.Remove(d) } }
            }
        }
        val others = installedSet.filter { it != inUse }
        val target = inUse
        if (others.isNotEmpty() && target != null) {
            others.forEach { from ->
                GlassGroup(header = "Copy from ${from.label}", footer = if (from == others.last()) "Copies the home folder, the projects, the agent logins and the settings into ${target.label}. Programs of the package manager are not copied." else null) {
                    listOf(CopyWhat.Everything to "The whole setup", CopyWhat.Projects to "Projects only", CopyWhat.Logins to "Agent logins only").forEach { (what, label) ->
                        row { GlassActionRow(label, enabled = !copyBusy) { ask = DistroAsk.Copy(from, what) } }
                    }
                }
            }
            if (copyBusy) {
                val sec = ((copyNow - copyStarted) / 1000).coerceAtLeast(0)
                GlassGroup {
                    row { GlassRow("Copying", detail = "%d:%02d, %d files".format(sec / 60, sec % 60, copyFiles), trailing = { WorkingSpinner() }) }
                    row { GlassActionRow("Cancel") { userland.cancelCopy() } }
                }
            }
            copyLine?.let { GlassNote(it) }
        }
    } else {
    Spacer(Modifier.height(Space.sm))
    SwitchRow("Fast files (fastroot)", "", fast) { on ->
        fast = on
        scope.launch {
            withContext(Dispatchers.IO) {
                app.services.stopAll()
                app.meowttyd.close()
                userland.stopAll()
                userland.fastrootChosen = on
            }
            restartApp(context)
        }
    }
    Spacer(Modifier.height(Space.md))
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        Distro.ordered.filter { it.listed || it in installedSet }.forEachIndexed { n, d ->
            // Ubuntu first, then the others under their own heading.
            if (n == 1) Text("Other systems", Modifier.padding(top = Space.sm), color = muted, fontSize = TextSize.small, fontWeight = FontWeight.SemiBold)
            val installed = d in installedSet
            val now = d == inUse
            Column(Modifier.fillMaxWidth().clip(Corners.large).background(MaterialTheme.colorScheme.surface).padding(Space.lg)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BrandIcon(d.brand, MaterialTheme.colorScheme.onSurface, 24.dp)
                    Spacer(Modifier.width(Space.md))
                    Column(Modifier.weight(1f)) {
                        Text(
                            d.label + if (d == Distro.RECOMMENDED) " (recommended)" else "",
                            color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            when {
                                now -> "In use"
                                installing == d && running -> "Installing…"
                                installed -> d.line
                                else -> "${d.size} MB"
                            },
                            color = if (now) MaterialTheme.colorScheme.primary else muted, fontSize = TextSize.caption,
                        )
                    }
                    // Installed: a check mark, and a bin to remove it. The system in use cannot go.
                    if (now) Icon(Icons.Rounded.CheckCircle, "In use", tint = MaterialTheme.colorScheme.primary)
                    else if (installed) TextButton({ ask = DistroAsk.Use(d) }, enabled = !running && !copyBusy) { Text("Use") }
                    else if (!(installing == d && running)) TextButton({ ask = DistroAsk.Install(d) }, enabled = !running) { Text("Install") }
                    if (installed && !now) IconButton({ ask = DistroAsk.Remove(d) }, enabled = !running && !copyBusy) {
                        Icon(Icons.Rounded.Delete, "Remove ${d.label}", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                // An old unpack made each file without an x bit 0600: one tap gives back the modes of the tarball (Userland.fixModes).
                if (installed && !(fixing == d && running) && remember(changes, running) { userland.needsModeFix(d) }) {
                    Text(
                        "An older version installed this system with wrong file modes. Fix them so that other users in it get the access of Linux. Downloads ${d.size} MB.",
                        Modifier.padding(top = Space.sm), color = muted, fontSize = TextSize.small,
                    )
                    OutlinedButton({
                        fixing = d; fixDone = null
                        scope.launch {
                            val n = userland.fixModes(d)
                            if (n != null) { fixDone = d to "Fixed $n files. New sessions use the new modes."; fixing = null }
                            changes++
                        }
                    }, Modifier.padding(top = Space.sm), enabled = !running && !copyBusy) { Text("Fix file modes") }
                }
                if (fixing == d && steps.isNotEmpty()) {
                    Column(Modifier.padding(top = Space.md), verticalArrangement = Arrangement.spacedBy(Space.md)) { steps.forEach { StepRow(it) }; if (log.isNotEmpty()) LogBox(log) }
                }
                fixDone?.takeIf { it.first == d }?.let { (_, msg) ->
                    Text(msg, Modifier.padding(top = Space.sm), color = MaterialTheme.colorScheme.primary, fontSize = TextSize.small)
                }
                if (installing == d && steps.isNotEmpty() && (running || steps.any { it.state == Step.State.Failed })) {
                    Column(Modifier.padding(top = Space.md), verticalArrangement = Arrangement.spacedBy(Space.md)) { steps.forEach { StepRow(it) }; if (log.isNotEmpty()) LogBox(log) }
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
            "Move your setup into ${target.label}: the files of the home folder, the projects, the agent logins and the settings. " +
                "Programs that you installed with the package manager are not copied: install them again here.",
            color = muted, fontSize = TextSize.small,
        )
        others.forEach { from ->
            Text("From ${from.label}", Modifier.padding(top = Space.md), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            Column(Modifier.fillMaxWidth().padding(top = Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                listOf(CopyWhat.Everything to "The whole setup", CopyWhat.Projects to "Projects only", CopyWhat.Logins to "Agent logins only").forEach { (what, label) ->
                    OutlinedButton({ ask = DistroAsk.Copy(from, what) }, Modifier.fillMaxWidth(), enabled = !copyBusy) { Text(label) }
                }
            }
        }
        if (copyBusy) {
            val s = ((copyNow - copyStarted) / 1000).coerceAtLeast(0)
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = Space.md))
            Text("Copying: %d:%02d, %d files".format(s / 60, s % 60, copyFiles), Modifier.padding(top = Space.xs), color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.small)
            OutlinedButton({ userland.cancelCopy() }, Modifier.padding(top = Space.xs)) { Text("Cancel") }
        }
        copyLine?.let { Text(it, Modifier.padding(top = Space.sm), color = muted, fontSize = TextSize.caption, maxLines = 3) }
    }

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
            is DistroAsk.Copy -> Triple(
                when (a.what) { CopyWhat.Everything -> "Copy the whole setup?"; CopyWhat.Projects -> "Copy the projects?"; CopyWhat.Logins -> "Copy the agent logins?" },
                "From ${a.from.label} into ${inUse?.label}. Files with the same name in ${inUse?.label} are replaced. Close the sessions first: an agent that runs can write over a copied file." +
                    // A login refreshes its token on use, and the old token stops working: two systems with one login sign each other out.
                    if (a.what != CopyWhat.Projects) " After the copy, use the agents only in ${inUse?.label}: the same login in two systems signs the other one out." else "",
                "Copy",
            )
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
                                app.meowttyd.close()
                                userland.stopAll()
                                userland.use(a.d)
                            }
                            restartApp(context)
                        }
                        is DistroAsk.Remove -> scope.launch { userland.remove(a.d); changes++ }
                        is DistroAsk.Copy -> {
                            val to = inUse ?: return@TextButton
                            copyBusy = true
                            copyFiles = 0
                            copyStarted = System.currentTimeMillis(); copyNow = copyStarted
                            copyLine = "Starting…"
                            scope.launch {
                                var shown = 0L
                                val error = userland.copyHome(a.from, to, a.what) { l ->
                                    // tar -v prints one name per file: count them, and show a name only 4 times a second.
                                    if (l.startsWith("Copying") || l == "Done") { copyLine = l; return@copyHome }
                                    copyFiles++
                                    val t = System.currentTimeMillis()
                                    if (t - shown > 250) { shown = t; copyLine = l }
                                }
                                copyBusy = false
                                copyLine = if (error != null) "Failed: $error" else {
                                    // Check the result: does Claude start in the target, and how new is its newest session?
                                    copyLine = "Copied $copyFiles files. Checking…"
                                    val check = withContext(Dispatchers.IO) {
                                        val out = StringBuilder()
                                        userland.runIn(to, "claude --version 2>&1 | head -1; ls -t .claude/projects/*/*.jsonl 2>/dev/null | head -1 | xargs -r stat -c 'Newest session: %y' | cut -c1-35") { out.appendLine(it) }
                                        out.toString().trim()
                                    }
                                    "Done: $copyFiles files.\n" + (if (check.isBlank()) "Claude does not start in ${to.label}." else "Claude: $check")
                                }
                            }
                        }
                    }
                }) { Text(ok) }
            },
            dismissButton = { TextButton({ ask = null }) { Text("Cancel") } },
        )
    }
}

/** Starts the app again in a fresh process: every part reads the system in use at its start. */
internal fun restartApp(context: Context) {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    context.startActivity(Intent.makeRestartActivityTask(intent.component))
    Runtime.getRuntime().exit(0)
}

/** Settings, Help, Setup guide: the keep-alive page of the first start, to check the permissions again. */
@Composable
internal fun ColumnScope.SetupGuidePanel(onLinux: () -> Unit) {
    Spacer(Modifier.height(Space.sm))
    KeepAliveItems()
}

/** Settings, Permissions. */
@Composable
internal fun PermissionsPanel() {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val userland = app.userland
    val scope = rememberCoroutineScope()
    var storage by remember { mutableStateOf(userland.phoneStorage) }
    if (LocalGlassStyle.current) GlassGroup(footer = "Shared Android storage at /sdcard: photos, downloads. The app restarts.") { row { PhoneStorageSwitch(storage) { storage = it; scope.launch { withContext(Dispatchers.IO) { app.services.stopAll(); app.meowttyd.close(); userland.stopAll(); userland.phoneStorage = it }; restartApp(context) } } } }
    else SwitchRow(
        "Agents can use phone storage",
        "Shared Android storage at /sdcard: photos, downloads. The app restarts.",
        storage,
    ) { on ->
        storage = on
        scope.launch {
            withContext(Dispatchers.IO) {
                app.services.stopAll()
                app.meowttyd.close()
                userland.stopAll()
                userland.phoneStorage = on
            }
            restartApp(context)
        }
    }
}

@Composable
private fun PhoneStorageSwitch(on: Boolean, onChange: (Boolean) -> Unit) = GlassToggleRow("Agents can use phone storage", checked = on, onChange = onChange)
