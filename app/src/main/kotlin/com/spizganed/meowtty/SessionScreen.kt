package com.spizganed.meowtty

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue

/**
 * One open session in one window: the state that must outlive a chat/terminal switch, a re-host of the chat and a new
 * activity. The Glass chat and the Classic pane read it; they keep no copy of their own.
 * Was: plain `remember` in GlassChat, so a switch to the terminal and back started the chat at row 0 with an empty draft.
 */
@Stable
class SessionScreenState(val name: String) {
    /**
     * The scroll place of each chat style. Two, because the app can compose both at once: the Classic pane stays laid out
     * under the Glass screen, and one list state must not drive two lists.
     */
    val glassScroll = ChatScroll()
    val classicScroll = ChatScroll()

    /** One draft and one list of attached files for both chat styles. */
    var draft by mutableStateOf("")
    val attachments = mutableStateListOf<String>()

    /** The subagent that shows as a chat of its own, or null. */
    var subagentOpen by mutableStateOf<ChatItem.Tool?>(null)
}

/**
 * One window that shows sessions: the app, or one bubble. It holds a [SessionScreenState] for each session and the state of
 * the window itself. The owner (App) keeps it, so a new activity of the same window gets it back.
 */
@Stable
class SessionWindow {
    private val states = mutableMapOf<String, SessionScreenState>()

    /** The state of [name]. The first call makes it. */
    fun of(name: String): SessionScreenState = states.getOrPut(name) { SessionScreenState(name) }

    /** Drops the state of every session that is not in [names] (it ended). */
    fun retain(names: Set<String>) { states.keys.retainAll(names) }
}

/** Adds [text] to a draft on a new line. */
internal fun joinDraft(draft: String, text: String) = if (draft.isBlank()) text else "$draft\n$text"

/**
 * The input that meowttyd and the link give back to the chat box, in one place for each window: an upload that meowttyd
 * stored (a chip), a queued message that the user took back, and a prompt that a Stop gave back. They go to the state of
 * the attached session, so the Glass chat and the Classic pane show the same draft.
 * Was: each chat style collected them, and the one under the other screen had to ignore them.
 */
@Composable
internal fun SessionInputEffects(link: Meowttyd, window: SessionWindow) {
    val wanted by link.wanted.collectAsState()
    val target by rememberUpdatedState(wanted?.let(window::of))
    LaunchedEffect(link) { link.events.collect { if (it is Event.Uploaded) target?.attachments?.add(it.path) } }
    LaunchedEffect(link) { link.backToBox.collect { t -> target?.let { it.draft = joinDraft(it.draft, t) } } }
    // A Stop that came before the turn ran gives the prompt back. Claude Code puts it in its input box; the app moves the
    // text from its bubble to the chat box, so the user can edit it there. A text in the box stays: the prompt goes after it.
    val takenBack by link.takenBack.collectAsState()
    LaunchedEffect(takenBack) {
        val text = takenBack ?: return@LaunchedEffect
        target?.let { it.draft = joinDraft(it.draft, text) }
        link.restore(text)
        link.takenBack.value = null
    }
}
