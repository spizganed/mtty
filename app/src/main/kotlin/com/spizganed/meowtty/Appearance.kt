package com.spizganed.meowtty

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Quick picks for the accent. The first is the cat orange. */
private val PRESETS = listOf(
    DEFAULT_ACCENT, 0xFFE0533D.toInt(), 0xFFE5487F.toInt(), 0xFF9C6ADE.toInt(),
    0xFF4F8DF7.toInt(), 0xFF2BB5C4.toInt(), 0xFF4CAF6A.toInt(),
)

private fun hex(argb: Int) = "%06X".format(argb and 0xFFFFFF)
private fun parseHex(s: String): Int? = s.removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16)?.let { it or 0xFF000000.toInt() }

/** Settings, Appearance: the theme and the accent colour. A change shows at once in the whole app. */
@Composable
fun AppearancePanel() {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    SectionTitle("Theme")
    val scroll = rememberScrollState()
    Row(Modifier.fadeEdges(scroll, true).horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ThemeMode.entries.forEach { m -> Chip(m.label, AppTheme.mode == m) { AppTheme.pickMode(m) } }
    }
    Text(
        when (AppTheme.mode) {
            ThemeMode.System -> "Follows the phone: OLED in dark mode, Light in light mode."
            ThemeMode.Oled -> "Pure black. It saves power on an OLED screen."
            ThemeMode.Dark -> "Dark grey surfaces, softer than pure black."
            ThemeMode.Light -> "Light surfaces. The terminal stays dark."
        },
        Modifier.padding(top = 8.dp), color = muted, fontSize = TextSize.small,
    )

    SectionTitle("Accent")
    AccentPicker()

    SectionTitle("Chat style")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChatStyle.entries.forEach { s -> Chip(s.label, AppTheme.chatStyle == s) { AppTheme.pickChatStyle(s) } }
    }
    Text(
        if (AppTheme.chatStyle == ChatStyle.Terminal) "Monospace text and square corners, like the agent in a terminal." else "Rounded bubbles.",
        Modifier.padding(top = 8.dp), color = muted, fontSize = TextSize.small,
    )

    SectionTitle("Chat text")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChatText.entries.forEach { t -> Chip(t.label, AppTheme.chatText == t) { AppTheme.pickChatText(t) } }
    }
    Text(
        if (AppTheme.chatText == ChatText.Compact) "Smaller chat text: more of the chat fits on one screen." else "The standard size of the chat text.",
        Modifier.padding(top = 8.dp), color = muted, fontSize = TextSize.small,
    )
}

@Composable
private fun AccentPicker() {
    val accent = AppTheme.accent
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

    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).clip(CircleShape).background(Color(accent)).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
        OutlinedTextField(
            text,
            { t ->
                val clean = t.removePrefix("#").filter { it.isLetterOrDigit() }.take(6).uppercase()
                text = clean
                parseHex(clean)?.let { AppTheme.pickAccent(it) }
            },
            Modifier.weight(1f).padding(start = 16.dp),
            label = { Text("Hex colour") }, prefix = { Text("#") }, singleLine = true,
            isError = text.length == 6 && parseHex(text) == null,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Ascii),
            shape = RoundedCornerShape(16.dp),
        )
        if (accent != DEFAULT_ACCENT) TextButton({ AppTheme.pickAccent(DEFAULT_ACCENT) }, Modifier.padding(start = 4.dp)) { Text("Reset") }
        // Android 12 and later: the accent of the wallpaper (Material You), picked once. Pick it again after a new wallpaper.
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val context = androidx.compose.ui.platform.LocalContext.current
            TextButton({ AppTheme.pickAccent(context.getColor(android.R.color.system_accent1_300)) }) { Text("Wallpaper") }
        }
    }

    // Seven quick picks fit a phone row with 48 dp targets.
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        PRESETS.forEach { c ->
            val on = c and 0xFFFFFF == accent and 0xFFFFFF
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable { AppTheme.pickAccent(c) }.semantics { contentDescription = "Accent #${hex(c)}" },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(36.dp).clip(CircleShape).background(Color(c)), contentAlignment = Alignment.Center) {
                    if (on) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp), tint = if (Color(c).luminanceIsLight()) Color.Black else Color.White)
                }
            }
        }
    }

    val hue = (0..6).map { Color(android.graphics.Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f))) }
    val pure = Color(android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f)))
    GradientSlider("Hue", hsv[0] / 360f, hue) { pickHsv(h = it * 360f) }
    GradientSlider("Saturation", hsv[1], listOf(Color(android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], 0f, hsv[2]))), Color(android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], 1f, hsv[2]))))) { pickHsv(s = it) }
    GradientSlider("Brightness", hsv[2], listOf(Color.Black, pure)) { pickHsv(v = it) }
}

private fun Color.luminanceIsLight() = (0.299f * red + 0.587f * green + 0.114f * blue) > 0.6f

/** A slider over a strip of the colours it picks from. */
@Composable
private fun GradientSlider(label: String, value: Float, colors: List<Color>, onChange: (Float) -> Unit) {
    Column(Modifier.padding(top = 16.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
        Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(16.dp).clip(RoundedCornerShape(50))
                    .background(Brush.horizontalGradient(colors)).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(50)),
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
