package com.spizganed.mtty.platform

import android.content.Context
import com.spizganed.mtty.App
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/** One program of the Linux system that plays sound now. [on]: the user hears it. [agent]: it is the program of the agent itself. */
data class SoundStream(val id: Int, val name: String, val session: String?, val agent: Boolean, val on: Boolean)

/** What mttyd says about the sound of the Linux system. [state]: off, installing, on or failed. */
data class SoundState(val state: String = "off", val error: String? = null, val list: List<SoundStream> = emptyList()) {
    companion object {
        fun from(m: JSONObject): SoundState {
            val a = m.optJSONArray("list")
            return SoundState(m.optString("state", "off"), m.optString("error").takeIf { it.isNotBlank() && !m.isNull("error") }, (0 until (a?.length() ?: 0)).map { i ->
                val o = a!!.getJSONObject(i)
                SoundStream(o.getInt("id"), o.optString("name").ifBlank { "A program" }, o.optString("session").takeIf { it.isNotBlank() && !o.isNull("session") }, o.optBoolean("agent"), o.optBoolean("on"))
            })
        }
    }
}

/**
 * The sound of the Linux system in the app. mttyd runs PulseAudio while the switch is on (Settings, Look). The program of an agent plays at
 * once; every other program starts muted, and a bar in its chat asks. What plays goes through [Limiter].
 */
class LinuxSound(private val app: App) {
    val state = MutableStateFlow(SoundState())
    private val prefs = app.getSharedPreferences("mtty", Context.MODE_PRIVATE)
    val enabled = MutableStateFlow(prefs.getBoolean(KEY, false))

    fun enable(on: Boolean) { prefs.edit().putBoolean(KEY, on).apply(); enabled.value = on }

    fun hear(s: SoundStream, on: Boolean) = app.mttyd.send("sound-set", "id" to s.id, "on" to on)

    fun install() {
        app.mttyd.onSound = { state.value = SoundState.from(it) }
        // A new mttyd knows nothing of the switch: tell it at each connect.
        app.scope.launch { combine(app.mttyd.connected, enabled) { up, on -> up to on }.collectLatest { (up, on) -> if (up) app.mttyd.send("sound-enable", "on" to on) else state.value = SoundState() } }
        app.scope.launch {
            state.map { it.state == "on" }.distinctUntilChanged().collectLatest { on ->
                if (!on) return@collectLatest
                val audio = PipeAudio(File(app.userland.root(app.userland.installed.value ?: return@collectLatest), "tmp/mtty-sound"))
                audio.start()
                try { awaitCancellation() } finally { audio.stop() }
            }
        }
    }

    private companion object { const val KEY = "linux_sound" }
}

/**
 * Keeps the sound of Linux programs at a level that cannot hurt: no sample passes [CEILING], whatever a program sends. A loud part gets
 * quieter as a whole, so it does not crackle. After silence the sound fades in. It is in the app: nothing in the Linux system can turn it off.
 */
internal class Limiter(private val channels: Int = 2, rate: Int = 48_000) {
    private var peak = 0f
    private var fade = 0f
    private val fall = Math.exp(-1.0 / (rate * RELEASE_S)).toFloat()
    private val rise = 1f / (rate * FADE_S)

    /** Silence came before the next sound. */
    fun rest() { peak = 0f; fade = 0f }

    /** Works in place on [n] bytes of 16-bit little-endian sound. */
    fun run(buf: ByteArray, n: Int) {
        val frame = channels * 2
        var at = 0
        while (at + frame <= n) {
            var top = 0f
            for (c in 0 until channels) top = maxOf(top, abs(sample(buf, at + c * 2)) / 32768f)
            peak = maxOf(top, peak * fall)
            fade = minOf(1f, fade + rise)
            val gain = (if (peak > CEILING) CEILING / peak else 1f) * fade
            for (c in 0 until channels) {
                val i = at + c * 2
                val v = (sample(buf, i) * gain).toInt()
                buf[i] = v.toByte(); buf[i + 1] = (v shr 8).toByte()
            }
            at += frame
        }
    }

    private fun sample(b: ByteArray, i: Int): Int = (b[i].toInt() and 0xff) or (b[i + 1].toInt() shl 8)

    companion object {
        /** Ours: a third of full scale, about 10 dB under what a program can send. The volume keys work on top of it. */
        const val CEILING = 0.33f
        private const val RELEASE_S = 0.4f
        private const val FADE_S = 0.15f
    }
}
