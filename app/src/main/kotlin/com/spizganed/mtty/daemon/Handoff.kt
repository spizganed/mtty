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

/** The size of the chat that a move to another agent carries, in characters (about 6000 tokens). */
const val HANDOFF_BUDGET = 24_000

/**
 * The first message of a chat that goes on with another agent: the messages of the user and the replies of [fromAgent], the
 * newest first until [budget] characters, then in their order. Tools, thinking and results stay out: the new agent can read
 * the files again. A message longer than a quarter of the budget is cut.
 */
internal fun handoffPrompt(fromAgent: String, items: List<ChatItem>, budget: Int = HANDOFF_BUDGET): String {
    val each = budget / 4
    val lines = items.mapNotNull {
        when (it) {
            is ChatItem.User -> "User: ${cutTo(it.text.trim(), each)}"
            is ChatItem.Reply -> "$fromAgent: ${cutTo(it.text.trim(), each)}"
            else -> null
        }
    }.filter { it.substringAfter(": ").isNotBlank() }
    val kept = ArrayDeque<String>()
    var size = 0
    for (l in lines.asReversed()) { if (size + l.length > budget && kept.isNotEmpty()) break; kept.addFirst(l); size += l.length + 2 }
    val cut = kept.size < lines.size
    return buildString {
        append("This chat goes on from a chat with $fromAgent in this folder. ")
        append(if (cut) "Here are its last messages (the older ones are left out):" else "Here is that chat:")
        append("\n\n<previous-chat>\n").append(kept.joinToString("\n\n")).append("\n</previous-chat>\n\n")
        append("Go on from where it stopped. First say in one line what the task is and where it stands.")
    }
}

private fun cutTo(text: String, max: Int) = if (text.length <= max) text else text.take(max) + " […]"
