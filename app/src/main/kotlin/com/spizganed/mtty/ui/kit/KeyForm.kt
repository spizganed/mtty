package com.spizganed.mtty.ui.kit

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import com.spizganed.mtty.keys.KeyDraft
import com.spizganed.mtty.keys.KeyField
import com.spizganed.mtty.keys.KeyKinds
import com.spizganed.mtty.keys.KeyReader
import com.spizganed.mtty.keys.KeyVault
import com.spizganed.mtty.keys.variableOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One field of a [KeyForm] while the user edits it. */
internal class FormField(field: KeyField, value: ByteArray) {
    val ssh = field.ssh
    var label by mutableStateOf(field.label)
    var variable by mutableStateOf(field.variable)
    var secret by mutableStateOf(field.secret)
    /** The name of the file; blank: it waits for one; null: a text. */
    var file by mutableStateOf(field.file)
    var text by mutableStateOf(if (field.file == null) String(value) else "")
    private var data = if (field.file == null) ByteArray(0) else value
    val full get() = if (file == null) text.isNotBlank() else data.isNotEmpty()

    fun take(name: String, bytes: ByteArray) { if (ssh) text = String(bytes).trim() else { data = bytes; file = name } }
    fun asFile(on: Boolean) { file = if (on) "" else null; data = ByteArray(0); text = "" }
    fun value() = KeyField(label.trim(), variable, secret, file) to if (file == null) text.trim().toByteArray() else data
}

/** An entry while the user types it. It is only in memory: no saved state of an activity holds it. [added]: the entry that it changes, or null. */
internal class KeyForm(d: KeyDraft, val added: Long? = null) {
    var name by mutableStateOf(d.name)
    var service by mutableStateOf(d.service)
    var note by mutableStateOf(d.note)
    var ask by mutableStateOf(d.ask)
    val fields = mutableStateListOf<FormField>().apply { addAll(d.fields.map { (f, v) -> FormField(f, v) }) }
    /** The user typed or picked something: Back asks first. */
    var changed by mutableStateOf(false)

    fun draft() = KeyDraft(name, service, fields.map { it.value() }, note, ask)

    /** The one field of a new "Other" entry takes its variable from the name, until the user changes the variable. */
    fun rename(to: String) {
        val f = fields.singleOrNull()
        if (added == null && f != null && service == KeyKinds.OTHER && f.variable == variableOf(name)) f.variable = variableOf(to)
        name = to
        changed = true
    }

    /** A value for [f]. A paste of a known shape into an empty form fills all of it. */
    fun type(f: FormField, text: String) {
        val d = if (fields.none { it.full } && text.length > PASTE) KeyReader.paste(text) else null
        if (d == null || !fill(d)) f.text = text
        changed = true
    }

    fun pick(f: FormField, name: String, data: ByteArray) {
        val d = if (fields.none { it.full } && !f.ssh) KeyReader.file(data, name).singleOrNull() else null
        if (d == null || !fill(d)) f.take(name, data)
        changed = true
    }

    /** False: the user picked another kind, so [d] is only a value. */
    private fun fill(d: KeyDraft): Boolean {
        if (d.service != service && service != KeyKinds.OTHER && service != "file") return false
        if (name.isBlank() || name == KeyKinds.of(service).title) name = d.name
        service = d.service
        fields.clear()
        fields.addAll(d.fields.map { (f, v) -> FormField(f, v) })
        return true
    }

    private companion object { const val PASTE = 15 }
}

/** The value of a field: dots for a secret, plain for a user name, a button for a file. */
@Composable
internal fun KeyFieldInput(f: FormField, onText: (String) -> Unit, label: String = f.label, onFile: (name: String, data: ByteArray) -> Unit) {
    val pick = rememberKeyFile(onFile)
    val file = f.file
    when {
        file != null -> UiRow(f.label, file.ifEmpty { null }, copy = false, detailLines = 1, trailing = { UiButton(if (file.isEmpty()) "Choose" else "Replace", small = true, onClick = pick) })
        f.secret -> SecretField(f.text, label, lines = f.ssh || '\n' in f.text, onChange = onText)
        else -> UiField(f.text, onText, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
    }
}

/** Opens the file list of the phone. [onPicked] gets the name and the bytes of a file that fits into a key. */
@Composable
internal fun rememberKeyFile(onPicked: (name: String, data: ByteArray) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val now by androidx.compose.runtime.rememberUpdatedState(onPicked)
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val got = withContext(Dispatchers.IO) { runCatching { readKeyFile(context, uri) }.getOrNull() }
            if (got != null) now(got.first, got.second)
            else android.widget.Toast.makeText(context, "Could not read the file (${KeyVault.VALUE_MAX / 1024} KB max).", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    return remember(open) { { open.launch(arrayOf("*/*")) } }
}

private fun readKeyFile(context: Context, uri: Uri): Pair<String, ByteArray>? {
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "file"
    val data = context.contentResolver.openInputStream(uri)?.use { it.readBounded(KeyVault.VALUE_MAX + 1) } ?: return null
    return (name to data).takeIf { data.size in 1..KeyVault.VALUE_MAX }
}

/** General icon for [name] when it is not a brand mark in `assets/brands.json`. */
internal fun generalKeyIcon(name: String): ImageVector = when (name) {
    "chat" -> UiIcons.Chats
    "cloud" -> Icons.Rounded.Cloud
    "bolt" -> Icons.Rounded.Bolt
    "image" -> Icons.Rounded.Image
    "search" -> Icons.Rounded.Search
    "mail" -> Icons.Rounded.Email
    "phone" -> UiIcons.Phone
    "storage" -> UiIcons.Layers
    "login" -> Icons.Rounded.Person
    "database" -> UiIcons.Servers
    "oauth" -> Icons.Rounded.Badge
    "folder" -> UiIcons.Folder
    "wifi" -> Icons.Rounded.Wifi
    "certificate" -> UiIcons.Guard
    "file" -> Icons.Rounded.Description
    "ssh" -> UiIcons.Terminal
    "computer" -> UiIcons.Laptop
    else -> Icons.Rounded.Key
}

/** Draws [icon]: its brand mark when mtty has it, else the matching general icon. */
@Composable
internal fun KeyIcon(icon: String) {
    val p = uiPaletteOf()
    if (hasBrandIcon(icon)) BrandIcon(icon, p.label, UiTokens.compactMark)
    else Icon(generalKeyIcon(icon), null, Modifier.size(UiTokens.compactMark), tint = p.secondary)
}

/** The mark of a [service]: its brand when mtty has it, else what it is. */
@Composable
internal fun KeyMark(service: String) = KeyIcon(KeyKinds.of(service).icon)
