package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation

/** Ours: the models of a server that show before a search narrows them. */
private const val MODELS_SHOWN = 30

/** The models to show for [query]: the picked ones first, then the matches, [MODELS_SHOWN] at most besides the picked. */
internal fun shownModels(all: List<String>, picked: List<String>, query: String): List<String> =
    picked + all.filter { it !in picked && it.contains(query.trim(), ignoreCase = true) }.take(MODELS_SHOWN)

/** A server whose address mtty knows: from its official docs. */
internal class ProviderPreset(val name: String, val url: String, val format: String = "openai")

internal val PROVIDER_PRESETS = listOf(
    ProviderPreset("Groq", "https://api.groq.com/openai/v1"),
    ProviderPreset("OpenRouter", "https://openrouter.ai/api/v1"),
    ProviderPreset("Mistral", "https://api.mistral.ai/v1"),
    ProviderPreset("DeepSeek", "https://api.deepseek.com"),
    ProviderPreset("Ollama", "http://localhost:11434/v1"),
    ProviderPreset("LM Studio", "http://localhost:1234/v1"),
)

/** The words of the Format choice; the protocol has them in small letters. */
private val FORMATS = listOf("OpenAI", "Anthropic")

/** The user's own providers, on the accounts page of OpenCode. [onEdit] opens the form: null adds one. */
@Composable
internal fun OwnProviders(mttyd: Mttyd, onEdit: (OwnProvider?) -> Unit) {
    val answer by mttyd.providers.list.collectAsState()
    LaunchedEffect(Unit) { mttyd.providers.load() }
    UiGroup(header = "Your own providers") {
        answer?.list.orEmpty().forEach { o ->
            row {
                UiRow(o.name, copy = false, icon = Icons.Rounded.Cloud, chevron = true, detailLines = 1,
                    detail = (if (o.models.size == 1) o.models[0] else "${o.models.size} models") + " · " + if (o.keySet) "key …${o.last4.orEmpty()}" else "no key") { onEdit(o) }
            }
        }
        row { UiActionRow("Add Provider", icon = Icons.Rounded.Add) { onEdit(null) } }
    }
    answer?.error?.let { UiNote(it, error = true) }
}

/** The form of one provider. The key is never shown again: an empty field keeps the saved one. [onClose] leaves the form. */
@Composable
internal fun ProviderForm(mttyd: Mttyd, old: OwnProvider?, onClose: () -> Unit) {
    val p = uiPaletteOf()
    val client = mttyd.providers
    val id = old?.id.orEmpty()
    var name by remember { mutableStateOf(old?.name.orEmpty()) }
    var url by remember { mutableStateOf(old?.baseUrl.orEmpty()) }
    var key by remember { mutableStateOf("") }
    var format by remember { mutableStateOf(old?.format ?: "openai") }
    var picked by remember { mutableStateOf(old?.models.orEmpty()) }
    var typed by remember { mutableStateOf("") }
    var asked by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val found by client.models.collectAsState()
    val tested by client.test.collectAsState()
    val answer by client.list.collectAsState()
    LaunchedEffect(Unit) { client.models.value = null; client.test.value = null }
    LaunchedEffect(answer, sent) { if (sent) answer?.let { if (it.error == null) onClose() else sent = false } }
    val changed = !sent && (name != old?.name.orEmpty() || url != old?.baseUrl.orEmpty() || key.isNotEmpty() || format != (old?.format ?: "openai") || picked != old?.models.orEmpty())
    val leave = discardGuard(changed, onClose)
    val full = name.isNotBlank() && url.isNotBlank() && picked.isNotEmpty()
    val field = Modifier.fillMaxWidth()
    if (old == null) UiGroup(header = "Presets") {
        row {
            Column(Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad)) {
                UiSegmented(PROVIDER_PRESETS.map { it.name }, PROVIDER_PRESETS.firstOrNull { it.url == url && it.format == format }?.name, copy = false) { pick ->
                    val s = PROVIDER_PRESETS.first { it.name == pick }
                    name = s.name; url = s.url; format = s.format
                    picked = emptyList(); asked = false; testing = false; client.models.value = null; client.test.value = null
                }
            }
        }
    }
    UiGroup { row { UiChoiceRow("Format", null, FORMATS, FORMATS.first { it.lowercase() == format }) { format = it.lowercase(); client.models.value = null; asked = false; testing = false } } }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        UiField(name, { name = it }, field, label = { Text("Name") }, placeholder = { Text("For example My Server") }, singleLine = true)
        UiField(url, { url = it }, field, label = { Text("Address") }, placeholder = { Text(if (format == "anthropic") "https://api.example.com" else "https://api.example.com/v1") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
        UiField(key, { key = it.trim() }, field, label = { Text("API key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
            placeholder = { Text(if (old?.keySet == true) "Saved (…${old.last4.orEmpty()}), leave empty to keep" else "Optional") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
    }
    val waiting = asked && found == null
    UiGroup(header = "Models") {
        row { UiActionRow(if (waiting) "Asking the server" else "Get Models", icon = Icons.Rounded.Download, enabled = url.isNotBlank() && !waiting) { asked = true; client.fetchModels(id, url, key, format) } }
        row {
            Row(Modifier.padding(horizontal = UiTokens.gap, vertical = Space.sm), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                UiField(typed, { typed = it }, Modifier.weight(1f), placeholder = { Text("Search, or type a model id") }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                UiButton("Add", small = true, enabled = typed.isNotBlank() && typed.trim() !in picked) { picked = picked + typed.trim(); typed = "" }
            }
        }
        shownModels(found?.models.orEmpty(), picked, typed).forEach { m ->
            row {
                val on = m in picked
                UiRow(m, copy = false, trailing = { if (on) Icon(Icons.Rounded.Check, "Picked", Modifier.size(UiTokens.rowChevron), tint = p.accent) }) { picked = if (on) picked - m else picked + m }
            }
        }
    }
    found?.error?.let { UiNote(it, error = true) }
    val busy = testing && tested == null
    UiGroup {
        row { UiActionRow(if (busy) "Testing" else "Test", icon = Icons.Rounded.PlayArrow, enabled = url.isNotBlank() && picked.isNotEmpty() && !busy) { testing = true; client.test(id, url, key, format, picked.first()) } }
    }
    tested?.takeIf { testing }?.let { UiNote(it.text, error = !it.ok) }
    if (!sent) answer?.takeIf { it.op != "providers" }?.error?.let { UiNote(it, error = true) }
    Row(Modifier.fillMaxWidth().padding(vertical = UiTokens.gap), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
        UiButton("Cancel", Modifier.weight(1f)) { leave() }
        UiButton(if (sent) "Saving" else "Save", Modifier.weight(1f), prominent = true, enabled = full && !sent) { sent = true; client.save(id, name.trim(), url.trim(), key, format, picked) }
    }
    if (old != null) UiGroup { row { UiActionRow("Remove ${old.name}", icon = Icons.Rounded.Delete, destructive = true) { removing = true } } }
    if (removing) UiAlert(
        { removing = false }, { Text("Remove ${old?.name}?") }, { Text("Removes its key and models. Chats stay.") },
        { UiAlertButton("Remove", destructive = true, main = true) { removing = false; sent = true; client.remove(id) } }, { UiAlertButton("Cancel") { removing = false } },
    )
}
