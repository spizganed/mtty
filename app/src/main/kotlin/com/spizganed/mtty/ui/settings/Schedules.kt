package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** A scheduled chat (mttyd `schedules.js`). [next]: ms of the next run, null when it does not run again. */
data class Schedule(
    val id: String, val name: String, val cwd: String, val harness: String, val prompt: String,
    val repeat: String, val at: String, val every: Int?, val on: Boolean, val last: Long, val next: Long?,
    val model: String? = null,
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("cwd", cwd).put("harness", harness).put("prompt", prompt)
        .put("repeat", repeat).put("at", at).put("every", every).put("on", on)
        .also { if (model != null) it.put("model", model) }

    companion object {
        fun list(a: JSONArray) = (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Schedule(
                o.getString("id"), o.optString("name"), o.getString("cwd"), o.getString("harness"), o.getString("prompt"),
                o.getString("repeat"), o.optString("at"), if (o.isNull("every")) null else o.optInt("every"), o.optBoolean("on", true),
                o.optLong("last"), if (o.isNull("next")) null else o.optLong("next"),
                o.optString("model").ifBlank { null },
            )
        }
    }
}

private fun scheduleOf(json: String) = runCatching { Schedule.list(JSONArray().put(JSONObject(json))).first() }.getOrNull()

/** Keeps the schedule that the editor holds over a recreation of the activity (a font or dark mode change). */
private val ScheduleSaver = Saver<Schedule, String>(save = { it.json().toString() }, restore = { scheduleOf(it) })
private val DraftSaver = Saver<Schedule?, String>(save = { it?.json()?.toString().orEmpty() }, restore = { scheduleOf(it) })

/** The schedules that mttyd sent last. */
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
 * Settings, Chats and alerts, Scheduled chats: a prompt that starts a chat with an agent at set times. mttyd keeps the list and runs it; a
 * run is an ordinary chat, so its done alert tells the user. With the app closed, an alarm starts it (ScheduleAlarm).
 */
@Composable
fun SchedulesSettings(mttyd: Mttyd) {
    val p = uiPaletteOf()
    val list by Schedules.list.collectAsState()
    val agents by mttyd.agentSetup.agents.collectAsState()
    LaunchedEffect(Unit) { mttyd.send("schedules"); mttyd.agentSetup.refreshAgents() }
    var editing by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf<Schedule?>(null) }
    var menu by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<Schedule?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    // The answer comes from a system screen: read it again while this page shows.
    var exact by remember { mutableStateOf(ScheduleAlarm.exact(context)) }
    ResumeCheck {
        val now = ScheduleAlarm.exact(context)
        // Allowed now: set the alarm again, as an exact one.
        if (now && !exact) Schedules.list.value?.let { ScheduleAlarm.arm(context, it) }
        exact = now
    }
    removing?.let { s ->
        AlertDialog(
            onDismissRequest = { removing = null }, title = { Text("Remove ${s.name.ifBlank { "This Chat" }}?") }, text = { Text("Its prompt and times are deleted.") },
            confirmButton = { UiAlertButton("Remove", destructive = true) { removing = null; mttyd.send("schedule-remove", "id" to s.id) } },
            dismissButton = { UiAlertButton("Cancel") { removing = null } },
        )
    }
    val installed = agents.filter { it.installed }
    // A save closes the editor only when mttyd took it: a new list comes. Else the reason shows and the form keeps its text.
    var sending by remember { mutableStateOf<Schedule?>(null) }
    var refused by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(sending) {
        val s = sending ?: return@LaunchedEffect
        // The same entry again gives the same list: nothing to wait for.
        if (Schedules.list.value?.any { it.json().toString() == s.json().toString() } == true) { sending = null; editing = null; return@LaunchedEffect }
        val before = Schedules.list.value
        val error = kotlinx.coroutines.coroutineScope {
            val answer = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                merge(Schedules.list.filter { it != before }.map { null }, mttyd.events.filterIsInstance<com.spizganed.mtty.daemon.Event.Failed>().map { it.error }).first()
            }
            kotlinx.coroutines.yield()
            mttyd.send("schedule-save", "schedule" to s.json())
            answer.await()
        }
        sending = null
        if (error == null) editing = null else refused = error
    }
    // The editor is a sub-page: it slides in over the list, and the list slides back when it closes.
    val edit = editing
    var lastEdit by remember { mutableStateOf(edit) }
    if (edit != null) lastEdit = edit
    val reduced = Motion.reduced()
    androidx.compose.animation.AnimatedContent(
        edit != null,
        transitionSpec = { UiMotion.push(targetState, reduced) },
        label = "schedule-page",
    ) { editorShown ->
    if (editorShown) lastEdit?.let { e -> Column { ScheduleEditor(e, installed, sending != null, refused, onSave = { refused = null; sending = it }) { editing = null } } }
    else Column {
        UiGroup(footer = if (exact) "A scheduled chat runs on time also when mtty is closed. After a restart of the phone, open mtty once. A run that was missed runs once when the app is back."
            else "Without exact alarms a scheduled chat can wait for you when mtty is closed: a notification asks you to open the app. After a restart of the phone, open mtty once.") {
            row {
                UiActionRow("Schedule a Chat", icon = UiIcons.Clock, enabled = installed.isNotEmpty()) {
                    editing = Schedule("", "", "/root/projects", installed.firstOrNull()?.id ?: "claude", "", "daily", "08:00", null, true, 0, null)
                }
            }
            if (!exact) row {
                UiActionRow("Allow Exact Alarms", icon = Icons.Rounded.Alarm) {
                    runCatching { context.startActivity(ScheduleAlarm.settingsIntent(context)) }
                }
            }
        }
        androidx.compose.animation.Crossfade(if (installed.isEmpty()) 0 else if (list?.isEmpty() == true) 1 else 2, animationSpec = UiMotion.fade(), label = "schedule-empty") { state ->
        if (state == 0) UiNote("Install an agent first (Settings, Agents).")
        else if (state == 1) UiNote("No scheduled chats yet. A scheduled chat sends a prompt to an agent at the time you pick: for example a check of your repos each morning, or a summary every 3 hours.")
        else if (!list.isNullOrEmpty()) UiGroup(header = "Scheduled") {
            list!!.forEach { s ->
                row {
                    Box {
                        UiRow(
                            s.name, copy = false, chevron = true,
                            detail = listOfNotNull(s.whenText(), agentLabel(s.harness), s.cwd.substringAfterLast('/').ifEmpty { "root" }, s.next?.let { "next ${nextText(it)}" }).joinToString(" · "), detailLines = 1, detailIconPath = s.cwd,
                            leading = brandOfHarness(s.harness)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, 24.dp) } },
                            trailing = { UiSwitch(s.on) { on -> mttyd.send("schedule-save", "schedule" to s.copy(on = on).json()) } },
                        ) { menu = s.id }
                        UiDropdownMenu(menu == s.id, { menu = null }) {
                            UiMenuItem("Run Now", Icons.Rounded.PlayArrow) { menu = null; mttyd.send("schedule-run", "id" to s.id) }
                            UiMenuItem("Edit…", UiIcons.Pen) { menu = null; editing = s }
                            UiMenuItem("Remove", Icons.Rounded.Delete, destructive = true) { menu = null; removing = s }
                        }
                    }
                }
            }
        }
        }
    }
    }
}

/**
 * The editor of one scheduled chat: a full page in Settings, not a dialog (the rule: full screens for flows). Back closes it
 * with no change. The time comes from the pickers of Android, not from typed text.
 */
@Composable
private fun ScheduleEditor(start: Schedule, agents: List<Agent>, sending: Boolean, refused: String?, onSave: (Schedule) -> Unit, onClose: () -> Unit) {
    var s by rememberSaveable(stateSaver = ScheduleSaver) { mutableStateOf(start) }
    val leave = discardGuard(s.json().toString() != start.json().toString() && !sending, onClose)
    androidx.activity.compose.BackHandler(s.json().toString() == start.json().toString() || sending) { onClose() }
    val context = androidx.compose.ui.platform.LocalContext.current
    val repeats = listOf("once" to "Once", "daily" to "Daily", "weekdays" to "Weekdays", "hours" to "Hours")
    val onceAt = runCatching { java.time.LocalDateTime.parse(s.at) }.getOrNull()
    val timeOk = when (s.repeat) {
        "hours" -> (s.every ?: 0) in 1..168
        "once" -> onceAt?.isAfter(java.time.LocalDateTime.now()) == true
        else -> Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(s.at)
    }
    val ok = s.prompt.isNotBlank() && s.cwd.startsWith("/") && timeOk
    val ground = uiPaletteOf().sheet
    fun pickTime(h: Int, m: Int, set: (Int, Int) -> Unit) = android.app.TimePickerDialog(context, { _, hh, mm -> set(hh, mm) }, h, m, true).showOn(ground)
    val field = Modifier.fillMaxWidth().padding(horizontal = UiTokens.gap, vertical = Space.sm)
    UiGroup(header = "Chat", footer = "The prompt goes to a new chat of the agent, in the folder.") {
        row { UiField(s.name, { s = s.copy(name = it) }, field, placeholder = { Text("Name (optional)") }, singleLine = true) }
        row {
            Box {
                var pick by remember { mutableStateOf(false) }
                UiRow("Agent", icon = UiIcons.Helper, value = agents.firstOrNull { it.id == s.harness }?.name ?: agentLabel(s.harness), chevron = true) { pick = true }
                UiDropdownMenu(pick, { pick = false }) {
                    agents.forEach { a -> UiMenuItem(a.name, UiIcons.Helper, trailing = if (a.id == s.harness) ({ androidx.compose.material3.Icon(Icons.Rounded.Check, null, tint = uiPaletteOf().accent) }) else null) { s = s.copy(harness = a.id); pick = false } }
                }
            }
        }
        row { UiField(s.cwd, { s = s.copy(cwd = it.trim()) }, field, placeholder = { Text("Folder, for example /root/projects") }, singleLine = true, isError = s.cwd.isNotEmpty() && !s.cwd.startsWith("/")) }
        row { UiField(s.prompt, { s = s.copy(prompt = it) }, field, placeholder = { Text("Prompt") }, minLines = 3) }
    }
    UiGroup(header = "When", footer = "It runs only while mtty runs. A missed run runs once when the app is back.") {
        row {
            UiChoiceRow("Repeat", Icons.Rounded.Repeat, repeats.map { it.second }, (repeats.firstOrNull { it.first == s.repeat } ?: repeats[1]).second) { label ->
                val r = repeats.first { it.second == label }.first
                s = s.copy(repeat = r, at = if (r == "once") java.time.LocalDateTime.now().plusHours(1).withSecond(0).withNano(0).toString().take(16) else if (s.repeat == "once" || s.at.isBlank()) "08:00" else s.at, every = if (r == "hours") s.every ?: 3 else null)
            }
        }
        when (s.repeat) {
            "hours" -> row {
                val n = s.every ?: 3
                UiRow("Every", icon = UiIcons.Clock, value = "$n hours", trailing = {
                    UiStepper(canDown = n > 1, canUp = n < 168, onDown = { s = s.copy(every = n - 1) }, onUp = { s = s.copy(every = n + 1) })
                })
            }
            "once" -> {
                val at = onceAt ?: java.time.LocalDateTime.now().plusHours(1).withSecond(0).withNano(0)
                row {
                    UiRow("Date", icon = Icons.Rounded.Event, value = at.toLocalDate().toString(), chevron = true) {
                        android.app.DatePickerDialog(context, { _, y, mo, d -> s = s.copy(at = at.withYear(y).withMonth(mo + 1).withDayOfMonth(d).toString().take(16)) }, at.year, at.monthValue - 1, at.dayOfMonth).showOn(ground)
                    }
                }
                row { UiRow("Time", icon = UiIcons.Clock, value = "%02d:%02d".format(at.hour, at.minute), chevron = true) { pickTime(at.hour, at.minute) { hh, mm -> s = s.copy(at = at.withHour(hh).withMinute(mm).toString().take(16)) } } }
            }
            else -> row {
                val (h, m) = s.at.split(':').mapNotNull { it.toIntOrNull() }.let { (it.getOrNull(0) ?: 8) to (it.getOrNull(1) ?: 0) }
                UiRow("Time", icon = UiIcons.Clock, value = "%02d:%02d".format(h, m), chevron = true) { pickTime(h, m) { hh, mm -> s = s.copy(at = "%02d:%02d".format(hh, mm)) } }
            }
        }
    }
    val why = when {
        s.prompt.isBlank() -> "Type a prompt."
        !s.cwd.startsWith("/") -> "The folder starts with /."
        !timeOk -> if (s.repeat == "once") "Pick a time in the future." else "Check the time."
        else -> null
    }
    why?.let { UiNote(it) }
    refused?.let { UiNote(it, error = true) }
    Row(Modifier.fillMaxWidth().padding(top = Space.sm), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
        UiButton("Cancel", Modifier.weight(1f), icon = Icons.Rounded.Close, small = true) { leave() }
        UiButton(if (sending) "Saving" else "Save", Modifier.weight(1f), icon = Icons.Rounded.Check, prominent = true, small = true, enabled = ok && !sending) { onSave(s) }
    }
}

/** Shows a picker of Android on the ground of the app: it has a grey one of its own. */
private fun android.app.Dialog.showOn(ground: androidx.compose.ui.graphics.Color) {
    window?.decorView?.backgroundTintList = android.content.res.ColorStateList.valueOf(ground.toArgb())
    show()
}
