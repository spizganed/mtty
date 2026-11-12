package com.spizganed.meowtty

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

/** The tools that start a subagent: Claude Code names it Agent (Task in older versions); meowttyd names the OpenCode subagent tool Task. */
internal fun startsSubagent(tool: ChatItem.Tool) = tool.name == "Agent" || tool.name == "Task"

/** How often the steps of a working subagent are read again. */
private const val SUBAGENT_POLL_MS = 2000L

/**
 * The steps of one subagent as its own chat, full screen over the app: its task, its replies and its tool calls.
 * meowttyd reads them from the subagent transcript ([Meowttyd.askSubagent]). A working subagent is read again every 2 s.
 * Close or Back closes it. Classic and Glass use the same screen.
 */
@Composable
fun SubagentScreen(tool: ChatItem.Tool, onClose: () -> Unit) {
    val meowttyd = LocalMeowttyd.current ?: return
    val answer by meowttyd.subagent.collectAsState()
    val steps = answer?.takeIf { it.tool == tool.id }
    LaunchedEffect(tool.id) {
        meowttyd.subagent.value = null
        while (true) {
            meowttyd.askSubagent(tool.id)
            delay(SUBAGENT_POLL_MS)
            val now = meowttyd.subagent.value
            if (now != null && now.tool == tool.id && now.done) break
        }
    }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val p = glassPaletteOf()
        val count = steps?.items?.count { it is ChatItem.Tool } ?: 0
        val words = if (count == 1) "1 step" else "$count steps"
        val state = when {
            steps == null -> "Loading"
            !steps.found -> null
            !steps.done -> "Working · $words"
            else -> "Done · $words"
        }
        GlassPage(
            steps?.title?.takeIf { steps.found } ?: summary(tool, null).ifBlank { "Subagent" }, subtitle = state, copy = false,
            actions = { GlassIconButton(Icons.Rounded.Close, "Close", onClose) },
        ) {
            when {
                steps == null -> Box(Modifier.fillMaxWidth().padding(top = GlassTokens.margin), contentAlignment = Alignment.Center) { WorkingSpinner() }
                !steps.found -> GlassNote("No steps for this subagent. Only Claude Code writes them, once the subagent starts.")
                steps.items.isEmpty() -> GlassNote("The subagent has no steps yet.")
                else -> Column {
                    steps.items.forEach { item ->
                        SubagentStep(item, p)
                        Spacer(Modifier.height(GlassTokens.gap))
                    }
                    if (!steps.done) WorkingSpinner()
                }
            }
        }
    }
}

/** One step: the task (the first user line), a reply, the thinking, a tool call or an error. */
@Composable
private fun SubagentStep(item: ChatItem, p: GlassTokens.Palette) {
    when (item) {
        is ChatItem.User -> Column {
            Text(glassTitle("Task"), style = GlassTokens.footnote, color = p.secondary)
            Text(item.text.take(SUBAGENT_TASK_MAX), style = GlassTokens.subhead, color = p.label)
        }
        is ChatItem.Reply -> Markdown(item.text)
        is ChatItem.Thinking -> Text(item.text.take(SUBAGENT_TASK_MAX), style = GlassTokens.footnote, color = p.secondary)
        is ChatItem.Tool -> GlassToolCapsule(item, p)
        is ChatItem.Failure -> Text(item.text, style = GlassTokens.subhead, color = MaterialTheme.colorScheme.error)
        else -> Unit
    }
}

/** Ours: the most text of the task or of one thinking block that the screen shows. The subagent prompt can be long. */
private const val SUBAGENT_TASK_MAX = 4000
