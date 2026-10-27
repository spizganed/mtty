package com.spizganed.purrminal

import android.content.ClipData
import android.content.ClipboardManager
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.provider.OpenableColumns
import android.util.Base64
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch

/** OLED black, the cat's greys, and its orange as the one accent (art/trace.py PALETTE). */
private val Colors = darkColorScheme(
    background = Color.Black,
    surface = Color(0xFF111312),
    surfaceVariant = Color(0xFF232627),
    surfaceContainerLow = Color(0xFF111312),
    primary = Color(0xFFC88814),
    onPrimary = Color.Black,
    onSurface = Color(0xFFE8E4DE),
    onSurfaceVariant = Color(0xFF9A9C9E),
    outline = Color(0xFF303334),
    error = Color(0xFFFF6B6B),
)

/** Shared motion. Press 100 ms, small change 180 ms, screen change 250 ms. Settle: about 0.5 s with a small overshoot. */
internal object Motion {
    const val PRESS = 100
    const val SMALL = 180
    const val SCREEN = 250
    fun <T> settle() = spring<T>(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow)
}

class MainActivity : ComponentActivity() {
    private val app get() = application as App
    private val agentd get() = app.agentd

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        fastestDisplayMode()
        val prefs = getSharedPreferences("purrminal", MODE_PRIVATE)
        val term = Term(this, agentd)
        val hidden = HiddenModels(prefs)
        val launch = LaunchPrefs(prefs)
        openFrom(intent)
        setContent {
            MaterialTheme(colorScheme = Colors) {
                var token by remember { mutableStateOf(prefs.getString("token", "") ?: "") }
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    if (token.isEmpty()) {
                        TokenScreen { t ->
                            prefs.edit().putString("token", t).apply()
                            token = t
                        }
                    } else {
                        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
                        LaunchedEffect(token) {
                            agentd.open(token)
                            startForegroundService(Intent(this@MainActivity, LinkService::class.java))
                            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                                ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }
                        Main(agentd, term, hidden, launch) {
                            agentd.close()
                            prefs.edit().remove("token").apply()
                            token = ""
                        }
                    }
                }
            }
        }
    }

    /**
     * Asks for the fastest refresh rate of the screen, at the same resolution. On Android 15 and later the
     * views also vote a frame rate category, and "normal" means 60 Hz on some phones, so ask for "high".
     */
    private fun fastestDisplayMode() {
        val now = display.mode
        val best = display.supportedModes
            .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
            .maxByOrNull { it.refreshRate } ?: return
        window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
        if (Build.VERSION.SDK_INT >= 35) window.decorView.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    /** A tap on an alert opens its session. */
    private fun openFrom(intent: Intent?) {
        intent?.getStringExtra(Notify.EXTRA_SESSION)?.let { agentd.attach(it) }
    }

    override fun onResume() {
        super.onResume()
        app.foreground = true
    }

    override fun onPause() {
        app.foreground = false
        super.onPause()
    }
}

/** Dev only: the token comes from agentd in Termux. The bundled core removes this screen. */
@Composable
private fun TokenScreen(onDone: (String) -> Unit) {
    val context = LocalView.current.context
    var text by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        LogoCat(120)
        Spacer(Modifier.height(24.dp))
        Text("Connect to agentd", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(8.dp))
        Text(
            "In Termux, run agentd, then copy its token:\ntermux-clipboard-set < ~/.config/purrminal/token",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(text, { text = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Token") }, singleLine = true)
        Spacer(Modifier.height(12.dp))
        Row {
            TextButton({
                val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                text = clip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim() ?: ""
            }) { Text("Paste") }
            Spacer(Modifier.weight(1f))
            Button({ onDone(text) }, enabled = text.length >= 16) { Text("Connect") }
        }
    }
}

/** The cat head on its orange disc. Decorative: the text next to it names the screen. */
@Composable
internal fun LogoSpot(size: Int) {
    Image(painterResource(R.drawable.logo_head), null, Modifier.size(size.dp))
}

/** The full cat, for the empty and first-start screens. */
@Composable
internal fun LogoCat(size: Int) {
    Image(painterResource(R.drawable.logo_cat), null, Modifier.size(size.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Main(agentd: Agentd, term: Term, hiddenModels: HiddenModels, launch: LaunchPrefs, onForget: () -> Unit) {
    val connected by agentd.connected.collectAsState()
    val sessions by agentd.sessions.collectAsState()
    val current by agentd.current.collectAsState()
    val wanted by agentd.wanted.collectAsState()
    val chat by agentd.chat.collectAsState()
    val chatAvailable by agentd.chatAvailable.collectAsState()
    val status by agentd.usage.collectAsState()
    val limits by agentd.limits.collectAsState()
    // The live limits win over the status line ones, which change only when a reply comes back.
    val usage = when {
        limits == null -> status
        status == null -> Usage(limits?.first, limits?.second, null, null, null, null)
        else -> status!!.copy(fiveHour = limits?.first ?: status!!.fiveHour, sevenDay = limits?.second ?: status!!.sevenDay)
    }
    var terminalWanted by remember { mutableStateOf(false) }
    var usageOpen by remember { mutableStateOf(false) }
    val models by agentd.models.collectAsState()
    var modelOpen by remember { mutableStateOf(false) }
    var goKeyOpen by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    val hidden by hiddenModels.map.collectAsState()
    val commands by agentd.commands.collectAsState()
    val skills by agentd.skills.collectAsState()
    // A window with no transcript (the shell) has only the terminal.
    val terminal = terminalWanted || !chatAvailable
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var capture by remember { mutableStateOf<String?>(null) }
    var newSession by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val attachments = remember { mutableStateListOf<String>() }

    // First connect: open the first session, or ask for a new one.
    LaunchedEffect(sessions, connected) {
        if (connected && wanted == null && sessions.isNotEmpty()) agentd.attach(sessions.first().name)
    }
    // Show the wanted session. A reconnect attaches it again.
    LaunchedEffect(wanted, connected) {
        val name = wanted
        if (connected && name != null) term.show(name)
    }
    // opencodeGO needs its key before its first window. The model list of the open window loads once.
    LaunchedEffect(connected) { if (connected) agentd.send("models", "harness" to "opencodeGO") }
    LaunchedEffect(current?.window, connected) {
        val w = current?.window
        if (connected && w != null && w !in models) agentd.send("models", "harness" to w)
    }
    LaunchedEffect(current?.name, connected) { if (connected && current != null) agentd.send("commands") }
    LaunchedEffect(Unit) {
        agentd.events.collect { e ->
            when (e) {
                is Event.Captured -> capture = e.text
                is Event.Uploaded -> attachments.add(e.path)
                is Event.Failed -> snackbar.showSnackbar(e.error)
                is Event.Trashed -> snackbar.showSnackbar("${e.name} moved to trash")
                is Event.Cloned -> snackbar.showSnackbar("${e.name} cloned")
                is Event.Alert -> {} // App posts the notification
            }
        }
    }

    // The menu button opens the drawer. No edge drag: it fights the terminal swipe.
    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            SessionDrawer(sessions, wanted, onPick = {
                agentd.attach(it)
                scope.launch { drawer.close() }
            }, onNew = {
                newSession = true
                scope.launch { drawer.close() }
            }, onKill = { agentd.send("kill", "session" to it) }, onSettings = {
                agentd.harness.value.forEach { h ->
                    agentd.send("models", "harness" to h)
                    agentd.send("skills", "harness" to h)
                }
                settingsOpen = true
                scope.launch { drawer.close() }
            }, onForget = onForget)
        },
    ) {
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().imePadding()) {
            TopBar(
                title = current?.title?.ifBlank { null } ?: wanted ?: "Purrminal",
                folder = current?.path,
                busy = current?.busy == true,
                connected = connected,
                terminal = terminal,
                canChat = chatAvailable && wanted != null,
                usage = usage,
                onMenu = { scope.launch { drawer.open() } },
                onCopy = { agentd.send("capture") },
                onView = { terminalWanted = !terminalWanted },
                onUsage = { usageOpen = true },
            )
            AnimatedVisibility(usage?.context != null, enter = fadeIn(tween(Motion.SMALL)), exit = fadeOut(tween(Motion.PRESS))) {
                usage?.context?.let { ContextBar(it) { usageOpen = true } }
            }
            HarnessChips(agentd, current?.window) { h ->
                if (h == "opencodeGO" && models[h]?.ready == false) goKeyOpen = true else agentd.send("window", "harness" to h, *launch.fields())
            }
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                if (wanted == null) {
                    EmptyState(connected) { newSession = true }
                } else {
                    // The terminal stays laid out under the chat, so the session stays attached. Under the chat it has a
                    // fixed height: the keyboard or the prompt card must not shrink tmux, or Claude Code cuts its dialogs.
                    val screenHeight = LocalConfiguration.current.screenHeightDp
                    // INVISIBLE keeps the size for tmux but stops the drawing on each byte while the chat covers it.
                    AndroidView(
                        { term.view },
                        update = { it.visibility = if (terminal) View.VISIBLE else View.INVISIBLE },
                        modifier = if (terminal) Modifier.fillMaxSize().padding(horizontal = 4.dp)
                        else Modifier.align(Alignment.TopStart).fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
                            .requiredHeight((screenHeight * 0.7f).dp).padding(horizontal = 4.dp),
                    )
                    androidx.compose.animation.AnimatedVisibility(!terminal, enter = fadeIn(tween(Motion.SCREEN)), exit = fadeOut(tween(Motion.SMALL))) {
                        Box(Modifier.fillMaxSize().background(Color.Black)) {
                            ChatView(agentd, chat, current?.busy == true, current?.path)
                        }
                    }
                }
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
            }
            val prompt = current?.prompt
            AnimatedVisibility(prompt != null, enter = fadeIn(tween(Motion.SMALL)), exit = fadeOut(tween(Motion.PRESS))) {
                prompt?.let { PromptCard(it) { i -> agentd.send("answer", "index" to i) } }
            }
            AnimatedVisibility(terminal) { KeysRow(term) }
            AnimatedVisibility(!terminal && usage?.model != null, enter = fadeIn(tween(Motion.SMALL)), exit = fadeOut(tween(Motion.PRESS))) {
                usage?.let { ModelPill(it) { modelOpen = true } }
            }
            Composer(
                draft = draft,
                onDraft = { draft = it },
                commands = commands,
                attachments = attachments,
                busy = current?.busy == true,
                enabled = connected && wanted != null,
                onUpload = { name, bytes ->
                    agentd.send("upload", "name" to name, "data" to Base64.encodeToString(bytes, Base64.NO_WRAP))
                },
                onSend = {
                    val text = (attachments.map { "@$it" } + draft).filter { it.isNotBlank() }.joinToString(" ")
                    if (text.isNotBlank()) agentd.send("send", "text" to text)
                    draft = ""
                    attachments.clear()
                },
                onStop = { agentd.send("stop") },
            )
        }
    }

    capture?.let { text -> CopySheet(text) { capture = null } }
    usage?.let { u -> if (usageOpen) UsageSheet(u) { usageOpen = false } }
    usage?.let { u ->
        if (modelOpen) ModelSheet(
            models[current?.window],
            hidden[current?.window].orEmpty(),
            u,
            current?.mode,
            onModel = { agentd.send("model", "model" to it) },
            onEffort = { agentd.send("effort", "level" to it) },
            onMode = { agentd.send("mode", "mode" to it) },
            onDismiss = { modelOpen = false },
        )
    }
    // Sections follow the order of the harness chips.
    val order = agentd.harness.collectAsState().value
    if (settingsOpen) SettingsSheet(
        launch,
        order.mapNotNull { h -> skills[h]?.let { h to it } }.toMap(),
        onSkill = { h, name, on -> agentd.send("skill", "harness" to h, "name" to name, "on" to on) },
        order.mapNotNull { h -> models[h]?.let { h to it } }.toMap(),
        hidden,
        hiddenModels::toggle,
    ) { settingsOpen = false }
    if (goKeyOpen) GoKeySheet(onSave = {
        agentd.send("go-key", "key" to it)
        agentd.send("window", "harness" to "opencodeGO", *launch.fields())
        goKeyOpen = false
    }, onDismiss = { goKeyOpen = false })
    if (newSession) NewSessionSheet(agentd, launch) { newSession = false }
}

/** The userland home folder. The top bar shows it as "~". */
private val HOME = Regex("^/data/data/[^/]+/files/home")

@Composable
private fun TopBar(
    title: String,
    folder: String?,
    busy: Boolean,
    connected: Boolean,
    terminal: Boolean,
    canChat: Boolean,
    usage: Usage?,
    onMenu: () -> Unit,
    onCopy: () -> Unit,
    onView: () -> Unit,
    onUsage: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onMenu) { Icon(Icons.Rounded.Menu, "Sessions", tint = MaterialTheme.colorScheme.onSurface) }
        LogoSpot(28)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 1, fontSize = 15.sp)
            Text(
                if (!connected) "Not connected" else folder?.replace(HOME, "~") ?: "",
                color = if (connected) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                maxLines = 1,
                fontSize = 12.sp,
            )
        }
        BusyDot(busy)
        AnimatedVisibility(terminal, enter = fadeIn(tween(Motion.SMALL)), exit = fadeOut(tween(Motion.PRESS))) {
            IconButton(onCopy, enabled = connected) {
                Icon(Icons.Rounded.ContentCopy, "Copy screen", tint = MaterialTheme.colorScheme.onSurface)
            }
        }
        if (canChat) {
            IconButton(onView) {
                AnimatedContent(terminal, transitionSpec = { fadeIn(tween(Motion.SMALL)) togetherWith fadeOut(tween(Motion.PRESS)) }, label = "view") { t ->
                    if (t) Icon(Icons.AutoMirrored.Rounded.Chat, "Show chat", tint = MaterialTheme.colorScheme.onSurface)
                    else Icon(Icons.Rounded.Terminal, "Show terminal", tint = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        if (usage?.fiveHour != null) UsageRing(usage, onUsage)
    }
}

/** A dot that pulses while the agent works. The label says the same for screen readers. */
@Composable
private fun BusyDot(busy: Boolean) {
    val a by animateFloatAsState(if (busy) 1f else 0f, tween(Motion.SMALL), label = "busy")
    Box(
        Modifier.padding(horizontal = 8.dp).size(10.dp).scale(0.6f + 0.4f * a).clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f + 0.75f * a)),
    )
}

@Composable
private fun HarnessChips(agentd: Agentd, window: String?, onPick: (String) -> Unit) {
    val harness by agentd.harness.collectAsState()
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        harness.forEach { h -> Chip(h, selected = h == window) { onPick(h) } }
    }
}

@Composable
internal fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg by androidx.compose.animation.animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        tween(Motion.SMALL), label = "chip",
    )
    Text(
        label,
        Modifier.clip(RoundedCornerShape(50)).background(bg).clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        fontSize = 13.sp,
    )
}

/** The keys a phone keyboard lacks. Ctrl and Alt latch for the next typed key. */
@Composable
private fun KeysRow(term: Term) {
    val ctrl by term.ctrl.collectAsState()
    val alt by term.alt.collectAsState()
    Row(
        Modifier.fillMaxWidth().height(48.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Key("Esc") { term.type(byteArrayOf(27)) }
        Key("Tab") { term.type(byteArrayOf(9)) }
        Key("⇧Tab") { term.type("\u001b[Z".toByteArray()) }
        Key("Ctrl", latched = ctrl) { term.ctrl.value = !ctrl }
        Key("Alt", latched = alt) { term.alt.value = !alt }
        Key("/") { term.type("/".toByteArray()) }
        Key("@") { term.type("@".toByteArray()) }
        Key("←") { term.type("\u001b[D".toByteArray()) }
        Key("↓") { term.type("\u001b[B".toByteArray()) }
        Key("↑") { term.type("\u001b[A".toByteArray()) }
        Key("→") { term.type("\u001b[C".toByteArray()) }
    }
}

@Composable
private fun Key(label: String, latched: Boolean = false, onClick: () -> Unit) {
    val view = LocalView.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) 0.9f else 1f, tween(Motion.PRESS), label = "press")
    Box(
        Modifier.height(48.dp).width(52.dp).scale(s).clip(RoundedCornerShape(10.dp))
            .background(if (latched) MaterialTheme.colorScheme.primary else Color.Transparent)
            .clickable(source, null) {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (latched) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            fontSize = 14.sp,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
private fun Composer(
    draft: String,
    onDraft: (String) -> Unit,
    commands: List<Command>,
    attachments: MutableList<String>,
    busy: Boolean,
    enabled: Boolean,
    onUpload: (String, ByteArray) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    val context = LocalView.current.context
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "file"
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@rememberLauncherForActivityResult
        onUpload(name, bytes)
    }
    Column(Modifier.fillMaxWidth().padding(8.dp)) {
        AnimatedVisibility(draft.startsWith("/") && ' ' !in draft) {
            SlashHints(draft, commands, onDraft)
        }
        AnimatedVisibility(attachments.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                attachments.toList().forEach { path ->
                    Row(
                        Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(start = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(path.substringAfterLast('/'), color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, maxLines = 1)
                        IconButton({ attachments.remove(path) }, Modifier.size(36.dp)) {
                            Icon(Icons.Rounded.Close, "Remove ${path.substringAfterLast('/')}", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surface),
            verticalAlignment = Alignment.Bottom,
        ) {
            IconButton({ pick.launch(arrayOf("*/*")) }, enabled = enabled) {
                Icon(Icons.Rounded.Add, "Attach a file", tint = MaterialTheme.colorScheme.onSurface)
            }
            // A text set from outside (a slash hint, a cleared box) puts the cursor at its end.
            var field by remember { mutableStateOf(TextFieldValue(draft)) }
            if (field.text != draft) field = TextFieldValue(draft, TextRange(draft.length))
            BasicTextField(
                field,
                {
                    field = it
                    onDraft(it.text)
                },
                Modifier.weight(1f).heightIn(min = 48.dp, max = 160.dp).padding(vertical = 14.dp),
                enabled = enabled,
                textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox = { inner ->
                    if (draft.isEmpty()) Text("Message", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp)
                    inner()
                },
            )
            AnimatedContent(
                busy,
                transitionSpec = {
                    (fadeIn(tween(Motion.SMALL)) + scaleIn(tween(Motion.SMALL), 0.6f)) togetherWith
                        (fadeOut(tween(Motion.PRESS)) + scaleOut(tween(Motion.PRESS), 0.6f))
                },
                label = "send-stop",
            ) { running ->
                if (running) {
                    IconButton(onStop, enabled = enabled) {
                        Icon(Icons.Rounded.Stop, "Stop (Esc)", tint = MaterialTheme.colorScheme.error)
                    }
                } else {
                    IconButton(onSend, enabled = enabled && (draft.isNotBlank() || attachments.isNotEmpty())) {
                        Icon(Icons.AutoMirrored.Rounded.Send, "Send", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyState(connected: Boolean, onNew: () -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        LogoCat(160)
        Spacer(Modifier.height(16.dp))
        Text(if (connected) "No session yet" else "Waiting for agentd…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Button(onNew, enabled = connected) { Text("New session") }
    }
}

@Composable
private fun SessionDrawer(
    sessions: List<Session>,
    selected: String?,
    onPick: (String) -> Unit,
    onNew: () -> Unit,
    onKill: (String) -> Unit,
    onSettings: () -> Unit,
    onForget: () -> Unit,
) {
    ModalDrawerSheet(drawerContainerColor = Color.Black) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            LogoSpot(36)
            Spacer(Modifier.width(12.dp))
            Text("Sessions", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        }
        LazyColumn(Modifier.weight(1f)) {
            items(sessions, key = { it.name }) { s ->
                val on = s.name == selected
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(16.dp))
                        .background(if (on) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface)
                        .clickable { onPick(s.name) }.padding(start = 16.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(s.name, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                        Text("${s.window} · ${s.title}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 1)
                        Text(s.path.replace(HOME, "~"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 1)
                    }
                    BusyDot(s.busy)
                    IconButton({ onKill(s.name) }) { Icon(Icons.Rounded.Close, "Close ${s.name}", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
        TextButton(onNew, Modifier.fillMaxWidth().padding(horizontal = 12.dp)) { Text("New session") }
        TextButton(onSettings, Modifier.fillMaxWidth().padding(horizontal = 12.dp)) { Text("Settings") }
        TextButton(onForget, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text("Forget token", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CopySheet(text: String, onDismiss: () -> Unit) {
    val context = LocalView.current.context
    ModalBottomSheet(onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Screen text", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            TextButton({
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("screen", text))
                onDismiss()
            }) { Text("Copy all") }
        }
        SelectionContainer {
            Text(
                text,
                Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState(Int.MAX_VALUE)).padding(16.dp),
                color = MaterialTheme.colorScheme.onSurface,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
            )
        }
    }
}

/**
 * New session: pick a project folder in ~/projects and a harness. "+" makes a folder.
 * The trash icon moves a folder to agentd's trash, after a confirm step.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewSessionSheet(agentd: Agentd, launch: LaunchPrefs, onDismiss: () -> Unit) {
    val harness by agentd.harness.collectAsState()
    val projects by agentd.projects.collectAsState()
    var pick by remember { mutableStateOf(harness.firstOrNull() ?: "claude") }
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var trash by remember { mutableStateOf<Project?>(null) }
    var cloning by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { agentd.send("projects") }

    ModalBottomSheet(onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Projects", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                IconButton({ creating = !creating }) {
                    Icon(Icons.Rounded.Add, "New project", tint = MaterialTheme.colorScheme.primary)
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                harness.forEach { h -> Chip(h, h == pick) { pick = h } }
            }
            AnimatedVisibility(creating) {
                Column(Modifier.padding(vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(name, { name = it.trim() }, Modifier.weight(1f), label = { Text("New project name") }, singleLine = true)
                        Spacer(Modifier.width(8.dp))
                        Button({
                            agentd.send("project-new", "name" to name)
                            name = ""
                            creating = false
                        }, enabled = name.isNotEmpty()) { Text("Create") }
                    }
                    TextButton({
                        creating = false
                        cloning = true
                    }) { Text("Clone from GitHub") }
                }
            }
            if (projects.isEmpty()) {
                Text("No projects in ~/projects yet. Tap + to make one.", Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(projects, key = { it.name }) { p ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable {
                                agentd.send("new", "cwd" to p.path, "harness" to pick, *launch.fields())
                                onDismiss()
                            }.padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                            Text(
                                when {
                                    p.branch == null -> "folder, no git"
                                    p.changed == 0 -> p.branch
                                    else -> "${p.branch} · ${p.changed} changed"
                                },
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                            )
                        }
                        IconButton({ trash = p }) {
                            Icon(Icons.Rounded.Delete, "Move ${p.name} to trash", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }

    if (cloning) RepoSheet(agentd, projects.map { it.name }.toSet()) { cloning = false }

    trash?.let { p ->
        AlertDialog(
            onDismissRequest = { trash = null },
            title = { Text("Move ${p.name} to trash?") },
            text = { Text("The folder moves to ~/.local/share/purrminal/trash. Nothing is deleted. You can move it back from there.") },
            confirmButton = {
                TextButton({
                    agentd.send("project-trash", "name" to p.name)
                    trash = null
                }) { Text("Move to trash", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ trash = null }) { Text("Cancel") } },
        )
    }
}

/** The user's GitHub repos from `gh repo list`. A tap clones the repo into ~/projects. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RepoSheet(agentd: Agentd, have: Set<String>, onDismiss: () -> Unit) {
    val repos by agentd.repos.collectAsState()
    var filter by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { agentd.send("repos") }
    ModalBottomSheet(onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text("Clone from GitHub", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(), label = { Text("Filter") }, singleLine = true)
            val list = repos
            if (list == null) {
                Text("Loading repos…", Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(Modifier.heightIn(max = 420.dp).padding(top = 8.dp)) {
                    items(list.filter { it.name.contains(filter, ignoreCase = true) }, key = { it.name }) { r ->
                        val short = r.name.substringAfter('/')
                        val cloned = short in have
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable(enabled = !cloned) {
                                    agentd.send("project-clone", "repo" to r.name)
                                    onDismiss()
                                }.padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Text(r.name, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                            Text(
                                listOfNotNull(
                                    if (r.private) "private" else "public",
                                    if (cloned) "in ~/projects already" else null,
                                    r.description.ifBlank { null },
                                ).joinToString(" · "),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                maxLines = 2,
                            )
                        }
                    }
                }
            }
        }
    }
}
