package com.spizganed.mtty.ui.settings

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import com.spizganed.mtty.App
import com.spizganed.mtty.daemon.LinuxSshKey
import com.spizganed.mtty.daemon.Mttyd
import com.spizganed.mtty.keys.KeyError
import com.spizganed.mtty.keys.KeyVault
import com.spizganed.mtty.keys.SshKeys
import com.spizganed.mtty.keys.StoredKey
import com.spizganed.mtty.ui.kit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val HONEST = "Keeps keys out of chats and logs. It does not stop a malicious program: everything in Linux has the rights of mtty. " +
    "An agent that uses an API key can read it. SSH keys stay in the app: agents get signatures only. Use keys with few rights."

private enum class NewKey(val title: String) { Api("Add API Key"), Ssh("Add SSH Key"), Make("Create SSH Key") }

/** Settings, Keys: the keys in mtty, the keys that lie in Linux, and the open questions of agents. It draws its own frame, for its sheet. */
@Composable
internal fun KeysPage(mttyd: Mttyd, scroll: ScrollState, onBack: () -> Unit) {
    val desk = (LocalContext.current.applicationContext as App).keys
    val keys by desk.vault.keys.collectAsState()
    val linux by mttyd.keys.inLinux.collectAsState()
    var adding by remember { mutableStateOf<NewKey?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    /** The key of the sheet: it stays while the sheet slides out. */
    var open by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(0L) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { mttyd.keys.scan() }
    fun run(work: () -> Unit) { note = null; scope.launch { note = tryKey(work) } }
    @Composable fun KeyRow(k: StoredKey) = UiRow(k.name, icon = Icons.Rounded.Key, copy = false, value = "Asks".takeIf { k.ask }, detail = k.public.substringBefore(' ').ifEmpty { null }, detailLines = 1, chevron = true) { shown = k.added; open = true }
    Box {
        ScreenFrame("Keys", onBack) {
            Column(Modifier.padding(horizontal = UiTokens.margin).scrollFaded(scroll).padding(bottom = Space.xxl)) {
                Column(Modifier.padding(bottom = UiTokens.gap), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) { KeyCards(null) }
                UiGroup(header = "API keys") {
                    keys.filter { !it.ssh }.forEach { k -> row { KeyRow(k) } }
                    row { UiActionRow(NewKey.Api.title, icon = Icons.Rounded.Add) { adding = NewKey.Api } }
                }
                UiGroup(header = "SSH keys") {
                    keys.filter { it.ssh }.forEach { k -> row { KeyRow(k) } }
                    row { UiActionRow(NewKey.Ssh.title, icon = Icons.Rounded.Add) { adding = NewKey.Ssh } }
                    row { UiActionRow(NewKey.Make.title, icon = Icons.Rounded.Key) { adding = NewKey.Make } }
                }
                note?.let { UiNote(it, error = true) }
                linux?.takeIf { it.ssh.size + it.gpg.size + it.keystores.size > 0 }?.let { l ->
                    UiGroup(header = "In Linux") {
                        l.ssh.forEach { s -> row { LinuxRow(s, here = keys.any { it.fingerprint == s.fingerprint && it.ssh }) { run { desk.copyIn(s.path, s.comment) } } } }
                        l.gpg.forEach { g -> row { UiRow(g, "GPG", icon = Icons.Rounded.Key, copy = false) } }
                        l.keystores.forEach { f -> row { UiRow(f.substringAfterLast('/'), f, icon = Icons.Rounded.Key, copy = false, detailLines = 1) } }
                    }
                }
                UiNote(HONEST)
            }
        }
        UiSheet(open && keys.any { it.added == shown }, onDismiss = { open = false }) { _ ->
            keys.firstOrNull { it.added == shown }?.let { k -> key(k.added) { KeySheet(k, desk.vault) { open = false } } }
        }
    }
    adding?.let { AddKeyDialog(it, desk.vault) { adding = null } }
}

@Composable
private fun LinuxRow(s: LinuxSshKey, here: Boolean, onCopy: () -> Unit) = UiRow(
    s.path.substringAfterLast('/'), s.comment.ifBlank { s.path }, icon = Icons.Rounded.Key, copy = false, detailLines = 1, value = "In mtty".takeIf { here },
    trailing = if (here) null else ({ UiButton("Copy into mtty", small = true, onClick = onCopy) }),
)

/** Runs [work] off the main thread. Gives the text of what went wrong, or null. */
private suspend fun tryKey(work: () -> Unit): String? = withContext(Dispatchers.IO) {
    try { work(); null } catch (e: KeyError) { e.message } catch (_: java.io.IOException) { "The key could not be saved. Is the phone full?" }
}

@Composable
private fun AddKeyDialog(what: NewKey, vault: KeyVault, onClose: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(what.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                NameField(name) { name = it; error = null }
                if (what != NewKey.Make) SecretField(secret, if (what == NewKey.Ssh) "Private key" else "Key", lines = what == NewKey.Ssh) { secret = it; error = null }
                error?.let { UiNote(it, error = true) }
            }
        },
        confirmButton = {
            UiAlertButton(if (what == NewKey.Make) "Create" else "Add", main = true, enabled = name.isNotBlank() && (what == NewKey.Make || secret.isNotBlank())) {
                scope.launch {
                    error = tryKey { vault.add(name, what != NewKey.Api, if (what == NewKey.Make) SshKeys.create(name.trim()) else secret.trim()) }
                    if (error == null) onClose()
                }
            }
        },
        dismissButton = { UiAlertButton("Cancel", onClick = onClose) },
    )
}

@Composable
private fun NameField(value: String, onChange: (String) -> Unit) =
    UiField(value, onChange, Modifier.fillMaxWidth(), placeholder = { Text("Name") }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))

@Composable
private fun KeySheet(k: StoredKey, vault: KeyVault, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val unlock = rememberScreenLock()
    var name by remember { mutableStateOf(k.name) }
    var secret by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }
    fun run(work: () -> Unit) { error = null; scope.launch { error = tryKey(work) } }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Space.sm).padding(bottom = UiTokens.margin)) {
        UiGroup {
            row { Box(Modifier.padding(UiTokens.gap)) { NameField(name) { name = it } } }
            if (name.trim() != k.name && name.isNotBlank()) row { UiActionRow("Rename", icon = UiIcons.Pen) { val to = name.trim(); run { vault.rename(k.name, to) } } }
            row { UiToggleRow("Ask each time", null, k.ask, icon = UiIcons.Ask) { on -> run { vault.setAsk(k.name, on) } } }
        }
        UiGroup(footer = k.fingerprint.ifEmpty { null }) {
            if (k.ssh) row { UiActionRow("Copy Public Key", icon = Icons.Rounded.ContentCopy) { copyKey(context, k.public, sensitive = false) } }
            if (secret == null) row { UiActionRow("Show", icon = Icons.Rounded.Visibility) { unlock("Show ${k.name}") { scope.launch { error = tryKey { secret = vault.secret(k.name) } } } } }
        }
        secret?.let { s ->
            SecureWindow()
            UiGroup {
                row { Box(Modifier.heightIn(max = UiTokens.voiceWave).verticalScroll(rememberScrollState())) { Text(s, Modifier.padding(UiTokens.margin), style = UiTokens.footnote.copy(fontFamily = FontFamily.Monospace), color = uiPaletteOf().label) } }
                row { UiActionRow("Copy", icon = Icons.Rounded.ContentCopy) { copyKey(context, s, sensitive = true) } }
            }
        }
        error?.let { UiNote(it, error = true) }
        UiGroup { row { UiActionRow("Remove", icon = Icons.Rounded.Delete, destructive = true) { removing = true } } }
    }
    if (removing) UiAlert(
        { removing = false }, { Text("Remove ${k.name}?") }, { Text("mtty cannot bring it back.") },
        { UiAlertButton("Remove", destructive = true) { removing = false; onClose(); run { vault.remove(k.name) } } }, { UiAlertButton("Cancel") { removing = false } },
    )
}

/** [sensitive]: the preview of the clipboard shows dots. */
private fun copyKey(context: Context, text: String, sensitive: Boolean) {
    val clip = ClipData.newPlainText("key", text)
    if (sensitive) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
