package com.spizganed.mtty.ui.kit

import androidx.compose.runtime.Composable
import com.spizganed.mtty.daemon.ChatItem
import com.spizganed.mtty.daemon.harnessLabel

/** What the card of an ended (or waiting) helper shows. [open] null: its work is gone, a tap does nothing. */
internal data class HelperEnd(
    val harness: String?, val title: String, val status: ChatStatus, val word: String, val took: String?, val why: String?,
    val open: ChatItem.Tool?,
)

/** The note of Claude Code itself for one of its subagents: `Agent "Look around" failed: <why>`. */
private val AGENT_SUMMARY = Regex("""^Agent "(.*)" (?:finished|completed|was stopped|failed)(?:[^:]*: (.+))?""")

/** True when [n] is an interim end notice of a helper that is still working/waiting or has a later end notice. */
internal fun interimHelperEnd(n: ChatItem.Notice, helpers: Helpers): Boolean {
    if (n.helper != null || n.status.isNullOrEmpty()) return false
    val tool = n.tool?.takeIf { it.isNotEmpty() } ?: return false
    val entry = helpers.byTool[tool] ?: return false
    if (entry.working) return true
    val last = helpers.lastNotice[tool]
    return last != null && last != n.id
}

/** The card of [n], or null when it tells of no helper (a background command, a monitor) or is an interim end. */
internal fun helperEnd(n: ChatItem.Notice, helpers: Helpers): HelperEnd? {
    if (interimHelperEnd(n, helpers)) return null
    val note = n.helper
    val own = if (note != null || n.status.isNullOrEmpty()) null else AGENT_SUMMARY.find(n.text)
    val entry = if (note != null) helpers.byRun[note.run] else n.tool?.takeIf { !n.status.isNullOrEmpty() }?.let { helpers.byTool[it] }
    if (note == null && entry == null && own == null) return null
    val (status, word) = when {
        note?.waits == true -> ChatStatus.NeedsYou to "Waiting"
        n.status == "completed" -> ChatStatus.Done to "Done"
        n.status == "failed" -> ChatStatus.Failed to "Failed"
        else -> ChatStatus.Idle to "Stopped"
    }
    val from = entry?.tool?.ts
    val to = n.ts
    return HelperEnd(
        harness = note?.agent ?: entry?.tool?.harness ?: helpers.from,
        title = entry?.let { subagentTitle(it.tool) } ?: note?.role ?: own?.groupValues?.get(1).orEmpty(),
        status = status, word = word,
        took = if (note != null) note.took else if (from != null && to != null && to > from) runTime((to - from) / 1000) else null,
        why = own?.groupValues?.get(2)?.ifEmpty { null },
        open = entry?.takeUnless { it.gone }?.tool,
    )
}

/** The end of a helper as the card that started it ([HelperCard]). Any other notice draws as [other]. */
@Composable
internal fun HelperEndCard(item: ChatItem.Notice, other: @Composable () -> Unit) {
    val helpers = LocalHelpers.current
    if (interimHelperEnd(item, helpers)) return
    val end = helperEnd(item, helpers) ?: return other()
    val openHelper = LocalOpenHelper.current
    HelperCard(
        end.harness, end.title.ifBlank { end.harness?.let(::harnessLabel).orEmpty() }, end.status, end.why ?: helperLine(end.open, end.took),
        end.open?.let { t -> { openHelper(t) } },
    )
}
