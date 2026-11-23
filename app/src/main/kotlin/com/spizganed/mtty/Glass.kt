package com.spizganed.mtty

import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.SmartToy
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectable
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import androidx.compose.animation.togetherWith
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.core.VisibilityThreshold
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource

/**
 * The Glass style, the look of the app, built from `docs/APPLE-HIG.md` and `docs/LIQUID-GLASS.md`. Values that Apple gives are
 * marked "Apple"; the rest is ours and says so. Was: two styles, Glass and Classic (Material). Is: Glass only. An old `app_style`
 * pref ("classic") is not read: the app opens Glass.
 */
object GlassTokens {
    /** Ours: the alpha of the accent behind selected text. Light enough that the text stays legible. */
    const val SELECTION_ALPHA = 0.35f
    /** Apple, HIG Typography: iOS text styles at the default size, in points (size, leading). Weights are Apple's. */
    val largeTitle = TextStyle(fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold)
    val title2 = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
    val headline = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal)
    val subhead = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal)
    val footnote = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal)
    val caption1 = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal)
    val caption2 = TextStyle(fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.Normal)

    /** Apple, HIG Accessibility: a hit region is at least 44 x 44 pt. */
    val hit: Dp = 44.dp

    /** Ours: the height of a chip (the chat tabs). Lower than [hit] so a row of tabs takes less room; the chips are wide. */
    val chip: Dp = 34.dp

    /** Ours: Apple gives no spacing values on these pages. One scale, used everywhere in Glass. */
    val margin: Dp = 16.dp
    val gap: Dp = 12.dp
    val rowHeight: Dp = 56.dp
    val groupRadius: Dp = 20.dp
    val fieldRadius: Dp = 12.dp

    /** Ours, from the look of iOS (Apple gives no numbers): the switch, and the width of an alert. */
    val switchWidth: Dp = 51.dp
    val switchHeight: Dp = 31.dp
    val alertWidth: Dp = 300.dp

    /** Ours: the colors. The content layer is solid. The glass layer is translucent over it. */
    /** OLED: pure black ground. */
    val dark = Palette(
        content = Color(0xFF000000), group = Color(0xFF131315), label = Color(0xFFFFFFFF), secondary = Color(0x99EBEBF5),
        separator = Color(0x26FFFFFF), glass = Color(0x26FFFFFF), glassEdge = Color(0x66FFFFFF), accent = Color(0xFFFF9F0A), onAccent = Color(0xFF000000),
        green = Color(0xFF30D158),
    )
    /** Dark: the grey ground of iOS dark mode, elevated (system background 1C1C1E, secondary 2C2C2E). */
    val grey = Palette(
        content = Color(0xFF1C1C1E), group = Color(0xFF2C2C2E), label = Color(0xFFFFFFFF), secondary = Color(0x99EBEBF5),
        separator = Color(0x33FFFFFF), glass = Color(0x26FFFFFF), glassEdge = Color(0x66FFFFFF), accent = Color(0xFFFF9F0A), onAccent = Color(0xFF000000),
        green = Color(0xFF30D158),
    )
    val light = Palette(
        content = Color(0xFFF2F2F7), group = Color(0xFFFFFFFF), label = Color(0xFF000000), secondary = Color(0x993C3C43),
        separator = Color(0x4A3C3C43), glass = Color(0x99FFFFFF), glassEdge = Color(0xCCFFFFFF), accent = Color(0xFFC77700), onAccent = Color(0xFF000000),
        green = Color(0xFF34C759), accentText = Color(0xFF9A5C00),
    )

    class Palette(
        val content: Color, val group: Color, val label: Color, val secondary: Color, val separator: Color,
        val glass: Color, val glassEdge: Color, val accent: Color, val onAccent: Color,
        /** Apple system green: the color of a switch that is on. */
        val green: Color,
        /** The accent for text (inline code, file names, links): 4.5:1 on the ground. The plain accent is enough on dark. */
        val accentText: Color = accent,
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
    /** A close: shorter than [settle], no overshoot, and it speeds up as it goes (an exit leaves fast). */
    @Composable
    fun <T> collapse(): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (Motion.reduced()) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(Motion.SMALL, easing = androidx.compose.animation.core.FastOutLinearInEasing)

    /** Ours: the spring of a push and of a tab change. No overshoot, so a screen stops at its edge; it keeps the speed of the finger. */
    private const val PUSH_STIFFNESS = 300f


    /** The spring of the switch between a chat and its terminal ([switchReveal]): the push spring, on a 0..1 value. */
    fun reveal(): androidx.compose.animation.core.FiniteAnimationSpec<Float> =
        androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = PUSH_STIFFNESS, visibilityThreshold = 0.001f)

    /** The spring that moves the tab pages when a tab is tapped. */
    fun <T> tab(): androidx.compose.animation.core.AnimationSpec<T> = androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = PUSH_STIFFNESS)

    /**
     * A push (a chat, a Settings page): the new screen slides in over the old one, which moves 30 % to the side and dims a little.
     * A spring, not a fixed curve, so the motion stays smooth when it is cut short. [reduced]: a cross fade instead of a slide.
     */
    /** The edges of the tab pill: the leading edge moves fast, the trailing edge follows, so the pill stretches on the way. */
    fun lensLead() = androidx.compose.animation.core.spring<Float>(dampingRatio = 0.8f, stiffness = 500f)
    fun lensTrail() = androidx.compose.animation.core.spring<Float>(dampingRatio = 0.85f, stiffness = 220f)

    /** The slide of a switch between two open chats: the content moves a full page, as a pager. [switchSlide] is shared, so the bar can cancel it. */
    val switchSlide = androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = PUSH_STIFFNESS, visibilityThreshold = androidx.compose.ui.unit.IntOffset.VisibilityThreshold)
    fun switch(forward: Boolean, reduced: Boolean): androidx.compose.animation.ContentTransform {
        if (reduced) return push(forward, true)
        val enter = androidx.compose.animation.slideInHorizontally(switchSlide) { w -> if (forward) w else -w }
        val exit = androidx.compose.animation.slideOutHorizontally(switchSlide) { w -> if (forward) -w else w }
        return (enter togetherWith exit).apply { targetContentZIndex = 1f }
    }

    fun push(forward: Boolean, reduced: Boolean): androidx.compose.animation.ContentTransform {
        if (reduced) return androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(Motion.SMALL)) togetherWith
            androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(Motion.SMALL))
        val slide = androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = PUSH_STIFFNESS, visibilityThreshold = androidx.compose.ui.unit.IntOffset.VisibilityThreshold)
        val dim = androidx.compose.animation.core.spring<Float>(dampingRatio = 1f, stiffness = PUSH_STIFFNESS)
        val enter = androidx.compose.animation.slideInHorizontally(slide) { w -> if (forward) w else -w * 3 / 10 } +
            (if (forward) androidx.compose.animation.EnterTransition.None else androidx.compose.animation.fadeIn(dim, initialAlpha = 0.6f))
        val exit = androidx.compose.animation.slideOutHorizontally(slide) { w -> if (forward) -w * 3 / 10 else w } +
            (if (forward) androidx.compose.animation.fadeOut(dim, targetAlpha = 0.6f) else androidx.compose.animation.ExitTransition.None)
        return (enter togetherWith exit).apply { targetContentZIndex = if (forward) 1f else -1f }
    }
}

/**
 * Gives the Material controls the Glass look: the Glass palette as the color scheme, Glass type and shapes. [MeowTheme] wraps
 * every screen in it.
 */
@Composable
fun GlassTheme(keepAccent: Boolean = false, content: @Composable () -> Unit) {
    val p = glassPaletteOf()
    // Remember the scheme: ColorScheme compares by identity, so a new copy on each recomposition redraws every reader below.
    // Was: a new copy each time, and the Glass chat list flashed at each tool call. Is: one scheme while the base, palette and accent stay.
    val base = MaterialTheme.colorScheme
    val cs = remember(base, p, keepAccent) { base.copy(
        background = p.content, onBackground = p.label, surface = p.group, onSurface = p.label, onSurfaceVariant = p.secondary,
        surfaceVariant = p.group, surfaceContainerLowest = p.group, surfaceContainerLow = p.group, surfaceContainer = p.group,
        surfaceContainerHigh = p.group, surfaceContainerHighest = p.group,
        // Apple keeps the accent for the one prominent action: the shared controls (switches, sliders, filled buttons) are neutral.
        // [keepAccent]: the terminal screen keeps the accent on its buttons, links and ring.
        primary = if (keepAccent) p.accent else p.label, onPrimary = if (keepAccent) Color.Black else p.content, secondaryContainer = p.label.copy(alpha = 0.16f), onSecondaryContainer = p.label,
        outline = p.separator, outlineVariant = p.separator,
    ) }
    val t = MaterialTheme.typography
    val type = t.copy(
        bodyLarge = GlassTokens.body, bodyMedium = GlassTokens.subhead, bodySmall = GlassTokens.footnote,
        titleLarge = GlassTokens.title2, titleMedium = GlassTokens.headline, titleSmall = GlassTokens.subhead.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = GlassTokens.headline, labelMedium = GlassTokens.footnote, labelSmall = GlassTokens.caption1,
    )
    val shapes = MaterialTheme.shapes.copy(
        extraLarge = RoundedCornerShape(GlassTokens.groupRadius), large = RoundedCornerShape(GlassTokens.groupRadius),
        extraSmall = RoundedCornerShape(GlassTokens.fieldRadius), small = RoundedCornerShape(GlassTokens.fieldRadius),
    )
    MaterialTheme(colorScheme = cs, typography = type, shapes = shapes) {
        // The cursor handles and the selected text are in the accent everywhere in Glass (Apple: the tint color).
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.foundation.text.selection.LocalTextSelectionColors provides androidx.compose.foundation.text.selection.TextSelectionColors(p.accent, p.accent.copy(alpha = GlassTokens.SELECTION_ALPHA)),
            content = content,
        )
    }
}

/** The blur source of the screen: a glass element blurs what the content layer draws behind it. Null: a flat translucent fill. */
val LocalGlassHaze = compositionLocalOf<HazeState?> { null }

/** The fill of a key cap. Glass paints a tray and its caps in one colour, so a cap gets a wash of the label colour. */
@Composable
internal fun capColor(): Color = glassPaletteOf().label.copy(alpha = 0.14f)

@Composable
internal fun glassPaletteOf(): GlassTokens.Palette {
    // The app theme sets the Material background: OLED is pure black, Dark is grey, Light is light. System follows the phone.
    val bg = MaterialTheme.colorScheme.background
    return when {
        bg.red + bg.green + bg.blue >= 1.5f -> GlassTokens.light
        bg == GlassTokens.dark.content || bg == Color.Black -> GlassTokens.dark
        bg == GlassTokens.grey.content -> GlassTokens.grey
        else -> GlassTokens.grey
    }
}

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
fun GlassIconButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by androidx.compose.animation.core.animateFloatAsState(if (pressed) 0.9f else 1f, GlassMotion.press(), label = "press")
    Box(
        modifier.graphicsLayer { scaleX = scale; scaleY = scale }.size(GlassTokens.hit).glass(CircleShape, pressed)
            .clickable(src, null, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(22.dp), tint = glassPaletteOf().label) }
}

/** A [GlassIconButton] that switches between a chat and its terminal: a tap records its center in the [SwitchMemory] of the window. */
@Composable
fun GlassSwitchButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    var center by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val memory = LocalSwitchMemory.current
    GlassIconButton(
        icon, label, { memory.tapped = center; onClick() },
        Modifier.onGloballyPositioned { center = it.boundsInRoot().center },
    )
}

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
        // screen's bar (a new button icon, other words). Was: the bar changed at the end in one frame (a flash).
        val top = (memory.keepTop - at.y).coerceIn(0f, size.height)
        clipRect(top = top) { clipPath(path, androidx.compose.ui.graphics.ClipOp.Difference) { this@drawWithContent.drawContent() } }
        if (top > 0f) drawIntoCanvas { canvas ->
            canvas.saveLayer(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, top), androidx.compose.ui.graphics.Paint().apply { alpha = 1f - h })
            clipRect(bottom = top) { this@drawWithContent.drawContent() }
            canvas.restore()
        }
    }
}

/** One tab of the floating tab bar. */
data class GlassTab(val id: String, val label: String, val icon: ImageVector)

/** The top-level sections of the Glass style, in the order of the tab bar and the pages. */
private val GLASS_TABS = listOf(
    GlassTab("chats", "Chats", Icons.Rounded.Forum), GlassTab("history", "History", Icons.Rounded.Schedule),
    GlassTab("storage", "Storage", Icons.Rounded.Storage), GlassTab("tools", "Tools", Icons.Rounded.Extension), GlassTab("settings", "Settings", Icons.Rounded.Settings),
)

/** The pref of Settings, Appearance: true puts the Desktop in place of Search at the end of the tab bar. */
const val TABBAR_DESKTOP = "tabbar_desktop"

/** A saved chat of this many tokens or more asks before a resume: the next message sends them all again. */
const val BIG_CHAT_TOKENS = 100_000L

/** The index of the Settings tab, for callers that open Settings. */
val GLASS_SETTINGS_TAB = GLASS_TABS.indexOfFirst { it.id == "settings" }


/** Ours: the height of the floating tab bar with its outer padding. A page keeps this much free at its foot. */
val GlassTabBarHeight: Dp = 80.dp

/**
 * The floating tab bar (Apple, HIG Tab bars): it floats above the content at the bottom, moves between top-level sections, shows a
 * label and a symbol for every tab, and never hides a tab. One lens marks the selected tab. It follows [position] (the page and the
 * part of the next page in view), so it slides with the finger while the pages swipe. The last item of the same capsule is
 * Search, or the Desktop when [desktopButton] is on (Settings, Appearance).
 */
@Composable
fun GlassTabBar(tabs: List<GlassTab>, position: () -> Float, onSelect: (Int) -> Unit, desktopButton: Boolean, onButton: () -> Unit, modifier: Modifier = Modifier) {
    val p = glassPaletteOf()
    val selected by remember { derivedStateOf { kotlin.math.round(position()).toInt() } }
    // Apple's tab bars keep their label size from growing without end: the bar scales up to 1.2 times. Larger text goes to the content.
    val density = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, density.fontScale.coerceAtMost(1.2f))) {
    Row(
        modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = GlassTokens.margin, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).glass(RoundedCornerShape(50)).padding(4.dp)) {
            // The last item (Search or Desktop) has the width and the look of a tab: a symbol and a label.
            val w = maxWidth / (tabs.size + 1)
            Box(
                Modifier.matchParentSize().wrapContentWidth(Alignment.Start)
                    .offset { IntOffset((w.toPx() * position()).roundToInt(), 0) }
                    .width(w).clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.16f)),
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                tabs.forEachIndexed { i, t ->
                    Column(
                        Modifier.weight(1f).heightIn(min = 56.dp).clip(RoundedCornerShape(50))
                            .selectable(selected == i, role = Role.Tab) { onSelect(i) }
                            .graphicsLayer { alpha = 0.7f + 0.3f * (1f - kotlin.math.abs(i - position()).coerceAtMost(1f)) },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                    ) {
                        // The tab on screen is in the accent (Apple: the selected tab takes the tint).
                        val ink = if (selected == i) p.accent else p.label
                        Icon(t.icon, null, Modifier.size(24.dp), tint = ink)
                        Text(t.label, style = GlassTokens.caption1, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Column(
                    Modifier.weight(1f).heightIn(min = 56.dp).clip(RoundedCornerShape(50)).combinedClickable(role = Role.Button, onClick = onButton)
                        .semantics(mergeDescendants = true) { contentDescription = if (desktopButton) "Open the desktop" else "Search chats" },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Icon(if (desktopButton) Icons.Rounded.DesktopWindows else Icons.Rounded.Search, null, Modifier.size(24.dp), tint = p.label)
                    Text(if (desktopButton) "Desktop" else "Search", style = GlassTokens.caption1, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    }
}

/**
 * A search field (Apple, Search fields): a glass capsule with a magnifier, a placeholder and a clear button. [focus] puts the
 * cursor in it once.
 */
@Composable
internal fun GlassSearchField(query: String, onQuery: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String = "Search", focus: Boolean = false) {
    val p = glassPaletteOf()
    val requester = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(focus) { if (focus) runCatching { requester.requestFocus() } }
    Row(modifier.fillMaxWidth().glass(RoundedCornerShape(50)).padding(horizontal = GlassTokens.margin, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Search, null, Modifier.size(20.dp), tint = p.secondary)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text(placeholder, style = GlassTokens.body, color = p.secondary)
            androidx.compose.foundation.text.BasicTextField(
                query, onQuery, Modifier.fillMaxWidth().androidxFocus(requester).semantics { contentDescription = placeholder }, singleLine = true,
                textStyle = GlassTokens.body.copy(color = p.label), cursorBrush = androidx.compose.ui.graphics.SolidColor(p.accent),
            )
        }
        if (query.isNotEmpty()) GlassClear { onQuery("") }
    }
}

/** What a row of the Chats list shows. */
private fun statusOf(s: Session): String = when {
    s.external -> OUTSIDE_LABEL
    s.prompt != null || s.waiting != null -> "Waiting for you"
    s.busy -> "Working"
    else -> "Ready"
}

/** The agent of a window for a Glass row: "Claude Code" also for a second account ("claude_b"). Notifications use [agentName]. */
internal fun agentLabel(window: String) = when (brandOfHarness(window) ?: window) {
    "claude" -> "Claude Code"; "codex" -> "Codex"; "opencode" -> "OpenCode"; "omp" -> "Oh My Pi"; "pimono" -> "pi"
    "hermes" -> "Hermes"; "antigravity" -> "Antigravity"; "cursor" -> "Cursor"; "grok" -> "Grok"; "deepseek" -> "DeepSeek"; "shell" -> "Shell"; else -> window
}

/** The shape of row [i] of [n] in one grouped list: the first and the last row carry the round corners. */
internal fun groupShape(i: Int, n: Int) = when {
    n == 1 -> RoundedCornerShape(GlassTokens.groupRadius)
    i == 0 -> RoundedCornerShape(topStart = GlassTokens.groupRadius, topEnd = GlassTokens.groupRadius)
    i == n - 1 -> RoundedCornerShape(bottomStart = GlassTokens.groupRadius, bottomEnd = GlassTokens.groupRadius)
    else -> RoundedCornerShape(0.dp)
}

/**
 * The Glass home. The five sections are pages side by side: a swipe moves between them, and the floating tab bar follows. A chat
 * opens as a push over the pages. The system Back closes the chat, then goes to the Chats page, then leaves the app.
 * [storage] draws the Storage page. [tab] and [chat] live in the caller, so the page stays when a shared screen (About, Servers) covers Glass. [settings] draws the Settings
 * page; it reports through its argument when a page inside Settings is open (the tab bar then hides and the swipe stops).
 */
@Composable
fun GlassShell(
    mttyd: Mttyd, launch: LaunchPrefs, tab: Int, onTab: (Int) -> Unit, chat: String?, onChat: (String?) -> Unit, onTerminal: (String) -> Unit, onDesktop: () -> Unit, onSync: () -> Unit,
    onSettings: (String) -> Unit,
    window: SessionWindow, snackbar: androidx.compose.material3.SnackbarHostState,
    storage: @Composable (active: Boolean, onBack: () -> Unit) -> Unit,
    settings: @Composable (onDepth: (Boolean) -> Unit) -> Unit,
) {
    val p = glassPaletteOf()
    val hazeState = remember { HazeState() }
    val sessions by mttyd.sessions.collectAsState()
    // The open chat lives in the caller: it stays open while the terminal screen covers Glass.
    var newChat by remember { mutableStateOf(false) }
    // Search History in the quick actions: History opens with its search field in focus.
    var historySearch by remember { mutableStateOf(false) }
    // A resume that waits for the size of its chat, and a big chat that asks first.
    var sizing by remember { mutableStateOf<HistoryEntry?>(null) }
    var bigChat by remember { mutableStateOf<Pair<HistoryEntry, ChatSize>?>(null) }
    val shellPrefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)
    val desktopButton = rememberPref(shellPrefs, TABBAR_DESKTOP) { it.getBoolean(TABBAR_DESKTOP, false) }
    var settingsDeep by remember { mutableStateOf(false) }
    // A chat row that moves under a swipe to close: the pages do not swipe then. Was: a long swipe also went to History.
    var rowSwipe by remember { mutableStateOf(false) }
    val pager = androidx.compose.foundation.pager.rememberPagerState(initialPage = tab) { GLASS_TABS.size }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val reduced = Motion.reduced()
    fun go(i: Int) { scope.launch { if (reduced) pager.scrollToPage(i) else pager.animateScrollToPage(i, animationSpec = GlassMotion.tab()) } }
    LaunchedEffect(pager.settledPage) {
        onTab(pager.settledPage)
        // History asks again each time it shows: a chat that ended since then joins the list. The old list stays until the new one comes.
        if (GLASS_TABS[pager.settledPage].id == "history") mttyd.send("history")
    }
    LaunchedEffect(tab) { if (pager.settledPage != tab) go(tab) }
    androidx.activity.compose.BackHandler(enabled = chat != null || newChat || pager.currentPage != 0) {
        if (newChat) newChat = false else if (chat != null) onChat(null) else go(0)
    }
    // A chat that closed (Close Chat, or the agent exited) leaves the screen.
    val known by mttyd.sessionsKnown.collectAsState()
    SessionGoneEffect(mttyd, chat) { onChat(null) }
    // After "Start" or a resume the new session shows up in the list: open its chat as soon as it does.
    var before by remember { mutableStateOf<Set<String>?>(null) }
    // A shell has no chat: it opens in the terminal (the terminal screen). An agent opens its chat.
    fun open(s: Session) { if (s.window == "shell") onTerminal(s.name) else { mttyd.attach(s.name); onChat(s.name) } }
    LaunchedEffect(sessions, before) {
        val old = before ?: return@LaunchedEffect
        sessions.firstOrNull { it.name !in old }?.let { before = null; open(it) }
    }
    // A run that never ran a turn opens read only with its error (T-29). Was: a resume, a new chat with a bare model pill.
    var failedRun by remember { mutableStateOf<HistoryEntry?>(null) }
    val resume: (HistoryEntry) -> Unit = resume@{ e ->
        if (e.failed != null) { failedRun = e; return@resume }
        // A chat that runs already opens its session. Was: a second copy, on the first account of a shared folder.
        sessions.firstOrNull { it.chat == e.id }?.let { open(it); return@resume }
        // First the size of the chat: a big one asks before it resumes (bigChat). mttyd answers at once; no answer in 2 s resumes.
        sizing = e
        mttyd.chatSize.value = null
        mttyd.send("chat-size", "harness" to e.harness, "id" to e.id)
    }
    fun resumeNow(e: HistoryEntry) {
        before = sessions.map { it.name }.toSet()
        mttyd.send("new", "cwd" to e.cwd, "harness" to e.harness, "resume" to e.id, *(if (launch.headlessFor(e.harness)) arrayOf("headless" to true) else emptyArray()))
    }
    val sizeAnswer by mttyd.chatSize.collectAsState()
    LaunchedEffect(sizing, sizeAnswer) {
        val e = sizing ?: return@LaunchedEffect
        val s = sizeAnswer?.takeIf { it.id == e.id }
        if (s == null) { kotlinx.coroutines.delay(2000); if (sizing == e && mttyd.chatSize.value?.id != e.id) { sizing = null; resumeNow(e) }; return@LaunchedEffect }
        sizing = null
        if ((s.tokens ?: 0) >= BIG_CHAT_TOKENS) bigChat = e to s else resumeNow(e)
    }
    bigChat?.let { (e, s) ->
        val k = "%,d".format(s.tokens ?: 0)
        AlertDialog(
            onDismissRequest = { bigChat = null },
            title = { Text("Resume a Big Chat?") },
            text = {
                Text(
                    (if (s.exact) "This chat holds $k tokens" else "This chat holds about $k tokens") +
                        (s.window?.let { w -> ", ${(s.tokens ?: 0) * 100 / w} % of the context window" } ?: "") +
                        ". Your next message sends all of them again: on a plan it uses a large part of your limit, on an API key it costs more. A new chat is cheaper.",
                )
            },
            confirmButton = { androidx.compose.material3.TextButton({ bigChat = null; resumeNow(e) }) { Text("Resume Anyway") } },
            dismissButton = { androidx.compose.material3.TextButton({ bigChat = null }) { Text("Cancel") } },
        )
    }
    // Settings, Appearance: "Glass blur" off gives the flat translucent fill (also the answer for a slow phone).
    val blurContext = androidx.compose.ui.platform.LocalContext.current
    val blurOn = rememberPref(remember { blurContext.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }, "glass_blur") { it.getBoolean("glass_blur", true) }
    androidx.compose.runtime.CompositionLocalProvider(LocalGlassHaze provides (if (blurOn) hazeState else null)) {
        Box(Modifier.fillMaxSize().background(p.content)) {
            // A switch between two open chats keeps the same GlassChat (one content key for every chat): only its list slides,
            // the bar stays, its labels fade and its tab pill slides. Was: a new GlassChat slid in, and its bar moved against
            // the slide; the first frame then built a whole chat screen (T-10).
            fun isChat(n: String?) = n != null && n != NEW_CHAT
            val shown = if (newChat && chat == null) NEW_CHAT else chat
            androidx.compose.animation.AnimatedContent(
                shown, Modifier.fillMaxSize(),
                transitionSpec = { GlassMotion.push(forward = targetState != null, reduced) }, label = "glassPush",
                contentKey = { if (isChat(it)) CHAT_PAGE else it },
            ) { name ->
                if (name == NEW_CHAT) GlassNewChat(mttyd, launch, sessions.map { it.path }.toSet(), onCancel = { newChat = false }) { before = sessions.map { it.name }.toSet(); newChat = false }
                else if (name != null) GlassChat(mttyd, window.of(name), snackbar, onTerminal = { onTerminal(name) }, onAccounts = { onSettings("opencode") }, onSwitch = { other, _ ->
                    // A shell has no chat: its tab opens its terminal.
                    if (sessions.firstOrNull { it.name == other }?.window == "shell") onTerminal(other)
                    else { Timing.start("switch:$other"); mttyd.attach(other); onChat(other) }
                })
                else Box(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.pager.HorizontalPager(
                        pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, userScrollEnabled = !settingsDeep && !rowSwipe, key = { GLASS_TABS[it].id },
                    ) { i ->
                        when (GLASS_TABS[i].id) {
                            "chats" -> GlassChatList(mttyd, onSettings = onSettings, onNew = { newChat = true }, onShell = { before = sessions.map { it.name }.toSet(); mttyd.send("new", "harness" to "shell", *launch.fields()) }, onOpen = { n -> sessions.firstOrNull { it.name == n }?.let(::open) }, onResume = resume, onSwipe = { rowSwipe = it })
                            "history" -> GlassHistory(mttyd, onResume = resume, focusSearch = historySearch) { historySearch = false }
                            "storage" -> Box(Modifier.fillMaxSize().background(p.content).padding(bottom = GlassTabBarHeight)) { storage(pager.currentPage == i) { go(0) } }
                            "tools" -> GlassTools(mttyd, onDesktop = onDesktop, onSync = onSync)
                            else -> {
                                val foot by androidx.compose.animation.core.animateDpAsState(if (settingsDeep) 0.dp else GlassTabBarHeight, GlassMotion.settle(), label = "settingsFoot")
                                Box(Modifier.fillMaxSize().background(p.content).padding(bottom = foot.coerceAtLeast(0.dp))) { settings { settingsDeep = it } } // the spring overshoots: padding must not go below 0
                            }
                        }
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        !settingsDeep, Modifier.align(Alignment.BottomCenter),
                        enter = androidx.compose.animation.slideInVertically(GlassMotion.settle()) { it } + androidx.compose.animation.fadeIn(GlassMotion.fade()),
                        exit = androidx.compose.animation.slideOutVertically(GlassMotion.settle()) { it } + androidx.compose.animation.fadeOut(GlassMotion.fade()),
                    ) {
                        GlassTabBar(
                            GLASS_TABS, position = { pager.currentPage + pager.currentPageOffsetFraction }, onSelect = { go(it) },
                            // The last item of the bar: Search (History with its field in focus), or the Desktop (Settings, Appearance).
                            desktopButton = desktopButton,
                            onButton = {
                                if (desktopButton) { DesktopLaunch.request.value = true; onDesktop() }
                                else { historySearch = true; go(GLASS_TABS.indexOfFirst { it.id == "history" }) }
                            },
                        )
                    }
                }
            }
            GlassSheet(failedRun != null, onDismiss = { failedRun = null }) { _ -> failedRun?.let { GlassFailedRun(it) } }
        }
    }
}

/** A run that never ran a turn, read only: its first message, its folder and the error of the agent. */
@Composable
private fun GlassFailedRun(e: HistoryEntry) {
    val p = glassPaletteOf()
    Column(Modifier.fillMaxSize().padding(horizontal = GlassTokens.margin).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
        Text("Failed", Modifier.padding(bottom = GlassTokens.gap), style = GlassTokens.headline, color = MaterialTheme.colorScheme.error)
        GlassGroup(footer = "The agent stopped before its first turn. Fix the cause, then start a new chat.") {
            row { GlassRow(e.title.ifBlank { "Chat" }, detail = "${agentLabel(e.harness)} · ${e.cwd} · ${ago(e.modified)}", copy = false) }
            row { GlassRow(e.failed.orEmpty(), destructive = true, copy = false) }
        }
    }
}

/** The key of the New chat screen in the push of [GlassShell]. No session has this name. */
private const val NEW_CHAT = "\u0000new"
/** The content key of every chat in the Glass shell: a switch between chats keeps one GlassChat. */
private const val CHAT_PAGE = "\u0000chat"

/** The Chats page: a large title, the open chats, then the recent ones from History. */
@Composable
fun GlassChatList(mttyd: Mttyd, onSettings: (String) -> Unit, onNew: () -> Unit, onShell: () -> Unit, onOpen: (String) -> Unit, onResume: (HistoryEntry) -> Unit, onSwipe: (Boolean) -> Unit) {
    val p = glassPaletteOf()
    val sessions by mttyd.sessions.collectAsState()
    val history by mttyd.history.collectAsState()
    val agents by mttyd.agentSetup.agents.collectAsState()
    LaunchedEffect(Unit) { if (mttyd.history.value == null) mttyd.send("history") }
    val list = rememberLazyListState()
    val hazeState = LocalGlassHaze.current ?: remember { HazeState() }
    val collapsed by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 120 } }
    var menuOf by remember { mutableStateOf<String?>(null) }
    val shown = remember(sessions) {
        sessions.sortedBy { if (it.prompt != null || it.waiting != null) 0 else 1 } // the chats that wait for you come first
    }
    // The recent chats: the newest of History. History has the search.
    val recent = remember(history) { history.orEmpty().take(6) }
    Box(Modifier.fillMaxSize().background(p.content)) {
        // The content layer: solid, no glass. It runs under both bars (Apple: extend content under bars).
        LazyColumn(
            Modifier.fillMaxSize().hazeSource(hazeState), list,
            // The large title shares its row with the buttons (the bar below is fixed): no empty band above the list.
            contentPadding = PaddingValues(start = GlassTokens.margin, end = GlassTokens.margin, top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 12.dp, bottom = GlassTabBarHeight + 48.dp),
        ) {
            item {
                Text("Chats", Modifier.padding(bottom = GlassTokens.margin), style = GlassTokens.largeTitle, color = p.label)
            }
            // First start (docs/PLAN.md): no agent yet. The two first steps show as rows, not a New chat with no agent in it.
            // Was: the first install opened New chat at once, with Claude Code picked and not installed (T-02).
            val noAgent = agents.isNotEmpty() && agents.none { it.installed }
            if (sessions.isEmpty() && noAgent) item(key = "first-start") {
                GlassGroup(header = "Get started", footer = "Install an agent first. Then tap + to start a chat.") {
                    row { GlassRow("Choose Your Agents", icon = androidx.compose.material.icons.Icons.Rounded.SmartToy, detail = "Claude Code, Codex, OpenCode and more", chevron = true) { onSettings("agents") } }
                    row { GlassRow("Connect GitHub and GitLab", icon = androidx.compose.material.icons.Icons.Rounded.Link, detail = "For git push and pull requests", chevron = true) { onSettings("accounts") } }
                }
            }
            else if (shown.isEmpty()) item {
                Text(if (sessions.isEmpty()) "No chat is open. Tap + to start one." else "No open chat.", style = GlassTokens.body, color = p.secondary, modifier = Modifier.padding(vertical = GlassTokens.margin))
            }
            itemsIndexed(shown, key = { _, s -> s.name }) { i, s ->
                Box(Modifier.animateItem(fadeInSpec = GlassMotion.fade(Motion.SCREEN), placementSpec = GlassMotion.settle(), fadeOutSpec = GlassMotion.fade())) {
                // A swipe to the left closes the chat (Apple: a swipe action of a list row). The row slides away
                // over a red "Close". A chat that is still here after 2 s did not close: the row springs back.
                val rowView = androidx.compose.ui.platform.LocalView.current
                val swipe = androidx.compose.material3.rememberSwipeToDismissBoxState(positionalThreshold = { it * 0.25f }, confirmValueChange = {
                    if (it == androidx.compose.material3.SwipeToDismissBoxValue.EndToStart) { Haptic.threshold(rowView); true } else false
                })
                // The close waits until the row settles, after the finger lifts. Was: a close during the drag removed the row,
                // and the pager took the rest of the drag to the History tab.
                val moving = swipe.dismissDirection != androidx.compose.material3.SwipeToDismissBoxValue.Settled
                LaunchedEffect(moving) { onSwipe(moving) }
                androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onSwipe(false) } }
                LaunchedEffect(swipe.currentValue) {
                    if (swipe.currentValue == androidx.compose.material3.SwipeToDismissBoxValue.EndToStart) mttyd.kill(s.name)
                    if (swipe.currentValue != androidx.compose.material3.SwipeToDismissBoxValue.Settled) { kotlinx.coroutines.delay(2000); swipe.reset() }
                }
                androidx.compose.material3.SwipeToDismissBox(
                    swipe, enableDismissFromStartToEnd = false,
                    backgroundContent = {
                        // Only while the row moves: at rest no red shows at the rounded corners.
                        if (swipe.dismissDirection != androidx.compose.material3.SwipeToDismissBoxValue.Settled) {
                            Box(Modifier.fillMaxSize().clip(groupShape(i, shown.size)).background(MaterialTheme.colorScheme.error), contentAlignment = Alignment.CenterEnd) {
                                Row(Modifier.padding(end = GlassTokens.margin), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(androidx.compose.material.icons.Icons.Rounded.Close, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onError)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Close", style = GlassTokens.headline, color = MaterialTheme.colorScheme.onError)
                                }
                            }
                        }
                    },
                ) {
                GlassGroupRow(
                    groupShape(i, shown.size), last = i == shown.lastIndex, brand = s.window,
                    title = s.title.ifBlank { s.name }, detail = "${agentLabel(s.window)} · ${s.path.substringAfterLast('/').ifEmpty { "root" }}",
                    trailing = statusOf(s), trailingColor = if (statusOf(s) == "Waiting for you") p.accent else p.secondary,
                    onClick = { onOpen(s.name) }, onLongClick = { menuOf = s.name },
                )
                }
                // Apple: a context menu holds the actions of one item. "Close" removes the chat from the list; its history stays.
                androidx.compose.material3.DropdownMenu(menuOf == s.name, { menuOf = null }) {
                    GlassMenuItem("Close Chat", androidx.compose.material.icons.Icons.Rounded.Close, destructive = true) { menuOf = null; mttyd.kill(s.name) }
                }
                }
            }
            if (recent.isNotEmpty()) item(key = "recent") {
                Text("Recent", Modifier.padding(start = GlassTokens.margin, top = GlassTokens.margin + GlassTokens.gap, bottom = 8.dp), style = GlassTokens.footnote, color = p.secondary)
            }
            itemsIndexed(recent, key = { _, e -> "recent:${e.harness}:${e.id}" }) { i, e ->
                Box(Modifier.animateItem(fadeInSpec = GlassMotion.fade(Motion.SCREEN), placementSpec = GlassMotion.settle(), fadeOutSpec = GlassMotion.fade())) {
                    GlassGroupRow(
                        groupShape(i, recent.size), last = i == recent.lastIndex, brand = e.harness,
                        title = e.title.ifBlank { "Chat" }, detail = "${agentLabel(e.harness)} · ${e.cwd.substringAfterLast('/').ifEmpty { "root" }}",
                        trailing = e.whenText(), trailingColor = if (e.failed != null) MaterialTheme.colorScheme.error else if (e.external) p.accent else p.secondary, onClick = { onResume(e) },
                    )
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
            Text(
                "Chats", Modifier.weight(1f).alpha(androidx.compose.animation.core.animateFloatAsState(if (collapsed) 1f else 0f, GlassMotion.fade(), label = "title").value),
                style = GlassTokens.headline, color = p.label, maxLines = 1,
            )
            // A shell starts at once in the last folder. The + button opens the full choice.
            GlassIconButton(Icons.Rounded.Terminal, "New shell", onShell)
            Spacer(Modifier.width(8.dp))
            GlassIconButton(Icons.Rounded.Add, "New chat", onNew)
        }
    }
}

/** One row of a grouped list: the brand mark, a title, one detail line and a short note at the end. */
@Composable
internal fun GlassGroupRow(
    shape: Shape, last: Boolean, brand: String, title: String, detail: String, trailing: String, trailingColor: Color,
    onClick: () -> Unit, onLongClick: (() -> Unit)? = null,
) {
    val p = glassPaletteOf()
    Column(Modifier.fillMaxWidth().clip(shape).background(p.group)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight).combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            brandOfHarness(brand)?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, p.label, 24.dp); Spacer(Modifier.width(GlassTokens.gap)) }
            Column(Modifier.weight(1f)) {
                Text(title, style = GlassTokens.body, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(detail, style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(8.dp))
            Text(trailing, style = GlassTokens.footnote, color = trailingColor)
        }
        if (!last) Box(Modifier.padding(start = GlassTokens.margin).fillMaxWidth().height(0.5.dp).background(p.separator))
    }
}

private fun Modifier.androidxFocus(r: androidx.compose.ui.focus.FocusRequester) = this.then(Modifier.focusRequester(r))

/**
 * A segmented control (Apple, HIG Segmented controls): a few exclusive choices in one capsule. One thumb marks the choice and slides to a
 * new one. The tap shows at once; [selected] confirms it when the agent reports it.
 */
@Composable
fun GlassSegmented(options: List<String>, selected: String?, copy: Boolean = true, onPick: (String) -> Unit) {
    val p = glassPaletteOf()
    var picked by remember(selected) { mutableStateOf(selected) }
    val index = options.indexOf(picked).coerceAtLeast(0)
    val at by androidx.compose.animation.core.animateFloatAsState(index.toFloat(), GlassMotion.settle(), label = "segment")
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.10f)).padding(3.dp)) {
        val w = maxWidth / options.size
        if (picked in options) Box(
            Modifier.matchParentSize().wrapContentWidth(Alignment.Start).offset { IntOffset((w.toPx() * at).roundToInt(), 0) }
                .width(w).clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.22f)),
        )
        Row(Modifier.fillMaxWidth()) {
            options.forEach { o ->
                Box(
                    Modifier.weight(1f).heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50))
                        .selectable(o == picked, role = Role.RadioButton) { picked = o; onPick(o) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(if (copy) glassTitle(o) else o, style = GlassTokens.footnote.copy(fontWeight = if (o == picked) FontWeight.SemiBold else FontWeight.Normal), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/*
 * The shared controls of the Settings pages, Storage and the other shared screens: the control of Apple's spec (a filled capsule,
 * a filled field with no outline). The callers name these without an import.
 */

/** A secondary button: a grey filled capsule (Apple: bordered button). */
@Composable
internal fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val p = glassPaletteOf()
    androidx.compose.material3.Button(
        onClick, modifier, enabled,
        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
            containerColor = p.label.copy(alpha = 0.12f), contentColor = p.label, disabledContainerColor = p.label.copy(alpha = 0.06f), disabledContentColor = p.secondary,
        ),
        content = content,
    )
}

/** A text field: a grey filled field with round corners and no outline (Apple). */
@Composable
internal fun OutlinedTextField(
    value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, readOnly: Boolean = false,
    textStyle: TextStyle = androidx.compose.material3.LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null, placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null, trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null, suffix: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null, isError: Boolean = false,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default,
    singleLine: Boolean = false, maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE, minLines: Int = 1,
    @Suppress("UNUSED_PARAMETER") shape: Shape? = null,
) {
    val p = glassPaletteOf()
    // Glass (Apple, Text fields): a placeholder says the purpose, not a floating label, and a Clear button sits at the trailing end.
    val clear: (@Composable () -> Unit)? = if (trailingIcon == null && value.isNotEmpty() && enabled && !readOnly) ({
        GlassClear { onValueChange("") }
    }) else null
    androidx.compose.material3.OutlinedTextField(
        value, onValueChange, modifier, enabled, readOnly, textStyle, null, placeholder ?: label, leadingIcon, clear ?: trailingIcon,
        prefix = prefix, suffix = suffix, supportingText = supportingText, isError = isError, visualTransformation = visualTransformation, keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions, singleLine = singleLine, maxLines = maxLines, minLines = minLines,
        shape = RoundedCornerShape(GlassTokens.fieldRadius),
        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
            focusedContainerColor = p.label.copy(alpha = 0.10f), unfocusedContainerColor = p.label.copy(alpha = 0.08f), disabledContainerColor = p.label.copy(alpha = 0.04f),
            focusedBorderColor = Color.Transparent, unfocusedBorderColor = Color.Transparent, disabledBorderColor = Color.Transparent,
            errorBorderColor = MaterialTheme.colorScheme.error, cursorColor = p.accent, focusedLabelColor = p.secondary, unfocusedLabelColor = p.secondary,
            selectionColors = androidx.compose.foundation.text.selection.TextSelectionColors(p.accent, p.accent.copy(alpha = GlassTokens.SELECTION_ALPHA)),
        ),
    )
}

/** A choice chip in the Glass style: a grey capsule; the picked one is lighter and bold. No accent, no outline (Apple). */
@Composable
internal fun GlassChip(label: String, selected: Boolean, brand: String?, icon: ImageVector?, fill: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = glassPaletteOf()
    // Selected: an accent wash and accent text (the choice in use). Else grey.
    // Opaque: text that scrolls under a chip does not show through it. Was: a wash of 8 %, and the tabs were hard to read.
    val bg by androidx.compose.animation.animateColorAsState(
        (if (selected) p.accent.copy(alpha = 0.22f) else p.label.copy(alpha = 0.12f)).compositeOver(p.content), GlassMotion.fade(), label = "glassChip",
    )
    val ink by androidx.compose.animation.animateColorAsState(if (selected) p.accentText else p.label, GlassMotion.fade(), label = "glassChipInk")
    Row(
        // [fill] false: the caller draws the ground (the session tabs slide one pill under them).
        modifier.heightIn(min = GlassTokens.chip).clip(RoundedCornerShape(50)).then(if (fill) Modifier.background(bg) else Modifier)
            .selectable(selected, role = Role.RadioButton, onClick = onClick).padding(horizontal = GlassTokens.margin),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (hasBrandIcon(brand)) BrandIcon(brand!!, ink, 16.dp) else if (icon != null) Icon(icon, null, Modifier.size(18.dp), tint = ink)
        Text(label, style = GlassTokens.subhead.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal), color = ink, maxLines = 1)
    }
}

/** An alert: the alert of Apple ([GlassAlert]). The callers name it without an import. */
@Composable
internal fun AlertDialog(
    onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit, modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null, icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null, text: (@Composable () -> Unit)? = null,
) {
    GlassAlert(onDismissRequest, title, text, confirmButton, dismissButton)
}
