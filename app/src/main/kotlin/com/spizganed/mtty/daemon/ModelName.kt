package com.spizganed.mtty.daemon
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

/**
 * The short name of a model id, as mttyd's `prettyModel` makes it: "claude-sonnet-5-5" and "anthropic/claude-sonnet-5-5"
 * show as "Sonnet 5.5". Another id keeps its spelling without the provider ("openai/gpt-5" shows as "gpt-5").
 */
internal fun modelName(id: String): String {
    val bare = id.replace(Regex("^claude-subscription[\\w-]*:"), "claude-").replace(Regex("^[\\w.-]+/"), "").replace(Regex("\\[.*]$"), "").replace(Regex("^(Claude|Gemini) (?=\\S)"), "")
    // Gemini ids of the tiered, internal line ("gemini-4-hydrogen-tiered-high") show the code name and the version: "Hydrogen 4".
    Regex("^gemini-(\\d+(?:\\.\\d+)?)-([a-z]+)-tiered(?:-[a-z]+)?$").find(bare)?.let { return "${it.groupValues[2].replaceFirstChar { c -> c.uppercase() }} ${it.groupValues[1]}" }
    if (!Regex("^claude-|^(opus|sonnet|haiku|fable)\\b").containsMatchIn(bare)) return bare
    return bare.removePrefix("claude-").replace(Regex("-(\\d+)-(\\d+)(?:-\\d+)?$"), " $1.$2").replaceFirstChar { it.uppercase() }
}
