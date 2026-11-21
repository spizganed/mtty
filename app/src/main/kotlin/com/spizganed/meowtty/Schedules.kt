package com.spizganed.meowtty

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** A scheduled chat (meowttyd `schedules.js`). [next]: ms of the next run, null when it does not run again. */
data class Schedule(
    val id: String, val name: String, val cwd: String, val harness: String, val prompt: String,
    val repeat: String, val at: String, val every: Int?, val on: Boolean, val last: Long, val next: Long?,
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("cwd", cwd).put("harness", harness).put("prompt", prompt)
        .put("repeat", repeat).put("at", at).put("every", every).put("on", on)

    companion object {
        fun list(a: JSONArray) = (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Schedule(
                o.getString("id"), o.optString("name"), o.getString("cwd"), o.getString("harness"), o.getString("prompt"),
                o.getString("repeat"), o.optString("at"), if (o.isNull("every")) null else o.optInt("every"), o.optBoolean("on", true),
                o.optLong("last"), if (o.isNull("next")) null else o.optLong("next"),
            )
        }
    }
}

/** The schedules that meowttyd sent last. */
object Schedules { val list = MutableStateFlow<List<Schedule>?>(null) }

/** When a schedule runs, in words: "Daily at 07:30", "Every 3 hours", "Once, Sat 22 Nov 10:00". */
internal fun Schedule.whenText(): String = when (repeat) {
    "daily" -> "Daily at $at"
    "weekdays" -> "Weekdays at $at"
    "hours" -> if (every == 1) "Every hour" else "Every $every hours"
    else -> "Once, " + runCatching { java.time.LocalDateTime.parse(at).format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM HH:mm", java.util.Locale.US)) }.getOrDefault(at)
}

private fun nextText(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
    .format(java.time.format.DateTimeFormatter.ofPattern("EEE HH:mm", java.util.Locale.US))

/**
 * Settings, Scheduled chats: a prompt that starts a chat with an agent at set times. meowttyd keeps the list and runs it; a
 * run is an ordinary chat, so its done alert tells the user. It runs only while the app runs.
 */
@Composable
fun SchedulesSettings(meowttyd: Meowttyd) {
    val p = glassPaletteOf()
    val list by Schedules.list.collectAsState()
    val agents by meowttyd.agentSetup.agents.collectAsState()
    LaunchedEffect(Unit) { meowttyd.send("schedules"); meowttyd.agentSetup.refreshAgents() }
    var editing by remember { mutableStateOf<Schedule?>(null) }
    var menu by remember { mutableStateOf<String?>(null) }
    val installed = agents.filter { it.installed }
    Column {
        GlassGroup(footer = "A scheduled chat runs only while MeowTTY runs. A run that was missed runs once when the app is back.") {
            row {
                GlassActionRow("New Scheduled Chat", icon = Icons.Rounded.Schedule, enabled = installed.isNotEmpty()) {
                    editing = Schedule("", "", "/root/projects", installed.firstOrNull()?.id ?: "claude", "", "daily", "08:00", null, true, 0, null)
                }
            }
        }
        if (installed.isEmpty()) GlassNote("Install an agent first (Settings, Agents).")
        if (!list.isNullOrEmpty()) GlassGroup(header = "Scheduled") {
            list!!.forEach { s ->
                row {
                    Box {
                        GlassRow(
                            s.name, copy = false,
                            detail = listOfNotNull(s.whenText(), agentLabel(s.harness), s.cwd.substringAfterLast('/').ifEmpty { "root" }, s.next?.let { "next ${nextText(it)}" }).joinToString(" · "),
                            leading = brandOfHarness(s.harness)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, 24.dp) } },
                            trailing = { GlassSwitch(s.on) { on -> meowttyd.send("schedule-save", "schedule" to s.copy(on = on).json()) } },
                        ) { menu = s.id }
                        DropdownMenu(menu == s.id, { menu = null }) {
                            GlassMenuItem("Run Now", Icons.Rounded.PlayArrow) { menu = null; meowttyd.send("schedule-run", "id" to s.id) }
                            GlassMenuItem("Edit…", Icons.Rounded.Edit) { menu = null; editing = s }
                            GlassMenuItem("Remove", Icons.Rounded.Delete, destructive = true) { menu = null; meowttyd.send("schedule-remove", "id" to s.id) }
                        }
                    }
                }
            }
        }
    }
    editing?.let { s -> ScheduleEditor(s, installed, onSave = { meowttyd.send("schedule-save", "schedule" to it.json()); editing = null }) { editing = null } }
}

@Composable
private fun ScheduleEditor(start: Schedule, agents: List<Agent>, onSave: (Schedule) -> Unit, onClose: () -> Unit) {
    var s by remember { mutableStateOf(start) }
    val repeats = listOf("once" to "Once", "daily" to "Daily", "weekdays" to "Weekdays", "hours" to "Hours")
    val timeOk = when (s.repeat) {
        "hours" -> (s.every ?: 0) in 1..168
        "once" -> runCatching { java.time.LocalDateTime.parse(s.at) }.isSuccess
        else -> Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(s.at)
    }
    val ok = s.prompt.isNotBlank() && s.cwd.startsWith("/") && timeOk
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (start.id.isEmpty()) "New Scheduled Chat" else "Edit Scheduled Chat") },
        text = {
            GlassTheme {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(s.name, { s = s.copy(name = it) }, Modifier.fillMaxWidth(), label = { Text("Name (optional)") }, singleLine = true)
                    Box {
                        var pick by remember { mutableStateOf(false) }
                        GlassButton("Agent: ${agents.firstOrNull { it.id == s.harness }?.name ?: agentLabel(s.harness)}", Modifier.fillMaxWidth()) { pick = true }
                        DropdownMenu(pick, { pick = false }) {
                            agents.forEach { a -> androidx.compose.material3.DropdownMenuItem({ Text(a.name) }, { s = s.copy(harness = a.id); pick = false }) }
                        }
                    }
                    OutlinedTextField(s.cwd, { s = s.copy(cwd = it.trim()) }, Modifier.fillMaxWidth(), label = { Text("Folder") }, singleLine = true)
                    OutlinedTextField(s.prompt, { s = s.copy(prompt = it) }, Modifier.fillMaxWidth(), label = { Text("Prompt") }, minLines = 3)
                    GlassSegmented(repeats.map { it.second }, repeats.first { it.first == s.repeat }.second, copy = false) { label ->
                        val r = repeats.first { it.second == label }.first
                        s = s.copy(repeat = r, at = if (r == "once") java.time.LocalDateTime.now().plusHours(1).withSecond(0).withNano(0).toString().take(16) else if (s.repeat == "once" || s.at.isBlank()) "08:00" else s.at, every = if (r == "hours") s.every ?: 3 else null)
                    }
                    when (s.repeat) {
                        "hours" -> OutlinedTextField((s.every ?: "").toString(), { v -> s = s.copy(every = v.filter(Char::isDigit).take(3).toIntOrNull()) }, Modifier.fillMaxWidth(), label = { Text("Every how many hours (1 to 168)") }, singleLine = true)
                        "once" -> OutlinedTextField(s.at, { s = s.copy(at = it.trim()) }, Modifier.fillMaxWidth(), label = { Text("Date and time (2026-11-22T10:00)") }, singleLine = true)
                        else -> OutlinedTextField(s.at, { s = s.copy(at = it.trim()) }, Modifier.fillMaxWidth(), label = { Text("Time (HH:MM)") }, singleLine = true)
                    }
                    if (!timeOk) Text("Check the time.", Modifier.padding(start = 4.dp), style = GlassTokens.footnote, color = androidx.compose.material3.MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton({ onSave(s) }, enabled = ok) { Text("Save") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}
