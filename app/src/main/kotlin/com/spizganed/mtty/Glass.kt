package com.spizganed.mtty

import androidx.compose.material.icons.rounded.Menu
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.material.icons.rounded.MoreVert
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
 * marked "Apple"; the rest is ours and says so. Glass only. An old `app_style`
 * pref ("classic") is not read: the app opens Glass.
 */
object GlassTokens {
    /** Ours: the alpha of the accent behind selected text. Light enough that the text stays legible. */
    const val SELECTION_ALPHA = 0.35f
    /** Ours: the alpha of the glass edge below its bright top, and at its foot ([glassEdgeBrush]). */
    const val EDGE_LOW = 0.06f
    const val EDGE_FOOT = 0.18f
    /** Ours: the accent tint of a prominent glass button (New Chat, Start Chat, Create), and while it is disabled. */
    const val TINT = 0.16f
    const val TINT_OFF = 0.06f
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
    /** The dot of a session with a reply not seen yet (menu drawer). */
    val unreadDot: Dp = 10.dp
    /** The dim over the screen behind a sheet: the same in light and dark. */
    val scrim = Color.Black.copy(alpha = 0.45f)
    /** Text on [scrim] (the "+3" on the last picture of a row): the same in light and dark. */
    val onScrim = Color.White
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

    /** The shake of a key in the edit mode of the keys row: a short back and forth, repeated. The caller skips it with Reduce Motion. */
    fun wiggle(): androidx.compose.animation.core.DurationBasedAnimationSpec<Float> = androidx.compose.animation.core.tween(WIGGLE_MS)
    private const val WIGGLE_MS = 140

    /** The spring that moves the tab pages when a tab is tapped. */
    fun <T> tab(): androidx.compose.animation.core.AnimationSpec<T> = androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = PUSH_STIFFNESS)

    /** The slide of a switch between two open chats: the content moves a full page, as a pager. [switchSlide] is shared, so the bar can cancel it. */
    val switchSlide = androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = PUSH_STIFFNESS, visibilityThreshold = androidx.compose.ui.unit.IntOffset.VisibilityThreshold)
    fun switch(forward: Boolean, reduced: Boolean): androidx.compose.animation.ContentTransform {
        if (reduced) return push(forward, true)
        val enter = androidx.compose.animation.slideInHorizontally(switchSlide) { w -> if (forward) w else -w }
        val exit = androidx.compose.animation.slideOutHorizontally(switchSlide) { w -> if (forward) -w else w }
        return (enter togetherWith exit).apply { targetContentZIndex = 1f }
    }

    /**
     * A push (a chat, a Settings page): the new screen slides in over the old one, which moves 30 % to the side and dims a little.
     * A spring, not a fixed curve, so the motion stays smooth when it is cut short. [reduced]: a cross fade instead of a slide.
     */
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

    /**
     * A push to or from the terminal of a session. The terminal draws under every screen, so it cannot slide: the screen over it
     * slides all the way out to the left (to the terminal) and comes back from the left (from the terminal). Was: the push dimmed
     * the old screen to 60 % and left it over the terminal until the end.
     */
    fun pushTerminal(toTerminal: Boolean, reduced: Boolean): androidx.compose.animation.ContentTransform {
        if (reduced) return push(toTerminal, true)
        val slide = androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = PUSH_STIFFNESS, visibilityThreshold = androidx.compose.ui.unit.IntOffset.VisibilityThreshold)
        val dim = androidx.compose.animation.core.spring<Float>(dampingRatio = 1f, stiffness = PUSH_STIFFNESS)
        return if (toTerminal) (androidx.compose.animation.EnterTransition.None togetherWith
            (androidx.compose.animation.slideOutHorizontally(slide) { w -> -w } + androidx.compose.animation.fadeOut(dim, targetAlpha = 0.6f)))
            .apply { targetContentZIndex = -1f }
        else ((androidx.compose.animation.slideInHorizontally(slide) { w -> -w } + androidx.compose.animation.fadeIn(dim, initialAlpha = 0.6f)) togetherWith
            androidx.compose.animation.ExitTransition.None).apply { targetContentZIndex = 1f }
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
    // One scheme while the base, palette and accent stay.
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
        .border(BorderStroke(1.dp, glassEdgeBrush(p)), shape)
}

/**
 * The edge of a glass shape: light from above (Apple, Liquid Glass: a bright rim on the top, a faint one on the bottom). The
 * gradient runs over the height only, so a wide pill (the message box, a chip) has the same rim as a round button: a gradient
 * across the width made the long edges one flat grey ring.
 */
internal fun glassEdgeBrush(p: GlassTokens.Palette): Brush = Brush.verticalGradient(
    0f to p.glassEdge, 0.45f to p.glassEdge.copy(alpha = GlassTokens.EDGE_LOW), 1f to p.glassEdge.copy(alpha = GlassTokens.EDGE_FOOT),
)

/**
 * A prominent glass button ground (Apple, Liquid Glass: a tinted glass button for the main action): [glass] with an accent tint
 * over it. The label is [GlassTokens.Palette.accentText]. One look for New Chat, Start Chat and the main button of a card; a solid
 * orange slab did not fit the glass (the user asked).
 */
@Composable
fun Modifier.glassTint(shape: Shape, enabled: Boolean = true, pressed: Boolean = false): Modifier {
    val p = glassPaletteOf()
    val tint by androidx.compose.animation.animateColorAsState(
        p.accent.copy(alpha = if (enabled) GlassTokens.TINT else GlassTokens.TINT_OFF), GlassMotion.fade(), label = "glassTint",
    )
    return glass(shape, pressed).background(tint, shape)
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
data class GlassTab(val id: String, val label: String, val icon: ImageVector)

/** The top pages of the home, in the order of the menu drawer. Chats is the first page: Back from another page goes there. */
internal val GLASS_TABS = listOf(
    GlassTab("chats", "Chats", Icons.Rounded.Forum), GlassTab("storage", "Storage", Icons.Rounded.Storage),
    GlassTab("tools", "Tools", Icons.Rounded.Extension), GlassTab("settings", "Settings", Icons.Rounded.Settings),
)

/** The pref of Settings, Appearance: true adds a Desktop row to the menu drawer. */
const val TABBAR_DESKTOP = "tabbar_desktop"

/** A saved chat of this many tokens or more asks before a resume: the next message sends them all again. */
const val BIG_CHAT_TOKENS = 100_000L

/** The index of the Settings tab, for callers that open Settings. */
val GLASS_SETTINGS_TAB = GLASS_TABS.indexOfFirst { it.id == "settings" }


/** The free space at the end of a home page: the system navigation bar and a margin. */
@Composable
internal fun glassFoot(): Dp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + GlassTokens.margin * 2

/**
 * A search field (Apple, Search fields): a glass capsule with a magnifier, a placeholder and a clear button.
 */
@Composable
internal fun GlassSearchField(query: String, onQuery: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String = "Search") {
    val p = glassPaletteOf()
    Row(modifier.fillMaxWidth().glass(RoundedCornerShape(50)).padding(horizontal = GlassTokens.margin, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Search, null, Modifier.size(20.dp), tint = p.secondary)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text(placeholder, style = GlassTokens.body, color = p.secondary)
            androidx.compose.foundation.text.BasicTextField(
                query, onQuery, Modifier.fillMaxWidth().semantics { contentDescription = placeholder }, singleLine = true,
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

/** The top page of the home with the id [id] ("chats", "storage", "tools", "settings"). */
internal fun glassTabIndex(id: String) = GLASS_TABS.indexOfFirst { it.id == id }.coerceAtLeast(0)

/** The shape of row [i] of [n] in one grouped list: the first and the last row carry the round corners. */
internal fun groupShape(i: Int, n: Int) = when {
    n == 1 -> RoundedCornerShape(GlassTokens.groupRadius)
    i == 0 -> RoundedCornerShape(topStart = GlassTokens.groupRadius, topEnd = GlassTokens.groupRadius)
    i == n - 1 -> RoundedCornerShape(bottomStart = GlassTokens.groupRadius, bottomEnd = GlassTokens.groupRadius)
    else -> RoundedCornerShape(0.dp)
}

/**
 * The Glass home. One top page shows at a time ([GLASS_TABS]); the menu drawer ([SessionsDrawer]) moves between them and opens the
 * sessions, the same drawer as in a chat. A page change cross-fades. A chat opens as a push over the page. The system Back closes
 * the chat, then goes to the Chats page, then leaves the app.
 * [tab] and [chat] live in the caller, so the page stays when a shared screen (About, Servers) covers Glass. [storage] and [settings]
 * draw their pages; each gets the action that opens the menu drawer.
 */
@Composable
fun GlassShell(
    mttyd: Mttyd, launch: LaunchPrefs, tab: Int, onTab: (Int) -> Unit, chat: String?, onChat: (String?) -> Unit, onTerminal: (String) -> Unit, onDesktop: () -> Unit,
    onSettings: (String) -> Unit,
    window: SessionWindow, snackbar: androidx.compose.material3.SnackbarHostState,
    newChatState: androidx.compose.runtime.MutableState<Boolean>, opening: androidx.compose.runtime.MutableState<Set<String>?>,
    resuming: androidx.compose.runtime.MutableState<HistoryEntry?>,
    storage: @Composable (active: Boolean, onBack: () -> Unit, menu: () -> Unit) -> Unit,
    settings: @Composable (menu: () -> Unit) -> Unit,
) {
    val p = glassPaletteOf()
    val hazeState = remember { HazeState() }
    val sessions by mttyd.sessions.collectAsState()
    // The open chat lives in the caller: it stays open while the terminal screen covers Glass. The new chat page and the
    // sessions that wait to open live there too: the sessions drawer starts them from any screen (SessionNav).
    var newChat by newChatState
    // A resume that waits for the size of its chat, and a big chat that asks first.
    var sizing by remember { mutableStateOf<HistoryEntry?>(null) }
    var bigChat by remember { mutableStateOf<Pair<HistoryEntry, ChatSize>?>(null) }
    // The menu drawer of the home pages: the same drawer as the session bar of a chat.
    var drawer by remember { mutableStateOf(false) }
    val openMenu = remember { { drawer = true } }
    val reduced = Motion.reduced()
    // A change of the top page cross-fades.
    val pageIn = GlassMotion.fade<Float>()
    val pageOut = GlassMotion.fade<Float>()
    LaunchedEffect(tab) { if (GLASS_TABS[tab].id == "chats") mttyd.send("history") }
    androidx.activity.compose.BackHandler(enabled = chat != null || newChat || tab != 0) {
        if (newChat) newChat = false else if (chat != null) onChat(null) else onTab(0)
    }
    // A chat that closed (Close Chat, or the agent exited) leaves the screen.
    val known by mttyd.sessionsKnown.collectAsState()
    SessionGoneEffect(mttyd, chat) { onChat(null) }
    // After "Start" or a resume the new session shows up in the list: open its chat as soon as it does.
    var before by opening
    // A shell has no chat: it opens in the terminal (the terminal screen). With no chat view of terminals (the default), an
    // agent in a terminal window does too. A chat-only agent opens its chat.
    val terminalView by launch.terminalView.collectAsState()
    val noChat = { s: Session? -> s != null && (s.window == "shell" || !terminalView && !s.headless) }
    fun open(s: Session) { if (noChat(s)) onTerminal(s.name) else { mttyd.attach(s.name); onChat(s.name) } }
    LaunchedEffect(sessions, before) {
        val old = before ?: return@LaunchedEffect
        sessions.firstOrNull { it.name !in old }?.let { before = null; open(it) }
    }
    // A run that never ran a turn opens read only with its error (T-29).
    var failedRun by remember { mutableStateOf<HistoryEntry?>(null) }
    val resume: (HistoryEntry) -> Unit = resume@{ e ->
        if (e.failed != null) { failedRun = e; return@resume }
        // A chat that runs already opens its session.
        sessions.firstOrNull { it.chat == e.id }?.let { open(it); return@resume }
        // First the size of the chat: a big one asks before it resumes (bigChat). mttyd answers at once; no answer in 2 s resumes.
        sizing = e
        mttyd.chatSize.value = null
        mttyd.send("chat-size", "harness" to e.harness, "id" to e.id)
    }
    // An earlier chat that the menu drawer resumes (SessionNav.resume), from any screen.
    LaunchedEffect(resuming.value) { resuming.value?.let { resuming.value = null; resume(it) } }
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
            // the bar stays, its labels fade and its tab pill slides.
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
                    if (noChat(sessions.firstOrNull { it.name == other })) onTerminal(other)
                    else { Timing.start("switch:$other"); mttyd.attach(other); onChat(other) }
                })
                else androidx.compose.animation.AnimatedContent(
                    tab, Modifier.fillMaxSize(), label = "homePage",
                    transitionSpec = { androidx.compose.animation.fadeIn(pageIn) togetherWith androidx.compose.animation.fadeOut(pageOut) },
                ) { i ->
                    when (GLASS_TABS[i].id) {
                        "chats" -> GlassChatList(mttyd, onMenu = openMenu, onSettings = onSettings, onOpen = { n -> sessions.firstOrNull { it.name == n }?.let(::open) }, onResume = resume)
                        "storage" -> storage(tab == i, { onTab(0) }, openMenu)
                        "tools" -> GlassTools(mttyd, onMenu = openMenu, onAdb = { onSettings("Adb") })
                        else -> settings(openMenu)
                    }
                }
            }
            if (drawer) SessionsDrawer(sessions, null, ::open, page = GLASS_TABS[tab].id) { drawer = false }
            GlassSheet(failedRun != null, onDismiss = { failedRun = null }) { _ -> failedRun?.let { GlassFailedRun(it) } }
        }
    }
}

/** A run that never ran a turn, read only: its first message, its folder and the error of the agent. */
@Composable
private fun GlassFailedRun(e: HistoryEntry) {
    val p = glassPaletteOf()
    Column(Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin).padding(bottom = Space.lg).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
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

/**
 * The Chats page: the search, the open chats, then all earlier chats (History), one group for each folder. A chat that is open
 * shows only once, in the open chats. The search filters both by title, folder and agent; 2 or more letters also ask mttyd for
 * chats whose messages hold the text.
 */
@Composable
fun GlassChatList(mttyd: Mttyd, onMenu: () -> Unit, onSettings: (String) -> Unit, onOpen: (String) -> Unit, onResume: (HistoryEntry) -> Unit) {
    val p = glassPaletteOf()
    val sessions by mttyd.sessions.collectAsState()
    val history by mttyd.history.collectAsState()
    val agents by mttyd.agentSetup.agents.collectAsState()
    LaunchedEffect(Unit) { if (mttyd.history.value == null) mttyd.send("history") }
    val haze = LocalGlassHaze.current
    var menuOf by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    val q = query.trim()
    fun hit(vararg fields: String) = q.isEmpty() || fields.any { it.contains(q, ignoreCase = true) }
    val unread = unreadSessions()
    // The chats that need you come first, as in the menu drawer.
    val shown = remember(sessions, q, unread) { activeOrder(sessions.filter { hit(it.title, it.path, agentLabel(it.window)) }, unread) }
    val search = rememberHistorySearch(mttyd, history, q, open = sessions.mapNotNull { it.chat }.toSet())
    // The folder chip that narrows the earlier chats (null: all), and how many earlier chats show before "Show More".
    var folder by rememberSaveable { mutableStateOf<String?>(null) }
    var limit by rememberSaveable(folder, q) { mutableStateOf(HISTORY_PAGE) }
    val folders = remember(history, folder) { historyFolders(history.orEmpty(), folder) }
    GlassFrame(
        "Chats", menu = onMenu,
    ) {
        LazyColumn(
            Modifier.fillMaxSize().let { m -> if (haze != null) m.hazeSource(haze) else m },
            contentPadding = PaddingValues(start = GlassTokens.margin, end = GlassTokens.margin, bottom = glassFoot()),
        ) {
            item(key = "search") { GlassSearchField(query, { query = it }, Modifier.padding(top = 8.dp, bottom = GlassTokens.margin), placeholder = "Search chats and messages") }
            // First start (docs/PLAN.md): no agent yet. The two first steps show as rows, not a New chat with no agent in it.
            val noAgent = agents.isNotEmpty() && agents.none { it.installed }
            if (sessions.isEmpty() && noAgent) item(key = "first-start") {
                GlassGroup(header = "Get started", footer = "Install an agent first. Then tap + to start a chat.") {
                    row { GlassRow("Choose Your Agents", icon = androidx.compose.material.icons.Icons.Rounded.SmartToy, detail = "Claude Code, Codex, OpenCode and more", chevron = true) { onSettings("agents") } }
                    row { GlassRow("Connect GitHub and GitLab", icon = androidx.compose.material.icons.Icons.Rounded.Link, detail = "For git push and pull requests", chevron = true) { onSettings("accounts") } }
                }
            }
            else if (sessions.isEmpty() && q.isEmpty()) item(key = "none-open") {
                Text("No chat is open. Start one with New Chat in the menu.", style = GlassTokens.body, color = p.secondary, modifier = Modifier.padding(start = GlassTokens.margin, bottom = GlassTokens.gap))
            }
            if (shown.isNotEmpty()) item(key = "open") {
                Text("Active", Modifier.padding(start = GlassTokens.margin, bottom = 8.dp), style = GlassTokens.footnote, color = p.secondary)
            }
            itemsIndexed(shown, key = { _, s -> s.name }) { i, s ->
                Box(Modifier.animateItem(fadeInSpec = GlassMotion.fade(Motion.SCREEN), placementSpec = GlassMotion.settle(), fadeOutSpec = GlassMotion.fade())) {
                // A swipe to the left closes the chat (Apple: a swipe action of a list row). The row slides away
                // over a red "Close". A chat that is still here after 2 s did not close: the row springs back.
                val rowView = androidx.compose.ui.platform.LocalView.current
                val swipe = androidx.compose.material3.rememberSwipeToDismissBoxState(positionalThreshold = { it * 0.25f }, confirmValueChange = {
                    if (it == androidx.compose.material3.SwipeToDismissBoxValue.EndToStart) { Haptic.threshold(rowView); true } else false
                })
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
                val state = if (statusOf(s) == "Ready" && s.name in unread) "New reply" else statusOf(s)
                GlassGroupRow(
                    groupShape(i, shown.size), last = i == shown.lastIndex, brand = s.window,
                    title = s.title.ifBlank { s.name }, detail = "${historyFolder(s.path)} · ${agentLabel(s.window)}",
                    trailing = state, trailingColor = if (state == "Waiting for you" || state == "New reply") p.accent else p.secondary,
                    onClick = { onOpen(s.name) }, onLongClick = { menuOf = s.name },
                )
                }
                // Apple: a context menu holds the actions of one item. "Close" removes the chat from the list; its history stays.
                GlassDropdownMenu(menuOf == s.name, { menuOf = null }) {
                    GlassMenuItem("Close Chat", androidx.compose.material.icons.Icons.Rounded.Close, destructive = true) { menuOf = null; mttyd.kill(s.name) }
                }
                }
            }
            // The folder chips: one tap narrows the earlier chats to one project, a second tap shows all again.
            if (folders.size > 1 && q.isEmpty()) item(key = "folders") {
                androidx.compose.foundation.lazy.LazyRow(
                    Modifier.fillMaxWidth().padding(top = GlassTokens.margin),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "all") { GlassChip("All", folder == null, null, null) { folder = null } }
                    items(folders, key = { it }) { f -> GlassChip(historyFolder(f), folder == f, null, null) { folder = if (folder == f) null else f } }
                }
            }
            historyItems(search, history, q, folder.takeIf { q.isEmpty() }, limit, p, onMore = { limit += HISTORY_PAGE }, onResume = onResume)
        }
    }
}

/** One row of a grouped list: the brand mark, a title, one detail line and a short note at the end. */
@Composable
internal fun GlassGroupRow(
    shape: Shape, last: Boolean, brand: String, title: String, detail: String, trailing: String, trailingColor: Color,
    onClick: () -> Unit, onLongClick: (() -> Unit)? = null, modifier: Modifier = Modifier,
) {
    val p = glassPaletteOf()
    Column(modifier.fillMaxWidth().clip(shape).background(p.group)) {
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
    // Opaque: text that scrolls under a chip does not show through it.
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

/**
 * A button of an alert (Apple): a full-width label in a [GlassAlert] slot. Colors follow the color rule: [destructive] is red,
 * [main] (the one action the alert asks for) is the accent and bold, else the label color. A press tints the button.
 */
@Composable
fun GlassAlertButton(label: String, destructive: Boolean = false, main: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val p = glassPaletteOf()
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val ink by androidx.compose.animation.animateColorAsState(
        when { !enabled -> p.secondary; destructive -> MaterialTheme.colorScheme.error; main -> p.accentText; else -> p.label },
        GlassMotion.fade(), label = "alertInk",
    )
    val wash by androidx.compose.animation.animateColorAsState(p.label.copy(alpha = if (pressed) 0.10f else 0f), GlassMotion.press(), label = "alertWash")
    Box(
        Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit).background(wash)
            .clickable(src, null, enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = GlassTokens.gap),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            glassTitle(label), style = GlassTokens.body.copy(fontWeight = if (main || destructive) FontWeight.SemiBold else FontWeight.Normal),
            color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

/** The ground of a tray that holds keys or chips inside a group: a faint wash of the label color. */
@Composable
internal fun trayColor(): Color = glassPaletteOf().label.copy(alpha = 0.06f)

/**
 * The "more" button of a page bar: a round glass button that opens a popup menu. [content] gets `close`. Items are [GlassMenuItem].
 * [label] is the accessibility label.
 */
@Composable
fun GlassMenuButton(label: String = "More", icon: ImageVector = Icons.Rounded.MoreVert, content: @Composable androidx.compose.foundation.layout.ColumnScope.(close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        GlassIconButton(icon, label, { open = true })
        GlassDropdownMenu(open, { open = false }) { content { open = false } }
    }
}

/**
 * The popup menu of Glass: every popup menu of the app uses it (Apple: a menu is a glass panel). A popup is its own window, so
 * the blur of [LocalGlassHaze] cannot reach it: the panel is the glass tint over the group fill, with the glass edge, the shadow
 * and the group radius of [Modifier.glass]. Items are [GlassMenuItem].
 */
@Composable
fun GlassDropdownMenu(
    expanded: Boolean, onDismissRequest: () -> Unit, modifier: Modifier = Modifier,
    offset: androidx.compose.ui.unit.DpOffset = androidx.compose.ui.unit.DpOffset(0.dp, 0.dp),
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val p = glassPaletteOf()
    val fill = remember(p) { p.glass.compositeOver(p.group) }
    androidx.compose.material3.DropdownMenu(
        expanded, onDismissRequest, modifier, offset = offset,
        shape = RoundedCornerShape(GlassTokens.groupRadius), containerColor = fill, tonalElevation = 0.dp, shadowElevation = 8.dp,
        border = BorderStroke(1.dp, glassEdgeBrush(p)),
        content = content,
    )
}

/**
 * A count on the top end of a round button ([GlassIconButton] in a Box): white for a plain count, the accent for something new
 * that waits for you ([accent]). Over 99 it shows "99+".
 */
@Composable
fun androidx.compose.foundation.layout.BoxScope.GlassCountBadge(n: Int, accent: Boolean = false) {
    val p = glassPaletteOf()
    Text(
        if (n > 99) "99+" else "$n",
        Modifier.align(Alignment.TopEnd).clip(RoundedCornerShape(50)).background(if (accent) p.accent else p.label).padding(horizontal = 5.dp),
        style = GlassTokens.caption1.copy(fontWeight = FontWeight.SemiBold), color = if (accent) p.onAccent else p.content,
    )
}

/** The menu button of a page bar or a session bar. [unread]: the sessions with a reply not seen yet, as an accent count. */
@Composable
fun GlassMenuIconButton(label: String, unread: Int, onClick: () -> Unit) {
    Box {
        GlassIconButton(Icons.Rounded.Menu, if (unread == 0) label else "$label, $unread new", onClick)
        if (unread > 0) GlassCountBadge(unread, accent = true)
    }
}

/** The motion of a list item that comes, goes or moves in a lazy list: fade in, settle to its new place, fade out. Role: list item. */
@Composable
fun androidx.compose.foundation.lazy.LazyItemScope.glassItem(): Modifier =
    Modifier.animateItem(fadeInSpec = GlassMotion.fade(Motion.SCREEN), placementSpec = GlassMotion.settle(), fadeOutSpec = GlassMotion.fade())
