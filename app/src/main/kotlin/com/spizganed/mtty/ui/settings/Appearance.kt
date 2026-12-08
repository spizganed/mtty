package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.DesktopWindows

import androidx.compose.material.icons.rounded.ExpandLess

import androidx.compose.material.icons.rounded.EmojiEmotions

import androidx.compose.material.icons.rounded.Reorder

import androidx.compose.material.icons.rounded.FontDownload

import androidx.compose.material.icons.rounded.FormatSize

import androidx.compose.material.icons.rounded.BlurOn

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
    val p = glassPaletteOf()
    Column(Modifier.animateContentSize(GlassMotion.settle())) {
        TermFont.entries.forEach { f ->
          // A font that is not in use comes and goes with the button below.
          GlassReveal(all || Fonts.picked == f) {
            val here = remember(f, version) { Fonts.has(context, f) }
            val busy = Fonts.loading[f] == true
            val family = remember(f, here) {
                if (!here) null else Fonts.faces(context, f)?.let { androidx.compose.ui.text.font.FontFamily(androidx.compose.ui.text.font.Typeface(it.regular)) }
            }
            val picked = Fonts.picked == f
            Row(
                Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight).clip(Corners.medium).clickable(enabled = !busy) {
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
                    Text(choiceLabel(f.label, f == Defaults.termFont), style = GlassTokens.body, color = p.label)
                    Text(
                        if (family != null) FONT_SAMPLE else "Tap to download",
                        style = GlassTokens.footnote, color = p.secondary,
                        fontFamily = family ?: androidx.compose.ui.text.font.FontFamily.Monospace, maxLines = 1,
                    )
                }
                androidx.compose.animation.Crossfade(if (busy) 1 else if (picked) 2 else 0, animationSpec = GlassMotion.fade(), label = "fontState") { st ->
                    when (st) {
                        1 -> GlassSpinner()
                        2 -> Icon(Icons.Rounded.Check, "In use", tint = glassPaletteOf().accent)
                        else -> Spacer(Modifier.size(20.dp))
                    }
                }
            }
          }
        }
        val failedText = rememberKept(failed)
        GlassReveal(failed != null) { GlassNote(failedText, error = true) }
        GlassActionRow(if (all) "Show Fewer" else "Change Font", icon = if (all) Icons.Rounded.ExpandLess else Icons.Rounded.FontDownload) { all = !all }
        GlassReveal(all) {
            Text(
                "Free fonts (SIL Open Font License, Ubuntu Font Licence) from the Google Fonts repository. Each download is 70 to 700 KB.",
                Modifier.padding(top = Space.sm), style = GlassTokens.footnote, color = p.secondary,
            )
        }
    }
}

/**
 * Settings, Appearance: the look (theme, UI scale, effort style, blur) and the chat (text, font, tool steps, quick reactions, chat only, voice).
 * The terminal font is on the Terminal page.
 */
@Composable
fun AppearancePanel(chatRows: GlassGroupScope.() -> Unit = {}) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)
    var blur by remember { mutableStateOf(prefs.getBoolean("glass_blur", true)) }
    GlassGroup(header = "Look") {
        row {
            val modes = ThemeMode.entries
            GlassChoiceRow("Theme", Icons.Rounded.Contrast, modes.map { it.label }, AppTheme.mode.label, detail = "System follows the dark mode of the phone.") { l -> modes.firstOrNull { it.label == l }?.let(AppTheme::pickMode) }
        }
        row {
            GlassChoiceRow("UI scale", Icons.Rounded.ZoomIn, UiScale.entries.map { it.label }, AppTheme.uiScale.label, detail = "The size of every screen.") { l -> UiScale.entries.firstOrNull { it.label == l }?.let(AppTheme::pickUiScale) }
        }
        row {
            GlassChoiceRow("Effort style", Icons.Rounded.SignalCellularAlt, EffortStyle.entries.map { it.label }, AppTheme.effortStyle.label, detail = "How the model pill shows the effort: a tag (med) or bars.") { l ->
                EffortStyle.entries.firstOrNull { it.label == l }?.let(AppTheme::pickEffortStyle)
            }
        }
        row { GlassToggleRow("Glass blur", "Off gives a flat translucent fill: faster, less heat.", blur, icon = Icons.Rounded.BlurOn) { blur = it; prefs.edit().putBoolean("glass_blur", it).apply() } }
        row {
            var desk by remember { mutableStateOf(prefs.getBoolean(TABBAR_DESKTOP, false)) }
            GlassToggleRow("Desktop in the menu", "Adds a Desktop row to the menu drawer.", desk, icon = Icons.Rounded.DesktopWindows) {
                desk = it; prefs.edit().putBoolean(TABBAR_DESKTOP, it).apply()
            }
        }
    }
    GlassGroup(header = "Chat", footer = "Compact tool steps show a run of tool calls as one line. A tap opens it.") {
        row { GlassChoiceRow("Chat text", Icons.Rounded.FormatSize, ChatText.entries.map { it.label }, AppTheme.chatText.label) { l -> ChatText.entries.firstOrNull { it.label == l }?.let(AppTheme::pickChatText) } }
        row { GlassChoiceRow("Chat font", Icons.Rounded.FontDownload, ChatStyle.entries.map { it.label }, AppTheme.chatStyle.label) { l -> ChatStyle.entries.firstOrNull { it.label == l }?.let(AppTheme::pickChatStyle) } }
        row { GlassChoiceRow("Tool steps", Icons.Rounded.Reorder, ToolSteps.entries.map { it.label }, AppTheme.toolSteps.label) { l -> ToolSteps.entries.firstOrNull { it.label == l }?.let(AppTheme::pickToolSteps) } }
        row {
            var fold by remember { mutableStateOf(prefs.getBoolean(COLLAPSE_THINKING, false)) }
            GlassToggleRow("Collapse thinking", "Shows the thinking of the agent as one row, like a tool call. A tap opens it.", fold, icon = Icons.Rounded.Psychology) {
                fold = it; prefs.edit().putBoolean(COLLAPSE_THINKING, it).apply()
            }
        }
        row {
            val userland = (context.applicationContext as App).userland
            var react by remember { mutableStateOf(userland.quickReactions) }
            GlassToggleRow("Quick reactions", "A message that needs no full answer gets an emoji or one short line. About 80 tokens more for each new Claude Code chat.", react, icon = Icons.Rounded.EmojiEmotions) { react = it; userland.quickReactions = it }
        }
        row {
            val userland = (context.applicationContext as App).userland
            var offer by remember { mutableStateOf(userland.projectIconOffer) }
            GlassToggleRow("Agents offer project icons", "A project with no icon: the agent offers once to make one, with a few questions or your own idea. New chats.", offer, icon = Icons.Rounded.Image) { offer = it; userland.projectIconOffer = it }
        }
        chatRows()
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
