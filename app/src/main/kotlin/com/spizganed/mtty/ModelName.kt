package com.spizganed.mtty

/**
 * The short name of a model id, as mttyd's `prettyModel` makes it: "claude-sonnet-5-5" and "anthropic/claude-sonnet-5-5"
 * show as "Sonnet 5.5". Another id keeps its spelling without the provider ("openai/gpt-5" shows as "gpt-5").
 */
internal fun modelName(id: String): String {
    val bare = id.replace(Regex("^claude-subscription[\\w-]*:"), "claude-").replace(Regex("^[\\w.-]+/"), "").replace(Regex("\\[.*]$"), "")
    if (!Regex("^claude-|^(opus|sonnet|haiku|fable)\\b").containsMatchIn(bare)) return bare
    return bare.removePrefix("claude-").replace(Regex("-(\\d+)-(\\d+)(?:-\\d+)?$"), " $1.$2").replaceFirstChar { it.uppercase() }
}
