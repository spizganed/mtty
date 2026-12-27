package com.spizganed.mtty.daemon
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

/**
 * The short name of a model id, as mttyd's `prettyModel` makes it: "claude-sonnet-5-5" and "anthropic/claude-sonnet-5-5"
 * show as "Sonnet 5.5". Another id keeps its spelling without the provider ("openai/gpt-5" shows as "gpt-5").
 */
internal fun modelName(id: String): String {
    val bare = id.replace(Regex("^claude-subscription[\\w-]*:"), "claude-")
        .replace(Regex("^[\\w.-]+/"), "")
        .replace(Regex("\\[.*]$"), "")
        .replace(Regex("^(?i)(claude|gemini)\\s+(?=\\S)"), "")
    // Gemini ids of the tiered, internal line ("gemini-4-hydrogen-tiered-high") show the code name and the version: "Hydrogen 4".
    Regex("^gemini-(\\d+(?:\\.\\d+)?)-([a-z]+)-tiered(?:-[a-z]+)?$", RegexOption.IGNORE_CASE).find(bare)?.let {
        return "${it.groupValues[2].replaceFirstChar { c -> c.uppercase() }} ${it.groupValues[1]}"
    }
    if (Regex("^gemini-", RegexOption.IGNORE_CASE).containsMatchIn(bare)) {
        return bare.replace(Regex("^gemini-", RegexOption.IGNORE_CASE), "")
            .split("-").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
    }
    if (!Regex("^claude-|^(opus|sonnet|haiku|fable)\\b", RegexOption.IGNORE_CASE).containsMatchIn(bare)) {
        // Only words ("big-pickle"): a name, as the model list of the chat writes it.
        return if (Regex("[a-z]+(-[a-z]+)+").matches(bare)) bare.split("-").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } } else bare
    }
    return bare.replace(Regex("^claude-", RegexOption.IGNORE_CASE), "")
        .replace(Regex("-(\\d+)-(\\d+)(?:-\\d{8})?(?:-(low|medium|high|xhigh))?$")) { m ->
            " ${m.groupValues[1]}.${m.groupValues[2]}" + m.groupValues[3].let { e -> if (e.isEmpty()) "" else " " + e.replaceFirstChar { c -> c.uppercase() } }
        }
        .replaceFirstChar { it.uppercase() }
}
