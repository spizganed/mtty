package com.spizganed.mtty

import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import android.content.ClipboardManager
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.PasswordVisualTransformation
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

/** The OpenCode Go key. mttyd saves it in opencode.env. */
@Composable
fun GoKeySheet(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalView.current.context
    var key by remember { mutableStateOf("") }
    // The sheet slides in once it is composed, and slides out before it leaves the composition.
    var shown by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val reduced = Motion.reduced()
    LaunchedEffect(Unit) { shown = true }
    LaunchedEffect(closing) {
        if (!closing) return@LaunchedEffect
        shown = false
        kotlinx.coroutines.delay(if (reduced) 0L else Motion.SCREEN.toLong())
        onDismiss()
    }
    GlassSheet(shown, onDismiss = { closing = true }) { _ ->
        Column(Modifier.padding(horizontal = GlassTokens.margin).padding(bottom = GlassTokens.margin).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
            Text("OpenCode Go Key", Modifier.padding(bottom = GlassTokens.gap), style = GlassTokens.headline, color = glassPaletteOf().label)
            GlassGroup(footer = "Paste the API key of your OpenCode Go workspace (opencode.ai).") {
                row {
                    Box(Modifier.padding(GlassTokens.gap)) {
                        OutlinedTextField(
                            key, { key = it.trim() }, Modifier.fillMaxWidth(),
                            placeholder = { Text("Key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        )
                    }
                }
                row {
                    GlassActionRow("Paste", icon = androidx.compose.material.icons.Icons.Rounded.ContentPaste) {
                        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                        key = clip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim() ?: ""
                    }
                }
            }
            GlassButton("Save", Modifier.fillMaxWidth(), prominent = true, enabled = key.length >= 10) { onSave(key) }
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
    /** The program of the shell harness. Null: mttyd uses its own default. */
    val shell = MutableStateFlow(prefs.getString(SHELL, null))

    /** A microphone button in the message box: the speech comes back as text. Off by default. */
    val voice = MutableStateFlow(prefs.getBoolean(VOICE, true))

    fun setVoice(on: Boolean) {
        voice.value = on
        prefs.edit().putBoolean(VOICE, on).apply()
    }

    /**
     * The old way, off by default. On: a new chat starts in a terminal window, and the app reads the terminal into a chat view.
     * Off: a new chat starts chat only, and a terminal window shows only its terminal.
     */
    val terminalView = MutableStateFlow(prefs.getBoolean(TERMINAL_VIEW, false))

    /** The capabilities of an agent from mttyd (agents.js). The screens that own a link set it. Null result: an old mttyd. */
    var agentCaps: (String) -> Caps? = { null }

    /** A resumed or new chat of this harness starts chat only, except in the old way. An agent with no terminal always does. */
    fun headlessFor(harness: String) = startsChatOnly(harness, !terminalView.value, agentCaps(harness))

    fun setTerminalView(on: Boolean) {
        terminalView.value = on
        prefs.edit().putBoolean(TERMINAL_VIEW, on).apply()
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

    /** The newest starts of New Chat, newest first ([Preset], at most [PRESETS_MAX]). */
    val presets = MutableStateFlow(readPresets())

    private fun readPresets(): List<Preset> = runCatching {
        val a = org.json.JSONArray(prefs.getString(PRESETS, "[]"))
        (0 until a.length()).map { Preset.from(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun savePreset(p: Preset) {
        presets.value = pushPreset(presets.value, p)
        prefs.edit().putString(PRESETS, org.json.JSONArray(presets.value.map { it.json() }).toString()).apply()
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

    /** The fields for the mttyd `new` and `window` messages. */
    fun fields(): Array<Pair<String, Any?>> = arrayOf("mode" to mode.value, "bypass" to bypass.value, "shell" to shell.value)

    companion object {
        private const val MODE = "launch.mode"
        private const val BYPASS = "launch.bypass"
        private const val SHELL = "launch.shell"
        /** The voice buttons switch (Settings, Voice; on by default). The Glass chat reads it from the prefs. */
        const val VOICE = "voice"
        private const val TERMINAL_VIEW = "launch.terminalView"
        private const val LAST_PROJECT = "last.project"
        private const val LAST_HARNESS = "last.harness"
        private const val LAST_MODEL = "last.model"
        private const val LAST_SOURCE = "last.source"
        private const val LAST_ACCOUNT = "last.account"
        private const val LAST_EFFORT = "last.effort"
        private const val LAST_SESSION = "last.session"
        private const val PRESETS = "launch.presets"
    }
}


/**
 * True: a new or resumed chat of [harness] starts chat only. With [caps] from mttyd: an agent with a chat does, except in the
 * old way ([chatOnly] false) when mttyd reads its terminal (caps "terminalChat"). Cursor, Grok and DeepSeek have no such
 * reader: they always start chat only. Without caps (an old mttyd, or a Claude Code account): the old list of names.
 */
internal fun startsChatOnly(harness: String, chatOnly: Boolean, caps: Caps?): Boolean {
    if (caps != null) return caps.has("chat") && (!caps.has("terminalChat") || chatOnly)
    return harness == "deepseek" || chatOnly && (harness.startsWith("claude") || harness == "codex" || harness == "opencode" || harness == "antigravity" || harness == "hermes" || harness == "cursor" || harness == "grok")
}
