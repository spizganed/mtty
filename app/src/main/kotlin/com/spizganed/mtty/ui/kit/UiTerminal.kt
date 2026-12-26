package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material.icons.rounded.TextDecrease
import androidx.compose.material.icons.rounded.TextIncrease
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawBehind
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
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.Color

/**
 * The top of a session, one row: the menu button at the start (it opens the [SideMenu]), the title as plain text, then the
 * buttons. The chat ([UiChat]) and its terminal ([UiTerminalBar]) both draw it, at the same
 * place. A switch between them changes only the content and the bottom; this bar stays.
 * A swipe on the title moves to the next (left) or the previous (right) session, as the address bar of Safari.
 * No menu button in a bubble ([LocalSideMenu] is null there): it shows one session.
 */
@Composable
internal fun UiSessionTop(
    title: String, sub: String, subColor: androidx.compose.ui.graphics.Color, brand: String?,
    titleLabel: String, onTitle: () -> Unit,
    tabs: List<Session>, current: String?, onTab: ((Session) -> Unit)?,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    menu: @Composable () -> Unit = {},
    leading: @Composable RowScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val p = uiPaletteOf()
    val here = tabs.indexOfFirst { it.name == current }
    fun by(step: Int) { tabs.getOrNull(here + step)?.let { onTab?.invoke(it) } }
    val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)
    val holds = rememberPref(prefs, SwitchWays.HOLD) { SwitchWays.on(it, SwitchWays.HOLD) }
    val switches = onTab != null && tabs.size > 1 && rememberPref(prefs, SwitchWays.TITLE) { SwitchWays.on(it, SwitchWays.TITLE) }
    val sideMenu = LocalSideMenu.current
    // Ours: the bottom edge of this bar, so the switch reveal leaves it in place (SwitchMemory.keepTop). Only the bar in front writes it.
    val memory = LocalSwitchMemory.current
    Row(
        modifier.fillMaxWidth().onGloballyPositioned { if (active) memory.keepTop = it.boundsInRoot().bottom }
            .padding(horizontal = UiTokens.margin, vertical = MENU_TOP),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap),
    ) {
        val swipe = with(LocalDensity.current) { UiTokens.hit.toPx() }
        if (sideMenu != null) Box(if (holds) Modifier.quickHold(sideMenu) else Modifier) { UiMenuIconButton("Open menu", menuNews(tabs, current), onHold = if (holds) ({ sideMenu.quick = true }) else null, onClick = sideMenu::open) }
        leading()
        Row(
            Modifier.weight(1f).pressScale(UiMotion.PRESS_CARD).heightIn(min = UiTokens.hit).clip(RoundedCornerShape(UiTokens.buttonRadius))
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
                // A title and a detail line fill the hit height cleanly, with the agent badge on the left.
                .padding(horizontal = Space.xs, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            brand?.takeIf { hasBrandIcon(it) }?.let {
                Box(
                    Modifier.size(28.dp).clip(RoundedCornerShape(9.dp)).background(p.label.copy(alpha = 0.08f)),
                    contentAlignment = Alignment.Center,
                ) { BrandIcon(it, p.label, 16.dp) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                menu()
                FadeText(title, "title", active, Modifier) { Text(it, style = UiTokens.headline, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (sub.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (brand != null) ProjectIconAt(tabs.firstOrNull { it.name == current }?.path, UiTokens.detailIcon)
                    val ink by androidx.compose.animation.animateColorAsState(subColor, UiMotion.fade(), label = "subInk")
                    FadeText(sub, "sub", active, Modifier.weight(1f, fill = false)) { Text(it, style = UiTokens.caption1, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), content = actions)
    }
}


/**
 * What the sessions drawer offers besides the sessions: a new chat or shell, the pages of the home, the desktop, a close for each
 * session, and the wake of an earlier chat ([resume]). The app gives it ([MainActivity]); a bubble has no drawer. [page] takes
 * the id of a top page ([GLASS_TABS]).
 */
internal class SessionNav(
    /** Opens the home to start a chat in [folder]. Null: the folder of the chat on screen, else the last one. */
    val newChat: (folder: String?) -> Unit, val newShell: () -> Unit, val page: (String) -> Unit, val desktop: () -> Unit, val services: () -> Unit,
    /** [start] makes a new session (a shell, a sign-in window); the app opens it as soon as the session list has it. */
    val openNew: (start: () -> Unit) -> Unit,
    val close: (Session) -> Unit,
    val resume: (HistoryEntry) -> Unit,
    /** Opens a Settings page by its name ("Schedules", "Tunnel"). Null: the drawer shows no shortcut for it. */
    val settings: ((String) -> Unit)? = null,
    /** Opens the Usage screen. Null: the drawer shows no Usage shortcut. */
    val usage: (() -> Unit)? = null,
)

internal val LocalSessionNav = androidx.compose.runtime.staticCompositionLocalOf<SessionNav?> { null }

/**
 * The open sessions in the order of the drawer, by [ChatStatus]. Inside a rank the order of mttyd stays (the order they opened).
 */
internal fun activeOrder(sessions: List<Session>, unread: Set<String>): List<Session> = sessions.sortedBy { s -> chatStatus(s, s.name in unread) }

/**
 * The button of a drawer row that puts the chat to sleep (a shell closes). The first tap arms it, the second does it, so
 * a stray tap does not end a working agent.
 */
@Composable
internal fun DrawerClose(title: String, armed: Boolean, shell: Boolean, onClick: () -> Unit) {
    val p = uiPaletteOf()
    val ink by androidx.compose.animation.animateColorAsState(if (armed) MaterialTheme.colorScheme.error else p.secondary, UiMotion.fade(), label = "closeInk")
    Box(
        Modifier.pressScale().heightIn(min = UiTokens.hit).widthIn(min = UiTokens.hit).clip(Corners.pill)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (shell) (if (armed) "Tap again to close $title" else "Close $title") else if (armed) "Tap again to put $title to sleep" else "Put $title to sleep" },
        contentAlignment = Alignment.Center,
    ) {
        val inSpec = UiMotion.fade<Float>()
        val outSpec = UiMotion.fade<Float>()
        androidx.compose.animation.AnimatedContent(armed, label = "closeArm", transitionSpec = {
            androidx.compose.animation.fadeIn(inSpec) togetherWith androidx.compose.animation.fadeOut(outSpec) using androidx.compose.animation.SizeTransform(clip = false)
        }) { on ->
            if (on) Text(if (shell) "Close" else "Sleep", Modifier.padding(horizontal = 8.dp), style = UiTokens.footnote, color = ink)
            else Icon(if (shell) Icons.Rounded.Close else UiIcons.Sleep, null, Modifier.size(20.dp), tint = ink)
        }
    }
}

/**
 * The round "More" button at the end of a session bar: a menu with the actions that do not need a button of their own.
 * [content] gets `close` (it closes the menu) and `fromHere` (a switch between chat and terminal grows from this button).
 */
@Composable
internal fun UiMoreButton(content: @Composable ColumnScope.(close: () -> Unit, fromHere: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var center by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val memory = LocalSwitchMemory.current
    Box(Modifier.onGloballyPositioned { center = it.boundsInRoot().center }) {
        UiIconButton(Icons.Rounded.MoreHoriz, "More", { open = true })
        UiDropdownMenu(open, { open = false }) { content({ open = false }, { memory.tapped = center }) }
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
    val swap = UiMotion.swap()
    androidx.compose.animation.AnimatedContent(
        shown, modifier, label = "fadeText",
        transitionSpec = { swap },
    ) { content(it) }
}

/** Ours: the longest shell name in the shells pill, in characters. */
internal const val SESSION_TAB_MAX = 24

/**
 * The top of the terminal screen in the Glass style: the same bar as the chat ([UiSessionTop]). The title opens
 * the session menu (Close Chat, search). A terminal window is a plain terminal: the bar has no way to a chat view.
 * No back button: system Back returns to Glass.
 */
@Composable
internal fun UiTerminalBar(
    session: Session?, sessions: List<Session>, connected: Boolean, usage: Usage?, headless: Boolean,
    onUsage: () -> Unit, onClose: () -> Unit, onSearch: (() -> Unit)?, onTab: (Session) -> Unit,
    onCloseTab: (String) -> Unit, onZoom: (Int) -> Unit,
    onNewTab: (() -> Unit)? = null,
    onOpenApp: (() -> Unit)? = null,
) {
    val p = uiPaletteOf()
    var menu by remember { mutableStateOf(false) }
    // The terminal of a session shows its replies too: it is read.
    SeenEffect(session?.name)
    val harness = session?.window?.takeIf { it != "shell" }
    val status = session?.let { chatStatus(it, false) } ?: ChatStatus.Idle
    val sub = when {
        !connected -> "Not connected"
        // A shell: the title is its folder already.
        else -> if (harness == null) "Shell"
        // The same words as the chat: a switch changes nothing in the bar. The agent's own screen shows its model.
        else chatSubtitle(folderName(session?.path), session?.let { statusWords(it, status) })
    }
    // The other terminals of the chat or the folder of this shell, and the chat it belongs to.
    val base = session?.name?.substringBefore("-shell")
    val shell = session != null && harness == null
    val parentChat = if (shell) sessions.firstOrNull { it.name == base && it.window != "shell" } else null
    val shellTabs = if (shell) sessions.filter {
        it.window == "shell" && (it.name == "$base-shell" || it.name.startsWith("$base-shell-") || it.path == session?.path)
    } else emptyList()
    Column(Modifier.fillMaxWidth()) {
        UiSessionTop(
            title = if (harness != null) chatTitle(session?.title) else session?.title?.ifBlank { null } ?: session?.name ?: "mtty",
            sub = sub, subColor = if (!connected) MaterialTheme.colorScheme.error else statusColor(status),
            brand = harness?.let(::brandOfHarness), titleLabel = "Chat options", onTitle = { menu = true },
            tabs = sessions, current = session?.name, onTab = onTab,
            menu = { SessionMenu(menu, { menu = false }, if (harness != null) "Put to Sleep" else "Close Shell", onClose, onSearch, parentChat?.let { { onTab(it) } }) },
        ) {
            UiIconButton(Icons.Rounded.TextDecrease, "Smaller text", { onZoom(-1) })
            UiIconButton(Icons.Rounded.TextIncrease, "Larger text", { onZoom(1) })
            if (onNewTab != null) UiIconButton(Icons.Rounded.Add, "New terminal", onNewTab)
            // A bubble: the cat opens the app on this session (as in the bubble chat), before the usage ring.
            if (onOpenApp != null) UiOpenAppButton(onOpenApp)
            // A shell window has no chat and no usage: no usage button.
            if (harness != null && (headless || usage != null)) UiUsageButton(usage, onUsage)
        }
        // One terminal needs no strip: its chat is in the title menu.
        if (shellTabs.size > 1) Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin).padding(bottom = Space.xs),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (parentChat != null) TabPill("← Chat", false, { onTab(parentChat) })
            shellTabs.forEachIndexed { i, tab ->
                val active = tab.name == session?.name
                TabPill("Tab ${i + 1}", active, { if (!active) onTab(tab) }) {
                    // The tab in front closes: its neighbour shows first, so the terminal screen stays.
                    if (active) onTab(shellTabs.getOrNull(i + 1) ?: shellTabs[i - 1])
                    onCloseTab(tab.name)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(UiTokens.hairline).background(p.separator))
    }
}

/** A tab of the terminal strip. [onClose]: the small x at its end. */
@Composable
private fun TabPill(label: String, active: Boolean, onClick: () -> Unit, onClose: (() -> Unit)? = null) {
    val p = uiPaletteOf()
    val ink = if (active) p.accentText else p.secondary
    Row(
        Modifier.pressScale().height(UiTokens.chip).clip(Corners.pill).background(if (active) p.accent.copy(alpha = UiTokens.BUTTON_ACCENT) else p.control)
            .clickable(role = Role.Button, onClick = onClick).padding(start = Space.md, end = if (onClose == null) Space.md else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = UiTokens.footnote, color = ink, maxLines = 1)
        if (onClose != null) Box(
            Modifier.size(UiTokens.chip).clip(Corners.pill).clickable(role = Role.Button, onClick = onClose).semantics { contentDescription = "Close $label" },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Close, null, Modifier.size(UiTokens.pillIcon), tint = ink) }
    }
}
