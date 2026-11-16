package com.spizganed.meowtty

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
    private var session: String? = null
    private var term: Term? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app draws under the keyboard and moves the composer with it, frame by frame (as MainActivity does).
        // Was: adjustResize resized the bubble window in one step when the keyboard closed: the composer vanished,
        // an empty grey block showed for about 0.3 s, and the chat jumped. Is: the window keeps its size.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        val app = application as App
        val session = intent.getStringExtra(Notify.EXTRA_SESSION) ?: run { finish(); return }
        this.session = session
        val meowttyd = app.bubbleLink(session)
        val sessionWindow = app.bubbleWindow(session)
        val prefs = getSharedPreferences("meowtty", MODE_PRIVATE)
        val launch = LaunchPrefs(prefs)
        launch.agentCaps = { id -> meowttyd.agentSetup.agents.value.firstOrNull { it.id == id }?.caps }
        val hiddenModels = HiddenModels(prefs)
        val term = Term(this, meowttyd)
        this.term = term
        setContent {
            MeowTheme { androidx.compose.runtime.CompositionLocalProvider(LocalSwitchMemory provides sessionWindow.switch) {
                val connected by meowttyd.connected.collectAsState()
                val chatAvailable by meowttyd.chatAvailable.collectAsState()
                val sessions by meowttyd.sessions.collectAsState()
                val current by meowttyd.current.collectAsState()
                val snackbar = remember { SnackbarHostState() }
                // The bubble shows one session. What differs from the app is only where a request goes (SessionHost).
                val host = remember {
                    object : SessionHost {
                        override val tabs = false
                        override val onOpenApp: (() -> Unit) = { openApp() }
                        override fun onClosed() = closeBubble()
                        override fun onGone() = closeBubble()
                        override fun openPath(opened: Event.Opened) = openApp { it.putExtra(EXTRA_OPEN_PATH, opened.path).putExtra(EXTRA_OPEN_DIR, opened.dir) }
                        override fun openSettings(page: String) = openApp { it.putExtra(EXTRA_SETTINGS_PAGE, page) }
                    }
                }
                // A bubble opens no bubbles for other sessions: it has no New button, and each bubble saw every new session.
                // Was: a session started anywhere opened a bubble from each open bubble (B8).
                SessionEvents(meowttyd, snackbar, host)
                SessionGoneEffect(meowttyd, session, host::onGone)
                SessionInputEffects(meowttyd, sessionWindow)
                // The chat follows the session at once ("follow": no wait for the terminal view to get its size). A Glass bubble
                // has no terminal view at all. The terminal view attaches the session when it shows.
                val terminal = terminalShown(sessionWindow.terminalWanted, current, chatAvailable)
                // Glass: the bubble shows the Glass chat. Its terminal button shows the terminal here; Back returns to the chat.
                // A change in Settings, Appearance reaches an open bubble (B11).
                val glass = rememberPref(prefs, "app_style") { it.getString("app_style", APP_STYLE_DEFAULT) == "glass" }
                val blur = rememberPref(prefs, "glass_blur") { it.getBoolean("glass_blur", true) }
                // The Glass chat has no terminal view: the session attaches only when the terminal shows (B9). The Classic
                // pane keeps the terminal laid out under its chat.
                SessionLinkEffects(meowttyd, term, session, follow = true, termView = !glass || terminal)
                TermLookEffects(term)
                androidx.activity.compose.BackHandler(enabled = glass && sessionWindow.terminalWanted) { sessionWindow.terminalWanted = false }
                if (glass && !terminal) GlassTheme(true) {
                    val haze = remember { dev.chrisbanes.haze.HazeState() }
                    androidx.compose.runtime.CompositionLocalProvider(LocalGlassHaze provides (if (blur) haze else null)) {
                        GlassChat(meowttyd, sessionWindow.of(session), snackbar, onClosed = host::onClosed, onClassic = {
                            if (openTerminal(meowttyd, session, current)) sessionWindow.terminalWanted = true
                        }, onOpenApp = host.onOpenApp)
                    }
                } else GlassTheme(glass, keepAccent = true) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        Column(Modifier.fillMaxSize().sessionInsets(terminal)) {
                            SessionColumnContent(
                                meowttyd, term, launch, sessionWindow, session, terminal, snackbar, host,
                                onView = { sessionWindow.terminalWanted = !sessionWindow.terminalWanted },
                            )
                        }
                        SessionSheets(meowttyd, launch, hiddenModels, sessionWindow, session)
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
