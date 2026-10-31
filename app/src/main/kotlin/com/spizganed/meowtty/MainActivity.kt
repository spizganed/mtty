package com.spizganed.meowtty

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
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.PictureInPicture
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.res.stringResource
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Shared motion. Press 100 ms, small change 180 ms, screen change 250 ms. Settle: about 0.5 s with a small overshoot. */
internal object Motion {
    const val PRESS = 100
    const val SMALL = 180
    const val SCREEN = 250
    const val FADE_IN = 220 // a new character of a streaming reply
    const val PULSE = 1200 // one beat of the working dot
    /** True when the system animations are off. The streaming text does not fade. */
    @Composable
    fun reduced(): Boolean {
        val r = androidx.compose.ui.platform.LocalContext.current.contentResolver
        return android.provider.Settings.Global.getFloat(r, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    fun <T> settle() = spring<T>(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow)
}

class MainActivity : ComponentActivity() {
    private val app get() = application as App
    private val agentd get() = app.agentd

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        fastestDisplayMode()
        val prefs = getSharedPreferences("meowtty", MODE_PRIVATE)
        val term = Term(this, agentd)
        val hidden = HiddenModels(prefs)
        val launch = LaunchPrefs(prefs)
        term.suggestions = launch.suggestions.value
        openFrom(intent)
        setContent {
            MeowTheme {
                // host: "userland" (the distro in the app) or "termux" (dev: agentd in Termux). An old install with a token is "termux".
                var host by remember {
                    mutableStateOf(prefs.getString("host", null) ?: if (prefs.contains("token")) "termux" else null)
                }
                var token by remember { mutableStateOf(prefs.getString("token", "") ?: "") }
                val installed by app.userland.installed.collectAsState()
                var splash by remember { mutableStateOf(true) }
                LaunchedEffect(Unit) { delay(700); splash = false }
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    when {
                        host == "termux" && token.isEmpty() -> TokenScreen { t ->
                            prefs.edit().putString("token", t).apply()
                            token = t
                        }
                        host == "termux" || installed != null -> {
                            val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
                            LaunchedEffect(host, token) {
                                if (!LinkService.running) startForegroundService(Intent(this@MainActivity, LinkService::class.java))
                                if (host == "termux") agentd.open(token) else app.userland.startAgentd()?.let { agentd.open(it) }
                                if (prefs.getBoolean("ts", false)) {
                                    app.userland.startTailscale()
                                    // SSH follows its own start choice. tailscaled needs a moment before it takes the setting.
                                    val ssh = prefs.getBoolean("ts.ssh", false)
                                    launch(kotlinx.coroutines.Dispatchers.IO) {
                                        for (i in 0 until 10) { if (app.userland.tailscaleStatus() != null) break; kotlinx.coroutines.delay(1500) }
                                        app.userland.tailscaleSsh(ssh)
                                    }
                                }
                                // Syncthing is a service now: the Services screen starts the entries that ask for it.
                                app.services.ensureSyncthing()
                                if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                                    ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }
                            // Forget: in the app's userland this switches to agentd in Termux, which needs the port.
                            // A Termux user with an installed userland can go back to it.
                            val toApp = if (host == "termux" && installed != null) {
                                {
                                    agentd.close()
                                    prefs.edit().putString("host", "userland").apply()
                                    host = "userland"
                                }
                            } else null
                            Main(agentd, term, hidden, launch, host != "termux", toApp, wantServices = wantServices, servicesOpened = { wantServices = false }, onForget = {
                                agentd.close()
                                app.userland.stopAgentd()
                                prefs.edit().remove("token").putString("host", "termux").apply()
                                token = ""
                                host = "termux"
                            })
                        }
                        else -> SetupScreen(
                            app.userland,
                            onInstall = { d ->
                                prefs.edit().putString("host", "userland").apply()
                                app.install(d)
                            },
                            onTermux = {
                                prefs.edit().putString("host", "termux").apply()
                                host = "termux"
                            },
                        )
                    }
                    // The system splash hands over to the same picture at the same place and size, which then fades out.
                    AnimatedVisibility(splash, exit = fadeOut(tween(Motion.SCREEN))) {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
                            Image(painterResource(R.drawable.splash_head), null, Modifier.size(288.dp))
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

    /** A tap on an alert opens its session; a tap on the services notification opens the Services screen. */
    private fun openFrom(intent: Intent?) {
        intent?.getStringExtra(Notify.EXTRA_SESSION)?.let { agentd.attach(it) }
        if (intent?.getBooleanExtra(Notify.EXTRA_SERVICES, false) == true) wantServices = true
    }

    /** Set by the services notification: the next frame opens the Services screen. */
    private var wantServices by mutableStateOf(false)

    override fun onResume() {
        super.onResume()
        app.foreground = true
        Notify.clearAlerts(this)
        Notify.hideBackgroundBubbles(this)
    }

    override fun onStop() {
        super.onStop()
        // The app left the screen (Home, another app), not a rotation: the open sessions float as bubbles.
        if (!isChangingConfigurations && !isFinishing && Build.VERSION.SDK_INT >= 30 &&
            getSharedPreferences("meowtty", MODE_PRIVATE).getBoolean(Notify.BUBBLES, false)
        ) Notify.showBackgroundBubbles(this, agentd.sessions.value)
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
        Modifier.fillMaxSize().safeDrawingPadding().padding(Space.xl),
        verticalArrangement = Arrangement.Center,
    ) {
        LogoHead(100)
        Spacer(Modifier.height(Space.xl))
        Text("Connect to agentd", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(Space.sm))
        Text(
            "In Termux, run agentd, then copy its token:\ntermux-clipboard-set < ~/.config/meowtty/token",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontFamily = FontFamily.Monospace,
            fontSize = TextSize.small,
        )
        Spacer(Modifier.height(Space.lg))
        OutlinedTextField(text, { text = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Token") }, singleLine = true)
        Spacer(Modifier.height(Space.md))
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

/**
 * The mark of the app: the head cut out, with the eyes as holes. It is the same shape in the top bar pill,
 * on the launcher icon and in the notifications. The height sets the size; the width follows the picture.
 */
@Composable
internal fun LogoHead(height: Int, tint: Color = MaterialTheme.colorScheme.onSurface) {
    Image(
        painterResource(R.drawable.logo_head_cut), null,
        Modifier.height(height.dp),
        colorFilter = ColorFilter.tint(tint),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Main(
    agentd: Agentd, term: Term, hiddenModels: HiddenModels, launch: LaunchPrefs, inApp: Boolean,
    onInApp: (() -> Unit)?, onForget: () -> Unit, wantServices: Boolean = false, servicesOpened: () -> Unit = {},
) {
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val connected by agentd.connected.collectAsState()
    val sessions by agentd.sessions.collectAsState()
    val current by agentd.current.collectAsState()
    val wanted by agentd.wanted.collectAsState()
    val chat by agentd.chat.collectAsState()
    val chatAvailable by agentd.chatAvailable.collectAsState()
    val status by agentd.usage.collectAsState()
    val allLimits by agentd.limits.collectAsState()
    // The live limits win over the status line ones, which change only when a reply comes back.
    // They are the limits of the Claude plan of the account of the window: only a Claude Code window shows them.
    val limits = current?.window?.let { allLimits[it] }
    val usage = when {
        current?.window?.let { it == "claude" || it.startsWith("claude_") } != true -> status
        limits == null -> status
        status == null -> Usage(limits?.first, limits?.second, null, null, null, null)
        else -> status!!.copy(fiveHour = limits?.first ?: status!!.fiveHour, sevenDay = limits?.second ?: status!!.sevenDay)
    }
    var terminalWanted by remember { mutableStateOf(false) }
    var usageOpen by remember { mutableStateOf(false) }
    val models by agentd.models.collectAsState()
    var modelOpen by remember { mutableStateOf(false) }
    /** The new session that waits for the OpenCode Go key: opencodeGO needs it before its first window. */
    val bypassAllowed by launch.bypass.collectAsState()
    var goKeyFor by remember { mutableStateOf<Array<Pair<String, Any?>>?>(null) }
    LaunchedEffect(Unit) { launch.suggestions.collect { term.suggestions = it } }
    val linkColor = MaterialTheme.colorScheme.primary.toArgb()
    LaunchedEffect(linkColor) { term.view.mLinkColor = linkColor; term.view.invalidate() }
    var screen by remember { mutableStateOf(Screen.Main) }
    var filesTarget by remember { mutableStateOf<Event.Opened?>(null) } // a path that an agent named: Files opens it
    var settingsStart by remember { mutableStateOf<String?>(null) } // The Settings page to open first: "accounts", "agents" or none
    val agentList by agentd.agents.collectAsState()
    val recentChats by agentd.history.collectAsState().let { s -> androidx.compose.runtime.derivedStateOf { s.value.orEmpty() } }
    val accounts by agentd.accounts.collectAsState()
    val accountsHint by launch.accountsHint.collectAsState()
    LaunchedEffect(connected) { if (connected) { agentd.send("accounts"); agentd.send("agents"); agentd.send("history") } }
    // A connected account ends the card for good.
    LaunchedEffect(accounts) { if (accounts.any { it.user != null }) launch.accountsHintDone() }
    BackHandler(screen != Screen.Main) { screen = if (screen == Screen.About || screen == Screen.Keys || screen == Screen.Guides || screen == Screen.Services) Screen.Settings else Screen.Main }
    // The services notification opens this screen.
    LaunchedEffect(wantServices) { if (wantServices) { screen = Screen.Services; servicesOpened() } }
    val hidden by hiddenModels.map.collectAsState()
    val commands by agentd.commands.collectAsState()
    // A window with no transcript (the shell) has only the terminal.
    val terminal = terminalWanted || !chatAvailable
    val drawer = rememberDrawerState(DrawerValue.Closed)
    // The drawer covers the message field: the keyboard goes, so it does not hide the buttons at the foot of the drawer.
    val focus = LocalFocusManager.current
    LaunchedEffect(drawer.targetValue) { if (drawer.targetValue == DrawerValue.Open) focus.clearFocus() }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var draft by remember { mutableStateOf("") }
    val attachments = remember { mutableStateListOf<String>() }

    // First connect: open the first session, or ask for a new one.
    LaunchedEffect(wanted) { wanted?.let { launch.saveSession(it) } }
    // The session in front ended (the X button, or the agent exited): show another one, or the empty screen.
    val sessionsKnown by agentd.sessionsKnown.collectAsState()
    LaunchedEffect(sessions, wanted, sessionsKnown) {
        if (!sessionsKnown || wanted == null || sessions.any { it.name == wanted }) return@LaunchedEffect
        // A new session reaches the list a moment after it starts: look again before it counts as gone.
        kotlinx.coroutines.delay(1500)
        val now = agentd.sessions.value
        if (agentd.wanted.value == wanted && now.none { it.name == wanted }) agentd.wanted.value = now.firstOrNull()?.name
    }
    LaunchedEffect(sessions, connected) {
        if (connected && wanted == null && sessions.isNotEmpty()) agentd.attach((sessions.firstOrNull { it.name == launch.lastSession } ?: sessions.first()).name)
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
    LaunchedEffect(current?.name, current?.window, connected) { if (connected && current != null) agentd.send("commands") }
    LaunchedEffect(Unit) {
        agentd.events.collect { e ->
            when (e) {
                is Event.Uploaded -> attachments.add(e.path)
                is Event.Failed -> snackbar.showSnackbar(e.error)
                is Event.Trashed -> snackbar.showSnackbar("${e.name} moved to trash")
                is Event.Cloned -> snackbar.showSnackbar("${e.name} cloned")
                is Event.Opened -> { filesTarget = e; screen = Screen.Files }
                is Event.Alert -> {} // App posts the notification
            }
        }
    }

    // The menu button opens the drawer. No edge drag: it fights the terminal swipe.
    ModalNavigationDrawer(
        drawerState = drawer,
        // Settings and New session cover this screen: TalkBack must not read the chat under them.
        modifier = if (screen != Screen.Main) Modifier.clearAndSetSemantics { } else Modifier,
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            SessionDrawer(sessions, wanted, onPick = {
                agentd.attach(it)
                scope.launch { drawer.close() }
            }, onNew = {
                screen = Screen.NewSession
                scope.launch { drawer.close() }
            }, onKill = { agentd.send("kill", "session" to it) }, onHistory = {
                screen = Screen.History
                scope.launch { drawer.close() }
            }, onFiles = {
                filesTarget = null
                screen = Screen.Files
                scope.launch { drawer.close() }
            }, onSettings = {
                agentd.send("shells")
                agentd.harness.value.forEach { h ->
                    agentd.send("models", "harness" to h)
                }
                settingsStart = null
                screen = Screen.Settings
                scope.launch { drawer.close() }
            }, bubbles = launch.bubbles.collectAsState().value, onBubble = { s ->
                if (Build.VERSION.SDK_INT >= 30) Notify.openBubble(appContext, s.name, s.window)
                scope.launch { drawer.close() }
            })
        },
    ) {
        // The usage of a closed session stays in agentd's last message: show it only while a session is open.
        val usage = usage.takeIf { current != null && wanted != null }
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().imePadding()) {
            TopBar(
                title = current?.path?.trimEnd('/')?.substringAfterLast('/')?.ifBlank { null } ?: "MeowTTY",
                harness = current?.window,
                busy = current?.busy == true,
                connected = connected,
                terminal = terminal,
                canChat = chatAvailable && wanted != null,
                usage = usage,
                onMenu = { scope.launch { drawer.open() } },
                onView = { terminalWanted = !terminalWanted },
                onUsage = { usageOpen = true },
            )
            SessionPane(
                agentd, term, launch, current, wanted, connected, terminal, usage, chat, snackbar,
                onModel = { modelOpen = true },
                onAccounts = { settingsStart = "opencode"; screen = Screen.Settings },
                empty = {
                    EmptyState(
                        connected,
                        showAccounts = connected && accountsHint && accounts.isNotEmpty() && accounts.none { it.user != null },
                        showAgents = connected && agentList.isNotEmpty() && agentList.none { it.installed },
                        onAgents = { settingsStart = "agents"; screen = Screen.Settings },
                        onAccounts = { settingsStart = "accounts"; screen = Screen.Settings },
                        onLater = { launch.accountsHintLater() },
                        onNever = { launch.accountsHintDone() },
                        recent = recentChats.take(3),
                        onResume = { e -> agentd.send("new", "cwd" to e.cwd, "harness" to e.harness, "resume" to e.id) },
                        onHistory = { screen = Screen.History },
                    ) { screen = Screen.NewSession }
                },
            )
        }
    }

    usage?.let { u -> if (usageOpen) UsageSheet(u, agentd.localStats.collectAsState().value) { usageOpen = false } }
    run {
        // The list can be old: a harness that was installed or signed in since the start adds its models now.
        LaunchedEffect(modelOpen, current?.window) {
            if (modelOpen) current?.window?.let { agentd.send("models", "harness" to it) }
        }
        if (modelOpen) ModelSheet(
            current?.window,
            models[current?.window],
            hidden[current?.window].orEmpty(),
            usage,
            current?.mode,
            bypassAllowed,
            onModel = {
                agentd.send("model", "model" to it)
                modelOpen = false
            },
            onEffort = { agentd.send("effort", "level" to it) },
            onMode = {
                agentd.send("mode", "mode" to it)
                modelOpen = false
            },
            onDismiss = { modelOpen = false },
        )
    }
    goKeyFor?.let { fields ->
        GoKeySheet(onSave = {
            agentd.send("go-key", "key" to it)
            agentd.send("new", *fields)
            goKeyFor = null
        }, onDismiss = { goKeyFor = null })
    }

    // Settings and New session cover Main and slide in from the right, as screens.
    val order = agentd.harness.collectAsState().value
    val shells by agentd.shells.collectAsState()
    AnimatedContent(
        screen,
        transitionSpec = {
            if (targetState != Screen.Main) {
                slideInHorizontally(tween(Motion.SCREEN, easing = LinearOutSlowInEasing)) { it } togetherWith
                    fadeOut(tween(Motion.SMALL))
            } else {
                fadeIn(tween(Motion.SMALL)) togetherWith
                    slideOutHorizontally(tween(Motion.SMALL, easing = FastOutLinearInEasing)) { it }
            }
        },
        label = "screen",
    ) { s ->
        when (s) {
            Screen.Main -> Box(Modifier.fillMaxSize())
            Screen.Settings -> SettingsScreen(
                agentd = agentd,
                startPage = settingsStart,
                launch,
                shells,
                order.mapNotNull { h -> models[h]?.let { h to it } }.toMap(),
                hidden,
                hiddenModels::toggle,
                local = agentd.local.collectAsState().value,
                onLocalInstall = { agentd.send("local-install", "model" to it) },
                pi = agentd.pi.collectAsState().value,
                onPiInstall = { agentd.send("pi-install") },
                onPiKey = { provider, key -> agentd.send("pi-key", "provider" to provider, "key" to key) },
                onOpenRouterKey = { agentd.send("openrouter-key", "key" to it) },
                localStats = agentd.localStats.collectAsState().value,
                onPollLocalStats = { agentd.send("local-stats") },
                onAbout = { screen = Screen.About },
                onServices = { screen = Screen.Services },
                onKeys = { screen = Screen.Keys },
                onGuides = { screen = Screen.Guides },
                inApp = inApp,
                onForget = onForget,
                onInApp = onInApp,
                onBack = { screen = Screen.Main },
            )
            Screen.Services -> ServicesScreen(appContext.let { (it as App).services }, onBack = { screen = Screen.Settings })
            Screen.About -> AboutScreen(onBack = { screen = Screen.Settings })
            Screen.Keys -> KeysScreen(launch.keys, onBack = { screen = Screen.Settings })
            Screen.Guides -> GuidesScreen(onBack = { screen = Screen.Settings })
            Screen.History -> HistoryScreen(agentd, onBack = { screen = Screen.Main }, onResumed = { screen = Screen.Main })
            Screen.Files -> {
                val t = filesTarget
                // A folder opens as a listing; a file opens in the viewer, with its folder behind it.
                FilesScreen(
                    agentd,
                    start = if (t == null) current?.path else if (t.dir) t.path else t.path.substringBeforeLast('/').ifEmpty { "/" },
                    openFile = t?.takeIf { !it.dir }?.path,
                    fromLink = t != null,
                    onBack = { filesTarget = null; screen = Screen.Main },
                )
            }
            Screen.NewSession -> NewSessionScreen(agentd, launch, hidden, onStart = { fields ->
                // The Go plan models need the Go key before the first session: all of opencodeGO, and the Go plan models of opencode.
                val f = fields.toMap()
                val needsKey = when (f["harness"]) {
                    "opencodeGO" -> models["opencodeGO"]?.ready == false
                    "opencode" -> models["opencode"]?.let { m -> !m.ready && m.list.firstOrNull { it.id == f["model"] }?.group == "Go plan" } == true
                    else -> false
                }
                if (needsKey) goKeyFor = fields
                else agentd.send("new", *fields)
                screen = Screen.Main
            }, onBack = { screen = Screen.Main })
        }
    }
}

/** The userland home folder. The top bar shows it as "~". */
private val HOME = Regex("^/data/data/[^/]+/files/home")

@Composable
private fun TopBar(
    title: String,
    harness: String?,
    busy: Boolean,
    connected: Boolean,
    terminal: Boolean,
    canChat: Boolean,
    usage: Usage?,
    onMenu: () -> Unit,
    onView: () -> Unit,
    onUsage: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onMenu) { Icon(Icons.Rounded.Menu, "Sessions", tint = MaterialTheme.colorScheme.onSurface) }
        val brand = harness?.let(::brandOfHarness)
        val accent = MaterialTheme.colorScheme.primary
        Spacer(Modifier.width(Space.xs))
        if (harness == null) {
            // The mark of the app shows only when no session is open: an open session needs the room for its own pill.
            Column(verticalArrangement = Arrangement.Center) {
                Row(
                    Modifier.clip(Corners.pill).background(accent).padding(start = 10.dp, end = Space.md, top = Space.xs, bottom = Space.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(painterResource(R.drawable.logo_head_cut), null, Modifier.height(24.dp), colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(MaterialTheme.colorScheme.onPrimary))
                    Spacer(Modifier.width(7.dp))
                    // The name of the mark, not the name of the build: the Dev app shows "MeowTTY Dev" in the drawer only.
                    Text("MeowTTY", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold, maxLines = 1, fontSize = TextSize.body)
                }
                if (!connected) Text("Not connected", color = MaterialTheme.colorScheme.error, maxLines = 1, fontSize = TextSize.caption, modifier = Modifier.padding(start = Space.md, top = Space.xxs))
            }
            Spacer(Modifier.weight(1f))
        } else {
            // The open session: a pill as wide as its text, with the icon of the agent, the project name and the state dot.
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                Row(
                    Modifier.clip(Corners.pill).background(MaterialTheme.colorScheme.surface).border(1.dp, accent.copy(alpha = 0.6f), Corners.pill).padding(start = Space.md, end = 14.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // An agent with no brand mark gets the terminal symbol.
                    if (hasBrandIcon(brand)) BrandIcon(brand!!, MaterialTheme.colorScheme.onSurface, 16.dp)
                    else Icon(Icons.Rounded.Terminal, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.width(Space.sm))
                    Text(title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = TextSize.body, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(10.dp))
                    StateDot(busy, connected)
                }
                if (!connected) Text("Not connected", color = MaterialTheme.colorScheme.error, maxLines = 1, fontSize = TextSize.caption, modifier = Modifier.padding(start = Space.md, top = Space.xxs))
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
        if (usage?.fiveHour != null || usage?.context != null) UsageRing(usage, onUsage)
    }
}

/**
 * The state of the session as a dot: green while the agent waits for you, the accent with a pulsing halo while it works,
 * red when agentd is not connected. The label says the same for screen readers.
 */
@Composable
private fun StateDot(busy: Boolean, connected: Boolean) {
    val c = when {
        !connected -> MaterialTheme.colorScheme.error
        busy -> MaterialTheme.colorScheme.primary
        else -> StateColor.ok
    }
    val color by androidx.compose.animation.animateColorAsState(c, tween(Motion.SMALL), label = "state")
    val pulse = busy && connected && !Motion.reduced()
    val halo = if (pulse) {
        val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "pulse")
        t.animateFloat(0f, 1f, androidx.compose.animation.core.infiniteRepeatable(tween(Motion.PULSE)), label = "halo").value
    } else 0f
    val label = when { !connected -> "Not connected"; busy -> "Working"; else -> "Ready" }
    Box(Modifier.size(16.dp).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        if (pulse) Box(Modifier.size(16.dp).scale(0.5f + 0.5f * halo).clip(CircleShape).background(color.copy(alpha = 0.5f * (1f - halo))))
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
    }
}

@Composable
internal fun Chip(label: String, selected: Boolean, brand: String? = null, onClick: () -> Unit) {
    val bg by androidx.compose.animation.animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        tween(Motion.SMALL), label = "chip",
    )
    val ink = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.clip(Corners.pill).background(bg).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = Space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hasBrandIcon(brand)) {
            BrandIcon(brand!!, ink, 15.dp, onAccent = selected)
            Spacer(Modifier.width(Space.sm))
        }
        Text(label, color = ink, fontSize = TextSize.small)
    }
}

/**
 * The keys a phone keyboard lacks, in two rows like a PC keyboard: Esc at the top left, the arrows as an inverted T.
 * No scrolling: every key is always in reach. Ctrl and Alt latch for the next typed key.
 */
@Composable
internal fun KeysRow(term: Term, keys: List<KeyDef>) {
    val ctrl by term.ctrl.collectAsState()
    val alt by term.alt.collectAsState()
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        keys.chunked(KEYS_PER_ROW).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                row.forEach { k ->
                    Key(k.label, latched = (k.latch == "ctrl" && ctrl) || (k.latch == "alt" && alt)) {
                        when (k.latch) {
                            "ctrl" -> term.ctrl.value = !ctrl
                            "alt" -> term.alt.value = !alt
                            else -> term.type(keyBytes(k.send))
                        }
                    }
                }
                // A short last line keeps the width of its keys.
                repeat(KEYS_PER_ROW - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** One key: a rounded cap that darkens while pressed. A latched key (Ctrl, Alt) takes the accent colour. */
@Composable
private fun RowScope.Key(label: String, latched: Boolean = false, onClick: () -> Unit) {
    val view = LocalView.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) 0.94f else 1f, tween(Motion.PRESS), label = "press")
    val cap = MaterialTheme.colorScheme.surfaceVariant
    Box(
        Modifier.weight(1f).height(42.dp).scale(s).clip(RoundedCornerShape(10.dp))
            .background(
                when {
                    latched -> MaterialTheme.colorScheme.primary
                    pressed -> cap.copy(alpha = 1f)
                    else -> cap.copy(alpha = 0.55f)
                },
            )
            .clickable(source, null) {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (latched) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            fontSize = TextSize.body,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
        )
    }
}

@Composable
internal fun Composer(
    draft: String,
    onDraft: (String) -> Unit,
    commands: List<Command>,
    attachments: MutableList<String>,
    agentd: Agentd? = null,
    busy: Boolean,
    enabled: Boolean,
    onUpload: (String, ByteArray) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onVoice: (() -> Unit)? = null,
    queued: List<Queued> = emptyList(),
    onUnqueue: (String) -> Unit = {},
    onTakeBack: (Queued) -> Unit = {},
) {
    val context = LocalView.current.context
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "file"
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@rememberLauncherForActivityResult
        onUpload(name, bytes)
    }
    Column(Modifier.fillMaxWidth().padding(Space.sm).alpha(if (enabled) 1f else 0.4f)) {
        AnimatedVisibility(draft.startsWith("/") && ' ' !in draft) {
            SlashHints(draft, commands, onDraft)
        }
        var preview by remember { mutableStateOf<String?>(null) }
        AnimatedVisibility(attachments.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                attachments.toList().forEach { path ->
                    val name = path.substringAfterLast('/')
                    Row(
                        Modifier.clip(Corners.pill).background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable(enabled = agentd != null) { preview = path }.padding(start = Space.md),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AttachmentMark(path)
                        Spacer(Modifier.width(Space.sm))
                        Text(name, color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.small, maxLines = 1)
                        IconButton({ attachments.remove(path) }, Modifier.size(36.dp)) {
                            Icon(Icons.Rounded.Close, "Remove $name", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        preview?.let { path -> agentd?.let { AttachmentPreview(it, path) { preview = null } } }
        // The messages that wait for the running turn. A tap takes one back to the chat box, as the Up key does in
        // Claude Code; the X drops it. Both take the message out of the queue of the window.
        AnimatedVisibility(queued.isNotEmpty()) {
            Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                queued.forEach { q ->
                    Row(
                        Modifier.fillMaxWidth().clip(Corners.medium).background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { onTakeBack(q) }.padding(start = Space.md),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Schedule, "Queued", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(Space.sm))
                        Text(q.text, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        IconButton({ onUnqueue(q.id) }, Modifier.size(36.dp)) {
                            Icon(Icons.Rounded.Close, "Remove from the queue", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(Corners.extraLarge).background(MaterialTheme.colorScheme.surface),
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
                textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.reading),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox = { inner ->
                    if (draft.isEmpty()) Text("Message", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.reading)
                    inner()
                },
            )
            if (onVoice != null) IconButton(onVoice, enabled = enabled) {
                Icon(Icons.Rounded.Mic, "Speak a message", tint = MaterialTheme.colorScheme.onSurface)
            }
            // A message sent while the agent works waits for the turn to end, as in Claude Code.
            // The square sits next to Send and stops the turn.
            IconButton(onSend, enabled = enabled && (draft.isNotBlank() || attachments.isNotEmpty())) {
                Icon(Icons.AutoMirrored.Rounded.Send, if (busy) "Queue the message" else "Send", tint = MaterialTheme.colorScheme.primary)
            }
            AnimatedVisibility(
                busy,
                enter = fadeIn(tween(Motion.SMALL)) + scaleIn(tween(Motion.SMALL), 0.6f),
                exit = fadeOut(tween(Motion.PRESS)) + scaleOut(tween(Motion.PRESS), 0.6f),
            ) {
                IconButton(onStop, enabled = enabled) {
                    Icon(Icons.Rounded.Stop, "Stop (Esc)", tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

/** The extensions that agentd shows as an image. Every other file is text or a name only. */
private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")

/** The icon of an attachment: a picture for an image, a sheet for every other file. */
@Composable
private fun AttachmentMark(path: String) {
    val image = path.substringAfterLast('.', "").lowercase() in IMAGE_EXT
    Icon(
        if (image) Icons.Rounded.Image else Icons.Rounded.Description,
        null,
        Modifier.size(16.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * An attachment of the chat box, full screen.
 * An image shows as a picture, a text file as its text, and any other file as its name and its size.
 */
@Composable
private fun AttachmentPreview(agentd: Agentd, path: String, onClose: () -> Unit) {
    val name = path.substringAfterLast('/')
    val ext = path.substringAfterLast('.', "").lowercase()
    val image = ext in IMAGE_EXT
    val file by agentd.file.collectAsState()
    // The text of this file only. A file that the Files screen read before must not show here.
    LaunchedEffect(path) {
        if (!image) {
            agentd.file.value = null
            agentd.send("cat", "path" to path)
        }
    }
    if (image) LaunchedEffect(path) { agentd.image(path) }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = Space.xs, top = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                IconButton(onClose) { Icon(Icons.Rounded.Close, "Close", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            val text = file?.takeUnless { image }
            when {
                image -> Box(Modifier.fillMaxSize().padding(Space.lg), contentAlignment = Alignment.Center) {
                    when (val pic = agentd.images[path] ?: Pic.Loading) {
                        Pic.Loading -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                        is Pic.Failed -> PreviewNote("Cannot show this image: ${pic.error}")
                        is Pic.Ready -> Image(pic.bitmap, name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    }
                }
                text == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                }
                text.binary -> PreviewNote("$name · ${sizeText(text.size)}. This file is not text, so the app shows its name only.")
                else -> LazyColumn(Modifier.fillMaxSize().padding(horizontal = Space.lg)) {
                    item {
                        Text(text.text, color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.small, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(vertical = Space.sm))
                    }
                    if (text.truncated) item {
                        Text("The rest of the file is not shown.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption, modifier = Modifier.padding(bottom = Space.xl))
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewNote(text: String) {
    Text(
        text,
        Modifier.padding(Space.xl),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = TextSize.body,
    )
}

@Composable
private fun EmptyState(
    connected: Boolean, showAgents: Boolean, onAgents: () -> Unit, showAccounts: Boolean, onAccounts: () -> Unit, onLater: () -> Unit, onNever: () -> Unit,
    recent: List<HistoryEntry>, onResume: (HistoryEntry) -> Unit, onHistory: () -> Unit, onNew: () -> Unit,
) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = maxHeight).verticalScroll(rememberScrollState()).padding(vertical = Space.lg),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
        ) {
        if (!connected) Text("Waiting for agentd…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Row(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
            OutlinedButton(onHistory) { Text("Open a session") }
            Button(onNew) { Text("New session") }
        }
        // Earlier chats: one tap continues one.
        AnimatedVisibility(connected && recent.isNotEmpty(), enter = fadeIn(tween(Motion.SCREEN)), exit = fadeOut(tween(Motion.SMALL))) {
            Column(Modifier.padding(top = 28.dp, start = Space.xl, end = Space.xl).fillMaxWidth()) {
                Text("Continue where you left off", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small, modifier = Modifier.padding(bottom = 6.dp, start = Space.xs))
                recent.forEach { e -> HistoryRow(e) { onResume(e) } }
            }
        }
        // First-run cards. A new app has no agent: one tap opens the list. Then the accounts card follows.
        AnimatedVisibility(showAgents, enter = fadeIn(tween(Motion.SCREEN)), exit = fadeOut(tween(Motion.SMALL))) {
            Column(
                Modifier.padding(top = Space.xxl, start = Space.xl, end = Space.xl).fillMaxWidth().clip(Corners.large)
                    .background(MaterialTheme.colorScheme.surface).padding(Space.lg),
            ) {
                Text("Choose your agents", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.title)
                Spacer(Modifier.height(Space.xs))
                Text(
                    "No agent is installed yet. Pick the ones you want: Claude Code, pi, OpenCode or Codex. You can add or remove them later in Settings.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small,
                )
                Spacer(Modifier.height(Space.sm))
                Button(onAgents) { Text("Choose agents") }
            }
        }
        // The tools for open source work are ready, and one tap connects the accounts.
        AnimatedVisibility(showAccounts, enter = fadeIn(tween(Motion.SCREEN)), exit = fadeOut(tween(Motion.SMALL))) {
            Column(
                Modifier.padding(top = Space.xxl, start = Space.xl, end = Space.xl).fillMaxWidth().clip(Corners.large)
                    .background(MaterialTheme.colorScheme.surface).padding(Space.lg),
            ) {
                Text("Connect GitHub and GitLab", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.title)
                Spacer(Modifier.height(Space.xs))
                Text(
                    "Then agents can clone, push and open pull requests for you. The gh and glab tools are ready in the Linux system. " +
                        "You can also connect later in Settings, GitHub and GitLab.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small,
                )
                Spacer(Modifier.height(Space.sm))
                Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
                    Button(onAccounts) { Text("Connect") }
                    TextButton(onLater) { Text("Not now") }
                    TextButton(onNever) { Text("Don't ask again") }
                }
            }
        }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionDrawer(
    sessions: List<Session>,
    selected: String?,
    onPick: (String) -> Unit,
    onNew: () -> Unit,
    onKill: (String) -> Unit,
    onHistory: () -> Unit,
    onFiles: () -> Unit,
    onSettings: () -> Unit,
    bubbles: Boolean,
    onBubble: (Session) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    // One group for each brand: Pi and Pi on this phone are one group. A waiting session comes first in its group.
    val order = listOf("claude", "codex", "opencode", "pi", "shell")
    // A search box shows from 5 sessions on. It matches the name and the project folder.
    var query by remember { mutableStateOf("") }
    val folded = remember { mutableStateMapOf<String, Boolean>() }
    val shown = remember(sessions, query) {
        if (query.isBlank()) sessions else sessions.filter { it.name.contains(query, true) || it.path.substringAfterLast('/').contains(query, true) }
    }
    val groups = remember(shown) {
        shown.groupBy { brandOfHarness(it.window) ?: it.window }
            .toSortedMap(compareBy { order.indexOf(it).let { i -> if (i < 0) order.size else i } })
            .mapValues { (_, l) -> l.sortedBy { it.prompt == null } }
    }
    ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.padding(start = Space.lg, end = Space.lg, top = 20.dp, bottom = Space.md)) {
            // The same filled pill as the top bar, a little bigger: the sessions screen carries the mark.
            Row(
                Modifier.clip(Corners.pill).background(cs.primary).padding(start = 14.dp, end = 18.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(painterResource(R.drawable.logo_head_cut), null, Modifier.height(32.dp), colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(MaterialTheme.colorScheme.onPrimary))
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.app_name), color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold, fontSize = TextSize.brand)
            }
            val working = sessions.count { it.busy && it.prompt == null }
            val waiting = sessions.count { it.prompt != null }
            Text(
                if (sessions.isEmpty()) "No sessions yet" else "${sessions.size} open" +
                    (if (waiting > 0) " · $waiting waiting for you" else "") + (if (working > 0) " · $working working" else ""),
                color = if (waiting > 0 || working > 0) cs.primary else cs.onSurfaceVariant, fontSize = TextSize.small,
                modifier = Modifier.padding(start = 14.dp, top = 6.dp),
            )
        }
        if (sessions.isEmpty()) {
            Column(Modifier.weight(1f).fillMaxWidth().padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text("Nothing running", color = cs.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.title)
                Text("Start a session with Claude Code, Codex, OpenCode, Pi or a shell.", color = cs.onSurfaceVariant, fontSize = TextSize.small, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(top = Space.xs))
            }
        } else Column(Modifier.weight(1f)) {
        if (sessions.size >= 5) OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = Space.md), singleLine = true, placeholder = { Text("Search sessions") },
            shape = Corners.large,
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Rounded.Close, "Clear the search") } },
            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                focusedContainerColor = cs.surface, unfocusedContainerColor = cs.surface, unfocusedBorderColor = Color.Transparent,
            ),
        )
        if (shown.isEmpty()) Text("No session matches.", Modifier.padding(Space.xl), color = cs.onSurfaceVariant)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = Space.sm)) {
            groups.forEach { (brand, list) ->
                val label = if (brand == "pi") "Pi" else harnessLabel(list.first().window)
                // A tap on the group name folds the group. A search shows every match.
                val open = query.isNotBlank() || folded[brand] != true
                item(key = "h-$brand") {
                    Row(
                        Modifier.fillMaxWidth().clickable { folded[brand] = open }.padding(start = 20.dp, end = 20.dp, top = Space.md, bottom = Space.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        brandOfHarness(list.first().window)?.let { BrandIcon(it, cs.onSurfaceVariant, 14.dp); Spacer(Modifier.width(Space.sm)) }
                        Text(label.uppercase(), color = cs.onSurfaceVariant, fontSize = TextSize.caption, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, modifier = Modifier.weight(1f))
                        // A folded group still shows that a session in it waits for you.
                        if (!open && list.any { it.prompt != null }) { StateDot(busy = true, connected = true); Spacer(Modifier.width(Space.sm)) }
                        Text("${list.size}", color = cs.onSurfaceVariant, fontSize = TextSize.caption)
                        val turn by animateFloatAsState(if (open) 0f else -90f, tween(Motion.SMALL), label = "fold")
                        Icon(Icons.Rounded.ExpandMore, if (open) "Fold $label" else "Unfold $label", Modifier.graphicsLayer { rotationZ = turn }, tint = cs.onSurfaceVariant)
                    }
                }
                if (open) items(list, key = { it.name }) { s ->
                  // A swipe to the left closes the session. The row slides away and a red "Close" shows under it.
                  val dismiss = androidx.compose.material3.rememberSwipeToDismissBoxState(confirmValueChange = {
                      if (it == androidx.compose.material3.SwipeToDismissBoxValue.EndToStart) { onKill(s.name); true } else false
                  })
                  androidx.compose.material3.SwipeToDismissBox(
                    state = dismiss, modifier = Modifier.animateItem(), enableDismissFromStartToEnd = false,
                    backgroundContent = {
                        Box(Modifier.fillMaxSize().padding(horizontal = Space.md, vertical = 3.dp).clip(Corners.large).background(cs.error.copy(alpha = 0.85f)), contentAlignment = Alignment.CenterEnd) {
                            Text("Close", Modifier.padding(end = 20.dp), color = cs.onError, fontWeight = FontWeight.Bold)
                        }
                    },
                  ) {
                    val on = s.name == selected
                    val shape = Corners.large
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Space.md, vertical = 3.dp).clip(shape)
                            .background(if (on) cs.surfaceVariant else cs.surface)
                            .border(1.dp, if (on) cs.primary else if (s.prompt != null) cs.primary.copy(alpha = 0.5f) else Color.Transparent, shape)
                            .clickable { onPick(s.name) }.padding(start = Space.md, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // The disc takes the grey of the row, not black: the marks sit on the same surface as the rest.
                        Box(Modifier.size(36.dp).clip(CircleShape).background(cs.surfaceVariant), contentAlignment = Alignment.Center) {
                            brandOfHarness(s.window)?.let { BrandIcon(it, cs.onSurface, 18.dp) }
                        }
                        Spacer(Modifier.width(Space.md))
                        Column(Modifier.weight(1f)) {
                            Text(s.name, color = cs.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            val folder = s.path.substringAfterLast('/')
                            Text(
                                (if (s.prompt != null) "Waiting for you" else if (s.busy) "Working" else "Idle") +
                                    (if (s.window == "local") " · on this phone" else "") + " · $folder",
                                color = if (s.prompt != null || s.busy) cs.primary else cs.onSurfaceVariant, fontSize = TextSize.caption,
                                fontWeight = if (s.prompt != null) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1,
                            )
                        }
                        StateDot(busy = s.busy || s.prompt != null, connected = true)
                        // A session pops out as its own bubble over any app. The mark is the picture-in-picture one,
                        // in the accent: a frame with a small filled frame in the corner.
                        if (bubbles) IconButton({ onBubble(s) }) {
                            Icon(Icons.Rounded.PictureInPicture, "Open ${s.name} as a bubble", tint = cs.primary)
                        }
                    }
                  }
                }
            }
        }
        }
        // The main action stays in reach at the bottom, above the small tools.
        Button(
            onNew, Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.sm).heightIn(min = 52.dp),
            shape = Corners.large, colors = ButtonDefaults.buttonColors(containerColor = cs.primary, contentColor = cs.onPrimary),
        ) {
            Icon(Icons.Rounded.Add, null)
            Spacer(Modifier.width(Space.sm))
            Text("New session", fontWeight = FontWeight.Bold)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.md).padding(bottom = Space.md), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            for ((icon, label, act) in listOf(
                Triple(Icons.Rounded.History, "History", onHistory), Triple(Icons.Rounded.Folder, "Files", onFiles),
                Triple(Icons.Rounded.Settings, "Settings", onSettings),
            )) {
                Column(
                    Modifier.weight(1f).heightIn(min = 56.dp).clip(Corners.large).background(cs.surface)
                        .clickable(onClick = act).padding(vertical = Space.sm),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Icon(icon, null, tint = cs.onSurface)
                    Text(label, color = cs.onSurfaceVariant, fontSize = TextSize.caption)
                }
            }
        }
    }
}

/** The user's GitHub repos from `gh repo list`. A tap clones the repo into ~/projects. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RepoSheet(agentd: Agentd, have: Set<String>, onDismiss: () -> Unit) {
    val repos by agentd.repos.collectAsState()
    var filter by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { agentd.send("repos") }
    ModalBottomSheet(onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = Space.lg).padding(bottom = Space.xl)) {
            Text("Clone from GitHub", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(Space.sm))
            OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(), label = { Text("Filter") }, singleLine = true)
            val list = repos
            if (list == null) {
                Text("Loading repos…", Modifier.padding(vertical = Space.xl), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(Modifier.heightIn(max = 420.dp).padding(top = Space.sm)) {
                    items(list.filter { it.name.contains(filter, ignoreCase = true) }, key = { it.name }) { r ->
                        val short = r.name.substringAfter('/')
                        val cloned = short in have
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = Space.xs).clip(Corners.large)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable(enabled = !cloned) {
                                    agentd.send("project-clone", "repo" to r.name)
                                    onDismiss()
                                }.padding(horizontal = Space.lg, vertical = Space.md),
                        ) {
                            Text(r.name, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                            Text(
                                listOfNotNull(
                                    if (r.private) "private" else "public",
                                    if (cloned) "in ~/projects already" else null,
                                    r.description.ifBlank { null },
                                ).joinToString(" · "),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = TextSize.caption,
                                maxLines = 2,
                            )
                        }
                    }
                }
            }
        }
    }
}
