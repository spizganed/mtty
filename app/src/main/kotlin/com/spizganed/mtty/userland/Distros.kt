package com.spizganed.mtty.userland
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a confirm dialog of the Linux System page asks for. */
private sealed interface DistroAsk {
    data object Install : DistroAsk
    data class Use(val d: Distro) : DistroAsk
    data class Remove(val d: Distro) : DistroAsk
    data class Copy(val from: Distro, val what: CopyWhat) : DistroAsk
}

/**
 * Settings, Advanced, Linux System: Ubuntu, its files and the fix of its file modes. A phone with an older system (Debian,
 * Fedora, Arch) sees that one too, with the way to Ubuntu: install it, use it (all sessions end and the app starts again),
 * copy the files, remove the old one.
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
    var done by remember { mutableStateOf<String?>(null) }
    var filesMissing by remember { mutableStateOf(false) }
    var copyNow by remember { mutableLongStateOf(0L) }
    // The clock of the copy: one tick a second, so the user sees that it runs.
    LaunchedEffect(CopyJob.busy) { while (CopyJob.busy) { copyNow = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
    // A remove or an install changes the state on disk: count to read it again.
    var changes by remember { mutableIntStateOf(0) }
    val systems = remember(changes, running) { Distro.entries.filter { userland.isInstalled(it) } }
    val old = systems - Distro.Ubuntu
    val idle = !running && !CopyJob.busy

    UiGroup(
        footer = when {
            filesMissing -> "No Files app found."
            inUse in old -> "Ubuntu is now default; ${inUse?.label} keeps working."
            else -> null
        },
    ) {
        systems.forEach { d ->
            row {
                UiRow(d.label, copy = false, leading = brandMark(d.brand), detail = if (d == inUse) "In use" else null, trailing = {
                    if (d == inUse) InstalledMark() else UiButton("Use", small = true, enabled = idle) { ask = DistroAsk.Use(d) }
                })
            }
            if (d != inUse) row { UiActionRow("Remove ${d.label}", icon = Icons.Rounded.Delete, destructive = true, enabled = idle) { ask = DistroAsk.Remove(d) } }
        }
        if (Distro.Ubuntu !in systems) row { UiActionRow("Install Ubuntu", icon = Icons.Rounded.Download, enabled = idle) { ask = DistroAsk.Install } }
        row {
            UiRow("Open in Files", icon = UiIcons.Folder, chevron = true, enabled = inUse != null) {
                filesMissing = !openSystemFiles(context, "linux")
            }
        }
    }
    UiReveal(!running && remember(changes, running) { userland.needsModeFix() }) { Column {
        UiNote("Fixes old file permissions. Downloads 35 MB.")
        Box(Modifier.padding(start = UiTokens.margin, bottom = UiTokens.gap)) {
            UiButton("Fix File Modes", small = true, enabled = idle) {
                done = null
                scope.launch { userland.fixModes()?.let { done = "Fixed $it files. Applies to new chats." }; changes++ }
            }
        }
    } }
    // The install or the mode fix.
    UiReveal(steps.isNotEmpty() && (running || steps.any { it.state == Step.State.Failed })) {
        Column(Modifier.padding(UiTokens.margin), verticalArrangement = Arrangement.spacedBy(Space.md)) {
            steps.forEach { StepRow(it) }
            steps.firstOrNull { it.state == Step.State.Failed }?.takeIf { !running }?.let { s -> UiGroup { row { UiFailedRow("Install Log", logOf(s.detail.ifEmpty { null }, log)) } } }
        }
    }
    val doneText = rememberKept(done)
    UiReveal(done != null) { UiNote(doneText) }
    if (inUse == Distro.Ubuntu && old.isNotEmpty()) {
        old.forEach { from ->
            UiGroup(header = "Copy from ${from.label}", footer = if (from == old.last()) "Installed packages are not copied." else null) {
                listOf(CopyWhat.Everything to "Everything", CopyWhat.Projects to "Projects", CopyWhat.Logins to "Agent logins").forEach { (what, label) ->
                    row { UiActionRow(label, enabled = idle) { ask = DistroAsk.Copy(from, what) } }
                }
            }
        }
        UiReveal(CopyJob.busy) {
            val sec = ((copyNow - CopyJob.started) / 1000).coerceAtLeast(0)
            UiGroup {
                row { UiRow("Copying", detail = "%d:%02d, %d files".format(sec / 60, sec % 60, CopyJob.files), trailing = { WorkingSpinner() }) }
                row { UiActionRow("Cancel", icon = UiIcons.Close) { userland.cancelCopy() } }
            }
        }
        val copyText = rememberKept(CopyJob.line)
        UiReveal(CopyJob.line != null) { UiNote(copyText) }
    }
    ask?.let { a ->
        val (title, text, ok) = when (a) {
            DistroAsk.Install -> Triple(
                "Install Ubuntu?",
                "Downloads 35 MB, takes 5–20 min.",
                "Install",
            )
            is DistroAsk.Use -> Triple(
                "Use ${a.d.label}?",
                "Stops all chats and restarts the app.",
                "Use and Restart",
            )
            is DistroAsk.Remove -> Triple("Remove ${a.d.label}?", "Deletes all files and projects inside.", "Remove")
            is DistroAsk.Copy -> Triple(
                when (a.what) { CopyWhat.Everything -> "Copy Everything?"; CopyWhat.Projects -> "Copy Projects?"; CopyWhat.Logins -> "Copy Agent Logins?" },
                if (a.what != CopyWhat.Projects) "Overwrites matching files; shared logins sign out." else "Overwrites matching files in Ubuntu.",
                "Copy",
            )
        }
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text(title) },
            text = { Text(text) },
            confirmButton = {
                UiAlertButton(ok, destructive = a is DistroAsk.Remove, main = a !is DistroAsk.Remove) {
                    ask = null
                    when (a) {
                        DistroAsk.Install -> { done = null; app.install(Distro.Ubuntu) }
                        is DistroAsk.Use -> scope.launch {
                            withContext(Dispatchers.IO) {
                                app.stopLinux()
                                userland.use(a.d)
                            }
                            restartApp(context)
                        }
                        is DistroAsk.Remove -> scope.launch { done = userland.remove(a.d); changes++ }
                        is DistroAsk.Copy -> {
                            CopyJob.busy = true
                            CopyJob.files = 0
                            CopyJob.started = System.currentTimeMillis(); copyNow = CopyJob.started
                            CopyJob.line = "Starting…"
                            app.scope.launch {
                                var shown = 0L
                                val error = userland.copyHome(a.from, Distro.Ubuntu, a.what) { l ->
                                    // tar -v prints one name per file: count them, and show a name only 4 times a second.
                                    if (l.startsWith("Copying") || l == "Done") { CopyJob.line = l; return@copyHome }
                                    CopyJob.files++
                                    val t = System.currentTimeMillis()
                                    if (t - shown > 250) { shown = t; CopyJob.line = l }
                                }
                                CopyJob.busy = false
                                CopyJob.line = if (error != null) "Failed: $error" else {
                                    // Check the result: does Claude start in the target, and how new is its newest session?
                                    CopyJob.line = "Copied ${CopyJob.files} files. Checking…"
                                    val check = withContext(Dispatchers.IO) {
                                        val out = StringBuilder()
                                        userland.runIn(Distro.Ubuntu, "claude --version 2>&1 | head -1; ls -t .claude/projects/*/*.jsonl 2>/dev/null | head -1 | xargs -r stat -c 'Newest session: %y' | cut -c1-35") { out.appendLine(it) }
                                        out.toString().trim()
                                    }
                                    "Done: ${CopyJob.files} files.\n" + (if (check.isBlank()) "Claude failed to start." else "Claude: $check")
                                }
                            }
                        }
                    }
                }
            },
            dismissButton = { UiAlertButton("Cancel") { ask = null } },
        )
    }
}

/** Starts the app again in a fresh process: every part reads the system in use at its start. */
internal fun restartApp(context: Context) {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    context.startActivity(Intent.makeRestartActivityTask(intent.component))
    Runtime.getRuntime().exit(0)
}

/**
 * The "Agents can use phone storage" row: the file flag and the Android "All files access" grant. It shows on only when both
 * are there: without the grant every folder in /sdcard reads as empty. With a Linux system in use the app restarts, so every
 * part reads the new binds; before the first install nothing runs, so the flag alone changes. The first-start guide and
 * Settings, Phone access both show this row.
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
        scope.launch { withContext(Dispatchers.IO) { app.stopLinux(); userland.phoneStorage = on }; restartApp(context) }
    }
    val askAccess = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (hasAllFilesAccess()) apply(true) }
    UiToggleRow("Phone storage", detail = "All files access for /sdcard.", checked = storage, icon = androidx.compose.material.icons.Icons.Rounded.SdStorage) { on ->
        if (on && !hasAllFilesAccess() && Build.VERSION.SDK_INT >= 30)
            try { askAccess.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))) }
            catch (_: android.content.ActivityNotFoundException) { openSystemPage(context, Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        else apply(on)
    }
}

/** Android 11 and later check "All files access" at each read of /sdcard. Older Android has no such grant. */
private fun hasAllFilesAccess() = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

/** The copy between two systems. It belongs to the app, not to the page: a page that opens again shows it, with its Cancel. */
private object CopyJob {
    var line by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var files by mutableIntStateOf(0)
    var started by mutableLongStateOf(0L)
}
