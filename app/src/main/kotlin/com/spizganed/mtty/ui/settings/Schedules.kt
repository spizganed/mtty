package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Repeat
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.TimePickerLayoutType
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** A scheduled chat (mttyd `schedules.js`). [next]: ms of the next run, null when it does not run again. */
data class Schedule(
    val id: String, val name: String, val cwd: String, val harness: String, val prompt: String,
    val repeat: String, val at: String, val every: Int?, val on: Boolean, val last: Long, val next: Long?,
    val model: String? = null, val effort: String? = null,
    /** The harness that serves [model], as New chat keeps it. */
    val source: String? = null,
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("cwd", cwd).put("harness", harness).put("prompt", prompt)
        .put("repeat", repeat).put("at", at).put("every", every).put("on", on)
        .put("model", model).put("effort", effort).put("source", source) // a null is left out

    /** As mttyd keeps it: the text trimmed, and the start of the prompt for a name. */
    fun named() = prompt.trim().let { t -> copy(prompt = t, name = name.trim().ifEmpty { t }.take(NAME_MAX)) }

    /** As the editor shows it: a name that is only the start of the prompt is no name, so it follows the prompt. */
    fun unnamed() = if (name == prompt.take(NAME_MAX)) copy(name = "") else this

    companion object {
        /** The longest name that mttyd keeps. */
        private const val NAME_MAX = 80
        fun list(a: JSONArray) = (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Schedule(
                o.getString("id"), o.optString("name"), o.getString("cwd"), o.getString("harness"), o.getString("prompt"),
                o.getString("repeat"), o.optString("at"), if (o.isNull("every")) null else o.optInt("every"), o.optBoolean("on", true),
                o.optLong("last"), if (o.isNull("next")) null else o.optLong("next"),
                o.text("model"), o.text("effort"), o.text("source"),
            )
        }
    }
}

/** The agent, account and model that the pickers show for [s]. */
internal fun choiceOf(s: Schedule): AgentChoice {
    val account = s.harness.takeIf { it.startsWith("claude_") }
    val openrouter = s.harness == "openrouter"
    return AgentChoice(if (account != null || openrouter) "claude" else s.harness, account ?: "claude", s.model, s.source ?: if (openrouter) s.harness else null, s.effort)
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

/** The next run: the day of the week is enough within a week. */
private fun nextText(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
    .format(java.time.format.DateTimeFormatter.ofPattern(if (ms - System.currentTimeMillis() < 6 * 86_400_000L) "EEE HH:mm" else "EEE d MMM HH:mm", java.util.Locale.US))

/**
 * Settings, Scheduled chats: a prompt that starts a chat with an agent at set times. mttyd keeps the list and runs it; a
 * run is an ordinary chat, so its done alert tells the user. With the app closed, an alarm starts it (ScheduleAlarm).
 */
@Composable
fun SchedulesSettings(mttyd: Mttyd) {
    val p = uiPaletteOf()
    val list by Schedules.list.collectAsState()
    val agents by mttyd.agentSetup.agents.collectAsState()
    val chips = agentChips(mttyd)
    LaunchedEffect(Unit) { mttyd.send("schedules") }
    var editing by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf<Schedule?>(null) }
    var menu by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<Schedule?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val launch = remember { LaunchPrefs(context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)) }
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
    // A save closes the editor only when mttyd took it: a new list comes. Else the reason shows and the form keeps its text.
    var sending by remember { mutableStateOf<Schedule?>(null) }
    var saved by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(sending) {
        val s = sending ?: return@LaunchedEffect
        // The same entry again gives the same list: nothing to wait for.
        if (Schedules.list.value?.any { it.json().toString() == s.json().toString() } == true) { sending = null; saved = true; return@LaunchedEffect }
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
        if (error == null) saved = true else refused = error
    }
    editing?.let { e ->
        ScheduleEditor(mttyd, launch, chips, e, saved, sending != null, refused, onSave = { refused = null; sending = it }) { editing = null; saved = false; refused = null }
    }
    UiGroup {
        row {
            UiActionRow("New Schedule", icon = UiIcons.Clock, enabled = chips.isNotEmpty()) {
                val agent = launch.lastHarness?.takeIf { it in chips } ?: chips.first()
                val c = AgentChoice(agent, launch.lastAccount ?: "claude", null, null, null).apply { pickAgent(agent, launch.lastPick(agent)) }
                editing = Schedule("", "", launch.lastProject ?: "/root/projects", c.real(mttyd.models.value), "", "daily", "08:00", null, true, 0, null, c.model, c.effort, c.modelSource)
            }
        }
        if (!exact) row {
            UiRow("Exact Alarms", icon = Icons.Rounded.Alarm, value = "Off", chevron = true) {
                runCatching { context.startActivity(ScheduleAlarm.settingsIntent(context)) }
            }
        }
    }
    if (agents.isNotEmpty() && chips.isEmpty()) UiNote("Install an agent first.")
    list?.takeIf { it.isNotEmpty() }?.let { all ->
        UiGroup {
            all.forEach { s ->
                row {
                    Box {
                        UiRow(
                            s.name.ifBlank { s.prompt }, copy = false, detailLines = 1,
                            detail = s.next?.let(::nextText) ?: s.whenText(),
                            leading = brandOfHarness(choiceOf(s).harness)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, UiTokens.rowIcon) } },
                            trailing = { UiSwitch(s.on) { on -> mttyd.send("schedule-save", "schedule" to s.copy(on = on).json()) } },
                        ) { menu = s.id }
                        UiDropdownMenu(menu == s.id, { menu = null }) {
                            UiMenuItem("Run Now", Icons.Rounded.PlayArrow) { menu = null; mttyd.send("schedule-run", "id" to s.id) }
                            UiMenuItem("Edit", UiIcons.Pen) { menu = null; editing = s }
                            UiMenuItem("Remove", Icons.Rounded.Delete, destructive = true) { menu = null; removing = s }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The editor of one scheduled chat: a full page over Settings, not a dialog (the rule: full screens for flows). Folder, agent,
 * model and effort come from the pickers of New chat, the time from the pickers of Android: only the prompt and the name are typed.
 */
@Composable
private fun ScheduleEditor(
    mttyd: Mttyd, launch: LaunchPrefs, chips: List<String>, start: Schedule, saved: Boolean, sending: Boolean, refused: String?,
    onSave: (Schedule) -> Unit, onClose: () -> Unit,
) {
    val opened = remember { start.unnamed() }
    var s by rememberSaveable(stateSaver = ScheduleSaver) { mutableStateOf(opened) }
    FadeDialog(onClose, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false), page = true) { close ->
        LaunchedEffect(saved) { if (saved) close() }
        val leave = discardGuard(s != opened && !sending && !saved, close)
        val p = uiPaletteOf()
        val models by mttyd.models.collectAsState()
        val (projects, lastChat) = folderChoices(mttyd)
        var sheet by remember { mutableStateOf<String?>(null) }
        var browse by remember { mutableStateOf(false) }
        var reposOf by remember { mutableStateOf<Project?>(null) }
        val allFolders = remember { mutableStateOf(false) }
        var choice by remember { mutableStateOf(choiceOf(s)) }
        // What the dialog changed goes into the schedule when it closes. A look with no change keeps an old schedule as it is.
        fun takePick() {
            sheet = null
            val was = choiceOf(s)
            if (listOf(choice.harness, choice.account, choice.model, choice.modelSource, choice.effort) == listOf(was.harness, was.account, was.model, was.modelSource, was.effort)) return
            val real = choice.real(models)
            s = s.copy(harness = real, model = choice.model, effort = choice.effort?.takeIf { it in effortsFor(real, choice.model, models) }, source = choice.modelSource)
        }
        val repeats = listOf("once" to "Once", "daily" to "Daily", "weekdays" to "Weekdays", "hours" to "Hours")
        val onceAt = runCatching { java.time.LocalDateTime.parse(s.at) }.getOrNull()
        val timeOk = when (s.repeat) {
            "hours" -> (s.every ?: 0) in 1..168
            "once" -> onceAt?.isAfter(java.time.LocalDateTime.now()) == true
            else -> Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(s.at)
        }
        val ok = s.prompt.isNotBlank() && s.cwd.startsWith("/") && timeOk
        var pickTimeOf by remember { mutableStateOf<Pair<java.time.LocalTime, (Int, Int) -> Unit>?>(null) }
        var pickDate by remember { mutableStateOf<Pair<java.time.LocalDate, (java.time.LocalDate) -> Unit>?>(null) }
        fun pickTime(h: Int, m: Int, set: (Int, Int) -> Unit) { pickTimeOf = java.time.LocalTime.of(h.coerceIn(0, 23), m.coerceIn(0, 59)) to set }
        val field = Modifier.fillMaxWidth().padding(horizontal = UiTokens.gap, vertical = Space.sm)
        Box(Modifier.fillMaxSize()) {
            val save: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
                UiButton(if (sending) "Saving…" else "Save", prominent = true, small = true, enabled = ok && !sending && !saved) { onSave(s.named()) }
            }
            UiFrame(if (start.id.isEmpty()) "New Schedule" else "Scheduled Chat", actions = save, onBack = leave) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin).padding(bottom = uiFoot())) {
                    UiGroup {
                        row { UiField(s.prompt, { s = s.copy(prompt = it) }, field, placeholder = { Text("Prompt") }, minLines = 3) }
                    }
                    UiGroup {
                        row {
                            UiRow(
                                folderTitle(s.cwd), copy = false, chevron = true,
                                leading = { ProjectIcon(projectIconAt(projects, s.cwd), UiTokens.rowIcon) { Icon(folderMark(s.cwd), null, Modifier.size(UiTokens.rowIcon), tint = p.secondary) } },
                            ) { browse = false; sheet = "folder" }
                        }
                        row {
                            val agent = choiceOf(s)
                            val real = agent.real(models)
                            UiRow(
                                s.model?.let(::modelName) ?: harnessLabel(agent.harness), copy = false, chevron = true,
                                leading = brandOfHarness(agent.harness)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, UiTokens.rowIcon) } },
                                trailing = { EffortMark(startEffort(real, s.model, s.effort, models), newChatEfforts(real, s.model, models)) },
                            ) { choice = choiceOf(s); sheet = "agent" }
                        }
                    }
                    UiGroup {
                        row {
                            UiChoiceRow("Repeat", Icons.Rounded.Repeat, repeats.map { it.second }, (repeats.firstOrNull { it.first == s.repeat } ?: repeats[1]).second) { label ->
                                val r = repeats.first { it.second == label }.first
                                s = s.copy(repeat = r, at = if (r == "once") java.time.LocalDateTime.now().plusHours(1).withSecond(0).withNano(0).toString().take(16) else if (s.repeat == "once" || s.at.isBlank()) "08:00" else s.at, every = if (r == "hours") s.every ?: 3 else null)
                            }
                        }
                        when (s.repeat) {
                            "hours" -> row {
                                val n = s.every ?: 3
                                UiRow("Every", icon = UiIcons.Clock, value = if (n == 1) "1 hour" else "$n hours", trailing = {
                                    UiStepper(canDown = n > 1, canUp = n < 168, onDown = { s = s.copy(every = n - 1) }, onUp = { s = s.copy(every = n + 1) })
                                })
                            }
                            "once" -> {
                                val at = onceAt ?: java.time.LocalDateTime.now().plusHours(1).withSecond(0).withNano(0)
                                row {
                                    UiRow("Date", icon = Icons.Rounded.Event, value = dateText(at.toLocalDate()), chevron = true) {
                                        pickDate = at.toLocalDate() to { day -> s = s.copy(at = at.with(day).toString().take(16)) }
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
                    UiGroup {
                        row { UiField(s.name, { s = s.copy(name = it) }, field, placeholder = { Text("Name (optional)") }, singleLine = true) }
                    }
                    if (!timeOk) UiNote(if (s.repeat == "once") "Pick a future time." else "Check the time.")
                    refused?.let { UiNote(it, error = true) }
                }
            }
            fun take(cwd: String) { s = s.copy(cwd = cwd); sheet = null; reposOf = null }
            UiCover(sheet == "folder" && browse, "Choose Folder", onDismiss = { browse = false }) { FolderBrowser(s.cwd, ::take) }
            UiDialog(sheet == "folder" && !browse, onDismiss = { sheet = null }) {
                val other = s.cwd != "/" && s.cwd != "/sdcard" && projects.none { pr -> pr.path == s.cwd || pr.repos.any { it.path == s.cwd } }
                FolderList(projects, lastChat, s.cwd, other, allFolders, onPick = ::take, onOther = { browse = true }, onRepos = { reposOf = it })
                reposOf?.let { pr -> ReposAlert(pr, s.cwd, ::take) { reposOf = null } }
            }
            UiDialog(sheet == "agent", onDismiss = ::takePick) {
                AgentPicker(mttyd, choice, chips, launch)
            }
            pickTimeOf?.let { (at, set) -> TimeAlert(at, { pickTimeOf = null }) { h, m -> pickTimeOf = null; set(h, m) } }
            pickDate?.let { (day, set) -> DateAlert(day, { pickDate = null }) { pickDate = null; set(it) } }
        }
    }
}

/** A date as the app words it: "Wed 30 Dec", with the year only when it is another year. */
internal fun dateText(day: java.time.LocalDate, today: java.time.LocalDate = java.time.LocalDate.now()): String =
    day.format(java.time.format.DateTimeFormatter.ofPattern(if (day.year == today.year) "EEE d MMM" else "EEE d MMM yyyy", java.util.Locale.US))

/** A picker of Material in the alert of the app. On a screen narrower than the [PICKER_WIDTH] of Material it shrinks as a whole. */
@Composable
private fun PickerAlert(onDismiss: () -> Unit, onOk: () -> Unit, picker: @Composable () -> Unit) {
    UiAlert(
        onDismiss = onDismiss, wide = true, title = null,
        text = {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val base = LocalDensity.current
                val fit = (maxWidth / PICKER_WIDTH).coerceAtMost(1f)
                CompositionLocalProvider(LocalDensity provides Density(base.density * fit, base.fontScale)) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) { picker() }
                }
            }
        },
        confirm = { UiAlertButton("OK", main = true, onClick = onOk) },
        dismiss = { UiAlertButton("Cancel", onClick = onDismiss) },
    )
}

/** The width that the calendar of Material is made for. */
private val PICKER_WIDTH = 360.dp

/** The clock, 24 hours: the dial, or two fields to type in. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeAlert(at: java.time.LocalTime, onDismiss: () -> Unit, onPick: (Int, Int) -> Unit) {
    val p = uiPaletteOf()
    val state = rememberTimePickerState(at.hour, at.minute, is24Hour = true)
    var typing by rememberSaveable { mutableStateOf(false) }
    val colors = TimePickerDefaults.colors(
        clockDialColor = trayColor(), selectorColor = p.accent, clockDialSelectedContentColor = MaterialTheme.colorScheme.onPrimary, clockDialUnselectedContentColor = p.label,
        timeSelectorSelectedContainerColor = p.accent.copy(alpha = UiTokens.BUTTON_LINE), timeSelectorUnselectedContainerColor = trayColor(),
        timeSelectorSelectedContentColor = p.label, timeSelectorUnselectedContentColor = p.secondary,
    )
    PickerAlert(onDismiss, { onPick(state.hour, state.minute) }) {
        if (typing) TimeInput(state, colors = colors) else TimePicker(state, colors = colors, layoutType = TimePickerLayoutType.Vertical)
        UiIconButton(if (typing) UiIcons.Clock else Icons.Rounded.Keyboard, if (typing) "Use the clock" else "Type the time", { typing = !typing })
    }
}

/** The calendar. The picker counts its days in UTC. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateAlert(day: java.time.LocalDate, onDismiss: () -> Unit, onPick: (java.time.LocalDate) -> Unit) {
    val p = uiPaletteOf()
    val state = rememberDatePickerState(initialSelectedDateMillis = day.toEpochDay() * 86_400_000L)
    PickerAlert(onDismiss, { onPick(state.selectedDateMillis?.let { java.time.LocalDate.ofEpochDay(it / 86_400_000L) } ?: day) }) {
        DatePicker(
            state, title = null, showModeToggle = false,
            colors = DatePickerDefaults.colors(
                containerColor = Color.Transparent, headlineContentColor = p.label, weekdayContentColor = p.secondary, subheadContentColor = p.secondary,
                navigationContentColor = p.label, yearContentColor = p.label, dayContentColor = p.label, dividerColor = p.separator,
                selectedDayContainerColor = p.accent, selectedYearContainerColor = p.accent, todayContentColor = p.accent, todayDateBorderColor = p.accent,
                currentYearContentColor = p.accent,
            ),
        )
    }
}
