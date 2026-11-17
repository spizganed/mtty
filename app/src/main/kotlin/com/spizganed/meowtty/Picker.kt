package com.spizganed.meowtty

import androidx.compose.material.icons.rounded.Terminal
import android.content.ClipboardManager
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import kotlinx.coroutines.flow.MutableStateFlow

/** The permission mode of the session as a button: a tap opens the session sheet, where the modes are listed. */
@Composable
fun ModeButton(mode: String, onClick: () -> Unit) {
    val view = LocalView.current
    Row(
        Modifier.padding(start = Space.xs).heightIn(min = 40.dp).clip(Corners.pill).clickable {
            view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
            onClick()
        }.padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(PERMISSION_MODES.firstOrNull { it.first == mode }?.second ?: mode, color = MaterialTheme.colorScheme.primary, fontSize = TextSize.small)
    }
}

/** The model and effort of the session, above the chat box. A tap opens the model sheet. */
@Composable
fun ModelPill(usage: Usage, onClick: () -> Unit) {
    Row(
        Modifier.padding(start = Space.md).heightIn(min = 40.dp).clip(Corners.pill).clickable(onClick = onClick)
            .padding(horizontal = Space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            listOfNotNull(usage.model, usage.effort).joinToString(" · "),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = TextSize.small,
        )
        Icon(Icons.Rounded.ExpandMore, "Change model", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * The name of the model [id] in [list] (the model list of the agent), or null. An id with a provider in front ("custom:x",
 * as Hermes reports it) matches the model "x" too.
 */
internal fun modelShownName(id: String?, list: List<Model>?): String? {
    if (id == null || list == null) return null
    return (list.firstOrNull { selected(it, id) } ?: list.firstOrNull { selected(it, id.substringAfter(':')) })?.name
}

/** True when [id] from the status line is the model [m]. Claude Code aliases ("opus") match their full id. */
internal fun selected(m: Model, id: String?) = id != null && (id == m.id || id.startsWith("claude-${m.id}-") || m.id.endsWith("/$id")) // pi lists "provider/model" and reports "model"

/**
 * Model and effort for the running session. The change applies at once, through /model and /effort.
 * /model also saves the model as the default for new sessions.
 * Effort shows only for Claude models: other models ignore it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSheet(
    harness: String?,
    models: Models?,
    levels: List<String>,
    hidden: Set<String>,
    usage: Usage?,
    mode: String?,
    bypassAllowed: Boolean,
    onModel: (String) -> Unit,
    onEffort: (String) -> Unit,
    onMode: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = Space.lg).padding(bottom = Space.xxl).scrollFaded()) {
            if (models != null && usage != null) {
                SheetTitle("Model")
                val choices = models.list.filter { it.usable && (it.id !in hidden || selected(it, usage.modelId)) }
                // A long list (pi lists every OpenRouter model) gets a search box. The model in use stays in the list.
                var query by remember { mutableStateOf("") }
                if (choices.size > 10) {
                    OutlinedTextField(
                        query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search models") }, singleLine = true,
                        trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Rounded.Close, "Clear the search") } },
                    )
                    Spacer(Modifier.height(Space.sm))
                }
                Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    choices.filter { query.isBlank() || selected(it, usage.modelId) || it.name.contains(query, true) || it.id.contains(query, true) }.forEach { m ->
                        OptionRow(m.name, m.id, selected(m, usage.modelId), brandOfModel(m.id + " " + m.name) ?: "") { onModel(m.id) }
                    }
                }
                // The levels come from sessionEfforts: Claude effort, pi thinking, OpenCode variants, Codex reasoning per model.
                val pi = isPiHarness(harness)
                if (levels.isNotEmpty()) {
                    SheetTitle(if (pi) "Thinking" else "Effort")
                    Row(Modifier.hScrollFaded(), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                        val now = usage.effort ?: if (harness == "opencode") "default" else null
                        levels.forEach { e -> Chip(e, e == now) { if (e != now) onEffort(e) } }
                    }
                }
            }
            if (mode != null) {
                SheetTitle("Permission mode")
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    PERMISSION_MODES.filter { it.first != "bypassPermissions" || bypassAllowed || mode == it.first }.forEach { (id, name) ->
                        OptionRow(name, MODE_HELP[id].orEmpty(), id == mode) { onMode(id) }
                    }
                }
                if (!bypassAllowed) {
                    Text(
                        "Bypass is off for this session. Pick Bypass in New chat to use it in the next one.",
                        color = muted, fontSize = TextSize.small, modifier = Modifier.padding(top = Space.sm),
                    )
                }
            }
            if (models != null && usage != null && !isPiHarness(harness) && harness != "opencode" && harness != "codex") {
                Spacer(Modifier.height(Space.lg))
                Text("Claude Code also saves the model as the default for new sessions.", color = muted, fontSize = TextSize.small)
            }
        }
    }
}

/** What each permission mode does, in one line. */
internal val PERMISSION_HELP get() = MODE_HELP

private val MODE_HELP = mapOf(
    "manual" to "Asks before each edit and each command.",
    "acceptEdits" to "Edits files with no question. Asks before commands.",
    "plan" to "Plans first. Changes nothing until you approve the plan.",
    "auto" to "Runs what is safe and asks about the rest.",
    "bypassPermissions" to "Runs every command with no question.",
)

/** One choice in a sheet: a name, a line of help, and an accent outline plus a check on the choice in use.
 *  The ground is the same for every row, as for a [Chip]. */
@Composable
private fun OptionRow(title: String, help: String, on: Boolean, brand: String? = null, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(Corners.medium)
            .background(cs.surfaceVariant).border(Outline.picked, if (on) cs.primary else Color.Transparent, Corners.medium)
            .clickable { if (!on) onClick() }.padding(horizontal = Space.lg, vertical = Space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // A list with icons keeps the slot of a row that has none: the titles stay in line. Brand null: a list with no icons.
        if (brand != null) {
            if (hasBrandIcon(brand)) BrandIcon(brand, cs.onSurfaceVariant, 18.dp) else Spacer(Modifier.width(18.dp))
            Spacer(Modifier.width(Space.md))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = if (on) cs.primary else cs.onSurface, fontWeight = FontWeight.SemiBold)
            if (help.isNotEmpty()) Text(help, color = cs.onSurfaceVariant, fontSize = TextSize.caption)
        }
        if (on) Icon(Icons.Rounded.Check, "In use", tint = cs.primary)
    }
}

/** A section title of the model sheet. All sections use this one style. */
@Composable
private fun SheetTitle(text: String) {
    Text(text, Modifier.padding(top = Space.lg, bottom = Space.sm), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
}

/** The OpenCode Go key. meowttyd saves it in opencode.env. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoKeySheet(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalView.current.context
    var key by remember { mutableStateOf("") }
    ModalBottomSheet(onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = Space.lg).padding(bottom = Space.xxl)) {
            Text("OpenCode Go key", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(Space.sm))
            Text(
                "Paste the API key of your OpenCode Go workspace (opencode.ai).",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(Space.lg))
            OutlinedTextField(
                key, { key = it.trim() }, Modifier.fillMaxWidth(),
                label = { Text("Key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
            )
            Spacer(Modifier.height(Space.md))
            Row {
                TextButton({
                    val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                    key = clip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim() ?: ""
                }) { Text("Paste") }
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.width(Space.sm))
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

/** Slash commands that match the typed text. A tap puts the command in the chat box. */
@Composable
fun SlashHints(draft: String, commands: List<Command>, onPick: (String) -> Unit) {
    val typed = draft.removePrefix("/")
    val list = commands.filter { it.name.startsWith(typed, ignoreCase = true) } +
        commands.filter { !it.name.startsWith(typed, ignoreCase = true) && it.name.contains(typed, ignoreCase = true) }
    if (list.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().padding(bottom = 6.dp).heightIn(max = 240.dp).clip(Corners.large)
            .background(MaterialTheme.colorScheme.surface).verticalScroll(rememberScrollState()),
    ) {
        list.forEach { c ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onPick("/${c.name} ") }.padding(horizontal = Space.lg, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("/${c.name}", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, fontSize = TextSize.body)
                Spacer(Modifier.width(10.dp))
                Text(c.description, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Claude Code permission modes, with the names the app shows. */
val PERMISSION_MODES = listOf(
    "manual" to "Manual",
    "acceptEdits" to "Accept edits",
    "plan" to "Plan",
    "auto" to "Auto",
    "bypassPermissions" to "Bypass",
)

/** The model, the source (the harness that serves it) and the effort of an agent default. */
data class AgentDefault(val model: String, val source: String?, val effort: String?)

/** How new Claude Code windows start: the permission mode, and if bypass permissions is in the Shift+Tab cycle. */
class LaunchPrefs(private val prefs: SharedPreferences) {
    /** The keys row of the terminal tab. */
    val keys = KeysPrefs(prefs)

    /** The shortcuts at the foot of the session drawer. */
    val shortcuts = ShortcutPrefs(prefs)

    /** Bypass is the default of a new window: the agent runs every command with no question. Null: Claude Code's own mode. */
    val mode = MutableStateFlow(prefs.getString(MODE, "bypassPermissions"))
    /** Bypass stays in the Shift+Tab cycle, so a window can go back to it after another mode. */
    val bypass = MutableStateFlow(prefs.getBoolean(BYPASS, true))
    /** The program of the shell harness. Null: meowttyd uses its own default. */
    val shell = MutableStateFlow(prefs.getString(SHELL, null))

    /** A microphone button in the message box: the speech comes back as text. Off by default. */
    val voice = MutableStateFlow(prefs.getBoolean(VOICE, false))

    fun setVoice(on: Boolean) {
        voice.value = on
        prefs.edit().putBoolean(VOICE, on).apply()
    }

    /** New Claude Code sessions start chat only (no terminal screen). Off: chat and terminal. */
    val chatOnly = MutableStateFlow(prefs.getBoolean(CHAT_ONLY, true))

    /** The capabilities of an agent from meowttyd (agents.js). The screens that own a link set it. Null result: an old meowttyd. */
    var agentCaps: (String) -> Caps? = { null }

    /** A resumed or new chat of this harness starts chat only when the setting is on. An agent with no terminal always does. */
    fun headlessFor(harness: String) = startsChatOnly(harness, chatOnly.value, agentCaps(harness))

    fun setChatOnly(on: Boolean) {
        chatOnly.value = on
        prefs.edit().putBoolean(CHAT_ONLY, on).apply()
    }

    /** An alert opens as a floating bubble. Off by default. */
    val bubbles = MutableStateFlow(prefs.getBoolean(Notify.BUBBLES, Notify.BUBBLES_DEFAULT))

    fun setBubbles(on: Boolean) {
        bubbles.value = on
        prefs.edit().putBoolean(Notify.BUBBLES, on).apply()
    }

    /** The choices of the last session started: the New session screen opens with them. Null: no choice yet. */
    val lastProject: String? get() = prefs.getString(LAST_PROJECT, null)
    val lastHarness: String? get() = prefs.getString(LAST_HARNESS, null)
    val lastModel: String? get() = prefs.getString(LAST_MODEL, null)
    /** The harness that served the last model: Claude Code and its Go variant list the same ids. */
    val lastSource: String? get() = prefs.getString(LAST_SOURCE, null)
    val lastEffort: String? get() = prefs.getString(LAST_EFFORT, null)

    /** The Claude Code account of the last session: its harness ("claude", "claude_<id>"). The New session screen opens with it. */
    val lastAccount: String? get() = prefs.getString(LAST_ACCOUNT, null)

    fun saveAccount(harness: String) { prefs.edit().putString(LAST_ACCOUNT, harness).apply() }

    /** The session in front when the app closed: the app opens it again. */
    val lastSession: String? get() = prefs.getString(LAST_SESSION, null)

    fun saveSession(name: String) { prefs.edit().putString(LAST_SESSION, name).apply() }

    fun saveLast(project: String?, harness: String, model: String?, effort: String?, source: String? = null) {
        prefs.edit().putString(LAST_PROJECT, project).putString(LAST_HARNESS, harness).putString(LAST_MODEL, model)
            .putString(LAST_EFFORT, effort).putString(LAST_SOURCE, source).apply()
    }

    /** The default model of an agent: a new session of it starts with it. Null: no default, the agent picks. */
    fun agentDefault(harness: String): AgentDefault? =
        prefs.getString("default.$harness.model", null)?.let { AgentDefault(it, prefs.getString("default.$harness.source", null), prefs.getString("default.$harness.effort", null)) }

    fun setAgentDefault(harness: String, d: AgentDefault?) {
        prefs.edit().apply {
            if (d == null) { remove("default.$harness.model"); remove("default.$harness.source"); remove("default.$harness.effort") }
            else { putString("default.$harness.model", d.model); putString("default.$harness.source", d.source); putString("default.$harness.effort", d.effort) }
        }.apply()
        defaultsChanged.value++
    }

    /** Counts the changes of the agent defaults, so a screen that shows them updates. */
    val defaultsChanged = MutableStateFlow(0)

    fun setShell(s: String) {
        shell.value = s
        prefs.edit().putString(SHELL, s).apply()
    }

    fun setMode(m: String?) {
        mode.value = m
        prefs.edit().putString(MODE, m).apply()
    }

    fun setBypass(on: Boolean) {
        bypass.value = on
        prefs.edit().putBoolean(BYPASS, on).apply()
    }

    /** The fields for the meowttyd `new` and `window` messages. */
    fun fields(): Array<Pair<String, Any?>> = arrayOf("mode" to mode.value, "bypass" to bypass.value, "shell" to shell.value)

    private companion object {
        const val MODE = "launch.mode"
        const val BYPASS = "launch.bypass"
        const val SHELL = "launch.shell"
        const val VOICE = "voice"
        const val CHAT_ONLY = "launch.chatOnly"
        const val LAST_PROJECT = "last.project"
        const val LAST_HARNESS = "last.harness"
        const val LAST_MODEL = "last.model"
        const val LAST_SOURCE = "last.source"
        const val LAST_ACCOUNT = "last.account"
        const val LAST_EFFORT = "last.effort"
        const val LAST_SESSION = "last.session"
    }
}

/** The shell of your own windows: fish (default) or bash. Agents always run their commands in bash. */
@Composable
fun ShellSettings(launch: LaunchPrefs, shells: List<String>) {
    if (shells.isEmpty()) return
    val shell by launch.shell.collectAsState()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(androidx.compose.material.icons.Icons.Rounded.Terminal, null, Modifier.padding(end = Space.md), tint = MaterialTheme.colorScheme.primary)
        Text("Shell", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
    }
    Spacer(Modifier.height(Space.xs))
    Text(
        "For your own terminal windows. Agents always use bash.",
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption,
    )
    Spacer(Modifier.height(Space.sm))
    Row(Modifier.hScrollFaded(), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
        // fish is the default: it comes first, and it is the pick until the user picks another shell.
        val ordered = shells.sortedBy { it != Defaults.SHELL }
        val picked = shell?.takeIf { it in shells } ?: ordered.first()
        ordered.forEach { s -> Chip(choiceLabel(s, s == Defaults.SHELL), s == picked) { launch.setShell(s) } }
    }
}

/**
 * A choice from the agent as native controls. A permission has one Yes and one No button and small rows for the rest.
 * The questions of Claude Code are a form. Any other choice (read from the screen) is a list of rows.
 * [onAnswer] gets the index of the option. [onForm] gets the answers (question to text), or null for Cancel.
 */
@Composable
fun PromptCard(
    prompt: Prompt, onAnswer: (Int) -> Unit, onForm: (Map<String, String>?) -> Unit = {}, onTyped: (Int, String) -> Unit = { _, _ -> },
    onTerminal: (() -> Unit)? = null,
) {
    val view = LocalView.current
    val tap = { view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM); Unit }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Space.sm, vertical = Space.xs).clip(Corners.large)
            .background(MaterialTheme.colorScheme.surface).padding(Space.md),
    ) {
        when {
            prompt.kind == "form" && prompt.form.isNotEmpty() -> QuestionForm(prompt.form) { tap(); onForm(it) }
            prompt.kind == "permission" && prompt.options.size >= 2 -> PermissionBody(prompt) { tap(); onAnswer(it) }
            else -> {
                ChoiceBody(prompt, { tap(); onAnswer(it) }, { i, t -> tap(); onTyped(i, t) })
                // A choice read from the screen can be a picker the app does not know: the terminal shows it whole.
                if (onTerminal != null) TextButton(onTerminal, Modifier.align(Alignment.End)) { Text("Open terminal", fontSize = TextSize.small) }
            }
        }
    }
}

/** The detail of a prompt, in a box that scrolls: a command or a path reads in monospace. */
@Composable
private fun PromptDetail(text: String, mono: Boolean) {
    if (text.isBlank()) return
    Text(
        text,
        Modifier.fillMaxWidth().heightIn(max = 160.dp).clip(Corners.small).background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState()).padding(Space.sm),
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small,
        fontFamily = if (mono) androidx.compose.ui.text.font.FontFamily.Monospace else null,
    )
    Spacer(Modifier.height(Space.sm))
}

/** A tool asks to run. Yes and No are the two buttons; "always allow" choices are small text rows. */
@Composable
private fun PermissionBody(prompt: Prompt, onAnswer: (Int) -> Unit) {
    Text(prompt.question, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(Space.sm))
    PromptDetail(prompt.detail, mono = true)
    val no = prompt.options.lastIndex
    Row(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.FilledTonalButton({ onAnswer(no) }, Modifier.weight(1f)) { Text(prompt.options[no]) }
        Button({ onAnswer(0) }, Modifier.weight(1f)) { Text(prompt.options[0]) }
    }
    for (i in 1 until no) {
        TextButton({ onAnswer(i) }, Modifier.fillMaxWidth()) {
            Text(prompt.options[i], Modifier.fillMaxWidth(), fontSize = TextSize.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A choice read from the screen. A "Type something" option opens a text field: the text goes in with the answer. */
@Composable
private fun ChoiceBody(prompt: Prompt, onAnswer: (Int) -> Unit, onTyped: (Int, String) -> Unit) {
    PromptDetail(prompt.detail, mono = false)
    if (prompt.question.isNotBlank()) {
        Text(prompt.question, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(Space.sm))
    }
    var typing by remember(prompt) { mutableStateOf<Int?>(null) }
    var text by remember(prompt) { mutableStateOf("") }
    Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        prompt.options.forEachIndexed { i, option ->
            val free = option.startsWith("Type something", ignoreCase = true)
            Box(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Corners.medium)
                    .background(if (typing == i) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { if (free) typing = i else onAnswer(i) }
                    .padding(horizontal = Space.md, vertical = Space.sm),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(if (free) "Type something…" else option, color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.small)
            }
            if (typing == i) {
                OutlinedTextField(
                    text, { text = it }, Modifier.fillMaxWidth(), singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(fontSize = TextSize.small),
                    placeholder = { Text("Your answer") },
                    trailingIcon = { TextButton({ if (text.isNotBlank()) onTyped(i, text.trim()) }) { Text("Send") } },
                )
            }
        }
    }
}

/** The questions of Claude Code: radio rows for one choice, check rows for many, and a field for an own answer. */
@Composable
private fun QuestionForm(form: List<FormQuestion>, onDone: (Map<String, String>?) -> Unit) {
    val picked = remember(form) { androidx.compose.runtime.mutableStateMapOf<Int, Set<String>>() }
    val own = remember(form) { androidx.compose.runtime.mutableStateMapOf<Int, String>() }
    fun answer(q: Int): String? {
        val labels = form[q].options.map { it.label }.filter { it in picked[q].orEmpty() }
        val text = own[q].orEmpty().trim()
        return if (form[q].multi) (labels + listOfNotNull(text.ifEmpty { null })).joinToString(", ").ifEmpty { null }
        else text.ifEmpty { labels.firstOrNull() }
    }
    val done = form.indices.all { answer(it) != null }
    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.md)) {
        form.forEachIndexed { q, item ->
            Column {
                if (item.header.isNotBlank()) Text(item.header, color = MaterialTheme.colorScheme.primary, fontSize = TextSize.caption, fontWeight = FontWeight.SemiBold)
                Text(item.question, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(Space.xs))
                item.options.forEach { o ->
                    val on = o.label in picked[q].orEmpty()
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Corners.medium).clickable {
                            val now = picked[q].orEmpty()
                            picked[q] = if (item.multi) (if (on) now - o.label else now + o.label) else setOf(o.label)
                            if (!item.multi) own.remove(q)
                        }.padding(horizontal = Space.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (item.multi) androidx.compose.material3.Checkbox(on, null) else androidx.compose.material3.RadioButton(on, null)
                        Spacer(Modifier.width(Space.sm))
                        Column(Modifier.padding(vertical = Space.xs)) {
                            Text(o.label, color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.body)
                            if (o.description.isNotBlank()) Text(o.description, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
                        }
                    }
                }
                OutlinedTextField(
                    own[q].orEmpty(), { own[q] = it; if (!item.multi && it.isNotBlank()) picked.remove(q) }, Modifier.fillMaxWidth().padding(top = Space.xs),
                    singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(fontSize = TextSize.small), placeholder = { Text("Or type your own answer") },
                )
            }
        }
    }
    Spacer(Modifier.height(Space.sm))
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton({ onDone(null) }) { Text("Cancel") }
        Spacer(Modifier.weight(1f))
        Button({ onDone(form.indices.associate { form[it].question to answer(it)!! }) }, enabled = done) { Text("Send answers") }
    }
}

/** Claude Code waits for something the app has no card for. The terminal shows it; a report saves the screen and the hook log. */
@Composable
fun WaitingCard(waiting: Waiting, onTerminal: (() -> Unit)?, onReport: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Space.sm, vertical = Space.xs).clip(Corners.large)
            .background(MaterialTheme.colorScheme.surface).padding(Space.md),
        verticalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        Text("Claude Code waits for you", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
        Text(waiting.message, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small, maxLines = 4, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onReport) { Text("Save report", fontSize = TextSize.small) }
            Spacer(Modifier.weight(1f))
            if (onTerminal != null) Button(onTerminal, contentPadding = PaddingValues(horizontal = Space.lg, vertical = Space.sm)) { Text("Open terminal", fontSize = TextSize.small) }
        }
    }
}

/**
 * The Claude Code sign-in as a card: open the link or copy it, then paste the code that the page shows.
 * The code field appears when Claude Code waits for it.
 */
@Composable
fun LoginCard(login: Login, onBack: () -> Unit, onCode: (String) -> Unit) {
    val view = LocalView.current
    val ctx = view.context
    var code by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Space.sm, vertical = Space.xs).clip(Corners.large)
            .background(MaterialTheme.colorScheme.surface).padding(Space.md),
        verticalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        Text(login.title ?: "Sign in to Claude", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
        Text(
            login.hint ?: "Open the page, sign in, then paste the code it shows.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small,
        )
        // A one-time code that the page asks for: big, and one tap copies it.
        login.shown?.let { shown ->
            Row(
                Modifier.fillMaxWidth().clip(Corners.medium).background(MaterialTheme.colorScheme.background).clickable {
                    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Code", shown))
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                    android.widget.Toast.makeText(ctx, "Code copied", android.widget.Toast.LENGTH_SHORT).show()
                }.padding(Space.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(shown, Modifier.weight(1f), color = MaterialTheme.colorScheme.primary, fontSize = TextSize.code, fontWeight = FontWeight.Bold, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                Text("Tap to copy", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
            }
        }
        login.url?.let { url ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
                Button({ ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }, contentPadding = PaddingValues(horizontal = Space.lg, vertical = Space.sm)) { Text("Open page", fontSize = TextSize.small) }
                TextButton({
                    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Link", url))
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                    android.widget.Toast.makeText(ctx, "Link copied", android.widget.Toast.LENGTH_SHORT).show()
                }) { Text("Copy link") }
                if (login.back) {
                    Spacer(Modifier.weight(1f))
                    TextButton(onBack) { Text("Back") }
                }
            }
        }
        if (login.code || login.key) {
            OutlinedTextField(
                code, { code = it }, Modifier.fillMaxWidth(), label = { Text(if (login.key) "API key" else "Code") }, singleLine = true,
                visualTransformation = if (login.key) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                trailingIcon = {
                    TextButton({ if (code.isNotBlank()) { onCode(code.trim()); code = "" } }) { Text(if (login.key) "Save" else "Send") }
                },
            )
        }
        if (login.back && login.url == null) TextButton(onBack) { Text("Back") }
    }
}

/**
 * True: a new or resumed chat of [harness] starts chat only. With [caps] from meowttyd: an agent that has a chat and no terminal always does,
 * an agent that has both follows the setting [chatOnly]. Without caps (an old meowttyd, or a Claude Code account): the old list of names.
 */
internal fun startsChatOnly(harness: String, chatOnly: Boolean, caps: Caps?): Boolean {
    if (caps != null) return caps.has("chat") && (!caps.has("terminal") || chatOnly)
    return harness == "deepseek" || chatOnly && (harness.startsWith("claude") || harness == "codex" || harness == "opencode" || harness == "antigravity" || harness == "hermes" || harness == "cursor")
}
