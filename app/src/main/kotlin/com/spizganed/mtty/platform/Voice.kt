package com.spizganed.mtty.platform
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow

/**
 * Dictation for the message box, with no system dialog: the speech service of the phone listens in the background,
 * and the text comes back while the user speaks. It stops after a pause in the speech, or on [stop].
 * Call every function on the main thread.
 */
class Dictation(private val context: Context) {
    val listening = MutableStateFlow(false)
    /** The loudness of the voice, 0 to 1: the mic button pulses with it. */
    val level = MutableStateFlow(0f)
    private var recognizer: SpeechRecognizer? = null

    val available get() = SpeechRecognizer.isRecognitionAvailable(context)

    /** [onText] gets the words so far ([done] false) and then the end result ([done] true). */
    fun start(onText: (text: String, done: Boolean) -> Unit, onError: (String) -> Unit) {
        stop()
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { listening.value = true }
            override fun onBeginningOfSpeech() {}
            // The value goes from about -2 (quiet) to 10 (loud).
            override fun onRmsChanged(rmsdB: Float) { level.value = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { level.value = 0f }
            override fun onError(error: Int) {
                end()
                when (error) {
                    // No words, or a pause before the first word: nothing to say.
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_CLIENT -> {}
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> onError("mtty needs the microphone permission.")
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> onError("The speech service needs the internet.")
                    else -> onError("The speech service failed (error $error).")
                }
            }
            override fun onResults(results: Bundle?) {
                words(results)?.let { onText(it, true) }
                end()
            }
            override fun onPartialResults(partialResults: Bundle?) { words(partialResults)?.let { onText(it, false) } }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
        )
        listening.value = true
    }

    /** Stops listening. The words so far still come as the end result. */
    fun stop() {
        recognizer?.stopListening()
    }

    fun destroy() {
        recognizer?.destroy()
        recognizer = null
        listening.value = false
        level.value = 0f
    }

    private fun end() {
        listening.value = false
        level.value = 0f
        recognizer?.destroy()
        recognizer = null
    }

    private fun words(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }
}

/** The prefs of Read Aloud (Settings, Chats and alerts, Voice). */
object VoicePrefs {
    /** The folder of the VITS or Piper voice for Read Aloud, in the Linux system. */
    const val TTS_DIR = "voice.ttsDir"
    const val TTS_SPEED = "voice.ttsSpeed"
}

/** The state of offline text-to-speech in mttyd (`voice-status`): [ready] is the sherpa-onnx package for Piper and VITS voices. */
data class VoiceStatus(val ready: Boolean, val installing: String?, val bytes: Long, val error: String?, val voices: List<FoundVoice> = emptyList())
/** A voice that mttyd found in the Linux system (a Doosha runtime folder). */
data class FoundVoice(val name: String, val dir: String)

/** The Read Aloud voice: the folder the user set, else the first voice that mttyd found. Empty: no voice. */
internal fun readAloudDir(prefs: android.content.SharedPreferences, status: VoiceStatus?): String =
    prefs.getString(VoicePrefs.TTS_DIR, "").orEmpty().ifEmpty { status?.voices?.firstOrNull()?.dir.orEmpty() }

/**
 * Read Aloud: mttyd speaks a text with the voice of Settings, Chats and alerts, Voice, one sentence at a time (`voice-speech`); this plays the
 * parts in order. A new text or [stop] ends the old one. [speaking] is the id of the text that plays.
 */
class Speaker(private val context: Context, private val mttyd: Mttyd) {
    val speaking = MutableStateFlow<String?>(null)
    /** The track that plays now, for [stop]. Each player thread owns its own track; [lock] guards this field and [gen]. */
    private var track: android.media.AudioTrack? = null
    private val lock = Any()
    /** Counts each [say] and [stop]: a player thread whose number is old must not touch [track] any more. */
    private var gen = 0L
    private val parts = java.util.concurrent.LinkedBlockingQueue<Pair<ByteArray, Int>>()
    private var player: Thread? = null
    @Volatile private var lastQueued = false

    init {
        mttyd.onVoiceSpeech = { m ->
            if (m.optString("id") == speaking.value) {
                if (m.has("error")) { val e = m.getString("error"); stop(); android.os.Handler(android.os.Looper.getMainLooper()).post { android.widget.Toast.makeText(context, e, android.widget.Toast.LENGTH_LONG).show() } }
                else {
                    val pcm = android.util.Base64.decode(m.optString("pcm"), android.util.Base64.NO_WRAP)
                    if (pcm.isNotEmpty()) parts.put(pcm to m.optInt("rate", 16000))
                    if (m.optBoolean("last")) lastQueued = true
                }
            }
        }
    }

    fun say(id: String, text: String, dir: String, speed: Float) {
        stop()
        speaking.value = id
        lastQueued = false
        if (!mttyd.send("voice-say", "id" to id, "text" to text, "dir" to dir, "speed" to speed)) { speaking.value = null; return }
        val myGen = synchronized(lock) { ++gen }
        player = Thread {
            var local: android.media.AudioTrack? = null
            try {
                while (speaking.value == id) {
                    val (pcm, rate) = parts.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS) ?: if (lastQueued) break else continue
                    if (local == null || local.sampleRate != rate) {
                        local?.let { old -> synchronized(lock) { if (track === old) track = null }; old.release() }
                        val fresh = android.media.AudioTrack.Builder()
                            .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                            .setAudioFormat(android.media.AudioFormat.Builder().setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build())
                            .setTransferMode(android.media.AudioTrack.MODE_STREAM).build()
                        local = fresh
                        // A newer say or a stop came while the track was built: this thread is out of date.
                        val current = synchronized(lock) { if (myGen == gen) { track = fresh; true } else false }
                        if (!current) break
                        fresh.play()
                    }
                    local.write(pcm, 0, pcm.size) // blocks until the part plays: the next part waits in the queue
                }
            } catch (_: InterruptedException) {}
            // Let the last part play out before the end, unless a newer say or a stop took over.
            val mine = local
            try {
                if (mine != null) {
                    if (synchronized(lock) { myGen == gen }) Thread.sleep(300)
                    runCatching { mine.stop() }
                }
            } catch (_: InterruptedException) {
            } finally {
                mine?.release()
                synchronized(lock) { if (track === mine) track = null }
            }
            if (speaking.value == id) speaking.value = null
        }.apply { isDaemon = true; start() }
    }

    fun stop() {
        speaking.value = null
        player?.interrupt(); player = null
        parts.clear()
        synchronized(lock) {
            gen++
            runCatching { track?.pause(); track?.flush() }
        }
    }
}

/**
 * Settings, Chats and alerts, Voice: voice mode and Read Aloud. Dictation uses the speech service of the phone. Read Aloud runs offline in the
 * Linux system: Doosha, or a folder with a VITS or Piper voice (sherpa-onnx, Apache-2.0).
 */
@androidx.compose.runtime.Composable
fun VoiceSettingsPage(mttyd: Mttyd) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = androidx.compose.runtime.remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    val status by mttyd.voiceStatus.collectAsState()
    androidx.compose.runtime.LaunchedEffect(Unit) { mttyd.send("voice-status") }
    val s = status
    // Voice mode first: the user did not find how to start it.
    val launch = remember { LaunchPrefs(prefs) }
    val voiceOn by launch.voice.collectAsState()
    UiGroup(header = "Voice mode", footer = "In a chat, tap the wave button at the end of the empty message box: you talk, the agent answers aloud, and it listens again. The microphone button next to it types what you say, with the speech service of the phone.") {
        row { UiToggleRow("Voice buttons", "The microphone and the wave button in the message box.", voiceOn, icon = androidx.compose.material.icons.Icons.Rounded.GraphicEq) { launch.setVoice(it) } }
    }
    UiGroup(header = "Speech engine", footer = "Only Piper and VITS voices need it (sherpa-onnx, Apache-2.0). Doosha runs without it. Dictation and voice mode use the speech service of the phone.") {
        row {
            UiRow(
                "Speech engine", copy = false, icon = androidx.compose.material.icons.Icons.Rounded.GraphicEq,
                detail = s?.installing ?: s?.error ?: if (s == null) "Waiting for the chat service" else if (s.ready) "Installed · ${sizeText(s.bytes)}" else "About 40 MB",
                value = if (s?.installing != null) "…" else null,
            )
        }
        if (s != null) row {
            when {
                s.installing != null -> UiRow("Installing…", enabled = false, copy = false)
                s.ready -> UiActionRow("Remove Speech Engine", icon = androidx.compose.material.icons.Icons.Rounded.Delete, destructive = true) { mttyd.send("voice-remove") }
                else -> UiActionRow("Download", icon = androidx.compose.material.icons.Icons.Rounded.Download) { mttyd.send("voice-install") }
            }
        }
    }
    var dir by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(prefs.getString(VoicePrefs.TTS_DIR, "") ?: "") }
    val speaker = (context.applicationContext as App).speaker
    val playing by speaker.speaking.collectAsState()
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { speaker.stop() } }
    val found = s?.voices.orEmpty()
    val inUse = dir.ifEmpty { found.firstOrNull()?.dir.orEmpty() }
    UiGroup(header = "Voice", footer = "The voice of voice mode and of the speaker button under a reply. Doosha runs offline in the Linux system (github.com/spizganed/doosha). Another voice is a folder: a Piper or VITS voice (one .onnx file, tokens.txt and espeak-ng-data) or a Doosha runtime folder.") {
        found.forEach { v ->
            row {
                UiRow(v.name, detail = v.dir, copy = false, icon = androidx.compose.material.icons.Icons.Rounded.RecordVoiceOver,
                    trailing = { if (inUse == v.dir) androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Check, "In use", androidx.compose.ui.Modifier.size(22.dp), tint = uiPaletteOf().accent) }) {
                    dir = v.dir; prefs.edit().putString(VoicePrefs.TTS_DIR, v.dir).apply()
                }
            }
        }
        if (found.isEmpty()) row { UiRow("No Doosha voice found", detail = "Put the Doosha runtime in ~/projects/doosha/runtime, or type a voice folder below.", copy = false, enabled = false) }
        row {
            UiField(
                dir, { dir = it.trim(); prefs.edit().putString(VoicePrefs.TTS_DIR, dir).apply() },
                androidx.compose.ui.Modifier.fillMaxWidth().padding(horizontal = UiTokens.gap, vertical = Space.sm),
                placeholder = { androidx.compose.material3.Text("Other voice folder, for example /root/voices/my-voice") }, singleLine = true,
                isError = dir.isNotEmpty() && !dir.startsWith("/"),
            )
        }
        row {
            if (playing == "test") UiActionRow("Stop", icon = androidx.compose.material.icons.Icons.Rounded.Stop) { speaker.stop() }
            else UiActionRow("Test the Voice", icon = androidx.compose.material.icons.Icons.Rounded.PlayArrow, enabled = inUse.startsWith("/")) {
                speaker.say("test", "This is the voice that reads replies aloud in mtty.", inUse, prefs.getFloat(VoicePrefs.TTS_SPEED, 1f))
            }
        }
    }
}
