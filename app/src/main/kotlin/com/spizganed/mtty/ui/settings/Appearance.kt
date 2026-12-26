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
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Mic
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
        UiActionRow(if (all) "Show Fewer" else "Change Font", icon = if (all) Icons.Rounded.ExpandLess else Icons.Rounded.FontDownload) { all = !all }
        UiReveal(all) {
            Text(
                "Free fonts (SIL Open Font License, Ubuntu Font Licence) from the Google Fonts repository. Each download is 70 to 700 KB.",
                Modifier.padding(top = Space.sm), style = UiTokens.footnote, color = p.secondary,
            )
        }
    }
}

/**
 * Settings, Look: the look (theme, UI scale, effort style, blur) and the chat (text, font, tool steps, quick reactions, the microphone button, chat only).
 * The terminal font is on the Terminal page.
 */
@Composable
fun AppearancePanel(chatRows: UiGroupScope.() -> Unit = {}) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)
    var blur by remember { mutableStateOf(prefs.getBoolean("glass_blur", true)) }
    var fold by remember { mutableStateOf(prefs.getBoolean(COLLAPSE_THINKING, false)) }
    val spinner by remember(prefs) {
        val saved = prefs.getString("thinking_spinner", null)
        SpinnerStyle.entries.firstOrNull { it.name == saved }?.let { activeSpinnerStyle.value = it }
        activeSpinnerStyle
    }
    AppearancePreview(fold, spinner)
    UiGroup(footer = "Simple shows results. Detailed shows every step, the thinking and the effort. You can still change each one below.") {
        row {
            UiChoiceRow("How much to show", Icons.Rounded.Tune, DetailLevel.entries.map { it.label }, AppTheme.detail.label) { l ->
                DetailLevel.entries.firstOrNull { it.label == l }?.let { AppTheme.pickDetail(it); fold = it == DetailLevel.Simple }
            }
        }
    }
    UiGroup(header = "Look") {
        row {
            val modes = ThemeMode.entries
            UiChoiceRow("Theme", Icons.Rounded.Contrast, modes.map { it.label }, AppTheme.mode.label, detail = "System follows the dark mode of the phone.") { l -> modes.firstOrNull { it.label == l }?.let(AppTheme::pickMode) }
        }
        row { UiReveal(AppTheme.mode == ThemeMode.Oled || AppTheme.mode == ThemeMode.System) {
            UiToggleRow("Soft black", "Almost black. Try it when dark areas smear while you scroll.", AppTheme.softBlack, icon = Icons.Rounded.DarkMode, onChange = AppTheme::pickSoftBlack)
        } }
        row { AccentRow() }
        row { UiChoiceRow("Corners", Icons.Rounded.RoundedCorner, CornerStyle.entries.map { it.label }, AppTheme.corners.label) { l -> CornerStyle.entries.firstOrNull { it.label == l }?.let(AppTheme::pickCorners) } }
        row {
            UiChoiceRow("UI scale", Icons.Rounded.ZoomIn, UiScale.entries.map { it.label }, AppTheme.uiScale.label, detail = "The size of every screen.") { l -> UiScale.entries.firstOrNull { it.label == l }?.let(AppTheme::pickUiScale) }
        }
        row {
            UiChoiceRow("Effort style", Icons.Rounded.SignalCellularAlt, EffortStyle.entries.map { it.label }, AppTheme.effortStyle.label, detail = "How the model pill shows the effort: a word, bars, or nothing.") { l ->
                EffortStyle.entries.firstOrNull { it.label == l }?.let(AppTheme::pickEffortStyle)
            }
        }
        row { UiToggleRow("Glass blur", "Off gives a flat translucent fill: faster, less heat.", blur, icon = Icons.Rounded.BlurOn) { blur = it; prefs.edit().putBoolean("glass_blur", it).apply() } }
        row { UiToggleRow("Calm motion", "No slides, no loops: things change in place.", AppTheme.calm, icon = Icons.Rounded.SelfImprovement, onChange = AppTheme::pickCalm) }
        row {
            UiToggleRow("Bottom Bar", "Chat, Chats, Servers and Settings at the thumb.", AppTheme.bottomBar.value, icon = Icons.Rounded.CallToAction) {
                AppTheme.bottomBar.value = it
                prefs.edit().putBoolean("bottom_bar", it).apply()
            }
        }
        row {
            var desk by remember { mutableStateOf(prefs.getBoolean(TABBAR_DESKTOP, false)) }
            UiToggleRow("Desktop in the menu", "Adds a Desktop row to the menu drawer.", desk, icon = UiIcons.Desktop) {
                desk = it; prefs.edit().putBoolean(TABBAR_DESKTOP, it).apply()
            }
        }
    }
    UiGroup(header = "Change chats", footer = "The side menu always works. Try these and keep what fits you.") {
        @Composable
        fun way(key: String, title: String, detail: String, icon: androidx.compose.ui.graphics.vector.ImageVector) {
            var on by remember { mutableStateOf(SwitchWays.on(prefs, key)) }
            UiToggleRow(title, detail, on, icon = icon) { on = it; prefs.edit().putBoolean(key, it).apply() }
        }
        row { way(SwitchWays.HOLD, "Hold the menu button", "Hold it, slide to a chat, let go.", Icons.Rounded.TouchApp) }
        row { way(SwitchWays.TITLE, "Swipe the title", "Left or right goes to the next chat.", Icons.Rounded.Swipe) }
        row { way(SwitchWays.STRIP, "Chats over the message box", "A face for each open chat. One tap.", UiIcons.Chats) }
    }
    UiGroup(header = "Chat", footer = "Compact tool steps show a run of tool calls as one line. A tap opens it.") {
        row { UiChoiceRow("Chat text", Icons.Rounded.FormatSize, ChatText.entries.map { it.label }, AppTheme.chatText.label) { l -> ChatText.entries.firstOrNull { it.label == l }?.let(AppTheme::pickChatText) } }
        row { UiChoiceRow("Chat font", Icons.Rounded.FontDownload, ChatStyle.entries.map { it.label }, AppTheme.chatStyle.label) { l -> ChatStyle.entries.firstOrNull { it.label == l }?.let(AppTheme::pickChatStyle) } }
        row { UiChoiceRow("Replies", UiIcons.Chat, ReplyStyle.entries.map { it.label }, AppTheme.replyStyle.label) { l -> ReplyStyle.entries.firstOrNull { it.label == l }?.let(AppTheme::pickReplyStyle) } }
        row { UiChoiceRow("Tool steps", Icons.Rounded.Reorder, ToolSteps.entries.map { it.label }, AppTheme.toolSteps.label) { l -> ToolSteps.entries.firstOrNull { it.label == l }?.let(AppTheme::pickToolSteps) } }
        row { UiChoiceRow("Step names", Icons.Rounded.TextFields, StepWords.entries.map { it.label }, AppTheme.stepWords.label, detail = "\"Edited 2 files\" or \"2 steps, Edit\".") { l -> StepWords.entries.firstOrNull { it.label == l }?.let(AppTheme::pickStepWords) } }
        row {
            UiToggleRow("Collapse thinking", "Shows the thinking of the agent as one row, like a tool call. A tap opens it.", fold, icon = Icons.Rounded.Psychology) {
                fold = it; prefs.edit().putBoolean(COLLAPSE_THINKING, it).apply()
            }
        }
        row {
            UiChoiceRow(
                "Thinking animation", Icons.Rounded.MotionPhotosOn,
                SpinnerStyle.entries.map { it.label }, spinner.label,
                detail = "Wave is the default; others are optional.",
            ) { l ->
                SpinnerStyle.entries.firstOrNull { it.label == l }?.let {
                    activeSpinnerStyle.value = it
                    prefs.edit().putString("thinking_spinner", it.name).apply()
                }
            }
        }
        row {
            val userland = (context.applicationContext as App).userland
            var react by remember { mutableStateOf(userland.quickReactions) }
            UiToggleRow("Quick reactions", "A message that needs no full answer gets an emoji or one short line. About 80 tokens more for each new chat.", react, icon = Icons.Rounded.EmojiEmotions) { react = it; userland.quickReactions = it }
        }
        row {
            var mic by remember { mutableStateOf(prefs.getBoolean(LaunchPrefs.VOICE, true)) }
            UiToggleRow("Microphone button", "Dictate into the message box using the on-device speech model.", mic, icon = Icons.Rounded.Mic) { mic = it; prefs.edit().putBoolean(LaunchPrefs.VOICE, it).apply() }
        }
        row {
            var vm by remember { mutableStateOf(prefs.getBoolean(LaunchPrefs.VOICE_MODE, true)) }
            UiToggleRow("Voice mode button", "Hands-free spoken conversation with Doosha.", vm, icon = Icons.Rounded.GraphicEq) { vm = it; prefs.edit().putBoolean(LaunchPrefs.VOICE_MODE, it).apply() }
        }
        row {
            val sound = (context.applicationContext as App).sound
            val on by sound.enabled.collectAsState()
            val now by sound.state.collectAsState()
            UiToggleRow(
                "Linux sound",
                when { on && now.state == "installing" -> "Installing the sound system"; on && now.state == "failed" -> now.error ?: "The sound system does not start"; else -> "Your agents can play sound. Other programs start muted, and their chat asks. Loud sound is always turned down." },
                on, icon = Icons.AutoMirrored.Rounded.VolumeUp,
            ) { sound.enable(it) }
        }
        row {
            val model by com.spizganed.mtty.platform.SpeechModel.state.collectAsState()
            val voiceUpdate by com.spizganed.mtty.platform.SpeechModel.voiceUpdate.collectAsState()
            val voiceUpdating by com.spizganed.mtty.platform.SpeechModel.voiceUpdating.collectAsState()
            val voiceVersion by com.spizganed.mtty.platform.SpeechModel.voiceVersion.collectAsState()
            val app = context.applicationContext as App
            LaunchedEffect(Unit) {
                com.spizganed.mtty.platform.SpeechModel.look(context)
                com.spizganed.mtty.platform.SpeechModel.checkVoiceUpdate(app)
            }
            Column {
                when (val m = model) {
                    is com.spizganed.mtty.platform.SpeechModel.State.Ready -> {
                        val ver = voiceVersion?.let { " v$it" } ?: ""
                        UiRow("Speech & voice models", "Moonshine + Doosha$ver, English, on the phone. Tap to remove.", icon = Icons.Rounded.GraphicEq, copy = false) { com.spizganed.mtty.platform.SpeechModel.remove(context) }
                    }
                    is com.spizganed.mtty.platform.SpeechModel.State.Loading -> UiRow("Speech model", "Downloading, ${(m.part * 100).toInt()} %", icon = Icons.Rounded.GraphicEq, copy = false)
                    else -> UiRow("Download speech & voice models", "Moonshine + Doosha, English, on the phone. ${com.spizganed.mtty.platform.SpeechModel.megabytes} MB. Without them the microphone uses the phone's speech service.", icon = Icons.Rounded.GraphicEq, copy = false) { com.spizganed.mtty.platform.SpeechModel.download(app) }
                }
                val prog = voiceUpdating
                val upd = voiceUpdate
                if (prog != null) {
                    UiRow("Updating Doosha voice", "Downloading, ${(prog * 100).toInt()} %", icon = Icons.Rounded.GraphicEq, copy = false)
                } else if (upd != null && model is com.spizganed.mtty.platform.SpeechModel.State.Ready) {
                    UiRow("Update voice to v${upd.version}", "${upd.notes.ifBlank { "Newer Doosha voice available." }} (${upd.bytes / 1_000_000} MB). Tap to update.", icon = Icons.Rounded.GraphicEq, copy = false) { com.spizganed.mtty.platform.SpeechModel.updateVoice(app) }
                }
            }
        }
        row {
            val userland = (context.applicationContext as App).userland
            var offer by remember { mutableStateOf(userland.projectIconOffer) }
            UiToggleRow("Agents offer project icons", "A project with no icon: the agent offers once to make one, with a few questions or your own idea. New chats.", offer, icon = Icons.Rounded.Image) { offer = it; userland.projectIconOffer = it }
        }
        chatRows()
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
            AccentDot("Your own colour", androidx.compose.ui.graphics.Brush.sweepGradient(rainbow), own) { pickHue(hue) }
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

/** Live chat preview reflecting every Appearance setting (theme, text size, font, tool steps, collapse thinking, effort style, and marks). */
@Composable
private fun AppearancePreview(collapseThinking: Boolean, spinner: SpinnerStyle) {
    val p = uiPaletteOf()
    val cardBorder = p.edge
    val cardShape = androidx.compose.foundation.shape.RoundedCornerShape(UiTokens.groupRadius)
    val pillShape = Corners.pill
    val chatFont = if (AppTheme.chatStyle == ChatStyle.Terminal) androidx.compose.ui.text.font.FontFamily.Monospace
        else androidx.compose.ui.text.font.FontFamily.Default
    val textScale = AppTheme.chatText.scale
    var replay by remember { mutableStateOf(0) }
    UiGroup(
        header = "Preview",
        footer = "Live sample of your theme, corners, text size, reply style, thinking visibility, and tool steps.",
    ) {
        row {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = UiTokens.gap),
                verticalArrangement = Arrangement.spacedBy(Space.sm),
            ) {
                // User bubble
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Text(
                        "run the build and check tests",
                        Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                            .background(p.bubble)
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        style = UiTokens.body.copy(fontFamily = chatFont, fontSize = UiTokens.body.fontSize * textScale),
                        color = p.label,
                    )
                }
                // Thinking row (reflects Collapse thinking + Thinking animation)
                if (collapseThinking) {
                    Row(
                        Modifier.clip(pillShape).background(p.label.copy(alpha = 0.08f))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WorkingMark(16.dp, style = spinner)
                        ShimmerText("Thinking", UiTokens.footnote, p.secondary)
                    }
                } else {
                    Column(
                        Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                            .background(p.label.copy(alpha = 0.06f)).padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            WorkingMark(16.dp, style = spinner)
                            ShimmerText("Thinking", UiTokens.caption1, p.secondary)
                        }
                        Text(
                            "Checking gradle config and running the unit suite.",
                            style = UiTokens.footnote.copy(fontFamily = chatFont),
                            color = p.secondary,
                        )
                    }
                }
                // Tool steps (reflects Compact vs Expanded + animated Hammer / Check / Error X)
                if (AppTheme.toolSteps == ToolSteps.Compact) {
                    Row(
                        Modifier.clip(pillShape).background(p.label.copy(alpha = 0.08f))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val plain = AppTheme.stepWords == StepWords.Plain
                        UiSwapText(if (plain) "Ran the tests" else "3 steps", UiTokens.footnote.copy(fontWeight = FontWeight.SemiBold), p.label)
                        UiSwapText(if (plain) "read TaskClock.kt" else "Bash ×2, Read", UiTokens.footnote, p.secondary)
                        ToolHammerMark(15.dp)
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        androidx.compose.runtime.key(replay) {
                            PreviewToolRow("Read", "TaskClock.kt", p, cardShape) { AnimatedCheckMark(15.dp, p.green) }
                            PreviewToolRow("Bash", "gradlew test", p, cardShape) { ToolHammerMark(15.dp) }
                            PreviewToolRow("Bash", "old-script.sh", p, cardShape) { AnimatedErrorXMark(15.dp, MaterialTheme.colorScheme.error) }
                        }
                    }
                }
                // Assistant message + compact timer pill
                Text(
                    "Build succeeded. Timer pill now shows 20/30s.",
                    if (AppTheme.replyStyle == ReplyStyle.Bubble) Modifier.clip(Corners.large).background(p.label.copy(alpha = 0.10f)).padding(horizontal = 12.dp, vertical = 7.dp) else Modifier,
                    style = UiTokens.body.copy(fontFamily = chatFont, fontSize = UiTokens.body.fontSize * textScale),
                    color = p.label,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.clip(pillShape).background(p.group).border(1.dp, cardBorder, pillShape)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(UiIcons.Terminal, null, Modifier.size(13.dp), tint = p.label)
                        Text("Bash", style = UiTokens.caption1, color = p.label)
                        Text("20/30s", style = UiTokens.caption1.copy(fontFeatureSettings = "tnum"), color = p.secondary)
                    }
                    Row(
                        Modifier.clip(pillShape).background(p.group).border(1.dp, cardBorder, pillShape)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("Helium", style = UiTokens.caption1, color = p.label)
                        Text(
                            when (AppTheme.effortStyle) { EffortStyle.Tag -> "Medium"; EffortStyle.Bars -> "▂▄▆"; EffortStyle.Hidden -> "" },
                            style = UiTokens.caption1,
                            color = p.accent,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    DownloadArrowMark(16.dp, p.accent)
                    CircleSpinner3D(16.dp)
                }
                // Compact animated marks strip with Replay
                Row(
                    Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                        .background(p.label.copy(alpha = 0.05f))
                        .clickable { replay++ }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    androidx.compose.runtime.key(replay) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            WorkingMark(16.dp, style = spinner)
                            ToolHammerMark(16.dp)
                            AnimatedCheckMark(16.dp, p.green)
                            AnimatedErrorXMark(16.dp, MaterialTheme.colorScheme.error)
                            DownloadArrowMark(16.dp, p.accent)
                            CircleSpinner3D(16.dp)
                        }
                    }
                    Text("Tap to replay", style = UiTokens.caption1, color = p.secondary)
                }
            }
        }
    }
}

@Composable
private fun PreviewToolRow(
    name: String, arg: String, p: UiTokens.Palette, shape: androidx.compose.foundation.shape.RoundedCornerShape,
    status: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clip(shape).background(p.label.copy(alpha = 0.08f))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(name, style = UiTokens.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.label)
        Text(arg, Modifier.weight(1f), style = UiTokens.caption1, color = p.secondary, maxLines = 1)
        status()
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
