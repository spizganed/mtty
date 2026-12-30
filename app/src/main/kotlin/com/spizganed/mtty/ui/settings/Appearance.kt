package com.spizganed.mtty.ui.settings
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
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
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Psychology


import androidx.compose.material.icons.rounded.Reorder

import androidx.compose.material.icons.rounded.FormatSize

import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Difference
import androidx.compose.material.icons.rounded.Speed

import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.DataUsage

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Animation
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

/**
 * Settings, Look. A real chat with made-up messages ([LookPreview]) stays in place, and the settings scroll beside it: under it, or next to it
 * in landscape. What changes most of the chat comes first, then the colours, the text, the parts of a chat and the motion.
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
    var fold by remember { mutableStateOf(prefs.getBoolean(COLLAPSE_THINKING, false)) }
    UiGroup {
        row {
            UiChoiceRow(
                "Chat detail", Icons.Rounded.Tune, DetailLevel.entries.map { it.label }, ChatLook.detail.label,
                info = "Simple hides thinking and describes steps in plain words. Detailed shows each step and tool name. You can still change each option below.",
            ) { l ->
                DetailLevel.entries.firstOrNull { it.label == l }?.let { ChatLook.pickDetail(it); fold = it == DetailLevel.Simple }
            }
        }
    }
    UiGroup(header = "Colors") {
        row {
            val modes = ThemeMode.entries
            UiChoiceRow("Theme", Icons.Rounded.Contrast, modes.map { it.label }, AppTheme.mode.label) { l -> modes.firstOrNull { it.label == l }?.let(AppTheme::pickMode) }
        }
        row { UiReveal(AppTheme.mode == ThemeMode.Oled || AppTheme.mode == ThemeMode.System) {
            UiToggleRow(
                "Soft black", null, AppTheme.softBlack, icon = Icons.Rounded.DarkMode,
                info = "Uses near-black instead of pure black so text does not smear while scrolling on OLED screens.",
                onChange = AppTheme::pickSoftBlack,
            )
        } }
        row { UiReveal(AppTheme.mode == ThemeMode.Oled || AppTheme.mode == ThemeMode.System) {
            UiToggleRow(
                "Outline-only cards", null, AppTheme.outlines, icon = Icons.Rounded.CropSquare,
                info = "Removes the gray fill behind cards and menus, leaving only their border on the black background.",
                onChange = AppTheme::pickOutlines,
            )
        } }
        row { AccentRow() }
    }
    UiGroup(header = "Text") {
        row { UiChoiceRow("Chat text size", Icons.Rounded.FormatSize, ChatText.entries.map { it.label }, ChatLook.chatText.label) { l -> ChatText.entries.firstOrNull { it.label == l }?.let(ChatLook::pickChatText) } }
        row {
            UiChoiceRow(
                "App size", Icons.Rounded.ZoomIn, UiScale.entries.map { it.label }, AppTheme.uiScale.label,
                info = "Scales buttons, icons, and text across the whole app.",
            ) { l -> UiScale.entries.firstOrNull { it.label == l }?.let(AppTheme::pickUiScale) }
        }
    }
    UiGroup(header = "Chat") {
        row {
            UiToggleRow(
                "Bubbles for my messages", null, ChatLook.ownBubble, icon = UiIcons.Chat,
                info = "Puts your messages in an outlined bubble. Turn off for plain text in your accent color.",
                onChange = ChatLook::pickOwnBubble,
            )
        }
        row {
            UiToggleRow(
                "Bubbles for agent replies", null, ChatLook.replyStyle == ReplyStyle.Bubble, icon = UiIcons.Chat,
                info = "Puts the agent's replies in an outlined card. Turn off for plain text.",
            ) { ChatLook.pickReplyStyle(if (it) ReplyStyle.Bubble else ReplyStyle.Plain) }
        }
        row {
            UiChoiceRow(
                "Agent steps", Icons.Rounded.Reorder, ToolSteps.entries.map { it.label }, ChatLook.toolSteps.label,
                info = "Grouped combines a run of steps into one summary card. Every step shows each action on its own row.",
            ) { l -> ToolSteps.entries.firstOrNull { it.label == l }?.let(ChatLook::pickToolSteps) }
        }
        row {
            UiChoiceRow(
                "Step labels", Icons.Rounded.TextFields, StepWords.entries.map { it.label }, ChatLook.stepWords.label, detail = null,
                info = "Plain words describe what happened, like \"Edited 2 files\". Tool names show the raw commands the agent called.",
            ) { l -> StepWords.entries.firstOrNull { it.label == l }?.let(ChatLook::pickStepWords) }
        }
        row {
            UiToggleRow(
                "Hide thinking", null, fold, icon = Icons.Rounded.Psychology,
                info = "Folds the agent's thinking behind one row. Tap the row whenever you want to read it.",
            ) {
                fold = it; prefs.edit().putBoolean(COLLAPSE_THINKING, it).apply()
            }
        }
        row {
            UiChoiceRow(
                "Effort badge", Icons.Rounded.DataUsage, EffortStyle.entries.defaultFirst(ChatLook.defaultEffort).map { it.label }, ChatLook.effortStyle.label,
                info = "How the model button shows the agent's thinking effort: a ring, a word like High, or nothing.",
            ) { l ->
                EffortStyle.entries.firstOrNull { it.label == l }?.let(ChatLook::pickEffortStyle)
            }
        }
        if (ChatLook.effortStyle == EffortStyle.Ring) row {
            UiChoiceRow(
                "Ring colors", Icons.Rounded.Palette, EffortColors.entries.map { it.label }, ChatLook.effortColors.label,
                info = "Colors each slice of the effort ring on its own, the whole ring by level, or in your accent color.",
            ) { l ->
                EffortColors.entries.firstOrNull { it.label == l }?.let(ChatLook::pickEffortColors)
            }
            // Every level of a model with six, side by side.
            Row(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin).padding(bottom = UiTokens.gap), horizontalArrangement = Arrangement.SpaceBetween) {
                repeat(EFFORT_SHOWN) { EffortRing(it + 1, EFFORT_SHOWN, "${it + 1}") }
            }
        }
        row {
            UiToggleRow(
                "Changed files", null, ChatLook.diffSummary, icon = Icons.Rounded.Difference,
                info = "Shows a summary of edited files at the end of each turn.",
                onChange = ChatLook::pickDiffSummary,
            )
        }
        if (ChatLook.diffSummary) row {
            UiToggleRow(
                "Review changes", null, rememberPref(prefs, REVIEW_CHANGES) { it.getBoolean(REVIEW_CHANGES, false) }, icon = Icons.Rounded.Checklist,
                info = "Adds Keep and Undo buttons to each change so you can review edits one by one.",
            ) { prefs.edit().putBoolean(REVIEW_CHANGES, it).apply() }
        }
        // Temporary: the slider stays until the user settles on a speed, then the value becomes fixed.
        row { ChatSpeedRow() }
    }
    UiGroup {
        row {
            UiChoiceRow(
                "Motion", Icons.Rounded.Animation, MotionLevel.entries.map { it.label }, AppTheme.motion.label,
                info = "Full plays all animations. Less keeps only simple fades. Off turns animations off.",
            ) { l -> MotionLevel.entries.firstOrNull { it.label == l }?.let(AppTheme::pickMotion) }
        }
    }
}

/** Temporary (see the row that calls it): how fast the chat text comes in, in steps of 0.1. */
@Composable
private fun ChatSpeedRow() {
    val p = uiPaletteOf()
    val range = Defaults.chatSpeeds
    Column(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad)) {
        Row(Modifier.heightIn(min = UiTokens.rowHeight - UiTokens.rowPad * 2), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Speed, null, Modifier.size(UiTokens.rowIcon), tint = p.accent)
            Spacer(Modifier.width(UiTokens.gap))
            Text(uiTitle("Reply speed"), Modifier.weight(1f), style = UiTokens.body, color = p.label)
            Text(String.format(java.util.Locale.US, "%.1fx", AppTheme.chatSpeed), style = UiTokens.subhead, color = p.secondary)
        }
        val pick = { v: Float -> AppTheme.pickChatSpeed(kotlin.math.round(v * 10) / 10) }
        UiThinSlider(
            (AppTheme.chatSpeed - range.start) / (range.endInclusive - range.start), { pick(range.start + it * (range.endInclusive - range.start)) },
            Modifier.fillMaxWidth().semantics {
                contentDescription = "Reply speed"
                progressBarRangeInfo = androidx.compose.ui.semantics.ProgressBarRangeInfo(AppTheme.chatSpeed, range)
                setProgress { pick(it.coerceIn(range.start, range.endInclusive)); true }
            },
        )
    }
}

/** The sound of the programs in the Linux system: on the page Linux & Terminal. */
@Composable
internal fun LinuxSoundRow() {
    val sound = (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).sound
    val on by sound.enabled.collectAsState()
    val now by sound.state.collectAsState()
    UiToggleRow(
        "Linux sound",
        when { on && now.state == "installing" -> "Installing…"; on && now.state == "failed" -> now.error ?: "Failed to start."; else -> null },
        on, icon = UiIcons.Volume,
    ) { sound.enable(it) }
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
            Icon(UiIcons.Look, null, Modifier.size(UiTokens.rowIcon), tint = p.accent)
            Spacer(Modifier.width(UiTokens.gap))
            Text(uiTitle("Accent color"), Modifier.weight(1f), style = UiTokens.body, color = p.label)
            UiSwapText(if (own) "Custom" else ACCENTS.first { it.second == AppTheme.accent }.first, UiTokens.subhead, p.secondary)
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
    val still = Motion.off()
    var at by remember { mutableStateOf(if (still) PreviewTurn.last else 1) }
    LaunchedEffect(Unit) { while (at < PreviewTurn.last) { kotlinx.coroutines.delay(PreviewTurn.PACE_MS); at++ } }
    Column(modifier.glass()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            UiChatRows(mttyd, state, null, remember(at) { PreviewTurn.items(at) }, current = true, working = Working(), busy = true, topBar = 0.dp, bottomBar = 0.dp)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = UiTokens.gap, vertical = Space.sm), verticalAlignment = Alignment.CenterVertically) {
            ModelAgentPill("claude", "Opus", "high", "Model", levels = listOf("low", "medium", "high", "xhigh", "max"), onClick = {})
        }
    }
}

/** The made-up turn of [LookPreview], one thing more with each step: words, thinking, steps that run and end, a reply. Short: all of it stays in view. */
internal object PreviewTurn {
    const val PACE_MS = 450L
    private const val REPLY = "Fixed in `Timer.kt`, **42 tests** pass."
    private val calls = listOf(
        Triple("Read", mapOf("file_path" to "app/Timer.kt"), "class Timer"),
        Triple("Edit", mapOf("file_path" to "app/Timer.kt", "old_string" to "job.cancel()", "new_string" to "job.cancel(); ticker.stop()"), "Updated"),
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

/** The levels of the example rings under Effort Colors. */
private const val EFFORT_SHOWN = 6
