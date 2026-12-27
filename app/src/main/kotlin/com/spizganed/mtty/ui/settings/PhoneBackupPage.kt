package com.spizganed.mtty.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.spizganed.mtty.App
import com.spizganed.mtty.backup.AesZipInput
import com.spizganed.mtty.backup.Backup
import com.spizganed.mtty.backup.BackupArchive
import com.spizganed.mtty.backup.BackupWalk
import com.spizganed.mtty.backup.CloudBackup
import com.spizganed.mtty.backup.PhoneBackup
import com.spizganed.mtty.backup.SmallBackup
import com.spizganed.mtty.backup.PhoneBackup.CopyTo
import com.spizganed.mtty.platform.Logs
import com.spizganed.mtty.platform.openLink
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.userland.restartApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun sizeText(bytes: Long) = if (bytes >= 1L shl 30) "%.1f GB".format(bytes / (1L shl 30).toDouble()) else "${(bytes shr 20).coerceAtLeast(1)} MB"

/** The page of the backup ([PhoneBackup]). [onOld] opens the page of the older one. */
@Composable
internal fun PhoneBackupPage(onOld: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val job by BackupJob.state.collectAsState()
    val distro = app.userland.installed.collectAsState().value
    var signIns by remember { mutableStateOf(PhoneBackup.signIns(context)) }
    var nightly by remember { mutableStateOf(PhoneBackup.nightly(context)) }
    var password by remember { mutableStateOf(PhoneBackup.hasPassword(context)) }
    /** The row that is open in its place: one at a time. */
    var open by remember { mutableStateOf<String?>(null) }
    var restore by remember { mutableStateOf<Pair<Uri, PhoneBackup.Kind>?>(null) }
    var restoreError by remember { mutableStateOf<String?>(null) }
    val last = remember(job) { PhoneBackup.last(context) }
    val idle = !job.busy && !app.userland.halted

    fun backUp() { BackupJob.start(app, "Looking at your files", canCancel = true) { PhoneBackup.runAndCopy(app) } }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }.onFailure { Logs.w("Backup", "no lasting access to the folder", it) }
        context.getSharedPreferences("mtty", Context.MODE_PRIVATE).edit().putString("backupDir", uri.toString()).apply()
        backUp()
    }
    // Without "All files access" the user picks a folder, as on the old page.
    val askFiles = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (PhoneBackup.hasPlace(context)) backUp() else pickFolder.launch(null) }
    fun start() {
        when {
            PhoneBackup.hasPlace(context) -> backUp()
            Build.VERSION.SDK_INT >= 30 -> runCatching { askFiles.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))) }.onFailure { pickFolder.launch(null) }
            else -> pickFolder.launch(null)
        }
    }
    var picked by remember { mutableStateOf<Uri?>(null) }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked = it }
    LaunchedEffect(picked) {
        val uri = picked ?: return@LaunchedEffect
        restoreError = null
        restore = uri to withContext(Dispatchers.IO) { PhoneBackup.kind { context.contentResolver.openInputStream(uri)!! } }
        picked = null
    }

    val here by produceState<Uri?>(null, job.busy) { value = withContext(Dispatchers.IO) { PhoneBackup.file(context) } }
    val unfinished = remember(job) { Backup.unfinished(context) }
    UiGroup {
        row {
            UiRow(
                when { job.busy -> job.text ?: "Working"; last > 0 -> "Last backup ${backupTime(last)}"; else -> "No backup yet" },
                detail = when { distro == null -> "Install a Linux system, or restore a backup."; last > 0 -> "${sizeText(PhoneBackup.size(context))} in " + if (PhoneBackup.allFiles()) "Download/${PhoneBackup.FOLDER}" else "your folder"; else -> null },
                icon = Icons.Rounded.SettingsBackupRestore, copy = false, trailing = if (job.busy) ({ UiSpinner() }) else null,
            )
        }
        if (job.busy) { if (job.canCancel) row { UiActionRow("Cancel", icon = UiIcons.Close, destructive = true) { BackupJob.cancel() } } }
        else if (app.userland.halted) row { UiActionRow("Restart App", icon = Icons.Rounded.RestartAlt) { restartApp(context) } }
        else {
            row { UiActionRow("Back Up Now", icon = Icons.Rounded.Save, enabled = distro != null) { start() } }
            if (last > 0) row { UiActionRow("Share", icon = Icons.Rounded.Share) { PhoneBackup.shareIntent(context)?.let { context.startActivity(it) } } }
        }
        if (!job.busy && !app.userland.halted && unfinished) row { UiRow("The last restore did not finish", icon = Icons.Rounded.ErrorOutline, detail = "Old and new files are mixed. Restore the backup again.") }
        PhoneBackup.notInstalled(context)?.let { names ->
            row { UiRow("Not installed again", detail = names, icon = Icons.Rounded.ErrorOutline, detailLines = 6) }
        }
    }
    val result = rememberKept(job.text)
    UiReveal(!job.busy && job.text != null) { UiNote(result, error = job.failed) }

    UiGroup(footer = when {
        !signIns -> null
        password -> "The file opens your accounts. The password protects it."
        else -> "Anyone who gets the file can use your accounts. Set a password."
    }) {
        row { UiToggleRow("Every night", "While the phone charges", nightly, icon = Icons.Rounded.NightsStay) { nightly = it; PhoneBackup.setNightly(context, it) } }
        row { UiToggleRow("Include sign-ins", "Logins, keys and .env files", signIns, icon = Icons.Rounded.Key, enabled = !job.busy) { signIns = it; PhoneBackup.setSignIns(context, it) } }
        row {
            UiExpandRow("Password", if (password) "Set" else "None", open == "password", { open = if (open == "password") null else "password" }, icon = UiIcons.Lock) {
                PasswordPart(password, enabled = !job.busy) { p -> PhoneBackup.setPassword(context, p); password = p != null; open = null }
            }
        }
        row {
            UiExpandRow("What's Inside", null, open == "inside", { open = if (open == "inside") null else "inside" }, icon = UiIcons.Folder) {
                if (distro != null && idle) InsidePart(app, signIns)
            }
        }
    }

    UiGroup(header = "Also copy to") {
        row {
            var on by remember(job) { mutableStateOf(PhoneBackup.copies(context, CopyTo.Pc)) }
            UiExpandRow("My PC", copyLine(context, CopyTo.Pc, on), open == "pc", { open = if (open == "pc") null else "pc" }, icon = UiIcons.Desktop) {
                PcPart(app, on, enabled = idle) { on = it }
            }
        }
        row {
            var on by remember(job) { mutableStateOf(PhoneBackup.copies(context, CopyTo.Drive)) }
            UiRow("Google Drive", icon = Icons.Rounded.Cloud, copy = false, detail = if (on) PhoneBackup.copyState(context, CopyTo.Drive) else null, value = if (!on) "Off" else copied(context, CopyTo.Drive), enabled = idle && distro != null) {
                if (on) { PhoneBackup.setCopies(context, CopyTo.Drive, false); on = false }
                else BackupJob.start(app, "Getting ready", canCancel = true) { PhoneBackup.signInToDrive(app) { url -> app.mainExecutor.execute { openLink(context, url) } } }
            }
        }
    }

    UiGroup {
        here?.let { uri -> row { UiActionRow("Restore", icon = Icons.Rounded.History, enabled = idle) { picked = uri } } }
        row { UiActionRow("Restore from a File", icon = UiIcons.Folder, enabled = idle) { pickFile.launch(arrayOf("*/*")) } }
        // Only for a phone where the older one still runs every night: there it can be turned off.
        if (SmallBackup.mode(context) == SmallBackup.Mode.Auto || CloudBackup.auto(context)) row { UiRow("Old backup page", icon = Icons.Rounded.Save, chevron = true, onClick = onOld) }
    }

    restore?.let { (uri, kind) ->
        var typed by remember(uri) { mutableStateOf("") }
        val known = kind != PhoneBackup.Kind.Unknown
        AlertDialog(
            onDismissRequest = { restore = null },
            title = { Text(if (known) "Restore This Backup?" else "This Is Not a Backup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Space.lg)) {
                    Text(if (known) "All chats stop. Files with the same name are replaced, other files stay." else "mtty cannot read this file. Nothing changed.")
                    if (kind.password) UiField(
                        typed, { typed = it; restoreError = null }, Modifier.fillMaxWidth(), placeholder = { Text("Password") }, singleLine = true, isError = restoreError != null,
                        supportingText = restoreError?.let { e -> { Text(e) } }, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    )
                }
            },
            confirmButton = {
                if (known) UiAlertButton("Restore", main = true, enabled = !kind.password || typed.isNotEmpty()) {
                    restore = null
                    BackupJob.start(app, "Checking the backup") {
                        try { PhoneBackup.restore(app, kind, { context.contentResolver.openInputStream(uri)!! }, typed) }
                        catch (e: java.io.IOException) {
                            // A wrong password changed nothing: the dialog opens again.
                            if (e.message == AesZipInput.WRONG_PASSWORD || e.message?.startsWith("Wrong password") == true) withContext(Dispatchers.Main) { restoreError = "Wrong password."; restore = uri to kind }
                            throw e
                        }
                    }
                }
            },
            dismissButton = { UiAlertButton(if (known) "Cancel" else "Close") { restore = null } },
        )
    }
}

private fun copied(context: Context, to: CopyTo) = PhoneBackup.copied(context, to).let { if (it > 0) backupTime(it) else "On" }
private fun copyLine(context: Context, to: CopyTo, on: Boolean) = if (!on) "Off" else PhoneBackup.copyState(context, to) ?: copied(context, to)

@Composable
private fun PasswordPart(set: Boolean, enabled: Boolean, onSet: (String?) -> Unit) {
    var text by remember { mutableStateOf("") }
    val short = text.isNotEmpty() && text.length < Backup.MIN_PASS
    Column(Modifier.padding(start = UiTokens.margin, end = UiTokens.margin, bottom = UiTokens.gap), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        // Shown as typed: a typo here would lock the backup for good.
        UiField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text(if (set) "New password" else "Password") }, singleLine = true, isError = short,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            supportingText = { Text(if (short) "At least ${Backup.MIN_PASS} characters." else "Nobody can recover it. The backup is then a zip that 7-Zip opens.") })
        UiButton("Set Password", enabled = enabled && text.length >= Backup.MIN_PASS && text == text.trim(), prominent = true) { onSet(text) }
        if (set) UiButton("Remove Password", enabled = enabled, destructive = true) { onSet(null) }
    }
}

/** The folders by size, each with a switch, and what is left out by itself. */
@Composable
private fun InsidePart(app: App, signIns: Boolean) {
    var found by remember { mutableStateOf<Result<BackupWalk.Scan>?>(null) }
    var unticked by remember { mutableStateOf(PhoneBackup.unticked(app)) }
    var openWhy by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(signIns) { found = null; found = withContext(Dispatchers.IO) { runCatching { PhoneBackup.look(app) } } }
    val scan = found?.getOrNull()
    if (scan == null) { UiRow(if (found == null) "Looking at your files" else found?.exceptionOrNull()?.message ?: "Not found", copy = false, trailing = if (found == null) ({ UiSpinner() }) else null); return }
    val rows = remember(scan) { BackupArchive.rows(scan.folders) }
    // The first rows, and every one that is off: an unticked folder is always there to tick again.
    rows.filterIndexed { i, r -> i < SHOWN || r.first in unticked }.forEach { (path, bytes) ->
        val over = unticked.any { path.startsWith("$it/") }
        UiToggleRow(path.removePrefix("root/").removePrefix("projects/"), sizeText(bytes), path !in unticked && !over, enabled = !over) { on ->
            unticked = if (on) unticked - path else unticked + path
            PhoneBackup.setUnticked(app, unticked)
        }
    }
    if (scan.workLeft > 0) UiRow("${scan.workLeft} key files in projects are left out", detail = "Turn on Include Sign-Ins to keep them.", copy = false, icon = UiIcons.Warning)
    scan.left.groupBy({ it.second }, { it.first }).forEach { (why, paths) ->
        val shown = openWhy == why.name
        UiRow(why.label, value = "${paths.size} left out", copy = false, detailLines = if (shown) MOST else 1,
            detail = paths.take(MOST).joinToString(if (shown) "\n" else ", ") { it.removePrefix("root/") } + if (paths.size > MOST) "\n${paths.size - MOST} more: the list is in the backup" else "",
        ) { openWhy = if (shown) null else why.name }
    }
}
private const val SHOWN = 20
private const val MOST = 100

@Composable
private fun PcPart(app: App, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    var host by remember { mutableStateOf(PhoneBackup.pcHost(app)) }
    var user by remember { mutableStateOf(PhoneBackup.pcUser(app)) }
    var folder by remember { mutableStateOf(PhoneBackup.pcFolder(app)) }
    var key by remember { mutableStateOf<String?>(null) }
    var make by remember { mutableStateOf(false) }
    LaunchedEffect(make) {
        key = withContext(Dispatchers.IO) { runCatching { PhoneBackup.publicKey(app, make) }.getOrNull() }
        val k = key
        if (make && k != null) app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SSH key", k))
        make = false
    }
    fun save() = PhoneBackup.setPc(app, host, user, folder)
    Column(Modifier.padding(start = UiTokens.margin, end = UiTokens.margin, bottom = UiTokens.gap), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        val plain = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)
        UiField(host, { host = it }, Modifier.fillMaxWidth(), placeholder = { Text("Address or name of the PC") }, singleLine = true, keyboardOptions = plain)
        UiField(user, { user = it }, Modifier.fillMaxWidth(), placeholder = { Text("User on the PC") }, singleLine = true, keyboardOptions = plain)
        UiField(folder, { folder = it }, Modifier.fillMaxWidth(), placeholder = { Text("Folder on the PC") }, singleLine = true, keyboardOptions = plain)
        UiButton(if (key == null) "Make a Key and Copy It" else "Copy the Key", enabled = enabled && !make) { make = true }
        UiNote("The PC needs SSH on. Add the copied key to authorized_keys there.")
        UiButton(if (on) "Turn Off" else "Turn On", prominent = !on, enabled = enabled && (on || host.isNotBlank() && user.isNotBlank())) {
            if (!on) save()
            PhoneBackup.setCopies(app, CopyTo.Pc, !on)
            onChange(!on)
            if (!on && PhoneBackup.last(app) > 0) BackupJob.start(app, "Copying to your PC", canCancel = true) {
                PhoneBackup.copyAll(app)
                PhoneBackup.copyState(app, CopyTo.Pc) ?: "Your PC has the backup."
            }
        }
    }
}
