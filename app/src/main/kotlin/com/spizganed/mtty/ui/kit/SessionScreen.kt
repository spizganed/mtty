package com.spizganed.mtty.ui.kit
import kotlinx.coroutines.sync.withLock
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * One open session in one window: the state that must outlive a chat/terminal switch, a re-host of the chat and a new
 * activity. The Glass chat reads it; it keeps no copy of its own.
 */
@Stable
class SessionScreenState(val name: String) {
    /** The scroll place of the chat. */
    val uiScroll = ChatScroll()

    /** The draft and the list of attached files of the chat box. */
    var draft by mutableStateOf("")
    val attachments = mutableStateListOf<String>()

    /** The keys that a paste put into the draft. While one of them is in it and the user did not pick ([PastedKeyBar]), the draft is not saved. */
    var pasted by mutableStateOf<List<com.spizganed.mtty.keys.PastedKey>>(emptyList())
    val undecided get() = pasted.filter { it.secret in draft }

    /** The draft for the disk. Null: not now, a key in it waits for the user. */
    internal fun toSave() = if (undecided.isEmpty()) Draft(draft, attachments.toList()) else null

    /** Files on their way to mttyd. Send waits for them. */
    var uploading by androidx.compose.runtime.mutableIntStateOf(0)

    /** The saved draft is in the box already ([KeepDraft]). */
    var draftRead = false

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

    /** The user asked for the terminal screen of the session in front (a terminal window or a shell). */
    var terminalWanted by mutableStateOf(false)

    /** The usage screen is open (the terminal bar, the Usage tile of the drawer). */
    var usageOpen by mutableStateOf(false)

    /** The menu of the terminal title is open ([TerminalMenu]). */
    var terminalMenu by mutableStateOf(false)

    private val states = mutableMapOf<String, SessionScreenState>()

    /** The message box of New Chat: its text and files stay while another screen shows ([KeepDraft]). */
    val newChat = SessionScreenState("")

    /** The state of [name]. The first call makes it. No name: the chat that did not start yet. */
    fun of(name: String): SessionScreenState = if (name.isEmpty()) newChat else states.getOrPut(name) { SessionScreenState(name) }

    /** Drops the state of every session that is not in [names] (it ended). */
    fun retain(names: Set<String>) { states.keys.retainAll(names) }
}

/** The tag of an upload that belongs to the open chat [name]. */
internal fun uploadTo(name: String) = UPLOAD_CHAT + name
private const val UPLOAD_CHAT = "chat:"

/** What a message box holds before Send. */
internal data class Draft(val text: String = "", val files: List<String> = emptyList()) {
    fun json(): String = org.json.JSONObject().put("text", text).put("files", org.json.JSONArray(files)).toString()

    companion object {
        fun from(json: String): Draft = org.json.JSONObject(json).let { o -> Draft(o.optString("text"), o.optJSONArray("files")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()) }
    }
}

/** The key of the New Chat draft in the drafts file. A chat uses its chat id. */
internal const val NEW_CHAT_DRAFT = "new"

/** The pause in typing before a draft goes to the disk. */
private const val DRAFT_SAVE_MS = 500L

/**
 * Keeps the draft of [state] in a small prefs file under [key], so it outlives the process, a bubble and the sleep of its chat.
 * An empty box takes the saved draft; a text that came first (a share from another app) goes after it. Null [key]: the chat has no id yet, so nothing is kept.
 */
@Composable
internal fun KeepDraft(state: SessionScreenState, key: String?) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    LaunchedEffect(state, key) {
        if (key == null) return@LaunchedEffect
        val prefs = withContext(Dispatchers.IO) { context.getSharedPreferences("drafts", android.content.Context.MODE_PRIVATE).also { it.contains(key) } }
        var saved = prefs.getString(key, null)?.let { runCatching { Draft.from(it) }.getOrNull() } ?: Draft()
        if (state.draft.isBlank() && state.attachments.isEmpty() || !state.draftRead) {
            state.draft = if (state.draft.isBlank()) saved.text else joinDraft(saved.text, state.draft)
            state.attachments.addAll(0, saved.files)
        }
        state.draftRead = true
        fun save() {
            val now = state.toSave() ?: return
            if (now == saved) return
            saved = now
            prefs.edit().apply { if (now == Draft()) remove(key) else putString(key, now.json()) }.apply()
        }
        try {
            snapshotFlow { Triple(state.draft, state.attachments.toList(), state.pasted) }.collectLatest { delay(DRAFT_SAVE_MS); save() }
        } finally { save() }
    }
}

/** Adds [text] to a draft on a new line. */
internal fun joinDraft(draft: String, text: String) = if (draft.isBlank()) text else "$draft\n$text"

/**
 * The input that mttyd and the link give back to the chat box, in one place for each window: an upload that mttyd
 * stored (a chip), a queued message that the user took back, and a prompt that a Stop gave back. They go to the state of
 * the attached session, so a chat that comes back (after the terminal, in a bubble) shows the same draft.
 */
@Composable
private fun SessionInputEffects(link: Mttyd, window: SessionWindow) {
    val wanted by link.wanted.collectAsState()
    val target by rememberUpdatedState(wanted?.let(window::of))
    // A file goes to the chat that it was picked in ([uploadTo]), also when another one is open by now.
    // Two bubbles of one chat share the link and the message box: one of them takes each file and each text, the other waits for its turn.
    LaunchedEffect(link) {
        link.uploadsTaken.withLock { link.events.collect { e ->
            if (e is Event.Uploaded) (if (e.to == null) target else e.to.takeIf { it.startsWith(UPLOAD_CHAT) }?.let { window.of(it.removePrefix(UPLOAD_CHAT)) })?.let {
                it.attachments.add(e.path)
                it.uploading = maxOf(0, it.uploading - 1)
            }
        } }
    }
    LaunchedEffect(link) {
        link.backToBoxTaken.withLock { link.backToBox.collect { q ->
            target?.let { s ->
                if (q.words.isNotBlank()) s.draft = joinDraft(s.draft, q.words)
                s.attachments += q.files.filter { it !in s.attachments }
            }
        } }
    }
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
 * A bubble never sets the reveal origin of the app.
 */
@Stable
class SwitchMemory {
    /**
     * The switch between a chat and its terminal grows from the button that the user taps (Glass, [switchReveal]). [tapped] is
     * the center of that button in root coordinates, from the tap until the screen change ends. Null: the usual push.
     */
    var tapped by mutableStateOf<Offset?>(null)

    /** The bottom of the session top bar ([UiSessionTop]) in root pixels. The chat and the terminal draw the same bar: the hole leaves it. */
    var keepTop = 0f

    /** What the session bar showed last: the labels of the next bar cross-fade from these words. */
    val words = mutableMapOf<String, String>()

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

    /** The agent or a link named a path: a file opens in the viewer, a folder in the system Files app. */
    fun openPath(opened: Event.Opened)

    /** Open a page of Settings ("opencode": the OpenCode accounts). */
    fun openSettings(page: String)
}

/**
 * The rule of the terminal. A chat-only (headless) window has no terminal screen: the chat is all of it. A terminal window
 * (and a shell) shows only its terminal: mttyd reads no chat from it.
 */
internal fun terminalShown(session: Session?, chatAvailable: Boolean) = (session != null && !session.headless) || !chatAvailable

/**
 * The chat can open a terminal: a new shell window in the folder of the chat (openTerminal). The chat itself stays chat only.
 * An agent with no terminal (caps) or a window with no folder has none.
 */
internal fun canOpenTerminal(session: Session?): Boolean {
    if (session == null || session.path.isBlank()) return false
    return session.caps?.has("terminal") ?: (session.window != "deepseek")
}

/** Finds an existing shell tab belonging to [chat], so tapping Terminal reuses it instead of spawning duplicates. */
internal fun findShellOf(sessions: List<Session>, chat: Session): Session? =
    sessions.firstOrNull { it.window == "shell" && (it.name == "${chat.name}-shell" || it.name.startsWith("${chat.name}-shell-")) }

/** A new shell window in the folder of the chat [session]: the terminal of a chat-only window. The chat stays as it is. */
internal fun openShellOf(link: Mttyd, session: Session, launch: LaunchPrefs) =
    link.send("new", "cwd" to session.path, "harness" to "shell", "shell" to launch.shell.value, "name" to "${session.name}-shell")

/** Opens an additional shell tab in the same folder/group as [current]. */
internal fun openExtraShell(link: Mttyd, current: Session, sessions: List<Session>, launch: LaunchPrefs) {
    val base = current.name.substringBefore("-shell")
    val existing = sessions.map { it.name }.toSet()
    var n = 2
    while ("$base-shell-$n" in existing) n++
    link.send("new", "cwd" to current.path, "harness" to "shell", "shell" to launch.shell.value, "name" to "$base-shell-$n")
}

/**
 * The insets of the session column. The terminal takes the end size of the keyboard at once: one resize, not one each frame
 * of the keyboard slide, so the program redraws once. The chat follows the keyboard frame by frame.
 * [bar]: the room of the bottom bar, which the keyboard covers. [keyboard] false: the column is out of view and keeps its size.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.sessionInsets(terminal: Boolean, bar: Dp = 0.dp, keyboard: Boolean = true): Modifier =
    windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).add(WindowInsets(bottom = bar)))
        .then(if (!keyboard) Modifier else if (terminal) Modifier.windowInsetsPadding(WindowInsets.imeAnimationTarget) else Modifier.imePadding())

/** The look of the terminal view: the accent for links and the cursor, and the glide. */
@Composable
internal fun TermLookEffects(term: Term) {
    // The cursor and the links take the Glass accent (orange is "you" and "act now", docs/DESIGN.md).
    val linkColor = uiPaletteOf().accent.toArgb()
    LaunchedEffect(linkColor) { term.view.linkColor = linkColor; term.view.cursorColor = linkColor; term.view.invalidate() }
    val calm = Motion.reduced()
    LaunchedEffect(calm) { term.view.glide = !calm }
}

/**
 * The requests of a session screen when the link comes up, and again after each reconnect: the slash hints, the models of
 * the agent, and the agent list (the update card reads it). [follow]: the chat follows the session with no terminal (a
 * bubble). [termView]: the terminal view is on screen, so it attaches the session.
 * The link also keeps these requests while it is down ([PendingRequests]), so a first request is never lost.
 */
@Composable
internal fun SessionLinkEffects(link: Mttyd, term: Term, name: String?, follow: Boolean, termView: Boolean) {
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
    // A chat-only agent (Antigravity and the other ACP agents) writes its model list when its bridge starts, after this screen first
    // asked. The first status names the model in use: when the list lacks it, ask again, so the pill and the dialog show its name.
    val modelId = link.usage.collectAsState().value?.modelId
    LaunchedEffect(window, modelId, connected) {
        if (connected && window != null && modelId != null && link.models.value[window]?.list.orEmpty().none { selected(it, modelId) }) link.send("models", "harness" to window)
    }
}

/**
 * The events of the link for one window. The errors of the agent go to [snackbar]; a path that the agent opens goes to the
 * host (Files). Uploads and taken-back text go to the draft of [window] ([SessionInputEffects]).
 */
@Composable
internal fun SessionEvents(link: Mttyd, window: SessionWindow, snackbar: SnackbarHostState, host: SessionHost) {
    SessionInputEffects(link, window)
    val h by rememberUpdatedState(host)
    // While a chat shows its errors here, the main screen does not show them a second time.
    androidx.compose.runtime.DisposableEffect(link) { link.errorScreens.incrementAndGet(); onDispose { link.errorScreens.decrementAndGet() } }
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

/** The sessions that this app restarts now: they leave the list and come back under the same name. The main thread only. */
private val restarting = mutableSetOf<String>()
private const val RESTART_GONE_MS = 15_000L

/** The agent of [s] stops and starts again on the same [chat], under the same session name, so its screen or bubble stays. */
internal fun restartAgent(app: App, mttyd: Mttyd, s: Session, chat: String) {
    if (!restarting.add(s.name)) return
    mttyd.newSession.value = null
    // "kill" as a message and not Mttyd.kill: that one closes the screen and the bubble at once.
    mttyd.send("kill", "session" to s.name)
    mttyd.send("new", "cwd" to s.path, "harness" to s.window, "resume" to chat, "name" to s.name,
        // So does its protection, also when the setting changed since.
        "guard" to s.guard,
        // The permission mode of the chat stays: a restart must never give the agent more rights.
        *(s.mode?.let { arrayOf("mode" to it, "bypass" to (it == "bypassPermissions")) } ?: emptyArray()), *(if (s.headless) arrayOf("headless" to true) else emptyArray()))
    app.scope.launch {
        // The link followed the old session: it follows the new one.
        if (withTimeoutOrNull(RESTART_GONE_MS) { mttyd.newSession.first { it == s.name } } != null) mttyd.send("follow", "session" to s.name)
        restarting -= s.name
    }
}

/**
 * The session [name] ended: [onGone] runs once it is missing from the list for [SESSION_GONE_MS]. A session that this app
 * closed (Close Chat, a swipe) is gone at once.
 */
@Composable
internal fun SessionGoneEffect(link: Mttyd, name: String?, onGone: () -> Unit) {
    val sessions by link.sessions.collectAsState()
    val known by link.sessionsKnown.collectAsState()
    val gone by rememberUpdatedState(onGone)
    LaunchedEffect(sessions, known, name) {
        if (!known || name == null || sessions.any { it.name == name }) return@LaunchedEffect
        if (!link.closedHere(name)) delay(if (name in restarting) RESTART_GONE_MS else SESSION_GONE_MS)
        if (link.sessions.value.none { it.name == name }) { Timing.mark("close:$name", "screen gone"); gone() }
    }
}

/**
 * The terminal screen of one session: the Glass terminal bar, then the terminal ([SessionPane]). The app and the bubble both show
 * it. The chat of a session is [UiChat].
 */
@Composable
internal fun ColumnScope.SessionColumnContent(
    link: Mttyd, term: Term, launch: LaunchPrefs, window: SessionWindow, name: String?, terminal: Boolean, snackbar: SnackbarHostState,
    host: SessionHost, onTab: (Session) -> Unit = {}, covered: Boolean = false,
    /** The session [name]: the one that the link follows, or with the bottom bar the terminal page's own. */
    current: Session? = link.current.collectAsState().value,
) {
    val connected by link.connected.collectAsState()
    val followed by link.wanted.collectAsState()
    val sessions by link.sessions.collectAsState()
    // The usage of a closed session stays in mttyd's last message: show it only while a session is open.
    val usage = link.usage.collectAsState().value.takeIf { current != null && name != null && name == followed }
    val terminalOnScreen = terminal && name != null
    UiTerminalBar(
        session = current,
        sessions = if (host.tabs) sessions else emptyList(),
        connected = connected,
        usage = usage,
        headless = current?.headless == true,
        onUsage = { window.usageOpen = true },
        onMenu = { if (terminalOnScreen) window.terminalMenu = true },
        menu = { if (terminalOnScreen) TerminalMenu(link, term, window, host, current, onTab) },
        onTab = onTab,
        onNewTab = if (host.tabs && current?.window == "shell") ({ current?.let { openExtraShell(link, it, sessions, launch) } }) else null,
        onCloseTab = link::kill,
        onOpenApp = host.onOpenApp,
        inView = !covered,
    )
    SessionPane(link, term, launch, name, terminal, snackbar, covered)
}

/** The usage screen of the session in front (the ring of the terminal bar, the Usage tile of the drawer). With no session it shows RAM and all accounts. */
@Composable
internal fun SessionSheets(link: Mttyd, window: SessionWindow, name: String?) {
    val current by link.current.collectAsState()
    val usage = link.usage.collectAsState().value.takeIf { current != null && name != null }
    LaunchedEffect(window.usageOpen) { if (window.usageOpen) { link.send("usage-refresh") } }
    if (window.usageOpen) UsageScreen(
        usage, window = current?.window.takeIf { name != null },
    ) { window.usageOpen = false }
}

/** The intent extra of a bubble that asks the app to open a shell window in the folder of its chat (openShellOf). */
internal const val EXTRA_OPEN_SHELL = "openShell"

/** The intent extra of a bubble that asks the app to open a page of Settings. */
internal const val EXTRA_SETTINGS_PAGE = "settingsPage"

/** The intent extras of a bubble that asks the app to open a path: the path, whether it is a folder, and the line (0: none). */
internal const val EXTRA_OPEN_PATH = "openPath"
internal const val EXTRA_OPEN_DIR = "openDir"
internal const val EXTRA_OPEN_LINE = "openLine"
