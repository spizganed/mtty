package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.History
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
import kotlinx.coroutines.flow.update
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
    data class State(val busy: Boolean = false, val text: String? = null, val failed: Boolean = false, val canCancel: Boolean = false, /** What the job did, for the log of a failure. */ val log: List<String> = emptyList())

    private const val LOG_LINES = 200
    val state = MutableStateFlow(State())
    @Volatile private var cancel = false
    val cancelled get() = cancel
    @Volatile private var process: Process? = null
    private var app: App? = null

    /** Runs [work] in the app scope. [work] reports progress with [progress]. False when a job runs already. */
    @Synchronized fun start(app: App, label: String, canCancel: Boolean = false, work: suspend () -> String): Boolean {
        if (state.value.busy) return false
        cancel = false
        process = null
        this.app = app
        state.value = State(busy = true, text = label, canCancel = canCancel)
        app.scope.launch {
            state.value = try {
                State(text = withContext(Dispatchers.IO) { work() })
            } catch (e: Exception) {
                if (cancel) State(text = "Canceled.")
                else { Logs.e("Backup", label, e); State(text = e.message ?: e.toString(), failed = true, log = state.value.log + Logs.redact(e.stackTraceToString()).trimEnd().lines()) }
            }
        }
        return true
    }

    fun progress(text: String) {
        if (cancel) throw IOException("Canceled.")
        state.update { it.copy(text = text, log = (it.log + text).takeLast(LOG_LINES)) }
    }

    /** The program that the job runs now (rclone): a cancel ends it. A flag alone waits for its next line, and leaves it running. */
    fun started(p: Process) { process = p; if (cancel) kill() }

    fun cancel() { cancel = true; kill() }

    private fun kill() {
        val a = app ?: return
        val p = process ?: return
        a.scope.launch(Dispatchers.IO) { a.userland.killTree(p) }
    }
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
    var nightTo by remember { mutableStateOf(NightTo.entries.firstOrNull { it.name == prefs.getString(NIGHT_TO, null) } ?: NightTo.Folder) }
    var nightMenu by remember { mutableStateOf(false) }
    var toCloud by remember { mutableStateOf(false) }
    var remoteMenu by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(rcloneHere, job.busy) {
        remotes = if (rcloneHere) withContext(Dispatchers.IO) { CloudBackup.listRemotes(context) } else emptyList()
        lastCloud = CloudBackup.last(context)
        // A chosen remote that is gone stays chosen: the nightly backup must not go to another one without a word.
        if (remote == null) remote = remotes?.firstOrNull()?.also { CloudBackup.setRemote(context, it) }
    }

    val folderName = folder?.let { runCatching { DocumentsContract.getTreeDocumentId(it).substringAfter(':').ifEmpty { "Phone storage" } }.getOrNull() }
    val canWrite = folder?.let { f -> context.contentResolver.persistedUriPermissions.any { it.uri == f && it.isWritePermission } } == true

    fun backUp(tree: Uri, secret: CharArray?) {
        BackupJob.start(app, "Backing up…", canCancel = true) {
            val r = context.contentResolver
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val name = "mtty-${java.time.LocalDateTime.now().toString().take(16).replace(':', '-')}.mttybak"
            val file = DocumentsContract.createDocument(r, parent, "application/octet-stream", name)
                ?: error("Cannot write to this folder.")
            val warn = try {
                r.openOutputStream(file)!!.use { out -> Backup.export(context, out, secret) { BackupJob.progress("Backing up · ${mb(it)}") } }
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
        BackupJob.start(app, "Backing up…", canCancel = true) { CloudBackup.backUpNow(context, secret) { BackupJob.progress(it) } }
    }
    /** Just before a restore writes. An install writes the same folders. */
    fun stopForRestore() {
        if (userland.running.value) throw IOException("Wait for the install to finish.")
        app.stopLinux()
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
        // The file can come from a cloud: its first bytes can take a while.
        app.scope.launch {
            val head = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openInputStream(uri)!!.use { s -> ByteArray(8).also { java.io.DataInputStream(s).readFully(it) } } }.getOrNull() }
            restoreKind = when {
                head == null -> RestoreKind.Unreadable
                SmallBackup.isSmall(head) -> RestoreKind.Small
                Backup.isPlain(head) -> RestoreKind.Plain
                else -> RestoreKind.Encrypted
            }
            restorePass = ""; restoreError = null
            restoreUri = uri
        }
    }

    fun start() {
        val f = folder
        when {
            !canWrite || f == null -> { backUpAfterPick = true; pickFolder.launch(null) }
            encrypt -> asking = true
            else -> backUp(f, null)
        }
    }
    val p = uiPaletteOf()

    // The status group: the last backup and the main action. A running job shows its progress here.
    val unfinished = remember(job) { Backup.unfinished(context) }
    UiGroup {
        row {
            UiRow(
                when { job.busy -> job.text ?: "Working…"; lastFull > 0 -> "Last backup ${backupTime(lastFull)}"; else -> "No backup yet" },
                detail = when { distro == null -> "Install Ubuntu first."; canWrite -> "To $folderName"; else -> "Pick a folder." },
                icon = if (job.busy) Icons.Rounded.Sync else if (job.failed) Icons.Rounded.ErrorOutline else Icons.Rounded.SettingsBackupRestore,
                copy = false,
                trailing = if (job.busy) ({ UiSpinner() }) else null,
            )
        }
        if (job.busy) {
            if (job.canCancel) row { UiActionRow("Cancel", icon = UiIcons.Close, destructive = true) { BackupJob.cancel() } }
        } else {
            row {
                if (job.failed) UiFailedRow("Backup Log", job.log, job.text, "Back Up".takeIf { distro != null && !userland.halted }) { start() }
                else UiActionRow("Back Up Now", icon = Icons.Rounded.Save, enabled = distro != null) { start() }
            }
        }
        if (!job.busy && !userland.halted && unfinished)
            row { UiRow("Last restore unfinished", icon = Icons.Rounded.ErrorOutline, detail = "Restore again to fix mixed files.") }
        // After a restore, also after one that failed while it wrote.
        if (!job.busy && userland.halted) {
            row { UiActionRow("Restart App", icon = Icons.Rounded.RestartAlt) { restartApp(context) } }
        }
    }
    // The result of the last job, under the group.
    val resultText = rememberKept(job.text)
    UiReveal(!job.busy && job.text != null && !job.failed) { UiNote(resultText) }

    UiGroup(header = "Options", footer = if (encrypt) null else "No password: sign-ins are exposed, mtty keys left out.") {
        row { UiRow("Folder", icon = UiIcons.Folder, value = if (canWrite) folderName else "None", chevron = true, enabled = !job.busy) { pickFolder.launch(null) } }
        row {
            UiToggleRow("Encrypt", null, encrypt, icon = UiIcons.Lock, enabled = !job.busy) {
                encrypt = it; prefs.edit().putBoolean("backupEncrypt", it).apply()
            }
        }
    }

    // One switch for the night. It writes the small file to the places that the user picked: the folder, the cloud or both.
    fun night(on: Boolean, to: NightTo) {
        prefs.edit().putString(NIGHT_TO, to.name).apply(); nightTo = to
        small = if (on && to != NightTo.Cloud) SmallBackup.Mode.Auto else SmallBackup.Mode.Manual; SmallBackup.setMode(context, small)
        cloudAuto = on && to != NightTo.Folder; CloudBackup.schedule(context, cloudAuto)
    }
    val nightOn = small == SmallBackup.Mode.Auto || cloudAuto
    val places = NightTo.entries.filter { (it == NightTo.Cloud || canWrite) && (it == NightTo.Folder || remote != null) }
    // On: what runs now. Off: the last pick, while its places are still there.
    val to = when { small == SmallBackup.Mode.Auto && cloudAuto -> NightTo.Both; cloudAuto -> NightTo.Cloud; small == SmallBackup.Mode.Auto -> NightTo.Folder; else -> nightTo.takeIf { it in places } ?: places.firstOrNull() }
    val lastNight = maxOf(lastSmall, lastCloud)
    UiGroup(header = "Nightly", footer = "No sign-ins or keys; use Back Up Now.") {
        row {
            UiToggleRow("Auto backup", if (to == null) "Pick a folder or cloud first." else if (lastNight > 0) "Last ${backupTime(lastNight)}" else null, nightOn, icon = Icons.Rounded.NightsStay, enabled = to != null || nightOn) { on -> night(on, to ?: NightTo.Folder) }
        }
        if (to != null && (places.size > 1 || to !in places)) row {
            Box {
                UiRow("Where", value = to.label, icon = Icons.Rounded.Save, chevron = true) { nightMenu = true }
                UiDropdownMenu(nightMenu, { nightMenu = false }, end = true) { places.forEach { n -> UiMenuItem(n.label, if (n == NightTo.Folder) UiIcons.Folder else Icons.Rounded.Cloud, trailing = if (n == to) ({ Icon(Icons.Rounded.Check, null, Modifier.size(UiTokens.pillIcon), tint = p.accent) }) else null) { night(nightOn, n); nightMenu = false } } }
            }
        }
    }

    UiGroup(
        header = "Cloud",
        footer = if (rcloneHere) "Keeps the newest ${CloudBackup.KEEP} files." else null,
    ) {
        if (!rcloneHere) row {
            UiActionRow("Install rclone", icon = Icons.Rounded.CloudUpload, enabled = distro != null && !job.busy) {
                BackupJob.start(app, "Installing rclone…") {
                    CloudBackup.install(context) { BackupJob.progress("Installing rclone · ${it.take(80)}") }?.let { error(it) }
                    rcloneHere = true
                    "rclone installed."
                }
            }
        } else {
            val list = remotes
            row {
                Box {
                    UiRow("Remote", icon = Icons.Rounded.Cloud, value = remote?.let { if (list != null && it !in list) "$it missing" else it } ?: if (list == null) "Checking…" else "None", chevron = true, enabled = !list.isNullOrEmpty() && !job.busy) { remoteMenu = true }
                    UiDropdownMenu(remoteMenu, { remoteMenu = false }, end = true) {
                        list?.forEach { r -> UiMenuItem(r, Icons.Rounded.Cloud, trailing = if (r == remote) ({ Icon(Icons.Rounded.Check, null, Modifier.size(UiTokens.pillIcon), tint = p.accent) }) else null) {
                            remote = r; CloudBackup.setRemote(context, r); remoteMenu = false
                        } }
                    }
                }
            }
            row {
                UiField(cloudDir, { cloudDir = it; CloudBackup.setDir(context, it) }, Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = UiTokens.gap),
                    placeholder = { Text(CloudBackup.DEFAULT_DIR) }, singleLine = true, enabled = !job.busy)
            }
            row { UiToggleRow("Sync repos", null, cloudRepos, icon = UiIcons.Folder, enabled = !job.busy) { cloudRepos = it; CloudBackup.setRepos(context, it) } }
            row {
                UiActionRow("Back Up Now", icon = Icons.Rounded.CloudUpload, enabled = remote != null && list?.contains(remote) == true && distro != null && !job.busy) {
                    if (encrypt) { toCloud = true; asking = true } else backUpToCloud(null)
                }
            }
        }
    }

    UiGroup(header = "Restore") {
        row { UiActionRow("Restore From File", icon = Icons.Rounded.SettingsBackupRestore, enabled = !job.busy) { pickFile.launch(arrayOf("*/*")) } }
    }

    if (asking) PassphraseDialog(onCancel = { asking = false; toCloud = false }) { secret ->
        asking = false
        if (toCloud) { toCloud = false; backUpToCloud(secret) } else folder?.let { backUp(it, secret) }
    }

    restoreUri?.let { uri ->
        val blocked = when {
            restoreKind == RestoreKind.Unreadable -> "Cannot read this file."
            restoreKind == RestoreKind.Small && distro == null -> "Install Ubuntu first."
            else -> null
        }
        AlertDialog(
            onDismissRequest = { restoreUri = null },
            title = { Text(if (restoreKind == RestoreKind.Small) "Restore Small Backup?" else "Restore Backup?") },
            text = {
                Column {
                    Text(blocked ?: "Stops all chats and replaces matching files.")
                    when {
                        blocked != null -> {}
                        restoreKind == RestoreKind.Small -> Text("No sign-ins or keys included.", Modifier.padding(top = Space.sm))
                        restoreKind == RestoreKind.Plain -> Text("No password set.", Modifier.padding(top = Space.sm))
                        else -> UiField(
                            restorePass, { restorePass = it; restoreError = null }, Modifier.fillMaxWidth().padding(top = Space.lg),
                            placeholder = { Text("Password") }, singleLine = true, isError = restoreError != null,
                            supportingText = restoreError?.let { e -> { Text(e) } },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false), visualTransformation = PasswordVisualTransformation(),
                        )
                    }
                }
            },
            confirmButton = {
                UiAlertButton("Restore", main = true, enabled = blocked == null && (restoreKind != RestoreKind.Encrypted || restorePass.isNotEmpty()), onClick = {
                    val kind = restoreKind
                    val typedPass = restorePass
                    restoreUri = null
                    if (kind == RestoreKind.Small) BackupJob.start(app, "Restoring…") {
                        val d = distro ?: error("Install Ubuntu first.")
                        val warn = SmallBackup.restore(context, d, { context.contentResolver.openInputStream(uri)!! }) { stopForRestore() }
                        "Restored. Restart the app." + (warn?.let { " $it" } ?: "")
                    } else BackupJob.start(app, "Checking backup…") {
                        val secret = if (kind == RestoreKind.Plain) CharArray(0) else Backup.passphraseFor({ context.contentResolver.openInputStream(uri)!! }, typedPass)
                        val warn = try {
                            Backup.import(context, distro, { context.contentResolver.openInputStream(uri)!! }, secret, beforeWrite = { stopForRestore() }) { pass, n -> BackupJob.progress("$pass · ${mb(n)}") }
                        } catch (e: IOException) {
                            // A wrong passphrase changes nothing on the phone: the dialog opens again for a new try.
                            if (e.message?.startsWith("Wrong password") == true) withContext(Dispatchers.Main) { restoreError = e.message; restorePass = typedPass; restoreKind = kind; restoreUri = uri }
                            throw e
                        }
                        "Restored. Restart the app." + (warn?.let { " $it" } ?: "")
                    }
                })
            },
            dismissButton = { UiAlertButton("Cancel") { restoreUri = null } },
        )
    }
}

/** Where the backup of the night goes. */
private enum class NightTo(val label: String) { Folder("Folder"), Cloud("Cloud"), Both("Both") }
private const val NIGHT_TO = "backup.night"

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
        title = { Text("Password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                Text("Cannot be recovered.")
                UiField(
                    pass, { pass = it }, Modifier.fillMaxWidth(), placeholder = { Text("Password") }, singleLine = true, visualTransformation = look, isError = short,
                    trailingIcon = { UiIconButton(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (show) "Hide password" else "Show password", { show = !show }) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                    supportingText = if (short) { { Text("At least ${Backup.MIN_PASS} characters.") } } else null,
                )
                UiField(
                    again, { again = it }, Modifier.fillMaxWidth(), placeholder = { Text("Confirm password") }, singleLine = true, visualTransformation = look, isError = differs,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    supportingText = if (differs) { { Text("Passwords do not match.") } } else null,
                )
            }
        },
        confirmButton = { UiAlertButton("Back Up", main = true, enabled = ok) { onOk(typed.toCharArray()) } },
        dismissButton = { UiAlertButton("Cancel", onClick = onCancel) },
    )
}
