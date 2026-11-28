package com.spizganed.mtty

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * The top of a session in the Glass style, one row: the sessions button at the start (it opens [SessionsDrawer]), the title in a
 * glass capsule, then the round buttons. The chat ([GlassChat]) and its terminal ([GlassTerminalBar]) both draw it, at the same
 * place. A switch between them changes only the content and the bottom; this bar stays.
 * A swipe on the title moves to the next (left) or the previous (right) session, as the address bar of Safari.
 * No sessions button when [onTab] is null or [tabs] is empty (a bubble: one session for each bubble).
 */
@Composable
internal fun GlassSessionTop(
    title: String, sub: String, subColor: androidx.compose.ui.graphics.Color, brand: String?,
    titleLabel: String, onTitle: () -> Unit,
    tabs: List<Session>, current: String?, onTab: ((Session) -> Unit)?,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    menu: @Composable () -> Unit = {},
    leading: @Composable RowScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val p = glassPaletteOf()
    val here = tabs.indexOfFirst { it.name == current }
    fun by(step: Int) { tabs.getOrNull(here + step)?.let { onTab?.invoke(it) } }
    val switches = onTab != null && tabs.size > 1
    var drawer by remember { mutableStateOf(false) }
    // Ours: the bottom edge of this bar, so the switch reveal leaves it in place (SwitchMemory.keepTop). Only the bar in front writes it.
    val memory = LocalSwitchMemory.current
    Row(
        modifier.fillMaxWidth().onGloballyPositioned { if (active) memory.keepTop = it.boundsInRoot().bottom }
            .padding(horizontal = GlassTokens.margin, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GlassTokens.gap),
    ) {
        val swipe = with(LocalDensity.current) { GlassTokens.hit.toPx() }
        if (onTab != null && tabs.isNotEmpty()) GlassIconButton(Icons.Rounded.Menu, "Open sessions", { drawer = true })
        leading()
        Row(
            Modifier.weight(1f).heightIn(min = GlassTokens.hit).glass(RoundedCornerShape(50))
                .then(if (switches) Modifier.pointerInput(here, tabs.size) {
                    var dx = 0f
                    detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = { if (kotlin.math.abs(dx) > swipe) by(if (dx < 0) 1 else -1) }) { c, d -> c.consume(); dx += d }
                }.semantics {
                    customActions = listOfNotNull(
                        tabs.getOrNull(here + 1)?.let { CustomAccessibilityAction("Next chat") { by(1); true } },
                        tabs.getOrNull(here - 1)?.let { CustomAccessibilityAction("Previous chat") { by(-1); true } },
                    )
                } else Modifier)
                .sessionMenu(titleLabel, onTitle)
                .padding(start = GlassTokens.margin, end = GlassTokens.gap, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // The words take the free width and end in "…" when long. The chevron keeps its place at the end of the pill.
            Column(Modifier.weight(1f)) {
                menu()
                FadeText(title, "title", active, Modifier) { Text(it, style = GlassTokens.headline, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (sub.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    brand?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, p.secondary, 14.dp) }
                    val ink by androidx.compose.animation.animateColorAsState(subColor, GlassMotion.fade(), label = "subInk")
                    FadeText(sub, "sub", active, Modifier.weight(1f, fill = false)) { Text(it, style = GlassTokens.caption1, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
            // The chevron shows that the title opens the options.
            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(20.dp), tint = p.secondary)
        }
        actions()
    }
    if (drawer && onTab != null) SessionsDrawer(tabs, current, onTab) { drawer = false }
}

/** Ours: the width of the sessions drawer, and its share of the screen width at most. */
private val DRAWER_WIDTH = 320.dp
private const val DRAWER_SHARE = 0.85f

/**
 * What the sessions drawer offers besides the sessions: a new chat or shell, the pages of the home, the desktop, and a close for each
 * session. The app gives it ([MainActivity]); a bubble has no drawer. [page] takes the id of a top page ([GLASS_TABS]).
 */
internal class SessionNav(val newChat: () -> Unit, val newShell: () -> Unit, val page: (String) -> Unit, val desktop: () -> Unit, val close: (Session) -> Unit)

internal val LocalSessionNav = androidx.compose.runtime.staticCompositionLocalOf<SessionNav?> { null }

/**
 * The menu drawer: the one navigation of the app, from a chat, a terminal and every top page of the home. The open sessions in a
 * glass panel that slides in from the start edge over a dim screen. A tap on a session shows it and closes the panel; a tap on the
 * dim part or Back closes it. The panel also starts a chat or a shell, closes a session (two taps: the first arms the button) and
 * opens the top pages of the home ([SessionNav]); [page] is the top page on screen (it gets the check), null over a session.
 */
@Composable
internal fun SessionsDrawer(tabs: List<Session>, current: String?, onTab: (Session) -> Unit, page: String? = null, onClose: () -> Unit) {
    val nav = LocalSessionNav.current
    val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)
    val desktopRow = rememberPref(prefs, TABBAR_DESKTOP) { it.getBoolean(TABBAR_DESKTOP, false) }
    FadeDialog(onClose, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) { close ->
        val p = glassPaletteOf()
        val slide = remember { androidx.compose.animation.core.Animatable(-1f) }
        val enter = GlassMotion.settle<Float>()
        androidx.compose.runtime.LaunchedEffect(Unit) { slide.animateTo(0f, enter) }
        // The session whose close button waits for the second tap.
        var armed by remember { mutableStateOf<String?>(null) }
        // A floating panel, inset from the edges as the sidebar of iPadOS. Large glass (a sidebar) is more opaque (docs/LIQUID-GLASS.md).
        val shape = RoundedCornerShape(GlassTokens.groupRadius)
        Box(Modifier.fillMaxSize()) {
            // The dim part: a tap closes the drawer.
            Box(
                Modifier.fillMaxSize().background(GlassTokens.scrim)
                    .clickable(remember { MutableInteractionSource() }, null, role = Role.Button, onClick = close)
                    .semantics { contentDescription = "Close Sessions" },
            )
            Column(
                Modifier.fillMaxHeight().fillMaxWidth(DRAWER_SHARE).widthIn(max = DRAWER_WIDTH)
                    .graphicsLayer { translationX = slide.value * (size.width + GlassTokens.gap.toPx()) }
                    .statusBarsPadding().navigationBarsPadding().padding(start = 8.dp, top = 8.dp, bottom = 8.dp)
                    // A dialog window has no blur source: the ground of the app under a glass tint and edge.
                    .clip(shape).background(p.content).glass(shape)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = GlassTokens.margin),
                verticalArrangement = Arrangement.spacedBy(GlassTokens.gap),
            ) {
                Row(Modifier.padding(horizontal = GlassTokens.margin), verticalAlignment = Alignment.CenterVertically) {
                    Text("Sessions", Modifier.weight(1f), style = GlassTokens.title2, color = p.label)
                    if (nav != null) GlassIconButton(Icons.Rounded.Add, "New Chat", { close(); nav.newChat() })
                }
                if (tabs.isNotEmpty()) Box(Modifier.padding(horizontal = 8.dp)) {
                    GlassGroup {
                        tabs.forEach { s ->
                            val harness = s.window.takeIf { it != "shell" }
                            // The chat title first: chats of one folder differ only by it. Then the folder and the state.
                            val state = when { s.prompt != null -> "Waiting for you"; s.busy -> "Working"; else -> null }
                            val detail = listOfNotNull(shortPath(s.path).ifEmpty { null }, state).joinToString(" · ")
                            val title = if (harness == null) s.title.ifBlank { s.name } else s.title.ifBlank { "New chat" }
                            row {
                                GlassRow(
                                    title, detail = detail, copy = false,
                                    leading = {
                                        val brand = harness?.let(::brandOfHarness)
                                        if (brand != null && hasBrandIcon(brand)) BrandIcon(brand, if (s.name == current) p.accent else p.secondary, 24.dp)
                                        else Icon(Icons.Rounded.Terminal, null, Modifier.size(24.dp), tint = if (s.name == current) p.accent else p.secondary)
                                    },
                                    trailing = {
                                        if (s.name == current) Icon(Icons.Rounded.Check, "Shown now", Modifier.size(22.dp), tint = p.accent)
                                        if (nav != null) DrawerClose(title, armed == s.name) {
                                            if (armed == s.name) { armed = null; nav.close(s); if (s.name == current) close() } else armed = s.name
                                        }
                                    },
                                ) { close(); if (s.name != current) onTab(s) }
                            }
                        }
                    }
                }
                if (nav != null) Box(Modifier.padding(horizontal = 8.dp)) {
                    GlassGroup {
                        row { GlassRow("New Shell", icon = Icons.Rounded.Terminal) { close(); nav.newShell() } }
                        if (desktopRow) row { GlassRow("Desktop", icon = Icons.Rounded.DesktopWindows) { close(); nav.desktop() } }
                    }
                }
                if (nav != null) Box(Modifier.padding(horizontal = 8.dp)) {
                    GlassGroup {
                        // The top pages of the home. The page on screen has the check; a tap on it only closes the drawer.
                        GLASS_TABS.forEach { t ->
                            row {
                                GlassRow(
                                    t.label, icon = t.icon, copy = false,
                                    trailing = if (t.id == page) ({ Icon(Icons.Rounded.Check, "Shown now", Modifier.size(22.dp), tint = p.accent) }) else null,
                                    chevron = t.id != page,
                                ) { close(); if (t.id != page) nav.page(t.id) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The close button of a drawer row. The first tap arms it: it turns red and says "Close". The second tap closes the session, so
 * a stray tap does not end a working agent.
 */
@Composable
private fun DrawerClose(title: String, armed: Boolean, onClick: () -> Unit) {
    val p = glassPaletteOf()
    val ink by androidx.compose.animation.animateColorAsState(if (armed) MaterialTheme.colorScheme.error else p.secondary, GlassMotion.fade(), label = "closeInk")
    Box(
        Modifier.heightIn(min = GlassTokens.hit).widthIn(min = GlassTokens.hit).clip(RoundedCornerShape(50))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (armed) "Tap again to close $title" else "Close $title" },
        contentAlignment = Alignment.Center,
    ) {
        val inSpec = GlassMotion.fade<Float>()
        val outSpec = GlassMotion.fade<Float>()
        androidx.compose.animation.AnimatedContent(armed, label = "closeArm", transitionSpec = {
            androidx.compose.animation.fadeIn(inSpec) togetherWith androidx.compose.animation.fadeOut(outSpec) using androidx.compose.animation.SizeTransform(clip = false)
        }) { on ->
            if (on) Text("Close", Modifier.padding(horizontal = 8.dp), style = GlassTokens.footnote, color = ink)
            else Icon(Icons.Rounded.Close, null, Modifier.size(20.dp), tint = ink)
        }
    }
}

/**
 * The round "More" button at the end of a session bar: a menu with the actions that do not need a button of their own.
 * [content] gets `close` (it closes the menu) and `fromHere` (a switch between chat and terminal grows from this button).
 */
@Composable
internal fun GlassMoreButton(content: @Composable ColumnScope.(close: () -> Unit, fromHere: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var center by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val memory = LocalSwitchMemory.current
    Box(Modifier.onGloballyPositioned { center = it.boundsInRoot().center }) {
        GlassIconButton(Icons.Rounded.MoreHoriz, "More", { open = true })
        androidx.compose.material3.DropdownMenu(open, { open = false }) { content({ open = false }, { memory.tapped = center }) }
    }
}

/**
 * A label that cross-fades to its new words: a tab switch or a new model does not change it in one frame. The first words come
 * from the bar before ([SwitchMemory.words]), so a new screen fades from the old label. [key] names the label.
 */
@Composable
private fun FadeText(text: String, key: String, active: Boolean, modifier: Modifier, content: @Composable (String) -> Unit) {
    val memory = LocalSwitchMemory.current
    var shown by remember { mutableStateOf(memory.words[key] ?: text) }
    androidx.compose.runtime.LaunchedEffect(text) { shown = text }
    if (active) androidx.compose.runtime.SideEffect { memory.words[key] = text }
    val inSpec = GlassMotion.fade<Float>()
    val outSpec = GlassMotion.fade<Float>()
    androidx.compose.animation.AnimatedContent(
        shown, modifier, label = "fadeText",
        transitionSpec = { androidx.compose.animation.fadeIn(inSpec) togetherWith androidx.compose.animation.fadeOut(outSpec) using androidx.compose.animation.SizeTransform(clip = false) },
    ) { content(it) }
}

/** Ours: the longest shell name in the shells pill, in characters. */
internal const val SESSION_TAB_MAX = 24

/**
 * The top of the terminal screen in the Glass style: the same bar as the chat ([GlassSessionTop]). The title opens
 * the session menu (Close Chat, search). A session of the drawer shows in the terminal. No back button: system Back returns to Glass.
 */
@Composable
internal fun GlassTerminalBar(
    session: Session?, sessions: List<Session>, connected: Boolean, canChat: Boolean, usage: Usage?, headless: Boolean,
    onView: () -> Unit, onTerminal: () -> Unit, onUsage: () -> Unit, onClose: () -> Unit, onSearch: (() -> Unit)?, onTab: (Session) -> Unit,
    onOpenApp: (() -> Unit)? = null,
    onChatOnly: (() -> Unit)? = null,
    switchButton: Boolean = false,
) {
    val p = glassPaletteOf()
    var menu by remember { mutableStateOf(false) }
    val harness = session?.window?.takeIf { it != "shell" }
    val waiting = session?.prompt != null
    val sub = when {
        !connected -> "Not connected"
        // A shell: the title is its folder already.
        else -> if (harness == null) "Shell"
        // The same words as the chat: a switch changes nothing in the bar. The agent's own screen shows its model.
        else chatSubtitle(session?.title, waiting)
    }
    GlassSessionTop(
        title = (if (harness != null) folderName(session?.path) else null) ?: session?.title?.ifBlank { null } ?: session?.name ?: "mtty",
        sub = sub, subColor = if (!connected) MaterialTheme.colorScheme.error else if (waiting) p.accent else p.secondary,
        brand = harness?.let(::brandOfHarness), titleLabel = "Chat options", onTitle = { menu = true },
        tabs = sessions, current = session?.name, onTab = onTab,
        menu = { SessionMenu(menu, { menu = false }, if (harness != null) "Close Chat" else "Close Shell", onClose, onSearch, onChatOnly.takeUnless { switchButton }) },
    ) {
        // A bubble: the cat opens the app on this session (as in the bubble chat), before the usage ring.
        if (onOpenApp != null) GlassOpenAppButton(onOpenApp)
        // A shell window has no chat and no usage: no usage button.
        if (harness != null && (canChat || headless || usage != null)) GlassUsageButton(usage, onUsage)
        val terminal = headless && canOpenTerminal(session)
        val chatOnly = switchButton && onChatOnly != null
        if (terminal || canChat || chatOnly) GlassMoreButton { close, fromHere ->
            // A chat-only window has no terminal view of its own: this item starts the terminal in the same session.
            if (terminal) GlassMenuItem("Open in the Terminal", Icons.Rounded.Terminal) { close(); onTerminal() }
            if (canChat) GlassMenuItem("Show Chat", Icons.AutoMirrored.Rounded.Chat) { close(); fromHere(); onView() }
            // No chat view (the default): this item resumes the conversation in chat only.
            if (chatOnly) GlassMenuItem("Continue in Chat", Icons.AutoMirrored.Rounded.Chat) { close(); fromHere(); onChatOnly!!() }
        }
    }
}
