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

/** What each permission mode does, in one line. */
internal val PERMISSION_HELP get() = MODE_HELP

private val MODE_HELP = mapOf(
    "manual" to "Asks before each edit and each command.",
    "acceptEdits" to "Edits files with no question. Asks before commands.",
    "plan" to "Plans first. Changes nothing until you approve the plan.",
    "auto" to "Runs what is safe and asks about the rest.",
    "bypassPermissions" to "Runs every command with no question.",
)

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

    companion object {
        private const val MODE = "launch.mode"
        private const val BYPASS = "launch.bypass"
        private const val SHELL = "launch.shell"
        /** The voice input switch (Settings, Appearance). The Glass chat reads it from the prefs. */
        const val VOICE = "voice"
        private const val CHAT_ONLY = "launch.chatOnly"
        private const val LAST_PROJECT = "last.project"
        private const val LAST_HARNESS = "last.harness"
        private const val LAST_MODEL = "last.model"
        private const val LAST_SOURCE = "last.source"
        private const val LAST_ACCOUNT = "last.account"
        private const val LAST_EFFORT = "last.effort"
        private const val LAST_SESSION = "last.session"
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
