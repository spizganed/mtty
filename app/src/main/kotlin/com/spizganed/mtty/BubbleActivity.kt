package com.spizganed.mtty

import android.content.Intent
import android.os.Build
import android.os.Bundle
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * The bubble of one session, floating over any app. It has what the app has: the chat or the terminal, the cards,
 * the message box with files and the microphone, other sessions, and a new session.
 */
class BubbleActivity : ComponentActivity() {
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        FrameRatePolicy.onTouch(ev)
        return super.dispatchTouchEvent(ev)
    }

    private var session: String? = null
    private var term: Term? = null

    override fun onResume() {
        super.onResume()
        AppMetrics.screen = "bubble"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app draws under the keyboard and moves the composer with it, frame by frame (as MainActivity does).
        // The window keeps its size.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        AppMetrics.attach(this)
        val app = application as App
        val session = intent.getStringExtra(Notify.EXTRA_SESSION) ?: run { finish(); return }
        this.session = session
        val mttyd = app.bubbleLink(session)
        val sessionWindow = app.bubbleWindow(session)
        val prefs = getSharedPreferences("mtty", MODE_PRIVATE)
        val launch = LaunchPrefs(prefs)
        launch.agentCaps = { id -> mttyd.agentSetup.agents.value.firstOrNull { it.id == id }?.caps }
        val term = Term(this, mttyd)
        this.term = term
        setContent {
            MeowTheme { androidx.compose.runtime.CompositionLocalProvider(LocalSwitchMemory provides sessionWindow.switch) {
                val connected by mttyd.connected.collectAsState()
                val chatAvailable by mttyd.chatAvailable.collectAsState()
                val sessions by mttyd.sessions.collectAsState()
                val current by mttyd.current.collectAsState()
                val snackbar = remember { SnackbarHostState() }
                // A page over the chat: Changes or Files. It opens in the bubble, as in the app; Back goes to the chat.
                val page = remember { mutableStateOf<BubblePage?>(null) }
                // The bubble shows one session. What differs from the app is only where a request goes (SessionHost).
                val host = remember {
                    object : SessionHost {
                        override val tabs = false
                        override val onOpenApp: (() -> Unit) = { openApp() }
                        override fun onClosed() = closeBubble()
                        override fun onGone() = closeBubble()
                        override fun openPath(opened: Event.Opened) { page.value = BubblePage.Files(opened) }
                        override fun openSettings(page: String) = openApp { it.putExtra(EXTRA_SETTINGS_PAGE, page) }
                        override fun openChanges(path: String, file: String?) { page.value = BubblePage.Changes(path, file) }
                    }
                }
                // A bubble opens no bubbles for other sessions: it has no New button, and each bubble saw every new session.
                SessionEvents(mttyd, sessionWindow, snackbar, host)
                SessionGoneEffect(mttyd, session, host::onGone)
                // The chat follows the session at once ("follow": no wait for the terminal view to get its size). A Glass bubble
                // has no terminal view at all. The terminal view attaches the session when it shows.
                val terminalView by launch.terminalView.collectAsState()
                val terminal = terminalShown(sessionWindow.terminalWanted, current, chatAvailable, terminalView)
                // The bubble shows the Glass chat. Its terminal button shows the terminal here; Back returns to the chat.
                // A change in Settings, Appearance reaches an open bubble (B11).
                val blur = rememberPref(prefs, "glass_blur") { it.getBoolean("glass_blur", true) }
                // The Glass chat has no terminal view: the session attaches only when the terminal shows (B9).
                SessionLinkEffects(mttyd, term, session, follow = true, termView = terminal)
                TermLookEffects(term)
                androidx.activity.compose.BackHandler(enabled = terminalView && sessionWindow.terminalWanted) { sessionWindow.terminalWanted = false }
                if (!terminal) {
                    val reduced = Motion.reduced()
                    androidx.compose.animation.AnimatedContent(
                        page.value, transitionSpec = { GlassMotion.push(forward = targetState != null, reduced) }, label = "bubblePage",
                    ) { shown ->
                        when (shown) {
                            null -> {
                                val haze = remember { dev.chrisbanes.haze.HazeState() }
                                androidx.compose.runtime.CompositionLocalProvider(LocalGlassHaze provides (if (blur && !rememberPhoneHot()) haze else null), LocalOpenChanges provides host::openChanges) {
                                    GlassChat(mttyd, sessionWindow.of(session), snackbar, onClosed = host::onClosed, onTerminal = {
                                        if (openTerminal(mttyd, session, current)) sessionWindow.terminalWanted = true
                                    }, onOpenApp = host.onOpenApp, onAccounts = { host.openSettings("opencode") })
                                }
                            }
                            is BubblePage.Changes -> ChangesScreen(
                                mttyd, shown.path, shown.file, active = page.value == shown,
                                onOpenFile = { f -> page.value = BubblePage.Files(Event.Opened(f, false)) },
                                onBack = { page.value = null },
                            )
                            is BubblePage.Files -> {
                                val t = shown.opened
                                // A folder opens as a listing; a file opens in the viewer, with its folder behind it (as in the app).
                                FilesScreen(
                                    mttyd,
                                    start = if (t.dir) t.path else t.path.substringBeforeLast('/').ifEmpty { "/" },
                                    openFile = t.path.takeIf { !t.dir }, openLine = t.line, fromLink = true,
                                    active = page.value == shown, onBack = { page.value = null },
                                )
                            }
                        }
                    }
                } else GlassTheme(keepAccent = true) {
                    Box(Modifier.fillMaxSize().fastVote().background(MaterialTheme.colorScheme.background)) {
                        Column(Modifier.fillMaxSize().sessionInsets(terminal)) {
                            SessionColumnContent(
                                mttyd, term, launch, sessionWindow, session, terminal, snackbar, host,
                                onView = { sessionWindow.terminalWanted = !sessionWindow.terminalWanted },
                            )
                        }
                        SessionSheets(mttyd, sessionWindow, session)
                    }
                }
            } }
        }
    }

    /** Open the app on this session. [extra] adds what the app opens: a path in Files, a page of Settings. */
    private fun openApp(extra: (Intent) -> Intent = { it }) {
        startActivity(
            extra(Intent(this, MainActivity::class.java).putExtra(Notify.EXTRA_SESSION, session))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
    }

    /** The session closed from this bubble: remove the bubble and close its window. */
    private fun closeBubble() {
        session?.let { Notify.closeBubble(this, it) }
        finish()
    }

    override fun onDestroy() {
        term?.release()
        session?.let { (application as App).releaseBubbleLink(it) }
        super.onDestroy()
    }
}

/** A page that a bubble shows over its chat. */
private sealed interface BubblePage {
    data class Changes(val path: String, val file: String?) : BubblePage
    data class Files(val opened: Event.Opened) : BubblePage
}
