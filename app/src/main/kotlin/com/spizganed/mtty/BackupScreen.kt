package com.spizganed.mtty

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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
    var pass by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }
    var withModels by remember { mutableStateOf(false) }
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

    // The passphrase without the spaces at its ends: a phone keyboard adds one after a word (Backup.passphraseFor).
    val typed = pass.trim()
    val passOk = !encrypt || (typed.length >= Backup.MIN_PASS && typed == again.trim())
    val folderName = folder?.let { runCatching { DocumentsContract.getTreeDocumentId(it).substringAfter(':').ifEmpty { "Phone storage" } }.getOrNull() }
    val canWrite = folder?.let { f -> context.contentResolver.persistedUriPermissions.any { it.uri == f && it.isWritePermission } } == true

    fun backUp(tree: Uri) {
        val secret = if (encrypt) typed.toCharArray() else null
        BackupJob.start(app, "Writing the backup", canCancel = true) {
            val r = context.contentResolver
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val name = "mtty-${java.time.LocalDateTime.now().toString().take(16).replace(':', '-')}.mttybak"
            val file = DocumentsContract.createDocument(r, parent, "application/octet-stream", name)
                ?: error("The folder does not take a new file. Pick another folder.")
            val warn = try {
                r.openOutputStream(file)!!.use { out -> Backup.export(context, out, secret, withModels) { BackupJob.progress("Writing the backup · ${mb(it)}") } }
            } catch (e: Exception) {
                runCatching { DocumentsContract.deleteDocument(r, file) } // no half file stays in the folder
                throw e
            }
            val now = System.currentTimeMillis()
            prefs.edit().putLong("lastFullBackup", now).putString("lastFullBackupName", name).apply()
            lastFull = now
            "Saved $name in $folderName." + (warn?.let { " $it" } ?: "")
        }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val after = backUpAfterPick
        backUpAfterPick = false
        if (uri == null) return@rememberLauncherForActivityResult
        val rw = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(uri, rw) }.onFailure { Logs.w("Backup", "no lasting access to the folder", it) }
        prefs.edit().putString("backupDir", uri.toString()).apply()
        folder = uri
        if (after) backUp(uri)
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

    // Full backup ----------------------------------------------------------------------------------------------------
    GlassGroup(
        header = "Full Backup",
        footer = "One file with everything of the app: the Linux systems, projects, chats, logins and settings. " +
            if (encrypt) "Keep the passphrase: nobody can recover it." else "Without a passphrase, anyone who gets the file can read your logins and keys.",
    ) {
        row { GlassRow("Folder", icon = Icons.Rounded.Folder, value = if (canWrite) folderName else "None yet", chevron = true, enabled = !job.busy) { pickFolder.launch(null) } }
        row {
            GlassToggleRow("Passphrase", "Encrypts the file. Recommended: it holds your logins.", encrypt, icon = Icons.Rounded.Lock, enabled = !job.busy) {
                encrypt = it; prefs.edit().putBoolean("backupEncrypt", it).apply()
            }
        }
        if (encrypt) row {
            Column(Modifier.padding(GlassTokens.gap), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                val eye: @Composable () -> Unit = {
                    IconButton({ showPass = !showPass }) { Icon(if (showPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (showPass) "Hide the passphrase" else "Show the passphrase") }
                }
                val look = if (showPass) VisualTransformation.None else PasswordVisualTransformation()
                val short = pass.isNotEmpty() && typed.length < Backup.MIN_PASS
                OutlinedTextField(
                    pass, { pass = it }, Modifier.fillMaxWidth(), enabled = !job.busy, placeholder = { Text("Passphrase") }, singleLine = true,
                    trailingIcon = eye, visualTransformation = look, isError = short,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                    supportingText = if (short) { { Text("Use at least ${Backup.MIN_PASS} characters.") } } else null,
                )
                val differs = again.isNotEmpty() && again.trim() != typed
                OutlinedTextField(
                    again, { again = it }, Modifier.fillMaxWidth(), enabled = !job.busy, placeholder = { Text("Passphrase again") }, singleLine = true,
                    visualTransformation = look, isError = differs,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(),
                    supportingText = if (differs) { { Text("The two passphrases differ.") } } else null,
                )
            }
        }
        row { GlassToggleRow("Local AI Models", "1 to 5 GB for each model.", withModels, icon = Icons.Rounded.Memory, enabled = !job.busy) { withModels = it } }
        if (lastFull > 0) row {
            GlassRow("Last Backup", icon = Icons.Rounded.History, detail = prefs.getString("lastFullBackupName", null), value = backupTime(lastFull))
        }
    }
    // Why the button cannot work, in one line under it.
    val why = when {
        job.busy -> null
        distro == null -> "Install a Linux system first."
        !passOk -> "Type the passphrase twice, or turn the passphrase off."
        else -> null
    }
    GlassButton(
        if (canWrite) "Back Up Everything" else "Pick a Folder and Back Up", Modifier.fillMaxWidth(), icon = Icons.Rounded.Save, prominent = true,
        enabled = !job.busy && distro != null && passOk,
    ) { val f = folder; if (canWrite && f != null) backUp(f) else { backUpAfterPick = true; pickFolder.launch(null) } }
    why?.let { Text(it, Modifier.padding(horizontal = GlassTokens.margin, vertical = Space.sm), style = GlassTokens.footnote, color = glassPaletteOf().secondary) }

    // The job: progress, then its result --------------------------------------------------------------------------------
    job.text?.let { text ->
        Spacer(Modifier.height(GlassTokens.gap))
        if (job.busy) GlassGroup {
            row { GlassRow(text, trailing = { GlassSpinner() }) }
            if (job.canCancel) row { GlassActionRow("Cancel", icon = Icons.Rounded.Close, destructive = true) { BackupJob.cancel() } }
        } else GlassNote(text, error = job.failed)
    }
    if (job.restored) GlassButton("Start the App Again", Modifier.fillMaxWidth(), icon = Icons.Rounded.RestartAlt, prominent = true) { restartApp(context) }
    Spacer(Modifier.height(GlassTokens.margin + GlassTokens.gap))

    // Small backup ---------------------------------------------------------------------------------------------------
    GlassGroup(
        header = "Small Backup",
        footer = "A plain file with settings, agent files, chats and unpushed work, in the same folder. It leaves out logins, keys and tokens. " +
            "Every night, while the phone charges, it keeps the newest ${SmallBackup.KEEP}.",
    ) {
        row {
            GlassToggleRow("Every Night", checked = small == SmallBackup.Mode.Auto, icon = Icons.Rounded.NightsStay) { on ->
                small = if (on) SmallBackup.Mode.Auto else SmallBackup.Mode.Manual; SmallBackup.setMode(context, small)
            }
        }
        if (lastSmall > 0) row { GlassRow("Last Small Backup", icon = Icons.Rounded.History, value = backupTime(lastSmall)) }
        row {
            GlassActionRow(if (canWrite) "Back Up Now" else "Pick a Folder Above First", icon = Icons.Rounded.Save, enabled = !job.busy && canWrite && distro != null) {
                BackupJob.start(app, "Writing the small backup") {
                    val err = SmallBackup.run(context)
                    lastSmall = SmallBackup.last(context)
                    if (err != null) error(err)
                    "Small backup saved in $folderName."
                }
            }
        }
    }

    // Restore --------------------------------------------------------------------------------------------------------
    GlassGroup(header = "Restore", footer = "A full backup or a small backup. Files with the same name are replaced. All sessions stop, and the app starts again.") {
        row { GlassActionRow("Choose a Backup File", icon = Icons.Rounded.SettingsBackupRestore, enabled = !job.busy) { pickFile.launch(arrayOf("*/*")) } }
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
                        else -> OutlinedTextField(
                            restorePass, { restorePass = it; restoreError = null }, Modifier.fillMaxWidth().padding(top = Space.lg),
                            placeholder = { Text("Passphrase of the backup") }, singleLine = true, isError = restoreError != null,
                            supportingText = restoreError?.let { e -> { Text(e) } },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false), visualTransformation = PasswordVisualTransformation(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = blocked == null && (restoreKind != RestoreKind.Encrypted || restorePass.isNotEmpty()), onClick = {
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
                }) { Text("Restore") }
            },
            dismissButton = { TextButton({ restoreUri = null }) { Text("Cancel") } },
        )
    }
}

private enum class RestoreKind { Encrypted, Plain, Small, Unreadable }
