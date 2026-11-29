package com.spizganed.mtty

import androidx.compose.material.icons.rounded.ChatBubbleOutline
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

internal object Motion {
    const val PRESS = 100
    const val SMALL = 180
    const val SCREEN = 250
    const val FADE_IN = 220 // a new character of a streaming reply
    const val REVEAL_CPS = 80 // the steady pace of a streaming reply, in characters a second
    const val REVEAL_LAG = 300 // a reply that falls behind speeds up: it is never more than about this many ms behind
    const val PULSE = 1200 // one turn of the working ring
    const val VIEW = 420 // the switch between the chat and the terminal
    const val PAGE = 380 // a screen in or out (a push)
    const val SEARCH_DEBOUNCE_MS = 300L // the pause in typing before a search goes to mttyd
    const val SIGNED_IN_MS = 1000L // a finished sign-in sheet stays this long, then closes
    const val SIGNED_IN_READ_MS = 3500L // the same, when it names what the agent uses now: time to read it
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
    private val mttyd get() = app.mttyd

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        fastestDisplayMode()
        AppMetrics.attach(this)
        val prefs = getSharedPreferences("mtty", MODE_PRIVATE)
        val term = Term(this, mttyd)
        val hidden = HiddenModels(prefs)
        val launch = LaunchPrefs(prefs)
        openFrom(intent)
        setContent {
            MeowTheme { NoTestKeyboard { androidx.compose.runtime.CompositionLocalProvider(LocalSwitchMemory provides app.mainWindow.switch) {
                val installed by app.userland.installed.collectAsState()
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    CrashDialog()
                    when {
                        installed != null -> {
                            val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
                            LaunchedEffect(Unit) {
                                if (!LinkService.running) startForegroundService(Intent(this@MainActivity, LinkService::class.java))
                                app.userland.startMttyd()?.let { mttyd.open(it) }
                                launch(kotlinx.coroutines.Dispatchers.IO) { app.mttySync.startIfWanted() }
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
                            Main(
                                mttyd, term, hidden, launch, app.mainWindow, wantServices = wantServices, servicesOpened = { wantServices = false },
                                wantSettings = wantSettings, settingsOpened = { wantSettings = null },
                            )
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
        // MainActivity is exported: any app can send these extras, so each one is checked.
        intent?.getStringExtra(Notify.EXTRA_SESSION)?.takeIf { SESSION_NAME.matches(it) }?.let { mttyd.attach(it) }
        if (intent?.getBooleanExtra(Notify.EXTRA_SERVICES, false) == true) wantServices = true
        // A bubble asks the app to open a page of Settings (BubbleHost).
        intent?.getStringExtra(EXTRA_SETTINGS_PAGE)?.takeIf { it.length <= 64 }?.let { wantSettings = it }
    }

    private companion object { val SESSION_NAME = Regex("[\\w.-]{1,64}") }

    /** Set by a bubble: the next frame opens Settings on this page. */
    private var wantSettings by mutableStateOf<String?>(null)

    /** Set by the services notification: the next frame opens the Services screen. */
    private var wantServices by mutableStateOf(false)

    override fun onResume() {
        super.onResume()
        app.foreground = true
        AppMetrics.screen = AppMetrics.mainScreen
        Notify.clearAlerts(this)
        Notify.hideBackgroundBubbles(this)
        // Android stopped mttyd while the child process limit is on: show the fix once for each kill.
        if (ChildLimit.takeUnseen(this)) wantSettings = ChildLimit.PAGE
    }

    override fun onStart() {
        super.onStart()
        mttyd.visible = true
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) mttyd.visible = false
        // The app left the screen (Home, another app), not a rotation: the open sessions float as bubbles.
        if (!isChangingConfigurations && !isFinishing && Build.VERSION.SDK_INT >= 30 &&
            getSharedPreferences("mtty", MODE_PRIVATE).getBoolean(Notify.BUBBLES, Notify.BUBBLES_DEFAULT)
        ) Notify.showBackgroundBubbles(this, mttyd.sessions.value)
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
    mttyd: Mttyd, term: Term, hiddenModels: HiddenModels, launch: LaunchPrefs, window: SessionWindow,
    wantServices: Boolean = false, servicesOpened: () -> Unit = {},
    wantSettings: String? = null, settingsOpened: () -> Unit = {},
) {
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val connected by mttyd.connected.collectAsState()
    val sessions by mttyd.sessions.collectAsState()
    val current by mttyd.current.collectAsState()
    val wanted by mttyd.wanted.collectAsState()
    val chat by mttyd.chat.collectAsState()
    val chatAvailable by mttyd.chatAvailable.collectAsState()
    // The user asked for the terminal: one choice for the window (SessionWindow), so a tab switch keeps the terminal.
    var terminalWanted by window::terminalWanted
    val models by mttyd.models.collectAsState()
    // The accent and the font of the terminal: the same effect as in a bubble.
    TermLookEffects(term)
    // The home is the Glass shell (Chats, History, Storage, Tools, Settings).
    // An old "app_style" pref ("classic") is not read.
    val home = Screen.Glass
    // Glass: the page of the tab bar. It lives here, so it stays while a shared screen (About, Servers) covers Glass.
    // Saved state: a new activity (a font size or dark mode change) keeps the page and the open chat.
    var glassTab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }
    var glassChat by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    // The first screen is the home: after the first install its empty state shows the first steps (choose agents, accounts).
    var screen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(home) }
    // The name of the screen on view, for the frame numbers of the metrics (AppMetrics).
    androidx.compose.runtime.SideEffect {
        AppMetrics.mainScreen = if (screen == Screen.Glass) (if (glassChat != null) "chat" else GLASS_TABS.getOrNull(glassTab)?.id ?: "home") else screen.name.lowercase()
        AppMetrics.screen = AppMetrics.mainScreen
    }
    // The new chat page of Glass, and the sessions before a start (the new one opens when it shows up).
    val glassNewChat = remember { mutableStateOf(false) }
    val glassOpening = remember { mutableStateOf<Set<String>?>(null) }
    val glassResume = remember { mutableStateOf<HistoryEntry?>(null) }
    // Android ended the app for memory: say so once. The agents' chats are saved; the user starts them again.
    var killedNotice by remember { mutableStateOf(LowMemory.consume(appContext)) }
    if (killedNotice) AlertDialog(
        onDismissRequest = { killedNotice = false },
        title = { Text("Android stopped mtty") },
        text = { Text("The phone ran low on memory and ended the app. Your open chats start again on their saved conversations. Close other apps to avoid this.") },
        confirmButton = { androidx.compose.material3.TextButton({ killedNotice = false }) { Text("OK") } },
    )
    // Linux does not start on this phone (the fastroot self test, Userland.selfTest): say why, and how to get the logs.
    val userland = (appContext as App).userland
    val startProblem by userland.startProblem.collectAsState()
    startProblem?.let { problem ->
        AlertDialog(
            onDismissRequest = { userland.startProblem.value = null },
            title = { Text("Linux did not start") },
            text = { Text("$problem\n\nAn Android update can cause this. Send the logs from Settings, Errors and logs, so it can be fixed.") },
            confirmButton = { androidx.compose.material3.TextButton({ userland.startProblem.value = null }) { Text("Close") } },
        )
    }
    // A newer release on GitHub: offered once, at most every 6 hours (AppUpdate). The Dev build does not check.
    AppUpdateOnStart()
    // The place in the Settings list: it stays while About or another screen covers Settings.
    val settingsScroll = androidx.compose.runtime.saveable.rememberSaveable(saver = androidx.compose.foundation.ScrollState.Saver) { androidx.compose.foundation.ScrollState(0) }
    var filesTarget by remember { mutableStateOf<Event.Opened?>(null) } // a path that an agent named: Files opens it
    // The Changes screen: the folder, the file to open first, and the screen that Back returns to.
    var changesTarget by remember { mutableStateOf<Pair<String, String?>?>(null) }
    var changesReturn by remember { mutableStateOf(Screen.Glass) }
    // The tab that opened a Settings page: Back from that page goes there.
    var settingsReturn by remember { mutableStateOf<Int?>(null) }
    var settingsStart by remember { mutableStateOf<String?>(null) } // The Settings page to open first: "accounts", "agents" or none
    val agentList by mttyd.agentSetup.agents.collectAsState()
    launch.agentCaps = { id -> agentList.firstOrNull { it.id == id }?.caps }
    val recentChats by mttyd.history.collectAsState().let { s -> androidx.compose.runtime.derivedStateOf { s.value.orEmpty() } }
    val accounts by mttyd.accountSetup.accounts.collectAsState()
    LaunchedEffect(connected) { if (connected) { mttyd.accountSetup.refresh(); mttyd.send("history") } }
    // The screens slide over Main. While one covers Main fully, the terminal under it stops drawing.
    val screens = androidx.compose.animation.core.updateTransition(screen, label = "screen")
    val covered = screens.currentState != Screen.Main && screens.targetState != Screen.Main
    // A screen over Main takes the keyboard away from the terminal; so does a session change (a shell that exits).
    LaunchedEffect(screen) { if (screen != Screen.Main) term.hideKeyboard() }
    LaunchedEffect(wanted) { term.hideKeyboard() }
    // The services notification opens this screen.
    LaunchedEffect(wantServices) { if (wantServices) { screen = Screen.Services; servicesOpened() } }
    // The rule of the terminal is shared with the bubble (terminalShown).
    val terminalView by launch.terminalView.collectAsState()
    val terminal = terminalShown(terminalWanted, current, chatAvailable, terminalView)
    val snackbar = remember { SnackbarHostState() }
    var filesTab by remember { mutableStateOf(0) } // the Storage screen opens on Files, or on Space from Settings

    // First connect: open the first session, or ask for a new one.
    LaunchedEffect(wanted) { wanted?.let { launch.saveSession(it) } }
    // What the shared session screen asks of the app: Files, Settings, and what to show when a session ends.
    val host = remember {
        object : SessionHost {
            override val tabs = true
            override val onOpenApp: (() -> Unit)? = null
            // Glass returns to its screens; the chat stays in History.
            override fun onClosed() { screen = Screen.Glass }
            // The session in front ended (the X button, or the agent exited): show another one, or the empty screen.
            // attach() drops the chat and usage of the ended session, as on every other switch.
            override fun onGone() {
                val next = mttyd.sessions.value.firstOrNull()?.name
                if (next != null) mttyd.attach(next) else mttyd.wanted.value = null
            }
            override fun openPath(opened: Event.Opened) { filesTarget = opened; screen = Screen.Files }
            override fun openChanges(path: String, file: String?) {
                if (screen != Screen.Changes) changesReturn = screen
                changesTarget = path to file; screen = Screen.Changes
            }
            override fun openSettings(page: String) { settingsReturn = glassTab.takeIf { it != GLASS_SETTINGS_TAB }; settingsStart = page; glassTab = GLASS_SETTINGS_TAB; screen = Screen.Glass }
        }
    }
    SessionGoneEffect(mttyd, wanted, host::onGone)
    SessionEvents(mttyd, window, snackbar, host)
    // Requests on connect (slash hints, models, agents) and the attach of the terminal: the same effect as in a bubble.
    SessionLinkEffects(mttyd, term, wanted, follow = false, termView = true)
    // A Settings page from a bubble: Settings opens it.
    LaunchedEffect(wantSettings) { wantSettings?.let { host.openSettings(it); settingsOpened() } }
    LaunchedEffect(sessions, connected) {
        if (connected && wanted == null && sessions.isNotEmpty()) mttyd.attach((sessions.firstOrNull { it.name == launch.lastSession } ?: sessions.first()).name)
    }
    // The Go plan models of OpenCode need the key before the first window. The model list loads once.
    LaunchedEffect(connected) { if (connected) mttyd.send("models", "harness" to "opencode") }
    LaunchedEffect(Unit) {
        mttyd.events.collect { e ->
            when (e) {
                // An open chat shows its errors over its chat box (SessionEvents). With no chat open they show here.
                is Event.Failed -> if (mttyd.errorScreens.get() == 0) snackbar.showSnackbar(e.error)
                is Event.Opened -> {} // SessionEvents opens it
                is Event.Trashed -> snackbar.showSnackbar("${e.name} moved to trash")
                is Event.Cloned -> snackbar.showSnackbar("${e.name} cloned")
                is Event.Reported -> snackbar.showSnackbar("Report saved: ${e.path}")
                is Event.Alert -> {} // App posts the notification
                is Event.Uploaded -> {} // The session pane makes the chip
            }
        }
    }

    traceBegin("Main:terminal")
    val terminalOnScreen = terminal && wanted != null
    // The terminal screen of a chat or a shell. Back returns to Glass. Settings, Files and Glass cover it: TalkBack must not read it then.
    // The ground is the base theme ground, as the Glass shell over it.
    // The sessions drawer of the chat and the terminal bars: a new chat or shell and the home pages open over any screen.
    val sessionNav = remember(mttyd, launch) {
        SessionNav(
            newChat = { glassChat = null; glassNewChat.value = true; screen = Screen.Glass },
            newShell = {
                glassOpening.value = mttyd.sessions.value.map { it.name }.toSet()
                mttyd.send("new", "harness" to "shell", *launch.fields())
                glassChat = null; screen = Screen.Glass
            },
            page = { id -> glassChat = null; glassNewChat.value = false; glassTab = glassTabIndex(id); screen = Screen.Glass },
            // The Desktop row (Settings, Appearance): Settings, Desktop starts it.
            desktop = {
                DesktopLaunch.request.value = true
                settingsReturn = glassTab.takeIf { it != GLASS_SETTINGS_TAB }; settingsStart = "Desktop"; glassTab = GLASS_SETTINGS_TAB
                glassChat = null; glassNewChat.value = false; screen = Screen.Glass
            },
            // Back from Servers shows the Glass shell again, with the chat that was open.
            services = { screen = Screen.Services },
            close = { s -> mttyd.kill(s.name) },
            history = mttyd.history,
            // The Glass home resumes it: a big chat asks first, a failed run opens read only.
            resume = { e -> glassChat = null; glassNewChat.value = false; glassResume.value = e; screen = Screen.Glass },
        )
    }
    // The terminal screen joins the composition the first time it shows, and then stays (a switch back to it is instant). At the
    // start Glass covers it, and its first composition made the first frames of the app slower.
    var terminalEver by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (screen == Screen.Main || screens.targetState == Screen.Main) terminalEver = true
    // Before that, only its snackbar host is here: the errors with no chat open show on it.
    if (!terminalEver) Box(Modifier.fillMaxSize().sessionInsets(false)) { GlassTheme(keepAccent = true) { GlassSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter)) } }
    else androidx.compose.runtime.CompositionLocalProvider(LocalSessionNav provides sessionNav) {
    GlassTheme(keepAccent = true) {
    Column(Modifier.fillMaxSize().then(if (screen != Screen.Main) Modifier.clearAndSetSemantics { } else Modifier).background(MaterialTheme.colorScheme.background).sessionInsets(terminalOnScreen)) {
        SessionColumnContent(
            mttyd, term, launch, window, wanted, terminal, snackbar, host,
            onView = { screen = Screen.Glass },
            // A tab shows that session here. An agent tab also becomes the chat that Back and Show chat open.
            // A chat-only session has no terminal: its tab goes to its Glass chat.
            // A terminal to a terminal slides as a chat switch does (SwitchMemory.shot); the tab order gives the side.
            onTab = { s ->
                if (!s.headless && terminalOnScreen && s.name != current?.name) window.switch.startTermSwitch(term.view, sessions.indexOf(s) > sessions.indexOfFirst { it.name == current?.name })
                // With no chat view of terminals (the default), only a chat-only tab becomes the Glass chat.
                if (s.window != "shell" && (terminalView || s.headless)) glassChat = s.name; mttyd.attach(s.name); if (s.headless) screen = Screen.Glass
            },
            covered = covered,
        )
    }
    }
    }
    traceEnd()
    SessionSheets(mttyd, window, wanted)

    val screenBack = rememberBackPreview(screen != home, screen) { screen = home }
    // The terminal screen (opened from a Glass chat or a shell row) goes back to Glass.
    // With no chat view of terminals (the default), Back goes to the Chats list.
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Main) { if (!terminalView) glassChat = null; screen = Screen.Glass }
    // The terminal screen shows a terminal only. With no session, or when the user goes back to the chat (Continue in chat only,
    // Show chat), Glass shows again.
    // Both rules read the session list: "status" (current) comes in its own message, and a late one undid the switch.
    val wantedHeadless = sessions.firstOrNull { it.name == wanted }?.headless == true
    LaunchedEffect(screen, wanted, terminalWanted, wantedHeadless) {
        if (screen == Screen.Main && (wanted == null || !terminalWanted)) screen = Screen.Glass
        else if (screen == Screen.Main && wantedHeadless) { glassChat = wanted; screen = Screen.Glass }
    }
    // A chat-only chat asked for its terminal: mttyd moves it to a terminal window first. The terminal screen opens when the
    // session is a terminal window; until then the Glass chat stays.
    var terminalFor by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(terminalFor, sessions) {
        val n = terminalFor ?: return@LaunchedEffect
        val s = sessions.firstOrNull { it.name == n }
        if (s == null || !terminalWanted) terminalFor = null
        else if (!s.headless) { terminalFor = null; screen = Screen.Main }
    }
    AccessReminder { host.openSettings("Guide") }
    val order = mttyd.harness.collectAsState().value
    val hidden by hiddenModels.map.collectAsState()
    val shells by mttyd.shells.collectAsState()
    // Settings is the last tab of Glass.
    val settingsScreen: @Composable (() -> Unit) -> Unit = { menu ->
        SettingsScreen(
            mttyd = mttyd,
            startPage = settingsStart,
            launch,
            shells,
            order.mapNotNull { h -> models[h]?.let { h to it } }.toMap(),
            hidden,
            hiddenModels::toggle,
            local = mttyd.localAi.models.collectAsState().value,
            onLocalInstall = { mttyd.localAi.install(it) },
            pi = mttyd.localAi.pi.collectAsState().value,
            onPiInstall = { mttyd.localAi.installPi() },
            onPiKey = { provider, key -> mttyd.localAi.setPiKey(provider, key) },
            onOpenRouterKey = { mttyd.localAi.setOpenRouterKey(it) },
            localStats = mttyd.localAi.stats.collectAsState().value,
            onPollLocalStats = { mttyd.localAi.pollStats() },
            onAbout = { screen = Screen.About },
            onServices = { screen = Screen.Services },
            onStorage = { filesTarget = null; filesTab = 1; screen = Screen.Files },
            onKeys = { screen = Screen.Keys },
            onGuides = { screen = Screen.Guides },
            onBack = { screen = home },
            listScroll = settingsScroll,
            onMenu = menu,
            onStartUsed = { settingsStart = null },
            onExternalBack = { settingsReturn?.let { glassTab = it }; settingsReturn = null },
        )
    }
    val reducedMotion = Motion.reduced()
    // The tapped switch button, while the change between a Glass chat and its terminal runs. Reduce Motion keeps the fade.
    val switchOrigin = window.switch.tapped.takeIf { !reducedMotion && setOf(screens.currentState, screens.targetState) == setOf(Screen.Glass, Screen.Main) }
    LaunchedEffect(screens.currentState, screens.targetState) { if (screens.currentState == screens.targetState) window.switch.tapped = null }
    // The Changes screen and the chat box are open to every screen: a diff card, Files, and the file viewer use them.
    val askAgent: ((String) -> Unit)? = wanted?.takeIf { w -> sessions.any { it.name == w && it.window != "shell" } }?.let { w ->
        { text: String -> window.of(w).draft = joinDraft(window.of(w).draft, text); glassChat = w; filesTarget = null; screen = Screen.Glass }
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalOpenChanges provides host::openChanges, LocalAskAgent provides askAgent, LocalSessionNav provides sessionNav) {
    screens.AnimatedContent(
        // Between two screens the ground is opaque: the push fades the old screen, and the session must not show through.
        if (covered) Modifier.background(MaterialTheme.colorScheme.background) else Modifier,
        transitionSpec = {
            val fwd = targetState.depth > initialState.depth
            // A chat to its terminal and back: the Glass screen opens a hole from the tapped button (switchReveal), no slide.
            if (switchOrigin != null) (androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None)
                .apply { targetContentZIndex = if (targetState == Screen.Glass) 1f else -1f }
            else if (targetState == Screen.Main || initialState == Screen.Main) GlassMotion.pushTerminal(targetState == Screen.Main, reducedMotion)
            else GlassMotion.push(fwd, reducedMotion)
        },
    ) { s ->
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
                mttyd, launch, glassTab, onTab = { glassTab = it }, chat = glassChat, onChat = { glassChat = it },
                onTerminal = { name ->
                    // A chat-only window has no terminal: it switches to one. During a turn mttyd refuses the switch and says
                    // why: the Glass chat stays. The terminal screen opens when the session is a terminal window (terminalFor).
                    val s = sessions.firstOrNull { it.name == name }
                    if (!openTerminal(mttyd, name, s)) return@GlassShell
                    mttyd.attach(name); terminalWanted = true
                    if (s?.headless == true) terminalFor = name else screen = Screen.Main
                },
                onDesktop = { settingsReturn = glassTab.takeIf { it != GLASS_SETTINGS_TAB }; settingsStart = "Desktop"; glassTab = GLASS_SETTINGS_TAB },
                onSettings = { settingsReturn = glassTab.takeIf { it != GLASS_SETTINGS_TAB }; settingsStart = it; glassTab = GLASS_SETTINGS_TAB },
                window = window, snackbar = snackbar, newChatState = glassNewChat, opening = glassOpening, resuming = glassResume,
                storage = { active, back, menu -> FilesScreen(mttyd, start = null, active = active, menu = menu, onBack = back) },
            ) { menu -> settingsScreen(menu) }
            Screen.Services -> ServicesScreen(appContext.let { (it as App).services }, onBack = { screen = home })
            Screen.About -> AboutScreen(onBack = { screen = home })
            Screen.Keys -> KeysScreen(launch.keys, onBack = { screen = home })
            Screen.Guides -> GuidesScreen(onBack = { screen = home })
            Screen.Changes -> changesTarget?.let { (path, file) ->
                ChangesScreen(
                    mttyd, path, file,
                    onOpenFile = { f -> filesTarget = Event.Opened(f, false); screen = Screen.Files },
                    // changesTarget stays: the screen still draws while it slides out. The next open sets it again.
                    onBack = { screen = changesReturn },
                )
            }
            Screen.Files -> {
                val t = filesTarget
                // A folder opens as a listing; a file opens in the viewer, with its folder behind it.
                FilesScreen(
                    mttyd,
                    start = if (t == null) current?.path else if (t.dir) t.path else t.path.substringBeforeLast('/').ifEmpty { "/" },
                    openFile = t?.takeIf { !it.dir }?.path,
                    openLine = t?.line,
                    fromLink = t != null,
                    startTab = filesTab,
                    onBack = { filesTarget = null; filesTab = 0; screen = home },
                )
            }
        }
        }
    }
    }
}

/** Takes every touch, so a screen over Main does not pass a tap through to the terminal under it. */
internal fun Modifier.blockTouches() = pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }

/** The title of an open session is its menu: a tap opens it. [label] is the action label for screen readers. */
internal fun Modifier.sessionMenu(label: String, onOpen: () -> Unit) = clickable(role = Role.Button, onClickLabel = label, onClick = onOpen)

/**
 * The menu of an open session, under its title. One item: [closeLabel] ends the agent; the chat stays in History.
 * The same action as the long press (or the swipe) in the session list.
 */
@Composable
internal fun SessionMenu(open: Boolean, onDismiss: () -> Unit, closeLabel: String, onClose: () -> Unit, onSearch: (() -> Unit)? = null, onChatOnly: (() -> Unit)? = null) {
    GlassDropdownMenu(open, onDismiss) {
        // Only while the terminal shows: the search finds text in its history.
        if (onSearch != null) GlassMenuItem("Find", androidx.compose.material.icons.Icons.Rounded.Search) { onDismiss(); onSearch() }
        // The agent goes on with the same conversation in chat only (no terminal screen).
        if (onChatOnly != null) GlassMenuItem("Continue in chat only", androidx.compose.material.icons.Icons.Rounded.ChatBubbleOutline) { onDismiss(); onChatOnly() }
        GlassMenuItem(closeLabel, androidx.compose.material.icons.Icons.Rounded.Close, destructive = true) { onDismiss(); onClose() }
    }
}

/** The name of the folder of a session for the title of the top bar: "mtty", or "~" for the home folder. Null with no path. */
internal fun folderName(path: String?): String? = when {
    path.isNullOrBlank() -> null
    path == "/root" -> "~"
    else -> path.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }
}

/** The second line of the top bar of a chat: the folder, after "Waiting for you" when the agent asks. The title is on top ([chatTitle]). */
internal fun chatSubtitle(folder: String?, waiting: Boolean): String =
    listOfNotNull(if (waiting) "Waiting for you" else null, folder?.ifBlank { null }).joinToString(" · ")

/** The first line of the chat bar: the title of the chat (the user asked: the title on top, the project under it). */
internal fun chatTitle(title: String?): String = title?.ifBlank { null } ?: "New chat"

/** A path for the top bar: the home folder of the Linux system is "~". */
internal fun shortPath(path: String?): String = when {
    path.isNullOrBlank() -> ""
    path == "/root" -> "~"
    path.startsWith("/root/") -> "~" + path.removePrefix("/root")
    else -> path
}

@Composable
internal fun Chip(label: String, selected: Boolean, brand: String? = null, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    GlassChip(label, selected, brand, icon, onClick = onClick)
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
    // A glass panel with grey keys, as the other Glass controls.
    val top = RoundedCornerShape(topStart = GlassTokens.groupRadius, topEnd = GlassTokens.groupRadius)
    Column(
        Modifier.fillMaxWidth().glass(top)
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
    val cap = capColor()
    // Glass: grey keys with a glass edge; a latched key (Ctrl, Alt, Shift on) is an accent tint with accent text, and a press
    // flashes grey.
    val p = glassPaletteOf()
    val neutral = p.label
    val fill by androidx.compose.animation.animateColorAsState(
        when { latched -> p.accent.copy(alpha = GlassTokens.FILL); pressed -> neutral.copy(alpha = 0.25f); else -> cap },
        tween(if (pressed) Motion.PRESS else Motion.SMALL), label = "key",
    )
    val ink = if (latched) p.accentText else cs.onSurface
    Box(
        Modifier.weight(1f).height(KeysLayout.height.dp).scale(s).clip(Corners.medium).background(fill)
            .border(androidx.compose.foundation.BorderStroke(GlassTokens.hairline, glassEdgeBrush(p)), Corners.medium)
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
        if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = if (latched) ink else neutral)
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

/** The user's GitHub repos from `gh repo list`. A tap clones the repo into ~/projects. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RepoSheet(mttyd: Mttyd, have: Set<String>, onDismiss: () -> Unit) {
    val repos by mttyd.repos.collectAsState()
    var filter by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { mttyd.send("repos") }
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
                                    mttyd.send("project-clone", "repo" to r.name)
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
