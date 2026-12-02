package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The running backup or restore. It lives in the app, not in the screen: the user can leave Settings and come back, and the
 * screen shows the same job. Only one job runs at a time.
 */
internal object BackupJob {
    data class State(val busy: Boolean = false, val text: String? = null, val failed: Boolean = false, val restored: Boolean = false, val canCancel: Boolean = false)

    val state = MutableStateFlow(State())
    @Volatile private var cancel = false

    /** Runs [work] in the app scope. [work] reports progress with [progress]. False when a job runs already. */
    fun start(app: App, label: String, canCancel: Boolean = false, work: suspend () -> String): Boolean {
        if (state.value.busy) return false
        cancel = false
        state.value = State(busy = true, text = label, canCancel = canCancel)
        app.scope.launch {
            state.value = try {
                State(text = withContext(Dispatchers.IO) { work() }, restored = state.value.restored)
            } catch (e: Exception) {
                if (cancel) State(text = "Cancelled. No file was kept.")
                else { Logs.e("Backup", label, e); State(text = e.message ?: e.toString(), failed = true) }
            }
        }
        return true
    }

    fun progress(text: String) {
        if (cancel) throw IOException("Cancelled.")
        state.value = state.value.copy(text = text)
    }

    fun markRestored() { state.value = state.value.copy(restored = true) }

    fun cancel() { cancel = true }
}

/** A time for the screen: "Today 14:03", "Yesterday 09:12" or "23 Nov 14:03". */
internal fun backupTime(ms: Long): String {
    val t = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    val clock = t.format(DateTimeFormatter.ofPattern("HH:mm"))
    val today = LocalDate.now()
    return when (t.toLocalDate()) {
        today -> "Today $clock"
        today.minusDays(1) -> "Yesterday $clock"
        else -> t.format(DateTimeFormatter.ofPattern("d MMM HH:mm"))
    }
}

private fun mb(bytes: Long) = "${bytes / (1 shl 20)} MB"

@Composable
internal fun BackupSettings() {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val userland = app.userland
    val distro = userland.installed.collectAsState().value
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    val job by BackupJob.state.collectAsState()

    var encrypt by remember { mutableStateOf(prefs.getBoolean("backupEncrypt", true)) }
    // The passphrase dialog: it opens when an encrypted backup starts. The passphrase is never stored.
    var asking by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf(prefs.getString("backupDir", null)?.let(Uri::parse)) }
    var backUpAfterPick by remember { mutableStateOf(false) }
    var lastFull by remember { mutableStateOf(prefs.getLong("lastFullBackup", 0L)) }
    var small by remember { mutableStateOf(SmallBackup.mode(context)) }
    var lastSmall by remember { mutableStateOf(SmallBackup.last(context)) }
    // The restore dialog: the file, its kind, the typed passphrase and the error of the last try.
    var restoreUri by remember { mutableStateOf<Uri?>(null) }
    var restoreKind by remember { mutableStateOf(RestoreKind.Encrypted) }
    var restorePass by remember { mutableStateOf("") }
    var restoreError by remember { mutableStateOf<String?>(null) }

    // Cloud (rclone in the Linux system): the remotes come from `rclone listremotes`, never from a config file.
    var rcloneHere by remember { mutableStateOf(CloudBackup.installed(context)) }
    var remotes by remember { mutableStateOf<List<String>?>(null) }
    var remote by remember { mutableStateOf(CloudBackup.remote(context)) }
    var cloudDir by remember { mutableStateOf(CloudBackup.dir(context)) }
    var cloudRepos by remember { mutableStateOf(CloudBackup.repos(context)) }
    var cloudAuto by remember { mutableStateOf(CloudBackup.auto(context)) }
    var lastCloud by remember { mutableStateOf(CloudBackup.last(context)) }
    var toCloud by remember { mutableStateOf(false) }
    var remoteMenu by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(rcloneHere, job.busy) {
        remotes = if (rcloneHere) withContext(Dispatchers.IO) { CloudBackup.listRemotes(context) } else emptyList()
        lastCloud = CloudBackup.last(context)
        if (remote !in (remotes ?: emptyList())) remote = remotes?.firstOrNull()?.also { CloudBackup.setRemote(context, it) }
    }

    val folderName = folder?.let { runCatching { DocumentsContract.getTreeDocumentId(it).substringAfter(':').ifEmpty { "Phone storage" } }.getOrNull() }
    val canWrite = folder?.let { f -> context.contentResolver.persistedUriPermissions.any { it.uri == f && it.isWritePermission } } == true

    fun backUp(tree: Uri, secret: CharArray?) {
        BackupJob.start(app, "Writing the backup", canCancel = true) {
            val r = context.contentResolver
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val name = "mtty-${java.time.LocalDateTime.now().toString().take(16).replace(':', '-')}.mttybak"
            val file = DocumentsContract.createDocument(r, parent, "application/octet-stream", name)
                ?: error("The folder does not take a new file. Pick another folder.")
            val warn = try {
                r.openOutputStream(file)!!.use { out -> Backup.export(context, out, secret) { BackupJob.progress("Writing the backup · ${mb(it)}") } }
            } catch (e: Exception) {
                Logs.tryLog("Backup", "delete of the half file") { DocumentsContract.deleteDocument(r, file) } // no half file stays in the folder
                throw e
            }
            val now = System.currentTimeMillis()
            prefs.edit().putLong("lastFullBackup", now).putString("lastFullBackupName", name).apply()
            lastFull = now
            "Saved $name in $folderName." + (warn?.let { " $it" } ?: "")
        }
    }
    fun backUpToCloud(secret: CharArray?) {
        BackupJob.start(app, "Writing the backup", canCancel = true) { CloudBackup.backUpNow(context, secret) { BackupJob.progress(it) } }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val after = backUpAfterPick
        backUpAfterPick = false
        if (uri == null) return@rememberLauncherForActivityResult
        val rw = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(uri, rw) }.onFailure { Logs.w("Backup", "no lasting access to the folder", it) }
        prefs.edit().putString("backupDir", uri.toString()).apply()
        folder = uri
        if (after) { if (encrypt) asking = true else backUp(uri, null) }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val head = runCatching { context.contentResolver.openInputStream(uri)!!.use { s -> ByteArray(8).also { s.read(it) } } }.getOrNull()
        restoreKind = when {
            head == null -> RestoreKind.Unreadable
            SmallBackup.isSmall(head) -> RestoreKind.Small
            Backup.isPlain(head) -> RestoreKind.Plain
            else -> RestoreKind.Encrypted
        }
        restorePass = ""; restoreError = null
        restoreUri = uri
    }

    fun start() {
        val f = folder
        when {
            !canWrite || f == null -> { backUpAfterPick = true; pickFolder.launch(null) }
            encrypt -> asking = true
            else -> backUp(f, null)
        }
    }
    val p = glassPaletteOf()

    // The status card: the last backup and the one main action. A running job shows its progress here.
    GlassGroup(footer = "One file with everything of the app: the Linux systems, projects, chats, logins and settings. A new phone restores it with no download.") {
        row {
            Column(Modifier.fillMaxWidth().padding(GlassTokens.margin), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                Icon(if (job.busy) Icons.Rounded.Sync else if (job.failed) Icons.Rounded.ErrorOutline else Icons.Rounded.SettingsBackupRestore, null,
                    Modifier.size(44.dp), tint = if (job.failed) androidx.compose.material3.MaterialTheme.colorScheme.error else p.secondary)
                Text(
                    when { job.busy -> job.text ?: "Working"; lastFull > 0 -> "Last backup ${backupTime(lastFull)}"; else -> "No backup yet" },
                    style = GlassTokens.title2, color = p.label, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Text(
                    when { distro == null -> "Install a Linux system first."; canWrite -> "To $folderName"; else -> "Pick a folder for the backup file." },
                    style = GlassTokens.footnote, color = p.secondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Spacer(Modifier.height(Space.sm))
                androidx.compose.animation.Crossfade(job.busy, animationSpec = GlassMotion.fade(), label = "backupBusy") { busy ->
                    if (busy) Column(Modifier.fillMaxWidth(), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                        GlassSpinner()
                        if (job.canCancel) GlassButton("Cancel", Modifier.fillMaxWidth(), icon = Icons.Rounded.Close) { BackupJob.cancel() }
                    } else GlassButton("Back Up Now", Modifier.fillMaxWidth(), icon = Icons.Rounded.Save, prominent = true, enabled = distro != null) { start() }
                }
            }
        }
    }
    // The result of the last job, under the card.
    val resultText = rememberKept(job.text)
    GlassReveal(!job.busy && job.text != null) { GlassNote(resultText, error = job.failed) }
    GlassReveal(job.restored) { GlassButton("Restart App", Modifier.fillMaxWidth(), icon = Icons.Rounded.RestartAlt, prominent = true) { restartApp(context) } }

    GlassGroup(header = "Options", footer = if (encrypt) "You type the passphrase when the backup starts. Keep it: nobody can recover it." else "Without encryption, anyone who gets the file can read your logins and keys.") {
        row { GlassRow("Folder", icon = Icons.Rounded.Folder, value = if (canWrite) folderName else "None yet", chevron = true, enabled = !job.busy) { pickFolder.launch(null) } }
        row {
            GlassToggleRow("Encrypt", "With a passphrase. Recommended: the file holds your logins.", encrypt, icon = Icons.Rounded.Lock, enabled = !job.busy) {
                encrypt = it; prefs.edit().putBoolean("backupEncrypt", it).apply()
            }
        }
    }

    GlassGroup(header = "Nightly", footer = "A small file with settings, chats and unpushed work, in the same folder, while the phone charges. No logins and no keys. The newest ${SmallBackup.KEEP} stay.") {
        row {
            GlassToggleRow("Nightly backup", if (lastSmall > 0) "Last ${backupTime(lastSmall)}" else null, small == SmallBackup.Mode.Auto, icon = Icons.Rounded.NightsStay, enabled = canWrite) { on ->
                small = if (on) SmallBackup.Mode.Auto else SmallBackup.Mode.Manual; SmallBackup.setMode(context, small)
            }
        }
    }

    GlassGroup(
        header = "Cloud",
        footer = if (!rcloneHere) "Cloud backup uses rclone in the Linux system. Set up a remote with rclone config in a terminal; mtty never reads its login."
        else "Any rclone remote works. Back Up Now sends the full backup (encrypted if you chose it). The overnight job sends the small backup: no logins, no keys. The newest ${CloudBackup.KEEP} stay.",
    ) {
        if (!rcloneHere) row {
            GlassActionRow("Install rclone", icon = Icons.Rounded.CloudUpload, enabled = distro != null && !job.busy) {
                BackupJob.start(app, "Installing rclone") {
                    CloudBackup.install(context) { BackupJob.progress("Installing rclone · ${it.take(80)}") }?.let { error(it) }
                    rcloneHere = true
                    "rclone is installed."
                }
            }
        } else {
            val list = remotes
            row {
                Box {
                    GlassRow("Remote", icon = Icons.Rounded.Cloud, value = remote ?: if (list == null) "Looking" else "None found", chevron = true, enabled = !list.isNullOrEmpty() && !job.busy) { remoteMenu = true }
                    GlassDropdownMenu(remoteMenu, { remoteMenu = false }) {
                        list?.forEach { r -> GlassMenuItem(r, Icons.Rounded.Cloud, trailing = if (r == remote) ({ Icon(Icons.Rounded.Check, null, Modifier.size(GlassTokens.pillIcon), tint = p.accent) }) else null) {
                            remote = r; CloudBackup.setRemote(context, r); remoteMenu = false
                        } }
                    }
                }
            }
            row {
                GlassField(cloudDir, { cloudDir = it; CloudBackup.setDir(context, it) }, Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap),
                    placeholder = { Text("Folder, for example ${CloudBackup.DEFAULT_DIR}") }, singleLine = true, enabled = !job.busy)
            }
            row { GlassToggleRow("Sync Repos", "~/projects without .git/objects/tmp, build, node_modules and .venv*.", cloudRepos, icon = Icons.Rounded.Folder, enabled = !job.busy) { cloudRepos = it; CloudBackup.setRepos(context, it) } }
            row {
                GlassToggleRow("Auto Backup Overnight", "Wi-Fi and charging.${if (lastCloud > 0) " Last ${backupTime(lastCloud)}." else ""}", cloudAuto, icon = Icons.Rounded.NightsStay, enabled = remote != null) {
                    cloudAuto = it; CloudBackup.schedule(context, it)
                }
            }
            row {
                GlassActionRow("Back Up Now", icon = Icons.Rounded.CloudUpload, enabled = remote != null && distro != null && !job.busy) {
                    if (encrypt) { toCloud = true; asking = true } else backUpToCloud(null)
                }
            }
        }
    }

    GlassGroup(header = "Restore", footer = "A full or a nightly backup. All sessions stop, files with the same name are replaced, and the app starts again.") {
        row { GlassActionRow("Restore From File", icon = Icons.Rounded.SettingsBackupRestore, enabled = !job.busy) { pickFile.launch(arrayOf("*/*")) } }
    }

    if (asking) PassphraseDialog(onCancel = { asking = false; toCloud = false }) { secret ->
        asking = false
        if (toCloud) { toCloud = false; backUpToCloud(secret) } else folder?.let { backUp(it, secret) }
    }

    restoreUri?.let { uri ->
        val blocked = when {
            restoreKind == RestoreKind.Unreadable -> "The file cannot be read. Pick it again."
            restoreKind == RestoreKind.Small && distro == null -> "Install a Linux system first, then restore the small backup."
            else -> null
        }
        AlertDialog(
            onDismissRequest = { restoreUri = null },
            title = { Text(if (restoreKind == RestoreKind.Small) "Restore This Small Backup?" else "Restore This Backup?") },
            text = {
                Column {
                    Text(blocked ?: "All sessions stop. Files with the same name are replaced.")
                    when {
                        blocked != null -> {}
                        restoreKind == RestoreKind.Small -> Text("Settings, agent files and chats go back into the Linux system. The file has no logins and no keys: sign in to the agents again.", Modifier.padding(top = Space.sm))
                        restoreKind == RestoreKind.Plain -> Text("This backup has no passphrase.", Modifier.padding(top = Space.sm))
                        else -> GlassField(
                            restorePass, { restorePass = it; restoreError = null }, Modifier.fillMaxWidth().padding(top = Space.lg),
                            placeholder = { Text("Passphrase of the backup") }, singleLine = true, isError = restoreError != null,
                            supportingText = restoreError?.let { e -> { Text(e) } },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false), visualTransformation = PasswordVisualTransformation(),
                        )
                    }
                }
            },
            confirmButton = {
                GlassAlertButton("Restore", main = true, enabled = blocked == null && (restoreKind != RestoreKind.Encrypted || restorePass.isNotEmpty()), onClick = {
                    val kind = restoreKind
                    val typedPass = restorePass
                    restoreUri = null
                    if (kind == RestoreKind.Small) BackupJob.start(app, "Restoring the small backup") {
                        val d = distro ?: error("Install a Linux system first, then restore the small backup.")
                        val warn = context.contentResolver.openInputStream(uri)!!.use { SmallBackup.restore(context, d, it) { userland.stopAll() } }
                        BackupJob.markRestored()
                        "Restored. Start the app again." + (warn?.let { " $it" } ?: "")
                    } else BackupJob.start(app, "Checking the backup") {
                        val secret = if (kind == RestoreKind.Plain) CharArray(0) else Backup.passphraseFor({ context.contentResolver.openInputStream(uri)!! }, typedPass)
                        val warn = try {
                            context.contentResolver.openInputStream(uri)!!.use { input ->
                                Backup.import(context, distro, input, secret, beforeWrite = { userland.stopAll() }) { BackupJob.progress("Restoring · ${mb(it)}") }
                            }
                        } catch (e: IOException) {
                            // A wrong passphrase changes nothing on the phone: the dialog opens again for a new try.
                            if (e.message?.startsWith("Wrong passphrase") == true) withContext(Dispatchers.Main) { restoreError = e.message; restorePass = typedPass; restoreKind = kind; restoreUri = uri }
                            throw e
                        }
                        BackupJob.markRestored()
                        "Restored. Start the app again." + (warn?.let { " $it" } ?: "")
                    }
                })
            },
            dismissButton = { GlassAlertButton("Cancel") { restoreUri = null } },
        )
    }
}

private enum class RestoreKind { Encrypted, Plain, Small, Unreadable }

/** Asks for the passphrase of a new backup, twice. The text without the spaces at its ends counts (Backup.passphraseFor). */
@Composable
private fun PassphraseDialog(onCancel: () -> Unit, onOk: (CharArray) -> Unit) {
    var pass by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    val typed = pass.trim()
    val short = pass.isNotEmpty() && typed.length < Backup.MIN_PASS
    val differs = again.isNotEmpty() && again.trim() != typed
    val ok = typed.length >= Backup.MIN_PASS && again.trim() == typed
    val look = if (show) VisualTransformation.None else PasswordVisualTransformation()
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Passphrase") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                Text("It encrypts the backup. Nobody can recover it.")
                GlassField(
                    pass, { pass = it }, Modifier.fillMaxWidth(), placeholder = { Text("Passphrase") }, singleLine = true, visualTransformation = look, isError = short,
                    trailingIcon = { GlassIconButton(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (show) "Hide the passphrase" else "Show the passphrase", { show = !show }) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                    supportingText = if (short) { { Text("At least ${Backup.MIN_PASS} characters.") } } else null,
                )
                GlassField(
                    again, { again = it }, Modifier.fillMaxWidth(), placeholder = { Text("Passphrase again") }, singleLine = true, visualTransformation = look, isError = differs,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    supportingText = if (differs) { { Text("The two differ.") } } else null,
                )
            }
        },
        confirmButton = { GlassAlertButton("Back Up", main = true, enabled = ok) { onOk(typed.toCharArray()) } },
        dismissButton = { GlassAlertButton("Cancel", onClick = onCancel) },
    )
}
