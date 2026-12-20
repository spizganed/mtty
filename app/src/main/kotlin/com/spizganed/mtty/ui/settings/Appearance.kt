package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MotionPhotosOn
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.DesktopWindows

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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
                        val error = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { Fonts.download(context, f) }.exceptionOrNull()
                        }
                        version++
                        if (error == null) Fonts.pick(context, f) else failed = "${f.label}: ${error.message ?: "download failed"}"
                        Fonts.loading.remove(f)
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
 * Settings, Appearance: the look (theme, UI scale, effort style, blur) and the chat (text, font, tool steps, quick reactions, chat only, voice).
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
    UiGroup(header = "Look") {
        row {
            val modes = ThemeMode.entries
            UiChoiceRow("Theme", Icons.Rounded.Contrast, modes.map { it.label }, AppTheme.mode.label, detail = "System follows the dark mode of the phone.") { l -> modes.firstOrNull { it.label == l }?.let(AppTheme::pickMode) }
        }
        row {
            UiChoiceRow("UI scale", Icons.Rounded.ZoomIn, UiScale.entries.map { it.label }, AppTheme.uiScale.label, detail = "The size of every screen.") { l -> UiScale.entries.firstOrNull { it.label == l }?.let(AppTheme::pickUiScale) }
        }
        row {
            UiChoiceRow("Effort style", Icons.Rounded.SignalCellularAlt, EffortStyle.entries.map { it.label }, AppTheme.effortStyle.label, detail = "How the model pill shows the effort: a tag (med) or bars.") { l ->
                EffortStyle.entries.firstOrNull { it.label == l }?.let(AppTheme::pickEffortStyle)
            }
        }
        row { UiToggleRow("Glass blur", "Off gives a flat translucent fill: faster, less heat.", blur, icon = Icons.Rounded.BlurOn) { blur = it; prefs.edit().putBoolean("glass_blur", it).apply() } }
        row {
            UiToggleRow("Bottom Bar", "Quick bar at the bottom for Chat, Chats, Servers, and Storage.", AppTheme.bottomBar.value, icon = Icons.Rounded.CallToAction) {
                AppTheme.bottomBar.value = it
                prefs.edit().putBoolean("bottom_bar", it).apply()
            }
        }
        row {
            var desk by remember { mutableStateOf(prefs.getBoolean(TABBAR_DESKTOP, false)) }
            UiToggleRow("Desktop in the menu", "Adds a Desktop row to the menu drawer.", desk, icon = Icons.Rounded.DesktopWindows) {
                desk = it; prefs.edit().putBoolean(TABBAR_DESKTOP, it).apply()
            }
        }
    }
    UiGroup(header = "Chat", footer = "Compact tool steps show a run of tool calls as one line. A tap opens it.") {
        row { UiChoiceRow("Chat text", Icons.Rounded.FormatSize, ChatText.entries.map { it.label }, AppTheme.chatText.label) { l -> ChatText.entries.firstOrNull { it.label == l }?.let(AppTheme::pickChatText) } }
        row { UiChoiceRow("Chat font", Icons.Rounded.FontDownload, ChatStyle.entries.map { it.label }, AppTheme.chatStyle.label) { l -> ChatStyle.entries.firstOrNull { it.label == l }?.let(AppTheme::pickChatStyle) } }
        row { UiChoiceRow("Tool steps", Icons.Rounded.Reorder, ToolSteps.entries.map { it.label }, AppTheme.toolSteps.label) { l -> ToolSteps.entries.firstOrNull { it.label == l }?.let(AppTheme::pickToolSteps) } }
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
            val userland = (context.applicationContext as App).userland
            var offer by remember { mutableStateOf(userland.projectIconOffer) }
            UiToggleRow("Agents offer project icons", "A project with no icon: the agent offers once to make one, with a few questions or your own idea. New chats.", offer, icon = Icons.Rounded.Image) { offer = it; userland.projectIconOffer = it }
        }
        chatRows()
    }
}

/** Live chat preview reflecting every Appearance setting (theme, text size, font, tool steps, collapse thinking, effort style, and marks). */
@Composable
private fun AppearancePreview(collapseThinking: Boolean, spinner: SpinnerStyle) {
    val p = uiPaletteOf()
    val cardBorder = if (p.content.red < 0.5f) UiTokens.sheetBorder else p.separator
    val cardShape = androidx.compose.foundation.shape.RoundedCornerShape(UiTokens.groupRadius)
    val pillShape = androidx.compose.foundation.shape.RoundedCornerShape(50)
    val chatFont = if (AppTheme.chatStyle == ChatStyle.Terminal) androidx.compose.ui.text.font.FontFamily.Monospace
        else androidx.compose.ui.text.font.FontFamily.Default
    val textScale = AppTheme.chatText.scale
    var replay by remember { mutableStateOf(0) }
    UiGroup(header = "Preview") {
        row {
            Column(
                Modifier.fillMaxWidth().padding(vertical = Space.xs),
                verticalArrangement = Arrangement.spacedBy(Space.sm),
            ) {
                // User bubble
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Text(
                        "run the build and check tests",
                        Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                            .background(p.accent.copy(alpha = 0.22f))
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
                        Text("3 steps", style = UiTokens.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.label)
                        Text("Read, Bash", style = UiTokens.footnote, color = p.secondary)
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
                        Icon(Icons.Rounded.Terminal, null, Modifier.size(13.dp), tint = p.label)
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
                            if (AppTheme.effortStyle == EffortStyle.Tag) "med" else "▂▄▆",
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
