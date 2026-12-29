package com.spizganed.mtty.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.spizganed.mtty.App
import com.spizganed.mtty.Notify
import com.spizganed.mtty.keys.plainWords
import com.spizganed.mtty.ui.kit.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The page of the PC [pc] wants to turn [set] (`guard`, `checkpoints`) off, or the group of agent tools [tool] on. */
class PcSettingAsk internal constructor(val req: Int, internal val tag: String, val pc: String, val set: String, val tool: String) {
    /** Its question was on screen: it needs no alert. */
    @Volatile var seen = false
}

/**
 * The `key-ask` messages with `pc-setting` of mttyd. Each waits in [asks] for a tap. The app changes nothing itself: it says yes or no,
 * to the question that [PcSettingAsk.req] and the random [PcSettingAsk.tag] name, and mttyd makes the change that it asked about.
 */
class PcSettings(private val scope: CoroutineScope, private val answer: (JSONObject) -> Unit) {
    val asks = MutableStateFlow<List<PcSettingAsk>>(emptyList())

    fun take(m: JSONObject) {
        if (m.optString("what") == "pc-gone") {
            synchronized(asks) { asks.value = asks.value.filterNot { it.req == m.optInt("gone") && it.tag == m.optString("tag") } }
            return
        }
        val a = PcSettingAsk(m.optInt("req", -1), m.optString("tag"), plainWords(m.optString("pc"), 40).ifEmpty { "PC" }, m.optString("set"), m.optString("tool"))
        if (a.set != "guard" && a.set != "checkpoints" && a.set != "tool") return send(a, JSONObject().put("ok", false).put("error", "mtty does not know this setting."))
        // Before the question shows: no yes overtakes it.
        send(a, JSONObject().put("wait", true))
        synchronized(asks) { asks.value += a }
        scope.launch { delay(WAIT_MS); end(a, "No answer on the phone.") }
    }

    private fun send(a: PcSettingAsk, o: JSONObject) = answer(o.put("t", "key-answer").put("req", a.req).put("tag", a.tag))

    /** Answers [a] once: the first of a tap and the timeout wins. */
    private fun end(a: PcSettingAsk, error: String?) {
        synchronized(asks) { if (a !in asks.value) return; asks.value -= a }
        send(a, JSONObject().put("ok", error == null).apply { if (error != null) put("error", error) })
    }

    fun allow(a: PcSettingAsk) = end(a, null)
    fun refuse(a: PcSettingAsk) = end(a, "The phone said no.")

    /** The link went down: mttyd forgot its questions. */
    fun drop() { synchronized(asks) { asks.value = emptyList() } }

    private companion object { const val WAIT_MS = 120_000L }
}

internal fun pcSettingTitle(a: PcSettingAsk) = uiTitle(when (a.set) {
    "guard" -> "Turn off Protect other folders?"
    "checkpoints" -> "Turn off File checkpoints?"
    else -> "Turn on ${groupLook(a.tool).first}?"
})

/** The oldest question of a PC about a setting, over whatever screen is open. A tap outside or Back says no. */
@Composable
internal fun PcSettingAlert() {
    val context = LocalContext.current
    val desk = (context.applicationContext as App).pcSettings
    val asks by desk.asks.collectAsState()
    val a = asks.firstOrNull() ?: return
    key(a) {
        // The question can land under a finger: Allow waits half a second.
        var armed by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { delay(500); armed = true }
        LifecycleResumeEffect(a) { a.seen = true; Notify.keyDone(context, a.req); onPauseOrDispose {} }
        UiAlert(
            { desk.refuse(a) }, { Text(pcSettingTitle(a)) },
            {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    Icon(UiIcons.Laptop, null, Modifier.size(16.dp))
                    Text(a.pc)
                }
            },
            { UiAlertButton("Allow", main = true) { if (armed) desk.allow(a) } }, { UiAlertButton("No") { desk.refuse(a) } },
        )
    }
}
