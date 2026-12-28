package com.spizganed.mtty.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.spizganed.mtty.keys.ImportResult
import com.spizganed.mtty.keys.KeyDraft
import com.spizganed.mtty.keys.KeyError
import com.spizganed.mtty.keys.KeyImport
import com.spizganed.mtty.keys.KeyKinds
import com.spizganed.mtty.keys.KeyVault
import com.spizganed.mtty.ui.kit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Opens the system file picker for a password manager export (up to 64 MB). */
@Composable
internal fun rememberImportFile(onPicked: (ByteArray) -> Unit, onError: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                try {
                    val data = context.contentResolver.openInputStream(uri)?.use { it.readBounded(KeyImport.FILE_MAX + 1) }
                        ?: return@withContext Result.failure<ByteArray>(KeyError("The file could not be read."))
                    if (data.size > KeyImport.FILE_MAX) return@withContext Result.failure<ByteArray>(KeyError("This file is over 64 MB."))
                    Result.success(data)
                } catch (_: Exception) {
                    Result.failure<ByteArray>(KeyError("The file could not be read."))
                }
            }
            res.onSuccess(onPicked).onFailure { onError(it.message ?: "The file could not be read.") }
        }
    }
    return { pick.launch(arrayOf("*/*")) }
}

/** Asks for the password of a KeePass .kdbx file. Key files are not supported. */
@Composable
internal fun KdbxPasswordDialog(
    data: ByteArray,
    onDismiss: () -> Unit,
    onUnlocked: (ImportResult) -> Unit,
) {
    val p = uiPaletteOf()
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    UiAlert(
        onDismiss = { if (!busy) onDismiss() },
        title = { Text("KeePass Password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                SecretField(password, "Password") { password = it; error = null }
                Text("Key files are not supported.", style = UiTokens.footnote, color = p.secondary)
                error?.let { Text(it, style = UiTokens.footnote, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirm = {
            UiAlertButton("Unlock", enabled = !busy) {
                busy = true
                error = null
                val chars = password.toCharArray()
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        try {
                            Result.success(KeyImport.read(data, chars))
                        } catch (e: KeyError) {
                            Result.failure<ImportResult>(e)
                        } catch (_: Exception) {
                            Result.failure<ImportResult>(KeyError("This KeePass file could not be read."))
                        } finally {
                            chars.fill('\u0000')
                        }
                    }
                    busy = false
                    res.onSuccess {
                        password = ""
                        onUnlocked(it)
                    }.onFailure {
                        error = it.message ?: "This KeePass file could not be read."
                    }
                }
            }
        },
        dismiss = {
            UiAlertButton("Cancel", enabled = !busy) {
                password = ""
                onDismiss()
            }
        },
    )
}

/** Full-screen picker of entries parsed from a password manager export. Never shows any secret value. */
@Composable
internal fun KeyImportPage(
    result: ImportResult,
    vault: KeyVault,
    onBack: () -> Unit,
    onDone: (note: String) -> Unit,
) {
    val p = uiPaletteOf()
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(emptySet<Int>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val words = query.trim()
    val indexed = remember(result) { result.entries.mapIndexed { i, d -> i to d } }
    val filtered = remember(indexed, words) {
        if (words.isEmpty()) indexed
        else indexed.filter { (_, d) ->
            d.name.contains(words, ignoreCase = true) || KeyKinds.of(d.service).title.contains(words, ignoreCase = true)
        }
    }
    val allShownSelected = filtered.isNotEmpty() && filtered.all { it.first in selected }

    ScreenFrame(
        "Import",
        onBack = { if (!busy) onBack() },
        action = {
            if (filtered.isNotEmpty()) {
                UiButton(if (allShownSelected) "Clear" else "Select All", small = true, enabled = !busy) {
                    val shownIds = filtered.map { it.first }.toSet()
                    selected = if (allShownSelected) selected - shownIds else selected + shownIds
                }
            }
        },
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = UiTokens.margin)) {
            UiSearchField(query, { query = it }, Modifier.padding(bottom = UiTokens.gap), placeholder = "Search keys")
            LazyColumn(Modifier.weight(1f)) {
                result.skippedText()?.let { msg ->
                    item(key = "skipped") { UiNote(msg) }
                }
                if (filtered.isEmpty()) {
                    item(key = "empty") { UiNote(if (result.entries.isEmpty()) "No keys found in this file." else "No matches.") }
                }
                items(filtered, key = { it.first }) { (idx, d) ->
                    val on = idx in selected
                    UiRow(
                        d.name,
                        detail = draftSubtitle(d),
                        copy = false,
                        enabled = !busy,
                        detailLines = 1,
                        leading = { KeyMark(d.service) },
                        trailing = {
                            Icon(
                                if (on) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                if (on) "Selected" else "Not selected",
                                Modifier.size(UiTokens.rowIcon),
                                tint = if (on) p.accent else p.secondary,
                            )
                        },
                    ) {
                        selected = if (on) selected - idx else selected + idx
                    }
                }
            }
            error?.let { UiNote(it, error = true) }
            val count = selected.size
            val label = when (count) {
                0 -> "Import"
                1 -> "Import 1 key"
                else -> "Import $count keys"
            }
            UiButton(
                label,
                Modifier.fillMaxWidth().padding(vertical = UiTokens.gap).navigationBarsPadding(),
                prominent = true,
                enabled = count > 0 && !busy,
            ) {
                busy = true
                error = null
                val toImport = selected.sorted().map { result.entries[it] }
                scope.launch {
                    var here = 0
                    var bad = 0
                    val err = withContext(Dispatchers.IO) {
                        try {
                            vault.putAll(toImport).let { (h, b) -> here = h; bad = b }
                            null
                        } catch (e: KeyError) {
                            e.message
                        } catch (_: IOException) {
                            "The keys could not be saved. Is the phone full?"
                        }
                    }
                    busy = false
                    if (err != null) error = err else onDone(listOfNotNull(
                        (toImport.size - here - bad).let { "Imported $it ${if (it == 1) "key" else "keys"}." },
                        "$here were here already.".takeIf { here > 0 }, "$bad could not be read.".takeIf { bad > 0 },
                    ).joinToString(" "))
                }
            }
        }
    }
}

private fun draftSubtitle(d: KeyDraft): String = when {
    d.fields.any { it.first.ssh } -> "SSH key"
    d.fields.size > 1 -> "${d.fields.size} fields"
    else -> KeyKinds.of(d.service).title
}
