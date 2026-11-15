package com.spizganed.meowtty

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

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
    /** The motion memory of this window. */
    val switch = SwitchMemory()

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

/**
 * The motion memory of one window: what a screen change of the session screen reads from the screen before it.
 * One for each window ([SessionWindow.switch], given by [LocalSwitchMemory]), so a bubble never moves the bars of the app.
 * Was: three objects for the whole process (TerminalSwitch, SessionBarMemory, TermSwitch). A tap in a bubble left the
 * reveal origin set for the app, and the bar of the app cross-faded from the title of the bubble (bugs B2, B3).
 */
@Stable
class SwitchMemory {
    /**
     * The switch between a chat and its terminal grows from the button that the user taps (Glass, [switchReveal]). [tapped] is
     * the center of that button in root coordinates, from the tap until the screen change ends. Null: the usual push.
     */
    var tapped by mutableStateOf<Offset?>(null)

    /** The bottom of the session top bar ([GlassSessionTop]) in root pixels. The chat and the terminal draw the same bar: the hole leaves it. */
    var keepTop = 0f

    /** What the session bar showed last: the labels of the next bar cross-fade from these words, and its tab pill slides from [pill]. */
    val words = mutableMapOf<String, String>()
    var pill: Rect? = null

    /**
     * A switch between two terminal tabs (Glass): the picture of the old session's screen ([shot]) slides out while the one
     * terminal view slides in with the new session. [forward]: the new tab is to the right of the old one.
     */
    var shot by mutableStateOf<ImageBitmap?>(null)
    var forward = true
    var serial by mutableIntStateOf(0)

    /** Takes the picture of [view] before a terminal tab switch. */
    fun startTermSwitch(view: android.view.View, forward: Boolean) {
        if (view.width <= 0 || view.height <= 0 || view.visibility != android.view.View.VISIBLE) return
        val b = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(b))
        shot = b.asImageBitmap(); this.forward = forward; serial++
    }
}

/** The [SwitchMemory] of the window. Each activity provides the one of its [SessionWindow]. */
internal val LocalSwitchMemory = staticCompositionLocalOf { SwitchMemory() }
