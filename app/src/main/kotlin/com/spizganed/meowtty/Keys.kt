package com.spizganed.meowtty

import androidx.compose.material.icons.rounded.Remove
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import androidx.compose.animation.core.animateFloat
import kotlin.math.roundToInt
import com.spizganed.meowtty.term.Key as TKey
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.rounded.Keyboard
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * One key of the keys row. [send] is the text it types (see [keyBytes]). [latch] is "ctrl" or "alt": the key holds for
 * the next typed key. [combo] is a key combo such as "ctrl+shift+t" (see [Combo]): the terminal encodes it at the press.
 */
data class KeyDef(val label: String, val send: String = "", val latch: String? = null, val combo: String? = null)

/**
 * A combo of up to 3 PC keys: modifiers ("ctrl", "alt", "shift") and one key, written as "ctrl+shift+t".
 * The key is a name from [NAMED] or one character of a US keyboard.
 */
object Combo {
    const val MAX_KEYS = 3
    val MODS = listOf("ctrl", "alt", "shift")

    /** The keys that are not text, by their name in a combo. */
    val NAMED: Map<String, com.spizganed.meowtty.term.Key> = run {
        mapOf(
            "esc" to TKey.ESCAPE, "tab" to TKey.TAB, "enter" to TKey.ENTER, "backspace" to TKey.BACKSPACE, "up" to TKey.UP, "down" to TKey.DOWN, "left" to TKey.LEFT,
            "right" to TKey.RIGHT, "home" to TKey.HOME, "end" to TKey.END, "pgup" to TKey.PAGE_UP, "pgdn" to TKey.PAGE_DOWN, "insert" to TKey.INSERT, "delete" to TKey.DELETE,
            "f1" to TKey.F1, "f2" to TKey.F2, "f3" to TKey.F3, "f4" to TKey.F4, "f5" to TKey.F5, "f6" to TKey.F6, "f7" to TKey.F7, "f8" to TKey.F8, "f9" to TKey.F9, "f10" to TKey.F10, "f11" to TKey.F11, "f12" to TKey.F12,
        )
    }

    /** The names on the caps of the picker and in labels. */
    private val CAPS = mapOf(
        "ctrl" to "Ctrl", "alt" to "Alt", "shift" to "Shift", "esc" to "Esc", "tab" to "Tab", "enter" to "⏎", "backspace" to "⌫",
        "up" to "↑", "down" to "↓", "left" to "←", "right" to "→", "home" to "Home", "end" to "End", "pgup" to "PgUp", "pgdn" to "PgDn",
        "insert" to "Ins", "delete" to "Del", "space" to "Space",
    )

    fun cap(name: String) = CAPS[name] ?: if (name.startsWith("f") && name.length > 1 && name.drop(1).all(Char::isDigit)) name.uppercase() else name.uppercase()

    /** The full name: "Ctrl+Shift+T". */
    fun pretty(combo: String) = combo.split('+').joinToString("+") { cap(it) }

    /** A short label for a key cap: "^⇧T", "⌥W", "^F5". */
    fun shortLabel(combo: String): String {
        val parts = combo.split('+')
        val mods = parts.dropLast(1)
        return (if ("ctrl" in mods) "^" else "") + (if ("alt" in mods) "⌥" else "") + (if ("shift" in mods) "⇧" else "") + cap(parts.last())
    }

    /** The PC keyboard of the picker, row by row. */
    val LAYOUT = listOf(
        listOf("esc") + (1..12).map { "f$it" },
        "`1234567890-=".map { it.toString() } + "backspace",
        listOf("tab") + "qwertyuiop[]\\".map { it.toString() },
        "asdfghjkl;'".map { it.toString() } + "enter",
        "zxcvbnm,./".map { it.toString() } + "up",
        listOf("ctrl", "alt", "shift", "space", "left", "down", "right"),
        listOf("home", "end", "pgup", "pgdn", "insert", "delete"),
    )

    private const val PLAIN = "`1234567890-=[]\\;',./"
    private const val SHIFTED = "~!@#$%^&*()_+{}|:\"<>?"

    /** The bytes of the combo for the program in the terminal, or null when the combo is not valid. */
    fun encode(t: com.spizganed.meowtty.term.TermCore, combo: String): String? {
        val parts = combo.split('+')
        val base = parts.last()
        var mods = 0
        parts.dropLast(1).forEach {
            mods = mods or when (it) {
                "ctrl" -> com.spizganed.meowtty.term.Keys.CTRL; "alt" -> com.spizganed.meowtty.term.Keys.ALT; "shift" -> com.spizganed.meowtty.term.Keys.SHIFT; else -> 0
            }
        }
        NAMED[base]?.let { return com.spizganed.meowtty.term.Keys.key(t, it, mods) }
        val c = if (base == "space") ' ' else base.singleOrNull() ?: return null
        // Shift makes the character of the shifted key, as a keyboard does: the program gets the character, not the Shift.
        val shifted = if (mods and com.spizganed.meowtty.term.Keys.SHIFT != 0) {
            if (c.isLetter()) c.uppercaseChar() else PLAIN.indexOf(c).takeIf { it >= 0 }?.let { SHIFTED[it] } ?: c
        } else c
        return com.spizganed.meowtty.term.Keys.text(t, shifted.code, mods and com.spizganed.meowtty.term.Keys.SHIFT.inv())
    }
}

/**
 * The bytes a key sends. `\\e` is Escape, `\\t` Tab, `\\r` Enter, `\\n` a line feed, `\\\\` a backslash. `^C` is Ctrl+C.
 * Any other text is typed as it is.
 */
fun keyBytes(send: String): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    var i = 0
    while (i < send.length) {
        val c = send[i]
        val next = send.getOrNull(i + 1)
        when {
            c == '\\' && next != null -> {
                when (next) {
                    'e' -> out.write(27)
                    't' -> out.write(9)
                    'r' -> out.write(13)
                    'n' -> out.write(10)
                    else -> out.write(next.toString().toByteArray())
                }
                i += 2
            }
            c == '^' && next != null && next.uppercaseChar() in '@'..'_' -> {
                out.write(next.uppercaseChar().code and 0x1f)
                i += 2
            }
            else -> {
                val cp = send.codePointAt(i)
                out.write(String(Character.toChars(cp)).toByteArray())
                i += Character.charCount(cp)
            }
        }
    }
    return out.toByteArray()
}

/** The keys a phone keyboard lacks: two rows of 8, like a PC keyboard. */
val DEFAULT_KEYS = listOf(
    KeyDef("Esc", "\\e"), KeyDef("Tab", "\\t"), KeyDef("⇧Tab", "\\e[Z"), KeyDef("Ctrl", latch = "ctrl"),
    KeyDef("Alt", latch = "alt"), KeyDef("^C", "^C"), KeyDef("↑", "\\e[A"), KeyDef("⏎", "\\r"),
    KeyDef("Home", combo = "home"), KeyDef("End", combo = "end"), KeyDef("PgUp", combo = "pgup"), KeyDef("PgDn", combo = "pgdn"),
    KeyDef("|", "|"), KeyDef("←", "\\e[D"), KeyDef("↓", "\\e[B"), KeyDef("→", "\\e[C"),
)

/** Keys that repeat while held: the arrows, Tab, Shift+Tab, Del and the page keys. Ctrl, Alt, Esc, Enter and symbols do not. */
fun KeyDef.repeats() = send in REPEAT_SENDS || combo in REPEAT_COMBOS
private val REPEAT_SENDS = setOf("\\e[A", "\\e[B", "\\e[C", "\\e[D", "\\t", "\\e[Z")
private val REPEAT_COMBOS = setOf("pgup", "pgdn", "delete")
const val KEY_REPEAT_DELAY = 400L
const val KEY_REPEAT_EVERY = 50L

const val KEYS_PER_ROW = 8

/** The size of the keys row, set in the keys editor: the keys in a line (4 to 10) and the height of a key (32 to 56 dp). */
object KeysLayout {
    var perRow by androidx.compose.runtime.mutableIntStateOf(KEYS_PER_ROW)
    var height by androidx.compose.runtime.mutableIntStateOf(40)
}
/** At most 3 lines of keys. */
const val MAX_KEYS = 24

/** Keys the editor offers to add, beside the defaults: more control keys, navigation and symbols. */
val EXTRA_KEYS = listOf(
    KeyDef("Home", combo = "home"), KeyDef("End", combo = "end"), KeyDef("PgUp", combo = "pgup"), KeyDef("PgDn", combo = "pgdn"),
    KeyDef("Del", combo = "delete"), KeyDef("^D", "^D"), KeyDef("^Z", "^Z"), KeyDef("^L", "^L"), KeyDef("^R", "^R"),
    KeyDef("^A", "^A"), KeyDef("^E", "^E"), KeyDef("^W", "^W"), KeyDef("\\", "\\\\"), KeyDef("_", "_"), KeyDef("*", "*"),
    KeyDef("&", "&"), KeyDef(">", ">"), KeyDef("<", "<"), KeyDef("$", "$"), KeyDef("#", "#"), KeyDef("=", "="), KeyDef("'", "'"), KeyDef("\"", "\""),
)

/** The keys row of the terminal tab, as the user set it. Without a saved list the defaults show. */
class KeysPrefs(private val prefs: SharedPreferences) {
    val keys = MutableStateFlow(load())

    init {
        KeysLayout.perRow = prefs.getInt(PER_ROW, KEYS_PER_ROW).coerceIn(4, 10)
        KeysLayout.height = prefs.getInt(KEY_H, 40).coerceIn(32, 56)
    }

    /** Sets the number of keys in a line and the height of a key, and saves both. */
    fun setLayout(perRow: Int, height: Int) {
        KeysLayout.perRow = perRow.coerceIn(4, 10); KeysLayout.height = height.coerceIn(32, 56)
        prefs.edit().putInt(PER_ROW, KeysLayout.perRow).putInt(KEY_H, KeysLayout.height).apply()
    }

    private fun load(): List<KeyDef> = runCatching {
        val a = JSONArray(prefs.getString(KEYS, null) ?: return@runCatching null)
        (0 until a.length()).map { i ->
            a.getJSONObject(i).let { o -> KeyDef(o.getString("label"), o.optString("send"), o.optString("latch").ifEmpty { null }, o.optString("combo").ifEmpty { null }) }
        }
    }.getOrNull()?.distinct()?.takeIf { it.isNotEmpty() } ?: DEFAULT_KEYS

    fun set(all: List<KeyDef>) {
        // Each key once: the editor grid tells the tiles apart by the key.
        val list = all.distinct().take(MAX_KEYS)
        keys.value = list
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("label", it.label).put("send", it.send).put("latch", it.latch ?: "").put("combo", it.combo ?: "")) }
        prefs.edit().putString(KEYS, a.toString()).apply()
    }

    fun reset() {
        keys.value = DEFAULT_KEYS
        KeysLayout.perRow = KEYS_PER_ROW; KeysLayout.height = 40
        prefs.edit().remove(KEYS).remove(PER_ROW).remove(KEY_H).apply()
    }

    private companion object { const val KEYS = "keys.row"; const val PER_ROW = "keys.perRow"; const val KEY_H = "keys.height" }
}

/**
 * The editor of the keys row, as the shortcuts editor: the row as a grid in the edit mode (drag to move, tap to
 * remove), the keys that can go in, and your own keys: a combo from a PC keyboard or a text key.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun KeysScreen(prefs: KeysPrefs, onBack: () -> Unit) {
    val list by prefs.keys.collectAsState()
    var label by remember { mutableStateOf("") }
    var send by remember { mutableStateOf("") }
    // The combo in work: the modifiers and one key.
    var mods by remember { mutableStateOf(emptySet<String>()) }
    var base by remember { mutableStateOf<String?>(null) }
    var comboLabel by remember { mutableStateOf("") }
    val combo = base?.let { b -> (Combo.MODS.filter { it in mods } + b).joinToString("+") }
    val cs = MaterialTheme.colorScheme
    val muted = cs.onSurfaceVariant
    val view = androidx.compose.ui.platform.LocalView.current
    val room = list.size < MAX_KEYS
    fun add(k: KeyDef) {
        if (!room || k in list) return
        view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
        prefs.set(list + k)
    }
    fun pick(name: String) {
        if (name in Combo.MODS) {
            val next = if (name in mods) mods - name else mods + name
            if (next.size + (if (base != null) 1 else 0) <= Combo.MAX_KEYS && next.size < Combo.MAX_KEYS) mods = next
        } else {
            base = if (base == name) null else name
            if (base != null && mods.size >= Combo.MAX_KEYS) mods = mods.take(Combo.MAX_KEYS - 1).toSet()
        }
        comboLabel = ""
    }
    if (LocalGlassStyle.current) {
        // Glass: grouped lists; the two sizes are steppers (Apple: a stepper for a small range of values).
        GlassPage("Keys row") {
            GlassGroup(footer = "Up to $MAX_KEYS keys, ${KeysLayout.perRow} a line. Drag to move, tap to remove. Ctrl and Alt hold for the next key." + if (!room) " The row is full." else "") {
                row { Box(Modifier.padding(GlassTokens.gap)) { KeyGrid(prefs) } }
            }
            GlassGroup(header = "Size") {
                row { GlassRow("Keys in a line", value = "${KeysLayout.perRow}", trailing = { GlassStepper(KeysLayout.perRow > 4, KeysLayout.perRow < 10, { prefs.setLayout(KeysLayout.perRow - 1, KeysLayout.height) }, { prefs.setLayout(KeysLayout.perRow + 1, KeysLayout.height) }) }) }
                row { GlassRow("Key height", value = "${KeysLayout.height} dp", trailing = { GlassStepper(KeysLayout.height > 32, KeysLayout.height < 56, { prefs.setLayout(KeysLayout.perRow, KeysLayout.height - 4) }, { prefs.setLayout(KeysLayout.perRow, KeysLayout.height + 4) }) }) }
            }
            val rest = (DEFAULT_KEYS + EXTRA_KEYS).filter { it !in list }
            GlassGroup(header = "Add", footer = if (rest.isEmpty()) "Every key is in the row." else "Tap a key to add it.") {
                if (rest.isNotEmpty()) row {
                    androidx.compose.foundation.layout.FlowRow(Modifier.padding(GlassTokens.gap), horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                        rest.forEach { k ->
                            Box(
                                Modifier.heightIn(min = GlassTokens.hit).widthIn(min = GlassTokens.hit).clip(androidx.compose.foundation.shape.RoundedCornerShape(GlassTokens.fieldRadius)).background(glassPaletteOf().label.copy(alpha = 0.10f))
                                    .clickable(enabled = room) { add(k) }.padding(horizontal = Space.md).semantics { contentDescription = "Add ${k.label}" },
                                contentAlignment = Alignment.Center,
                            ) { KeyFace(k.label, if (room) cs.onSurface else muted) }
                        }
                    }
                }
            }
            GlassGroup(header = "Your own key combo", footer = "Pick up to ${Combo.MAX_KEYS} keys: Ctrl, Alt or Shift, and one key. Example: Ctrl, Shift and T.") {
                row { Box(Modifier.padding(GlassTokens.gap)) { ComboKeyboard(mods, base, ::pick) } }
                row { GlassRow("Combo", value = combo?.let { Combo.pretty(it) } ?: "None") }
                row {
                    Box(Modifier.padding(GlassTokens.gap)) {
                        OutlinedTextField(comboLabel, { comboLabel = it.take(6) }, Modifier.fillMaxWidth(), singleLine = true, enabled = combo != null, placeholder = { Text(combo?.let { "Label on the key: ${Combo.shortLabel(it)}" } ?: "Label on the key") })
                    }
                }
                row {
                    GlassActionRow("Add to the row", enabled = combo != null && room) {
                        val c = combo ?: return@GlassActionRow
                        add(KeyDef(comboLabel.trim().ifEmpty { Combo.shortLabel(c) }, combo = c)); mods = emptySet(); base = null; comboLabel = ""
                    }
                }
            }
            GlassGroup(header = "Your own text key", footer = "\\e Escape, \\t Tab, \\r Enter. Example: git status\\r types the command and runs it.") {
                row { Box(Modifier.padding(GlassTokens.gap)) { OutlinedTextField(label, { label = it.take(5) }, Modifier.fillMaxWidth(), placeholder = { Text("Label (up to 5 characters)") }, singleLine = true) } }
                row { Box(Modifier.padding(GlassTokens.gap)) { OutlinedTextField(send, { send = it }, Modifier.fillMaxWidth(), placeholder = { Text("Text to send") }, singleLine = true) } }
                row { GlassActionRow("Add to the row", enabled = label.isNotBlank() && send.isNotEmpty() && room) { add(KeyDef(label.trim(), send)); label = ""; send = "" } }
            }
            GlassGroup { row { GlassActionRow("Back to the default keys", destructive = true, enabled = list != DEFAULT_KEYS) { prefs.reset() } } }
        }
        return
    }
    ScreenFrame("Keys row", onBack, icon = androidx.compose.material.icons.Icons.Rounded.Keyboard) {
        Column(Modifier.padding(horizontal = Space.lg).scrollFaded().padding(bottom = Space.xxl)) {
            Text("Up to $MAX_KEYS keys, ${KeysLayout.perRow} a line. Drag to move, tap to remove. Ctrl and Alt hold for the next key.", color = muted, fontSize = TextSize.small)
            Spacer(Modifier.height(Space.lg))
            KeyGrid(prefs)
            if (!room) Text("The row is full. Remove a key to add another.", Modifier.padding(top = Space.sm), color = muted, fontSize = TextSize.small)

            SectionTitle("Size")
            Text("Keys in a line: ${KeysLayout.perRow}", color = cs.onSurface, fontSize = TextSize.small)
            androidx.compose.material3.Slider(
                KeysLayout.perRow.toFloat(), { prefs.setLayout(it.toInt(), KeysLayout.height) }, valueRange = 4f..10f, steps = 5,
                modifier = Modifier.semantics { contentDescription = "Keys in a line" },
            )
            Text("Key height: ${KeysLayout.height} dp", color = cs.onSurface, fontSize = TextSize.small)
            androidx.compose.material3.Slider(
                KeysLayout.height.toFloat(), { prefs.setLayout(KeysLayout.perRow, it.toInt()) }, valueRange = 32f..56f,
                modifier = Modifier.semantics { contentDescription = "Key height" },
            )

            SectionTitle("Add")
            val rest = (DEFAULT_KEYS + EXTRA_KEYS).filter { it !in list }
            if (rest.isEmpty()) Text("Every key is in the row.", color = muted, fontSize = TextSize.small)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                rest.forEach { k ->
                    Box(
                        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(Corners.medium).background(cs.surface)
                            .clickable(enabled = room) { add(k) }.padding(horizontal = Space.md)
                            .semantics { contentDescription = "Add ${k.label}" },
                        contentAlignment = Alignment.Center,
                    ) { KeyFace(k.label, if (room) cs.onSurface else muted) }
                }
            }

            SectionTitle("Your own key combo")
            Text("Pick up to ${Combo.MAX_KEYS} keys: Ctrl, Alt or Shift, and one key. Example: Ctrl, Shift and T.", color = muted, fontSize = TextSize.small)
            Spacer(Modifier.height(Space.sm))
            ComboKeyboard(mods, base) { name ->
                if (name in Combo.MODS) {
                    // A modifier toggles. With a key picked, the combo keeps at most MAX_KEYS keys.
                    val next = if (name in mods) mods - name else mods + name
                    if (next.size + (if (base != null) 1 else 0) <= Combo.MAX_KEYS && next.size < Combo.MAX_KEYS) mods = next
                } else {
                    base = if (base == name) null else name
                    if (base != null && mods.size >= Combo.MAX_KEYS) mods = mods.take(Combo.MAX_KEYS - 1).toSet()
                }
                comboLabel = ""
            }
            Spacer(Modifier.height(Space.md))
            Text(combo?.let { Combo.pretty(it) } ?: "No key picked", color = if (combo != null) cs.onSurface else muted, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(Space.sm))
            OutlinedTextField(
                comboLabel, { comboLabel = it.take(6) }, Modifier.fillMaxWidth(), singleLine = true, enabled = combo != null,
                label = { Text("Label on the key") }, placeholder = { Text(combo?.let { Combo.shortLabel(it) } ?: "") },
            )
            Spacer(Modifier.height(Space.sm))
            Button({
                val c = combo ?: return@Button
                add(KeyDef(comboLabel.trim().ifEmpty { Combo.shortLabel(c) }, combo = c))
                mods = emptySet(); base = null; comboLabel = ""
            }, enabled = combo != null && room) { Text("Add to the row") }

            SectionTitle("Your own text key")
            OutlinedTextField(label, { label = it.take(5) }, Modifier.fillMaxWidth(), label = { Text("Label (up to 5 characters)") }, singleLine = true)
            Spacer(Modifier.height(Space.sm))
            OutlinedTextField(
                send, { send = it }, Modifier.fillMaxWidth(), label = { Text("Text to send") }, singleLine = true,
                supportingText = { Text("\\e Escape, \\t Tab, \\r Enter. Example: git status\\r types the command and runs it.") },
            )
            Spacer(Modifier.height(Space.sm))
            Button({ add(KeyDef(label.trim(), send)); label = ""; send = "" }, enabled = label.isNotBlank() && send.isNotEmpty() && room) { Text("Add to the row") }
            Spacer(Modifier.height(Space.xl))
            OutlinedButton({ prefs.reset() }, enabled = list != DEFAULT_KEYS) { Text("Back to the default keys") }
        }
    }
}

/** The face of a key: an icon for the arrows and Enter, else its label. */
@Composable
private fun KeyFace(label: String, ink: androidx.compose.ui.graphics.Color) {
    val icon = KEY_ICONS[label]
    if (icon != null) Icon(icon, label, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
    else Text(label, color = ink, fontSize = TextSize.small, fontWeight = FontWeight.SemiBold, maxLines = 1)
}

/**
 * The keys row in the edit mode, as the shortcut grid: the keys shake, a drag moves a key and the others make room,
 * a tap removes it. The tray and the key size match the row under the terminal.
 */
@Composable
private fun KeyGrid(prefs: KeysPrefs) {
    val cs = MaterialTheme.colorScheme
    val view = androidx.compose.ui.platform.LocalView.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val list by prefs.keys.collectAsState()
    val cap = capColor(cs.surfaceVariant)
    var dragging by remember { mutableStateOf<KeyDef?>(null) }
    var drag by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val shake = if (!Motion.reduced()) {
        androidx.compose.animation.core.rememberInfiniteTransition(label = "shake")
            .animateFloat(-1.5f, 1.5f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(140), androidx.compose.animation.core.RepeatMode.Reverse), label = "angle").value
    } else 0f
    val cols = KeysLayout.perRow
    val rows = ((list.size + cols - 1) / cols).coerceAtLeast(1)
    val gap = Space.xs
    val tileH = KeysLayout.height.dp
    Box(Modifier.fillMaxWidth().clip(Corners.large).background(cs.surface).padding(Space.sm)) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().height(tileH * rows + gap * (rows - 1))) {
            val tileW = (maxWidth - gap * (cols - 1)) / cols
            val stepX = with(density) { (tileW + gap).toPx() }
            val stepY = with(density) { (tileH + gap).toPx() }
            fun place(i: Int) = androidx.compose.ui.unit.IntOffset(((i % cols) * stepX).roundToInt(), ((i / cols) * stepY).roundToInt())
            list.forEachIndexed { i, k ->
                androidx.compose.runtime.key(k) {
                    val moving = dragging == k
                    val home by androidx.compose.animation.core.animateIntOffsetAsState(place(i), Motion.settle(), label = "key")
                    Box(
                        Modifier
                            .zIndex(if (moving) 1f else 0f)
                            .offset { if (moving) place(i) + androidx.compose.ui.unit.IntOffset(drag.x.roundToInt(), drag.y.roundToInt()) else home }
                            .size(tileW, tileH)
                            .graphicsLayer {
                                rotationZ = if (moving) 0f else if (i % 2 == 0) shake else -shake
                                val up = if (moving) 1.1f else 1f
                                scaleX = up; scaleY = up
                                shadowElevation = if (moving) 8.dp.toPx() else 0f
                                shape = Corners.medium; clip = false
                            }
                            .pointerInput(k) {
                                detectDragGestures(
                                    onDragStart = { dragging = k; drag = androidx.compose.ui.geometry.Offset.Zero; view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) },
                                    onDragEnd = { dragging = null; drag = androidx.compose.ui.geometry.Offset.Zero },
                                    onDragCancel = { dragging = null; drag = androidx.compose.ui.geometry.Offset.Zero },
                                ) { change, amount ->
                                    change.consume()
                                    drag += amount
                                    val now = prefs.keys.value
                                    val at = now.indexOf(k)
                                    // The place under the finger: the key goes there, and the others make room.
                                    val col = ((at % cols) + (drag.x / stepX).roundToInt()).coerceIn(0, cols - 1)
                                    val row = ((at / cols) + (drag.y / stepY).roundToInt()).coerceIn(0, (now.size - 1) / cols)
                                    val to = (row * cols + col).coerceIn(0, now.size - 1)
                                    if (to != at) {
                                        prefs.set(now.toMutableList().apply { add(to, removeAt(at)) })
                                        val from = place(at); val dest = place(to)
                                        drag -= androidx.compose.ui.geometry.Offset((dest.x - from.x).toFloat(), (dest.y - from.y).toFloat())
                                        view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                }
                            },
                    ) {
                        Box(
                            Modifier.fillMaxSize().clip(Corners.medium).background(cap)
                                .clickable {
                                    view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                                    prefs.set(prefs.keys.value - k)
                                }
                                .semantics { contentDescription = "Remove ${k.label}" },
                            contentAlignment = Alignment.Center,
                        ) { KeyFace(k.label, cs.onSurface) }
                        // The badge of the edit mode: minus removes the key.
                        Box(
                            Modifier.align(Alignment.TopEnd).offset(Space.xs, -Space.xs).size(16.dp).clip(androidx.compose.foundation.shape.CircleShape).background(cs.primary),
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Rounded.Remove, null, Modifier.size(12.dp), tint = cs.onPrimary) }
                    }
                }
            }
        }
    }
}

/** A PC keyboard to pick a combo from. Picked keys fill with the accent. */
@Composable
private fun ComboKeyboard(mods: Set<String>, base: String?, onKey: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(Corners.large).background(cs.surface).padding(Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Combo.LAYOUT.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xxs)) {
                row.forEach { name ->
                    val on = name in mods || name == base
                    val fill by androidx.compose.animation.animateColorAsState(if (on) cs.primary else capColor(cs.surfaceVariant), androidx.compose.animation.core.tween(Motion.SMALL), label = "cap")
                    // Wide keys (Space, Shift and the like) take more room, as on a real keyboard.
                    val wide = if (name == "space") 3f else if (name.length > 1 && !name.startsWith("f")) 1.5f else 1f
                    Box(
                        Modifier.weight(wide).height(40.dp).clip(Corners.small).background(fill).clickable { onKey(name) }
                            .semantics { contentDescription = Combo.cap(name) + if (on) ", picked" else "" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(Combo.cap(name), color = if (on) cs.onPrimary else cs.onSurface, fontSize = TextSize.caption, maxLines = 1)
                    }
                }
            }
        }
    }
}
