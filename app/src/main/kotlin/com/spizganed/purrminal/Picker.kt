package com.spizganed.purrminal

import android.content.ClipboardManager
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Switch
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow

/** The model and effort of the session, above the chat box. A tap opens the model sheet. */
@Composable
fun ModelPill(usage: Usage, onClick: () -> Unit) {
    Row(
        Modifier.padding(start = 12.dp).heightIn(min = 48.dp).clip(RoundedCornerShape(50)).clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            listOfNotNull(usage.model, usage.effort).joinToString(" · "),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
        )
        Icon(Icons.Rounded.ExpandMore, "Change model", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** True when [id] from the status line is the model [m]. Claude Code aliases ("opus") match their full id. */
private fun selected(m: Model, id: String?) = id != null && (id == m.id || id.startsWith("claude-${m.id}-"))

/**
 * Model and effort for the running session. The change applies at once, through /model and /effort.
 * /model also saves the model as the default for new sessions.
 * Effort shows only for Claude models: other models ignore it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSheet(models: Models?, hidden: Set<String>, usage: Usage, onModel: (String) -> Unit, onEffort: (String) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
            Text("Model", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(8.dp))
            if (models == null) {
                Text("Loading models…", Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                models.list.filter { it.id !in hidden || selected(it, usage.modelId) }.forEach { m ->
                    val on = selected(m, usage.modelId)
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (on) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface)
                            .clickable { if (!on) onModel(m.id) }.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(m.name, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                            Text(m.id, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                        }
                        if (on) Icon(Icons.Rounded.Check, "In use", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            if (usage.modelId?.startsWith("claude-") == true && models.efforts.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Text("Effort", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    models.efforts.forEach { e -> Chip(e, e == usage.effort) { if (e != usage.effort) onEffort(e) } }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "Claude Code also saves the model as the default for new sessions.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
            )
        }
    }
}

/** The OpenCode Go key. agentd saves it in the Claude Code settings of the opencodeGO harness. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoKeySheet(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalView.current.context
    var key by remember { mutableStateOf("") }
    ModalBottomSheet(onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
            Text("OpenCode Go key", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(8.dp))
            Text(
                "opencodeGO needs the API key of an OpenCode workspace with a Go subscription. Find it on opencode.ai, in the workspace.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                key, { key = it.trim() }, Modifier.fillMaxWidth(),
                label = { Text("Key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
            )
            Spacer(Modifier.height(12.dp))
            Row {
                TextButton({
                    val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                    key = clip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim() ?: ""
                }) { Text("Paste") }
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Button({ onSave(key) }, enabled = key.length >= 10) { Text("Save") }
            }
        }
    }
}

/** The models the user hides from the model sheet, by harness. Kept in the app preferences. */
class HiddenModels(private val prefs: SharedPreferences) {
    val map = MutableStateFlow(
        prefs.all.filterKeys { it.startsWith(PREFIX) }
            .mapNotNull { (k, v) -> (v as? Set<*>)?.let { k.removePrefix(PREFIX) to it.filterIsInstance<String>().toSet() } }
            .toMap(),
    )

    fun toggle(harness: String, id: String) {
        val set = map.value[harness].orEmpty().let { if (id in it) it - id else it + id }
        map.value += harness to set
        prefs.edit().putStringSet(PREFIX + harness, set).apply()
    }

    private companion object {
        const val PREFIX = "hidden."
    }
}

/**
 * Settings: the skills of each harness with a switch, then a checkmark on each model that shows in the model sheet.
 * A skill switch writes the harness settings; Claude Code reads them for the next prompt.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    skills: Map<String, List<Skill>>,
    onSkill: (String, String, Boolean) -> Unit,
    models: Map<String, Models>,
    hidden: Map<String, Set<String>>,
    onToggle: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 32.dp).verticalScroll(rememberScrollState())) {
            Text("Settings", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            skills.filterValues { it.isNotEmpty() }.forEach { (harness, list) ->
                Spacer(Modifier.height(20.dp))
                Text("Skills · $harness", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                list.forEach { skill ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp))
                            .clickable { onSkill(harness, skill.name, !skill.on) }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(skill.name, color = MaterialTheme.colorScheme.onSurface)
                            Text(skill.description, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                        }
                        Switch(skill.on, { onSkill(harness, skill.name, it) })
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            Text("Models", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(4.dp))
            Text("Models with a checkmark show in the model sheet.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            models.filterValues { it.list.isNotEmpty() }.forEach { (harness, m) ->
                Spacer(Modifier.height(20.dp))
                Text(harness, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                m.list.forEach { model ->
                    val on = model.id !in hidden[harness].orEmpty()
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                            .clickable { onToggle(harness, model.id) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(on, { onToggle(harness, model.id) })
                        Column(Modifier.weight(1f)) {
                            Text(model.name, color = MaterialTheme.colorScheme.onSurface)
                            Text(model.id, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

/** Slash commands that match the typed text. A tap puts the command in the chat box. */
@Composable
fun SlashHints(draft: String, commands: List<Command>, onPick: (String) -> Unit) {
    val typed = draft.removePrefix("/")
    val list = commands.filter { it.name.startsWith(typed, ignoreCase = true) } +
        commands.filter { !it.name.startsWith(typed, ignoreCase = true) && it.name.contains(typed, ignoreCase = true) }
    if (list.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().padding(bottom = 6.dp).heightIn(max = 240.dp).clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface).verticalScroll(rememberScrollState()),
    ) {
        list.forEach { c ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onPick("/${c.name} ") }.padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("/${c.name}", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Spacer(Modifier.width(10.dp))
                Text(c.description, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
