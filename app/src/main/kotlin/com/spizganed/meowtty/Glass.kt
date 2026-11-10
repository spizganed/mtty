package com.spizganed.meowtty

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource

/**
 * The Glass style, a second look of the app built from `docs/APPLE-HIG.md` and `docs/LIQUID-GLASS.md`. It shares no layout with the
 * Classic style: only the data (sessions, history) and the brand marks. Values that Apple gives are marked "Apple"; the rest is ours
 * and says so. This file is a preview: the glass here is a translucent fill with a light edge. A real blur of the content behind
 * needs more work (see the plan in docs/LIQUID-GLASS.md, Part B).
 */
object GlassTokens {
    /** Apple, HIG Typography: iOS text styles at the default size, in points (size, leading). Weights are Apple's. */
    val largeTitle = TextStyle(fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold)
    val title2 = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
    val headline = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal)
    val subhead = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal)
    val footnote = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal)
    val caption1 = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal)

    /** Apple, HIG Accessibility: a hit region is at least 44 x 44 pt. */
    val hit: Dp = 44.dp

    /** Ours: Apple gives no spacing values on these pages. One scale, used everywhere in Glass. */
    val margin: Dp = 16.dp
    val gap: Dp = 12.dp
    val rowHeight: Dp = 56.dp
    val groupRadius: Dp = 20.dp

    /** Ours: the colors. The content layer is solid. The glass layer is translucent over it. */
    val dark = Palette(
        content = Color(0xFF000000), group = Color(0xFF131315), label = Color(0xFFFFFFFF), secondary = Color(0x99EBEBF5),
        separator = Color(0x26FFFFFF), glass = Color(0x26FFFFFF), glassEdge = Color(0x66FFFFFF), accent = Color(0xFFFF9F0A),
    )
    val light = Palette(
        content = Color(0xFFF2F2F7), group = Color(0xFFFFFFFF), label = Color(0xFF000000), secondary = Color(0x993C3C43),
        separator = Color(0x4A3C3C43), glass = Color(0x99FFFFFF), glassEdge = Color(0xCCFFFFFF), accent = Color(0xFFC77700),
    )

    class Palette(
        val content: Color, val group: Color, val label: Color, val secondary: Color, val separator: Color,
        val glass: Color, val glassEdge: Color, val accent: Color,
    )
}

/** Glass motion. Springs for touch, tweens for fades. With the system animations off (Reduce Motion) nothing moves: every spec snaps. */
object GlassMotion {
    @Composable
    fun <T> press(): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (Motion.reduced()) androidx.compose.animation.core.snap() else androidx.compose.animation.core.spring(dampingRatio = 0.6f, stiffness = 700f)
    @Composable
    fun <T> fade(ms: Int = Motion.SMALL): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (Motion.reduced()) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(ms)
    @Composable
    fun <T> settle(): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (Motion.reduced()) androidx.compose.animation.core.snap() else androidx.compose.animation.core.spring(dampingRatio = 0.75f, stiffness = 380f)
}

/** The blur source of the screen: a glass element blurs what the content layer draws behind it. Null: a flat translucent fill. */
val LocalGlassHaze = compositionLocalOf<HazeState?> { null }

@Composable
internal fun glassPaletteOf() = if (MaterialTheme.colorScheme.background.red + MaterialTheme.colorScheme.background.green + MaterialTheme.colorScheme.background.blue < 1.5f) GlassTokens.dark else GlassTokens.light

/**
 * A glass element: a translucent fill, a thin light edge (brighter at the top left, as light on a curved edge) and a soft shadow.
 * Apple: glass is for the functional layer only (bars, controls, sheets), never for content. Use it on few elements.
 * [pressed] makes the fill a little stronger: the glass reacts to touch (Apple: interactive glass).
 */
@Composable
fun Modifier.glass(shape: Shape, pressed: Boolean = false): Modifier {
    val p = glassPaletteOf()
    val haze = LocalGlassHaze.current
    val press = if (pressed) 0.12f else 0f
    // With a blur source the fill is a light tint over the blurred content (the glass shows what is behind it); without, a flat fill.
    val fill = p.glass.copy(alpha = (p.glass.alpha + press).coerceAtMost(1f))
    val base = this
        .shadow(8.dp, shape, clip = false, ambientColor = Color.Black.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.25f))
        .clip(shape)
    return (if (haze != null) base.hazeEffect(haze) {
        blurRadius = 32.dp
        backgroundColor = p.content
        tints = listOf(HazeTint(p.glass.copy(alpha = p.glass.alpha * 0.5f + 0.04f + press)))
        noiseFactor = 0.03f
    } else base.background(fill))
        .border(BorderStroke(1.dp, Brush.linearGradient(listOf(p.glassEdge, p.glassEdge.copy(alpha = 0.08f)))), shape)
}

/** A round glass button with an icon. 44 dp: the smallest hit region of Apple. [label] is the accessibility label. */
@Composable
fun GlassIconButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, prominent: Boolean = false) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by androidx.compose.animation.core.animateFloatAsState(if (pressed) 0.9f else 1f, GlassMotion.press(), label = "press")
    Box(
        modifier.graphicsLayer { scaleX = scale; scaleY = scale }.size(GlassTokens.hit).glass(CircleShape, pressed).then(if (prominent) Modifier.background(glassPaletteOf().accent.copy(alpha = 0.85f)) else Modifier)
            .clickable(src, null, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(22.dp), tint = if (prominent) Color.Black else glassPaletteOf().label) }
}

/** One tab of the floating tab bar. */
data class GlassTab(val id: String, val label: String, val icon: ImageVector)

/**
 * The floating tab bar (Apple, HIG Tab bars): it floats above the content at the bottom, moves between top-level sections, shows a
 * label and a symbol for every tab, and never hides a tab. The selected tab is tinted. The search sits apart at the trailing end.
 */
@Composable
fun GlassTabBar(tabs: List<GlassTab>, selected: String, onSelect: (String) -> Unit, onSearch: () -> Unit, modifier: Modifier = Modifier) {
    val p = glassPaletteOf()
    // Apple's tab bars keep their label size from growing without end: the bar scales up to 1.2 times. Larger text goes to the content.
    val density = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, density.fontScale.coerceAtMost(1.2f))) {
    Row(
        modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = GlassTokens.margin, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).glass(RoundedCornerShape(50)).padding(4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            tabs.forEach { t ->
                val on = t.id == selected
                Column(
                    Modifier.weight(1f).heightIn(min = 56.dp).clip(RoundedCornerShape(50))
                        .background(androidx.compose.animation.animateColorAsState(if (on) p.label.copy(alpha = 0.16f) else Color.Transparent, GlassMotion.fade(), label = "tab").value)
                        .clickable(role = Role.Tab) { onSelect(t.id) },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Icon(t.icon, null, Modifier.size(24.dp), tint = androidx.compose.animation.animateColorAsState(p.label.copy(alpha = if (on) 1f else 0.7f), GlassMotion.fade(), label = "tabIcon").value)
                    Text(t.label, style = GlassTokens.caption1, color = p.label.copy(alpha = if (on) 1f else 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        GlassIconButton(Icons.Rounded.Search, "Search", onSearch, Modifier.size(56.dp))
    }
    }
}

/** What a row of the Chats list shows. */
private fun statusOf(s: Session): String = when {
    s.prompt != null || s.waiting != null -> "Waiting for you"
    s.busy -> "Working"
    else -> "Ready"
}

private fun agentName(window: String) = when (window) {
    "claude" -> "Claude Code"; "codex" -> "Codex"; "opencode" -> "OpenCode"; "pi" -> "Oh My Pi"
    "hermes" -> "Hermes"; "antigravity" -> "Antigravity"; "shell" -> "Shell"; else -> window
}

/**
 * The Glass preview. Layout from Apple: a large title that scrolls into a small one, a content layer of one grouped list on a solid
 * ground, a scroll edge fade under the floating glass bars, and a floating tab bar. Tabs other than Chats open the Classic screens.
 */
@Composable
fun GlassShell(
    agentd: Agentd, launch: LaunchPrefs, onBack: () -> Unit, onClassic: (String) -> Unit, onDesktop: () -> Unit,
    onHistory: () -> Unit, onFiles: () -> Unit, onSettings: () -> Unit,
) {
    val p = glassPaletteOf()
    val hazeState = remember { HazeState() }
    val sessions by agentd.sessions.collectAsState()
    var chatOf by remember { mutableStateOf<String?>(null) }
    var sheet by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var files by remember { mutableStateOf(false) }
    var tools by remember { mutableStateOf(false) }
    // The system Back key closes the top Glass screen first (a sheet closes itself, see GlassSheet).
    androidx.activity.compose.BackHandler(enabled = chatOf != null || history || files || tools) {
        when { chatOf != null -> chatOf = null; history -> history = false; tools -> tools = false; files -> files = false }
    }
    // After "Start" the new session shows up in the list: open its chat as soon as it does.
    var before by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(sessions, before) {
        val old = before ?: return@LaunchedEffect
        sessions.firstOrNull { it.name !in old }?.let { agentd.attach(it.name); chatOf = it.name; before = null }
    }
    // Settings, Appearance: "Glass blur" off gives the flat translucent fill (also the answer for a slow phone).
    val blurContext = androidx.compose.ui.platform.LocalContext.current
    val blurOn = remember { blurContext.getSharedPreferences("meowtty", android.content.Context.MODE_PRIVATE).getBoolean("glass_blur", true) }
    androidx.compose.runtime.CompositionLocalProvider(LocalGlassHaze provides (if (blurOn) hazeState else null)) {
        Box(Modifier.fillMaxSize().background(p.content)) {
            // A chat opens as a push: it slides in from the right, the list moves a quarter to the left (the same curve as the Classic screens).
            androidx.compose.animation.AnimatedContent(
                chatOf ?: if (history) "#history" else if (files) "#files" else if (tools) "#tools" else null, Modifier.fillMaxSize(),
                transitionSpec = { Motion.page(forward = targetState != null) }, label = "glassPush",
            ) { name ->
                when (name) {
                    null -> GlassChatList(agentd, onBack, onNew = { sheet = true }, onOpen = { agentd.attach(it); chatOf = it }, onHistory = { history = true }, onFiles = { files = true }, onTools = { tools = true }, onSettings)
                    "#history" -> GlassHistory(agentd, launch, onBack = { history = false }) { before = sessions.map { it.name }.toSet(); history = false }
                    "#files" -> GlassFiles(agentd, onBack = { files = false })
                    "#tools" -> GlassTools(agentd, onBack = { tools = false }, onDesktop = onDesktop)
                    else -> GlassChat(agentd, name, onBack = { chatOf = null }, onClassic = { onClassic(name) })
                }
            }
            GlassSheet(sheet, onDismiss = { sheet = false }) { expanded ->
                GlassNewChat(agentd, launch, expanded, onCancel = { sheet = false }) { before = sessions.map { it.name }.toSet(); sheet = false }
            }
        }
    }
}

/** The Chats tab: a large title, one list, the floating tab bar. */
@Composable
fun GlassChatList(
    agentd: Agentd, onBack: () -> Unit, onNew: () -> Unit, onOpen: (String) -> Unit,
    onHistory: () -> Unit, onFiles: () -> Unit, onTools: () -> Unit, onSettings: () -> Unit,
) {
    val p = glassPaletteOf()
    val sessions by agentd.sessions.collectAsState()
    val list = rememberLazyListState()
    val hazeState = LocalGlassHaze.current ?: remember { HazeState() }
    val collapsed by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 120 } }
    var tab by remember { mutableStateOf("chats") }
    var searching by remember { mutableStateOf(false) }
    var menuOf by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    val shown = remember(sessions, query) {
        sessions.filter { query.isBlank() || listOf(it.title, it.name, it.path, it.window).any { f -> f.contains(query, ignoreCase = true) } }
            .sortedBy { if (it.prompt != null || it.waiting != null) 0 else 1 } // the chats that wait for you come first
    }
    val tabs = remember {
        listOf(
            GlassTab("chats", "Chats", Icons.Rounded.Forum), GlassTab("history", "History", Icons.Rounded.Schedule),
            GlassTab("files", "Files", Icons.Rounded.Storage), GlassTab("tools", "Tools", Icons.Rounded.Extension), GlassTab("settings", "Settings", Icons.Rounded.Settings),
        )
    }
    Box(Modifier.fillMaxSize().background(p.content)) {
        // The content layer: solid, no glass. It runs under both bars (Apple: extend content under bars).
        LazyColumn(
            Modifier.fillMaxSize().hazeSource(hazeState), list,
            contentPadding = PaddingValues(start = GlassTokens.margin, end = GlassTokens.margin, top = 96.dp, bottom = 120.dp),
        ) {
            item {
                Text("Chats", Modifier.padding(top = GlassTokens.gap, bottom = GlassTokens.margin), style = GlassTokens.largeTitle, color = p.label)
            }
            if (searching) item(key = "search") {
                val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                Row(Modifier.fillMaxWidth().padding(bottom = GlassTokens.gap).glass(RoundedCornerShape(50)).padding(horizontal = GlassTokens.margin, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Search, null, Modifier.size(20.dp), tint = p.secondary)
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) Text("Search chats", style = GlassTokens.body, color = p.secondary)
                        androidx.compose.foundation.text.BasicTextField(
                            query, { query = it }, Modifier.fillMaxWidth().androidxFocus(focus), singleLine = true,
                            textStyle = GlassTokens.body.copy(color = p.label), cursorBrush = androidx.compose.ui.graphics.SolidColor(p.accent),
                        )
                    }
                }
            }
            if (shown.isEmpty()) item {
                Text(if (sessions.isEmpty()) "No chat is open. Tap + to start one." else "No chat matches.", style = GlassTokens.body, color = p.secondary, modifier = Modifier.padding(vertical = GlassTokens.margin))
            }
            itemsIndexed(shown, key = { _, s -> s.name }) { i, s ->
                Box(Modifier.animateItem(fadeInSpec = GlassMotion.fade(Motion.SCREEN), placementSpec = GlassMotion.settle(), fadeOutSpec = GlassMotion.fade())) {
                val shape = when {
                    shown.size == 1 -> RoundedCornerShape(GlassTokens.groupRadius)
                    i == 0 -> RoundedCornerShape(topStart = GlassTokens.groupRadius, topEnd = GlassTokens.groupRadius)
                    i == shown.lastIndex -> RoundedCornerShape(bottomStart = GlassTokens.groupRadius, bottomEnd = GlassTokens.groupRadius)
                    else -> RoundedCornerShape(0.dp)
                }
                Column(Modifier.fillMaxWidth().clip(shape).background(p.group)) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight).combinedClickable(onClick = { onOpen(s.name) }, onLongClick = { menuOf = s.name })
                            .padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        brandOfHarness(s.window)?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, p.accent, 24.dp); Spacer(Modifier.width(GlassTokens.gap)) }
                        Column(Modifier.weight(1f)) {
                            Text(s.title.ifBlank { s.name }, style = GlassTokens.body, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${agentName(s.window)} · ${s.path.substringAfterLast('/').ifEmpty { "root" }}", style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(statusOf(s), style = GlassTokens.footnote, color = if (statusOf(s) == "Waiting for you") p.accent else p.secondary)
                    }
                    if (i != shown.lastIndex) Box(Modifier.padding(start = GlassTokens.margin).fillMaxWidth().height(0.5.dp).background(p.separator))
                }
                // Apple: a context menu holds the actions of one item. "Close" removes the chat from the list; its history stays.
                androidx.compose.material3.DropdownMenu(menuOf == s.name, { menuOf = null }) {
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text("Close chat", color = Color(0xFFFF453A)) }, onClick = { menuOf = null; agentd.kill(s.name) },
                    )
                }
                }
            }
        }
        // The scroll edge effect: content fades under the bars, so the glass stays legible. Apple: instead of a solid color under controls.
        Box(Modifier.fillMaxWidth().height(72.dp).align(Alignment.TopCenter).background(Brush.verticalGradient(listOf(p.content.copy(alpha = 0.92f), p.content.copy(alpha = 0f)))))
        Box(Modifier.fillMaxWidth().height(96.dp).align(Alignment.BottomCenter).background(Brush.verticalGradient(listOf(p.content.copy(alpha = 0f), p.content.copy(alpha = 0.6f)))))
        // The top bar: glass buttons only, no bar background (Apple: reduce backgrounds). The title shrinks into the bar when it scrolls.
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = GlassTokens.margin, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(Icons.Rounded.Build, "Switch to the Classic style", onBack)
            Text(
                "Chats", Modifier.weight(1f).alpha(androidx.compose.animation.core.animateFloatAsState(if (collapsed) 1f else 0f, GlassMotion.fade(), label = "title").value).padding(horizontal = GlassTokens.gap),
                style = GlassTokens.headline, color = p.label, maxLines = 1,
            )
            GlassIconButton(Icons.Rounded.Add, "New chat", onNew, prominent = true)
        }
        GlassTabBar(
            tabs, tab,
            onSelect = { id -> tab = id; when (id) { "history" -> onHistory(); "files" -> onFiles(); "tools" -> onTools(); "settings" -> onSettings() } },
            onSearch = { searching = !searching; if (!searching) query = "" }, modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

private fun Modifier.androidxFocus(r: androidx.compose.ui.focus.FocusRequester) = this.then(Modifier.focusRequester(r))
