package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.ui.draw.alpha
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.foundation.layout.size
import com.spizganed.mtty.term.Key as TKey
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * One key of the keys row. [send] is the text it types (see [keyBytes]). [latch] is "ctrl", "alt" or "shift": the key holds for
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
    val NAMED: Map<String, com.spizganed.mtty.term.Key> = run {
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

    /** The bytes of the combo for the program in the terminal, or null when the combo is not valid. [latched]: the modifiers that the keys row holds. */
    fun encode(t: com.spizganed.mtty.term.TermCore, combo: String, latched: Int = 0): String? {
        val parts = combo.split('+')
        val base = parts.last()
        var mods = latched
        parts.dropLast(1).forEach {
            mods = mods or when (it) {
                "ctrl" -> com.spizganed.mtty.term.Keys.CTRL; "alt" -> com.spizganed.mtty.term.Keys.ALT; "shift" -> com.spizganed.mtty.term.Keys.SHIFT; else -> 0
            }
        }
        NAMED[base]?.let { return com.spizganed.mtty.term.Keys.key(t, it, mods) }
        val c = if (base == "space") ' ' else base.singleOrNull() ?: return null
        // Shift makes the character of the shifted key, as a keyboard does: the program gets the character, not the Shift.
        val shifted = if (mods and com.spizganed.mtty.term.Keys.SHIFT != 0) {
            if (c.isLetter()) c.uppercaseChar() else PLAIN.indexOf(c).takeIf { it >= 0 }?.let { SHIFTED[it] } ?: c
        } else c
        return com.spizganed.mtty.term.Keys.text(t, shifted.code, mods and com.spizganed.mtty.term.Keys.SHIFT.inv())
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

/** What a key is for: the tray gives each kind a quiet color ([KeyCap]). */
internal enum class KeyKind { Modifier, Control, Navigation, Plain }

private val CONTROL = Regex("\\^[@-_a-z]")
private val NAVIGATION = setOf("up", "down", "left", "right", "home", "end", "pgup", "pgdn")

internal fun KeyDef.kind() = when {
    latch != null -> KeyKind.Modifier
    send == "\\e" || combo == "esc" || combo?.startsWith("ctrl+") == true || CONTROL.matches(send) -> KeyKind.Control
    combo in NAVIGATION -> KeyKind.Navigation
    else -> KeyKind.Plain
}

/** The keys a phone keyboard lacks: the first line stays in reach, the rest scrolls over it ([KeysTray]). */
val DEFAULT_KEYS = listOf(
    KeyDef("Esc", "\\e"), KeyDef("Tab", "\\t"), KeyDef("Ctrl", latch = "ctrl"), KeyDef("Alt", latch = "alt"),
    KeyDef("←", combo = "left"), KeyDef("↓", combo = "down"), KeyDef("↑", combo = "up"), KeyDef("→", combo = "right"),
    KeyDef("^C", "^C"), KeyDef("/", "/"), KeyDef("~", "~"), KeyDef("-", "-"), KeyDef("_", "_"), KeyDef("|", "|"), KeyDef("&&", "&&"),
    KeyDef("Home", combo = "home"), KeyDef("End", combo = "end"), KeyDef("PgUp", combo = "pgup"), KeyDef("PgDn", combo = "pgdn"), KeyDef("⇧Tab", "\\e[Z"),
)

/** An arrow as raw text (a row saved by an older version, or a text key) as its combo: a full screen program reads another sequence than a shell. */
private val ARROWS = mapOf("\\e[A" to "up", "\\e[B" to "down", "\\e[C" to "right", "\\e[D" to "left")
internal fun KeyDef.arrowAsCombo() = ARROWS[send]?.let { KeyDef(label, combo = it) } ?: this

/** A row saved by an older version: / ~ - _ && were buttons beside it then, so they join it. */
internal fun withSymbols(saved: List<KeyDef>) = (saved + DEFAULT_KEYS.filter { it.label in listOf("/", "~", "-", "_", "&&") }).distinct().take(MAX_KEYS)

/** Keys that repeat while held, also with modifiers: the arrows, Tab, Shift+Tab, Backspace, Del and the page keys. Ctrl, Alt, Esc, Enter and symbols do not. */
fun KeyDef.repeats() = send in REPEAT_SENDS || combo?.substringAfterLast('+') in REPEAT_COMBOS
private val REPEAT_SENDS = setOf("\\t", "\\e[Z")
private val REPEAT_COMBOS = setOf("up", "down", "left", "right", "pgup", "pgdn", "delete", "backspace")
const val KEY_REPEAT_DELAY = 400L
const val KEY_REPEAT_EVERY = 50L

const val KEYS_PER_ROW = 8
private const val KEY_HEIGHT = 44
/** The columns before [KEYS_PER_ROW] was 8: a list saved then keeps its two lines. */
private const val OLD_KEYS_PER_ROW = 9

/** The size of the keys, set in the keys editor: the columns (4 to 10) and the height of a key (32 to 56 dp). */
object KeysLayout {
    var perRow by androidx.compose.runtime.mutableIntStateOf(KEYS_PER_ROW)
    var height by androidx.compose.runtime.mutableIntStateOf(KEY_HEIGHT)
}
/** The most keys in the tray. */
const val MAX_KEYS = 24

/** The keys the editor offers, by group. */
internal val KEY_GROUPS = listOf(
    "Modifiers" to listOf(KeyDef("Ctrl", latch = "ctrl"), KeyDef("Alt", latch = "alt"), KeyDef("Shift", latch = "shift")),
    "Navigation" to listOf(
        KeyDef("←", combo = "left"), KeyDef("↓", combo = "down"), KeyDef("↑", combo = "up"), KeyDef("→", combo = "right"),
        KeyDef("Home", combo = "home"), KeyDef("End", combo = "end"), KeyDef("PgUp", combo = "pgup"), KeyDef("PgDn", combo = "pgdn"),
    ),
    "Editing" to listOf(KeyDef("Tab", "\\t"), KeyDef("⇧Tab", "\\e[Z"), KeyDef("⏎", "\\r"), KeyDef("⌫", combo = "backspace"), KeyDef("Del", combo = "delete")),
    "Control" to listOf(
        KeyDef("Esc", "\\e"), KeyDef("^C", "^C"), KeyDef("^D", "^D"), KeyDef("^Z", "^Z"), KeyDef("^L", "^L"), KeyDef("^R", "^R"),
        KeyDef("^A", "^A"), KeyDef("^E", "^E"), KeyDef("^W", "^W"), KeyDef("^U", "^U"),
    ),
    "Symbols" to listOf("/", "~", "-", "_", "|", "&&", "\\", "*", "&", ">", "<", "$", "#", "=", "'", "\"").map { KeyDef(it, if (it == "\\") "\\\\" else it) },
)

/** This list with the key at [from] moved to [to]; the others make room. */
internal fun List<KeyDef>.moved(from: Int, to: Int) = toMutableList().apply { add(to.coerceIn(0, lastIndex), removeAt(from)) }

/** The keys row of the terminal tab, as the user set it. Without a saved list the defaults show. */
class KeysPrefs(private val prefs: SharedPreferences) {
    val keys = MutableStateFlow(load())

    init {
        KeysLayout.perRow = prefs.getInt(PER_ROW, if (prefs.contains(KEYS)) OLD_KEYS_PER_ROW else KEYS_PER_ROW).coerceIn(4, 10)
        KeysLayout.height = prefs.getInt(KEY_H, KEY_HEIGHT).coerceIn(32, 56)
    }

    /** Sets the number of keys in a line and the height of a key, and saves both. */
    fun setLayout(perRow: Int, height: Int) {
        KeysLayout.perRow = perRow.coerceIn(4, 10); KeysLayout.height = height.coerceIn(32, 56)
        prefs.edit().putInt(PER_ROW, KeysLayout.perRow).putInt(KEY_H, KeysLayout.height).apply()
    }

    private fun load(): List<KeyDef> = Logs.tryLog("Keys", "read of the saved keys row") {
        val a = JSONArray(prefs.getString(KEYS, null) ?: return@tryLog null)
        (0 until a.length()).map { i ->
            a.getJSONObject(i).let { o -> KeyDef(o.getString("label"), o.optString("send"), o.optString("latch").ifEmpty { null }, o.optString("combo").ifEmpty { null }) }.arrowAsCombo()
        }
    }?.distinct()?.takeIf { it.isNotEmpty() }?.let { if (prefs.getBoolean(SYMBOLS, false)) it else withSymbols(it) } ?: DEFAULT_KEYS

    fun set(all: List<KeyDef>) {
        // Each key once: the editor grid tells the tiles apart by the key.
        val list = all.map { it.arrowAsCombo() }.distinct().take(MAX_KEYS)
        keys.value = list
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("label", it.label).put("send", it.send).put("latch", it.latch ?: "").put("combo", it.combo ?: "")) }
        prefs.edit().putString(KEYS, a.toString()).putInt(PER_ROW, KeysLayout.perRow).putBoolean(SYMBOLS, true).apply()
    }

    fun reset() {
        keys.value = DEFAULT_KEYS
        KeysLayout.perRow = KEYS_PER_ROW; KeysLayout.height = KEY_HEIGHT
        prefs.edit().remove(KEYS).remove(PER_ROW).remove(KEY_H).apply()
    }

    private companion object { const val KEYS = "keys.row"; const val PER_ROW = "keys.perRow"; const val KEY_H = "keys.height"; const val SYMBOLS = "keys.symbols" }
}

/**
 * The editor of the keys: the tray itself stays on top ([KeysTray]). A tap picks a key there: the buttons under it move or remove it, and a
 * key from the groups takes its place. With none picked, a key from the groups joins at the end.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun KeysScreen(prefs: KeysPrefs, onBack: () -> Unit) {
    val list by prefs.keys.collectAsState()
    var picked by remember { mutableStateOf<KeyDef?>(null) }
    val at = list.indexOf(picked)
    val view = androidx.compose.ui.platform.LocalView.current
    val p = uiPaletteOf()
    val room = list.size < MAX_KEYS || at >= 0
    var asking by remember { mutableStateOf(false) }
    // A key that is in the tray gets picked there, another one takes the place of the picked key or joins.
    fun put(k: KeyDef) {
        if (k in list) { picked = k; return }
        if (!room) return
        Haptic.confirm(view)
        prefs.set(if (at >= 0) list.toMutableList().also { it[at] = k } else list + k)
        picked = null
    }
    UiFrame("Terminal Keys", onBack = onBack) {
        Column(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin)) {
            KeysTray(list, onPaste = {}, onHideKeyboard = {}, shape = Corners.box, picked = picked, repeat = false) { k -> picked = if (k == picked) null else k }
            Row(Modifier.fillMaxWidth().padding(vertical = Space.sm).height(UiTokens.hit), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                if (at < 0) Text("Tap a key to change it", Modifier.fillMaxWidth(), style = UiTokens.subhead, color = p.secondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                else {
                    val cols = KeysLayout.perRow
                    @Composable fun move(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, to: Int, can: Boolean) =
                        UiIconButton(icon, label, { if (can) prefs.set(list.moved(at, to)) }, tint = if (can) p.label else p.secondary.copy(alpha = UiTokens.OFF))
                    move(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Move left", at - 1, at > 0)
                    move(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Move right", at + 1, at < list.lastIndex)
                    // The first line of keys is the lower row of the tray.
                    if (at < cols) move(Icons.Rounded.KeyboardArrowUp, "Move to the upper row", cols, list.size > cols)
                    else move(Icons.Rounded.KeyboardArrowDown, "Move to the lower row", cols - 1, true)
                    Spacer(Modifier.weight(1f))
                    UiButton("Remove", icon = UiIcons.Close, destructive = true, small = true, enabled = list.size > 1) { prefs.set(list - list[at]); picked = null }
                }
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = UiTokens.margin).scrollFaded().padding(bottom = Space.xxl)) {
            UiSwapText(list.getOrNull(at)?.let { "Replace ${it.label}" } ?: if (room) "Add a Key" else "The Tray Is Full", UiTokens.headline, p.label, Modifier.padding(start = UiTokens.margin, top = Space.xs, bottom = Space.sm))
            KEY_GROUPS.forEach { (name, keys) ->
                UiGroup(header = name) {
                    row {
                        androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth().padding(UiTokens.margin), horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                            keys.forEach { k -> KeyCap(k, Modifier.alpha(if (k in list || !room) UiTokens.OFF else 1f).size(UiTokens.rowHeight, UiTokens.hit)) { put(k) } }
                        }
                    }
                }
            }
            OwnKeys(room, if (at >= 0) "Replace" else "Add", ::put)
            UiGroup(header = "Size") {
                row { UiRow("Keys in a row", value = "${KeysLayout.perRow}", trailing = { UiStepper(KeysLayout.perRow > 4, KeysLayout.perRow < 10, { prefs.setLayout(KeysLayout.perRow - 1, KeysLayout.height) }, { prefs.setLayout(KeysLayout.perRow + 1, KeysLayout.height) }) }) }
                row { UiRow("Key height", value = "${KeysLayout.height}", trailing = { UiStepper(KeysLayout.height > 32, KeysLayout.height < 56, { prefs.setLayout(KeysLayout.perRow, KeysLayout.height - 4) }, { prefs.setLayout(KeysLayout.perRow, KeysLayout.height + 4) }) }) }
            }
            UiGroup { row { UiActionRow("Reset Keys", icon = Icons.Rounded.RestartAlt, destructive = true, enabled = list != DEFAULT_KEYS || KeysLayout.perRow != KEYS_PER_ROW || KeysLayout.height != KEY_HEIGHT) { asking = true } } }
        }
    }
    if (asking) UiAlert(
        { asking = false }, { Text("Reset Keys?") }, { Text("Your own keys and their order are lost.") },
        { UiAlertButton("Reset", destructive = true) { asking = false; picked = null; prefs.reset() } }, { UiAlertButton("Cancel", main = true) { asking = false } },
    )
}

/** The keys of your own: a combo from a PC keyboard, or a text that the key types. [verb] is the word of the button. */
@Composable
private fun OwnKeys(room: Boolean, verb: String, onKey: (KeyDef) -> Unit) {
    var open by remember { mutableStateOf<String?>(null) }
    // The combo in work: the modifiers and one key.
    var mods by remember { mutableStateOf(emptySet<String>()) }
    var base by remember { mutableStateOf<String?>(null) }
    var comboLabel by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var send by remember { mutableStateOf("") }
    var enter by remember { mutableStateOf(false) }
    val combo = base?.let { b -> (Combo.MODS.filter { it in mods } + b).joinToString("+") }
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
    UiGroup(header = "Your Own") {
        row {
            UiExpandRow("Key Combo", combo?.let { Combo.pretty(it) }, open == "combo", { open = if (open == "combo") null else "combo" }, Icons.Rounded.Keyboard) {
                Column(Modifier.padding(horizontal = UiTokens.gap).padding(bottom = UiTokens.gap), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                    ComboKeyboard(mods, base, ::pick)
                    UiField(comboLabel, { comboLabel = it.take(MAX_LABEL) }, Modifier.fillMaxWidth(), singleLine = true, enabled = combo != null, placeholder = { Text(combo?.let { "Label: ${Combo.shortLabel(it)}" } ?: "Label") })
                    UiButton(verb, Modifier.fillMaxWidth(), prominent = true, enabled = combo != null && room) {
                        val c = combo ?: return@UiButton
                        onKey(KeyDef(comboLabel.trim().ifEmpty { Combo.shortLabel(c) }, combo = c)); mods = emptySet(); base = null; comboLabel = ""
                    }
                }
            }
        }
        row {
            UiExpandRow("Text or Command", null, open == "text", { open = if (open == "text") null else "text" }, Icons.Rounded.TextFields) {
                Column(Modifier.padding(horizontal = UiTokens.gap), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                    UiField(send, { send = it }, Modifier.fillMaxWidth(), placeholder = { Text("Text to type") }, singleLine = true)
                    UiField(label, { label = it.take(MAX_LABEL) }, Modifier.fillMaxWidth(), placeholder = { Text("Label on the key") }, singleLine = true)
                }
                UiToggleRow("Press Enter after it", null, enter, info = "The key types the text and runs it at once. The text can also hold special keys: \\e is Esc, \\t is Tab, \\r is Enter and ^C is Ctrl+C.") { enter = it }
                UiButton(verb, Modifier.fillMaxWidth().padding(horizontal = UiTokens.gap).padding(bottom = UiTokens.gap), prominent = true, enabled = label.isNotBlank() && send.isNotEmpty() && room) {
                    onKey(KeyDef(label.trim(), if (enter) "$send\\r" else send)); label = ""; send = ""; enter = false
                }
            }
        }
    }
}

/** The most characters of the label of a key: more do not fit a column. */
private const val MAX_LABEL = 5

/** The shape of the keyboard inside a group. */
private val TrayShape = Corners.row

/** A PC keyboard to pick a combo from. Picked keys fill with the accent. */
@Composable
private fun ComboKeyboard(mods: Set<String>, base: String?, onKey: (String) -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(TrayShape).background(trayColor()).padding(Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Combo.LAYOUT.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xxs)) {
                row.forEach { name ->
                    val on = name in mods || name == base
                    val fill by androidx.compose.animation.animateColorAsState(if (on) uiPaletteOf().accent.copy(alpha = UiTokens.FILL) else capColor(), UiMotion.fade(), label = "cap")
                    // Wide keys (Space, Shift and the like) take more room, as on a real keyboard.
                    val wide = if (name == "space") 3f else if (name.length > 1 && !name.startsWith("f")) 1.5f else 1f
                    Box(
                        Modifier.weight(wide).height(UiTokens.hit).clip(Corners.small).background(fill).clickable { onKey(name) }
                            .semantics { contentDescription = Combo.cap(name) + if (on) ", selected" else "" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(Combo.cap(name), style = UiTokens.caption1, color = if (on) uiPaletteOf().accentText else uiPaletteOf().label, maxLines = 1)
                    }
                }
            }
        }
    }
}
