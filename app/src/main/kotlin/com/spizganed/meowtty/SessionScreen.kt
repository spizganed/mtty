package com.spizganed.meowtty

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

    /** The user asked for the terminal of the session in front. [terminalShown] says if it shows. */
    var terminalWanted by mutableStateOf(false)

    /** The Classic usage screen and model sheet are open. */
    var usageOpen by mutableStateOf(false)
    var modelOpen by mutableStateOf(false)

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
private fun SessionInputEffects(link: Meowttyd, window: SessionWindow) {
    val wanted by link.wanted.collectAsState()
    val target by rememberUpdatedState(wanted?.let(window::of))
    LaunchedEffect(link) { link.events.collect { if (it is Event.Uploaded) target?.attachments?.add(it.path) } }
    LaunchedEffect(link) { link.backToBox.collect { t -> target?.let { it.draft = joinDraft(it.draft, t) } } }
    // A Stop that came before the turn ran gives the prompt back. Claude Code puts it in its input box; the app moves the
    // text from its bubble to the chat box, so the user can edit it there. A text in the box stays: the prompt goes after it.
    // The draft and the files of a session that ended go.
    val sessions by link.sessions.collectAsState()
    val known by link.sessionsKnown.collectAsState()
    LaunchedEffect(sessions, known) { if (known) window.retain(sessions.map { it.name }.toSet() + listOfNotNull(link.wanted.value)) }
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

/**
 * What differs between the windows that show a session: the app and a bubble. The session screen holds every rule; the host
 * only says where a request goes. Window facts (insets, keyboard) are not here: each window has its own [androidx.compose.foundation.layout.WindowInsets].
 */
interface SessionHost {
    /** True: the screen shows the open sessions as tabs (the app). A bubble shows one session. */
    val tabs: Boolean

    /** The bubble only: the cat button opens the app on this session. Null: no button. */
    val onOpenApp: (() -> Unit)?

    /** The user closed the session on this screen (Close Chat). */
    fun onClosed()

    /** The session ended elsewhere (the agent exited, another window closed it). */
    fun onGone()

    /** The agent or a link named a path: open it in Files. */
    fun openPath(opened: Event.Opened)

    /** Open a page of Settings ("opencode": the OpenCode accounts). */
    fun openSettings(page: String)
}

/**
 * The rule of the terminal: a window with no transcript (a shell) has only the terminal. A chat-only (headless) window has no
 * terminal screen: the chat is all of it, also when the user asked for the terminal.
 */
internal fun terminalShown(wanted: Boolean, session: Session?, chatAvailable: Boolean) = (wanted && session?.headless != true) || !chatAvailable

/**
 * The chat can show a terminal: a terminal window shows its own; a chat-only window switches to the terminal when its agent
 * can (caps "switch": the same conversation in both modes). An old meowttyd sends no caps: the old rule (all but DeepSeek).
 */
internal fun canOpenTerminal(session: Session?): Boolean {
    val caps = session?.caps ?: return session?.window != "deepseek"
    return if (session.headless) caps.has("switch") else caps.has("terminal")
}

/** A terminal window can go on in chat only, on the same conversation (caps "switch"). */
internal fun canSwitchToChat(session: Session?) = session != null && !session.headless && session.caps?.has("switch") == true

/**
 * The chat asks for its terminal. A chat-only window has none: it asks meowttyd to switch the session to the terminal. During
 * a turn meowttyd refuses the switch and says why, so the chat stays (false). True: show the terminal now.
 * Was: the bubble showed the empty terminal of a chat-only window (B1).
 */
internal fun openTerminal(link: Meowttyd, name: String, session: Session?): Boolean {
    if (session?.headless != true) return true
    link.send("interface", "session" to name, "to" to "terminal")
    return !session.busy
}

/**
 * The insets of the session column. The terminal takes the end size of the keyboard at once: one resize, not one each frame
 * of the keyboard slide, so the program redraws once. The chat follows the keyboard frame by frame.
 * Was: the bubble used safeDrawing, which holds the animated keyboard inset: the terminal resized on each frame (B7).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.sessionInsets(terminal: Boolean): Modifier =
    windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
        .then(if (terminal) Modifier.windowInsetsPadding(WindowInsets.imeAnimationTarget) else Modifier.imePadding())

/** The look of the terminal view: the accent for links and the cursor, and the picked font (read off the main thread). */
@Composable
internal fun TermLookEffects(term: Term) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val linkColor = MaterialTheme.colorScheme.primary.toArgb()
    LaunchedEffect(linkColor) { term.view.linkColor = linkColor; term.view.cursorColor = linkColor; term.view.invalidate() }
    // A font that is not downloaded yet leaves the system font in place. A finished download or a new pick comes here too.
    LaunchedEffect(Fonts.picked, Fonts.loading.size) {
        val faces = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Fonts.faces(context, Fonts.picked) }
            ?: Fonts.faces(context, TermFont.System)!!
        term.view.setFaces(faces.regular, faces.bold)
    }
}

/**
 * The requests of a session screen when the link comes up, and again after each reconnect: the slash hints, the models of
 * the agent, and the agent list (the update card reads it). [follow]: the chat follows the session with no terminal (a
 * bubble). [termView]: the terminal view is on screen, so it attaches the session.
 * The link also keeps these requests while it is down ([PendingRequests]), so a first request is never lost.
 */
@Composable
internal fun SessionLinkEffects(link: Meowttyd, term: Term, name: String?, follow: Boolean, termView: Boolean) {
    val connected by link.connected.collectAsState()
    val current by link.current.collectAsState()
    val window = current?.window
    LaunchedEffect(name, connected, follow) { if (connected && name != null && follow) link.send("follow", "session" to name) }
    LaunchedEffect(name, connected, termView) { if (connected && name != null && termView) term.show(name) }
    LaunchedEffect(name, window, connected) {
        if (!connected || name == null) return@LaunchedEffect
        link.send("commands")
        window?.let { link.send("models", "harness" to it) }
    }
    LaunchedEffect(connected) { if (connected) link.agentSetup.refreshAgents() }
}

/**
 * The events of the link for one window. The errors of the agent go to [snackbar]; a path that the agent opens goes to the
 * host (Files). Uploads and taken-back text go to the draft of [window] ([SessionInputEffects]).
 * Was: each window called SessionInputEffects on its own, and the app lost the call in a refactor: an attached file and a
 * queued message that the user took back did not reach the chat box (T-09, T-13).
 */
@Composable
internal fun SessionEvents(link: Meowttyd, window: SessionWindow, snackbar: SnackbarHostState, host: SessionHost) {
    SessionInputEffects(link, window)
    val h by rememberUpdatedState(host)
    LaunchedEffect(link) {
        link.events.collect { e ->
            when (e) {
                is Event.Failed -> launch { snackbar.showSnackbar(e.error) }
                is Event.Opened -> h.openPath(e)
                else -> {}
            }
        }
    }
}

/** How long a session may be missing from the list before it counts as ended: a new session reaches the list a moment after it starts. */
internal const val SESSION_GONE_MS = 1500L

/**
 * The session [name] ended: [onGone] runs once it is missing from the list for [SESSION_GONE_MS]. A session that this app
 * closed (Close Chat, a swipe) is gone at once. Was: a close waited the full 1.5 s too, so the closed chat stayed on screen.
 */
@Composable
internal fun SessionGoneEffect(link: Meowttyd, name: String?, onGone: () -> Unit) {
    val sessions by link.sessions.collectAsState()
    val known by link.sessionsKnown.collectAsState()
    val gone by rememberUpdatedState(onGone)
    LaunchedEffect(sessions, known, name) {
        if (!known || name == null || sessions.any { it.name == name }) return@LaunchedEffect
        if (!link.closedHere(name)) delay(SESSION_GONE_MS)
        if (link.sessions.value.none { it.name == name }) { Timing.mark("close:$name", "screen gone"); gone() }
    }
}

/**
 * The column of one session with the Classic layout (also the terminal screen of Glass): the top bar, then the terminal or
 * the Classic chat with its cards and message box. The app and the bubble both show it.
 */
@Composable
internal fun ColumnScope.SessionColumnContent(
    link: Meowttyd, term: Term, launch: LaunchPrefs, window: SessionWindow, name: String?, terminal: Boolean, snackbar: SnackbarHostState,
    host: SessionHost, onView: () -> Unit, onMenu: (() -> Unit)? = null, onTab: (Session) -> Unit = {}, covered: Boolean = false,
    empty: @Composable BoxScope.() -> Unit = {},
) {
    val connected by link.connected.collectAsState()
    val current by link.current.collectAsState()
    // A covered screen shows no chat (SessionPane): it does not read the chat, so a switch or a streamed reply in the Glass chat
    // over it does not compose this screen again. Was: each chat message composed the hidden Classic screen (T-10).
    val chat = if (covered) emptyList() else link.chat.collectAsState().value
    val chatAvailable by link.chatAvailable.collectAsState()
    val sessions by link.sessions.collectAsState()
    // The usage of a closed session stays in meowttyd's last message: show it only while a session is open.
    val usage = link.usage.collectAsState().value.takeIf { current != null && name != null }
    val terminalOnScreen = terminal && name != null
    TopBar(
        title = current?.path?.let { p -> if (p.trimEnd('/').isEmpty()) "Linux system" else p.trimEnd('/').substringAfterLast('/') } ?: "MeowTTY",
        path = current?.path,
        harness = current?.window,
        busy = current?.busy == true,
        connected = connected,
        terminal = terminal,
        canChat = chatAvailable && name != null && current?.headless != true,
        usage = usage,
        headless = current?.headless == true,
        onMenu = onMenu,
        onView = onView,
        onTerminal = { link.send("interface", "session" to current?.name, "to" to "terminal"); window.terminalWanted = false },
        onChatOnly = if (canSwitchToChat(current)) ({ link.send("interface", "session" to current?.name, "to" to "chat") }) else null,
        onUsage = { window.usageOpen = true },
        // The session menu of the title: Close ends the agent. The chat stays in History.
        onClose = { current?.name?.let(link::kill); host.onClosed() },
        onSearch = if (terminalOnScreen) ({ term.finding.value = true }) else null,
        session = current,
        sessions = if (host.tabs) sessions else emptyList(),
        onTab = onTab,
        onOpenApp = host.onOpenApp,
    )
    SessionPane(
        link, term, launch, current, name, connected, terminal, usage, chat, snackbar, name?.let(window::of),
        covered = covered,
        onModel = { window.modelOpen = true },
        onAccounts = { host.openSettings("opencode") },
        onTerminal = { window.terminalWanted = true },
        empty = empty,
    )
}

/** The Classic model sheet and usage screen of the session in front. */
@Composable
internal fun SessionSheets(link: Meowttyd, launch: LaunchPrefs, hiddenModels: HiddenModels, window: SessionWindow, name: String?) {
    val current by link.current.collectAsState()
    val models by link.models.collectAsState()
    val hidden by hiddenModels.map.collectAsState()
    val bypassAllowed by launch.bypass.collectAsState()
    val usage = link.usage.collectAsState().value.takeIf { current != null && name != null }
    LaunchedEffect(window.usageOpen) { if (window.usageOpen) link.send("usage-refresh") }
    if (window.usageOpen && name != null) UsageScreen(usage, current?.title?.ifBlank { null } ?: current?.name ?: name, link.localAi.stats.collectAsState().value) { window.usageOpen = false }
    // The list can be old: a harness that was installed or signed in since the start adds its models now.
    LaunchedEffect(window.modelOpen, current?.window) {
        if (window.modelOpen) current?.window?.let { link.send("models", "harness" to it) }
    }
    if (window.modelOpen) ModelSheet(
        current?.window, models[current?.window], sessionEfforts(current?.window, current?.caps, usage?.modelId, models), hidden[current?.window].orEmpty(), usage, current?.mode, bypassAllowed,
        onModel = { link.send("model", "model" to it); window.modelOpen = false },
        onEffort = { link.send("effort", "level" to it) },
        onMode = { link.send("mode", "mode" to it); window.modelOpen = false },
        onDismiss = { window.modelOpen = false },
    )
}

/** The intent extras of a bubble that asks the app to open a path in Files or a page of Settings. */
internal const val EXTRA_OPEN_PATH = "openPath"
internal const val EXTRA_OPEN_DIR = "openDir"
internal const val EXTRA_SETTINGS_PAGE = "settingsPage"
