package com.spizganed.meowtty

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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

/** Quick picks for the accent. The first is the cat orange. */
private val PRESETS = listOf(
    DEFAULT_ACCENT, 0xFFE0533D.toInt(), 0xFFE5487F.toInt(), 0xFF9C6ADE.toInt(),
    0xFF4F8DF7.toInt(), 0xFF2BB5C4.toInt(), 0xFF4CAF6A.toInt(),
)

private fun hex(argb: Int) = "%06X".format(argb and 0xFFFFFF)
private fun parseHex(s: String): Int? = s.removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16)?.let { it or 0xFF000000.toInt() }

/** Settings, Appearance: the theme, the accent colour and the chat. Each block is its own card. The default comes first. */
@Composable
fun AppearancePanel(onStyle: (String) -> Unit = {}) {
    if (LocalGlassStyle.current) { GlassAppearance(onStyle); return }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Spacer(Modifier.height(Space.sm))
    SettingsCard {
        CardTitle("Style")
        val blurPrefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("meowtty", android.content.Context.MODE_PRIVATE)
        var style by remember { mutableStateOf(blurPrefs.getString("app_style", APP_STYLE_DEFAULT) ?: APP_STYLE_DEFAULT) }
        Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            Chip("Glass (default)", style == "glass") { style = "glass"; onStyle("glass") }
            Chip("Material", style == "classic") { style = "classic"; onStyle("classic") }
        }
        // The Glass text and its blur switch show only while Glass is picked (T-37).
        if (style == "glass") {
            Text("Glass has its own screens, built from the Apple guidelines. It starts on the Chats screen. A chat has a button for the terminal. Back from there returns to Glass.", Modifier.padding(top = Space.sm), color = muted, fontSize = TextSize.small)
            var blur by remember { mutableStateOf(blurPrefs.getBoolean("glass_blur", true)) }
            SwitchRow("Glass blur", "Off gives a flat translucent fill: faster, less heat.", blur) { blur = it; blurPrefs.edit().putBoolean("glass_blur", it).apply() }
        }
    }
    Spacer(Modifier.height(Space.md))
    SettingsCard {
        CardTitle("Theme")
        val scroll = rememberScrollState()
        Row(Modifier.fadeEdges(scroll, true).horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            ThemeMode.entries.forEach { m -> Chip(choiceLabel(m.label, m == Defaults.theme), AppTheme.mode == m) { AppTheme.pickMode(m) } }
        }
    }
    Spacer(Modifier.height(Space.md))
    SettingsCard {
        CardTitle("Accent color")
        AccentPicker()
    }
    Spacer(Modifier.height(Space.md))
    SettingsCard {
        CardTitle("Terminal font")
        TermFontList()
    }
    Spacer(Modifier.height(Space.md))
    SettingsCard {
        CardTitle("Chat style")
        Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            ChatStyle.entries.sortedBy { it != Defaults.chatStyle }.forEach { st -> Chip(choiceLabel(st.label, st == Defaults.chatStyle), AppTheme.chatStyle == st) { AppTheme.pickChatStyle(st) } }
        }
        Spacer(Modifier.height(Space.lg))
        CardTitle("Chat text")
        Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            ChatText.entries.sortedBy { it != Defaults.chatText }.forEach { t -> Chip(choiceLabel(t.label, t == Defaults.chatText), AppTheme.chatText == t) { AppTheme.pickChatText(t) } }
        }
        Spacer(Modifier.height(Space.lg))
        CardTitle("Tool steps")
        Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            ToolSteps.entries.forEach { t -> Chip(choiceLabel(t.label, t == Defaults.toolSteps), AppTheme.toolSteps == t) { AppTheme.pickToolSteps(t) } }
        }
    }
    Spacer(Modifier.height(Space.md))
    SettingsCard {
        val userland = (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).userland
        var react by remember { mutableStateOf(userland.quickReactions) }
        SwitchRow("Quick reactions", "A message that needs no full answer gets an emoji or one short line. It adds about 80 tokens to each new Claude Code chat. New chats use a change.", react) { react = it; userland.quickReactions = it }
    }
}

/** The name of a block inside a Settings card. */
@Composable
internal fun CardTitle(text: String) {
    if (LocalGlassStyle.current) { Text(glassTitle(text), Modifier.padding(bottom = 8.dp), style = GlassTokens.headline, color = glassPaletteOf().label); return }
    Text(text, Modifier.padding(bottom = Space.md), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.title)
}

/**
 * The accent: the presets, then a "Custom" swatch. The hex field and the sliders show only for a custom colour:
 * after a tap on "Custom", or when the accent is no preset.
 */
@Composable
private fun AccentPicker() {
    val accent = AppTheme.accent
    val isPreset = PRESETS.any { it and 0xFFFFFF == accent and 0xFFFFFF }
    var custom by remember { mutableStateOf(!isPreset) }
    // Seven presets and the custom swatch: two rows of four, so each touch target keeps 48 dp. The default comes first.
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(Space.sm), maxItemsInEachRow = 4,
    ) {
        PRESETS.forEach { c ->
            val on = !custom && c and 0xFFFFFF == accent and 0xFFFFFF
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable { custom = false; AppTheme.pickAccent(c) }
                    .semantics { contentDescription = if (c == DEFAULT_ACCENT) "Cat orange (default)" else "Accent #${hex(c)}" },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(32.dp).clip(CircleShape).background(Color(c)), contentAlignment = Alignment.Center) {
                    if (on) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint = if (Color(c).luminanceIsLight()) Color.Black else Color.White)
                }
            }
        }
        // The custom swatch: a ring of all hues, filled with the colour once it is the custom one.
        Box(
            Modifier.size(48.dp).clip(CircleShape).clickable { custom = true }.semantics { contentDescription = "Custom accent colour" },
            contentAlignment = Alignment.Center,
        ) {
            val hues = (0..6).map { Color(android.graphics.Color.HSVToColor(floatArrayOf(it * 60f, 0.8f, 1f))) }
            Box(Modifier.size(32.dp).clip(CircleShape).background(Brush.sweepGradient(hues)), contentAlignment = Alignment.Center) {
                Box(Modifier.size(22.dp).clip(CircleShape).background(if (custom) Color(accent) else MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
                    if (custom) Icon(Icons.Rounded.Check, null, Modifier.size(14.dp), tint = if (Color(accent).luminanceIsLight()) Color.Black else Color.White)
                    else Icon(Icons.Rounded.Add, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
    androidx.compose.animation.AnimatedVisibility(
        custom,
        enter = androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(Motion.SCREEN)) + androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(Motion.SCREEN)),
        exit = androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(Motion.SMALL)) + androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(Motion.SMALL)),
    ) { CustomAccent(accent) }
}

/** The tools of a custom accent: the hex field, the wallpaper colour, and the hue, saturation and brightness sliders. */
@Composable
private fun CustomAccent(accent: Int) {
    // The hue stays when the colour goes grey, so the sliders keep their place.
    var hsv by remember { mutableStateOf(FloatArray(3).also { android.graphics.Color.colorToHSV(accent, it) }) }
    var text by remember { mutableStateOf(hex(accent)) }
    LaunchedEffect(accent) {
        val now = android.graphics.Color.HSVToColor(hsv)
        if (now and 0xFFFFFF != accent and 0xFFFFFF) hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(accent, it) }
        if (parseHex(text) != accent) text = hex(accent)
    }
    fun pickHsv(h: Float = hsv[0], s: Float = hsv[1], v: Float = hsv[2]) {
        hsv = floatArrayOf(h, s, v)
        AppTheme.pickAccent(android.graphics.Color.HSVToColor(hsv))
    }
    Column(Modifier.padding(top = Space.lg)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                text,
                { t ->
                    val clean = t.removePrefix("#").filter { it.isLetterOrDigit() }.take(6).uppercase()
                    text = clean
                    parseHex(clean)?.let { AppTheme.pickAccent(it) }
                },
                Modifier.weight(1f),
                label = { Text("Hex colour") }, prefix = { Text("#") }, singleLine = true,
                isError = text.length == 6 && parseHex(text) == null,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Ascii),
                shape = Corners.large,
            )
            // Android 12 and later: the accent of the wallpaper (Material You), picked once. Pick it again after a new wallpaper.
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                val context = androidx.compose.ui.platform.LocalContext.current
                TextButton({ AppTheme.pickAccent(context.getColor(android.R.color.system_accent1_300)) }, Modifier.padding(start = Space.xs)) { Text("Wallpaper") }
            }
        }
        val hue = (0..6).map { Color(android.graphics.Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f))) }
        val pure = Color(android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f)))
        GradientSlider("Hue", hsv[0] / 360f, hue) { pickHsv(h = it * 360f) }
        GradientSlider("Saturation", hsv[1], listOf(Color(android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], 0f, hsv[2]))), Color(android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], 1f, hsv[2]))))) { pickHsv(s = it) }
        GradientSlider("Brightness", hsv[2], listOf(Color.Black, pure)) { pickHsv(v = it) }
    }
}

private fun Color.luminanceIsLight() = (0.299f * red + 0.587f * green + 0.114f * blue) > 0.6f

/** A slider over a strip of the colours it picks from. */
@Composable
private fun GradientSlider(label: String, value: Float, colors: List<Color>, onChange: (Float) -> Unit) {
    Column(Modifier.padding(top = Space.lg)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
        Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.fillMaxWidth().padding(horizontal = Space.sm).height(16.dp).clip(Corners.pill)
                    .background(Brush.horizontalGradient(colors)).border(1.dp, MaterialTheme.colorScheme.outlineVariant, Corners.pill),
            )
            Slider(
                value, onChange, Modifier.fillMaxWidth().semantics { contentDescription = label },
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.onSurface,
                    activeTrackColor = Color.Transparent, inactiveTrackColor = Color.Transparent,
                    activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent,
                ),
            )
        }
    }
}

/** The sample line that each font row shows in its own font, when the font is here. */
private const val FONT_SAMPLE = "~/projects \u276F git status  0O 1lI {}"

/**
 * The fonts of the terminal. A row shows its name and a sample in the font. A tap on a font that is not here
 * downloads it first; the font becomes the terminal font when the download ends.
 */
@Composable
private fun TermFontList() {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var failed by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableStateOf(0) } // changes after a download, so the rows read the files again
    var all by remember { mutableStateOf(false) } // the list shows the font in use; a button shows the others
    Column {
        TermFont.entries.forEach { f ->
            if (!all && Fonts.picked != f) return@forEach
            val here = remember(f, version) { Fonts.has(context, f) }
            val busy = Fonts.loading[f] == true
            val family = remember(f, here) {
                if (!here) null else Fonts.faces(context, f)?.let { androidx.compose.ui.text.font.FontFamily(androidx.compose.ui.text.font.Typeface(it.regular)) }
            }
            val picked = Fonts.picked == f
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Corners.medium).clickable(enabled = !busy) {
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
                    Text(choiceLabel(f.label, f == Defaults.termFont), color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.body)
                    Text(
                        if (family != null) FONT_SAMPLE else "Tap to download",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small,
                        fontFamily = family ?: androidx.compose.ui.text.font.FontFamily.Monospace, maxLines = 1,
                    )
                }
                when {
                    busy -> androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    picked -> Icon(Icons.Rounded.Check, "In use", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        failed?.let { Text(it, Modifier.padding(top = Space.sm), color = MaterialTheme.colorScheme.error, fontSize = TextSize.small) }
        androidx.compose.material3.TextButton({ all = !all }) { Text(if (all) "Show fewer" else "Change font") }
        if (all) Text(
            "Free fonts (SIL Open Font License, Ubuntu Font Licence) from the Google Fonts repository. Each download is 70 to 700 KB.",
            Modifier.padding(top = Space.sm), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small,
        )
    }
}

/**
 * Appearance in the Glass style: each choice is a segmented control in its own group, with a short footer that says what it does.
 * The accent color and the chat style belong to Classic: Glass keeps its own accent and bubbles, so their group says so.
 */
@Composable
private fun GlassAppearance(onStyle: (String) -> Unit) {
    val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("meowtty", android.content.Context.MODE_PRIVATE)
    var style by remember { mutableStateOf(prefs.getString("app_style", APP_STYLE_DEFAULT) ?: APP_STYLE_DEFAULT) }
    var blur by remember { mutableStateOf(prefs.getBoolean("glass_blur", true)) }
    GlassGroup(header = "Style", footer = "Glass is built from the Apple guidelines and is the default. Material follows Material Design.") {
        row {
            Box(Modifier.padding(GlassTokens.gap)) {
                GlassSegmented(listOf("Glass", "Material"), if (style == "glass") "Glass" else "Material") { v -> style = if (v == "Glass") "glass" else "classic"; onStyle(style) }
            }
        }
        row { GlassToggleRow("Glass blur", "Off gives a flat translucent fill: faster, less heat.", blur) { blur = it; prefs.edit().putBoolean("glass_blur", it).apply() } }
    }
    GlassGroup(header = "Theme") {
        row {
            Box(Modifier.padding(GlassTokens.gap)) {
                val modes = ThemeMode.entries
                GlassSegmented(modes.map { it.label }, AppTheme.mode.label) { l -> modes.firstOrNull { it.label == l }?.let(AppTheme::pickMode) }
            }
        }
    }
    GlassGroup(header = "Chat", footer = "Compact tool steps show a run of tool calls as one line. A tap opens it.") {
        row {
            Column(Modifier.padding(GlassTokens.gap), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(glassTitle("Chat text"), Modifier.padding(start = 4.dp), style = GlassTokens.footnote, color = glassPaletteOf().secondary)
                GlassSegmented(ChatText.entries.map { it.label }, AppTheme.chatText.label) { l -> ChatText.entries.firstOrNull { it.label == l }?.let(AppTheme::pickChatText) }
                Text(glassTitle("Tool steps"), Modifier.padding(start = 4.dp, top = 4.dp), style = GlassTokens.footnote, color = glassPaletteOf().secondary)
                GlassSegmented(ToolSteps.entries.map { it.label }, AppTheme.toolSteps.label) { l -> ToolSteps.entries.firstOrNull { it.label == l }?.let(AppTheme::pickToolSteps) }
            }
        }
        row {
            val userland = (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).userland
            var react by remember { mutableStateOf(userland.quickReactions) }
            GlassToggleRow("Quick reactions", "A message that needs no full answer gets an emoji or one short line. About 80 tokens more for each new Claude Code chat.", react) { react = it; userland.quickReactions = it }
        }
    }
    GlassGroup(header = "Terminal font") { row { Box(Modifier.padding(GlassTokens.gap)) { TermFontList() } } }
    GlassGroup(header = "Material", footer = "The accent color and the chat style change the Material style only.") {
        row { Box(Modifier.padding(GlassTokens.gap)) { AccentPicker() } }
        row {
            Box(Modifier.padding(GlassTokens.gap)) {
                GlassSegmented(ChatStyle.entries.map { it.label }, AppTheme.chatStyle.label) { l -> ChatStyle.entries.firstOrNull { it.label == l }?.let(AppTheme::pickChatStyle) }
            }
        }
    }
}

/**
 * A value of [prefs] that follows changes of [key]: a screen that stays open (a bubble, the Glass shell) sees a new pick in
 * Settings at once. Was: read once with `remember`, so an open bubble kept the old style and blur (B11).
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
