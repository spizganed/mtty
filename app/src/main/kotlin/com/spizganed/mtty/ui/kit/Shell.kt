package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material.icons.rounded.Close
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.selection.selectable
import kotlinx.coroutines.launch
import androidx.compose.animation.togetherWith
import androidx.compose.ui.geometry.Offset

/**
 * The Glass screen during a switch from [SwitchMemory.tapped]: a hole that grows from the tapped button shows the terminal under it.
 * [hole] goes from 0 (no hole) to 1 (the circle covers the screen).
 */
fun Modifier.switchReveal(origin: androidx.compose.ui.geometry.Offset, memory: SwitchMemory, hole: () -> Float): Modifier {
    var at = androidx.compose.ui.geometry.Offset.Zero
    return onGloballyPositioned { at = it.positionInRoot() }.drawWithContent {
        val h = hole()
        if (h <= 0f) { drawContent(); return@drawWithContent }
        val c = origin - at
        // The far corner sets the radius that covers the whole screen.
        val far = listOf(androidx.compose.ui.geometry.Offset.Zero, androidx.compose.ui.geometry.Offset(size.width, 0f),
            androidx.compose.ui.geometry.Offset(0f, size.height), androidx.compose.ui.geometry.Offset(size.width, size.height)).maxOf { (it - c).getDistance() }
        val path = androidx.compose.ui.graphics.Path().apply { addOval(androidx.compose.ui.geometry.Rect(c, far * h)) }
        // The top bar is the same on both screens: the hole opens only below it, and the bar cross-fades into the other
        // screen's bar (a new button icon, other words).
        val top = (memory.keepTop - at.y).coerceIn(0f, size.height)
        clipRect(top = top) { clipPath(path, androidx.compose.ui.graphics.ClipOp.Difference) { this@drawWithContent.drawContent() } }
        if (top > 0f) drawIntoCanvas { canvas ->
            canvas.saveLayer(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, top), androidx.compose.ui.graphics.Paint().apply { alpha = 1f - h })
            clipRect(bottom = top) { this@drawWithContent.drawContent() }
            canvas.restore()
        }
    }
}

/** One top page of the home: its id, its name and its icon in the menu drawer. */
data class UiTab(val id: String, val label: String, val icon: ImageVector)

/**
 * The top pages of the home, in the order of the menu drawer. Index 0 is the home screen ([UiNav] root):
 * Back from another page goes there. The chats have no page: they are in the drawer. The pages from "usage" on show only with the
 * bottom bar: without it Usage is a window of its own and the others open inside Settings.
 */
internal val GLASS_TABS = listOf(
    UiTab("home", "Chat", UiIcons.Chat),
    UiTab("servers", "Servers", UiIcons.Servers),
    UiTab("settings", "Settings", UiIcons.Settings),
    UiTab("usage", "Usage", UiIcons.Usage),
    UiTab("scheduled", "Scheduled", UiIcons.Clock),
    UiTab("desktop", "KDE Plasma", UiIcons.Desktop),
    UiTab("pc", "mtty Remote", UiIcons.Laptop),
    UiTab("tunnel", "Tunnels", UiIcons.Tunnel),
)

/** A chat of this many tokens or more asks before a send to a cold prompt cache (a resume, or a send after the cache expired): it sends them all again. */
const val BIG_CHAT_TOKENS = 100_000L

/** The agent of a window for a Glass row: "Claude Code" also for a second account ("claude_b"). Notifications use [agentName]. */
internal fun agentLabel(window: String) = when (brandOfHarness(window) ?: window) {
    "claudecode" -> "Claude Code"; "codex" -> "Codex"; "opencode" -> "OpenCode"; "omp" -> "Oh My Pi"; "pimono" -> "pi"
    "hermes" -> "Hermes"; "antigravity" -> "Antigravity"; "cursor" -> "Cursor"; "grok" -> "Grok"; "deepseek" -> "DeepSeek"; "shell" -> "Shell"; else -> window
}

/** The top page of the home with the id [id] ("home", "servers", "settings"). An unknown id gives the home. */
internal fun uiTabIndex(id: String) = GLASS_TABS.indexOfFirst { it.id == id }.coerceAtLeast(0)

/** Ours: a second Back on Welcome within this time closes the app. */
private const val EXIT_WINDOW_MS = 2000L

/**
 * The Glass home. One top page shows at a time ([GLASS_TABS]); the side menu ([SideMenu]) moves between them and opens the
 * sessions, the same menu as in a chat. A page change cross-fades. A chat opens as a push over the page. Welcome is the chat with no name ([newChat]): one [UiChat] shows it and every open chat. The system Back goes
 * to the place before ([UiNav]); on Welcome, a second Back closes the app.
 * [tab] and [chat] live in the caller, so the page stays when a shared screen (the file viewer) covers Glass. [page] draws a top page; it
 * gets the action that opens the side menu.
 * With the bottom bar on ([slide]) the chat and the top pages stand beside each other. Only the one or two in view compose. The terminal is
 * a page too, but the caller draws it under this shell, so nothing is drawn in its place. [front]: the page in view.
 */
@Composable
internal fun UiShell(
    mttyd: Mttyd, launch: LaunchPrefs, tab: Int, chat: String?, onChat: (String?) -> Unit, nav: UiNav,
    onTerminal: (String) -> Unit,
    onSettings: (String) -> Unit,
    window: SessionWindow, snackbar: androidx.compose.material3.SnackbarHostState,
    newChatState: androidx.compose.runtime.MutableState<Boolean>, opening: androidx.compose.runtime.MutableState<Boolean>, onStarted: () -> Unit,
    resuming: androidx.compose.runtime.MutableState<HistoryEntry?>, newChatFolder: androidx.compose.runtime.MutableState<String?>,
    slide: PageSlide?, front: String, bar: @Composable () -> Unit,
    page: @Composable (id: String, openMenu: () -> Unit) -> Unit,
) {
    val p = uiPaletteOf()
    val sessions by mttyd.sessions.collectAsState()
    // The open chat lives in the caller: it stays open while the terminal screen covers Glass. The new chat page and the
    // sessions that wait to open live there too: the sessions drawer starts them from any screen (SessionNav).
    var newChat by newChatState
    // A resume that waits for the size of its chat, and a big chat that asks first.
    var sizing by remember { mutableStateOf<HistoryEntry?>(null) }
    var bigChat by remember { mutableStateOf<Pair<HistoryEntry, ChatSize>?>(null) }
    val menu = LocalSideMenu.current
    val openMenu: () -> Unit = remember(menu) { { menu?.open() } }
    val reduced = Motion.reduced()
    // A change of the top page cross-fades.
    val pageIn = UiMotion.fade<Float>()
    val pageOut = UiMotion.fade<Float>()
    // Back goes to the place before (UiNav). On Welcome, the root, the first Back says so and a second one closes the app.
    val context = androidx.compose.ui.platform.LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current
    var exitArmed by remember { mutableStateOf(0L) }
    androidx.activity.compose.BackHandler(slide == null || front != PAGE_TERMINAL) {
        if (nav.back(sessions.map { it.name }.toSet())) return@BackHandler
        val now = android.os.SystemClock.uptimeMillis()
        if (now - exitArmed < EXIT_WINDOW_MS) activity?.moveTaskToBack(true)
        else { exitArmed = now; android.widget.Toast.makeText(context, "Press Back again to close mtty", android.widget.Toast.LENGTH_SHORT).show() }
    }
    // A chat that closed (Close Chat, or the agent exited) leaves the screen.
    val known by mttyd.sessionsKnown.collectAsState()
    val chatHere = if (slide == null) chat else nav.chatPage
    SessionGoneEffect(mttyd, chatHere) { chatHere?.let(nav::closed) }
    // After "Start" or a resume the new session shows up in the list: open its chat as soon as it does.
    var waiting by opening
    // A shell and an agent in a terminal window have no chat: they open in the terminal (the terminal screen). A chat-only agent
    // opens its chat.
    val noChat = { s: Session? -> s != null && !s.headless }
    // New Chat stays on screen until its session opens: then it turns into the chat ([UiNewChat], StartingChat).
    fun open(s: Session) { if (noChat(s)) onTerminal(s.name) else { mttyd.attach(s.name); onChat(s.name) }; newChat = false }
    // The session is the one that mttyd names in `created`: other sessions can come into the list in the wait.
    val created by mttyd.newSession.collectAsState()
    LaunchedEffect(sessions, created, waiting) {
        if (waiting) sessions.firstOrNull { it.name == created }?.let { waiting = false; open(it) }
    }
    // mttyd dropped or reported an error: the start failed.
    val linkUp by mttyd.connected.collectAsState()
    LaunchedEffect(linkUp) { if (!linkUp) waiting = false }
    LaunchedEffect(Unit) { mttyd.events.collect { if (it is Event.Failed) waiting = false } }
    // A run that never ran a turn opens read only with its error (T-29).
    var failedRun by remember { mutableStateOf<HistoryEntry?>(null) }
    // The chat that wakes: its name shows over the place on screen until it opens.
    var waking by remember { mutableStateOf<String?>(null) }
    val resume: (HistoryEntry) -> Unit = resume@{ e ->
        if (e.failed != null) { failedRun = e; return@resume }
        // A chat that runs already opens its session.
        sessions.firstOrNull { it.chat == e.id }?.let { open(it); return@resume }
        // First the size of the chat: a big one asks before it resumes (bigChat). mttyd answers at once; no answer in 2 s resumes.
        sizing = e
        waking = e.title.ifBlank { "the chat" }
        mttyd.chatSize.value = null
        mttyd.send("chat-size", "harness" to e.harness, "id" to e.id)
    }
    // An earlier chat that the menu drawer resumes (SessionNav.resume), from any screen.
    LaunchedEffect(resuming.value) { resuming.value?.let { resuming.value = null; resume(it) } }
    fun resumeNow(e: HistoryEntry) {
        onStarted()
        mttyd.send("new", "cwd" to e.cwd, "harness" to e.harness, "resume" to e.id, *(if (launch.headlessFor(e.harness)) arrayOf("headless" to true) else emptyArray()))
    }
    val sizeAnswer by mttyd.chatSize.collectAsState()
    LaunchedEffect(sizing, sizeAnswer) {
        val e = sizing ?: return@LaunchedEffect
        val s = sizeAnswer?.takeIf { it.id == e.id }
        if (s == null) { kotlinx.coroutines.delay(2000); if (sizing == e && mttyd.chatSize.value?.id != e.id) { sizing = null; resumeNow(e) }; return@LaunchedEffect }
        sizing = null
        // A big chat whose prompt cache expired re-sends all of its context at the full rate: it asks first.
        val cold = System.currentTimeMillis() - e.modified > PROMPT_CACHE_MS
        if (cold && (s.tokens ?: 0) >= BIG_CHAT_TOKENS) bigChat = e to s else resumeNow(e)
    }
    bigChat?.let { (e, s) ->
        ColdCacheDialog(
            s.tokens ?: 0,
            onFresh = {
                bigChat = null
                onStarted()
                mttyd.send("new", "cwd" to e.cwd, "harness" to e.harness, *(if (launch.headlessFor(e.harness)) arrayOf("headless" to true) else emptyArray()))
            },
            onResume = { bigChat = null; resumeNow(e) },
            onDismiss = { bigChat = null },
        )
    }
    Box(Modifier.fillMaxSize().then(if (slide == null) Modifier.background(p.content) else Modifier)) {
        // A switch between two open chats keeps the same UiChat (one content key for every chat): only its list slides,
        // the bar stays, its labels fade and its tab pill slides.
        fun isChat(n: String?) = n != null && n != NEW_CHAT
        val shown = if (newChat && chat == null) NEW_CHAT else chat
        // One UiChat for every chat and the new one.
        val chatView: @Composable (String, Dp) -> Unit = { name, barRoom ->
            UiChat(mttyd, window.of(if (name == NEW_CHAT) "" else name), snackbar, onTerminal = { onTerminal(name) }, onAccounts = { onSettings("opencode") }, onStarted = onStarted, bottomBarHeight = barRoom, onSwitch = { other, _ ->
                // A shell has no chat: its tab opens its terminal.
                if (noChat(sessions.firstOrNull { it.name == other })) onTerminal(other)
                else { Timing.start("switch:$other"); mttyd.attach(other); onChat(other); newChat = false }
            }, newChat = {
                newChat(mttyd, launch, window.newChat, sessions.map { it.path }.toSet(), onOpen = { n -> sessions.firstOrNull { it.name == n }?.let(::open) },
                    folder = newChatFolder, onStart = { waking = null; onStarted() })
            })
        }
        // A page keeps its state when it leaves the screen, and when the bar turns on under it (it moves to the other branch below).
        val kept = rememberSaveableStateHolder()
        val pageNow by rememberUpdatedState(page)
        val menuNow by rememberUpdatedState(openMenu)
        val pages = remember { HashMap<String, @Composable () -> Unit>() }
        fun pageOf(id: String) = pages.getOrPut(id) { movableContentOf { kept.SaveableStateProvider(id) { pageNow(id, menuNow) } } }
        if (slide != null) listOfNotNull(slide.from, slide.to).filter { it != PAGE_TERMINAL }.forEach { id ->
            key(id) {
                Box(Modifier.fillMaxSize().graphicsLayer { translationX = slide.place(id) * size.width }.background(p.content).blockTouches()) {
                    if (id == PAGE_CHAT) chatView(nav.chatPage ?: NEW_CHAT, UI_BOTTOM_BAR_HEIGHT)
                    else Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom).add(WindowInsets(bottom = UI_BOTTOM_BAR_HEIGHT - BAR_FADE)))) { pageOf(id)() }
                }
            }
        } else {
        // Without the bar a page that leaves starts new the next time.
        LaunchedEffect(tab, shown == null) { GLASS_TABS.forEachIndexed { i, t -> if (i != tab || shown != null) kept.removeState(t.id) } }
        androidx.compose.animation.AnimatedContent(
            shown, Modifier.fillMaxSize(),
            // A step back slides back, every other change slides forward (Storage from a chat is a step forward).
            // New Chat is one place with the home pages and with its chat: it turns into them in place, with no slide (the user
            // asked: one adaptable screen, not a jump to another screen).
            transitionSpec = {
                val morph = (initialState == NEW_CHAT && (targetState == null || isChat(targetState))) || (initialState == null && targetState == NEW_CHAT)
                // The page comes back from the menu with the new place on it: one motion, not two.
                (if (menu?.shown == true) androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
                else if (morph) UiMotion.morph() else UiMotion.push(forward = !nav.lastBack, reduced)).apply { targetContentZIndex = 1f }
            }, label = "uiPush",
            contentKey = { if (it != null) CHAT_PAGE else null },
        ) { name ->
            if (name != null) androidx.compose.runtime.CompositionLocalProvider(LocalSliding provides remember { { transition.currentState == androidx.compose.animation.EnterExitState.PreEnter } }) { chatView(name, 0.dp) }
            // The home is no page here (UiNav.newChat): it is empty only while a page fades out to it.
            else androidx.compose.animation.AnimatedContent(
                tab, Modifier.fillMaxSize(), label = "homePage",
                transitionSpec = { androidx.compose.animation.fadeIn(pageIn) togetherWith androidx.compose.animation.fadeOut(pageOut) },
            ) { i -> Box(Modifier.fillMaxSize()) { pageOf(GLASS_TABS[i].id)() } }
        }
        }
        // The messages of the home pages (Undo of a close, a trash, a clone). A chat shows them in its own host, over its composer.
        val barRoom = if (slide == null) 0.dp else UI_BOTTOM_BAR_HEIGHT
        if (front != PAGE_CHAT && front != PAGE_TERMINAL) UiSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = UiTokens.margin + barRoom))
        // A chat that wakes: the place on screen stays, and says what comes.
        androidx.compose.animation.AnimatedVisibility(
            waking != null && (sizing != null || waiting), Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = MENU_TOP + UiTokens.hit + UiTokens.gap, start = UiTokens.margin, end = UiTokens.margin),
            enter = androidx.compose.animation.fadeIn(UiMotion.fade()), exit = androidx.compose.animation.fadeOut(UiMotion.fade()),
        ) {
            Row(Modifier.glass(Corners.pill).padding(horizontal = UiTokens.margin, vertical = UiTokens.gap), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                UiSpinner()
                Text("Opening ${waking.orEmpty()}", Modifier.weight(1f, fill = false), style = UiTokens.subhead, color = p.label, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            slide != null && (LocalOverlay.current?.covers ?: 0) == 0, Modifier.align(Alignment.BottomCenter),
            enter = androidx.compose.animation.fadeIn(UiMotion.fade()), exit = androidx.compose.animation.fadeOut(UiMotion.fade()),
        ) { bar() }
        UiDialog(failedRun != null, onDismiss = { failedRun = null }) { failedRun?.let { UiFailedRun(it) } }
        // The first-start guide, once, over every page (Settings, Phone access opens it again).
        FirstStartGuideAuto(mttyd)
    }
}

/** The height of the bottom bar above the system navigation bar: the 44 dp tabs and the space over and under them. */
internal val UI_BOTTOM_BAR_HEIGHT = 64.dp
/** The top of the bar, where the page under it fades out. */
private val BAR_FADE = 12.dp

/** The drag of the bar changes its set only: at the last set it does not go on to the pages. */
private object StaysInBar : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = Offset(available.x, 0f)
}

/**
 * The bottom bar: the chat and the shortcuts of the user, in sets ([NavLayout.sets]). A swipe on the bar goes to the next set, and dots show
 * only when there are two or more. The bar is a box as the message box ([glass]). A soft pill is behind the page on screen, and it moves with the pages ([slide], [barMark]). A tap on
 * the lit one goes back, one step as the system Back. The keyboard covers the bar.
 */
@Composable
internal fun UiBottomBar(mttyd: Mttyd, layout: NavLayout, sets: PagerState, slide: PageSlide, front: String, nav: SessionNav) {
    val p = uiPaletteOf()
    val prefs = androidx.compose.ui.platform.LocalContext.current.let { c -> remember { c.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) } }
    val tools = remember(nav) { (menuTools(nav) + MenuTool(PAGE_CHAT, "Chats", UiIcons.Chat) { nav.page(PAGE_CHAT) }).associateBy { it.id } }
    val back = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    // A list scrolls out under the bar: the ground fades in over it.
    Box(
        Modifier.fillMaxWidth().drawBehind {
            val fade = BAR_FADE.toPx()
            drawRect(Brush.verticalGradient(listOf(p.content.copy(alpha = 0f), p.content), endY = fade), size = Size(size.width, fade))
            drawRect(p.content, Offset(0f, fade), Size(size.width, size.height - fade))
        }.navigationBarsPadding().height(UI_BOTTOM_BAR_HEIGHT),
    ) {
        HorizontalPager(sets, Modifier.fillMaxSize().padding(horizontal = UiTokens.margin, vertical = Space.xs).glass(Corners.pill).nestedScroll(StaysInBar), userScrollEnabled = layout.sets.size > 1) { i ->
            val ids = barPages(layout.sets.getOrElse(i) { emptyList() })
            Row(
                Modifier.fillMaxSize().padding(horizontal = Space.sm).drawBehind {
                    val (place, shows) = barMark(ids, slide.from, slide.to, slide.at)
                    if (shows <= 0f) return@drawBehind
                    val cell = size.width / ids.size
                    val pill = Size(minOf(UiTokens.tabPill.toPx(), cell), (UiTokens.hit - Space.xs).toPx())
                    drawRoundRect(p.accent.copy(alpha = UiTokens.SELECTED * shows), Offset(cell * (place + 0.5f) - pill.width / 2, (size.height - pill.height) / 2), pill, CornerRadius(pill.height / 2))
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ids.forEach { id ->
                    val t = tools[id] ?: return@forEach
                    val ink by androidx.compose.animation.animateColorAsState(if (slide.near == id) p.accentText else p.secondary, UiMotion.fade(), label = "tabTint")
                    Box(
                        Modifier.weight(1f).height(UiTokens.hit).pressScale(UiMotion.PRESS_PILL)
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Tab) {
                                val ask = FormGuard.ask
                                if (ask != null) ask() else if (front != id) t.go() else if (id != PAGE_CHAT) back?.onBackPressed()
                            }
                            .semantics { contentDescription = t.name; selected = front == id },
                        contentAlignment = Alignment.Center,
                    ) { ToolIcon(t, toolUsage(mttyd, prefs, t), ink) }
                }
            }
        }
        if (layout.sets.size > 1) Row(Modifier.align(Alignment.BottomCenter).padding(bottom = Space.xs + Space.xxs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            layout.sets.indices.forEach { i -> Box(Modifier.size(Space.xs).clip(CircleShape).background(if (i == sets.currentPage) p.label else p.edge)) }
        }
    }
}

/** A run that never ran a turn, read only: its first message, its folder and the error of the agent. */
@Composable
private fun UiFailedRun(e: HistoryEntry) {
    val p = uiPaletteOf()
    Column(Modifier.fillMaxWidth().padding(bottom = Space.xs)) {
        Text("Failed", Modifier.padding(bottom = UiTokens.gap), style = UiTokens.headline, color = MaterialTheme.colorScheme.error)
        UiGroup(footer = "Stopped before its first turn. Start a new chat.") {
            row { UiRow(e.title.ifBlank { "Chat" }, detail = "${agentLabel(e.harness)} · ${e.cwd} · ${ago(e.modified)}", copy = false) }
            row { UiRow(e.failed.orEmpty(), destructive = true, copy = false) }
        }
    }
}

/** The key of the New chat screen in the push of [UiShell]. No session has this name. */
private const val NEW_CHAT = "\u0000new"
/** The content key of every chat in the Glass shell: a switch between chats keeps one UiChat. */
private const val CHAT_PAGE = "\u0000chat"

/**
 * A choice chip in the Glass style: a grey capsule; the picked one is an accent wash. A chip names a thing (a chat tab, a folder and
 * its agent), so [label] keeps its spelling and goes through no title-style capitals. A pill that acts or opens a choice is a [UiPickPill].
 */
@Composable
internal fun UiChip(label: String, selected: Boolean, brand: String?, icon: ImageVector?, fill: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = uiPaletteOf()
    // Selected: an accent wash and accent text (the choice in use). Else grey.
    // Opaque: text that scrolls under a chip does not show through it.
    val bg by androidx.compose.animation.animateColorAsState(
        (if (selected) p.accent.copy(alpha = 0.22f) else p.label.copy(alpha = 0.12f)).compositeOver(p.content), UiMotion.fade(), label = "uiChip",
    )
    val ink by androidx.compose.animation.animateColorAsState(if (selected) p.accentText else p.label, UiMotion.fade(), label = "uiChipInk")
    val chipShape = Corners.pill
    Row(
        // [fill] false: the caller draws the ground (the session tabs slide one pill under them).
        modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.chip).clip(chipShape)
            .then(if (fill) Modifier.background(bg, chipShape) else Modifier)
            .selectable(selected, role = Role.RadioButton, onClick = onClick).padding(horizontal = UiTokens.margin),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (hasBrandIcon(brand)) BrandIcon(brand!!, ink, 16.dp) else if (icon != null) Icon(icon, null, Modifier.size(18.dp), tint = ink)
        Text(label, style = UiTokens.subhead.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal), color = ink, maxLines = 1)
    }
}

/**
 * The menu button of a page bar or a session bar: two lines with no ground, always the same (the user asked: no X).
 * It sinks back with its page when the menu opens.
 * [news]: the most urgent [ChatStatus] of the chats that are not on screen ([menuNews]), as a dot in its colour. Null: no dot.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun UiMenuIconButton(label: String, news: ChatStatus?, onHold: (() -> Unit)? = null, onClick: () -> Unit) {
    val p = uiPaletteOf()
    val dot = news?.let { statusColor(it) }
    val words = when (news) { ChatStatus.NeedsYou -> ", a chat needs you"; ChatStatus.Failed -> ", a chat failed"; ChatStatus.Done -> ", a chat is done"; else -> "" }
    Box(
        Modifier.pressScale().size(UiTokens.hit).clip(Corners.row)
            .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onHold, onLongClickLabel = onHold?.let { "Switch chat" }).semantics { contentDescription = label + words },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Canvas(Modifier.size(UiTokens.barIcon)) {
            val w = 2.dp.toPx()
            val gap = 3.5.dp.toPx()
            val half = size.width / 2 - w
            fun line(y: Float, end: Float) = drawLine(p.label, Offset(center.x - half, y), Offset(center.x + end, y), w, androidx.compose.ui.graphics.StrokeCap.Round)
            line(center.y - gap, half)
            line(center.y + gap, half * 0.2f)
        }
        if (dot != null) Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(Space.sm).clip(androidx.compose.foundation.shape.CircleShape).background(dot))
    }
}

/** The theme of mtty: the kit with the splash styles, the links and the menu button of this app. */
@Composable
fun MeowTheme(content: @Composable () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    remember { ChatLook.load(context) }
    KitTheme(
        ChatLook.PREFS,
        splash = {
            when (it) {
                ThemeMode.System -> R.style.Theme_mtty_System
                ThemeMode.Oled -> R.style.Theme_mtty
                ThemeMode.Dark -> R.style.Theme_mtty_Dark
                ThemeMode.Light -> R.style.Theme_mtty_Light
            }
        },
        // No app for a link shows a message, not a crash.
        onLink = { context, url -> openLink(context, url) },
    ) { androidx.compose.runtime.CompositionLocalProvider(LocalMenuButton provides { MenuButton(it) }, content = content) }
}

/** The menu button of a top page of the home: no session is in view, so every session with a new reply counts. */
@Composable
private fun MenuButton(onClick: () -> Unit) {
    val sessions by (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).mttyd.sessions.collectAsState()
    UiMenuIconButton("Open menu", menuNews(sessions, null), onClick = onClick)
}
