package com.spizganed.meowtty

import android.content.ClipboardManager
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Switch
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow

/** The permission mode of the session as a button: a tap opens the session sheet, where the modes are listed. */
@Composable
fun ModeButton(mode: String, onClick: () -> Unit) {
    val view = LocalView.current
    Row(
        Modifier.padding(start = Space.xs).heightIn(min = 48.dp).clip(Corners.pill).clickable {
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
        Modifier.padding(start = Space.md).heightIn(min = 48.dp).clip(Corners.pill).clickable(onClick = onClick)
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

/** True when [id] from the status line is the model [m]. Claude Code aliases ("opus") match their full id. */
private fun selected(m: Model, id: String?) = id != null && (id == m.id || id.startsWith("claude-${m.id}-") || m.id.endsWith("/$id")) // pi lists "provider/model" and reports "model"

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
                Text("Model", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(Space.sm))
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
                Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    choices.filter { query.isBlank() || selected(it, usage.modelId) || it.name.contains(query, true) || it.id.contains(query, true) }.forEach { m ->
                        OptionRow(m.name, m.id, selected(m, usage.modelId), brandOfModel(m.id + " " + m.name) ?: "") { onModel(m.id) }
                    }
                }
                // Claude has effort levels, pi has thinking levels (agentd sets them through the pi bridge), OpenCode has variants (agentd drives its /variants list).
                val pi = harness == "pi" || harness == "local"
                if ((pi || harness == "opencode" || harness == "codex" || usage.modelId?.startsWith("claude-") == true) && models.efforts.isNotEmpty()) {
                    Spacer(Modifier.height(20.dp))
                    Text(if (pi) "Thinking" else "Effort", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(Space.sm))
                    Row(Modifier.hScrollFaded(), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                        val now = usage.effort ?: if (harness == "opencode") "default" else null
                        // Each Codex model has its own levels.
                        val levels = models.list.firstOrNull { selected(it, usage.modelId) }?.efforts?.takeIf { harness == "codex" && it.isNotEmpty() } ?: models.efforts
                        levels.forEach { e -> Chip(e, e == now) { if (e != now) onEffort(e) } }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
            if (mode != null) {
                Text("Permission mode", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(Space.sm))
                PERMISSION_MODES.filter { it.first != "bypassPermissions" || bypassAllowed || mode == it.first }.forEach { (id, name) ->
                    OptionRow(name, MODE_HELP[id].orEmpty(), id == mode) { onMode(id) }
                }
                if (!bypassAllowed) {
                    Text(
                        "Bypass is off. Turn on \"Allow bypass permissions\" in Settings and start a new session to use it.",
                        color = muted, fontSize = TextSize.small, modifier = Modifier.padding(top = Space.sm),
                    )
                }
            }
            if (models != null && usage != null && harness != "pi" && harness != "local" && harness != "opencode" && harness != "codex") {
                Spacer(Modifier.height(Space.lg))
                Text("Claude Code also saves the model as the default for new sessions.", color = muted, fontSize = TextSize.small)
            }
        }
    }
}

/** What each permission mode does, in one line. */
private val MODE_HELP = mapOf(
    "manual" to "Asks before each edit and each command.",
    "acceptEdits" to "Edits files with no question. Asks before commands.",
    "plan" to "Plans first. Changes nothing until you approve the plan.",
    "auto" to "Runs what is safe and asks about the rest.",
    "bypassPermissions" to "Runs every command with no question.",
)

/** One choice in a sheet: a name, a line of help, and a check on the choice in use. A picked row keeps its ground:
 *  the check is the only mark of the choice. */
@Composable
private fun OptionRow(title: String, help: String, on: Boolean, brand: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(Corners.medium)
            .background(MaterialTheme.colorScheme.surface)
            .clickable { if (!on) onClick() }.padding(horizontal = Space.lg, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // A list with icons keeps the slot of a row that has none: the titles stay in line. Brand null: a list with no icons.
        if (brand != null) {
            if (hasBrandIcon(brand)) BrandIcon(brand, MaterialTheme.colorScheme.onSurfaceVariant, 18.dp) else Spacer(Modifier.width(18.dp))
            Spacer(Modifier.width(Space.md))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            if (help.isNotEmpty()) Text(help, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
        }
        if (on) Icon(Icons.Rounded.Check, "In use", tint = MaterialTheme.colorScheme.primary)
    }
}

/** The OpenCode Go key. agentd saves it in the Claude Code settings of the opencodeGO harness. */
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
                "The OpenCode Go models need the API key of an OpenCode workspace with a Go subscription ($10 a month). Find it on opencode.ai, in the workspace.",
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

/** How new Claude Code windows start: the permission mode, and if bypass permissions is in the Shift+Tab cycle. */
class LaunchPrefs(private val prefs: SharedPreferences) {
    /** The keys row of the terminal tab. */
    val keys = KeysPrefs(prefs)

    /** Bypass is the default of a new window: the agent runs every command with no question. Null: Claude Code's own mode. */
    val mode = MutableStateFlow(prefs.getString(MODE, "bypassPermissions"))
    /** Bypass stays in the Shift+Tab cycle, so a window can go back to it after another mode. */
    val bypass = MutableStateFlow(prefs.getBoolean(BYPASS, true))
    /** The program of the shell harness. Null: agentd uses its own default. */
    val shell = MutableStateFlow(prefs.getString(SHELL, null))

    /** A microphone button in the message box: the speech comes back as text. Off by default. */
    val voice = MutableStateFlow(prefs.getBoolean(VOICE, false))

    fun setVoice(on: Boolean) {
        voice.value = on
        prefs.edit().putBoolean(VOICE, on).apply()
    }

    /** An alert opens as a floating bubble. Off by default. */
    val bubbles = MutableStateFlow(prefs.getBoolean(Notify.BUBBLES, false))

    fun setBubbles(on: Boolean) {
        bubbles.value = on
        prefs.edit().putBoolean(Notify.BUBBLES, on).apply()
    }

    /** True until the person answers the "Connect GitHub and GitLab" card. */
    val accountsHint = MutableStateFlow(!prefs.getBoolean(ACCOUNTS_HINT_DONE, false))

    /** "Not now": the card goes until the next start of the app. */
    fun accountsHintLater() { accountsHint.value = false }

    /** "Don't ask again", or an account is connected: the card never comes back. */
    fun accountsHintDone() {
        accountsHint.value = false
        prefs.edit().putBoolean(ACCOUNTS_HINT_DONE, true).apply()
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

    /** The fields for the agentd `new` and `window` messages. */
    fun fields(): Array<Pair<String, Any?>> = arrayOf("mode" to mode.value, "bypass" to bypass.value, "shell" to shell.value)

    private companion object {
        const val MODE = "launch.mode"
        const val BYPASS = "launch.bypass"
        const val SHELL = "launch.shell"
        const val VOICE = "voice"
        const val LAST_PROJECT = "last.project"
        const val LAST_HARNESS = "last.harness"
        const val LAST_MODEL = "last.model"
        const val LAST_SOURCE = "last.source"
        const val LAST_ACCOUNT = "last.account"
        const val LAST_EFFORT = "last.effort"
        const val LAST_SESSION = "last.session"
        const val ACCOUNTS_HINT_DONE = "accounts.hint.done"
    }
}

/** The settings section for new windows: the permission mode, and the bypass switch with its risk. */
@Composable
fun PermissionSettings(launch: LaunchPrefs) {
    val mode by launch.mode.collectAsState()
    val bypass by launch.bypass.collectAsState()
    Text("Permission mode", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(Space.sm))
    Row(Modifier.hScrollFaded(), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
        Chip("Claude's own", mode == null) { launch.setMode(null) }
        PERMISSION_MODES.forEach { (id, name) -> Chip(name, mode == id) { launch.setMode(id) } }
    }
    Spacer(Modifier.height(Space.md))
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Corners.medium).clickable { launch.setBypass(!bypass) }
            .padding(vertical = Space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = Space.md)) {
            Text("Allow bypass permissions", color = MaterialTheme.colorScheme.onSurface)
            Text(
                "Puts Bypass in the Shift+Tab cycle and in the mode chips. In Bypass, the agent runs every command with no question.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = TextSize.caption,
            )
        }
        Switch(bypass, { launch.setBypass(it) })
    }
}

/** The shell of your own windows: fish (default) or bash. Agents always run their commands in bash. */
@Composable
fun ShellSettings(launch: LaunchPrefs, shells: List<String>) {
    if (shells.isEmpty()) return
    val shell by launch.shell.collectAsState()
    Text("Shell", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(Space.xs))
    Text(
        "fish suggests commands as you type and colors them. Agents always run their commands in bash, so scripts and agent tools work the same with either choice. " +
            "Pick bash if you want bash in your own windows too.",
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption,
    )
    Spacer(Modifier.height(Space.sm))
    Row(Modifier.hScrollFaded(), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
        shells.forEach { s -> Chip(s, s == (shell?.takeIf { it in shells } ?: shells.first())) { launch.setShell(s) } }
    }
}

/** A choice from the agent screen as native buttons: a permission, the folder trust, a question. */
@Composable
fun PromptCard(prompt: Prompt, onAnswer: (Int) -> Unit) {
    val view = LocalView.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Space.sm, vertical = Space.xs).clip(Corners.large)
            .background(MaterialTheme.colorScheme.surface).padding(Space.md),
    ) {
        if (prompt.detail.isNotBlank()) {
            Text(
                prompt.detail, Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()),
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small,
            )
            Spacer(Modifier.height(6.dp))
        }
        if (prompt.question.isNotBlank()) {
            Text(prompt.question, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(Space.sm))
        }
        Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            prompt.options.forEachIndexed { i, option ->
                Text(
                    option,
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Corners.medium)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable {
                            view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                            onAnswer(i)
                        }
                        .padding(horizontal = 14.dp, vertical = Space.md),
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = TextSize.body,
                )
            }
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
                Button({ ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text("Open page") }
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
