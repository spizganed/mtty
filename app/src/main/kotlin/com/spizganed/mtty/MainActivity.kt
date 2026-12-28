package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.ChatBubbleOutline
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.rounded.KeyboardHide
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.role
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.automirrored.rounded.KeyboardTab
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.res.stringResource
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
    const val SMALL = 140
    const val SCREEN = 200
    const val FADE_IN = 220 // the rise of the new letters of a streaming reply
    const val REVEAL_CPS = 80 // the steady pace of a streaming reply, in characters a second
    const val REVEAL_LAG = 300 // a reply that falls behind speeds up: it is never more than about this many ms behind
    const val PULSE = 1200 // one turn of the working ring
    const val VIEW = 420 // the switch between the chat and the terminal
    const val PAGE = 380 // a screen in or out (a push)
    const val JIGGLE = 140 // half a wobble of a row in an Edit (reorder) mode
    const val SEARCH_DEBOUNCE_MS = 300L // the pause in typing before a search goes to mttyd
    const val SIGNED_IN_MS = 1000L // a finished sign-in sheet stays this long, then closes
    const val SIGNED_IN_READ_MS = 3500L // the same, when it names what the agent uses now: time to read it
    private var cachedReduced by mutableStateOf<Boolean?>(null)
    fun refreshReduced(context: android.content.Context) {
        cachedReduced = android.provider.Settings.Global.getFloat(
            context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
        ) == 0f
    }
    /** True when nothing may move: Motion is Off (Settings, Look), or the animations of the phone are off. */
    @Composable
    fun off(): Boolean {
        if (AppTheme.motion == MotionLevel.Off) return true
        cachedReduced?.let { return it }
        val r = androidx.compose.ui.platform.LocalContext.current.contentResolver
        return (android.provider.Settings.Global.getFloat(r, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f).also { cachedReduced = it }
    }
    /** True with Motion Less too: no slides of whole screens, no rising text, no bounce. Short fades and the working marks stay. */
    @Composable
    fun reduced(): Boolean = AppTheme.motion != MotionLevel.Full || off()
    /** A new bubble: a spring with a small overshoot. */
    fun <T> pop() = spring<T>(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow)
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
    val closeSpec = UiMotion.collapse<Float>()
    val cancelSpec = UiMotion.fade<Float>()
    val now by androidx.compose.runtime.rememberUpdatedState(current)
    androidx.activity.compose.PredictiveBackHandler(enabled) { events ->
        try {
            b.from = now
            events.collect { e ->
                b.fromLeft = e.swipeEdge == androidx.activity.BackEventCompat.EDGE_LEFT
                b.progress.snapTo(e.progress)
            }
            back()
            scope.launch { b.progress.animateTo(0f, closeSpec) }
        } catch (c: kotlinx.coroutines.CancellationException) {
            scope.launch { b.progress.animateTo(0f, cancelSpec) }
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
    shape = Corners.box
    clip = p > 0f
}

/** Predictive back: the screen shrinks by 10 % and moves 8 % of its width (Material 3 values). */
private const val BACK_SHRINK = 0.1f
private const val BACK_SHIFT = 0.08f


class MainActivity : ComponentActivity() {
    private val app get() = application as App
    private val mttyd get() = app.mttyd

    private var term: Term? = null

    override fun onDestroy() {
        term?.release()
        term = null
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        fastestDisplayMode()
        Hint.attach(this)
        val prefs = getSharedPreferences("mtty", MODE_PRIVATE)
        val term = Term(this, mttyd)
        this.term = term
        val hidden = HiddenModels(prefs)
        val launch = LaunchPrefs(prefs)
        app.wake()
        if (savedInstanceState == null && Backup.unfinished(this)) wantSettings = Backup.PAGE
        // An activity that Android made again has done its intent already: it must not jump to that chat, or share, a second time.
        if (savedInstanceState == null) openFrom(intent)
        setContent {
            MeowTheme { NoTestKeyboard { androidx.compose.runtime.CompositionLocalProvider(LocalSwitchMemory provides app.mainWindow.switch) {
                val installed by app.userland.installed.collectAsState()
                Box(Modifier.fillMaxSize().fastVote().background(MaterialTheme.colorScheme.background)) {
                    CrashDialog()
                    when {
                        installed != null -> {
                            val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
                            LaunchedEffect(Unit) {
                                if (!LinkService.running) startForegroundService(Intent(this@MainActivity, LinkService::class.java))
                                app.userland.startMttyd()?.let { mttyd.open(it) }
                                if (prefs.getBoolean("ts", false)) {
                                    // SSH follows its own start choice. tailscaled needs a moment before it takes the setting.
                                    val ssh = prefs.getBoolean("ts.ssh", false)
                                    launch(kotlinx.coroutines.Dispatchers.IO) {
                                        for (i in 0 until 10) { if (app.userland.tailscaleStatus() != null) break; kotlinx.coroutines.delay(1500) }
                                        app.userland.tailscaleSsh(ssh)
                                    }
                                }
                                // Android 17 blocks the local network (the router, a PC, a NAS, ADB on Wi-Fi) for every
                                // program of the app until the user allows it. The internet works without it.
                                val wanted = listOfNotNull(
                                    Manifest.permission.POST_NOTIFICATIONS,
                                    LOCAL_NETWORK.takeIf { Build.VERSION.SDK_INT >= 37 },
                                ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
                                // The setup guide asks itself, on its own page.
                                if (wanted.isNotEmpty() && prefs.getBoolean(FIRST_START_GUIDE_DONE, false)) ask.launch(wanted.toTypedArray())
                            }
                            Main(
                                mttyd, term, hidden, launch, app.mainWindow, wantServices = wantServices, servicesOpened = { wantServices = false },
                                wantSettings = wantSettings, settingsOpened = { wantSettings = null }, wantPath = wantPath, pathOpened = { wantPath = null },
                                wantShell = wantShell, shellOpened = { wantShell = null }, wantChat = wantChat, chatOpened = { wantChat = null },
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

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        FrameRatePolicy.onTouch(ev)
        return super.dispatchTouchEvent(ev)
    }

    /**
     * Before Android 15: asks for the fastest refresh rate of the screen, at the same resolution, for every frame. On Android 15
     * and later the screens vote a rate only while the user touches them ([FrameRatePolicy]).
     */
    private fun fastestDisplayMode() {
        if (Build.VERSION.SDK_INT >= 35) return
        @Suppress("DEPRECATION") val display = if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay
        val now = display.mode
        val best = display.supportedModes
            .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
            .maxByOrNull { it.refreshRate } ?: return
        window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    /** A tap on an alert opens its session; a tap on the services notification opens the Services screen. */
    private fun openFrom(intent: Intent?) {
        // MainActivity is exported: any app can send these extras, so each one is checked.
        intent?.let { sharedFrom(it, packageName) }?.let { Shared.waiting.value = it; intent.action = null }
        intent?.getStringExtra(Notify.EXTRA_SESSION)?.takeIf { SESSION_NAME.matches(it) }?.let {
            mttyd.attach(it)
            // A page, a file or a shell that a bubble asks for opens in its own way.
            if (listOf(EXTRA_OPEN_SHELL, EXTRA_SETTINGS_PAGE, EXTRA_OPEN_PATH).none(intent::hasExtra)) wantChat = it
        }
        if (intent?.getBooleanExtra(Notify.EXTRA_SERVICES, false) == true) wantServices = true
        // A new process has not read services.toml yet.
        intent?.getStringExtra(Notify.EXTRA_FIX)?.also { if (!app.services.loaded) app.services.reload() }?.let { id -> app.services.list.value.firstOrNull { it.id == id } }?.let { askToFix(app, it) }
        // A bubble asks the app to open a shell window in the folder of its chat (EXTRA_OPEN_SHELL).
        if (intent?.getBooleanExtra(EXTRA_OPEN_SHELL, false) == true) intent.getStringExtra(Notify.EXTRA_SESSION)?.takeIf { SESSION_NAME.matches(it) }?.let { wantShell = it }
        // A bubble asks the app to open a page of Settings (BubbleHost).
        intent?.getStringExtra(EXTRA_SETTINGS_PAGE)?.takeIf { it.length <= 64 }?.let { wantSettings = it }
        // A bubble asks the app to open a path of a chat link (BubbleActivity).
        intent?.getStringExtra(EXTRA_OPEN_PATH)?.takeIf { it.length <= 4096 }?.let {
            wantPath = Event.Opened(it, intent.getBooleanExtra(EXTRA_OPEN_DIR, false), intent.getIntExtra(EXTRA_OPEN_LINE, 0).takeIf { n -> n > 0 })
        }
    }

    private companion object { val SESSION_NAME = Regex("[\\w.-]{1,64}") }

    /** Set by a bubble: the next frame opens Settings on this page. */
    private var wantSettings by mutableStateOf<String?>(null)

    /** Set by an alert or a bubble: this chat opens, over whatever the app shows. */
    private var wantChat by mutableStateOf<String?>(null)

    /** Set by a bubble: the shell window of this chat opens (EXTRA_OPEN_SHELL). */
    private var wantShell by mutableStateOf<String?>(null)

    /** Set by a bubble: the next frame opens this path. */
    private var wantPath by mutableStateOf<Event.Opened?>(null)

    /** Set by the services notification: the next frame opens the Services screen. */
    private var wantServices by mutableStateOf(false)

    override fun onResume() {
        super.onResume()
        Motion.refreshReduced(this)
        app.foreground = true
        Notify.clearAlerts(this)
        // Android stopped mttyd while the child process limit is on: show the fix once for each kill.
        if (ChildLimit.takeUnseen(this)) wantSettings = ChildLimit.PAGE
    }

    override fun onStart() {
        super.onStart()
        mttyd.visible = true
        Notify.appOnScreen(this, true)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) mttyd.visible = false
        // The app left the screen (Home, another app), not a rotation: the open sessions float as bubbles.
        if (!isChangingConfigurations) Notify.appOnScreen(this, false)
    }

    override fun onPause() {
        app.foreground = false
        super.onPause()
    }
}

/**
 * The mark of the app: the cat-ear terminal window with prompt (art/icon.py). Matches the launcher, splash, and
 * notification icons.
 */
@Composable
internal fun LogoHead(height: Int, tint: Color = MaterialTheme.colorScheme.onSurface) {
    Image(
        painterResource(R.drawable.logo_head_cut), null,
        Modifier.size(height.dp),
        colorFilter = ColorFilter.tint(tint),
    )
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Main(
    mttyd: Mttyd, term: Term, hiddenModels: HiddenModels, launch: LaunchPrefs, window: SessionWindow,
    wantServices: Boolean = false, servicesOpened: () -> Unit = {},
    wantSettings: String? = null, settingsOpened: () -> Unit = {},
    wantShell: String? = null, shellOpened: () -> Unit = {},
    wantChat: String? = null, chatOpened: () -> Unit = {},
    wantPath: Event.Opened? = null, pathOpened: () -> Unit = {},
) {
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val connected by mttyd.connected.collectAsState()
    val sessions by mttyd.sessions.collectAsState()
    val current by mttyd.current.collectAsState()
    val wanted by mttyd.wanted.collectAsState()
    val chatAvailable by mttyd.chatAvailable.collectAsState()
    // The user asked for the terminal: one choice for the window (SessionWindow), so a tab switch keeps the terminal.
    var terminalWanted by window::terminalWanted
    val models by mttyd.models.collectAsState()
    // The accent of the terminal: the same effect as in a bubble.
    TermLookEffects(term)
    // The home is the Glass shell: Welcome first, then Chats, Storage and Settings.
    // An old "app_style" pref ("classic") is not read.
    val home = Screen.Glass
    // Glass: the page of the tab bar. It lives here, so it stays while a shared screen (About, Servers) covers Glass.
    // Saved state: a new activity (a font size or dark mode change) keeps the page and the open chat.
    // UiNav keeps the back stack of these places: Back goes where the user came from.
    val nav = androidx.compose.runtime.saveable.rememberSaveable(saver = UiNav.Saver) { UiNav(0, null) }
    var uiTab by nav::tab
    var uiChat by nav::chat
    // The first screen is the home: after the first install its empty state shows the first steps (choose agents, accounts).
    var screen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(home) }
    // The bottom bar: the chat, the terminal and the tools are pages beside each other. [nav] and [screen] own the page in view
    // ([place]); [slide] only moves the pages to it.
    val bar = AppTheme.bottomBar.value
    val place = when { screen == Screen.Main -> PAGE_TERMINAL; !nav.place.page -> PAGE_CHAT; else -> GLASS_TABS[uiTab].id }
    // The new chat page of Glass, and whether a start waits for its session ([Mttyd.newSession] names it; it opens when it shows up).
    val uiNewChat = nav.newChatState
    val uiOpening = remember { mutableStateOf(false) }
    val onStarted = remember { { mttyd.newSession.value = null; uiOpening.value = true } }
    // The folder that the home picks next (SessionNav.newChat); the home takes it.
    val newChatFolder = remember { mutableStateOf<String?>(null) }
    val uiResume = remember { mutableStateOf<HistoryEntry?>(null) }
    // Android ended the app for memory: say so once. The agents' chats are saved; the user starts them again.
    var killedNotice by remember { mutableStateOf(LowMemory.consume(appContext)) }
    if (killedNotice) AlertDialog(
        onDismissRequest = { killedNotice = false },
        title = { Text("Android stopped mtty") },
        text = { Text("The phone ran low on memory and closed the app. Your open chats reopen from saved history. Close other apps to avoid this.") },
        confirmButton = { UiAlertButton("OK", main = true) { killedNotice = false } },
    )
    // Linux does not start on this phone (the fastroot self test, Userland.selfTest): say why, and how to get the logs.
    val userland = (appContext as App).userland
    val startProblem by userland.startProblem.collectAsState()
    startProblem?.let { problem ->
        AlertDialog(
            onDismissRequest = { userland.startProblem.value = null },
            title = { Text("Linux did not start") },
            text = { Text("$problem\n\nAn Android update can cause this. Send the logs from Settings, Check & logs, so it can be fixed.") },
            confirmButton = { UiAlertButton("Close", main = true) { userland.startProblem.value = null } },
        )
    }
    // A newer release on GitHub: offered once, when the app comes to the front, at most every 30 minutes (AppUpdate). The Dev build does not check.
    AppUpdateOnStart()
    // The place in the Settings list: it stays while About or another screen covers Settings.
    val settingsScroll = androidx.compose.runtime.saveable.rememberSaveable(saver = androidx.compose.foundation.ScrollState.Saver) { androidx.compose.foundation.ScrollState(0) }
    var filesTarget by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = OpenedSaver) { mutableStateOf<Event.Opened?>(null) } // a file that an agent named: the viewer opens it
    var settingsStart by remember { mutableStateOf<String?>(null) } // The Settings page to open first: "accounts", "agents" or none
    val agentList by mttyd.agentSetup.agents.collectAsState()
    launch.agentCaps = { id -> agentList.firstOrNull { it.id == id }?.caps }
    LaunchedEffect(connected) { if (connected) { mttyd.send("history") } }
    val layout = rememberNavLayout(remember { appContext.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) })
    val sets = androidx.compose.foundation.pager.rememberPagerState { layout.sets.size }
    val slideScope = rememberCoroutineScope()
    // The top pages that show a page inside them (a setting, a server): it does not slide to the neighbour.
    val innerPage = remember { mutableStateMapOf<String, Boolean>() }
    val slide = if (bar) remember { PageSlide(slideScope, place) } else null
    // The terminal of the terminal page. It stays attached while the link follows a chat, so a page change never starts it again.
    var lastTerminal by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val terminalName = if (bar) frontTerminal(sessions, wanted, lastTerminal) else wanted
    // Before the first list of a new process there is no terminal to find: the saved one stays.
    val sessionsKnown by mttyd.sessionsKnown.collectAsState()
    if (bar && sessionsKnown) androidx.compose.runtime.SideEffect { lastTerminal = terminalName }
    val terminalSession = if (bar) sessions.firstOrNull { it.name == terminalName } else current
    // The screens slide over Main. While one covers Main fully, the terminal under it stops drawing. With the bar on the terminal is a page
    // of Glass.
    val shown = if (bar && screen == Screen.Main) Screen.Glass else screen
    val screens = androidx.compose.animation.core.updateTransition(shown, label = "screen")
    val covered = if (slide != null) !slide.inView(PAGE_TERMINAL) || screens.currentState != Screen.Glass && screens.targetState != Screen.Glass
        else screens.currentState != Screen.Main && screens.targetState != Screen.Main
    // A screen over Main takes the keyboard away from the terminal; so does a session change (a shell that exits).
    LaunchedEffect(screen) { if (screen != Screen.Main) term.hideKeyboard() }
    LaunchedEffect(terminalName) { term.hideKeyboard() }
    // The rule of the terminal is shared with the bubble (terminalShown).
    val terminal = if (bar) terminalName != null else terminalShown(current, chatAvailable)
    val snackbar = remember { SnackbarHostState() }

    // First connect: open the first session, or ask for a new one.
    LaunchedEffect(wanted) { wanted?.let { launch.saveSession(it) } }
    // A chat or the new chat (null) comes to the front. With the bar it is the first page, not a place over the page before it.
    val showChat = remember { { name: String? ->
        if (AppTheme.bottomBar.value) { uiTab = UiNav.ROOT.tab; if (screen == Screen.Main) screen = Screen.Glass }
        uiChat = name
    } }
    // A top page shows only with no chat and no New Chat over it.
    val openPage = remember { { id: String ->
        if (id == PAGE_CHAT) {
            // The page has the chat that it had before.
            val chat = nav.chatPage
            showChat(chat); uiNewChat.value = chat == null
        } else { uiChat = null; uiNewChat.value = false; uiTab = uiTabIndex(id) }
        screen = Screen.Glass
    } }
    val showSettings = remember { { name: String ->
        // With the bar on, a tool that is a page of Settings is a page of its own.
        val tool = if (AppTheme.bottomBar.value) SETTINGS_PAGES.entries.firstOrNull { it.value == name }?.key else null
        if (tool == null) settingsStart = name
        openPage(tool ?: "settings")
    } }
    // The services notification opens this page.
    LaunchedEffect(wantServices) { if (wantServices) { if (bar) openPage("servers") else screen = Screen.Services; servicesOpened() } }
    // What the shared session screen asks of the app: a file, Settings, and what to show when a session ends.
    val host = remember {
        object : SessionHost {
            override val tabs = true
            override val onOpenApp: (() -> Unit)? = null
            // Glass returns to its screens; the chat stays in History.
            override fun onClosed() { screen = Screen.Glass }
            // The session in front ended (the X button, or the agent exited): show another one, or the empty screen.
            // attach() drops the chat and usage of the ended session, as on every other switch.
            override fun onGone() {
                val open = mttyd.sessions.value
                val next = (open.firstOrNull { AppTheme.bottomBar.value && it.name == lastTerminal } ?: open.firstOrNull())?.name
                if (next != null) mttyd.attach(next) else mttyd.wanted.value = null
            }
            override fun openPath(opened: Event.Opened) {
                if (opened.dir) openSystemFiles(appContext, "linux") else { filesTarget = opened; screen = Screen.Viewer }
            }
            override fun openSettings(page: String) = showSettings(page)
        }
    }
    SessionGoneEffect(mttyd, wanted, host::onGone)
    SessionEvents(mttyd, window, snackbar, host)
    // Requests on connect (slash hints, models, agents) and the attach of the terminal: the same effect as in a bubble.
    // With the bar on, the link follows the chat and the terminal keeps its own session.
    SessionLinkEffects(mttyd, term, wanted, follow = bar, termView = !bar)
    // A Settings page from a bubble: Settings opens it.
    LaunchedEffect(wantSettings) { wantSettings?.let { host.openSettings(it); settingsOpened() } }
    LaunchedEffect(wantPath) { wantPath?.let { host.openPath(it); pathOpened() } }
    LaunchedEffect(sessions, connected) {
        if (connected && wanted == null && sessions.isNotEmpty()) mttyd.attach((sessions.firstOrNull { it.name == launch.lastSession } ?: sessions.first()).name)
    }
    val openChat = { name: String ->
        mttyd.attach(name)
        uiNewChat.value = false
        if (mttyd.sessions.value.firstOrNull { it.name == name }?.headless != false) { showChat(name); screen = Screen.Glass } else { terminalWanted = true; screen = Screen.Main }
    }
    // The Go plan models of OpenCode need the key before the first window. The model list loads once.
    LaunchedEffect(connected) { if (connected) mttyd.send("models", "harness" to "opencode") }
    LaunchedEffect(Unit) {
        mttyd.events.collect { e ->
            when (e) {
                // An open chat shows its errors over its chat box (SessionEvents). With no chat open they show here.
                is Event.Failed -> if (mttyd.errorScreens.get() == 0) launch { snackbar.showSnackbar(e.error) } // no wait: in the background a snackbar never ends, and the events behind it would be lost
                is Event.Opened -> {} // SessionEvents opens it
                is Event.Trashed -> launch { snackbar.showSnackbar("${e.name} moved to trash") }
                is Event.Cloned -> launch { snackbar.showSnackbar("${e.name} cloned") }
                is Event.Reported -> launch { snackbar.showSnackbar("Report saved: ${e.path}") }
                // App posts the notification. With the app in front, a chat that needs you and is not on screen says so here.
                is Event.Alert -> if (e.kind == "waiting" && appContext.foreground && !appContext.unread.isShown(e.session) && !(screen == Screen.Glass && uiChat == null && uiNewChat.value)) launch { // Home shows it as a card
                    val name = mttyd.sessions.value.firstOrNull { it.name == e.session }
                    if (snackbar.showSnackbar("${chatName(name, e.session)} needs you", actionLabel = "Open", withDismissAction = true) == androidx.compose.material3.SnackbarResult.ActionPerformed) openChat(e.session)
                }
                is Event.Uploaded -> {} // The session pane makes the chip
            }
        }
    }

    traceBegin("Main:terminal")
    val terminalOnScreen = terminal && terminalName != null
    // The terminal screen of a chat or a shell. Back returns to Glass. Settings, Files and Glass cover it: TalkBack must not read it then.
    // The ground is the base theme ground, as the Glass shell over it.
    // The sessions drawer of the chat and the terminal bars: a new chat or shell and the home pages open over any screen.
    var usageAll by remember { mutableStateOf(false) }
    // The shell waits for the new session, and opens it. With the bar on it is there under the terminal page too, so that page stays.
    val waitForNew = remember { { if (!(AppTheme.bottomBar.value && screen == Screen.Main)) screen = Screen.Glass } }
    val sessionNav = remember(mttyd, launch) {
        SessionNav(
            newChat = { folder ->
                // A new chat stays with the work on screen: the folder of the chat or the shell in front.
                val front = if (screen == Screen.Main) mttyd.wanted.value else uiChat
                newChatFolder.value = folder ?: mttyd.sessions.value.firstOrNull { it.name == front }?.path
                showChat(null); uiNewChat.value = true; screen = Screen.Glass
            },
            newShell = {
                onStarted()
                mttyd.send("new", "harness" to "shell", *launch.fields())
                waitForNew()
            },
            terminal = {
                if (AppTheme.bottomBar.value) {
                    // The page shows its terminal at once. With none open it waits there for a new one.
                    if (lastTerminal == null && !uiOpening.value) { onStarted(); mttyd.send("new", "harness" to "shell", *launch.fields()) }
                    terminalWanted = true; screen = Screen.Main
                } else {
                    val open = mttyd.sessions.value
                    val front = open.firstOrNull { it.name == uiChat }
                    val shell = front?.let { findShellOf(open, it) } ?: open.lastOrNull { it.window == "shell" }
                    if (shell != null) { mttyd.attach(shell.name); terminalWanted = true; screen = Screen.Main }
                    else { onStarted(); mttyd.send("new", "harness" to "shell", *launch.fields()); screen = Screen.Glass }
                }
            },
            openNew = { start -> onStarted(); start(); waitForNew() },
            page = openPage,
            // Settings, Advanced, KDE Plasma. It starts there with "Start when opened".
            desktop = {
                DesktopLaunch.request.value = true
                showSettings("Desktop")
            },
            // Servers is a top tab of the Glass shell.
            services = { openPage("servers") },
            close = { s -> mttyd.kill(s.name) },
            // The Glass home resumes it: a big chat asks first, a failed run opens read only. The place stays until the chat opens.
            resume = { e -> uiResume.value = e; waitForNew() },
            // The drawer tiles Scheduled and Tunnel: that Settings page, as the Desktop row.
            settings = showSettings,
            usage = { if (AppTheme.bottomBar.value) openPage("usage") else usageAll = true },
        )
    }
    // The terminal screen joins the composition the first time it shows, and then stays (a switch back to it is instant). At the
    // start Glass covers it, and its first composition made the first frames of the app slower.
    // The tab of a terminal shows that session here; a chat-only session goes to its Glass chat.
    // A terminal to a terminal slides as a chat switch does (SwitchMemory.shot); the tab order gives the side.
    val onTerminalTab = { s: Session ->
        if (!s.headless && terminalOnScreen && s.name != terminalSession?.name) window.switch.startTermSwitch(term.view, sessions.indexOf(s) > sessions.indexOfFirst { it.name == terminalSession?.name })
        if (s.headless) showChat(s.name)
        mttyd.attach(s.name)
        if (s.headless) screen = Screen.Glass
    }
    // The side menu holds every screen: the page on screen moves aside with it (SideMenuHost).
    val onMain = screen == Screen.Main
    val overlay = LocalOverlay.current
    val focus = LocalFocusManager.current
    val menu = rememberSideMenu()
    if (slide != null) {
        slide.spec = if (Motion.reduced()) androidx.compose.animation.core.snap() else UiMotion.tab()
        slide.pages = barPages(layout.sets.getOrElse(sets.currentPage) { layout.sets.first() })
        slide.can = {
            (screen == Screen.Glass || screen == Screen.Main) && (overlay?.covers ?: 0) == 0 && innerPage[place] != true && FormGuard.ask == null &&
                !(place == PAGE_TERMINAL && term.view.hasSelection)
        }
        slide.onHold = { focus.clearFocus(); term.hideKeyboard() }
        slide.open = { id -> if (id == PAGE_TERMINAL) { if (place != id) sessionNav.terminal() } else if (place != id) openPage(id) }
        LaunchedEffect(slide, place) {
            window.switch.tapped = null
            // The page comes back from the menu with the new page in place: one motion, not two.
            if (menu.shown) slide.jump(place) else slide.go(place)
            // A page of another set brings its set, so the mark has a place.
            val set = layout.sets.indexOfFirst { place in it }
            if (place !in slide.pages && set >= 0) sets.animateScrollToPage(set)
        }
        // mttyd sends one chat: that of the page in view. The chat is there as soon as its page comes in, and stays until it is out.
        val follows = if (slide.inView(PAGE_CHAT)) nav.chatPage else if (onMain) terminalName else null
        LaunchedEffect(follows) { if (follows != null) mttyd.attach(follows) }
    }
    SideMenuHost(
        menu, swipe = screen == Screen.Glass || screen == Screen.Main, sessionNav, sessions, current = if (onMain) terminalName else uiChat,
        page = place.takeIf { it != PAGE_CHAT && (bar || !onMain) }, slide = slide,
        onTab = { s -> if (onMain) onTerminalTab(s) else openChat(s.name) },
    ) {
    var terminalEver by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (onMain || screens.targetState == Screen.Main || slide?.inView(PAGE_TERMINAL) == true) terminalEver = true
    if (bar) LaunchedEffect(terminalName, connected, terminalEver) { if (connected && terminalEver && terminalName != null) term.show(terminalName) }
    // Before that, only its snackbar host is here: the errors with no chat open show on it.
    if (!terminalEver) Box(Modifier.fillMaxSize().sessionInsets(false)) { UiTheme(keepAccent = true) { UiSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter)) } }
    else androidx.compose.runtime.CompositionLocalProvider(LocalSessionNav provides sessionNav) {
    UiTheme(keepAccent = true) {
    // One size for the bar and the keyboard over it. Out of view the size stays, so the program in the terminal does not redraw.
    Column(
        Modifier.fillMaxSize().then(if (slide != null) Modifier.graphicsLayer { translationX = slide.place(PAGE_TERMINAL) * size.width } else Modifier)
            .then(if (screen != Screen.Main) Modifier.clearAndSetSemantics { } else Modifier).background(MaterialTheme.colorScheme.background)
            .sessionInsets(terminalOnScreen, bar = if (bar) UI_BOTTOM_BAR_HEIGHT else 0.dp, keyboard = !(bar && covered)),
    ) {
        SessionColumnContent(
            mttyd, term, launch, window, terminalName, terminal, snackbar, host,
            onTab = onTerminalTab,
            covered = covered, current = terminalSession,
        )
    }
    }
    }
    traceEnd()
    SessionSheets(mttyd, window, wanted)
    if (usageAll) UiTheme(keepAccent = true) { UsageAllPage(mttyd) { usageAll = false } }

    val screenBack = rememberBackPreview(screen != home, screen) { screen = home }
    // The terminal screen (opened from a Glass chat or a shell row) goes back to Glass. A terminal window has no Glass chat,
    // so Back leaves the chat too. With the bar on, Back goes to the page before the terminal.
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Main) { if (!bar) nav.leaveChat(); screen = Screen.Glass }
    // The terminal screen shows a terminal only. With no session, or when the user goes back to the chat (Continue in chat only,
    // Show chat), Glass shows again.
    // Both rules read the session list: "status" (current) comes in its own message, and a late one undid the switch.
    val wantedHeadless = sessions.firstOrNull { it.name == wanted }?.headless == true
    LaunchedEffect(screen, wanted, terminalWanted, wantedHeadless, terminalName, sessionsKnown, uiOpening.value) {
        // With the bar on, the page stays while it has a terminal or waits for one.
        if (bar) { if (sessionsKnown && screen == Screen.Main && terminalName == null && !uiOpening.value) openPage(PAGE_CHAT) }
        else if (screen == Screen.Main && (wanted == null || !terminalWanted)) screen = Screen.Glass
        else if (screen == Screen.Main && wantedHeadless) { uiChat = wanted; screen = Screen.Glass }
    }
    // Another app shared something: the home screen opens and takes it.
    val shared by Shared.waiting.collectAsState()
    LaunchedEffect(shared) { if (shared != null) sessionNav.newChat(null) }
    // An alert or a bubble opens its chat. After a cold start it waits for the session list.
    LaunchedEffect(wantChat, sessions) {
        if (sessions.none { it.name == wantChat }) return@LaunchedEffect
        openChat(wantChat!!)
        chatOpened()
    }
    // A bubble asked for the terminal of its chat: reuse existing shell tab if present, else open one.
    LaunchedEffect(wantShell, sessions) {
        val s = sessions.firstOrNull { it.name == wantShell } ?: return@LaunchedEffect
        shellOpened()
        val existing = findShellOf(sessions, s)
        if (existing != null) { mttyd.attach(existing.name); terminalWanted = true; screen = Screen.Main }
        else sessionNav.openNew { openShellOf(mttyd, s, launch) }
    }
    AccessReminder { host.openSettings("Permissions") }
    val order = mttyd.harness.collectAsState().value
    val hidden by hiddenModels.map.collectAsState()
    val shells by mttyd.shells.collectAsState()
    val goBack = { nav.back(sessions.map { it.name }.toSet()); Unit }
    val settingsScreen: @Composable (String?, androidx.compose.foundation.ScrollState, () -> Unit, (Boolean) -> Unit) -> Unit = { start, scroll, openMenu, onSubpage ->
        SettingsScreen(
            mttyd = mttyd,
            startPage = start,
            launch,
            shells,
            order.mapNotNull { h -> models[h]?.let { h to it } }.toMap(),
            hidden,
            hiddenModels::toggle,
            onKeys = { screen = Screen.Keys },
            onBack = { screen = home },
            listScroll = scroll,
            onMenu = openMenu,
            onSubpageChange = onSubpage,
            onStartUsed = { settingsStart = null },
            onExternalBack = goBack,
        )
    }
    // The top pages of Glass, by the ids of GLASS_TABS. Those from Usage on show only with the bar.
    val topPage: @Composable (String, () -> Unit) -> Unit = { id, openMenu ->
        val start = SETTINGS_PAGES[id]
        if (id == "servers") ServicesScreen(appContext.services, onMenu = openMenu, onSubpageChange = { innerPage[id] = it })
        else if (id == "settings") settingsScreen(settingsStart, settingsScroll, openMenu) { innerPage[id] = it }
        else if (id == "usage") androidx.compose.runtime.CompositionLocalProvider(LocalPageMenu provides openMenu) { UiTheme(keepAccent = true) { UsageAllPage(mttyd, goBack) } }
        else if (start != null) {
            androidx.compose.runtime.CompositionLocalProvider(LocalPageMenu provides openMenu) { settingsScreen(start, rememberScrollState(), openMenu) {} }
            // After the Back of Settings, so it wins: that one shows the list of Settings while the page leaves.
            androidx.activity.compose.BackHandler { FormGuard.ask?.invoke() ?: goBack() }
        }
    }
    val reducedMotion = Motion.reduced()
    // The tapped switch button, while the change between a Glass chat and its terminal runs. Reduce Motion keeps the fade.
    val switchOrigin = window.switch.tapped.takeIf { !reducedMotion && setOf(screens.currentState, screens.targetState) == setOf(Screen.Glass, Screen.Main) }
    LaunchedEffect(screens.currentState, screens.targetState) { if (screens.currentState == screens.targetState) window.switch.tapped = null }
    // The chat box is open to every screen: Files and the file viewer use it.
    val askAgent: ((String) -> Unit)? = wanted?.takeIf { w -> sessions.any { it.name == w && it.window != "shell" } }?.let { w ->
        { text: String -> window.of(w).draft = joinDraft(window.of(w).draft, text); showChat(w); filesTarget = null; screen = Screen.Glass }
    }
    // The saved state of the Glass screen (the open Settings page, its scroll) stays while Files or Servers covers
    // it: Back from a file that a Settings page opened returns to that page.
    val uiState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    androidx.compose.runtime.CompositionLocalProvider(LocalAskAgent provides askAgent, LocalSessionNav provides sessionNav) {
    screens.AnimatedContent(
        // Between two screens the ground is opaque: the push fades the old screen, and the session must not show through.
        if (covered) Modifier.background(MaterialTheme.colorScheme.background) else Modifier,
        transitionSpec = {
            val fwd = targetState.depth > initialState.depth
            // A chat to its terminal and back: the Glass screen opens a hole from the tapped button (switchReveal), no slide.
            if (switchOrigin != null) (androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None)
                .apply { targetContentZIndex = if (targetState == Screen.Glass) 1f else -1f }
            else if (targetState == Screen.Main || initialState == Screen.Main) UiMotion.pushTerminal(targetState == Screen.Main, reducedMotion)
            else UiMotion.push(fwd, reducedMotion)
        },
    ) { s ->
        // The hole grows while the Glass screen leaves for the terminal, and shrinks while it comes back. It extends the
        // screen change: the leaving screen stays until the hole is full.
        val reveal = if (s == Screen.Glass && switchOrigin != null) {
            val hole = transition.animateFloat({ UiMotion.reveal() }, label = "reveal") { if (it == androidx.compose.animation.EnterExitState.Visible) 0f else 1f }
            Modifier.switchReveal(switchOrigin, window.switch) { hole.value }
        } else Modifier
        // Only the active screen takes touches: an exiting screen must never block taps to the incoming screen underneath. The pages of
        // the bottom bar take their own: beside them is the terminal.
        Box(if (s == Screen.Main) Modifier else Modifier.fillMaxSize().then(reveal).backPreview(screenBack, s).then(if (s == shown && !(bar && s == Screen.Glass)) Modifier.blockTouches() else Modifier)) {
        when (s) {
            Screen.Main -> Box(Modifier.fillMaxSize())
            Screen.Glass -> uiState.SaveableStateProvider("glass") { UiShell(
                mttyd, launch, uiTab, chat = uiChat, onChat = showChat, nav = nav,
                onTerminal = { name ->
                    // Reuse an existing shell tab for this chat if one is open; otherwise open a fresh shell tab.
                    val s = sessions.firstOrNull { it.name == name }
                    if (s?.headless == true) {
                        val existing = findShellOf(sessions, s)
                        if (existing != null) { mttyd.attach(existing.name); terminalWanted = true; screen = Screen.Main }
                        else sessionNav.openNew { openShellOf(mttyd, s, launch) }
                    } else { mttyd.attach(name); terminalWanted = true; screen = Screen.Main }
                },
                onSettings = showSettings,
                window = window, snackbar = snackbar, newChatState = uiNewChat, opening = uiOpening, onStarted = onStarted, resuming = uiResume, newChatFolder = newChatFolder,
                slide = slide, front = place, bar = { if (slide != null) UiBottomBar(mttyd, layout, sets, slide, place, sessionNav) }, page = topPage,
            ) }
            Screen.Services -> ServicesScreen(appContext.services, onBack = { screen = home })
            Screen.Keys -> KeysScreen(launch.keys, onBack = { screen = home })
            Screen.Viewer -> filesTarget?.let { t ->
                // filesTarget stays: the screen still draws while it slides out. The next open sets it again.
                FileViewerScreen(mttyd, t.path, t.line, onBack = { screen = home })
            }
        }
        }
    }
    }
    }
}

/** Keeps the file of the viewer when Android makes the activity again. */
internal val OpenedSaver = androidx.compose.runtime.saveable.listSaver<Event.Opened?, Any?>(
    save = { o -> if (o == null) emptyList() else listOf(o.path, o.dir, o.line) },
    restore = { Event.Opened(it[0] as String, it[1] as Boolean, it[2] as Int?) },
)

/** Takes every touch, so a screen over Main does not pass a tap through to the terminal under it. */
internal fun Modifier.blockTouches() = pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }

/** The title of an open session is its menu: a tap opens it. [label] is the action label for screen readers. */
internal fun Modifier.sessionMenu(label: String, onOpen: () -> Unit) = clickable(role = Role.Button, onClickLabel = label, onClick = onOpen)

/** The name of the folder of a session for the title of the top bar: "mtty", or "~" for the home folder. Null with no path. */
internal fun folderName(path: String?): String? = when {
    path.isNullOrBlank() -> null
    path == "/root" -> "~"
    else -> path.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }
}

/** The second line of the top bar of a chat: the folder, after the [status] words when it has any. The title is on top ([chatTitle]). */
internal fun chatSubtitle(folder: String?, status: String?): String = listOfNotNull(status, folder?.ifBlank { null }).joinToString(" · ")

/** The first line of the chat bar: the title of the chat (the user asked: the title on top, the project under it). */
internal fun chatTitle(title: String?): String = title?.ifBlank { null } ?: "New Chat"

/** A path for the top bar: the home folder of the Linux system is "~". */
internal fun shortPath(path: String?): String = when {
    path.isNullOrBlank() -> ""
    path == "/root" -> "~"
    path.startsWith("/root/") -> "~" + path.removePrefix("/root")
    else -> path
}

@Composable
internal fun Chip(label: String, selected: Boolean, brand: String? = null, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    UiChip(label, selected, brand, icon, onClick = onClick)
}

/**
 * The keys a phone keyboard lacks, in two rows ([KeysTray]): Paste and the button that hides the keyboard join the upper one.
 * Ctrl, Alt and Shift hold for the next typed key; a double tap locks them ([Term.latch]).
 */
@Composable
internal fun KeysRow(term: Term, keys: List<KeyDef>) {
    val ctrl by term.ctrl.collectAsState()
    val alt by term.alt.collectAsState()
    val shift by term.shift.collectAsState()
    val locked by term.locked.collectAsState()
    val view = LocalView.current
    KeysTray(
        keys, latched = { k -> (k.latch == "ctrl" && ctrl) || (k.latch == "alt" && alt) || (k.latch == "shift" && shift) },
        locked = { k -> k.latch in locked },
        onPaste = term::paste,
        onHideKeyboard = {
            view.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(view.windowToken, 0)
        },
    ) { k -> if (k.latch != null) term.latch(k.latch) else if (k.combo != null) term.combo(k.combo) else term.type(keyBytes(k.send)) }
}

/**
 * The keys in a tray, rounded at the top: it reads as one panel under the terminal. A grid of [KeysLayout.perRow] equal columns and two rows:
 * the first line of [keys] stays in reach at the bottom, the rest is a strip over it that scrolls sideways. [picked]: the key that the
 * editor changes ([KeysScreen]).
 */
@Composable
internal fun KeysTray(
    keys: List<KeyDef>, latched: (KeyDef) -> Boolean = { false }, hold: (KeyDef) -> ((Boolean) -> Unit)? = { null },
    onPaste: (() -> Unit)? = null, onHideKeyboard: (() -> Unit)? = null, locked: (KeyDef) -> Boolean = { false },
    shape: androidx.compose.ui.graphics.Shape = Corners.tray, picked: KeyDef? = null, repeat: Boolean = true, onKey: (KeyDef) -> Unit,
) {
    val rest = keys.drop(KeysLayout.perRow)
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().glass(shape).padding(horizontal = KEY_GAP, vertical = Space.sm)) {
        val size = Modifier.size((maxWidth - KEY_GAP * (KeysLayout.perRow - 1)) / KeysLayout.perRow, KeysLayout.height.dp)
        val key: @Composable (KeyDef, Boolean) -> Unit = { k, strip ->
            // The key in work stays in view while it moves along the strip.
            val seen = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
            if (k == picked) LaunchedEffect(keys) { seen.bringIntoView() }
            KeyCap(k, size.bringIntoViewRequester(seen), latched(k) || k == picked, locked(k), hold(k), repeat && k.repeats(), strip) { onKey(k) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(KEY_GAP)) {
            if (rest.isNotEmpty() || onPaste != null || onHideKeyboard != null) Row(horizontalArrangement = Arrangement.spacedBy(KEY_GAP)) {
                val scroll = rememberScrollState()
                Row(Modifier.weight(1f).fadeEdges(scroll, horizontal = true).horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(KEY_GAP)) {
                    if (onPaste != null) KeyCap(PASTE_KEY, size, inStrip = true, onClick = onPaste)
                    rest.forEach { k -> androidx.compose.runtime.key(k) { key(k, true) } }
                }
                if (onHideKeyboard != null) KeyCap(HIDE_KEY, size, onClick = onHideKeyboard)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(KEY_GAP)) { keys.take(KeysLayout.perRow).forEach { k -> androidx.compose.runtime.key(k) { key(k, false) } } }
        }
    }
}

private val KEY_GAP = 5.dp
private val PASTE_KEY = KeyDef("Paste")
private val HIDE_KEY = KeyDef("Hide keyboard")

/** The keys that have an icon, by their label: the arrows of the font are thin and small. */
private val KEY_ICONS = mapOf(
    "↑" to Icons.Rounded.KeyboardArrowUp, "↓" to Icons.Rounded.KeyboardArrowDown,
    "←" to Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "→" to Icons.AutoMirrored.Rounded.KeyboardArrowRight,
    "⏎" to Icons.AutoMirrored.Rounded.KeyboardReturn, "⌫" to Icons.AutoMirrored.Rounded.Backspace, "Tab" to Icons.AutoMirrored.Rounded.KeyboardTab,
    PASTE_KEY.label to Icons.Rounded.ContentPaste, HIDE_KEY.label to Icons.Rounded.KeyboardHide,
)

/** The quiet color of a key: what it is for shows before its label is read. */
@Composable
private fun KeyKind.ink() = when (this) {
    KeyKind.Modifier -> uiPaletteOf().accentText
    KeyKind.Control -> Hue.Red.ink()
    KeyKind.Navigation -> Hue.Blue.ink()
    KeyKind.Plain -> uiPaletteOf().label
}

/**
 * One key: a cap that sinks under the finger and flashes its color ([KeyKind]). [lit]: a held Ctrl, Alt or Shift, filled with the accent; [locked]
 * adds a bar under the label. [inStrip]: the key is in a row that scrolls, so it acts when the finger lifts: a touch that starts a scroll types nothing.
 */
@Composable
internal fun KeyCap(k: KeyDef, modifier: Modifier, lit: Boolean = false, locked: Boolean = false, hold: ((Boolean) -> Unit)? = null, repeats: Boolean = false, inStrip: Boolean = false, onClick: () -> Unit) {
    val view = LocalView.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val click by androidx.compose.runtime.rememberUpdatedState(onClick)
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val p = uiPaletteOf()
    val kind = k.kind()
    val ink = if (lit) p.accentText else kind.ink()
    val cap = if (p.isDark) p.control else capColor().compositeOver(p.group)
    val fill by androidx.compose.animation.animateColorAsState(
        when {
            lit -> p.accent.copy(alpha = UiTokens.FILL)
            pressed -> ink.copy(alpha = UiTokens.FILL)
            kind == KeyKind.Plain -> Color.Transparent
            else -> ink.copy(alpha = UiTokens.TAG)
        }.compositeOver(cap),
        UiMotion.fade(if (pressed) Motion.PRESS else Motion.SMALL), label = "key",
    )
    val edge by androidx.compose.animation.animateColorAsState(if (lit) p.accent else p.accent.copy(alpha = 0f), UiMotion.fade(), label = "keyEdge")
    Box(
        modifier.pressScale(UiMotion.PRESS_BUTTON).clip(Corners.row).background(fill)
            .border(UiTokens.sheetBorderWidth, edge, Corners.row)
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
                        var typed = !inStrip
                        if (typed) { view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); click() }
                        val job = scope.launch { kotlinx.coroutines.delay(KEY_REPEAT_DELAY); typed = true; while (true) { click(); kotlinx.coroutines.delay(KEY_REPEAT_EVERY) } }
                        try {
                            if (tryAwaitRelease() && !typed) { view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); click() }
                        } finally { job.cancel(); source.emit(androidx.compose.foundation.interaction.PressInteraction.Release(press)) }
                    })
                } else Modifier.clickable(source, null) {
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onClick()
                },
            )
            .semantics {
                contentDescription = k.label; role = Role.Button
                if (locked) stateDescription = "Locked" else if (lit) stateDescription = "On"
            },
        contentAlignment = Alignment.Center,
    ) {
        val icon = KEY_ICONS[k.label]
        if (icon != null) Icon(icon, null, Modifier.size(UiTokens.compactMark), tint = ink)
        else Text(
            k.label,
            color = ink,
            // A symbol is large and in monospace; a word has to fit the column.
            style = if (k.label.length > 4) UiTokens.caption2 else if (k.label.length > 2) UiTokens.caption1 else UiTokens.body,
            fontWeight = if (k.label.length > 2) FontWeight.SemiBold else FontWeight.Medium,
            fontFamily = if (k.label.length > 2) FontFamily.Default else FontFamily.Monospace,
            maxLines = 1, softWrap = false,
        )
        if (locked) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = Space.xs).size(Space.lg, Space.xxs).clip(Corners.pill).background(ink))
    }
}

/** The user's GitHub repos from `gh repo list`. A tap clones the repo into ~/projects. */
@Composable
internal fun RepoSheet(mttyd: Mttyd, have: Set<String>, onDismiss: () -> Unit) {
    val repos by mttyd.repos.collectAsState()
    var filter by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { mttyd.send("repos") }
    // The sheet slides in once it is composed, and slides out before it leaves the composition.
    var shown by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val reduced = Motion.off()
    LaunchedEffect(Unit) { shown = true }
    LaunchedEffect(closing) {
        if (!closing) return@LaunchedEffect
        shown = false
        kotlinx.coroutines.delay(if (reduced) 0L else Motion.SCREEN.toLong())
        onDismiss()
    }
    UiSheet(shown, onDismiss = { closing = true }) { _ ->
        Column(Modifier.padding(horizontal = UiTokens.margin).padding(bottom = UiTokens.margin).verticalScroll(rememberScrollState())) {
            Text("Clone from GitHub", Modifier.padding(bottom = UiTokens.gap), style = UiTokens.headline, color = uiPaletteOf().label)
            UiField(filter, { filter = it }, Modifier.fillMaxWidth(), label = { Text("Filter") }, singleLine = true)
            Spacer(Modifier.height(UiTokens.gap))
            androidx.compose.animation.Crossfade(repos, animationSpec = UiMotion.fade(), label = "repos") { list ->
                if (list == null) UiSkeletonRows()
                else UiGroup {
                    list.filter { it.name.contains(filter, ignoreCase = true) }.forEach { r ->
                        row {
                            val cloned = r.name.substringAfter('/') in have
                            UiRow(
                                r.name,
                                detail = listOfNotNull(
                                    if (r.private) "private" else "public",
                                    if (cloned) "in ~/projects already" else null,
                                    r.description.ifBlank { null },
                                ).joinToString(" · "),
                                enabled = !cloned, copy = false,
                                onClick = { mttyd.send("project-clone", "repo" to r.name); onDismiss() },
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
