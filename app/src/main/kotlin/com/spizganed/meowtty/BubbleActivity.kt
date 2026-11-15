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
        val hiddenModels = HiddenModels(prefs)
        val term = Term(this, meowttyd)
        this.term = term
        setContent {
            MeowTheme { androidx.compose.runtime.CompositionLocalProvider(LocalSwitchMemory provides sessionWindow.switch) {
                val connected by meowttyd.connected.collectAsState()
                val chat by meowttyd.chat.collectAsState()
                val chatAvailable by meowttyd.chatAvailable.collectAsState()
                val usage by meowttyd.usage.collectAsState()
                val sessions by meowttyd.sessions.collectAsState()
                val current by meowttyd.current.collectAsState()
                val snackbar = remember { SnackbarHostState() }
                var terminalWanted by remember { mutableStateOf(false) }
                var usageOpen by remember { mutableStateOf(false) }
                var modelOpen by remember { mutableStateOf(false) }
                val models by meowttyd.models.collectAsState()
                val hidden by hiddenModels.map.collectAsState()
                val bypassAllowed by launch.bypass.collectAsState()
                // A new session starts in its own bubble: wait for its name in the list, then open the bubble.
                var known by remember { mutableStateOf<Set<String>?>(null) }
                LaunchedEffect(sessions) {
                    val names = sessions.map { it.name }.toSet()
                    val before = known
                    if (before != null && Build.VERSION.SDK_INT >= 30) {
                        sessions.filter { it.name !in before }.forEach { Notify.openBubble(this@BubbleActivity, it.name, it.window, it.path) }
                    }
                    if (sessions.isNotEmpty() || connected) known = names
                }
                // An error of the agent (for example "Wait until Claude Code has finished its answer") shows as in the app.
                LaunchedEffect(Unit) { meowttyd.events.collect { e -> if (e is Event.Failed) snackbar.showSnackbar(e.error) } }
                SessionInputEffects(meowttyd, sessionWindow)
                // The terminal view attaches the session once the link is up, and again after a reconnect.
                // The chat follows the session at once ("follow": no terminal, so no wait for the view to get its size).
                // A Glass bubble has no terminal view at all: without this it stayed empty.
                LaunchedEffect(connected) { if (connected) { meowttyd.send("follow", "session" to session); term.show(session) } }
                val terminal = terminalWanted || !chatAvailable
                val linkColor = MaterialTheme.colorScheme.primary.toArgb()
                LaunchedEffect(linkColor) { term.view.linkColor = linkColor; term.view.cursorColor = linkColor; term.view.invalidate() }
                // Glass: the bubble shows the Glass chat. Its terminal button shows the terminal here; Back returns to the chat.
                val glass = remember { prefs.getString("app_style", APP_STYLE_DEFAULT) == "glass" }
                val blur = remember { prefs.getBoolean("glass_blur", true) }
                androidx.activity.compose.BackHandler(enabled = glass && terminalWanted) { terminalWanted = false }
                if (glass && !terminal) GlassTheme(true) {
                    val haze = remember { dev.chrisbanes.haze.HazeState() }
                    androidx.compose.runtime.CompositionLocalProvider(LocalGlassHaze provides (if (blur) haze else null)) {
                        GlassChat(meowttyd, sessionWindow.of(session), snackbar, onClosed = ::closeBubble, onClassic = {
                            if (current?.headless == true) meowttyd.send("interface", "session" to session, "to" to "terminal")
                            terminalWanted = true
                        }, onOpenApp = {
                            startActivity(
                                Intent(this@BubbleActivity, MainActivity::class.java).putExtra(Notify.EXTRA_SESSION, session)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                            )
                        })
                    }
                } else GlassTheme(glass, keepAccent = true) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        // Glass: the terminal gets the same bar as the terminal screen of the app. The bubble shows one session: no tabs.
                        if (glass) GlassTerminalBar(
                            current, emptyList(), connected, canChat = chatAvailable && current?.headless != true, usage, headless = current?.headless == true,
                            onView = { terminalWanted = false },
                            onTerminal = { meowttyd.send("interface", "session" to session, "to" to "terminal"); terminalWanted = false },
                            onUsage = { usageOpen = true }, onClose = { meowttyd.kill(session); closeBubble() }, onSearch = null, onTab = {},
                        ) else
                        // The header is the surface colour, not the black ground: the pointer arrow of the bubble takes its colour from the top of the window.
                        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).hairline().padding(start = Space.md, end = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                            var menu by remember { mutableStateOf(false) }
                            Row(Modifier.weight(1f).heightIn(min = 48.dp).sessionMenu("Session options") { menu = true }, verticalAlignment = Alignment.CenterVertically) {
                                SessionMenu(menu, { menu = false }, "Close session", onClose = { meowttyd.kill(session); closeBubble() })
                                brandOfHarness(current?.window ?: "")?.let { BrandIcon(it, MaterialTheme.colorScheme.onSurface, 20.dp); Spacer(Modifier.width(Space.sm)) }
                                Text(
                                    sessionTitle(current?.window, current?.path) ?: session, Modifier.weight(1f, fill = false), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold,
                                    fontSize = TextSize.title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                                // The chevron shows that the title opens the session menu.
                                Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            // In order: the app (opens it on this session), the chat or terminal switch, the usage ring.
                            IconButton({
                                startActivity(
                                    Intent(this@BubbleActivity, MainActivity::class.java).putExtra(Notify.EXTRA_SESSION, session)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                                )
                            }, Modifier.semantics { contentDescription = "Open MeowTTY" }) { LogoHead(20, MaterialTheme.colorScheme.onSurface) }
                            // A chat-only window has no terminal screen: this button starts the terminal in the same session, as in the app.
                            if (current?.headless == true) IconButton({ meowttyd.send("interface", "session" to session, "to" to "terminal"); terminalWanted = false }) {
                                Icon(Icons.Rounded.Terminal, "Open in the terminal", tint = MaterialTheme.colorScheme.primary)
                            }
                            else if (chatAvailable) IconButton({ terminalWanted = !terminalWanted }) {
                                Icon(
                                    if (terminal) Icons.Rounded.ChatBubbleOutline else Icons.Rounded.Terminal,
                                    if (terminal) "Show chat" else "Show terminal", tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                            // The same ring as the app: the use of the plan and of the context.
                            if (chatAvailable || current?.headless == true || usage != null) UsageRing(usage ?: Usage.EMPTY) { usageOpen = true }
                        }
                        SessionPane(
                            meowttyd, term, launch, current, session, connected, terminal, usage, chat, snackbar, sessionWindow.of(session), onModel = { modelOpen = true },
                            empty = {},
                        )
                    }
                    // The same sheet as the app: model, effort and permission mode. The list can be old: ask again on open.
                    LaunchedEffect(modelOpen, current?.window) {
                        if (modelOpen) current?.window?.let { meowttyd.send("models", "harness" to it) }
                    }
                    if (modelOpen) ModelSheet(
                        current?.window, models[current?.window], hidden[current?.window].orEmpty(), usage, current?.mode, bypassAllowed,
                        onModel = { meowttyd.send("model", "model" to it); modelOpen = false },
                        onEffort = { meowttyd.send("effort", "level" to it) },
                        onMode = { meowttyd.send("mode", "mode" to it); modelOpen = false },
                        onDismiss = { modelOpen = false },
                    )
                    if (usageOpen) UsageScreen(usage, current?.title?.ifBlank { null } ?: session, meowttyd.localAi.stats.collectAsState().value) { usageOpen = false }
                }
                }
            } }
        }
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
