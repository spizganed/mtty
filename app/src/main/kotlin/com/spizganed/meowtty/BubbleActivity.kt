package com.spizganed.meowtty

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The bubble of one session, floating over any app. It has what the app has: the chat or the terminal, the cards,
 * the message box with files and the microphone, other sessions, and a new session.
 */
class BubbleActivity : ComponentActivity() {
    private var link: Agentd? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as App
        val session = intent.getStringExtra(Notify.EXTRA_SESSION) ?: run { finish(); return }
        val agentd = app.newLink().also { link = it; it.attach(session) }
        lifecycleScope.launch { app.connectLink(agentd) }
        val prefs = getSharedPreferences("meowtty", MODE_PRIVATE)
        val launch = LaunchPrefs(prefs)
        val hidden = HiddenModels(prefs)
        val term = Term(this, agentd)
        term.suggestions = launch.suggestions.value
        setContent {
            MeowTheme {
                val connected by agentd.connected.collectAsState()
                val chat by agentd.chat.collectAsState()
                val chatAvailable by agentd.chatAvailable.collectAsState()
                val usage by agentd.usage.collectAsState()
                val sessions by agentd.sessions.collectAsState()
                val current by agentd.current.collectAsState()
                val hiddenModels by hidden.map.collectAsState()
                val snackbar = remember { SnackbarHostState() }
                var terminalWanted by remember { mutableStateOf(false) }
                var newOpen by remember { mutableStateOf(false) }
                var usageOpen by remember { mutableStateOf(false) }
                // A new session starts in its own bubble: wait for its name in the list, then open the bubble.
                var known by remember { mutableStateOf<Set<String>?>(null) }
                LaunchedEffect(sessions, newOpen) {
                    if (newOpen) return@LaunchedEffect
                    val names = sessions.map { it.name }.toSet()
                    val before = known
                    if (before != null && Build.VERSION.SDK_INT >= 30) {
                        sessions.filter { it.name !in before }.forEach { Notify.openBubble(this@BubbleActivity, it.name, it.window) }
                    }
                    if (sessions.isNotEmpty() || connected) known = names
                }
                // The terminal view attaches the session once the link is up, and again after a reconnect.
                LaunchedEffect(connected) { if (connected) term.show(session) }
                val terminal = terminalWanted || !chatAvailable
                val linkColor = MaterialTheme.colorScheme.primary.toArgb()
                LaunchedEffect(linkColor) { term.view.mLinkColor = linkColor; term.view.invalidate() }
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    Column(Modifier.fillMaxSize().imePadding()) {
                        Row(Modifier.fillMaxWidth().padding(start = Space.md, end = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                brandOfHarness(current?.window ?: "")?.let { BrandIcon(it, MaterialTheme.colorScheme.onSurface, 20.dp); Spacer(Modifier.width(Space.sm)) }
                                Text(
                                    session, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold,
                                    fontSize = TextSize.title, maxLines = 1,
                                )
                            }
                            // The same ring as the app: the use of the plan and of the context.
                            usage?.takeIf { it.fiveHour != null || it.context != null }?.let { u -> UsageRing(u) { usageOpen = true } }
                            if (chatAvailable) IconButton({ terminalWanted = !terminalWanted }) {
                                Icon(
                                    if (terminal) Icons.Rounded.ChatBubbleOutline else Icons.Rounded.Terminal,
                                    if (terminal) "Show chat" else "Show terminal", tint = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            // The app opens on this session.
                            IconButton({
                                startActivity(
                                    Intent(this@BubbleActivity, MainActivity::class.java).putExtra(Notify.EXTRA_SESSION, session)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                                )
                            }) { Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Open the app", tint = MaterialTheme.colorScheme.onSurface) }
                            IconButton({ newOpen = true }) { Icon(Icons.Rounded.Add, "New session", tint = MaterialTheme.colorScheme.onSurface) }
                        }
                        SessionPane(
                            agentd, term, launch, current, session, connected, terminal, usage, chat, snackbar, onModel = {},
                            empty = {},
                        )
                    }
                    usage?.let { u -> if (usageOpen) UsageSheet(u, agentd.localStats.collectAsState().value) { usageOpen = false } }
                    if (newOpen) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        NewSessionScreen(agentd, launch, hiddenModels, onStart = { fields ->
                            agentd.send("new", *fields)
                            newOpen = false
                        }, onBack = { newOpen = false })
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        link?.close()
        super.onDestroy()
    }
}
