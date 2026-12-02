package com.spizganed.mtty.ui.glass
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

// The rules of the New session screen, with no Compose in them: what a model needs, where it runs, how much effort it takes.
// Tests: NewSessionRulesTest.

/** True for a Claude model id or a Claude Code alias: only these take an effort level. */
internal fun takesEffort(model: String?) = model == null || model.startsWith("claude") || model in listOf("opus", "sonnet", "haiku", "fable")

/** The group caption of a model in the New session list: where the model runs. */
internal fun sourceLabel(harness: String, m: Model) = when (harness) {
    "claude" -> "Claude"
    "openrouter" -> "OpenRouter (free models)"
    "pi", "pimono" -> "Cloud providers"
    "codex" -> "Codex"
    else -> m.group.ifEmpty { harnessLabel(harness) }
}

/** pi and Oh My Pi: the same bridge, so the same thinking levels and model sheet. */
internal fun isPiHarness(h: String?) = h == "pi" || h == "pimono"

/** The harness that mttyd starts: the chip names the agent, the model says which source runs it. */
internal fun realHarness(chip: String, model: String?, models: Map<String, Models>): String {
    val sources = modelSources(chip)
    val found = sources.filter { h -> models[h]?.list.orEmpty().any { it.id == model } }
    // A model id can live in more than one harness (Claude Code lists the Go ids too): take the one with a login.
    return found.firstOrNull { models[it]?.ready == true } ?: found.firstOrNull() ?: chip
}

/** The effort levels that a harness takes for a model at the start. Claude Code takes them for Claude models only. */
/**
 * The model list of [harness]. Each Claude Code account ("claude_b") has the list of Claude Code: the app asks with the window
 * name, New chat asks for "claude". A bubble had only the first and its sheet showed no effort (user bug, 2026-11-26).
 */
internal fun modelsFor(models: Map<String, Models>, harness: String?): Models? =
    harness?.let { models[it] ?: if (it.startsWith("claude_")) models["claude"] else if (it == "claude") models.entries.firstOrNull { e -> e.key.startsWith("claude_") }?.value else null }

internal fun effortsFor(harness: String, model: String?, models: Map<String, Models>): List<String> = when (if (harness.startsWith("claude_")) "claude" else harness) {
    "claude" -> if (takesEffort(model)) modelsFor(models, harness)?.efforts.orEmpty() else emptyList()
    "codex" -> models["codex"]?.let { m -> m.list.firstOrNull { it.id == model }?.efforts?.takeIf { it.isNotEmpty() } ?: m.efforts }.orEmpty()
    // pi, OpenCode and the ACP agents (Grok, Antigravity): respect explicit per-model efforts when present (empty list for
    // fixed-effort models like Antigravity Orchestrator hides the picker), else fall back to the harness list.
    else -> models[harness]?.let { m ->
        val picked = m.list.firstOrNull { it.id == model }
        when {
            picked != null && picked.hasEfforts -> picked.efforts
            picked != null && picked.efforts.isNotEmpty() -> picked.efforts
            else -> m.efforts
        }
    }.orEmpty()
}

/**
 * The levels that New chat lists after its own "Default" choice. OpenCode names its own default level "default" (the
 * session sheet uses it to go back to no variant): New chat leaves it out.
 */
internal fun newChatEfforts(harness: String, model: String?, models: Map<String, Models>) = effortsFor(harness, model, models).filter { it != "default" }

/**
 * The effort levels of a running session. None when its [caps] say no effort; else the rule of [effortsFor] for the model in use
 * ([modelId] from the status line, a Claude Code alias too). Without caps (an old mttyd) only the rule of [effortsFor].
 */
internal fun sessionEfforts(window: String?, caps: Caps?, modelId: String?, models: Map<String, Models>): List<String> {
    if (window == null || caps?.has("effort") == false) return emptyList()
    val id = modelsFor(models, window)?.list?.firstOrNull { selected(it, modelId) }?.id ?: modelId
    return effortsFor(window, id, models)
}

/** True when an OpenCode chat picks a Go plan model and OpenCode has no Go key yet: the app asks for the key before the chat starts. */
internal fun needsGoKey(harness: Any?, model: Any?, models: Map<String, Models>): Boolean =
    harness == "opencode" && models["opencode"]?.let { m -> !m.ready && m.list.firstOrNull { it.id == model }?.group == "Go plan" } == true

/** The model lists of an agent: Claude Code also runs OpenRouter models. */
internal fun modelSources(agent: String): List<String> = when (agent) { "claude" -> listOf("claude", "openrouter"); else -> listOf(agent) }
