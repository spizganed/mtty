package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

// The rules of the New session screen, with no Compose in them: where a model runs, which effort levels its agent offers for it.
// Tests: NewSessionRulesTest.

/** The group caption of a model in the New session list: where the model runs. */
internal fun sourceLabel(harness: String, m: Model) = when (harness) {
    "claude" -> "Claude"
    "openrouter" -> "OpenRouter (free models)"
    "pi", "pimono" -> "Cloud providers"
    "codex" -> "Codex"
    else -> m.group.ifEmpty { harnessLabel(harness) }
}

/** pi and Oh My Pi: the same bridge, so the same thinking levels and model dialog. */
internal fun isPiHarness(h: String?) = h == "pi" || h == "pimono"

/** The harness that mttyd starts: the chip names the agent, the model says which source runs it. */
internal fun realHarness(chip: String, model: String?, models: Map<String, Models>): String {
    val sources = modelSources(chip)
    val found = sources.filter { h -> models[h]?.list.orEmpty().any { it.id == model } }
    // A model id can live in more than one harness (Claude Code lists the Go ids too): take the one with a login.
    return found.firstOrNull { models[it]?.ready == true } ?: found.firstOrNull() ?: chip
}

/**
 * The model list of [harness]. Each Claude Code account ("claude_b") has the list of Claude Code: the app asks with the window
 * name, New chat asks for "claude". A bubble had only the first and its dialog showed no effort (user bug, 2026-11-26).
 */
internal fun modelsFor(models: Map<String, Models>, harness: String?): Models? =
    harness?.let { models[it] ?: if (it.startsWith("claude_")) models["claude"] else if (it == "claude") models.entries.firstOrNull { e -> e.key.startsWith("claude_") }?.value else null }

/**
 * The effort levels that the agent offers for [model], in its order. None when it told none: mtty guesses no level. With no
 * model: those of the model in the settings of the agent.
 */
internal fun effortsFor(harness: String, model: String?, models: Map<String, Models>): List<String> {
    val m = modelsFor(models, harness) ?: return emptyList()
    return if (model == null) m.efforts else modelRow(m.list, model)?.efforts.orEmpty()
}

private val MODEL_DATE = Regex("-[0-9]{8}$")

/** The row of a model id as a session names it: also with a date or "[1m]" at its end (findModel of mttyd). */
private fun modelRow(list: List<Model>, id: String): Model? {
    val bare = id.removeSuffix("[1m]").replace(MODEL_DATE, "")
    return list.firstOrNull { it.id == id } ?: list.firstOrNull { it.id == bare || selected(it, id) }
}

/**
 * The levels that New chat lists after its own "Default" choice. OpenCode names its own default level "default" (the
 * session dialog uses it to go back to no variant): New chat leaves it out.
 */
internal fun newChatEfforts(harness: String, model: String?, models: Map<String, Models>) = effortsFor(harness, model, models).filter { it != "default" }

/**
 * The effort levels of a running session. None when its [caps] say no effort. [own]: what the session itself says for the model
 * in use (`efforts` of its usage). Null: it says nothing, and the list of its agent counts for [modelId].
 */
internal fun sessionEfforts(window: String?, caps: Caps?, modelId: String?, models: Map<String, Models>, own: List<String>? = null): List<String> =
    if (window == null || caps?.has("effort") == false) emptyList() else own ?: effortsFor(window, modelId, models)

/** The model lists of an agent: Claude Code also runs OpenRouter models. */
internal fun modelSources(agent: String): List<String> = when (agent) { "claude" -> listOf("claude", "openrouter"); else -> listOf(agent) }
