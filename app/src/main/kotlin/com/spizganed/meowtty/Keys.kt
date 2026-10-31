package com.spizganed.meowtty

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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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

/** One key of the keys row. [send] is the text it types (see [keyBytes]). [latch] is "ctrl" or "alt": the key holds for the next typed key. */
data class KeyDef(val label: String, val send: String = "", val latch: String? = null)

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
    KeyDef("/", "/"), KeyDef("@", "@"), KeyDef("|", "|"), KeyDef("~", "~"),
    KeyDef("-", "-"), KeyDef("←", "\\e[D"), KeyDef("↓", "\\e[B"), KeyDef("→", "\\e[C"),
)

const val KEYS_PER_ROW = 8

/** The keys row of the terminal tab, as the user set it. Without a saved list the defaults show. */
class KeysPrefs(private val prefs: SharedPreferences) {
    val keys = MutableStateFlow(load())

    private fun load(): List<KeyDef> = runCatching {
        val a = JSONArray(prefs.getString(KEYS, null) ?: return@runCatching null)
        (0 until a.length()).map { i ->
            a.getJSONObject(i).let { o -> KeyDef(o.getString("label"), o.optString("send"), o.optString("latch").ifEmpty { null }) }
        }
    }.getOrNull()?.takeIf { it.isNotEmpty() } ?: DEFAULT_KEYS

    fun set(list: List<KeyDef>) {
        keys.value = list
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("label", it.label).put("send", it.send).put("latch", it.latch ?: "")) }
        prefs.edit().putString(KEYS, a.toString()).apply()
    }

    fun reset() {
        keys.value = DEFAULT_KEYS
        prefs.edit().remove(KEYS).apply()
    }

    private companion object { const val KEYS = "keys.row" }
}

/** The editor of the keys row: reorder, remove, add a key with its text, or go back to the defaults. */
@Composable
fun KeysScreen(prefs: KeysPrefs, onBack: () -> Unit) {
    val list by prefs.keys.collectAsState()
    var label by remember { mutableStateOf("") }
    var send by remember { mutableStateOf("") }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    ScreenFrame("Keys row", onBack) {
        Column(Modifier.padding(horizontal = Space.lg).scrollFaded().padding(bottom = Space.xxl)) {
            Text("The row shows 8 keys in each line, in this order. Ctrl and Alt hold for the next key you type.", color = muted, fontSize = TextSize.small)
            Spacer(Modifier.height(Space.md))
            list.forEachIndexed { i, k ->
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(k.label, Modifier.width(64.dp), color = MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(
                        when (k.latch) { "ctrl" -> "Holds Ctrl"; "alt" -> "Holds Alt"; else -> k.send },
                        Modifier.weight(1f), color = muted, fontFamily = FontFamily.Monospace, fontSize = TextSize.caption, maxLines = 1,
                    )
                    IconButton({ prefs.set(list.toMutableList().apply { add(i - 1, removeAt(i)) }) }, enabled = i > 0) {
                        Icon(Icons.Rounded.KeyboardArrowUp, "Move ${k.label} up", tint = if (i > 0) MaterialTheme.colorScheme.onSurface else muted.copy(alpha = 0.3f))
                    }
                    IconButton({ prefs.set(list.toMutableList().apply { add(i + 1, removeAt(i)) }) }, enabled = i < list.lastIndex) {
                        Icon(Icons.Rounded.KeyboardArrowDown, "Move ${k.label} down", tint = if (i < list.lastIndex) MaterialTheme.colorScheme.onSurface else muted.copy(alpha = 0.3f))
                    }
                    IconButton({ prefs.set(list.filterIndexed { j, _ -> j != i }.ifEmpty { DEFAULT_KEYS }) }) {
                        Icon(Icons.Rounded.Close, "Remove ${k.label}", tint = muted)
                    }
                }
            }
            Text("Add a key", Modifier.padding(top = Space.xl, bottom = Space.sm), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            OutlinedTextField(label, { label = it.take(5) }, Modifier.fillMaxWidth(), label = { Text("Label (up to 5 characters)") }, singleLine = true)
            Spacer(Modifier.height(Space.sm))
            OutlinedTextField(
                send, { send = it }, Modifier.fillMaxWidth(), label = { Text("Text to send") }, singleLine = true,
                supportingText = { Text("\\e Escape, \\t Tab, \\r Enter, ^D Ctrl+D. Example: ^D for an end of input key.") },
            )
            Spacer(Modifier.height(Space.sm))
            Button({ prefs.set(list + KeyDef(label.trim(), send)); label = ""; send = "" }, enabled = label.isNotBlank() && send.isNotEmpty()) { Text("Add key") }
            Spacer(Modifier.height(Space.xl))
            OutlinedButton({ prefs.reset() }, enabled = list != DEFAULT_KEYS) { Text("Back to the default keys") }
        }
    }
}
