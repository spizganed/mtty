package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation

private const val NPM_OPENAI = "@ai-sdk/openai-compatible"
private const val NPM_ANTHROPIC = "@ai-sdk/anthropic"
private const val FMT_OPENAI = "OpenAI compatible"
private const val FMT_ANTHROPIC = "Anthropic compatible"

private data class ProviderPreset(val id: String, val name: String, val npm: String, val baseUrl: String)

private val PRESETS = listOf(
    ProviderPreset("openrouter", "OpenRouter", NPM_OPENAI, "https://openrouter.ai/api/v1"),
    ProviderPreset("groq", "Groq", NPM_OPENAI, "https://api.groq.com/openai/v1"),
    ProviderPreset("deepseek", "DeepSeek", NPM_OPENAI, "https://api.deepseek.com/v1"),
    ProviderPreset("together", "Together", NPM_OPENAI, "https://api.together.xyz/v1"),
    ProviderPreset("ollama", "Ollama", NPM_OPENAI, "http://127.0.0.1:11434/v1"),
)

/** Converts a display name like "Token Harbor" into a valid OpenCode provider ID ("token-harbor"). */
internal fun slugifyProviderId(input: String): String {
    val sb = StringBuilder()
    var lastDash = false
    for (ch in input.trim().lowercase()) {
        when {
            ch in 'a'..'z' || ch in '0'..'9' || ch == '_' || ch == '.' -> {
                sb.append(ch)
                lastDash = false
            }
            (ch == '-' || ch == ' ') && sb.isNotEmpty() && !lastDash -> {
                sb.append('-')
                lastDash = true
            }
        }
        if (sb.length >= 64) break
    }
    return sb.toString().trimEnd('-')
}

private val OcModelListSaver = Saver<SnapshotStateList<OcModel>, List<String>>(
    save = { list -> list.flatMap { listOf(it.id, it.name) } },
    restore = { raw ->
        mutableStateListOf<OcModel>().apply {
            raw.chunked(2).forEach { pair ->
                if (pair.size == 2) add(OcModel(pair[0], pair[1]))
            }
        }
    },
)

/**
 * Adds ([providerId] "") or edits one custom OpenCode BYOK provider (`~/.config/opencode/opencode.json` +
 * `~/.local/share/opencode/auth.json`). Supports one-tap presets, live `/models` discovery, and manual model entry.
 */
@Composable
internal fun OpenCodeProviderEditPage(mttyd: Mttyd, providerId: String, onDone: () -> Unit) {
    LaunchedEffect(providerId) {
        mttyd.ocAuth.clearTest()
        mttyd.ocAuth.listProviders()
    }
    DisposableEffect(Unit) { onDispose { mttyd.ocAuth.clearTest() } }

    val state by mttyd.ocAuth.providers.collectAsState()
    val testResult by mttyd.ocAuth.testResult.collectAsState()
    val testing by mttyd.ocAuth.testing.collectAsState()

    if (state == null && providerId.isNotEmpty()) {
        UiSkeletonRows()
        return
    }
    val old = state?.providers?.firstOrNull { it.id == providerId }
    if (providerId.isNotEmpty() && old == null) {
        UiNote("This provider is gone.")
        return
    }

    var displayName by rememberSaveable(providerId) { mutableStateOf(old?.name.orEmpty()) }
    var id by rememberSaveable(providerId) { mutableStateOf(old?.id.orEmpty()) }
    var idEdited by rememberSaveable(providerId) { mutableStateOf(providerId.isNotEmpty()) }
    var format by rememberSaveable(providerId) { mutableStateOf(if (old?.npm == NPM_ANTHROPIC) FMT_ANTHROPIC else FMT_OPENAI) }
    var baseUrl by rememberSaveable(providerId) { mutableStateOf(old?.baseUrl.orEmpty()) }
    var apiKey by rememberSaveable(providerId) { mutableStateOf("") }
    val models = rememberSaveable(providerId, saver = OcModelListSaver) {
        mutableStateListOf<OcModel>().apply { old?.models?.let { addAll(it) } }
    }

    var filter by rememberSaveable(providerId) { mutableStateOf("") }
    var addingModel by remember { mutableStateOf(false) }
    var tried by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }

    LaunchedEffect(state) {
        if (saving && state != null) {
            saving = false
            if (state?.error == null) {
                mttyd.ocAuth.listAccounts()
                mttyd.send("models", "harness" to "opencode")
                onDone()
            }
        }
    }

    val npm = if (format == FMT_ANTHROPIC) NPM_ANTHROPIC else NPM_OPENAI
    val cleanId = id.trim().lowercase()
    val cleanUrl = baseUrl.trim().trimEnd('/')
    val idBad = cleanId.isEmpty() || !cleanId.first().isLetterOrDigit() || cleanId.any { it !in 'a'..'z' && it !in '0'..'9' && it != '.' && it != '_' && it != '-' }
    val urlBad = !(cleanUrl.startsWith("https://") || cleanUrl.startsWith("http://")) || cleanUrl.any { it.isWhitespace() }

    if (providerId.isEmpty()) {
        UiGroup(header = "Presets", footer = "Tap a preset to pre-fill, or enter any OpenAI- or Anthropic-compatible gateway.") {
            row {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad),
                    horizontalArrangement = Arrangement.spacedBy(Space.sm),
                ) {
                    PRESETS.forEach { preset ->
                        UiPickPill(preset.name, "Use ${preset.name} preset", trailing = null) {
                            displayName = preset.name
                            id = preset.id
                            idEdited = true
                            format = if (preset.npm == NPM_ANTHROPIC) FMT_ANTHROPIC else FMT_OPENAI
                            baseUrl = preset.baseUrl
                            mttyd.ocAuth.clearTest()
                        }
                    }
                }
            }
        }
    }

    UiGroup(header = "Provider") {
        row {
            Column(Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad)) {
                UiField(
                    displayName,
                    {
                        displayName = it
                        if (!idEdited) id = slugifyProviderId(it)
                    },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Display name, e.g. Token Harbor") },
                )
                Spacer(Modifier.height(Space.sm))
                UiField(
                    id,
                    {
                        id = it.trim().lowercase()
                        idEdited = true
                    },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = tried && idBad,
                    placeholder = { Text("Provider ID, e.g. tokenharbor") },
                )
                Spacer(Modifier.height(Space.sm))
                UiSegmented(listOf(FMT_OPENAI, FMT_ANTHROPIC), format, copy = false) { format = it }
            }
        }
    }

    UiGroup(
        header = "Connection",
        footer = if (old?.hasKey == true) "API key is stored privately in auth.json (mode 0600). Leave empty to keep the existing key." else "API key is stored privately in auth.json (mode 0600), never in plain backups.",
    ) {
        row {
            Column(Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad)) {
                UiField(
                    baseUrl,
                    { baseUrl = it.trim() },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = tried && urlBad,
                    placeholder = { Text("https://api.example.com/v1") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                Spacer(Modifier.height(Space.sm))
                UiField(
                    apiKey,
                    { apiKey = it.trim() },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(if (old?.hasKey == true) "Keep existing key" else "API key (optional for local servers)") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            }
        }
        row {
            if (testing) {
                UiRow("Testing connection", trailing = { WorkingSpinner() }, enabled = false)
            } else {
                UiActionRow("Test & Fetch Models", icon = Icons.Rounded.Refresh, enabled = !urlBad) {
                    mttyd.ocAuth.testProvider(old?.id ?: cleanId, cleanUrl, npm, apiKey.ifBlank { null })
                }
            }
        }
    }

    testResult?.let { r ->
        if (r.ok) {
            val countText = if (r.models.isEmpty()) "no models listed by /models" else "${r.models.size} models found"
            UiNote("Connected in ${r.latencyMs} ms · $countText.")
        } else {
            UiNote(r.error ?: "Connection test failed.", error = true)
        }
    }

    val discovered = testResult?.takeIf { it.ok && it.models.isNotEmpty() }?.models.orEmpty()
    if (discovered.isNotEmpty()) {
        val chosenIds = models.map { it.id }.toSet()
        val shown = discovered.filter { filter.isBlank() || it.contains(filter.trim(), ignoreCase = true) }.take(25)
        UiGroup(header = "Discovered models", footer = "Tap a model to add or remove it from this provider.") {
            if (discovered.size > 8) {
                row {
                    Column(Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad)) {
                        UiField(
                            filter, { filter = it }, Modifier.fillMaxWidth(), singleLine = true,
                            leadingIcon = { androidx.compose.material3.Icon(Icons.Rounded.Search, null) },
                            placeholder = { Text("Filter ${discovered.size} models") },
                        )
                    }
                }
            }
            shown.forEach { mid ->
                val added = mid in chosenIds
                row {
                    UiRow(
                        mid, copy = false, mono = true,
                        trailing = { if (added) UiPill("Added", PillTone.Good, Icons.Rounded.Check) else UiPill("Add") },
                        onClick = {
                            if (added) models.removeAll { it.id == mid }
                            else models.add(OcModel(mid, mid))
                        },
                    )
                }
            }
        }
    }

    UiGroup(header = "Models", footer = "Models listed here appear in OpenCode's model picker under this provider.") {
        if (models.isEmpty()) {
            row { UiRow("No models added yet", detail = "Use Test & Fetch Models above, or add a model ID manually.", enabled = false) }
        } else {
            models.forEach { m ->
                row {
                    UiRow(
                        m.name.ifBlank { m.id },
                        detail = m.id.takeIf { it != m.name },
                        copy = false,
                        mono = m.id == m.name,
                        trailing = { UiIconButton(Icons.Rounded.Close, "Remove ${m.id}", { models.remove(m) }) },
                    )
                }
            }
        }
        row { UiActionRow("Add Model Manually", icon = Icons.Rounded.Add) { addingModel = true } }
    }

    if (addingModel) {
        AddModelDialog(
            onAdd = { mid, mname ->
                if (models.none { it.id == mid }) models.add(OcModel(mid, mname.ifBlank { mid }))
                addingModel = false
            },
            onDismiss = { addingModel = false },
        )
    }

    if (tried && (idBad || urlBad)) {
        UiNote(if (idBad) "Enter a valid provider ID (letters, digits, '.', '_' or '-')." else "Enter a valid http:// or https:// Base URL.", error = true)
    }
    state?.error?.let { UiNote(it, error = true) }

    UiButton(if (saving) "Saving…" else "Save", Modifier.fillMaxWidth(), prominent = true, enabled = !saving, small = true) {
        tried = true
        if (idBad || urlBad) return@UiButton
        saving = true
        mttyd.ocAuth.saveProvider(
            id = cleanId,
            oldId = old?.id,
            name = displayName.trim().ifBlank { cleanId },
            npm = npm,
            baseUrl = cleanUrl,
            apiKey = apiKey.ifBlank { null },
            models = models.toList(),
        )
    }

    if (old != null) {
        Spacer(Modifier.height(Space.sm))
        UiGroup { row { UiActionRow("Remove Provider", icon = Icons.Rounded.Delete, destructive = true) { removing = true } } }
    }
    if (removing) {
        UiAlert(
            { removing = false },
            { Text("Remove ${old?.name}?") },
            { Text("Removes this provider from OpenCode and deletes its saved API key.") },
            {
                UiAlertButton("Remove", destructive = true, main = true) {
                    mttyd.ocAuth.removeProvider(providerId)
                    mttyd.ocAuth.listAccounts()
                    mttyd.send("models", "harness" to "opencode")
                    removing = false
                    onDone()
                }
            },
            { UiAlertButton("Cancel") { removing = false } },
        )
    }
}

@Composable
private fun AddModelDialog(onAdd: (String, String) -> Unit, onDismiss: () -> Unit) {
    var modelId by remember { mutableStateOf("") }
    var modelName by remember { mutableStateOf("") }
    UiAlert(
        onDismiss,
        { Text("Add model") },
        {
            Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                UiField(modelId, { modelId = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Model ID, e.g. deepseek-v4.1-flash:free") })
                UiField(modelName, { modelName = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Display name (optional)") })
            }
        },
        {
            UiAlertButton("Add", main = true, enabled = modelId.isNotBlank() && modelId.none { it.isWhitespace() }) {
                onAdd(modelId.trim(), modelName.trim())
            }
        },
        { UiAlertButton("Cancel", onClick = onDismiss) },
    )
}
