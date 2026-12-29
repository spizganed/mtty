package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.composed
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Link
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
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
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.animation.core.VisibilityThreshold

/**
 * The colors that tell things apart (a page of Settings, a permission mode, an effort level). Not for a state: that is `green`, `blue`, `accent` and
 * `error` of the palette. Each reads on a dark and on a light ground.
 */
enum class Hue(private val dark: Color, private val light: Color) {
    Blue(Color(0xFF7DB4F5), Color(0xFF1F6FC4)), Teal(Color(0xFF6CCFC9), Color(0xFF0F766E)), Green(Color(0xFF6FCF8A), Color(0xFF2E7D43)),
    Amber(Color(0xFFF0B454), Color(0xFF8F5A00)), Red(Color(0xFFFF8A80), Color(0xFFB3261E)), Pink(Color(0xFFF29AC2), Color(0xFFB0286F)), Violet(Color(0xFFB79CF2), Color(0xFF6B46C1));

    @Composable
    fun ink() = if (uiPaletteOf().isDark) dark else light
}

/**
 * The tokens of the look of the app (docs/DESIGN.md).
 */
object UiTokens {
    /** Ours: the alpha of the accent behind selected text. Light enough that the text stays legible. */
    const val SELECTION_ALPHA = 0.35f
    /** Ours: the accent tint of a prominent glass button (New Chat, Start Chat, Create), and while it is disabled. */
    const val TINT = 0.16f
    const val TINT_OFF = 0.06f
    /** Ours: the accent fill of a prominent button, and the neutral fill of a secondary button or an alert button. */
    const val BUTTON_ACCENT = 0.22f
    /** Ours: the grey of a plain button and of one that is off: the label colour over a card, drawn solid. */
    const val BUTTON_PLAIN = 0.12f
    /** Ours: the main button on a dark ground, and how far a colour goes to black for a button there: white words read on it at 4.5:1. */
    const val BUTTON_MAIN = 0.32f
    const val BUTTON_DEEP = 0.45f
    const val BUTTON_OFF = 0.07f
    /** Ours: the fill of the badge behind a row icon or a brand mark. */
    const val BADGE = 0.12f
    /**
     * Ours: the see-through fill of a small coloured control and of your chat bubble (Send, Stop, a chosen option, a key held
     * down): the colour as a tint, its icon or text in the colour. The user asked for no solid orange or red fills.
     */
    const val FILL = 0.26f
    /** Ours: the content colour over a tool call capsule behind its arguments and result (an inset box). */
    const val INSET = 0.45f
    /** Ours: the wash of the label color behind the kind of a step, the widest that kind gets, and the height of the first line of a run. */
    const val TAG = 0.08f
    val stepTag: Dp = 120.dp
    val stepLine: Dp = 20.dp
    /** Ours: the small icons in the strip of a step (state, chevron). */
    val toolIcon: Dp = 16.dp
    /** The hourglass of a step, and the room of its check and X, which are [toolIcon]. */
    val stepMark: Dp = 20.dp
    /** The least height of the head of a strip (a step, folded thinking, a subagent). */
    val capsuleMin: Dp = 40.dp
    /** Ours: the wash of the label colour over a row or a menu item while it is touched ([UiPressIndication]). */
    const val PRESS_ALPHA = 0.10f
    /** Ours: the height of a small button under a row ([UiButton] small): lower than [hit]; the touch area stays 48 dp. */
    val smallButton: Dp = 32.dp
    /** Ours: the wash of the label colour under a selected flat row (the session on screen in the drawer). */
    const val SELECTED = 0.12f
    /** Ours: the fill and edge of a chat that needs you, and the dimmed inks of past chats in the side menu. */
    const val NEEDS_FILL = 0.09f
    const val NEEDS_EDGE = 0.24f
    const val PAST_MARK = 0.55f
    const val PAST_TITLE = 0.72f
    /** Font scale from which chat titles wrap to two lines and terminal pills take a full row. */
    const val LARGE_FONT_SCALE = 1.3f
    /** Ours: settings that wait for a download ([UiEnabled]), as a switch that is off limits. */
    const val OFF = 0.4f
    /** Apple, HIG Typography: iOS text styles at the default size, in points (size, leading). Weights are Apple's. */
    val title2 = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
    /** The one large number of a page (Cleanup). */
    val bigNumber = title2.let { it.copy(fontSize = it.fontSize * 2, lineHeight = it.lineHeight * 2) }
    val headline = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.sp) // 0: else the 0.5 sp of Material stays
    /** The title of an open chat in a list. */
    val chatRow = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
    val subhead = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal)
    val footnote = TextStyle(fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Normal)
    val caption1 = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal)
    val caption2 = TextStyle(fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.Normal)

    /** Apple, HIG Accessibility: a hit region is at least 44 x 44 pt. */
    val hit: Dp = 44.dp
    /** Voice mode: its two-way wave, compact height for landscape/bubbles, 48 dp actions, and live words alpha. */
    /** A button of the dock of a chat (subagents, test screen). */
    val dockButton = 52.dp
    /** The widest title of a chat tab: the chat on screen, and the others. */
    val tabHere = 180.dp
    val tabOther = 96.dp
    val voiceWave = 116.dp
    val voiceWaveCompact = 76.dp
    val voiceButton = 48.dp
    val voiceBarWidth = 4.dp
    val voiceBarGap = 4.dp
    val voiceHorizonGap = 3.dp
    val voiceLogo = 72.dp
    const val LIVE_WORDS = 0.7f
    /** The room of the chat title over the items of its menu. */
    val menuTitle = 240.dp

    /** Ours: the height of a chip (the chat tabs). Lower than [hit] so a row of tabs takes less room; the chips are wide. */
    val chip: Dp = 34.dp

    /** Ours: Apple gives no spacing values on these pages. One scale, used everywhere in Glass. */
    val margin: Dp = 16.dp
    /** The side padding of the chat text: a little more than [margin]. */
    val chatMargin: Dp = 20.dp
    /** The message box: its buttons and the gap between them. */
    val composerButton: Dp = 36.dp
    val composerGap: Dp = 12.dp
    /** The icon in a bar button and in a tab of the bottom bar; the pill behind the active tab. */
    val barIcon: Dp = 24.dp
    val tabPill: Dp = 68.dp
    /** With the bottom bar on, a swipe opens the side menu only from this strip, which starts where the Back gesture of Android ends. */
    val menuEdge: Dp = 28.dp
    val gap: Dp = 8.dp
    val rowHeight: Dp = 48.dp
    /** The vertical padding of a row, and the mark sizes of a row: every row of the app uses them. */
    val rowPad: Dp = 6.dp
    val rowIcon: Dp = 24.dp
    val rowChevron: Dp = 22.dp
    /** The icon in a pill ([UiPill], [UiPickPill]) and in a small button. */
    val pillIcon: Dp = 16.dp
    /** A compact row ([UiRow] compact): the sessions of the menu drawer. Still above the 44 dp hit region. */
    val compactRow: Dp = 48.dp
    /** The mark at the start of a compact row. */
    val compactMark: Dp = 20.dp
    /** The side menu flat rows: horizontal inset, leading mark slot, open/past agent marks, and status dot. */
    val menuRowPad: Dp = 10.dp
    val menuMarkSlot: Dp = 22.dp
    val menuMark: Dp = 18.dp
    val pastMark: Dp = 15.dp
    val statusDot: Dp = 7.dp
    /** The project icon before the project name in a detail line or a bar subtitle (the size of the brand mark there). */
    val detailIcon: Dp = 14.dp
    /** The width of a glass edge on a small part (a key of the keys row). */
    val hairline: Dp = 0.5.dp
    /** The room at the sides of the terminal text. */
    val termPad: Dp = 10.dp
    /** Ours: the border of the bubble window, drawn over its content along the rounded corners of the screen. */
    val windowBorder: Dp = 1.dp
    /** The space between rows that stand apart as their own cards (chats, sessions). */
    val cardGap: Dp = 6.dp
    /** The dim over the screen behind a sheet: the same in light and dark. */
    val scrim = Color.Black.copy(alpha = 0.45f)
    /** The disc of a button over a full screen picture: dark enough for a white picture. */
    val viewerDisc = Color.Black.copy(alpha = 0.62f)
    /** The dim behind a modal sheet: darker than [scrim], so the screen under it never reads through (docs/DESIGN.md). */
    val sheetScrim = Color.Black.copy(alpha = 0.65f)
    /** The 1 dp border of a sheet and of a card ([Palette.edge]). */
    val sheetBorderWidth: Dp = 1.dp
    /** Text on [scrim] (the "+3" on the last picture of a row): the same in light and dark. */
    val onScrim = Color.White
    /** The squircle behind a row icon and a brand mark ([UiBadge]). */
    val badge: Dp = 30.dp
    /** The height of a compact text field ([UiField]). */
    val field: Dp = 44.dp

    /** Ours, from the look of iOS (Apple gives no numbers): the switch, and the width of an alert. */
    val switchWidth: Dp = 51.dp
    val switchHeight: Dp = 31.dp
    val alertWidth: Dp = 300.dp
    /** The widest a dialog to read gets: a column that reads well on a wide screen. */
    val readWidth: Dp = 640.dp

    /**
     * The colors. The content layer is solid. OLED: a black ground, soft text (87 % white: pure white glows on black), neutral
     * fills in clear steps (group, control, sheet, menu) and few lines.
     */
    val dark = Palette(
        content = Color(0xFF000000), group = Color(0xFF121212), control = Color(0xFF222225), sheet = Color(0xFF121212), menu = Color(0xFF121212),
        edge = Color(0xFF2A2A2D), label = Color(0xFFDEDEDE), secondary = Color(0xFFA8A8A8), separator = Color(0x28FFFFFF),
        accent = Color(0xFFF0B454), onAccent = Color(0xFF000000), green = Color(0xFF6FCF8A), blue = Color(0xFF7DB4F5),
    )
    /** OLED with [AppTheme.softBlack]. */
    val soft = Palette(
        content = Color(0xFF0A0A0A), group = Color(0xFF171717), control = Color(0xFF272729), sheet = Color(0xFF171717), menu = Color(0xFF171717),
        edge = dark.edge, label = dark.label, secondary = dark.secondary, separator = dark.separator,
        accent = dark.accent, onAccent = dark.onAccent, green = dark.green, blue = dark.blue,
    )
    /** Dark: a grey ground. */
    val grey = Palette(
        content = Color(0xFF1C1C1E), group = Color(0xFF2C2C2E), control = Color(0xFF2C2C2E), sheet = Color(0xFF242426), menu = Color(0xFF3A3A3C),
        edge = Color(0xFF3A3A3C), label = Color(0xFFF2F2F2), secondary = Color(0xFFA8A8AD), separator = Color(0x33FFFFFF),
        accent = Color(0xFFFF9F0A), onAccent = Color(0xFF000000), green = Color(0xFF30D158), blue = Color(0xFF64B0FF),
    )
    val light = Palette(
        content = Color(0xFFF2F2F7), group = Color(0xFFFFFFFF), control = Color(0xFFFFFFFF), sheet = Color(0xFFFFFFFF), menu = Color(0xFFFFFFFF),
        edge = Color(0xFFD3D3D8), label = Color(0xFF000000), secondary = Color(0xFF66666B), separator = Color(0x4A3C3C43),
        accent = Color(0xFFC77700), onAccent = Color(0xFF000000), green = Color(0xFF1F7A35), blue = Color(0xFF1A62B3), accentText = Color(0xFF9A5C00),
    )

    class Palette(
        val content: Color,
        /** A card, a list block, the message box. */
        val group: Color,
        /** A bar button. */
        val control: Color,
        /** A sheet, an alert, the drawer. */
        val sheet: Color,
        /** A popup menu. */
        val menu: Color,
        /** The 1 dp edge of a card, a sheet and a menu. */
        val edge: Color,
        val label: Color, val secondary: Color, val separator: Color, val accent: Color, val onAccent: Color,
        /** The color of a switch that is on, and of done. */
        val green: Color,
        /** A chat that works. */
        val blue: Color,
        /** The accent for text (inline code, file names, links): 4.5:1 on the ground. The plain accent is enough on dark. */
        val accentText: Color = accent,
    ) {
        val isDark = content.red < 0.5f
        /** Your message in a chat: a calm block of the accent. */
        val bubble = accent.copy(alpha = 0.18f).compositeOver(content)
        private var picked: Pair<Int, Palette>? = null

        /** [AppTheme.outlines]: every box has the color of the ground, and only its line shows. */
        val outlined by lazy { Palette(content, content, control, content, content, edge, label, secondary, separator, accent, onAccent, green, blue, accentText) }

        /** This palette with the accent [argb] of the user (0: its own). One copy for each pick: readers compare by identity. */
        fun accented(argb: Int): Palette {
            if (argb == 0) return this
            picked?.takeIf { it.first == argb }?.let { return it.second }
            val c = Color(argb)
            return Palette(content, group, control, sheet, menu, edge, label, secondary, separator, readable(c, content), onAccent, green, blue, readable(c, content, 4.5f))
                .also { picked = argb to it }
        }
    }
}

/** How fast the motion of a part runs: the chat has the speed of the user ([AppTheme.chatSpeed]), all else 1. */
internal val LocalMotionSpeed = androidx.compose.runtime.compositionLocalOf { 1f }

/** Glass motion. Springs for touch, tweens for fades. With the system animations off (Reduce Motion) nothing moves: every spec snaps. */
object UiMotion {
    /** Ours: the size a part sinks to while it is pressed ([pressScale]): a small button, a pill, a wide card. */
    const val PRESS_BUTTON = 0.9f
    const val PRESS_PILL = 0.96f
    const val PRESS_CARD = 0.98f

    /** The speed here ([LocalMotionSpeed]): a time is divided by it, a stiffness takes its square. Less motion keeps 1. */
    @Composable
    fun speed(): Float = if (Motion.reduced()) 1f else LocalMotionSpeed.current
    @Composable
    private fun time(ms: Int) = (ms / speed()).toInt()
    @Composable
    private fun stiff(stiffness: Float) = speed().let { stiffness * it * it }

    @Composable
    fun <T> press(): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (Motion.off()) androidx.compose.animation.core.snap() else androidx.compose.animation.core.spring(dampingRatio = 0.6f, stiffness = 700f)
    @Composable
    fun <T> fade(ms: Int = Motion.SMALL): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (Motion.off()) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(time(ms))
    @Composable
    fun <T> settle(): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (Motion.off()) androidx.compose.animation.core.snap() else androidx.compose.animation.core.spring(dampingRatio = 0.86f, stiffness = stiff(850f))
    /** A button that joins or leaves the dock of a chat ([SideDock]): the capsule grows and shrinks with it. */
    @Composable fun dockIn() = androidx.compose.animation.fadeIn(fade()) + androidx.compose.animation.expandVertically(settle())
    @Composable fun dockOut() = androidx.compose.animation.fadeOut(fade()) + androidx.compose.animation.shrinkVertically(collapse())
    /** A close: shorter than [settle], no overshoot, at full speed from the first frame, so the tap has an answer at once. */
    @Composable
    fun <T> collapse(): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (Motion.off()) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(time(Motion.SMALL), easing = androidx.compose.animation.core.LinearOutSlowInEasing)

    /**
     * The rise: letters in the message box and in a reply, a new row of the chat, a sent message that lifts off. All leave at full
     * speed and stop softly ([riseEase]). [rise] moves a whole row; letters are drawn by [RisingLetters].
     */
    fun riseEase(t: Float) = 1f - (1f - t.coerceIn(0f, 1f)).let { it * it * it }
    val lettersRise = 5.dp
    val rowRise = 18.dp
    const val ROW_SCALE = 0.97f
    const val LETTERS_MS = 160
    const val ROW_MS = 220
    @Composable
    fun <T> rise(): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (Motion.reduced()) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(time(ROW_MS), easing = ::riseEase)
    /** The chat glides to its newest row ([glideToEnd]): the spring of a list scroll. */
    fun follow(): androidx.compose.animation.core.AnimationSpec<Float> =
        androidx.compose.animation.core.spring(stiffness = androidx.compose.animation.core.Spring.StiffnessMedium * AppTheme.chatSpeed * AppTheme.chatSpeed)

    /**
     * The close of the menu drawer: the push spring with no overshoot. It takes the speed of a fling as its start speed, so the
     * panel leaves at the speed of the finger; from rest it slides the whole way in about 150 ms, as the menu of the Claude app.
     */
    @Composable
    fun <T> drawerClose(): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (Motion.off()) androidx.compose.animation.core.snap() else androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = DRAWER_STIFFNESS)
    private const val DRAWER_STIFFNESS = 1400f

    /** Ours: the spring of a push and of a tab change. No overshoot, so a screen stops at its edge; it keeps the speed of the finger. */
    private const val PUSH_STIFFNESS = 500f


    /** The spring of the switch between a chat and its terminal ([switchReveal]): the push spring, on a 0..1 value. */
    fun reveal(): androidx.compose.animation.core.FiniteAnimationSpec<Float> =
        androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = PUSH_STIFFNESS, visibilityThreshold = 0.001f)

    /** The shake of a key in the edit mode of the keys row: a short back and forth, repeated. The caller skips it with Reduce Motion. */
    fun wiggle(): androidx.compose.animation.core.DurationBasedAnimationSpec<Float> = androidx.compose.animation.core.tween(WIGGLE_MS)
    private const val WIGGLE_MS = 140

    /** Voice mode visualizer smoothing rates (1/s): snappy rise like FluidText, calm horizon hand-over. */
    const val VOICE_ATTACK = 36f
    const val VOICE_USER_ATTACK = 42f
    const val VOICE_DECAY = 11f
    const val VOICE_HORIZON_RATE = 7.5f
    const val VOICE_BLEND_RATE = 9f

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

    /** New words in the place of old ones: the old rise and fade, the new follow from below. Role: swap ([UiSwapText]). */
    @Composable
    fun swap(up: Boolean = true): androidx.compose.animation.ContentTransform {
        val size = androidx.compose.animation.SizeTransform(clip = false)
        if (Motion.off()) return androidx.compose.animation.ContentTransform(androidx.compose.animation.EnterTransition.None, androidx.compose.animation.ExitTransition.None, sizeTransform = size)
        val fade = fade<Float>()
        val move = settle<IntOffset>()
        val d = if (up) 1 else -1
        return androidx.compose.animation.ContentTransform(
            androidx.compose.animation.slideInVertically(move) { d * it / 2 } + androidx.compose.animation.fadeIn(fade),
            androidx.compose.animation.slideOutVertically(move) { -d * it / 2 } + androidx.compose.animation.fadeOut(fade), sizeTransform = size,
        )
    }

    /** The next screen at once: motion is off. */
    private fun cut() = androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None

    /** One screen that turns into the next in place (New Chat into its chat): a cross fade on the push spring. Role: morph. */
    fun morph(): androidx.compose.animation.ContentTransform {
        if (AppTheme.motion == MotionLevel.Off) return cut()
        val fade = androidx.compose.animation.core.spring<Float>(dampingRatio = 1f, stiffness = PUSH_STIFFNESS)
        return androidx.compose.animation.fadeIn(fade) togetherWith androidx.compose.animation.fadeOut(fade)
    }

    /**
     * A push (a chat, a Settings page): the new screen slides in over the old one, which moves 30 % to the side and dims a little.
     * A spring, not a fixed curve, so the motion stays smooth when it is cut short. [reduced]: a cross fade instead of a slide.
     */
    fun push(forward: Boolean, reduced: Boolean): androidx.compose.animation.ContentTransform {
        if (AppTheme.motion == MotionLevel.Off) return cut()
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
fun UiTheme(keepAccent: Boolean = false, content: @Composable () -> Unit) {
    val p = uiPaletteOf()
    // Remember the scheme: ColorScheme compares by identity, so a new copy on each recomposition redraws every reader below.
    // One scheme while the base, palette and accent stay.
    val base = MaterialTheme.colorScheme
    val cs = remember(base, p, keepAccent) { base.copy(
        background = p.content, onBackground = p.label, surface = p.group, onSurface = p.label, onSurfaceVariant = p.secondary,
        surfaceVariant = p.group, surfaceContainerLowest = p.group, surfaceContainerLow = p.group, surfaceContainer = p.group,
        surfaceContainerHigh = p.group, surfaceContainerHighest = p.group,
        // Apple keeps the accent for the one prominent action: the shared controls (switches, sliders, filled buttons) are neutral.
        // [keepAccent]: the terminal screen keeps the accent on its buttons, links and ring.
        primary = p.accent, onPrimary = Color.Black, secondaryContainer = p.accent.copy(alpha = 0.18f), onSecondaryContainer = p.accentText,
        outline = p.separator, outlineVariant = p.separator,
    ) }
    val t = MaterialTheme.typography
    val type = remember(t) {
        t.copy(
            bodyLarge = UiTokens.body, bodyMedium = UiTokens.subhead, bodySmall = UiTokens.footnote,
            titleLarge = UiTokens.title2, titleMedium = UiTokens.headline, titleSmall = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold),
            labelLarge = UiTokens.headline, labelMedium = UiTokens.footnote, labelSmall = UiTokens.caption1,
        )
    }
    val baseShapes = MaterialTheme.shapes
    val shapes = remember(baseShapes) {
        baseShapes.copy(
            extraLarge = Corners.box, large = Corners.box,
            extraSmall = Corners.row, small = Corners.row,
        )
    }
    MaterialTheme(colorScheme = cs, typography = type, shapes = shapes) {
        // The cursor handles and the selected text are in the accent everywhere in Glass (Apple: the tint color).
        // Every tappable row and menu item shows the same press highlight (the Material ripple came late in a scroll and was faint).
        val press = remember(p) { UiPressIndication(p.label.copy(alpha = UiTokens.PRESS_ALPHA)) }
        val selectionColors = remember(p.accent) {
            androidx.compose.foundation.text.selection.TextSelectionColors(p.accent, p.accent.copy(alpha = UiTokens.SELECTION_ALPHA))
        }
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.foundation.text.selection.LocalTextSelectionColors provides selectionColors,
            androidx.compose.foundation.LocalIndication provides press,
            // An uncoloured Text falls back to this, never to black on the dark glass.
            androidx.compose.material3.LocalContentColor provides p.label,
            content = content,
        )
    }
}

/**
 * The press highlight of Glass (role: press, for rows and menu items; buttons scale instead). It shows at once on a touch, stays
 * at least [PRESS_HOLD_MS] so a quick tap is seen, then fades out in [Motion.SMALL]. [UiTheme] makes it the [LocalIndication].
 */
internal class UiPressIndication(private val color: Color) : androidx.compose.foundation.IndicationNodeFactory {
    override fun create(interactionSource: androidx.compose.foundation.interaction.InteractionSource): androidx.compose.ui.node.DelegatableNode =
        Node(interactionSource, color)
    override fun equals(other: Any?) = other is UiPressIndication && other.color == color
    override fun hashCode() = color.hashCode()

    private class Node(val source: androidx.compose.foundation.interaction.InteractionSource, val color: Color) :
        Modifier.Node(), androidx.compose.ui.node.DrawModifierNode {
        val shown = androidx.compose.animation.core.Animatable(0f)
        override fun onAttach() {
            coroutineScope.launch {
                var pressedAt = 0L
                var out: kotlinx.coroutines.Job? = null
                source.interactions.collect { i ->
                    when (i) {
                        is androidx.compose.foundation.interaction.PressInteraction.Press -> {
                            out?.cancel(); pressedAt = android.os.SystemClock.uptimeMillis()
                            launch { shown.snapTo(1f) }
                        }
                        is androidx.compose.foundation.interaction.PressInteraction.Release, is androidx.compose.foundation.interaction.PressInteraction.Cancel -> {
                            out = launch {
                                kotlinx.coroutines.delay((PRESS_HOLD_MS - (android.os.SystemClock.uptimeMillis() - pressedAt)).coerceAtLeast(0))
                                shown.animateTo(0f, androidx.compose.animation.core.tween(Motion.SMALL))
                            }
                        }
                    }
                }
            }
        }
        override fun androidx.compose.ui.graphics.drawscope.ContentDrawScope.draw() {
            drawContent()
            val a = shown.value
            if (a > 0f) drawRect(color.copy(alpha = color.alpha * a))
        }
    }

    private companion object { const val PRESS_HOLD_MS = 120L }
}

/** A text that changes while it is on screen (a title, a state, a value): the words swap with motion, never in one frame. */
@Composable
fun UiSwapText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier, maxLines: Int = 1) {
    val swap = UiMotion.swap()
    androidx.compose.animation.AnimatedContent(text, modifier, transitionSpec = { swap }, contentAlignment = Alignment.CenterStart, label = "swapText") {
        Text(it, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

/** A number that changes while it is on screen: each digit that changes rolls, up for more and down for less. [text] may hold a unit. */
@Composable
fun UiCountText(value: Int, style: TextStyle, color: Color, modifier: Modifier = Modifier, text: String = "$value") {
    val last = remember { intArrayOf(value) }
    val up = value >= last[0]
    androidx.compose.runtime.SideEffect { last[0] = value }
    val swap = UiMotion.swap(up)
    Row(modifier.semantics(mergeDescendants = true) { contentDescription = text }) {
        // Keyed from the end, so the ones stay the ones when a digit is added.
        text.forEachIndexed { i, c ->
            androidx.compose.runtime.key(text.length - i) {
                androidx.compose.animation.AnimatedContent(c, Modifier.clearAndSetSemantics {}, transitionSpec = { swap }, label = "digit") {
                    Text("$it", style = style.copy(fontFeatureSettings = "tnum"), color = color, maxLines = 1)
                }
            }
        }
    }
}

/** The fill of a key cap. Glass paints a tray and its caps in one colour, so a cap gets a wash of the label colour. */
@Composable
internal fun capColor(): Color = uiPaletteOf().label.copy(alpha = 0.14f)

@Composable
internal fun uiPaletteOf(): UiTokens.Palette {
    // The app theme sets the Material background: OLED is pure black, Dark is grey, Light is light. System follows the phone.
    val bg = MaterialTheme.colorScheme.background
    fun oled(p: UiTokens.Palette) = if (AppTheme.outlines) p.outlined else p
    return when {
        bg.red + bg.green + bg.blue >= 1.5f -> UiTokens.light
        bg == Color.Black -> oled(UiTokens.dark)
        bg == UiTokens.soft.content -> oled(UiTokens.soft)
        else -> UiTokens.grey
    }.accented(AppTheme.accent)
}

/**
 * The one box of the app, with the look of the message box: the fill of the theme, a thin line and a corner of [Corners]. Every part that
 * holds content uses it (scripts/ui-lint.sh). [pressed] makes the fill a little stronger. [tint]: a color over the fill (the chat on
 * screen, a pick). [line]: a color of the state in place of the quiet line.
 */
@Composable
fun Modifier.glass(shape: Shape = Corners.box, pressed: Boolean = false, tint: Color = Color.Transparent, line: Color = Color.Unspecified): Modifier {
    val p = uiPaletteOf()
    val fill = if (pressed) p.label.copy(alpha = 0.10f).compositeOver(p.group) else p.group
    return clip(shape).background(tint.compositeOver(fill)).border(1.dp, line.takeOrElse { p.edge }, shape)
}

/**
 * A prominent glass button ground (Apple, Liquid Glass: a tinted glass button for the main action): [glass] with an accent tint
 * over it. The label is [UiTokens.Palette.accentText]. One look for New Chat, Start Chat and the main button of a card; a solid
 * orange slab did not fit the glass (the user asked).
 */
@Composable
fun Modifier.uiTint(shape: Shape, enabled: Boolean = true, pressed: Boolean = false): Modifier {
    val p = uiPaletteOf()
    val tint by androidx.compose.animation.animateColorAsState(
        p.accent.copy(alpha = if (enabled) UiTokens.TINT else UiTokens.TINT_OFF), UiMotion.fade(), label = "uiTint",
    )
    return glass(shape, pressed).background(tint, shape)
}

/**
 * The press of a button, pill or card (role: press): the part sinks to [amount] of its size while a finger is down and springs back
 * on release. Put it first in the chain, before the clip and the ground, so the whole part sinks. It watches the touch and takes
 * nothing, so the clickable after it works as before; a scroll that takes the drag lets the part rise again. Reduce Motion: no sink.
 */
internal fun Modifier.pressScale(amount: Float = UiMotion.PRESS_BUTTON): Modifier = composed {
    var down by remember { mutableStateOf(false) }
    val still = Motion.off()
    val s by androidx.compose.animation.core.animateFloatAsState(if (down && !still) amount else 1f, UiMotion.press(), label = "pressScale")
    graphicsLayer { scaleX = s; scaleY = s }.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
            down = true
            while (true) {
                val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Final)
                if (e.changes.none { it.pressed } || e.changes.any { it.isConsumed && it.positionChanged() }) break
            }
            down = false
        }
    }
}

/** A bar button (44 dp): the icon alone, a rounded square shows only on a touch. [label] is the accessibility label. [onLongClick]: an optional long press. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun UiIconButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color? = null, prominent: Boolean = false, iconSize: Dp = UiTokens.barIcon, onLongClick: (() -> Unit)? = null) {
    val p = uiPaletteOf()
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val shape = Corners.row
    val fill by androidx.compose.animation.animateColorAsState(
        when {
            prominent && pressed -> p.accent.copy(alpha = 0.82f)
            prominent -> p.accent
            pressed -> p.label.copy(alpha = 0.10f)
            else -> p.label.copy(alpha = 0f)
        },
        UiMotion.fade(), label = "iconBtnFill",
    )
    Box(
        modifier.pressScale().size(UiTokens.hit)
            .clip(shape).background(fill, shape)
            .combinedClickable(src, null, role = Role.Button, onClick = onClick, onLongClick = onLongClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(iconSize), tint = tint ?: if (prominent) p.onAccent else p.label) }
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
    UiTab("tunnel", "Tunnel", UiIcons.Tunnel),
)

/** The pref of Settings, Look: true folds the thinking text of the agent into one row (a tap opens it). Off by default. */
const val COLLAPSE_THINKING = "collapse_thinking"

/** A chat of this many tokens or more asks before a send to a cold prompt cache (a resume, or a send after the cache expired): it sends them all again. */
const val BIG_CHAT_TOKENS = 100_000L


/** The free space at the end of a home page: the system navigation bar and a margin. */
@Composable
internal fun uiFoot(): Dp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + UiTokens.margin * 2

/**
 * A search field (Apple, Search fields): a glass capsule with a magnifier, a placeholder and a clear button.
 */
@Composable
internal fun UiSearchField(query: String, onQuery: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String = "Search") {
    val p = uiPaletteOf()
    Row(modifier.fillMaxWidth().heightIn(min = UiTokens.hit).glass(Corners.pill).padding(horizontal = UiTokens.margin), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Search, null, Modifier.size(20.dp), tint = p.secondary)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text(placeholder, style = UiTokens.body, color = p.secondary)
            androidx.compose.foundation.text.BasicTextField(
                query, onQuery, Modifier.fillMaxWidth().semantics { contentDescription = placeholder }, singleLine = true,
                textStyle = UiTokens.body.copy(color = p.label), cursorBrush = androidx.compose.ui.graphics.SolidColor(p.accent),
            )
        }
        if (query.isNotEmpty()) UiClear { onQuery("") }
    }
}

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
    Column(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin).padding(bottom = Space.lg).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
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
 * A segmented control (Apple, HIG Segmented controls): a few exclusive choices in one capsule. One thumb marks the choice and slides to a
 * new one. The tap shows at once; [selected] confirms it when the agent reports it.
 */
@Composable
fun UiSegmented(options: List<String>, selected: String?, copy: Boolean = true, onPick: (String) -> Unit) {
    val p = uiPaletteOf()
    var picked by remember(selected) { mutableStateOf(selected) }
    val index = options.indexOf(picked).coerceAtLeast(0)
    val density = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Six to eight effort levels in one line were cut: they take two lines then.
        val perRow = segmentsPerRow(options.size, maxWidth.value, density.fontScale)
        val shape = if (perRow == options.size) Corners.pill else Corners.row
        val w = (maxWidth - 6.dp) / perRow
        val h = maxOf(34.dp, with(density) { UiTokens.footnote.lineHeight.toDp() } + 8.dp)
        val x by androidx.compose.animation.core.animateFloatAsState((index % perRow).toFloat(), UiMotion.settle(), label = "segment")
        val y by androidx.compose.animation.core.animateFloatAsState((index / perRow).toFloat(), UiMotion.settle(), label = "segmentRow")
        Box(Modifier.fillMaxWidth().clip(shape).background(p.label.copy(alpha = 0.10f)).padding(3.dp)) {
            if (picked in options) Box(
                Modifier.matchParentSize().wrapContentSize(Alignment.TopStart).offset { IntOffset((w.toPx() * x).roundToInt(), (h.toPx() * y).roundToInt()) }
                    .size(w, h).clip(shape).background(p.label.copy(alpha = 0.22f)),
            )
            Column(Modifier.fillMaxWidth()) {
                options.chunked(perRow).forEach { line ->
                    Row(Modifier.fillMaxWidth()) {
                        line.forEach { o ->
                            Box(
                                Modifier.weight(1f).height(h).clip(shape).selectable(o == picked, enabled = LocalUiEnabled.current, role = Role.RadioButton) { picked = o; onPick(o) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(if (copy) uiTitle(o) else o, style = UiTokens.footnote.copy(fontWeight = if (o == picked) FontWeight.SemiBold else FontWeight.Normal), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        // A shorter last line keeps the width of the segments.
                        repeat(perRow - line.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

/** Ours: the narrowest segment that shows its word ("Default", "Medium") at the normal font size, in dp. */
private const val SEGMENT_MIN = 52f

/** How many of [count] segments go on one line of a control [width] dp wide: all, else half. */
internal fun segmentsPerRow(count: Int, width: Float, fontScale: Float) =
    if (count <= 3 || width / count >= SEGMENT_MIN * fontScale) count else (count + 1) / 2

/*
 * The shared controls of the Settings pages, Storage and the other shared screens: the control of Apple's spec (a filled capsule,
 * a filled field with no outline). The callers name these without an import.
 */

/**
 * What a button does gives its colour. One flat, solid fill, with an ink that reads on it: no tint, no rim, no glass.
 * [Main] the one main action (Open, Save, Allow): a light grey, the text colour on a light ground. [Agent] what goes to the agent (Send, New Chat): the accent.
 * [Danger] it stops or deletes: red. [Go] it starts something that runs on: green. [Plain] every other button: grey.
 */
internal enum class ButtonKind { Main, Agent, Danger, Go, Plain }

/** The fill and the ink of a button of [kind]. */
@Composable
internal fun buttonColors(kind: ButtonKind, enabled: Boolean = true): Pair<Color, Color> {
    val p = uiPaletteOf()
    val grey = p.label.copy(alpha = UiTokens.BUTTON_PLAIN).compositeOver(p.group)
    if (!enabled) return p.label.copy(alpha = UiTokens.BUTTON_OFF).compositeOver(p.group) to p.secondary.copy(alpha = UiTokens.LIVE_WORDS)
    // On a dark ground a bright slab blinds: the colours are deep there, with light words. On a light ground the text colour is dark already.
    fun solid(c: Color) = (if (p.isDark) lerp(c, Color.Black, UiTokens.BUTTON_DEEP) else c).let { it to if (p.isDark) Color.White else onColor(it) }
    return when (kind) {
        ButtonKind.Main -> if (p.isDark) p.label.copy(alpha = UiTokens.BUTTON_MAIN).compositeOver(p.group) to Color.White else p.label to p.content
        ButtonKind.Agent -> solid(p.accent)
        ButtonKind.Danger -> solid(MaterialTheme.colorScheme.error)
        ButtonKind.Go -> solid(p.green)
        ButtonKind.Plain -> grey to p.label
    }
}

/** The ground of a button of [kind]. It looks the same in a dialog, over a busy chat and while the phone is hot. */
@Composable
internal fun Modifier.uiButtonSurface(kind: ButtonKind, enabled: Boolean = true): Modifier {
    val fill by androidx.compose.animation.animateColorAsState(buttonColors(kind, enabled).first, UiMotion.fade(), label = "buttonFill")
    return clip(Corners.pill).background(fill, Corners.pill)
}

/**
 * A flat tinted squircle badge behind an icon or mark. [content] is drawn centred on it.
 */
@Composable
fun UiBadge(tint: Color? = null, size: Dp = UiTokens.badge, content: @Composable () -> Unit) {
    val p = uiPaletteOf()
    val c = tint ?: p.label
    val shape = Corners.small
    Box(
        Modifier.size(size).clip(shape).background(c.copy(alpha = 0.14f), shape),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/**
 * A compact text field: a glass fill, a hairline border and a focus ring in the accent. A placeholder says the purpose, a Clear
 * button sits at the trailing end (Apple, Text fields). The parameters follow the Material field that it replaces, so a caller
 * keeps its call. [label] shows as the placeholder.
 */
@Composable
fun UiField(
    value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, readOnly: Boolean = false,
    textStyle: TextStyle = UiTokens.body,
    label: @Composable (() -> Unit)? = null, placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null, trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null, suffix: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null, isError: Boolean = false,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default,
    singleLine: Boolean = false, maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE, minLines: Int = 1,
) {
    val p = uiPaletteOf()
    val red = MaterialTheme.colorScheme.error
    val src = remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    val shape = Corners.row
    val ring by androidx.compose.animation.animateColorAsState(
        when { isError -> red; focused -> p.accent; else -> p.label.copy(alpha = 0.16f) }, UiMotion.fade(), label = "fieldRing",
    )
    val fill by androidx.compose.animation.animateColorAsState(p.label.copy(alpha = if (!enabled) 0.04f else if (focused) 0.10f else 0.07f), UiMotion.fade(), label = "fieldFill")
    val ink = if (enabled) p.label else p.secondary
    Column(modifier) {
        androidx.compose.foundation.text.BasicTextField(
            value, onValueChange, Modifier.fillMaxWidth(), enabled, readOnly,
            textStyle = textStyle.copy(color = ink),
            keyboardOptions = keyboardOptions, keyboardActions = keyboardActions, singleLine = singleLine, maxLines = maxLines, minLines = minLines,
            visualTransformation = visualTransformation, interactionSource = src,
            cursorBrush = androidx.compose.ui.graphics.SolidColor(p.accent),
            decorationBox = { inner ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = UiTokens.field).clip(shape).background(fill, shape)
                        .border(BorderStroke(if (focused || isError) 1.5.dp else 1.dp, ring), shape).padding(start = UiTokens.margin, end = if (value.isNotEmpty() && enabled && !readOnly || trailingIcon != null) 0.dp else UiTokens.margin, top = Space.xs, bottom = Space.xs),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap),
                ) {
                    leadingIcon?.let { Box(Modifier.size(UiTokens.rowIcon), contentAlignment = Alignment.Center) { it() } }
                    prefix?.let { it() }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) (placeholder ?: label)?.let {
                            androidx.compose.runtime.CompositionLocalProvider(
                                androidx.compose.material3.LocalTextStyle provides textStyle.copy(color = p.secondary),
                                androidx.compose.material3.LocalContentColor provides p.secondary,
                            ) { it() }
                        }
                        inner()
                    }
                    suffix?.let { it() }
                    if (trailingIcon != null) trailingIcon()
                    else if (value.isNotEmpty() && enabled && !readOnly) UiClear { onValueChange("") }
                }
            },
        )
        if (supportingText != null) Box(Modifier.padding(start = UiTokens.margin, top = Space.xs)) {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.material3.LocalTextStyle provides UiTokens.footnote.copy(color = if (isError) red else p.secondary),
                androidx.compose.material3.LocalContentColor provides if (isError) red else p.secondary,
            ) { supportingText() }
        }
    }
}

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

/** An alert: the alert of Apple ([UiAlert]). The callers name it without an import. */
@Composable
internal fun AlertDialog(
    onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit, modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null, icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null, text: (@Composable () -> Unit)? = null,
) {
    UiAlert(onDismissRequest, title, text, confirmButton, dismissButton)
}

private val SAYS_NO = Regex("^(Cancel|Abort|Stop|Skip|Deny|Discard)\\b|^No(,|$)")

/**
 * True for a [label] that says no or ends something ("Cancel", "Stop", "No, keep planning"). Every shared button, menu item and action row shows it in
 * red by itself. What closes or deletes (Close Chat, Remove) still says `destructive`.
 */
internal fun saysNo(label: String) = SAYS_NO.containsMatchIn(label)

/**
 * A button of an alert (Apple): a full-width label in a [UiAlert] slot, in the colour of its [ButtonKind].
 */
@Composable
fun UiAlertButton(label: String, destructive: Boolean = false, main: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    // Beside a filled red Delete, a red Cancel stays grey with red words: the two never look the same.
    val no = !destructive && saysNo(label)
    val kind = if (destructive) ButtonKind.Danger else if (main && !no) ButtonKind.Main else ButtonKind.Plain
    val ink by androidx.compose.animation.animateColorAsState(if (no && enabled) MaterialTheme.colorScheme.error else buttonColors(kind, enabled).second, UiMotion.fade(), label = "alertInk")
    Box(
        Modifier.fillMaxWidth().pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.hit)
            .uiButtonSurface(kind, enabled)
            .clickable(src, null, enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = UiTokens.gap),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            uiTitle(label), style = UiTokens.body.copy(fontWeight = if (main || destructive) FontWeight.SemiBold else FontWeight.Normal),
            color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

/** The ground of a tray that holds keys or chips inside a group: a faint wash of the label color. */
@Composable
internal fun trayColor(): Color = uiPaletteOf().label.copy(alpha = 0.06f)

/** Where a menu opens: the place of its panel, and the point it grows out of (0 to 1 of its width and height). */
internal data class MenuPlace(val x: Int, val y: Int, val fromX: Float, val fromY: Float)

/**
 * The place of a menu of [w] x [h] at its button ([left], [top], [right], [bottom]) in a window of [windowW] x [windowH]. Its edge lines up with the
 * edge of the button on the side of the screen where the button is ([end] forces the end), and never comes closer to the side of the screen
 * than [margin], the margin of every page. It opens [gap] under the button, or over it when the room below is short.
 */
internal fun menuPlace(left: Int, top: Int, right: Int, bottom: Int, windowW: Int, windowH: Int, w: Int, h: Int, margin: Int, gap: Int, end: Boolean = false): MenuPlace {
    val row = right - left > windowW / 2 // a whole row: the menu starts where the row starts
    val atEnd = end || (!row && (left + right) / 2 > windowW / 2)
    val x = (if (atEnd) right - w else left).coerceIn(margin, (windowW - margin - w).coerceAtLeast(margin))
    val below = bottom + gap + h <= windowH
    val y = (if (below) bottom + gap else top - gap - h).coerceIn(0, (windowH - h).coerceAtLeast(0))
    val fromX = if (row) (if (atEnd) 1f else 0f) else (((left + right) / 2f - x) / w.coerceAtLeast(1)).coerceIn(0f, 1f)
    return MenuPlace(x, y, fromX, if (below) 0f else 1f)
}

/**
 * The popup menu of Glass: every popup menu of the app uses it, in a Box with the button that opens it ([menuPlace]). Items are [UiMenuItem].
 * [end]: at the end of a row (the row shows its value there).
 */
@Composable
fun UiDropdownMenu(
    expanded: Boolean, onDismissRequest: () -> Unit, modifier: Modifier = Modifier,
    offset: androidx.compose.ui.unit.DpOffset = androidx.compose.ui.unit.DpOffset(0.dp, 0.dp),
    end: Boolean = false,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val p = uiPaletteOf()
    // A native popup: it stays inside the window.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val gap = with(density) { (offset.y + Space.xs).roundToPx() }
    val margin = with(density) { UiTokens.margin.roundToPx() }
    // The menu grows out of its button.
    var corner by remember { mutableStateOf(androidx.compose.ui.graphics.TransformOrigin(0f, 0f)) }
    val provider = remember(gap, margin, end) {
        object : androidx.compose.ui.window.PopupPositionProvider {
            override fun calculatePosition(anchorBounds: androidx.compose.ui.unit.IntRect, windowSize: androidx.compose.ui.unit.IntSize, layoutDirection: androidx.compose.ui.unit.LayoutDirection, popupContentSize: androidx.compose.ui.unit.IntSize): IntOffset {
                val at = menuPlace(anchorBounds.left, anchorBounds.top, anchorBounds.right, anchorBounds.bottom, windowSize.width, windowSize.height, popupContentSize.width, popupContentSize.height, margin, gap, end)
                corner = androidx.compose.ui.graphics.TransformOrigin(at.fromX, at.fromY)
                return IntOffset(at.x, at.y)
            }
        }
    }
    val state = remember { androidx.compose.animation.core.MutableTransitionState(false) }
    state.targetState = expanded
    if (state.currentState || state.targetState) androidx.compose.ui.window.Popup(
        popupPositionProvider = provider, onDismissRequest = onDismissRequest,
        properties = androidx.compose.ui.window.PopupProperties(focusable = true),
    ) {
        // A menu keeps its speed, also over the chat.
        androidx.compose.runtime.CompositionLocalProvider(LocalMotionSpeed provides 1f) { androidx.compose.animation.AnimatedVisibility(
            state,
            enter = androidx.compose.animation.fadeIn(UiMotion.fade()) + androidx.compose.animation.scaleIn(UiMotion.drawerClose(), initialScale = 0.6f, transformOrigin = corner),
            exit = androidx.compose.animation.fadeOut(UiMotion.fade()) + androidx.compose.animation.scaleOut(UiMotion.drawerClose(), targetScale = 0.8f, transformOrigin = corner),
        ) {
            val shape = Corners.box
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides p.label) {
                Column(
                    modifier.glass(shape)
                        .width(androidx.compose.foundation.layout.IntrinsicSize.Max).verticalScroll(rememberScrollState()).padding(vertical = Space.sm),
                    content = content,
                )
            }
        } }
    }
}

/**
 * A count on the top end of a round button ([UiIconButton] in a Box): white for a plain count, the accent for something new
 * that waits for you ([accent]). Over 99 it shows "99+".
 */
@Composable
fun androidx.compose.foundation.layout.BoxScope.UiCountBadge(n: Int, accent: Boolean = false) {
    val p = uiPaletteOf()
    UiCountText(
        n, UiTokens.caption1.copy(fontWeight = FontWeight.SemiBold), if (accent) p.onAccent else p.content,
        Modifier.align(Alignment.TopEnd).clip(Corners.pill).background(if (accent) p.accent else p.label).padding(horizontal = 5.dp),
        text = if (n > 99) "99+" else "$n",
    )
}

/** The top of the menu button under the status bar: every bar places it at the same height, so it does not jump between screens. */
internal val MENU_TOP = 10.dp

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

/** The motion of a list item that comes, goes or moves in a lazy list: fade in, settle to its new place, fade out. Role: list item. */
@Composable
fun androidx.compose.foundation.lazy.LazyItemScope.uiItem(): Modifier =
    Modifier.animateItem(fadeInSpec = UiMotion.fade(Motion.SCREEN), placementSpec = UiMotion.settle(), fadeOutSpec = UiMotion.fade())

/**
 * True while the phone is hot (thermal status MODERATE or worse): the screen then gets no 120 Hz vote ([fastVote]), so the phone
 * can cool. Android throttles the CPU at these levels.
 */
@Composable
internal fun rememberPhoneHot(): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    val power = remember { context.getSystemService(android.os.PowerManager::class.java) }
    if (android.os.Build.VERSION.SDK_INT < 29) return false // the thermal status came in Android 10
    var hot by remember { mutableStateOf((power?.currentThermalStatus ?: 0) >= android.os.PowerManager.THERMAL_STATUS_MODERATE) }
    androidx.compose.runtime.DisposableEffect(power) {
        val listener = android.os.PowerManager.OnThermalStatusChangedListener { hot = it >= android.os.PowerManager.THERMAL_STATUS_MODERATE }
        power?.addThermalStatusListener(context.mainExecutor, listener)
        onDispose { power?.removeThermalStatusListener(listener) }
    }
    return hot
}
