package com.spizganed.mtty.ui.kit

import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.composed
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.only
import androidx.compose.runtime.key
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material.icons.rounded.Close
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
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
import androidx.compose.foundation.selection.selectable
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import androidx.compose.animation.togetherWith
import androidx.compose.ui.unit.IntOffset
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
    /** The line of a button in the color of its icon. */
    const val BUTTON_LINE = 0.55f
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
    /** Voice mode: its line, compact height for landscape/bubbles, 48 dp actions, and live words alpha. */
    /** A button of the dock of a chat (subagents, test screen). */
    val dockButton = 52.dp
    /** The widest title of a chat tab: the chat on screen, and the others. */
    val tabHere = 180.dp
    val tabOther = 96.dp
    val voiceWave = 150.dp
    val voiceWaveCompact = 76.dp
    val voiceButton = 48.dp
    val voiceLine = 1.8.dp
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
    /** Ours: Stop in the message box. The square fills only half of its icon. */
    val stopIcon: Dp = 30.dp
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
        /** Information. What works has the accent. */
        val blue: Color,
        /** The accent for text (inline code, file names, links): 4.5:1 on the ground. The plain accent is enough on dark. */
        val accentText: Color = accent,
    ) {
        val isDark = content.red < 0.5f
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
val LocalMotionSpeed = androidx.compose.runtime.compositionLocalOf { 1f }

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

    /** Voice mode visualizer smoothing rates (1/s): soft rise, long soft fall, calm color blend. */
    const val VOICE_ATTACK = 22f
    const val VOICE_DECAY = 5.5f
    const val VOICE_BLEND_RATE = 7f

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
class UiPressIndication(private val color: Color) : androidx.compose.foundation.IndicationNodeFactory {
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
fun capColor(): Color = uiPaletteOf().label.copy(alpha = 0.14f)

@Composable
fun uiPaletteOf(): UiTokens.Palette {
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
fun Modifier.pressScale(amount: Float = UiMotion.PRESS_BUTTON): Modifier = composed {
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
            pressed -> p.label.copy(alpha = 0.10f)
            else -> p.label.copy(alpha = 0f)
        },
        UiMotion.fade(), label = "iconBtnFill",
    )
    Box(
        modifier.pressScale().size(UiTokens.hit)
            .let { if (prominent) it.pillLine(p.accent.copy(alpha = UiTokens.BUTTON_LINE), shape) else it.clip(shape) }.background(fill, shape)
            .combinedClickable(src, null, role = Role.Button, onClick = onClick, onLongClick = onLongClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(iconSize), tint = tint ?: if (prominent) p.accent else p.label) }
}

/** The free space at the end of a home page: the system navigation bar and a margin. */
@Composable
fun uiFoot(): Dp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + UiTokens.margin * 2

/**
 * A search field (Apple, Search fields): a glass capsule with a magnifier, a placeholder and a clear button ([clear] false: a close button stands beside it).
 */
@Composable
fun UiSearchField(query: String, onQuery: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String = "Search", clear: Boolean = true) {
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
        if (clear && query.isNotEmpty()) UiClear { onQuery("") }
    }
}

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
        Box(Modifier.fillMaxWidth().pillLine(shape = shape).padding(3.dp)) {
            if (picked in options) Box(
                Modifier.matchParentSize().wrapContentSize(Alignment.TopStart).offset { IntOffset((w.toPx() * x).roundToInt(), (h.toPx() * y).roundToInt()) }
                    .size(w, h).pillLine(p.accent.copy(alpha = UiTokens.BUTTON_LINE), shape),
            )
            Column(Modifier.fillMaxWidth()) {
                options.chunked(perRow).forEach { line ->
                    Row(Modifier.fillMaxWidth()) {
                        line.forEach { o ->
                            Box(
                                Modifier.weight(1f).height(h).clip(shape).selectable(o == picked, enabled = LocalUiEnabled.current, role = Role.RadioButton) { picked = o; onPick(o) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(if (copy) uiTitle(o) else o, style = UiTokens.footnote.copy(fontWeight = if (o == picked) FontWeight.SemiBold else FontWeight.Normal), color = if (o == picked) p.label else p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
fun segmentsPerRow(count: Int, width: Float, fontScale: Float) =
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
enum class ButtonKind { Main, Agent, Danger, Go, Plain }

/** The color of the icon of a button with no fill, by what it does: red stops or deletes, green starts or accepts, the accent is the main one. */
@Composable
fun buttonInk(kind: ButtonKind, enabled: Boolean = true): Color {
    val p = uiPaletteOf()
    return when {
        !enabled -> p.secondary.copy(alpha = UiTokens.LIVE_WORDS)
        kind == ButtonKind.Danger -> MaterialTheme.colorScheme.error
        kind == ButtonKind.Go -> p.green
        kind == ButtonKind.Plain -> p.label
        else -> p.accent
    }
}

/** The line round a pill or a button. None of them has a fill (docs/DESIGN.md). */
@Composable
fun Modifier.pillLine(line: Color = Color.Unspecified, shape: Shape = Corners.pill): Modifier = clip(shape).border(1.dp, line.takeOrElse { uiPaletteOf().edge }, shape)

/** The line of a button of [kind]: quieter than its icon ([buttonInk]). */
@Composable
fun Modifier.uiButtonSurface(kind: ButtonKind, enabled: Boolean = true): Modifier {
    val p = uiPaletteOf()
    val line by androidx.compose.animation.animateColorAsState(if (kind == ButtonKind.Plain || !enabled) p.edge else buttonInk(kind, enabled).copy(alpha = UiTokens.BUTTON_LINE), UiMotion.fade(), label = "buttonLine")
    return pillLine(line)
}

private val SAYS_YES = Regex("^(Allow|Always|Accept|Approve|Yes|Start|Keep)\\b")
/** What a button does, by its word when the caller does not say: no is red, yes is green. */
fun buttonKind(label: String, main: Boolean = false, destructive: Boolean = false, go: Boolean = false) = when {
    destructive || saysNo(label) -> ButtonKind.Danger
    go || SAYS_YES.containsMatchIn(label) -> ButtonKind.Go
    main -> ButtonKind.Main
    else -> ButtonKind.Plain
}

/** The icon of a button by its first word: a label never stands alone. Null: no word that we know. */
fun buttonIcon(label: String): ImageVector? = BUTTON_ICONS.firstOrNull { it.first.containsMatchIn(label) }?.second?.invoke()
private val BUTTON_ICONS: List<Pair<Regex, () -> ImageVector>> = listOf(
    Regex("Password|^Sign In") to { UiIcons.Lock },
    Regex("^(Cancel|Skip|No|Not|Dismiss|Deny|Abort|Discard|Leave|Close)\\b") to { UiIcons.Close },
    Regex("^Stop\\b") to { Icons.Rounded.Stop },
    Regex("^(Delete|Remove|Clean|Clear)\\b") to { Icons.Rounded.Delete },
    Regex("^(Undo|Restore|Go Back)\\b") to { UiIcons.Rewind },
    Regex("^(Try|Retry|Restart|Reset|Redo|Run Again|Check Again|Reload)\\b") to { Icons.Rounded.Refresh },
    Regex("^(Add|Create|New)\\b") to { Icons.Rounded.Add },
    Regex("^(Update|Download|Install|Get)\\b") to { Icons.Rounded.Download },
    Regex("^Copy\\b") to { Icons.Rounded.ContentCopy },
    Regex("^Send\\b") to { Icons.Rounded.ArrowUpward },
    Regex("^Start\\b") to { Icons.Rounded.PlayArrow },
    Regex("^(Edit|Rename|Change)\\b") to { UiIcons.Pen },
    Regex("^(Fix|Check|Repair)\\b") to { UiIcons.Tools },
    Regex("^Ask\\b") to { UiIcons.Chat },
    Regex("^(Save|Done|Allow|Always|Keep|Use|OK|Yes|Apply|Accept|Got It|Turn On|Set)\\b") to { Icons.Rounded.Check },
    Regex("^(Open|Next|Go|Continue|Only|Switch|Show|Move|Quit|Import|Export|Share|Pair)\\b") to { Icons.AutoMirrored.Rounded.ArrowForward },
)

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
        when { isError -> red; focused -> p.accent; else -> Color.Transparent }, UiMotion.fade(), label = "fieldRing",
    )
    val fill by androidx.compose.animation.animateColorAsState(p.label.copy(alpha = if (!enabled) 0.05f else 0.10f), UiMotion.fade(), label = "fieldFill")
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
                        .border(BorderStroke(1.5.dp, ring), shape).padding(start = UiTokens.margin, end = if (value.isNotEmpty() && enabled && !readOnly || trailingIcon != null) 0.dp else UiTokens.margin, top = Space.xs, bottom = Space.xs),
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

/** An alert: the alert of Apple ([UiAlert]). The callers name it without an import. */
@Composable
fun AlertDialog(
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
fun saysNo(label: String) = SAYS_NO.containsMatchIn(label)

/**
 * A button of an alert (Apple): a full-width label in a [UiAlert] slot, with its icon and line in the color of its [ButtonKind].
 */
@Composable
fun UiAlertButton(label: String, destructive: Boolean = false, main: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val p = uiPaletteOf()
    val kind = buttonKind(label, main, destructive)
    Row(
        Modifier.fillMaxWidth().pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.hit)
            .uiButtonSurface(kind, enabled)
            .clickable(src, null, enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = UiTokens.gap),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        buttonIcon(label)?.let { Icon(it, null, Modifier.size(20.dp), tint = buttonInk(kind, enabled)) }
        Text(
            uiTitle(label), Modifier.weight(1f, fill = false), style = UiTokens.body.copy(fontWeight = if (main || destructive) FontWeight.SemiBold else FontWeight.Normal),
            color = if (enabled) p.label else p.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The ground of a tray that holds keys or chips inside a group: a faint wash of the label color. */
@Composable
fun trayColor(): Color = uiPaletteOf().label.copy(alpha = 0.06f)

/** Where a menu opens: the place of its panel, and the point it grows out of (0 to 1 of its width and height). */
data class MenuPlace(val x: Int, val y: Int, val fromX: Float, val fromY: Float)

/**
 * The place of a menu of [w] x [h] at its button ([left], [top], [right], [bottom]) in a window of [windowW] x [windowH]. Its edge lines up with the
 * edge of the button on the side of the screen where the button is ([end] forces the end), and never comes closer to the side of the screen
 * than [margin], the margin of every page. It opens [gap] under the button, or over it when the room below is short.
 */
fun menuPlace(left: Int, top: Int, right: Int, bottom: Int, windowW: Int, windowH: Int, w: Int, h: Int, margin: Int, gap: Int, end: Boolean = false): MenuPlace {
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
        n, UiTokens.caption1.copy(fontWeight = FontWeight.SemiBold), p.label,
        Modifier.align(Alignment.TopEnd).background(p.content, Corners.pill).pillLine(if (accent) p.accent else p.secondary).padding(horizontal = 5.dp),
        text = if (n > 99) "99+" else "$n",
    )
}

/** The top of the menu button under the status bar: every bar places it at the same height, so it does not jump between screens. */
val MENU_TOP = 10.dp

/** The motion of a list item that comes, goes or moves in a lazy list: fade in, settle to its new place, fade out. Role: list item. */
@Composable
fun androidx.compose.foundation.lazy.LazyItemScope.uiItem(): Modifier =
    Modifier.animateItem(fadeInSpec = UiMotion.fade(Motion.SCREEN), placementSpec = UiMotion.settle(), fadeOutSpec = UiMotion.fade())

/**
 * True while the phone is hot (thermal status MODERATE or worse): the screen then gets no 120 Hz vote ([fastVote]), so the phone
 * can cool. Android throttles the CPU at these levels.
 */
@Composable
fun rememberPhoneHot(): Boolean {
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
