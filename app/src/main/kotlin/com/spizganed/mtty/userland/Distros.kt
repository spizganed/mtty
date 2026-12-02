package com.spizganed.mtty.userland
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
    var filesMissing by remember { mutableStateOf(false) }
    var copyLine by remember { mutableStateOf<String?>(null) }
    var copyBusy by remember { mutableStateOf(false) }
    var copyFiles by remember { mutableIntStateOf(0) }
    var copyStarted by remember { mutableLongStateOf(0L) }
    var copyNow by remember { mutableLongStateOf(0L) }
    // The clock of the copy: one tick a second, so the user sees that it runs.
    LaunchedEffect(copyBusy) { while (copyBusy) { copyNow = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
    // A remove or an install changes the state on disk: count to read it again.
    var changes by remember { mutableIntStateOf(0) }
    val installedSet = remember(changes, running) { Distro.entries.filter { userland.isInstalled(it) }.toSet() }

    GlassGroup(footer = if (filesMissing) "No Files app can open it. Install one, or open mtty Linux from the menu of any app that picks files." else null) {
        row {
            GlassRow("Open in System Files", icon = Icons.Rounded.FolderOpen, detail = "The Linux system and its home folder in the Files app.", chevron = true, enabled = inUse != null) {
                filesMissing = !openSystemFiles(context, "linux")
            }
        }
    }

    GlassGroup(header = "Systems") {
        Distro.ordered.filter { it.listed || it in installedSet }.forEach { d ->
            val installed = d in installedSet
            val now = d == inUse
            row {
                Column {
                    GlassRow(
                        d.label + if (d == Distro.RECOMMENDED) " (recommended)" else "", copy = false, leading = brandMark(d.brand),
                        detail = when { now -> "In use"; installing == d && running -> "Installing"; installed -> d.line; else -> "${d.size} MB" },
                        onLongClick = if (installed && !now && !running && !copyBusy) ({ ask = DistroAsk.Remove(d) }) else null,
                        trailing = {
                            val kind = when { now -> 0; installing == d && running -> 1; installed -> 2; else -> 3 }
                            androidx.compose.animation.Crossfade(kind, animationSpec = GlassMotion.fade(), label = "distroState") { k ->
                                when (k) {
                                    0 -> Icon(Icons.Rounded.CheckCircle, "In use", tint = glassPaletteOf().label)
                                    1 -> WorkingSpinner()
                                    2 -> GlassButton("Use", enabled = !running && !copyBusy) { ask = DistroAsk.Use(d) }
                                    else -> GlassButton("Install", icon = androidx.compose.material.icons.Icons.Rounded.Download, enabled = !running) { ask = DistroAsk.Install(d) }
                                }
                            }
                        },
                    )
                    val needsFix = installed && !(fixing == d && running) && remember(changes, running) { userland.needsModeFix(d) }
                    GlassReveal(needsFix) { Column {
                        GlassNote("An older version installed this system with wrong file modes. Fix them so that other users in it get the access of Linux. Downloads ${d.size} MB.")
                        Box(Modifier.padding(start = GlassTokens.margin, bottom = GlassTokens.gap)) {
                            GlassButton("Fix file modes", enabled = !running && !copyBusy) {
                                fixing = d; fixDone = null
                                scope.launch { val n = userland.fixModes(d); if (n != null) { fixDone = d to "Fixed $n files. New sessions use the new modes."; fixing = null }; changes++ }
                            }
                        }
                    } }
                    GlassReveal((fixing == d || installing == d) && steps.isNotEmpty() && (running || steps.any { it.state == Step.State.Failed })) {
                        Column(Modifier.padding(GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(Space.md)) { steps.forEach { StepRow(it, detail = log.isEmpty()) }; if (log.isNotEmpty()) LogBox(log) }
                    }
                    val doneText = rememberKept(fixDone?.takeIf { it.first == d }?.second)
                    GlassReveal(fixDone?.first == d) { GlassNote(doneText) }
                }
            }
            // Apple: a hidden action (the hold) also lives in the main interface.
            if (installed && !now) row { GlassActionRow("Remove ${d.label}", icon = androidx.compose.material.icons.Icons.Rounded.Delete, destructive = true, enabled = !running && !copyBusy) { ask = DistroAsk.Remove(d) } }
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
        GlassReveal(copyBusy) {
            val sec = ((copyNow - copyStarted) / 1000).coerceAtLeast(0)
            GlassGroup {
                row { GlassRow("Copying", detail = "%d:%02d, %d files".format(sec / 60, sec % 60, copyFiles), trailing = { WorkingSpinner() }) }
                row { GlassActionRow("Cancel", icon = androidx.compose.material.icons.Icons.Rounded.Close) { userland.cancelCopy() } }
            }
        }
        val copyText = rememberKept(copyLine)
        GlassReveal(copyLine != null) { GlassNote(copyText) }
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
                GlassAlertButton(ok, destructive = a is DistroAsk.Remove, main = a !is DistroAsk.Remove) {
                    ask = null
                    when (a) {
                        is DistroAsk.Install -> { installing = a.d; app.install(a.d) }
                        is DistroAsk.Use -> scope.launch {
                            withContext(Dispatchers.IO) {
                                app.services.stopAll()
                                app.mttyd.close()
                                userland.stopAll()
                                userland.use(a.d)
                            }
                            restartApp(context)
                        }
                        is DistroAsk.Remove -> scope.launch { userland.remove(a.d)?.let { fixDone = a.d to it }; changes++ }
                        is DistroAsk.Copy -> {
                            val to = inUse ?: return@GlassAlertButton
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
                }
            },
            dismissButton = { GlassAlertButton("Cancel") { ask = null } },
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

/**
 * The "Agents can use phone storage" row: the file flag and the Android "All files access" grant. It shows on only when both
 * are there: without the grant every folder in /sdcard reads as empty. With a Linux system in use the app restarts, so every
 * part reads the new binds; before the first install nothing runs, so the flag alone changes. The setup guide and
 * Settings, Permissions both show this row.
 */
@Composable
internal fun PhoneStorageToggle() {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val userland = app.userland
    val scope = rememberCoroutineScope()
    var storage by remember { mutableStateOf(userland.phoneStorage && hasAllFilesAccess()) }
    fun apply(on: Boolean) {
        storage = on
        if (userland.installed.value == null) { userland.phoneStorage = on; return }
        scope.launch { withContext(Dispatchers.IO) { app.services.stopAll(); app.mttyd.close(); userland.stopAll(); userland.phoneStorage = on }; restartApp(context) }
    }
    val askAccess = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (hasAllFilesAccess()) apply(true) }
    GlassToggleRow("Agents can use phone storage", detail = "Files in /sdcard: photos, downloads. Android asks for All files access.", checked = storage, icon = androidx.compose.material.icons.Icons.Rounded.SdStorage) { on ->
        if (on && !hasAllFilesAccess() && Build.VERSION.SDK_INT >= 30)
            try { askAccess.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))) }
            catch (_: android.content.ActivityNotFoundException) { openSystemPage(context, Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        else apply(on)
    }
}

/** Android 11 and later check "All files access" at each read of /sdcard. Older Android has no such grant. */
private fun hasAllFilesAccess() = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
