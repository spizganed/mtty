package com.spizganed.mtty.ui.kit

import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.draw.drawBehind
import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.ColorDrawable
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The text sizes of the app. A screen names one of these and writes no sp value. Nothing is under 12 sp.
 * Body text is 14; the chat reads at 15; secondary text is 13; time stamps and badges are 12.
 */
object TextSize {
    val caption = 12.sp
    val small = 13.sp
    val body = 14.sp
    val reading = 15.sp
    val title = 16.sp
    val heading = 17.sp
    val brand = 20.sp
    /** A one-time code to type or copy. */
    val code = 24.sp
}

/**
 * The spacing scale of the app: padding, gaps and spacers. A screen names one of these and writes no dp value for space.
 * xxs (2) is only for hairline gaps inside a control.
 */
object Space {
    val xxs = 2.dp
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

/**
 * The corners of the app: there are no others (scripts/ui-lint.sh). box: what holds content (the message box, groups, cards, code, sheets,
 * dialogs, menus, your message). row: one row that stands alone, a field, a key, a picture. small: tags, badges and what lies in a [row].
 * pill: fully round ends (buttons, search, bars).
 */
object Corners {
    val box = RoundedCornerShape(24.dp)
    val row = RoundedCornerShape(16.dp)
    val small = RoundedCornerShape(10.dp)
    /** A [box] that stands on the bottom edge of the screen (the tray of the terminal keys). */
    val tray = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    val pill = RoundedCornerShape(50)
}

/**
 * Fixed sizes of small parts. thumbnail: one image of a row of images in the chat. image: the longest side of one image.
 * tableColumn: the widest column of a chat table; a longer cell wraps.
 */
object Sizes {
    val thumbnail = 96.dp
    val image = 220.dp
    val tableColumn = 260.dp
}

/** How the chat shows the tool steps of a turn: a run as one card that unfolds, or every step as its own card. */
enum class ToolSteps(val label: String) { Compact("Compact"), Full("Full") }

/** The size of the chat text. Compact fits more text on one screen. */
enum class ChatText(val label: String, val scale: Float) { Small("Small", 0.8f), Compact("Compact", 0.87f), Normal("Normal", 1f), Large("Large", 1.15f) }

/** How much moves: [Motion.reduced] and [Motion.off] read it. */
enum class MotionLevel(val label: String) { Full("Full"), Less("Less"), Off("Off") }

/** The words of the tool steps: what happened ("Edited 2 files") or the tools ("2 steps · Edit ×2"). */
enum class StepWords(val label: String) { Plain("Plain words"), Tools("Tool names") }

/** A reply of the agent: text on the ground, or in a bubble. */
enum class ReplyStyle(val label: String) { Plain("Plain"), Bubble("Bubble") }

/** How much the app shows. A pick sets the look options of [AppTheme.pickDetail]; each one can still be changed alone. */
enum class DetailLevel(val label: String) { Simple("Simple"), Detailed("Detailed") }

/** The accent colours to pick from. 0 is the amber of the theme; the rest are the colour on a dark ground (light darkens it). */
val ACCENTS = listOf(
    "Amber" to 0, "Coral" to 0xFFFF8A73.toInt(), "Rose" to 0xFFF48FB1.toInt(), "Violet" to 0xFFB39DFF.toInt(),
    "Blue" to 0xFF8AB4F8.toInt(), "Teal" to 0xFF6FD3C7.toInt(), "Lime" to 0xFFB5D96B.toInt(), "Silver" to 0xFFC9C9CE.toInt(),
)

/** The colors of the effort ring: each part its own, all parts in the color of the level, or the accent, brighter with each level. */
enum class EffortColors(val label: String) { Parts("Each Part"), Level("By Level"), One("One Color") }

/** How a pill shows the effort level: a text ("Medium"), a ring with a part for each level, or nothing. */
enum class EffortStyle(val label: String, val key: String) { Tag("Tag", "tag"), Ring("Ring", "bars"), Hidden("Hidden", "hidden") }

/** The size of the whole UI: a factor on the screen density. Normal is the density of the phone. */
enum class UiScale(val label: String, val factor: Float) { XSmall("85%", 0.85f), Small("92%", 0.92f), Normal("100%", 1f), Large("108%", 1.08f), XLarge("115%", 1.15f) }

/** The look the user picks. System follows the phone: OLED in dark mode, Light in light mode. */
enum class ThemeMode(val label: String) { Oled("OLED"), Dark("Dark"), Light("Light"), System("System") }

/** The defaults of the app. */
object Defaults {
    val theme = ThemeMode.Oled
    val chatText = ChatText.Compact
    val toolSteps = ToolSteps.Compact
    val effortStyle = EffortStyle.Ring
    val uiScale = UiScale.Normal
    const val SHELL = "fish"
    const val CHAT_SPEED = 1.4f
    /** 1.0 is the speed of 3.10 and older. */
    val chatSpeeds = 0.8f..2.5f
}

/** The order of a picker: the default is the first from the left, the others keep their order. */
fun <T> List<T>.defaultFirst(default: T) = sortedBy { it != default }

/** The cat orange (art/icons.py PALETTE): the accent of the Material scheme under the Glass palette. */
const val DEFAULT_ACCENT = 0xFFC88814.toInt()

/** The theme choice of the user, kept in the app preferences. Both activities read the same state. */
object AppTheme {
    var mode by mutableStateOf(Defaults.theme)
        private set
    var chatText by mutableStateOf(Defaults.chatText)
        private set
    var toolSteps by mutableStateOf(Defaults.toolSteps)
        private set
    var effortStyle by mutableStateOf(Defaults.effortStyle)
    var effortColors by mutableStateOf(EffortColors.Parts)
        private set
    var uiScale by mutableStateOf(Defaults.uiScale)
        private set
    var accent by mutableStateOf(0)
        private set
    var replyStyle by mutableStateOf(ReplyStyle.Plain)
        private set
    var stepWords by mutableStateOf(StepWords.Plain)
        private set
    var detail by mutableStateOf(DetailLevel.Simple)
        private set
    /** The OLED ground is #0A0A0A, not pure black: the pixels stay on, so a scroll does not smear. */
    var softBlack by mutableStateOf(false)
        private set
    var motion by mutableStateOf(MotionLevel.Full)
        private set
    /** The list of changed files under a turn. */
    var diffSummary by mutableStateOf(true)
        private set
    /** How fast the chat text comes in. */
    var chatSpeed by mutableStateOf(Defaults.CHAT_SPEED)
        private set
    val bottomBar = mutableStateOf(false)
    private var prefs: SharedPreferences? = null

    fun load(context: Context) {
        if (prefs != null) return
        val p = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)
        prefs = p
        // The terminal fonts that 3.10 and older downloaded, and the pick.
        java.io.File(context.filesDir, "fonts").deleteRecursively()
        if (p.contains("term.font")) p.edit().remove("term.font").apply()
        read(p)
    }

    private fun read(p: SharedPreferences) {
        mode = ThemeMode.entries.firstOrNull { it.name == p.getString(MODE, null) } ?: Defaults.theme
        chatText = ChatText.entries.firstOrNull { it.name == p.getString(CHAT_TEXT, null) } ?: Defaults.chatText
        toolSteps = ToolSteps.entries.firstOrNull { it.name == p.getString(TOOL_STEPS, null) } ?: Defaults.toolSteps
        effortColors = EffortColors.entries.firstOrNull { it.name == p.getString(EFFORT_COLORS, null) } ?: EffortColors.Parts
        effortStyle = EffortStyle.entries.firstOrNull { it.key == p.getString(EFFORT_STYLE, null) } ?: Defaults.effortStyle
        // The pref keeps the factor; a factor that is not in the list gets the nearest step.
        uiScale = p.getFloat(UI_SCALE, Defaults.uiScale.factor).let { f -> UiScale.entries.minBy { kotlin.math.abs(it.factor - f) } }
        bottomBar.value = p.getBoolean("bottom_bar", false)
        accent = p.getInt(ACCENT, 0)
        replyStyle = ReplyStyle.entries.firstOrNull { it.name == p.getString(REPLY_STYLE, null) } ?: ReplyStyle.Plain
        stepWords = StepWords.entries.firstOrNull { it.name == p.getString(STEP_WORDS, null) } ?: StepWords.Plain
        detail = DetailLevel.entries.firstOrNull { it.name == p.getString(DETAIL, null) } ?: DetailLevel.Simple
        softBlack = p.getBoolean(SOFT_BLACK, false)
        outlines = p.getBoolean(OUTLINES, true)
        // calm_motion: the switch of 3.9.0 and older.
        motion = MotionLevel.entries.firstOrNull { it.name == p.getString(MOTION, null) } ?: if (p.getBoolean("calm_motion", false)) MotionLevel.Off else MotionLevel.Full
        diffSummary = p.getBoolean(DIFF_SUMMARY, true)
        chatSpeed = p.getFloat(CHAT_SPEED, Defaults.CHAT_SPEED).coerceIn(Defaults.chatSpeeds)
    }

    /** All of Settings, Look by the names of the prefs: the page of mtty Remote has the same. */
    fun look(): Map<String, Any> = mapOf(
        DETAIL to detail.name, MODE to mode.name, SOFT_BLACK to softBlack, OUTLINES to outlines, ACCENT to accent, CHAT_TEXT to chatText.name, UI_SCALE to uiScale.factor,
        REPLY_STYLE to replyStyle.name, TOOL_STEPS to toolSteps.name, STEP_WORDS to stepWords.name, COLLAPSE_THINKING to (prefs?.getBoolean(COLLAPSE_THINKING, false) ?: false),
        EFFORT_STYLE to effortStyle.key, EFFORT_COLORS to effortColors.name, DIFF_SUMMARY to diffSummary, REVIEW_CHANGES to (prefs?.getBoolean(REVIEW_CHANGES, false) ?: false),
        CHAT_SPEED to chatSpeed, MOTION to motion.name,
    )

    /** Takes over what a PC picked: names as in [look], a value of another kind is left out. */
    fun takeLook(o: org.json.JSONObject) {
        val p = prefs ?: return
        val e = p.edit()
        look().forEach { (k, now) -> if (o.has(k)) when (now) {
            is Boolean -> e.putBoolean(k, o.optBoolean(k, now))
            is Int -> e.putInt(k, o.optInt(k, now))
            is Float -> e.putFloat(k, o.optDouble(k, now.toDouble()).toFloat())
            is String -> e.putString(k, o.optString(k, now))
        } }
        e.apply()
        read(p)
    }

    fun pickMode(m: ThemeMode) { mode = m; prefs?.edit()?.putString(MODE, m.name)?.apply() }

    fun pickChatText(t: ChatText) { chatText = t; prefs?.edit()?.putString(CHAT_TEXT, t.name)?.apply() }

    fun pickAccent(argb: Int) { accent = argb; prefs?.edit()?.putInt(ACCENT, argb)?.apply() }
    fun pickReplyStyle(s: ReplyStyle) { replyStyle = s; prefs?.edit()?.putString(REPLY_STYLE, s.name)?.apply() }
    fun pickStepWords(w: StepWords) { stepWords = w; prefs?.edit()?.putString(STEP_WORDS, w.name)?.apply() }
    /** OLED: boxes are a line on the clear ground. Off: they have a dark grey fill too. */
    var outlines by mutableStateOf(true)
        private set
    fun pickOutlines(on: Boolean) { outlines = on; prefs?.edit()?.putBoolean(OUTLINES, on)?.apply() }
    fun pickSoftBlack(on: Boolean) { softBlack = on; prefs?.edit()?.putBoolean(SOFT_BLACK, on)?.apply() }
    fun pickMotion(m: MotionLevel) { motion = m; prefs?.edit()?.putString(MOTION, m.name)?.apply() }

    fun pickDiffSummary(on: Boolean) { diffSummary = on; prefs?.edit()?.putBoolean(DIFF_SUMMARY, on)?.apply() }
    fun pickChatSpeed(v: Float) { chatSpeed = v.coerceIn(Defaults.chatSpeeds); prefs?.edit()?.putFloat(CHAT_SPEED, chatSpeed)?.apply() }

    /** Sets the starting values of the level: the tool steps and their words, and the thinking. */
    fun pickDetail(d: DetailLevel) {
        detail = d
        prefs?.edit()?.putString(DETAIL, d.name)?.putBoolean(COLLAPSE_THINKING, d == DetailLevel.Simple)?.apply()
        pickToolSteps(if (d == DetailLevel.Simple) ToolSteps.Compact else ToolSteps.Full)
        pickStepWords(if (d == DetailLevel.Simple) StepWords.Plain else StepWords.Tools)
    }

    private const val ACCENT = "theme.accent"
    private const val REPLY_STYLE = "chat.replyStyle"
    private const val STEP_WORDS = "chat.stepWords"
    private const val DETAIL = "detail"
    private const val SOFT_BLACK = "theme.softBlack"
    private const val OUTLINES = "theme.outlines"
    private const val MOTION = "motion"
    private const val DIFF_SUMMARY = "chat.diffSummary"
    private const val CHAT_SPEED = "chat.speed"
    private const val MODE = "theme.mode"
    private const val CHAT_TEXT = "chat.text"
    private const val TOOL_STEPS = "chat.toolSteps"
    private const val EFFORT_STYLE = "effort_style"
    private const val EFFORT_COLORS = "effort_colors"
    fun pickEffortColors(e: EffortColors) { effortColors = e; prefs?.edit()?.putString(EFFORT_COLORS, e.name)?.apply() }
    private const val UI_SCALE = "ui_scale"
    fun pickEffortStyle(e: EffortStyle) { effortStyle = e; prefs?.edit()?.putString(EFFORT_STYLE, e.key)?.apply() }
    fun pickUiScale(u: UiScale) { uiScale = u; prefs?.edit()?.putFloat(UI_SCALE, u.factor)?.apply() }
    fun pickToolSteps(t: ToolSteps) { toolSteps = t; prefs?.edit()?.putString(TOOL_STEPS, t.name)?.apply() }
}

/** The colours that the Material scheme has no name for. */
class AppColors(
    val ok: Color,
    val warn: Color,
    /** The terminal keeps a dark ground in every theme: its default text is white, and the agents use a dark theme. */
    val terminal: Color,
    /** Text on the terminal ground: always light. */
    val terminalText: Color,
    val diffAdd: Color,
    val diffRemove: Color,
    val codeString: Color,
    val codeNumber: Color,
)

val LocalAppColors = staticCompositionLocalOf { appColors(Style.Oled) }

enum class Style { Oled, Soft, Dark, Light }

private fun appColors(style: Style) = when (style) {
    Style.Light -> AppColors(
        ok = Color(0xFF2E7D32), warn = Color(0xFFB26A00), terminal = Color.Black, terminalText = TERMINAL_TEXT,
        diffAdd = Color(0xFFD7F0DC), diffRemove = Color(0xFFF8D7D5),
        codeString = Color(0xFF4E7A3E), codeNumber = Color(0xFFA0581C),
    )
    else -> AppColors(
        ok = if (style == Style.Dark) Color(0xFF4CAF50) else UiTokens.dark.green, warn = Color(0xFFFFB300),
        terminal = if (style == Style.Dark) DARK_BACKGROUND else Color.Black, terminalText = TERMINAL_TEXT,
        diffAdd = Color(0xFF1E3A26), diffRemove = Color(0xFF45201F),
        codeString = Color(0xFF9DB88F), codeNumber = Color(0xFFD9A66B),
    )
}

private val DARK_BACKGROUND = Color(0xFF17191A)
private val TERMINAL_TEXT = Color(0xFFD8D6D2)

private fun contrast(a: Color, b: Color): Float {
    val (hi, lo) = a.luminance().let { la -> b.luminance().let { lb -> if (la > lb) la to lb else lb to la } }
    return (hi + 0.05f) / (lo + 0.05f)
}

/** The accent, moved toward white or black until it reads on [ground] (contrast 3:1, the level for large text and icons; 4.5 for text). */
fun readable(accent: Color, ground: Color, ratio: Float = 3f): Color {
    val toward = if (ground.luminance() < 0.5f) Color.White else Color.Black
    var t = 0f
    var c = accent
    while (contrast(c, ground) < ratio && t < 1f) { t += 0.05f; c = lerp(accent, toward, t) }
    return c
}

/** Black or white, the one that reads better on [c]. */
fun onColor(c: Color) = if (contrast(c, Color.Black) >= contrast(c, Color.White)) Color.Black else Color.White

fun schemeFor(style: Style, accentArgb: Int): ColorScheme {
    val accent = Color(accentArgb)
    return when (style) {
        Style.Light -> {
            val bg = Color(0xFFF6F4F1)
            val primary = readable(accent, bg)
            lightColorScheme(
                background = bg, onBackground = Color(0xFF1C1B1A),
                surface = Color(0xFFFFFFFF), surfaceVariant = Color(0xFFE9E6E1), surfaceContainerLow = Color(0xFFFFFFFF),
                surfaceContainer = Color(0xFFF0EDE9), surfaceContainerHigh = Color(0xFFFFFFFF),
                primary = primary, onPrimary = onColor(primary),
                onSurface = Color(0xFF1C1B1A), onSurfaceVariant = Color(0xFF5E5F61),
                outline = Color(0xFF8A8C8E), outlineVariant = Color(0xFFD3D0CB),
                error = Color(0xFFC62828), onError = Color.White,
            )
        }
        else -> {
            val oled = style != Style.Dark
            val bg = when (style) { Style.Oled -> Color.Black; Style.Soft -> UiTokens.soft.content; else -> DARK_BACKGROUND }
            val primary = readable(accent, bg)
            darkColorScheme(
                background = bg, onBackground = Color(0xFFE8E4DE),
                // OLED: the steps of UiTokens. A sheet is black with a line round it, a card is one step above.
                surface = if (oled) UiTokens.dark.group else Color(0xFF222526),
                surfaceVariant = if (oled) UiTokens.dark.control else Color(0xFF2F3334),
                surfaceContainerLow = if (oled) bg else Color(0xFF222526),
                surfaceContainer = if (oled) UiTokens.dark.group else Color(0xFF282B2C),
                surfaceContainerHigh = if (oled) UiTokens.dark.control else Color(0xFF2F3334),
                primary = primary, onPrimary = onColor(primary),
                onSurface = Color(0xFFE8E4DE), onSurfaceVariant = Color(0xFF9A9C9E),
                outline = Color(0xFF585C5F), outlineVariant = if (oled) UiTokens.dark.edge else Color(0xFF34383A),
                error = if (oled) Color(0xFFFF8A80) else Color(0xFFFF6B6B), onError = Color.Black,
            )
        }
    }
}

/**
 * The theme of an app: the picked scheme, the extra colours, the system bars, the window ground and the next splash.
 * [splash] is the window style of a mode, [onLink] opens every link of a screen (LocalUriHandler.openUri).
 */
@Composable
fun KitTheme(splash: (ThemeMode) -> Int, onLink: (Context, String) -> Unit, content: @Composable () -> Unit) {
    val context = LocalContext.current
    remember { AppTheme.load(context) }
    val systemDark = isSystemInDarkTheme()
    val black = if (AppTheme.softBlack) Style.Soft else Style.Oled
    val style = when (AppTheme.mode) {
        ThemeMode.System -> if (systemDark) black else Style.Light
        ThemeMode.Oled -> black
        ThemeMode.Dark -> Style.Dark
        ThemeMode.Light -> Style.Light
    }
    val scheme = remember(style) { schemeFor(style, DEFAULT_ACCENT) }
    val activity = context as? ComponentActivity
    LaunchedEffect(style, activity) {
        activity ?: return@LaunchedEffect
        val clear = android.graphics.Color.TRANSPARENT
        activity.enableEdgeToEdge(
            if (style == Style.Light) SystemBarStyle.light(clear, clear) else SystemBarStyle.dark(clear),
            if (style == Style.Light) SystemBarStyle.light(clear, clear) else SystemBarStyle.dark(clear),
        )
        activity.window.setBackgroundDrawable(ColorDrawable(scheme.background.toArgb()))
        // The splash comes before any code runs: Android keeps the theme for the next start.
        if (Build.VERSION.SDK_INT >= 33) activity.splashScreen.setSplashScreenTheme(splash(AppTheme.mode))
    }
    CompositionLocalProvider(LocalAppColors provides remember(style) { appColors(style) }) {
        // A selection is a neutral wash: it must not take the accent colour, which the user bubble, links and paths also use.
        val selectionColors = remember(scheme) {
            androidx.compose.foundation.text.selection.TextSelectionColors(scheme.primary, scheme.onSurface.copy(alpha = 0.28f))
        }
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.foundation.text.selection.LocalTextSelectionColors provides selectionColors,
        ) {
            val links = remember(context) { object : androidx.compose.ui.platform.UriHandler { override fun openUri(uri: String) { onLink(context, uri) } } }
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalUriHandler provides links) {
                val overlay = remember { OverlayHost() }
                // UI scale (Settings, Look): one factor on the density, so dp and sp grow together and every screen keeps its layout.
                val base = androidx.compose.ui.platform.LocalDensity.current
                val density = remember(base, AppTheme.uiScale) { androidx.compose.ui.unit.Density(base.density * AppTheme.uiScale.factor, base.fontScale) }
                CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides density) {
                MaterialTheme(colorScheme = scheme) {
                    UiTheme {
                        CompositionLocalProvider(LocalOverlay provides overlay) {
                            content()
                        }
                    }
                }
                }
            }
        }
    }
}

/**
 * The height of the window in dp at the density in use. Not `LocalConfiguration.screenHeightDp`: that value ignores the UI scale.
 */
@Composable
fun windowHeightDp(): androidx.compose.ui.unit.Dp =
    with(androidx.compose.ui.platform.LocalDensity.current) { androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height.toDp() }

/** A 1 dp line at the lower edge, in the outline colour: it parts a bar from the content below it on a black ground. */
@Composable
fun Modifier.hairline(): Modifier {
    val color = MaterialTheme.colorScheme.outlineVariant
    return this.drawBehind {
        val w = 1.dp.toPx()
        drawRect(color, androidx.compose.ui.geometry.Offset(0f, size.height - w), androidx.compose.ui.geometry.Size(size.width, w))
    }
}

/** The haptic of each role, in one place: the same kind of action feels the same everywhere. */
object Haptic {
    private val NEW = android.os.Build.VERSION.SDK_INT >= 34
    /** A main action is done: a session starts, a message goes. */
    fun confirm(v: android.view.View) = v.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
    /** A switch changes. */
    fun toggle(v: android.view.View, on: Boolean) = v.performHapticFeedback(
        if (!NEW) android.view.HapticFeedbackConstants.CLOCK_TICK
        else if (on) android.view.HapticFeedbackConstants.TOGGLE_ON else android.view.HapticFeedbackConstants.TOGGLE_OFF,
    )
    /** A gesture passes the point where it acts when the finger lifts (a swipe to close, a back gesture). */
    fun threshold(v: android.view.View) = v.performHapticFeedback(
        if (NEW) android.view.HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE else android.view.HapticFeedbackConstants.CONTEXT_CLICK,
    )
}

/** This style at [size] sp, with the line height scaled by the same ratio (the pinch zoom of the file viewer). */
fun androidx.compose.ui.text.TextStyle.atSize(size: Float): androidx.compose.ui.text.TextStyle =
    copy(fontSize = size.sp, lineHeight = (size * lineHeight.value / fontSize.value).sp)
