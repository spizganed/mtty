package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.daemon.*

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextAlign

/** The names that the rewind question shows for each kind of change. */
private const val REWIND_NAMES = 8

internal fun files(n: Int) = if (n == 1) "1 file" else "$n files"

/** What a rewind changes, one block for each kind that has files: its title, its first names and how many more there are. */
internal fun rewindParts(l: RewindLook): List<Pair<String, List<String>>> =
    listOf(l.change to "change", l.back to "come back", l.gone to "go away").filter { it.first.count > 0 }.map { (part, verb) ->
        val names = part.names.take(REWIND_NAMES)
        val more = part.count - names.size
        "${files(part.count)} ${if (part.count == 1) (if (verb == "change") "changes" else verb.replaceFirst("come", "comes").replaceFirst("go ", "goes ")) else verb}" to
            if (more > 0) names + "and $more more" else names
    }

/** The items of a chat up to the message [id], for a new chat that starts there. Null: the message is not in the list. */
internal fun chatUpTo(items: List<ChatItem>, id: String): List<ChatItem>? = items.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { items.take(it + 1) }

/** The question before a rewind: what comes back, changes and goes away. It opens at once and fills when mttyd has looked. */
@Composable
internal fun RewindDialog(l: RewindLook, onRewind: () -> Unit, onDismiss: () -> Unit) {
    val p = uiPaletteOf()
    val ready = l.now != null && l.count > 0
    UiAlert(
        onDismiss = onDismiss,
        title = { Text(if (ready) "Rewind ${files(l.count)}?" else "Rewind Files") },
        text = {
            when {
                l.error != null -> Text(l.error)
                l.now == null -> Text("Looking at the files…")
                l.count == 0 -> Text("The files are the same as before this message.")
                else -> Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                    Text("The project files go back to how they were before this message. The chat stays. You can undo it.")
                    rewindParts(l).forEach { (title, names) ->
                        Column {
                            Text(title, style = UiTokens.subhead, color = p.label)
                            Text(names.joinToString("\n"), style = UiTokens.footnote, color = p.secondary, textAlign = TextAlign.Start)
                        }
                    }
                }
            }
        },
        confirm = { if (ready) UiAlertButton("Rewind", destructive = true, onClick = onRewind) else UiAlertButton("Close", main = true, onClick = onDismiss) },
        dismiss = if (ready) ({ UiAlertButton("Cancel", onClick = onDismiss) }) else null,
    )
}
