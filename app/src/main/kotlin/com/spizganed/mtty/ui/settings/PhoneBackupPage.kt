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
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.automirrored.rounded.Send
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
    var providerKeys by remember { mutableStateOf(PhoneBackup.providerKeys(context)) }
    var nightly by remember { mutableStateOf(PhoneBackup.nightly(context)) }
    var password by remember { mutableStateOf(PhoneBackup.hasPassword(context)) }
    /** The row that is open in its place: one at a time. */
    var open by remember { mutableStateOf<String?>(null) }
    var restore by remember { mutableStateOf<Pair<Uri, PhoneBackup.Kind>?>(null) }
    var restoreError by remember { mutableStateOf<String?>(null) }
    val last = remember(job) { PhoneBackup.last(context) }
    val idle = !job.busy && !app.userland.halted

    fun backUp() { BackupJob.start(app, "Scanning files…", canCancel = true) { PhoneBackup.runAndCopy(app) } }
    var folder by remember(job) { mutableStateOf(PhoneBackup.folderName(context)) }
    /** The folder was asked for by Back Up Now, not by the row Folder. */
    var runAfterPick by remember { mutableStateOf(false) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val after = runAfterPick
        runAfterPick = false
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            .onFailure { Logs.w("Backup", "no lasting access to the folder", it) }.isSuccess
        if (!ok) {
            android.widget.Toast.makeText(context, "Could not keep access to that folder. Pick another.", android.widget.Toast.LENGTH_LONG).show()
            return@rememberLauncherForActivityResult
        }
        PhoneBackup.setFolder(context, uri)
        folder = PhoneBackup.folderName(context)
        if (after) backUp()
    }
    // Without "All files access" the user picks a folder, as on the old page.
    val askFiles = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (PhoneBackup.hasPlace(context)) backUp() else pickFolder.launch(null) }
    fun start() {
        runAfterPick = true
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
    val again = remember(job) { PhoneBackup.canInstallAgain(context) }
    /** A new phone: only the restore. */
    val fresh = setupRestore.value
    if (!fresh || job.busy || job.failed || app.userland.halted) UiGroup {
        if (!fresh || job.busy) row {
            UiRow(
                when { job.busy -> job.text ?: "Working…"; last > 0 -> "Last backup ${backupTime(last)}"; else -> "No backup yet" },
                detail = when { fresh -> null; distro == null -> "Install Ubuntu first."; last > 0 -> sizeText(PhoneBackup.size(context)); else -> null },
                icon = Icons.Rounded.SettingsBackupRestore, copy = false, trailing = if (job.busy) ({ UiSpinner() }) else null,
            )
        }
        if (job.busy) { if (job.canCancel) row { UiActionRow("Cancel", icon = UiIcons.Close, destructive = true) { BackupJob.cancel() } } }
        else if (app.userland.halted) {
            if (job.failed) row { UiFailedRow("Backup Log", job.log, job.text) }
            row { UiActionRow("Restart App", icon = Icons.Rounded.RestartAlt) { restartApp(context) } }
        }
        else {
            row {
                if (job.failed) UiFailedRow("Backup Log", job.log, job.text, "Back Up".takeIf { distro != null && !fresh }) { start() }
                else UiActionRow("Back Up Now", icon = Icons.Rounded.Save, enabled = distro != null) { start() }
            }
            if (last > 0) row { UiActionRow("Send", icon = Icons.AutoMirrored.Rounded.Send) { PhoneBackup.shareIntent(context)?.let { context.startActivity(it) } } }
        }
        if (!job.busy && !app.userland.halted && unfinished) row { UiRow("Last restore unfinished", icon = Icons.Rounded.ErrorOutline, detail = "Restore again to fix mixed files.") }
        PhoneBackup.notInstalled(context)?.let { names ->
            row { UiRow("Not reinstalled", detail = names, icon = Icons.Rounded.ErrorOutline, detailLines = 6) }
            if (idle && again) row { UiActionRow("Try Again", icon = Icons.Rounded.Refresh) { PhoneBackup.installAgain(app) } }
        }
    }
    val result = rememberKept(job.text)
    UiReveal(!job.busy && job.text != null && !job.failed) { UiNote(result) }

    val keys by app.keys.vault.keys.collectAsState()
    val hasProviders = keys.any { it.provider != null }
    val exposed = listOfNotNull("sign-ins".takeIf { signIns }, "provider keys".takeIf { providerKeys && hasProviders }).joinToString(" and ")
    val leftOut = keys.any { it.provider == null || !providerKeys }
    val risk = when {
        password -> null
        exposed.isNotEmpty() -> "No password: $exposed are exposed" + if (leftOut) ", mtty keys left out." else "."
        leftOut -> "No password: mtty keys are left out."
        else -> null
    }
    if (!fresh) UiGroup {
        row {
            UiRow("Folder", icon = UiIcons.Folder, value = folder ?: "None", chevron = true, enabled = idle) { runAfterPick = false; pickFolder.launch(null) }
        }
        if (PhoneBackup.allFiles() && PhoneBackup.ownFolder(context)) row { UiActionRow("Use Download/${PhoneBackup.FOLDER}", icon = Icons.Rounded.RestartAlt, enabled = idle) { PhoneBackup.setFolder(context, null); folder = PhoneBackup.folderName(context) } }
        row {
            UiRow(PhoneBackup.fileName(context), icon = Icons.Rounded.FolderZip, copy = false, value = if (password) "Encrypted" else null, info = "One compressed archive with your projects, chats and settings. Each backup replaces the last one. With a password it is an encrypted ZIP, without one a tar.gz, and both open on a PC.")
        }
    }
    if (!fresh) UiGroup(footer = risk) {
        row { UiToggleRow("Every night, on charger", null, nightly, icon = Icons.Rounded.NightsStay, info = "Once a day, while the phone charges, mtty writes a new backup over the last one. It then copies it to the places that are on under Copy To.") { nightly = it; PhoneBackup.setNightly(context, it) } }
        row { UiToggleRow("Include sign-ins", null, signIns, icon = Icons.Rounded.Key, enabled = !job.busy, info = "Adds your agent sign-ins, secret files of your projects and settings files with a key in them, so a restore needs no new sign-in. Without a password, anyone with the backup file can use them.") { signIns = it; PhoneBackup.setSignIns(context, it) } }
        if (!password && hasProviders) row { UiToggleRow("Provider keys", null, providerKeys, icon = Icons.Rounded.Key, enabled = !job.busy, info = "Adds the API keys of your own providers as plain text. Anyone with the backup file can use them.") { providerKeys = it; PhoneBackup.setProviderKeys(context, it) } }
        row {
            UiExpandRow("Password", if (password) "Set" else "None", open == "password", { open = if (open == "password") null else "password" }, icon = UiIcons.Lock) {
                PasswordPart(password, enabled = !job.busy) { p -> PhoneBackup.setPassword(context, p); password = p != null; open = null }
            }
        }
        row {
            UiExpandRow("What's Inside", null, open == "inside", { open = if (open == "inside") null else "inside" }, icon = Icons.Rounded.Checklist) {
                if (distro != null && idle) InsidePart(app, signIns)
            }
        }
    }

    if (!fresh) UiGroup(header = "Copy to") {
        row {
            var on by remember(job) { mutableStateOf(PhoneBackup.copies(context, CopyTo.Pc)) }
            UiExpandRow("My PC", copyLine(context, CopyTo.Pc, on), open == "pc", { open = if (open == "pc") null else "pc" }, icon = UiIcons.Desktop) {
                PcPart(app, on, enabled = idle) { on = it }
            }
        }
        row {
            var on by remember(job) { mutableStateOf(PhoneBackup.copies(context, CopyTo.Drive)) }
            UiExpandRow("Google Drive", copyLine(context, CopyTo.Drive, on), open == "drive", { open = if (open == "drive") null else "drive" }, icon = Icons.Rounded.Cloud) {
                DrivePart(app, on, enabled = idle && distro != null) { on = it }
            }
        }
    }

    UiGroup {
        here?.let { uri -> row { UiActionRow("Restore", icon = Icons.Rounded.History, enabled = idle) { picked = uri } } }
        row { UiActionRow("Restore From File", icon = Icons.Rounded.FileOpen, enabled = idle) { pickFile.launch(arrayOf("*/*")) } }
        // Only for a phone where the older one still runs every night: there it can be turned off.
        if (SmallBackup.mode(context) == SmallBackup.Mode.Auto || CloudBackup.auto(context)) row { UiRow("Old Backup", icon = Icons.Rounded.Save, chevron = true, onClick = onOld) }
    }

    restore?.let { (uri, kind) ->
        var typed by remember(uri) { mutableStateOf("") }
        val known = kind != PhoneBackup.Kind.Unknown
        AlertDialog(
            onDismissRequest = { restore = null },
            title = { Text(if (known) "Restore Backup?" else "Invalid Backup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Space.lg)) {
                    Text(if (known) (if (fresh) "Installs Ubuntu, then your files and programs." else "Stops all chats and replaces matching files.") else "Cannot read this file.")
                    if (kind.password) SecureWindow()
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
                    BackupJob.start(app, "Checking backup…") {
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
    SecureWindow()
    var text by remember { mutableStateOf("") }
    val short = text.isNotEmpty() && text.length < Backup.MIN_PASS
    Column(Modifier.padding(start = UiTokens.margin, end = UiTokens.margin, bottom = UiTokens.gap), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        // Shown as typed: a typo here would lock the backup for good.
        UiField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text(if (set) "New password" else "Password") }, singleLine = true, isError = short,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            supportingText = { Text(if (short) "At least ${Backup.MIN_PASS} characters." else "Cannot be recovered.") })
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
    if (scan == null) { UiRow(if (found == null) "Scanning files…" else found?.exceptionOrNull()?.message ?: "Not found", copy = false, trailing = if (found == null) ({ UiSpinner() }) else null); return }
    val rows = remember(scan) { BackupArchive.rows(scan.folders) }
    // The first rows, and every one that is off: an unticked folder is always there to tick again.
    rows.filterIndexed { i, r -> i < SHOWN || r.first in unticked }.forEach { (path, bytes) ->
        val over = unticked.any { path.startsWith("$it/") }
        UiToggleRow(path.removePrefix("root/").removePrefix("projects/"), sizeText(bytes), path !in unticked && !over, enabled = !over) { on ->
            unticked = if (on) unticked - path else unticked + path
            PhoneBackup.setUnticked(app, unticked)
        }
    }
    if (scan.workLeft > 0) UiRow("${scan.workLeft} key files excluded", detail = "Turn on Include sign-ins to keep them.", copy = false, icon = UiIcons.Warning)
    scan.left.groupBy({ it.second }, { it.first }).forEach { (why, paths) ->
        val shown = openWhy == why.name
        UiRow(why.label, value = "${paths.size} left out", copy = false, detailLines = if (shown) MOST else 1,
            detail = paths.take(MOST).joinToString(if (shown) "\n" else ", ") { it.removePrefix("root/") } + if (paths.size > MOST) "\n+${paths.size - MOST} more" else "",
        ) { openWhy = if (shown) null else why.name }
    }
}
private const val SHOWN = 20
private const val MOST = 100

@Composable
private fun DrivePart(app: App, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val saved = PhoneBackup.ownDrive(app)
    var id by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var guide by remember { mutableStateOf(false) }
    Column(Modifier.padding(start = UiTokens.margin, end = UiTokens.margin, bottom = UiTokens.gap), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        if (!on) {
            SecureWindow()
            UiButton("Get a Google Key") { guide = true }
            UiField(id, { id = it.trim() }, Modifier.fillMaxWidth(), placeholder = { Text(if (saved) "Client ID (saved)" else "Client ID") }, singleLine = true, isError = id.isNotEmpty() && !PhoneBackup.CLIENT_ID.matches(id),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
            UiField(secret, { secret = it.trim() }, Modifier.fillMaxWidth(), placeholder = { Text(if (saved) "Client secret (saved)" else "Client secret") }, singleLine = true, isError = secret.isNotEmpty() && !PhoneBackup.CLIENT_SECRET.matches(secret),
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
        }
        val ready = saved && id.isEmpty() && secret.isEmpty() || PhoneBackup.CLIENT_ID.matches(id) && PhoneBackup.CLIENT_SECRET.matches(secret)
        UiButton(if (on) "Turn Off" else "Turn On", prominent = !on, enabled = enabled && (on || ready)) {
            if (on) { PhoneBackup.setCopies(context, CopyTo.Drive, false); onChange(false) }
            else BackupJob.start(app, "Starting…", canCancel = true) { PhoneBackup.signInToDrive(app, id, secret) { url -> app.mainExecutor.execute { openLink(context, url) } } }
        }
    }
    if (guide) UiAlert({ guide = false }, { Text("Your Own Google Key") }, {
        Column(verticalArrangement = Arrangement.spacedBy(Space.lg)) { DRIVE_GUIDE.forEachIndexed { i, (step, url) ->
            Text("${i + 1}. $step")
            UiButton("Open Step ${i + 1}") { openLink(context, url) }
        } }
    }, { UiAlertButton("Got It", main = true) { guide = false } }, null, wide = true)
}

/** Published, because Google ends the sign-in of an app in testing after 7 days. The scope drive.file needs no review by Google. */
private val DRIVE_GUIDE = listOf(
    "Make a project at Google Cloud. Any name works, and it is free." to "https://console.cloud.google.com/projectcreate",
    "Turn on the Google Drive API for it." to "https://console.cloud.google.com/apis/library/drive.googleapis.com",
    "Tap Get Started. Give the app a name and your email, and pick External." to "https://console.cloud.google.com/auth/overview",
    "Under Audience, tap Publish App. Without this the sign-in ends after 7 days." to "https://console.cloud.google.com/auth/audience",
    "Under Clients, make a client of the type Desktop App. Copy its ID and secret into mtty." to "https://console.cloud.google.com/auth/clients",
)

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
    // While the copy is on, an edit counts at once. An empty address or user stays unsaved.
    LaunchedEffect(host, user, folder) { 
        val saved = Triple(PhoneBackup.pcHost(app), PhoneBackup.pcUser(app), PhoneBackup.pcFolder(app))
        if (on && host.isNotBlank() && user.isNotBlank() && Triple(host.trim(), user.trim(), folder.trim().trim('/')) != saved) save()
    }
    Column(Modifier.padding(start = UiTokens.margin, end = UiTokens.margin, bottom = UiTokens.gap), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        val plain = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)
        UiField(host, { host = it }, Modifier.fillMaxWidth(), placeholder = { Text("Host or IP") }, singleLine = true, keyboardOptions = plain)
        UiField(user, { user = it }, Modifier.fillMaxWidth(), placeholder = { Text("User") }, singleLine = true, keyboardOptions = plain)
        UiField(folder, { folder = it }, Modifier.fillMaxWidth(), placeholder = { Text("Folder") }, singleLine = true, keyboardOptions = plain)
        UiButton(if (key == null) "Create & Copy Key" else "Copy Key", enabled = enabled && !make) { make = true }
        UiNote("Requires SSH with this key in authorized_keys.")
        UiButton(if (on) "Turn Off" else "Turn On", prominent = !on, enabled = enabled && (on || host.isNotBlank() && user.isNotBlank())) {
            if (!on) save()
            PhoneBackup.setCopies(app, CopyTo.Pc, !on)
            onChange(!on)
            if (!on && PhoneBackup.last(app) > 0) BackupJob.start(app, "Copying to PC…", canCancel = true) {
                PhoneBackup.copyAll(app)
                PhoneBackup.copyState(app, CopyTo.Pc) ?: "Copied to PC."
            }
        }
    }
}
