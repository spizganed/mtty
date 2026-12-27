package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.RoundedCorner
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MotionPhotosOn
import androidx.compose.material.icons.rounded.Psychology

import androidx.compose.material.icons.rounded.ExpandLess

import androidx.compose.material.icons.rounded.EmojiEmotions

import androidx.compose.material.icons.rounded.Reorder

import androidx.compose.material.icons.rounded.FontDownload

import androidx.compose.material.icons.rounded.FormatSize

import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.CallToAction

import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.SignalCellularAlt

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.animation.animateContentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Swipe
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** The sample line that each font row shows in its own font, when the font is here. */
private const val FONT_SAMPLE = "~/projects \u276F git status  0O 1lI {}"

/**
 * The fonts of the terminal. A row shows its name and a sample in the font. A tap on a font that is not here
 * downloads it first; the font becomes the terminal font when the download ends.
 */
@Composable
internal fun TermFontList() {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var failed by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableStateOf(0) } // changes after a download, so the rows read the files again
    var all by remember { mutableStateOf(false) } // the list shows the font in use; a button shows the others
    val p = uiPaletteOf()
    Column(Modifier.animateContentSize(UiMotion.settle())) {
        TermFont.entries.forEach { f ->
          // A font that is not in use comes and goes with the button below.
          UiReveal(all || Fonts.picked == f) {
            val here = remember(f, version) { Fonts.has(context, f) }
            val busy = Fonts.loading[f] == true
            val family = remember(f, here) {
                if (!here) null else Fonts.faces(context, f)?.let { androidx.compose.ui.text.font.FontFamily(androidx.compose.ui.text.font.Typeface(it.regular)) }
            }
            val picked = Fonts.picked == f
            Row(
                Modifier.fillMaxWidth().heightIn(min = UiTokens.rowHeight).clip(Corners.medium).clickable(enabled = !busy) {
                    if (here) { Fonts.pick(context, f); return@clickable }
                    failed = null
                    Fonts.loading[f] = true
                    scope.launch {
                        // Leaving the page cancels this: the row must not stay loading.
                        try {
                            val error = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                runCatching { Fonts.download(context, f) }.exceptionOrNull()
                            }
                            version++
                            if (error == null) Fonts.pick(context, f) else failed = "${f.label}: ${error.message ?: "download failed"}"
                        } finally {
                            Fonts.loading.remove(f)
                        }
                    }
                }.padding(horizontal = Space.sm, vertical = Space.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(choiceLabel(f.label, f == Defaults.termFont), style = UiTokens.body, color = p.label)
                    Text(
                        if (family != null) FONT_SAMPLE else "Tap to download",
                        style = UiTokens.footnote, color = p.secondary,
                        fontFamily = family ?: androidx.compose.ui.text.font.FontFamily.Monospace, maxLines = 1,
                    )
                }
                androidx.compose.animation.Crossfade(if (busy) 1 else if (picked) 2 else 0, animationSpec = UiMotion.fade(), label = "fontState") { st ->
                    when (st) {
                        1 -> UiSpinner()
                        2 -> Icon(Icons.Rounded.Check, "In use", tint = uiPaletteOf().accent)
                        else -> Spacer(Modifier.size(20.dp))
                    }
                }
            }
          }
        }
        val failedText = rememberKept(failed)
        UiReveal(failed != null) { UiNote(failedText, error = true) }
        UiActionRow(if (all) "Show Less" else "Change Font", icon = if (all) Icons.Rounded.ExpandLess else Icons.Rounded.FontDownload) { all = !all }
        UiReveal(all) {
            Text(
                "Free fonts (SIL Open Font License, Ubuntu Font License) from the Google Fonts repository. Each download is 70 to 700 KB.",
                Modifier.padding(top = Space.sm), style = UiTokens.footnote, color = p.secondary,
            )
        }
    }
}

/**
 * Settings, Look. A real chat with made-up messages ([LookPreview]) stays in place, and the settings scroll beside it: under it, or next to it
 * in landscape. What changes most of the chat comes first, then the colours, the text, the parts of a chat, the motion and the ways around the app.
 */
@Composable
internal fun LookPage(mttyd: Mttyd, scroll: androidx.compose.foundation.ScrollState) = androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
    val tall = maxHeight
    if (maxWidth > maxHeight) Row(Modifier.fillMaxSize().padding(horizontal = UiTokens.margin), horizontalArrangement = Arrangement.spacedBy(UiTokens.margin)) {
        LookPreview(mttyd, Modifier.weight(1f).fillMaxHeight().padding(vertical = UiTokens.gap))
        Column(Modifier.weight(1f).scrollFaded(scroll).padding(bottom = Space.xxl)) { LookRows() }
    } else Column(Modifier.fillMaxSize().padding(horizontal = UiTokens.margin)) {
        LookPreview(mttyd, Modifier.fillMaxWidth().height(tall * PREVIEW_SHARE).padding(bottom = UiTokens.gap))
        Column(Modifier.weight(1f).scrollFaded(scroll).padding(bottom = Space.xxl)) { LookRows() }
    }
}

/** The part of a portrait page that the preview takes. */
private const val PREVIEW_SHARE = 0.42f

@Composable
private fun LookRows() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)
    var blur by remember { mutableStateOf(prefs.getBoolean("glass_blur", true)) }
    var fold by remember { mutableStateOf(prefs.getBoolean(COLLAPSE_THINKING, false)) }
    val spinner by remember(prefs) {
        val saved = prefs.getString("thinking_spinner", null)
        SpinnerStyle.entries.firstOrNull { it.name == saved }?.let { activeSpinnerStyle.value = it }
        activeSpinnerStyle
    }
    UiGroup(footer = "Simple shows results. Detailed shows every step, the thinking and the effort.") {
        row {
            UiChoiceRow("How much to show", Icons.Rounded.Tune, DetailLevel.entries.map { it.label }, AppTheme.detail.label) { l ->
                DetailLevel.entries.firstOrNull { it.label == l }?.let { AppTheme.pickDetail(it); fold = it == DetailLevel.Simple }
            }
        }
    }
    UiGroup(header = "Colors") {
        row {
            val modes = ThemeMode.entries
            UiChoiceRow("Theme", Icons.Rounded.Contrast, modes.map { it.label }, AppTheme.mode.label, detail = "System follows the dark mode of the phone.") { l -> modes.firstOrNull { it.label == l }?.let(AppTheme::pickMode) }
        }
        row { UiReveal(AppTheme.mode == ThemeMode.Oled || AppTheme.mode == ThemeMode.System) {
            UiToggleRow("Soft black", "Almost black. Try it when dark areas smear while you scroll.", AppTheme.softBlack, icon = Icons.Rounded.DarkMode, onChange = AppTheme::pickSoftBlack)
        } }
        row { AccentRow() }
        row { UiChoiceRow("Corners", Icons.Rounded.RoundedCorner, CornerStyle.entries.map { it.label }, AppTheme.corners.label) { l -> CornerStyle.entries.firstOrNull { it.label == l }?.let(AppTheme::pickCorners) } }
        row { UiToggleRow("Glass blur", "Off gives a flat translucent fill: faster, less heat.", blur, icon = Icons.Rounded.BlurOn) { blur = it; prefs.edit().putBoolean("glass_blur", it).apply() } }
    }
    UiGroup(header = "Text") {
        row { UiChoiceRow("Chat text", Icons.Rounded.FormatSize, ChatText.entries.map { it.label }, AppTheme.chatText.label) { l -> ChatText.entries.firstOrNull { it.label == l }?.let(AppTheme::pickChatText) } }
        row { UiChoiceRow("Chat font", Icons.Rounded.FontDownload, ChatStyle.entries.map { it.label }, AppTheme.chatStyle.label) { l -> ChatStyle.entries.firstOrNull { it.label == l }?.let(AppTheme::pickChatStyle) } }
        row {
            UiChoiceRow("UI scale", Icons.Rounded.ZoomIn, UiScale.entries.map { it.label }, AppTheme.uiScale.label, detail = "The size of every screen.") { l -> UiScale.entries.firstOrNull { it.label == l }?.let(AppTheme::pickUiScale) }
        }
    }
    UiGroup(header = "Chat") {
        row { UiChoiceRow("Replies", UiIcons.Chat, ReplyStyle.entries.map { it.label }, AppTheme.replyStyle.label) { l -> ReplyStyle.entries.firstOrNull { it.label == l }?.let(AppTheme::pickReplyStyle) } }
        row { UiChoiceRow("Steps", Icons.Rounded.Reorder, ToolSteps.entries.map { it.label }, AppTheme.toolSteps.label) { l -> ToolSteps.entries.firstOrNull { it.label == l }?.let(AppTheme::pickToolSteps) } }
        row { UiChoiceRow("Step names", Icons.Rounded.TextFields, StepWords.entries.map { it.label }, AppTheme.stepWords.label, detail = "\"Edited 2 files\" or \"2 steps, Edit\".") { l -> StepWords.entries.firstOrNull { it.label == l }?.let(AppTheme::pickStepWords) } }
        row {
            UiToggleRow("Collapse thinking", "Shows thinking as one row, like a step. A tap opens it.", fold, icon = Icons.Rounded.Psychology) {
                fold = it; prefs.edit().putBoolean(COLLAPSE_THINKING, it).apply()
            }
        }
        row {
            UiChoiceRow("Effort style", Icons.Rounded.SignalCellularAlt, EffortStyle.entries.map { it.label }, AppTheme.effortStyle.label, detail = "How the model pill shows the effort: a word, bars, or nothing.") { l ->
                EffortStyle.entries.firstOrNull { it.label == l }?.let(AppTheme::pickEffortStyle)
            }
        }
    }
    UiGroup(header = "Motion") {
        row {
            UiChoiceRow(
                "Thinking animation", Icons.Rounded.MotionPhotosOn,
                SpinnerStyle.entries.map { it.label }, spinner.label,
                detail = "Default is Wave.",
            ) { l ->
                SpinnerStyle.entries.firstOrNull { it.label == l }?.let {
                    activeSpinnerStyle.value = it
                    prefs.edit().putString("thinking_spinner", it.name).apply()
                }
            }
        }
        row { UiToggleRow("Calm motion", "No slides, no loops: things change in place.", AppTheme.calm, icon = Icons.Rounded.SelfImprovement, onChange = AppTheme::pickCalm) }
    }
    UiGroup(header = "Getting around") {
        @Composable
        fun way(key: String, title: String, detail: String, icon: androidx.compose.ui.graphics.vector.ImageVector) {
            var on by remember { mutableStateOf(SwitchWays.on(prefs, key)) }
            UiToggleRow(title, detail, on, icon = icon) { on = it; prefs.edit().putBoolean(key, it).apply() }
        }
        row {
            UiToggleRow("Bottom bar", "Chat, Chats, Servers and Settings at the thumb.", AppTheme.bottomBar.value, icon = Icons.Rounded.CallToAction) {
                AppTheme.bottomBar.value = it
                prefs.edit().putBoolean("bottom_bar", it).apply()
            }
        }
        row {
            var desk by remember { mutableStateOf(prefs.getBoolean(TABBAR_DESKTOP, false)) }
            UiToggleRow("Desktop in the menu", null, desk, icon = UiIcons.Desktop) {
                desk = it; prefs.edit().putBoolean(TABBAR_DESKTOP, it).apply()
            }
        }
        row { way(SwitchWays.HOLD, "Hold the menu button", "Hold it, slide to a chat, let go.", Icons.Rounded.TouchApp) }
        row { way(SwitchWays.TITLE, "Swipe the title", "Left or right goes to the next chat.", Icons.Rounded.Swipe) }
        row { way(SwitchWays.STRIP, "Chats over the message box", "A face for each open chat. One tap.", UiIcons.Chats) }
    }
}

/** What agents may add to a chat: on the Chats and alerts page. */
@Composable
internal fun AgentExtraRows() {
    val context = androidx.compose.ui.platform.LocalContext.current
    UiGroup(header = "Extras") {
        row {
            val userland = (context.applicationContext as App).userland
            var react by remember { mutableStateOf(userland.quickReactions) }
            UiToggleRow("Quick reactions", "Short replies get an emoji or one line. Adds ~80 tokens per new chat.", react, icon = Icons.Rounded.EmojiEmotions) { react = it; userland.quickReactions = it }
        }
        row {
            val sound = (context.applicationContext as App).sound
            val on by sound.enabled.collectAsState()
            val now by sound.state.collectAsState()
            UiToggleRow(
                "Linux sound",
                when { on && now.state == "installing" -> "Installing the sound system"; on && now.state == "failed" -> now.error ?: "The sound system does not start"; else -> "Agents can play audio. Other apps start muted and ask first." },
                on, icon = UiIcons.Volume,
            ) { sound.enable(it) }
        }
        row {
            val userland = (context.applicationContext as App).userland
            var offer by remember { mutableStateOf(userland.projectIconOffer) }
            UiToggleRow("Agents offer project icons", "Agents offer once to make an icon when a project has none.", offer, icon = Icons.Rounded.Image) { offer = it; userland.projectIconOffer = it }
        }
    }
}

/** The accent colour: a dot for each of [ACCENTS], then one for a colour of your own, which opens a hue slider. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AccentRow() {
    val p = uiPaletteOf()
    val base = when { !p.isDark -> UiTokens.light; else -> UiTokens.dark }
    val own = ACCENTS.none { it.second == AppTheme.accent }
    var hue by remember { mutableStateOf(FloatArray(3).also { android.graphics.Color.colorToHSV(if (own) AppTheme.accent else base.accent.toArgb(), it) }[0]) }
    val pickHue = { h: Float -> hue = h; AppTheme.pickAccent(Color.hsl(h, ACCENT_SATURATION, ACCENT_LIGHTNESS).toArgb()) }
    val rainbow = remember { (0..6).map { Color.hsl(it * 60f % 360f, ACCENT_SATURATION, ACCENT_LIGHTNESS) } }
    Column(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad)) {
        Row(Modifier.heightIn(min = UiTokens.rowHeight - UiTokens.rowPad * 2), verticalAlignment = Alignment.CenterVertically) {
            Icon(UiIcons.Look, null, Modifier.size(UiTokens.rowIcon), tint = p.secondary)
            Spacer(Modifier.width(UiTokens.gap))
            Text("Accent", Modifier.weight(1f), style = UiTokens.body, color = p.label)
            UiSwapText(if (own) "Your own" else ACCENTS.first { it.second == AppTheme.accent }.first, UiTokens.subhead, p.secondary)
        }
        androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, maxItemsInEachRow = 9) {
            ACCENTS.forEach { (name, argb) ->
                AccentDot(name, androidx.compose.ui.graphics.SolidColor(if (argb == 0) base.accent else base.accented(argb).accent), AppTheme.accent == argb) { AppTheme.pickAccent(argb) }
            }
            AccentDot("Custom color", androidx.compose.ui.graphics.Brush.sweepGradient(rainbow), own) { pickHue(hue) }
        }
        UiReveal(own) {
            androidx.compose.material3.Slider(
                hue, pickHue, Modifier.fillMaxWidth().semantics { contentDescription = "Hue" }, valueRange = 0f..359f,
                thumb = { Box(Modifier.size(UiTokens.rowIcon).clip(androidx.compose.foundation.shape.CircleShape).background(p.accent).border(2.dp, p.label, androidx.compose.foundation.shape.CircleShape)) },
                track = { Box(Modifier.fillMaxWidth().height(Space.sm).clip(Corners.pill).background(androidx.compose.ui.graphics.Brush.horizontalGradient(rainbow))) },
            )
        }
    }
}

private const val ACCENT_SATURATION = 0.8f
private const val ACCENT_LIGHTNESS = 0.7f

@Composable
private fun AccentDot(name: String, fill: androidx.compose.ui.graphics.Brush, on: Boolean, onClick: () -> Unit) {
    val p = uiPaletteOf()
    val ring by androidx.compose.animation.animateColorAsState(if (on) p.label else Color.Transparent, UiMotion.fade(), label = "accentRing")
    Box(
        Modifier.size(width = 34.dp, height = UiTokens.rowHeight).pressScale()
            .selectable(on, remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null, role = androidx.compose.ui.semantics.Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.size(32.dp).border(2.dp, ring, androidx.compose.foundation.shape.CircleShape).padding(Space.xs).clip(androidx.compose.foundation.shape.CircleShape).background(fill)) }
}

/**
 * The chat of the app itself ([UiChatRows]) with made-up messages, so it can never look other than a chat. It plays one turn when the page opens,
 * then the agent stays at work: the thinking animation shows as long as the page is open.
 */
@Composable
private fun LookPreview(mttyd: Mttyd, modifier: Modifier) {
    val p = uiPaletteOf()
    val state = remember { SessionScreenState("look-preview") }
    val still = Motion.reduced()
    var at by remember { mutableStateOf(if (still) PreviewTurn.last else 1) }
    LaunchedEffect(Unit) { while (at < PreviewTurn.last) { kotlinx.coroutines.delay(PreviewTurn.PACE_MS); at++ } }
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(UiTokens.composerRadius)
    Column(modifier.clip(shape).background(p.content).border(UiTokens.sheetBorderWidth, p.edge, shape)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            UiChatRows(mttyd, state, null, remember(at) { PreviewTurn.items(at) }, current = true, working = Working(), busy = true, topBar = 0.dp, bottomBar = 0.dp)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = UiTokens.gap, vertical = Space.sm), verticalAlignment = Alignment.CenterVertically) {
            ModelAgentPill("claude", "Opus", "high", "Model", onClick = {})
        }
    }
}

/** The made-up turn of [LookPreview], one thing more with each step: words, thinking, steps that run and end, a reply. Short: all of it stays in view. */
internal object PreviewTurn {
    const val PACE_MS = 450L
    private const val REPLY = "Fixed in `Timer.kt`, **42 tests** pass."
    private val calls = listOf(
        Triple("Read", mapOf("file_path" to "app/Timer.kt"), "class Timer"),
        Triple("Bash", mapOf("command" to "./gradlew test"), "42 tests passed"),
    )
    /** The message, the thinking, each call and its end, half of the reply, the reply. */
    val last = 2 + 2 * calls.size + 2

    fun items(at: Int): List<ChatItem> = buildList {
        add(ChatItem.User("u1", "The timer never stops. Fix it?"))
        if (at >= 2) add(ChatItem.Thinking("t1", "I check where it starts."))
        calls.forEachIndexed { i, (name, input, result) -> if (at >= 3 + 2 * i) add(ChatItem.Tool("c$i", name, input, if (at > 3 + 2 * i) result else null)) }
        if (at == last - 1) add(ChatItem.Reply("live", REPLY.take(REPLY.length / 2), key = "r1"))
        if (at >= last) add(ChatItem.Reply("r1", REPLY, key = "r1"))
    }
}

/**
 * A value of [prefs] that follows changes of [key]: a screen that stays open (a bubble, the Glass shell) sees a new pick in
 * Settings at once.
 */
@Composable
internal fun <T> rememberPref(prefs: android.content.SharedPreferences, key: String, read: (android.content.SharedPreferences) -> T): T {
    var value by androidx.compose.runtime.remember(prefs, key) { androidx.compose.runtime.mutableStateOf(read(prefs)) }
    val reader by androidx.compose.runtime.rememberUpdatedState(read)
    androidx.compose.runtime.DisposableEffect(prefs, key) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { p, k -> if (k == key) value = reader(p) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return value
}
