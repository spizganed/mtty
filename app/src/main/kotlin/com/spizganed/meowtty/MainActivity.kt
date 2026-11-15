package com.spizganed.meowtty

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.provider.OpenableColumns
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.SolidColor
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Access to the local network: Android 17 asks the user for it ("Nearby devices"). */
internal const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

/** Shared motion. Press 100 ms, small change 180 ms, screen change 250 ms. Settle: about 0.5 s with a small overshoot. */
/** A pressed button shrinks to this size. */
internal const val PRESS_SCALE = 0.88f
/** A stop that gets no answer: the Stop button works again after this time. */
private const val STOP_RETRY_MS = 5000L

internal object Motion {
    const val PRESS = 100
    const val SMALL = 180
    const val SCREEN = 250
    const val FADE_IN = 220 // a new character of a streaming reply
    const val PULSE = 1200 // one turn of the working ring
    const val VIEW = 420 // the switch between the chat and the terminal
    const val PAGE = 380 // a screen in or out (a push)
    /** True when the system animations are off. The streaming text does not fade. */
    @Composable
    fun reduced(): Boolean {
        val r = androidx.compose.ui.platform.LocalContext.current.contentResolver
        return android.provider.Settings.Global.getFloat(r, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    /** A new bubble: a spring with a small overshoot. */
    fun <T> pop() = spring<T>(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow)
    fun <T> settle() = spring<T>(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow)

    /**
     * A screen in or out: a push. [forward]: the new screen slides in from the right edge, opaque, over the old one,
     * which moves a quarter to the left and dims. Back does the reverse. One smooth curve for both, so nothing jumps.
     */
    fun page(forward: Boolean): androidx.compose.animation.ContentTransform {
        val ease = androidx.compose.animation.core.FastOutSlowInEasing
        val enter = slideInHorizontally(tween(PAGE, easing = ease)) { w -> if (forward) w else -w / 4 }
        val exit = slideOutHorizontally(tween(PAGE, easing = ease)) { w -> if (forward) -w / 4 else w } +
            fadeOut(tween(PAGE, easing = ease), targetAlpha = if (forward) 0.4f else 1f)
        return (enter togetherWith exit).apply { targetContentZIndex = if (forward) 1f else -1f }
    }
}


/** The state of a back gesture: [progress] 0 to 1 while the finger moves, the edge it came from, and the screen it started on. */
internal class BackPreview {
    val progress = androidx.compose.animation.core.Animatable(0f)
    var fromLeft by mutableStateOf(true)
    var from by mutableStateOf<Any?>(null)
}

/**
 * Predictive back (Material 3): while the back gesture runs, the screen [current] shrinks to 90 %, moves toward the far
 * side and gets round corners. A lift that finishes the gesture runs [onBack], and the page transition takes over; a
 * cancel brings the screen back. Put [backPreview] on the content of the screen.
 */
@Composable
internal fun rememberBackPreview(enabled: Boolean, current: Any?, onBack: () -> Unit): BackPreview {
    val b = remember { BackPreview() }
    val scope = rememberCoroutineScope()
    val back by androidx.compose.runtime.rememberUpdatedState(onBack)
    val now by androidx.compose.runtime.rememberUpdatedState(current)
    androidx.activity.compose.PredictiveBackHandler(enabled) { events ->
        try {
            b.from = now
            events.collect { e ->
                b.fromLeft = e.swipeEdge == androidx.activity.BackEventCompat.EDGE_LEFT
                b.progress.snapTo(e.progress)
            }
            back()
            scope.launch { b.progress.animateTo(0f, tween(Motion.PAGE)) }
        } catch (c: kotlinx.coroutines.CancellationException) {
            scope.launch { b.progress.animateTo(0f, tween(Motion.SMALL)) }
            throw c
        }
    }
    return b
}

/** The look of a back gesture on the screen [screen]: only the screen that the gesture started on moves. */
internal fun Modifier.backPreview(b: BackPreview, screen: Any?): Modifier = if (screen != b.from) this else graphicsLayer {
    val p = b.progress.value
    scaleX = 1f - BACK_SHRINK * p
    scaleY = scaleX
    translationX = (if (b.fromLeft) 1f else -1f) * size.width * BACK_SHIFT * p
    shape = Corners.extraLarge
    clip = p > 0f
}

/** Predictive back: the screen shrinks by 10 % and moves 8 % of its width (Material 3 values). */
private const val BACK_SHRINK = 0.1f
private const val BACK_SHIFT = 0.08f


class MainActivity : ComponentActivity() {
    private val app get() = application as App
    private val meowttyd get() = app.meowttyd

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        fastestDisplayMode()
        val prefs = getSharedPreferences("meowtty", MODE_PRIVATE)
        val term = Term(this, meowttyd)
        val hidden = HiddenModels(prefs)
        val launch = LaunchPrefs(prefs)
        openFrom(intent)
        setContent {
            MeowTheme { NoTestKeyboard { androidx.compose.runtime.CompositionLocalProvider(LocalSwitchMemory provides app.mainWindow.switch) {
                val installed by app.userland.installed.collectAsState()
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    when {
                        installed != null -> {
                            val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
                            LaunchedEffect(Unit) {
                                if (!LinkService.running) startForegroundService(Intent(this@MainActivity, LinkService::class.java))
                                app.userland.startMeowttyd()?.let { meowttyd.open(it) }
                                if (prefs.getBoolean("ts", false)) {
                                    // SSH follows its own start choice. tailscaled needs a moment before it takes the setting.
                                    val ssh = prefs.getBoolean("ts.ssh", false)
                                    launch(kotlinx.coroutines.Dispatchers.IO) {
                                        for (i in 0 until 10) { if (app.userland.tailscaleStatus() != null) break; kotlinx.coroutines.delay(1500) }
                                        app.userland.tailscaleSsh(ssh)
                                    }
                                }
                                // Syncthing is a service now: the Services screen starts the entries that ask for it.
                                // Android 17 blocks the local network (the router, a PC, a NAS, ADB on Wi-Fi) for every
                                // program of the app until the user allows it. The internet works without it.
                                val wanted = listOfNotNull(
                                    Manifest.permission.POST_NOTIFICATIONS,
                                    LOCAL_NETWORK.takeIf { Build.VERSION.SDK_INT >= 37 },
                                ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
                                if (wanted.isNotEmpty()) ask.launch(wanted.toTypedArray())
                            }
                            Main(meowttyd, term, hidden, launch, app.mainWindow, wantServices = wantServices, servicesOpened = { wantServices = false })
                        }
                        else -> SetupScreen(
                            app.userland,
                            onInstall = { d, modules -> app.install(d, modules) },
                        )
                    }
                }
            } } }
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
        intent?.getStringExtra(Notify.EXTRA_SESSION)?.let { meowttyd.attach(it) }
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
            getSharedPreferences("meowtty", MODE_PRIVATE).getBoolean(Notify.BUBBLES, Notify.BUBBLES_DEFAULT)
        ) Notify.showBackgroundBubbles(this, meowttyd.sessions.value)
    }

    override fun onPause() {
        app.foreground = false
        super.onPause()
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
        // The picture is 684 x 580: the width follows the height.
        Modifier.height(height.dp).aspectRatio(684f / 580f),
        colorFilter = ColorFilter.tint(tint),
    )
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Main(
    meowttyd: Meowttyd, term: Term, hiddenModels: HiddenModels, launch: LaunchPrefs, window: SessionWindow,
    wantServices: Boolean = false, servicesOpened: () -> Unit = {},
) {
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val connected by meowttyd.connected.collectAsState()
    val sessions by meowttyd.sessions.collectAsState()
    val current by meowttyd.current.collectAsState()
    val wanted by meowttyd.wanted.collectAsState()
    val chat by meowttyd.chat.collectAsState()
    val chatAvailable by meowttyd.chatAvailable.collectAsState()
    val usage by meowttyd.usage.collectAsState()
    var terminalWanted by remember { mutableStateOf(false) }
    var usageOpen by remember { mutableStateOf(false) }
    val models by meowttyd.models.collectAsState()
    var modelOpen by remember { mutableStateOf(false) }
    /** The new session that waits for the OpenCode Go key: the Go plan models of OpenCode need it before the first window. */
    val bypassAllowed by launch.bypass.collectAsState()
    var goKeyFor by remember { mutableStateOf<Array<Pair<String, Any?>>?>(null) }
    val linkColor = MaterialTheme.colorScheme.primary.toArgb()
    LaunchedEffect(linkColor) { term.view.linkColor = linkColor; term.view.cursorColor = linkColor; term.view.invalidate() }
    // The terminal font. A font that is not downloaded yet leaves the system font in place.
    LaunchedEffect(Fonts.picked, Fonts.loading.size) {
        val faces = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Fonts.faces(appContext, Fonts.picked) }
            ?: Fonts.faces(appContext, TermFont.System)!!
        term.view.setFaces(faces.regular, faces.bold)
    }
    // After the first install: New chat, once. Claude is the default agent there.
    val screenPrefs = remember { appContext.getSharedPreferences("meowtty", android.content.Context.MODE_PRIVATE) }
    // The style of the app (Settings, Appearance): Classic opens on the session screen; Glass opens on its own Chats screen.
    var glassStyle by remember { mutableStateOf(screenPrefs.getString("app_style", APP_STYLE_DEFAULT) == "glass") }
    val home = if (glassStyle) Screen.Glass else Screen.Main
    // Glass: the page of the tab bar. It lives here, so it stays while a shared screen (About, Servers) covers Glass.
    var glassTab by remember { mutableStateOf(0) }
    var glassChat by remember { mutableStateOf<String?>(null) }
    // Glass has Settings as a tab: the screens under Settings go back to Glass.
    val settingsHome = if (glassStyle) Screen.Glass else Screen.Settings
    var screen by remember {
        val first = screenPrefs.getBoolean("openNewChat", false)
        if (first) screenPrefs.edit().putBoolean("openNewChat", false).apply()
        mutableStateOf(if (first) Screen.NewSession else if (glassStyle) Screen.Glass else Screen.Main)
    }
    // Android ended the app for memory: say so once. The agents' chats are saved; the user starts them again.
    var killedNotice by remember { mutableStateOf(LowMemory.consume(appContext)) }
    if (killedNotice) AlertDialog(
        onDismissRequest = { killedNotice = false },
        title = { Text("Android stopped MeowTTY") },
        text = { Text("The phone ran low on memory and ended the app. Your chats are saved. Open a chat from History to go on. Close other apps to avoid this.") },
        confirmButton = { androidx.compose.material3.TextButton({ killedNotice = false }) { Text("OK") } },
    )
    var desktopOpen by remember { mutableStateOf(false) }
    // The place in the Settings list: it stays while About or another screen covers Settings.
    val settingsScroll = androidx.compose.runtime.saveable.rememberSaveable(saver = androidx.compose.foundation.ScrollState.Saver) { androidx.compose.foundation.ScrollState(0) }
    var filesTarget by remember { mutableStateOf<Event.Opened?>(null) } // a path that an agent named: Files opens it
    var settingsStart by remember { mutableStateOf<String?>(null) } // The Settings page to open first: "accounts", "agents" or none
    val agentList by meowttyd.agentSetup.agents.collectAsState()
    val recentChats by meowttyd.history.collectAsState().let { s -> androidx.compose.runtime.derivedStateOf { s.value.orEmpty() } }
    val accounts by meowttyd.accountSetup.accounts.collectAsState()
    LaunchedEffect(connected) { if (connected) { meowttyd.accountSetup.refresh(); meowttyd.agentSetup.refreshAgents(); meowttyd.send("history") } }
    // The screens slide over Main. While one covers Main fully, the terminal under it stops drawing.
    val screens = androidx.compose.animation.core.updateTransition(screen, label = "screen")
    val covered = screens.currentState != Screen.Main && screens.targetState != Screen.Main
    // A screen over Main takes the keyboard away from the terminal; so does a session change (a shell that exits).
    LaunchedEffect(screen) { if (screen != Screen.Main) term.hideKeyboard() }
    LaunchedEffect(wanted) { term.hideKeyboard() }
    // The services notification opens this screen.
    LaunchedEffect(wantServices) { if (wantServices) { screen = Screen.Services; servicesOpened() } }
    val hidden by hiddenModels.map.collectAsState()
    val commands by meowttyd.commands.collectAsState()
    // A window with no transcript (the shell) has only the terminal.
    // A chat-only (headless) window has no terminal screen: the chat is all of it.
    val terminal = (terminalWanted && current?.headless != true) || !chatAvailable
    val drawer = rememberDrawerState(DrawerValue.Closed)
    // The drawer covers the message field: the keyboard goes, so it does not hide the buttons at the foot of the drawer.
    val focus = LocalFocusManager.current
    // The terminal is an Android view: Compose focus does not reach it, so it gives up the keyboard itself.
    LaunchedEffect(drawer.targetValue) { if (drawer.targetValue == DrawerValue.Open) { focus.clearFocus(); term.hideKeyboard() } }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var filesTab by remember { mutableStateOf(0) } // the Storage screen opens on Files, or on Overview from Settings

    // First connect: open the first session, or ask for a new one.
    LaunchedEffect(wanted) { wanted?.let { launch.saveSession(it) } }
    // The session in front ended (the X button, or the agent exited): show another one, or the empty screen.
    val sessionsKnown by meowttyd.sessionsKnown.collectAsState()
    // The drafts and scroll places of the sessions of this window; the state of a session that ended goes.
    SessionInputEffects(meowttyd, window)
    LaunchedEffect(sessions, sessionsKnown) { if (sessionsKnown) window.retain(sessions.map { it.name }.toSet() + listOfNotNull(meowttyd.wanted.value)) }
    LaunchedEffect(sessions, wanted, sessionsKnown) {
        if (!sessionsKnown || wanted == null || sessions.any { it.name == wanted }) return@LaunchedEffect
        // A new session reaches the list a moment after it starts: look again before it counts as gone.
        kotlinx.coroutines.delay(1500)
        val now = meowttyd.sessions.value
        if (meowttyd.wanted.value == wanted && now.none { it.name == wanted }) {
            // attach() drops the chat and usage of the ended session, as on every other switch.
            val next = now.firstOrNull()?.name
            if (next != null) meowttyd.attach(next) else meowttyd.wanted.value = null
        }
    }
    LaunchedEffect(sessions, connected) {
        if (connected && wanted == null && sessions.isNotEmpty()) meowttyd.attach((sessions.firstOrNull { it.name == launch.lastSession } ?: sessions.first()).name)
    }
    // Show the wanted session. A reconnect attaches it again.
    LaunchedEffect(wanted, connected) {
        val name = wanted
        if (connected && name != null) term.show(name)
    }
    // The Go plan models of OpenCode need the key before the first window. The model list loads once.
    LaunchedEffect(connected) { if (connected) meowttyd.send("models", "harness" to "opencode") }
    LaunchedEffect(current?.window, connected) {
        val w = current?.window
        if (connected && w != null && w !in models) meowttyd.send("models", "harness" to w)
    }
    LaunchedEffect(Unit) {
        meowttyd.events.collect { e ->
            when (e) {
                is Event.Failed -> snackbar.showSnackbar(e.error)
                is Event.Trashed -> snackbar.showSnackbar("${e.name} moved to trash")
                is Event.Cloned -> snackbar.showSnackbar("${e.name} cloned")
                is Event.Reported -> snackbar.showSnackbar("Report saved: ${e.path}")
                is Event.Opened -> { filesTarget = e; screen = Screen.Files }
                is Event.Alert -> {} // App posts the notification
                is Event.Uploaded -> {} // The session pane makes the chip
            }
        }
    }

    // The menu button opens the drawer. No edge drag: it fights the terminal swipe.
    ModalNavigationDrawer(
        drawerState = drawer,
        // Settings and New session cover this screen: TalkBack must not read the chat under them.
        modifier = if (screen != Screen.Main) Modifier.clearAndSetSemantics { } else Modifier,
        gesturesEnabled = drawer.isOpen,
        // A strong dim: on a black ground the default scrim does not part the menu from the terminal behind it.
        scrimColor = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.7f),
        drawerContent = {
            SessionDrawer(sessions, wanted, recent = recentChats.take(6), onResume = { e ->
                meowttyd.send("new", "cwd" to e.cwd, "harness" to e.harness, "resume" to e.id, *(if (launch.headlessFor(e.harness)) arrayOf("headless" to true) else emptyArray()))
                scope.launch { drawer.close() }
            }, onPick = {
                meowttyd.attach(it)
                scope.launch { drawer.close() }
            }, onNew = {
                // A screen slides in over the drawer: the drawer goes at once, so two animations do not run together.
                screen = Screen.NewSession
                scope.launch { drawer.snapTo(DrawerValue.Closed) }
            }, onShell = {
                // A shell is not an agent: one tap starts it in the home folder of the Linux system (no cwd). `cd` goes on from there.
                meowttyd.send("new", "harness" to "shell", *launch.fields())
                scope.launch { drawer.close() }
            }, onKill = { meowttyd.kill(it) }, shortcuts = launch.shortcuts, onShortcut = { sc ->
                // The drawer stays open under the screen: Back comes back to it.
                if (sc == Shortcut.Desktop && (appContext as App).userland.desktopReady()) { desktopOpen = true; return@SessionDrawer }
                if (sc.screen == Screen.Settings) {
                    meowttyd.send("shells")
                    meowttyd.harness.value.forEach { h -> meowttyd.send("models", "harness" to h) }
                }
                filesTarget = null
                if (sc == Shortcut.Storage) filesTab = 1
                settingsStart = sc.page
                screen = sc.screen
            }, onEditShortcuts = {
                settingsStart = "Shortcuts"
                screen = Screen.Settings
                scope.launch { drawer.snapTo(DrawerValue.Closed) }
            }, onSettings = {
                // The drawer stays open under the screen: Back comes back to it.
                meowttyd.send("shells")
                meowttyd.harness.value.forEach { h -> meowttyd.send("models", "harness" to h) }
                filesTarget = null
                settingsStart = null
                screen = Screen.Settings
            })
        },
    ) {
        // The usage of a closed session stays in meowttyd's last message: show it only while a session is open.
        val usage = usage.takeIf { current != null && wanted != null }
        // The terminal takes the end size of the keyboard at once: one resize, not one each frame of the keyboard
        // slide, so the program redraws once. The chat follows the keyboard frame by frame.
        val terminalShown = terminal && wanted != null
        // Glass opens this screen for the terminal of a chat or a shell: it gets the Glass colors, and Back returns to Glass.
        GlassTheme(glassStyle, keepAccent = true) {
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
                .then(if (terminalShown) Modifier.windowInsetsPadding(WindowInsets.imeAnimationTarget) else Modifier.imePadding()),
        ) {
            TopBar(
                title = current?.path?.let { p -> if (p.trimEnd('/').isEmpty()) "Linux system" else p.trimEnd('/').substringAfterLast('/') } ?: "MeowTTY",
                path = current?.path,
                harness = current?.window,
                busy = current?.busy == true,
                connected = connected,
                terminal = terminal,
                canChat = chatAvailable && wanted != null && current?.headless != true,
                usage = usage,
                headless = current?.headless == true,
                onMenu = if (glassStyle) null else ({ scope.launch { drawer.open() } }),
                onView = { if (glassStyle) screen = Screen.Glass else terminalWanted = !terminalWanted },
                onTerminal = { meowttyd.send("interface", "session" to current?.name, "to" to "terminal"); terminalWanted = false },
                onUsage = { usageOpen = true },
                // The session menu of the title: Close ends the agent. Glass returns to its screens; the chat stays in History.
                onClose = { current?.name?.let(meowttyd::kill); if (glassStyle) screen = Screen.Glass },
                onSearch = if (terminalShown) ({ term.finding.value = true }) else null,
                session = current,
                sessions = sessions,
                // Glass: a tab shows that session here. An agent tab also becomes the chat that Back and Show chat open.
                // A chat-only session has no terminal: its tab goes to its Glass chat.
                // A terminal to a terminal slides as a chat switch does (SwitchMemory.shot); the tab order gives the side.
                onTab = { s ->
                    if (!s.headless && terminalShown && s.name != current?.name) window.switch.startTermSwitch(term.view, sessions.indexOf(s) > sessions.indexOfFirst { it.name == current?.name })
                    if (s.window != "shell") glassChat = s.name; meowttyd.attach(s.name); if (s.headless) screen = Screen.Glass
                },
            )
            SessionPane(
                meowttyd, term, launch, current, wanted, connected, terminal, usage, chat, snackbar, wanted?.let(window::of),
                covered = covered,
                onModel = { modelOpen = true },
                onAccounts = { settingsStart = "opencode"; screen = Screen.Settings },
                onTerminal = { terminalWanted = true },
                empty = {
                    EmptyState(
                        connected,
                        showAgents = connected && agentList.isNotEmpty() && agentList.none { it.installed },
                        onAgents = { settingsStart = "agents"; screen = Screen.Settings },
                        recent = recentChats.take(3),
                        onResume = { e -> meowttyd.send("new", "cwd" to e.cwd, "harness" to e.harness, "resume" to e.id, *(if (launch.headlessFor(e.harness)) arrayOf("headless" to true) else emptyArray())) },
                        onHistory = { screen = Screen.History },
                        onShell = { meowttyd.send("new", "harness" to "shell", *launch.fields()) },
                    ) { screen = Screen.NewSession }
                },
            )
        }
        }
    }

    if (usageOpen && wanted != null) UsageScreen(usage, current?.title?.ifBlank { null } ?: current?.name ?: "", meowttyd.localAi.stats.collectAsState().value) { usageOpen = false }
    run {
        // The list can be old: a harness that was installed or signed in since the start adds its models now.
        LaunchedEffect(modelOpen, current?.window) {
            if (modelOpen) current?.window?.let { meowttyd.send("models", "harness" to it) }
        }
        if (modelOpen) ModelSheet(
            current?.window,
            models[current?.window],
            hidden[current?.window].orEmpty(),
            usage,
            current?.mode,
            bypassAllowed,
            onModel = {
                meowttyd.send("model", "model" to it)
                modelOpen = false
            },
            onEffort = { meowttyd.send("effort", "level" to it) },
            onMode = {
                meowttyd.send("mode", "mode" to it)
                modelOpen = false
            },
            onDismiss = { modelOpen = false },
        )
    }
    goKeyFor?.let { fields ->
        GoKeySheet(onSave = {
            meowttyd.send("go-key", "key" to it)
            meowttyd.send("new", *fields)
            goKeyFor = null
        }, onDismiss = { goKeyFor = null })
    }

    // After the drawer, so Back closes the screen first, not the drawer under it.
    val screenBack = rememberBackPreview(screen != home, screen) { screen = if (screen == Screen.About || screen == Screen.Keys || screen == Screen.Guides || screen == Screen.Services) settingsHome else home }
    // Glass: the Classic session screen (opened from a Glass chat) goes back to Glass.
    androidx.activity.compose.BackHandler(enabled = glassStyle && screen == Screen.Main) { screen = Screen.Glass }
    if (desktopOpen) DesktopLaunch { desktopOpen = false }
    AccessReminder { settingsStart = "Guide"; screen = Screen.Settings }
    // Settings and New session cover Main and slide in from the right, as screens.
    val order = meowttyd.harness.collectAsState().value
    val shells by meowttyd.shells.collectAsState()
    // One Settings for both styles. Glass shows it as its Settings tab, Classic as a screen.
    val settingsScreen: @Composable ((Boolean) -> Unit) -> Unit = { onDepth ->
        SettingsScreen(
            meowttyd = meowttyd,
            startPage = settingsStart,
            launch,
            shells,
            order.mapNotNull { h -> models[h]?.let { h to it } }.toMap(),
            hidden,
            hiddenModels::toggle,
            local = meowttyd.localAi.models.collectAsState().value,
            onLocalInstall = { meowttyd.localAi.install(it) },
            pi = meowttyd.localAi.pi.collectAsState().value,
            onPiInstall = { meowttyd.localAi.installPi() },
            onPiKey = { provider, key -> meowttyd.localAi.setPiKey(provider, key) },
            onOpenRouterKey = { meowttyd.localAi.setOpenRouterKey(it) },
            localStats = meowttyd.localAi.stats.collectAsState().value,
            onPollLocalStats = { meowttyd.localAi.pollStats() },
            onAbout = { screen = Screen.About },
            onServices = { screen = Screen.Services },
            onStorage = { filesTarget = null; filesTab = 1; screen = Screen.Files },
            onStyle = { st ->
                screenPrefs.edit().putString("app_style", st).apply()
                // A new style opens on its own Settings, at Appearance, so the switch stays in view.
                val toGlass = st == "glass"
                if (toGlass != glassStyle) {
                    glassStyle = toGlass
                    settingsStart = "Appearance"
                    if (toGlass) glassTab = GLASS_SETTINGS_TAB
                    screen = if (toGlass) Screen.Glass else Screen.Settings
                }
            },
            onKeys = { screen = Screen.Keys },
            onGuides = { screen = Screen.Guides },
            onBack = { screen = home },
            listScroll = settingsScroll,
            onDepth = onDepth,
            onStartUsed = { if (glassStyle) settingsStart = null },
        )
    }
    val reducedMotion = Motion.reduced()
    // The tapped switch button, while the change between a Glass chat and its terminal runs. Reduce Motion keeps the fade.
    val switchOrigin = window.switch.tapped.takeIf { glassStyle && !reducedMotion && setOf(screens.currentState, screens.targetState) == setOf(Screen.Glass, Screen.Main) }
    LaunchedEffect(screens.currentState, screens.targetState) { if (screens.currentState == screens.targetState) window.switch.tapped = null }
    screens.AnimatedContent(
        // Between two screens the ground is opaque: the push fades the old screen, and the session must not show through.
        if (covered) Modifier.background(MaterialTheme.colorScheme.background) else Modifier,
        transitionSpec = {
            val fwd = targetState.depth > initialState.depth
            // A chat to its terminal and back: the Glass screen opens a hole from the tapped button (switchReveal), no slide.
            if (switchOrigin != null) (androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None)
                .apply { targetContentZIndex = if (targetState == Screen.Glass) 1f else -1f }
            else if (glassStyle) GlassMotion.push(fwd, reducedMotion) else Motion.page(fwd)
        },
    ) { s ->
        GlassTheme(glassStyle && s != Screen.Main) {
        // The hole grows while the Glass screen leaves for the terminal, and shrinks while it comes back. It extends the
        // screen change: the leaving screen stays until the hole is full.
        val reveal = if (s == Screen.Glass && switchOrigin != null) {
            val hole = transition.animateFloat({ GlassMotion.reveal() }, label = "reveal") { if (it == androidx.compose.animation.EnterExitState.Visible) 0f else 1f }
            Modifier.switchReveal(switchOrigin, window.switch) { hole.value }
        } else Modifier
        // A screen takes every touch: a tap on an empty part must not reach the terminal under it.
        Box(if (s == Screen.Main) Modifier else Modifier.fillMaxSize().then(reveal).backPreview(screenBack, s).blockTouches()) {
        when (s) {
            Screen.Main -> Box(Modifier.fillMaxSize())
            Screen.Glass -> GlassShell(
                meowttyd, launch, glassTab, onTab = { glassTab = it }, chat = glassChat, onChat = { glassChat = it },
                onClassic = { name ->
                    // A chat-only window has no terminal: it switches to one, as the terminal button of Classic does.
                    // During a turn meowttyd refuses the switch and says why: the Glass chat stays. Was: the app opened
                    // the Classic chat of the chat-only window, and the two chat views jumped and showed a message twice.
                    val s = sessions.firstOrNull { it.name == name }
                    if (s?.headless == true) meowttyd.send("interface", "session" to name, "to" to "terminal")
                    if (s?.headless == true && s.busy) return@GlassShell
                    meowttyd.attach(name); terminalWanted = true; screen = Screen.Main
                },
                onDesktop = { settingsStart = "Desktop"; glassTab = GLASS_SETTINGS_TAB },
                window = window, snackbar = snackbar,
                storage = { active, back -> FilesScreen(meowttyd, start = null, active = active, onBack = back) },
            ) { onDepth -> settingsScreen(onDepth) }
            Screen.Settings -> settingsScreen {}
            Screen.Services -> ServicesScreen(appContext.let { (it as App).services }, onBack = { screen = settingsHome })
            Screen.About -> AboutScreen(onBack = { screen = settingsHome })
            Screen.Keys -> KeysScreen(launch.keys, onBack = { screen = settingsHome })
            Screen.Guides -> GuidesScreen(onBack = { screen = settingsHome })
            Screen.History -> HistoryScreen(meowttyd, launch, onBack = { screen = home }, onResumed = { screen = home })
            Screen.Files -> {
                val t = filesTarget
                // A folder opens as a listing; a file opens in the viewer, with its folder behind it.
                FilesScreen(
                    meowttyd,
                    start = if (t == null) current?.path else if (t.dir) t.path else t.path.substringBeforeLast('/').ifEmpty { "/" },
                    openFile = t?.takeIf { !it.dir }?.path,
                    fromLink = t != null,
                    startTab = filesTab,
                    onBack = { filesTarget = null; filesTab = 0; screen = home },
                )
            }
            Screen.NewSession -> NewSessionScreen(meowttyd, launch, hidden, sessions.map { it.path }.toSet(), onStart = { fields ->
                // The Go plan models of opencode need the Go key before the first session.
                val f = fields.toMap()
                if (needsGoKey(f["harness"], f["model"], models)) goKeyFor = fields
                else meowttyd.send("new", *fields)
                screen = home
            }, onBack = { screen = home })
        }
        }
        }
    }
}

/** Takes every touch, so a screen over Main does not pass a tap through to the terminal under it. */
internal fun Modifier.blockTouches() = pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }

/** The userland home folder. The top bar shows it as "~". */
private val HOME = Regex("^/data/data/[^/]+/files/home")

@Composable
private fun TopBar(
    title: String,
    path: String?,
    harness: String?,
    busy: Boolean,
    connected: Boolean,
    terminal: Boolean,
    canChat: Boolean,
    usage: Usage?,
    headless: Boolean,
    onMenu: (() -> Unit)?,
    onView: () -> Unit,
    onTerminal: () -> Unit,
    onUsage: () -> Unit,
    onClose: () -> Unit,
    onSearch: (() -> Unit)? = null,
    session: Session? = null,
    sessions: List<Session> = emptyList(),
    onTab: (Session) -> Unit = {},
) {
    if (LocalGlassStyle.current) { GlassTerminalBar(session, sessions, connected, canChat, usage, headless, onView, onTerminal, onUsage, onClose, onSearch, onTab); return }
    val cs = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(56.dp).hairline().padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        // Glass has no drawer: Back returns to the Glass screens.
        if (onMenu != null) { IconButton(onMenu) { Icon(Icons.Rounded.Menu, "Sessions", tint = cs.onSurface) }; Spacer(Modifier.width(Space.xs)) }
        else Spacer(Modifier.width(Space.md))
        // No pill: with no session the bar is empty; with a session it names the agent, the folder and its path.
        AnimatedContent(
            harness?.let { title to it },
            Modifier.weight(1f),
            transitionSpec = { (fadeIn(tween(Motion.SCREEN)) + slideInVertically(tween(Motion.SCREEN)) { it / 3 }) togetherWith fadeOut(tween(Motion.SMALL)) },
            label = "session-title",
        ) { open ->
            if (open == null) {
                if (!connected) Text("Not connected", color = cs.error, maxLines = 1, fontSize = TextSize.small)
                else Spacer(Modifier.fillMaxWidth())
            } else Row(Modifier.sessionMenu("Session options") { menu = true }, verticalAlignment = Alignment.CenterVertically) {
                SessionMenu(menu, { menu = false }, "Close session", onClose, onSearch)
                val brand = brandOfHarness(open.second)
                // An agent with no brand mark gets the terminal symbol. The ring around it shows the state.
                // No spinner on the mark: the working row below the chat shows that the agent works.
                StateRing(false, waiting = false, connected = connected, size = 36.dp) {
                    if (hasBrandIcon(brand)) BrandIcon(brand!!, cs.onSurface, 22.dp)
                    else Icon(Icons.Rounded.Terminal, null, Modifier.size(22.dp), tint = cs.primary)
                }
                Spacer(Modifier.width(Space.sm))
                Column(Modifier.weight(1f, fill = false)) {
                    // The chevron shows that the title opens the session menu.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(open.first, Modifier.weight(1f, fill = false), color = cs.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = TextSize.title)
                        Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                    }
                    // As in Glass: the model, then the folder.
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            if (!connected) "Not connected" else listOfNotNull(usage?.model ?: agentLabel(open.second), shortPath(path)).joinToString(" · "),
                            Modifier.weight(1f, fill = false),
                            color = if (connected) cs.onSurfaceVariant else cs.error, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            fontSize = TextSize.caption, fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
        // A chat-only window has no terminal view of its own: this button starts the terminal in the same session.
        if (headless) IconButton(onTerminal) { Icon(Icons.Rounded.Terminal, "Open in the terminal", tint = cs.primary) }
        if (canChat) {
            IconButton(onView) {
                AnimatedContent(terminal, transitionSpec = { (fadeIn(tween(Motion.SMALL)) + scaleIn(tween(Motion.SMALL), 0.6f)) togetherWith (fadeOut(tween(Motion.PRESS)) + scaleOut(tween(Motion.PRESS), 0.6f)) }, label = "view") { t ->
                    if (t) Icon(Icons.AutoMirrored.Rounded.Chat, "Show chat", tint = cs.primary)
                    else Icon(Icons.Rounded.Terminal, "Show terminal", tint = cs.primary)
                }
            }
        }
        // The ring stays while a chat window is open: with no usage yet it shows 0, so it does not blink on a switch.
        // A shell window has no chat and no usage: no ring. The ring comes last, after the terminal and chat buttons.
        if (harness != null && (canChat || headless || usage != null)) UsageRing(usage ?: Usage.EMPTY, onUsage)
    }
}

/** The title of an open session is its menu: a tap opens it. [label] is the action label for screen readers. */
internal fun Modifier.sessionMenu(label: String, onOpen: () -> Unit) = clickable(role = Role.Button, onClickLabel = label, onClick = onOpen)

/**
 * The menu of an open session, under its title. One item: [closeLabel] ends the agent; the chat stays in History.
 * The same action as the long press (or the swipe) in the session list.
 */
@Composable
internal fun SessionMenu(open: Boolean, onDismiss: () -> Unit, closeLabel: String, onClose: () -> Unit, onSearch: (() -> Unit)? = null) {
    DropdownMenu(open, onDismiss) {
        // Only while the terminal shows: the search finds text in its history.
        if (onSearch != null) DropdownMenuItem(text = { Text("Search the terminal") }, onClick = { onDismiss(); onSearch() })
        DropdownMenuItem(text = { Text(closeLabel, color = MaterialTheme.colorScheme.error) }, onClick = { onDismiss(); onClose() })
    }
}

/** A path for the top bar: the home folder of the Linux system is "~". */
internal fun shortPath(path: String?): String = when {
    path.isNullOrBlank() -> ""
    path == "/root" -> "~"
    path.startsWith("/root/") -> "~" + path.removePrefix("/root")
    else -> path
}

/**
 * The state of a session as a ring around its mark: no ring while it is idle, a turning arc in the accent while the agent
 * works, a full ring in the accent while it waits for you, and a full red ring when meowttyd is not connected. With reduced
 * motion the arc does not turn. The label says the same for screen readers.
 */
@Composable
private fun StateRing(busy: Boolean, waiting: Boolean, connected: Boolean, size: androidx.compose.ui.unit.Dp, content: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val color = when { !connected -> cs.error; else -> cs.primary }
    val shown by animateFloatAsState(if (!connected || busy || waiting) 1f else 0f, tween(Motion.SMALL), label = "ring")
    val turning = busy && connected && !waiting && !Motion.reduced()
    val angle = if (turning) {
        val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "ring-turn")
        t.animateFloat(0f, 360f, androidx.compose.animation.core.infiniteRepeatable(tween(Motion.PULSE, easing = androidx.compose.animation.core.LinearEasing)), label = "angle").value
    } else 0f
    val label = when { !connected -> "Not connected"; waiting -> "Waiting for you"; busy -> "Working"; else -> "Idle" }
    Box(
        Modifier.size(size).semantics { contentDescription = label }.drawBehind {
            if (shown == 0f) return@drawBehind
            val stroke = 2.dp.toPx()
            val inset = stroke / 2
            val arc = androidx.compose.ui.geometry.Size(this.size.width - stroke, this.size.height - stroke)
            val sweep = if (turning) 100f else 360f
            drawArc(
                color.copy(alpha = shown), angle - 90f, sweep, false,
                androidx.compose.ui.geometry.Offset(inset, inset), arc,
                style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round),
            )
        },
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
internal fun Chip(label: String, selected: Boolean, brand: String? = null, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    if (LocalGlassStyle.current) { GlassChip(label, selected, brand, icon, onClick = onClick); return }
    // The picked chip keeps the ground of the others and gets an accent outline, so every brand colour stays visible on it.
    // The outline is always there (clear when not picked): a pick moves no pixel.
    val line by androidx.compose.animation.animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
        tween(Motion.SMALL), label = "chip",
    )
    val ink = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.clip(Corners.pill).background(MaterialTheme.colorScheme.surfaceVariant).border(Outline.picked, line, Corners.pill)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = Space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hasBrandIcon(brand)) {
            BrandIcon(brand!!, ink, 15.dp)
            Spacer(Modifier.width(Space.sm))
        } else if (icon != null) {
            Icon(icon, null, Modifier.size(18.dp), tint = ink)
            Spacer(Modifier.width(Space.sm))
        }
        Text(label, color = ink, fontSize = TextSize.small)
    }
}

/**
 * The keys a phone keyboard lacks, in two rows like a PC keyboard: Esc at the top left, the arrows as an inverted T.
 * No scrolling: every key is always in reach. Ctrl, Alt and Shift latch for the next typed key.
 */
@Composable
internal fun KeysRow(term: Term, keys: List<KeyDef>) {
    val ctrl by term.ctrl.collectAsState()
    val alt by term.alt.collectAsState()
    val shift by term.shift.collectAsState()
    KeysTray(keys, latched = { k -> (k.latch == "ctrl" && ctrl) || (k.latch == "alt" && alt) || (k.latch == "shift" && shift) }) { k ->
        when (k.latch) {
            "ctrl" -> term.ctrl.value = !ctrl
            "alt" -> term.alt.value = !alt
            "shift" -> term.shift.value = !shift
            else -> if (k.combo != null) term.combo(k.combo) else term.type(keyBytes(k.send))
        }
    }
}

/** The keys in a tray on the surface colour, rounded at the top: it reads as one panel under the terminal. */
@Composable
internal fun KeysTray(keys: List<KeyDef>, latched: (KeyDef) -> Boolean = { false }, hold: (KeyDef) -> ((Boolean) -> Unit)? = { null }, onKey: (KeyDef) -> Unit) {
    // Glass: a glass panel with grey keys, as the other Glass controls. Classic: the surface colour.
    val top = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    Column(
        Modifier.fillMaxWidth().then(if (LocalGlassStyle.current) Modifier.glass(top) else Modifier.clip(top).background(MaterialTheme.colorScheme.surface))
            .padding(horizontal = 6.dp, vertical = Space.sm),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        keys.chunked(KeysLayout.perRow).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { k -> Key(k.label, latched(k), hold(k), k.repeats()) { onKey(k) } }
                // A short last line keeps the width of its keys.
                repeat(KeysLayout.perRow - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** The arrows and Enter as icons: the text arrows of the font are thin and small. */
internal val KEY_ICONS = mapOf(
    "↑" to Icons.Rounded.KeyboardArrowUp, "↓" to Icons.Rounded.KeyboardArrowDown,
    "←" to Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "→" to Icons.AutoMirrored.Rounded.KeyboardArrowRight,
    "⏎" to Icons.AutoMirrored.Rounded.KeyboardReturn,
)

/** One key: a cap that sinks under the finger and flashes the accent. A latched key (Ctrl, Alt) is filled with the accent. */
@Composable
private fun RowScope.Key(label: String, latched: Boolean = false, hold: ((Boolean) -> Unit)? = null, repeats: Boolean = false, onClick: () -> Unit) {
    val view = LocalView.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val click by androidx.compose.runtime.rememberUpdatedState(onClick)
    val cs = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) 0.9f else 1f, if (pressed) tween(Motion.PRESS) else Motion.pop(), label = "press")
    val cap = capColor(cs.surfaceVariant)
    // Glass: grey keys and icons; only a latched key (Ctrl, Alt, Shift on) takes the accent, and a press flashes grey.
    val glass = LocalGlassStyle.current
    val neutral = glassPaletteOf().label
    val fill by androidx.compose.animation.animateColorAsState(
        when { latched -> cs.primary; pressed -> if (glass) neutral.copy(alpha = 0.25f) else cs.primary.copy(alpha = 0.35f); else -> cap },
        tween(if (pressed) Motion.PRESS else Motion.SMALL), label = "key",
    )
    val ink = if (latched) cs.onPrimary else cs.onSurface
    Box(
        Modifier.weight(1f).height(KeysLayout.height.dp).scale(s).clip(Corners.medium).background(fill)
            .then(
                // A hold key (the desktop): the key goes down with the finger and up with it, so a game sees a held key.
                if (hold != null) Modifier.pointerInput(hold) {
                    detectTapGestures(onPress = { at ->
                        val press = androidx.compose.foundation.interaction.PressInteraction.Press(at)
                        source.emit(press)
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        hold(true)
                        // A text key also repeats, as a keyboard does: more key-down events after 400 ms, then the key-up on release.
                        val again = if (repeats) scope.launch { kotlinx.coroutines.delay(KEY_REPEAT_DELAY); while (true) { hold(true); kotlinx.coroutines.delay(KEY_REPEAT_EVERY) } } else null
                        try { tryAwaitRelease() } finally { again?.cancel(); hold(false); source.emit(androidx.compose.foundation.interaction.PressInteraction.Release(press)) }
                    })
                } else if (repeats) Modifier.pointerInput(Unit) {
                    // A hold repeats the key: first after 400 ms, then every 50 ms, until the finger lifts.
                    detectTapGestures(onPress = { at ->
                        val press = androidx.compose.foundation.interaction.PressInteraction.Press(at)
                        source.emit(press)
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        click()
                        val job = scope.launch { kotlinx.coroutines.delay(KEY_REPEAT_DELAY); while (true) { click(); kotlinx.coroutines.delay(KEY_REPEAT_EVERY) } }
                        try { tryAwaitRelease() } finally { job.cancel(); source.emit(androidx.compose.foundation.interaction.PressInteraction.Release(press)) }
                    })
                } else Modifier.clickable(source, null) {
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onClick()
                },
            )
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        val icon = KEY_ICONS[label]
        if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = if (latched) ink else if (glass) neutral else cs.primary)
        else Text(
            label,
            color = ink,
            fontSize = if (label.length > 2) TextSize.small else TextSize.body,
            fontWeight = if (label.length > 1) FontWeight.SemiBold else FontWeight.Normal,
            fontFamily = if (label.length > 2) FontFamily.Default else FontFamily.Monospace,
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
    meowttyd: Meowttyd? = null,
    busy: Boolean,
    enabled: Boolean,
    onUpload: (String, ByteArray) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onVoice: (() -> Unit)? = null,
    listening: Boolean = false,
    voiceLevel: Float = 0f,
    suggestion: String? = null,
) {
    val context = LocalView.current.context
    // The picker takes many files at once: each becomes its own attachment.
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        for (uri in uris) {
            val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "file"
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: continue
            onUpload(name, bytes)
        }
    }
    // Little space on top: the model row sits right above the box.
    Column(Modifier.fillMaxWidth().padding(start = Space.sm, end = Space.sm, bottom = Space.sm, top = Space.xxs).alpha(if (enabled) 1f else 0.4f)) {
        AnimatedVisibility(draft.startsWith("/") && ' ' !in draft) {
            SlashHints(draft, commands, onDraft)
        }
        // The suggestion of Claude Code: a tap puts it in the box, to edit or send. It shows only while the box is empty and the agent waits.
        AnimatedVisibility(!suggestion.isNullOrBlank() && draft.isBlank() && attachments.isEmpty() && !busy, enter = fadeIn(tween(Motion.SMALL)), exit = fadeOut(tween(Motion.PRESS))) {
            Row(
                Modifier.padding(bottom = Space.sm).clip(Corners.pill).background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Use this suggestion") { suggestion?.let(onDraft) }
                    .heightIn(min = 48.dp).padding(horizontal = Space.lg),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(suggestion.orEmpty(), color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        var preview by remember { mutableStateOf<String?>(null) }
        AnimatedVisibility(attachments.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                attachments.toList().forEach { path ->
                    // meowttyd adds 6 hex digits before the name so uploads do not collide. The user sees the name only.
                    val name = path.substringAfterLast('/').replace(Regex("^[0-9a-f]{6}-"), "")
                    if (path.substringAfterLast('.', "").lowercase() in IMAGE_EXT) {
                        ImageTile(path, meowttyd, enabled = meowttyd != null, onOpen = { preview = path }, onRemove = { attachments.remove(path) })
                        return@forEach
                    }
                    Row(
                        Modifier.clip(Corners.pill).background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable(enabled = meowttyd != null) { preview = path }.padding(start = Space.md),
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
        preview?.let { path -> meowttyd?.let { AttachmentPreview(it, path) { preview = null } } }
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
                // The field stays enabled: a disabled field loses its focus and the keyboard closes, for example when
                // the link to meowttyd drops for a moment. Only Send needs the link.
                Modifier.weight(1f).heightIn(min = 48.dp, max = 160.dp).padding(vertical = 14.dp),
                textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.reading),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox = { inner ->
                    if (draft.isEmpty()) Text("Message", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.reading)
                    inner()
                },
            )
            if (onVoice != null) IconButton(onVoice, enabled = enabled) {
                // While it listens: an accent disc behind the mic that grows with the voice.
                val pulse by animateFloatAsState(if (listening) 0.7f + 0.5f * voiceLevel else 0f, tween(Motion.PRESS), label = "voice")
                if (pulse > 0f) Box(Modifier.size(40.dp).graphicsLayer { scaleX = pulse; scaleY = pulse }.clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)))
                Icon(
                    Icons.Rounded.Mic, if (listening) "Stop listening" else "Speak a message",
                    tint = if (listening) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
            }
            // A message sent while the agent works waits for the turn to end, as in Claude Code.
            // The square sits next to Send and stops the turn.
            // Feedback: both buttons shrink while pressed. Send goes grey when it cannot send; a sent message makes
            // the arrow fly out and come back. A tap on Stop shows a ring until the turn ends.
            val view = LocalView.current
            val scope = rememberCoroutineScope()
            val reduced = Motion.reduced()
            val canSend = enabled && (draft.isNotBlank() || attachments.isNotEmpty())
            val sendTint by androidx.compose.animation.animateColorAsState(
                if (canSend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, tween(Motion.SMALL), label = "send",
            )
            val fly = remember { androidx.compose.animation.core.Animatable(0f) }
            val sendPress = remember { MutableInteractionSource() }
            val sendDown by sendPress.collectIsPressedAsState()
            val sendScale by animateFloatAsState(if (sendDown) PRESS_SCALE else 1f, tween(Motion.PRESS), label = "sendPress")
            IconButton(
                {
                    Haptic.confirm(view)
                    onSend()
                    if (!reduced) scope.launch {
                        fly.snapTo(0f)
                        fly.animateTo(1f, tween(Motion.SMALL))
                        fly.snapTo(-1f)
                        fly.animateTo(0f, Motion.settle())
                    }
                },
                Modifier.graphicsLayer { scaleX = sendScale; scaleY = sendScale },
                enabled = canSend,
                interactionSource = sendPress,
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.Send, if (busy) "Queue the message" else "Send",
                    Modifier.graphicsLayer {
                        val f = fly.value
                        translationX = f * size.width
                        translationY = -f.coerceAtLeast(0f) * size.height / 2
                        alpha = 1f - kotlin.math.abs(f)
                    },
                    tint = sendTint,
                )
            }
            // The stop request stays until the turn ends. A turn that does not end lets the user tap again after a while.
            var stopping by remember { mutableStateOf(false) }
            LaunchedEffect(busy, stopping) {
                if (!busy) stopping = false
                else if (stopping) { delay(STOP_RETRY_MS); stopping = false }
            }
            AnimatedVisibility(
                busy,
                enter = fadeIn(tween(Motion.SMALL)) + scaleIn(tween(Motion.SMALL), 0.6f),
                exit = fadeOut(tween(Motion.PRESS)) + scaleOut(tween(Motion.PRESS), 0.6f),
            ) {
                val stopPress = remember { MutableInteractionSource() }
                val stopDown by stopPress.collectIsPressedAsState()
                val stopScale by animateFloatAsState(if (stopDown) PRESS_SCALE else 1f, tween(Motion.PRESS), label = "stopPress")
                IconButton(
                    { Haptic.confirm(view); stopping = true; onStop() },
                    Modifier.graphicsLayer { scaleX = stopScale; scaleY = stopScale },
                    enabled = enabled && !stopping,
                    interactionSource = stopPress,
                ) {
                    androidx.compose.animation.Crossfade(stopping, animationSpec = tween(Motion.SMALL), label = "stop") { s ->
                        if (s) CircularProgressIndicator(
                            Modifier.size(20.dp).semantics { contentDescription = "Stopping" },
                            color = MaterialTheme.colorScheme.error, strokeWidth = 2.dp,
                        )
                        else Icon(Icons.Rounded.Stop, "Stop (Esc)", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

/** The extensions that meowttyd shows as an image. Every other file is text or a name only. */
private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")

/** The icon of a file attachment: a sheet. Images get an [ImageTile] instead. */
@Composable
private fun AttachmentMark(path: String) {
    Icon(
        Icons.Rounded.Description,
        null,
        Modifier.size(16.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * A picture in the chat box: a small square thumbnail, next to the others. Tap opens it; the X removes it.
 * Shows a plain tile until meowttyd sends the picture.
 */
@Composable
private fun ImageTile(path: String, meowttyd: Meowttyd?, enabled: Boolean, onOpen: () -> Unit, onRemove: () -> Unit) {
    if (meowttyd != null) LaunchedEffect(path) { meowttyd.image(path) }
    val pic = meowttyd?.images?.get(path)
    val name = path.substringAfterLast('/')
    Box(Modifier.padding(top = Space.xs, end = Space.xs)) {
        Box(
            Modifier.size(56.dp).clip(Corners.small).background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable(enabled = enabled, onClick = onOpen),
            contentAlignment = Alignment.Center,
        ) {
            if (pic is Pic.Ready) Image(pic.bitmap, name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(Icons.Rounded.Image, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // The X sits on the top corner of the tile and stays inside the tile's row space.
        IconButton(
            onRemove,
            Modifier.align(Alignment.TopEnd).offset(x = Space.xs, y = -Space.xs).size(20.dp)
                .clip(CircleShape).background(MaterialTheme.colorScheme.surface),
        ) {
            Icon(Icons.Rounded.Close, "Remove $name", Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/**
 * An attachment of the chat box, full screen.
 * An image shows as a picture, a text file as its text, and any other file as its name and its size.
 */
@Composable
private fun AttachmentPreview(meowttyd: Meowttyd, path: String, onClose: () -> Unit) {
    val name = path.substringAfterLast('/')
    val ext = path.substringAfterLast('.', "").lowercase()
    val image = ext in IMAGE_EXT
    val file by meowttyd.files.file.collectAsState()
    // The text of this file only. A file that the Files screen read before must not show here.
    LaunchedEffect(path) {
        if (!image) {
            meowttyd.files.file.value = null
            meowttyd.send("cat", "path" to path)
        }
    }
    if (image) LaunchedEffect(path) { meowttyd.image(path) }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = Space.xs, top = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                IconButton(onClose) { Icon(Icons.Rounded.Close, "Close", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            val text = file?.takeUnless { image }
            when {
                image -> Box(Modifier.fillMaxSize().padding(Space.lg), contentAlignment = Alignment.Center) {
                    when (val pic = meowttyd.images[path] ?: Pic.Loading) {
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
    connected: Boolean, showAgents: Boolean, onAgents: () -> Unit,
    recent: List<HistoryEntry>, onResume: (HistoryEntry) -> Unit, onHistory: () -> Unit, onShell: () -> Unit, onNew: () -> Unit,
) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = maxHeight).verticalScroll(rememberScrollState()).padding(vertical = Space.lg),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
        ) {
        // The top bar has no mark when no session is open: the empty screen carries it.
        LogoHead(56, MaterialTheme.colorScheme.onSurface)
        Text("MeowTTY", Modifier.padding(top = Space.md, bottom = Space.xl), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, fontSize = TextSize.brand)
        if (!connected) Text("Waiting for meowttyd…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Row(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
            // A new app has no agent: one button opens the list, and a chat needs one.
            if (!showAgents) OutlinedButton(onHistory) { Text("History") }
            OutlinedButton(onShell) { Text("Shell") }
            if (showAgents) Button(onAgents) { Text("Add an agent") } else Button(onNew) { Text("New chat") }
        }
        // Earlier chats: one tap continues one.
        AnimatedVisibility(connected && recent.isNotEmpty(), enter = fadeIn(tween(Motion.SCREEN)), exit = fadeOut(tween(Motion.SMALL))) {
            Column(Modifier.padding(top = 28.dp, start = Space.xl, end = Space.xl).fillMaxWidth()) {
                Text("Continue where you left off", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small, modifier = Modifier.padding(bottom = 6.dp, start = Space.xs))
                recent.forEach { e -> HistoryRow(e) { onResume(e) } }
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
    recent: List<HistoryEntry>,
    onResume: (HistoryEntry) -> Unit,
    onPick: (String) -> Unit,
    onNew: () -> Unit,
    onShell: () -> Unit,
    onKill: (String) -> Unit,
    shortcuts: ShortcutPrefs,
    onShortcut: (Shortcut) -> Unit,
    onEditShortcuts: () -> Unit,
    onSettings: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    // One group for each brand: Pi and Pi on this phone are one group. A waiting session comes first in its group.
    val order = listOf("claude", "codex", "opencode", "omp", "pimono", "hermes", "antigravity", "cursor", "deepseek", "shell")
    // A search box shows from 5 sessions on. It matches the name and the project folder.
    var query by remember { mutableStateOf("") }
    val folded = remember { mutableStateMapOf<String, Boolean>() }
    val shown = remember(sessions, query) {
        if (query.isBlank()) sessions else sessions.filter { it.name.contains(query, true) || it.path.substringAfterLast('/').contains(query, true) }
    }
    val groups = remember(shown) {
        // One group for each workspace, the one with a waiting chat first. A shell has no workspace of its own: its folder names the group.
        shown.groupBy { it.path.substringAfterLast('/').ifEmpty { "Linux system" } }
            .toSortedMap(compareBy<String> { k -> if (shown.any { it.prompt != null && (it.path.substringAfterLast('/').ifEmpty { "Linux system" }) == k }) 0 else 1 }.thenBy { it.lowercase() })
            .mapValues { (_, l) -> l.sortedBy { it.prompt == null } }
    }
    ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.padding(start = Space.lg, end = Space.lg, top = 20.dp, bottom = Space.md)) {
            // The same filled pill as the top bar, a little bigger: the sessions screen carries the mark. Settings is the gear at the right.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.clip(Corners.pill).background(cs.primary).padding(start = 14.dp, end = 18.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(painterResource(R.drawable.logo_head_cut), null, Modifier.height(32.dp), colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(MaterialTheme.colorScheme.onPrimary))
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.app_name), color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold, fontSize = TextSize.brand)
                }
                Spacer(Modifier.weight(1f))
                IconButton(onSettings) { Icon(Icons.Rounded.Settings, "Settings", tint = cs.onSurfaceVariant) }
            }
        }
        // The main action, right under the mark: the grid of shortcuts has the foot of the drawer.
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.lg).padding(bottom = Space.sm), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            Button(
                onNew, Modifier.weight(1f).heightIn(min = 52.dp),
                shape = Corners.large, colors = ButtonDefaults.buttonColors(containerColor = cs.primary, contentColor = cs.onPrimary),
            ) {
                Icon(Icons.Rounded.Add, null)
                Spacer(Modifier.width(Space.sm))
                Text("New chat", fontWeight = FontWeight.Bold)
            }
            androidx.compose.material3.FilledTonalButton(onShell, Modifier.heightIn(min = 52.dp), shape = Corners.large) {
                Icon(Icons.Rounded.Terminal, null)
                Spacer(Modifier.width(Space.sm))
                Text("Shell", fontWeight = FontWeight.Bold)
            }
        }
        if (sessions.isEmpty() && recent.isEmpty()) {
            Column(Modifier.weight(1f).fillMaxWidth().padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text("Nothing running", color = cs.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.title)
                Text("Start a chat with Claude Code, Codex, OpenCode, Oh My Pi or pi, or open a terminal.", color = cs.onSurfaceVariant, fontSize = TextSize.small, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(top = Space.xs))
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
        if (shown.isEmpty() && sessions.isNotEmpty()) Text("No session matches.", Modifier.padding(Space.xl), color = cs.onSurfaceVariant)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = Space.sm)) {
            groups.forEach { (brand, list) ->
                val label = brand
                // A tap on the group name folds the group. A search shows every match.
                val open = query.isNotBlank() || folded[brand] != true
                item(key = "h-$brand") {
                    Row(
                        Modifier.fillMaxWidth().clickable { folded[brand] = open }.padding(start = 20.dp, end = 20.dp, top = Space.md, bottom = Space.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Folder, null, Modifier.size(14.dp), tint = cs.onSurfaceVariant); Spacer(Modifier.width(Space.sm))
                        Text(label.uppercase(), color = cs.onSurfaceVariant, fontSize = TextSize.caption, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, modifier = Modifier.weight(1f))
                        // A folded group still shows that a session in it waits for you.
                        if (!open && list.any { it.prompt != null }) {
                            Text("Waiting", color = cs.primary, fontSize = TextSize.caption, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.width(Space.sm))
                        }
                        Text("${list.size}", color = cs.onSurfaceVariant, fontSize = TextSize.caption)
                        val turn by animateFloatAsState(if (open) 0f else -90f, tween(Motion.SMALL), label = "fold")
                        Icon(Icons.Rounded.ExpandMore, if (open) "Fold $label" else "Unfold $label", Modifier.graphicsLayer { rotationZ = turn }, tint = cs.onSurfaceVariant)
                    }
                }
                if (open) items(list, key = { it.name }) { s ->
                  val rowView = LocalView.current
                  // A swipe to the left closes the session. The row slides away and a red "Close" shows under it.
                  val dismiss = androidx.compose.material3.rememberSwipeToDismissBoxState(positionalThreshold = { it * 0.25f }, confirmValueChange = {
                      if (it == androidx.compose.material3.SwipeToDismissBoxValue.EndToStart) { Haptic.threshold(rowView); onKill(s.name); true } else false
                  })
                  // The row leaves when meowttyd removes the session. A session that is still here after 2 s did not close:
                  // the row springs back, so no red block stays in the list.
                  LaunchedEffect(dismiss.currentValue) {
                      if (dismiss.currentValue != androidx.compose.material3.SwipeToDismissBoxValue.Settled) {
                          kotlinx.coroutines.delay(2000)
                          dismiss.reset()
                      }
                  }
                  androidx.compose.material3.SwipeToDismissBox(
                    state = dismiss, modifier = Modifier.animateItem(), enableDismissFromStartToEnd = false,
                    backgroundContent = {
                        // Only while the row moves: a red block behind a row at rest shows as red pixels at its rounded corners.
                        if (dismiss.dismissDirection != androidx.compose.material3.SwipeToDismissBoxValue.Settled) {
                            Box(Modifier.fillMaxSize().padding(horizontal = Space.md, vertical = 3.dp).clip(Corners.large).background(cs.error.copy(alpha = 0.85f)), contentAlignment = Alignment.CenterEnd) {
                                Text("Close", Modifier.padding(end = 20.dp), color = cs.onError, fontWeight = FontWeight.Bold)
                            }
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
                        // No disc of its own: the mark sits on the surface of the row, picked or not.
                        StateRing(s.busy, waiting = s.prompt != null, connected = true, size = 44.dp) {
                            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                                brandOfHarness(s.window)?.let { BrandIcon(it, cs.onSurface, 18.dp) }
                            }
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
                    }
                  }
                }
            }
            // Earlier chats, newest first, with the workspace. A tap resumes one in a new window.
            if (recent.isNotEmpty() && query.isBlank()) {
                item(key = "recent-header") {
                    Text("RECENT", Modifier.padding(start = 20.dp, end = 20.dp, top = Space.lg, bottom = Space.xs), color = cs.onSurfaceVariant,
                        fontSize = TextSize.caption, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
                }
                items(recent, key = { "r-${it.harness}-${it.id}" }) { e ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable { onResume(e) }.padding(horizontal = 20.dp, vertical = Space.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        brandOfHarness(e.harness)?.let { BrandIcon(it, cs.onSurfaceVariant, 16.dp); Spacer(Modifier.width(Space.md)) }
                        Column(Modifier.weight(1f)) {
                            Text(e.title.ifBlank { "Chat" }, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(e.cwd.substringAfterLast('/').ifEmpty { "Linux system" }, color = cs.onSurfaceVariant, fontSize = TextSize.caption, maxLines = 1)
                        }
                    }
                }
            }
        }
        }
        // The shortcuts: a grid of up to 4 x 3 at the foot. A long press opens their page in Settings.
        Box(Modifier.padding(horizontal = Space.md).padding(top = Space.sm, bottom = Space.md)) {
            ShortcutGrid(shortcuts, editing = false, onOpen = onShortcut, onEdit = onEditShortcuts)
        }
    }
}

/** The user's GitHub repos from `gh repo list`. A tap clones the repo into ~/projects. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RepoSheet(meowttyd: Meowttyd, have: Set<String>, onDismiss: () -> Unit) {
    val repos by meowttyd.repos.collectAsState()
    var filter by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { meowttyd.send("repos") }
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
                                    meowttyd.send("project-clone", "repo" to r.name)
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

/**
 * True on the hidden test display of a debug build (`pp display hidden`). The keyboard is one for the whole phone: a text field
 * there would pull it away from the person who uses the phone. Typing in tests goes through key events, which need no keyboard.
 */
internal fun onTestDisplay(view: android.view.View): Boolean =
    BuildConfig.DEBUG && (view.display?.displayId ?: android.view.Display.DEFAULT_DISPLAY) != android.view.Display.DEFAULT_DISPLAY

/** On the test display ([onTestDisplay]) no text field asks for the keyboard. Elsewhere [content] as it is. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun NoTestKeyboard(content: @Composable () -> Unit) {
    if (!onTestDisplay(androidx.compose.ui.platform.LocalView.current)) { content(); return }
    androidx.compose.ui.platform.InterceptPlatformTextInput({ _, _ -> kotlinx.coroutines.awaitCancellation() }) { content() }
}
