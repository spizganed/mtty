package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.daemon.*

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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

/** True when a rewind of [what] has all that it needs. The chat needs no look at the files. */
internal fun canRewind(l: RewindLook, what: RewindWhat) = when (what) {
    RewindWhat.Files -> l.error == null && l.now != null && l.count > 0
    RewindWhat.Chat -> true
    RewindWhat.Both -> l.error == null && l.now != null
}

/** The question before a rewind: the files, the chat or both, and what comes back, changes and goes away. It opens at once and fills when mttyd has looked. */
@Composable
internal fun RewindDialog(l: RewindLook, onRewind: () -> Unit, onDismiss: () -> Unit) {
    val p = uiPaletteOf()
    val what by l.what.collectAsState()
    UiAlert(
        onDismiss = onDismiss,
        title = { Text("Rewind to Here") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                if (l.id.isNotEmpty()) UiSegmented(RewindWhat.entries.map { it.name }, what.name) { l.what.value = RewindWhat.valueOf(it) }
                when {
                    what == RewindWhat.Chat -> Text("The chat until now stays in History.")
                    l.error != null -> Text(l.error)
                    l.now == null -> Text("Looking at the files…")
                    l.count == 0 -> Text("The files are the same as before this message.")
                    else -> rewindParts(l).forEach { (title, names) ->
                        Column {
                            Text(title, style = UiTokens.subhead, color = p.label)
                            Text(names.joinToString("\n"), style = UiTokens.footnote, color = p.secondary, textAlign = TextAlign.Start)
                        }
                    }
                }
            }
        },
        confirm = { UiAlertButton("Rewind", destructive = true, enabled = canRewind(l, what), onClick = onRewind) },
        dismiss = { UiAlertButton("Cancel", onClick = onDismiss) }, wide = true,
    )
}
