package com.spizganed.mtty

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
class Dictation(private val context: Context) : SpeechInput {
    override val listening = MutableStateFlow(false)
    /** The loudness of the voice, 0 to 1: the mic button pulses with it. */
    override val level = MutableStateFlow(0f)
    private var recognizer: SpeechRecognizer? = null

    override val available get() = SpeechRecognizer.isRecognitionAvailable(context)

    /** [onText] gets the words so far ([done] false) and then the end result ([done] true). */
    override fun start(onText: (text: String, done: Boolean) -> Unit, onError: (String) -> Unit) {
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
    override fun stop() {
        recognizer?.stopListening()
    }

    override fun destroy() {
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

/** The two dictation engines share this face: the message box does not care which one listens. */
interface SpeechInput {
    val listening: MutableStateFlow<Boolean>
    val level: MutableStateFlow<Float>
    /** False when this engine cannot listen on this phone. */
    val available: Boolean
    fun start(onText: (text: String, done: Boolean) -> Unit, onError: (String) -> Unit)
    fun stop()
    fun destroy()
}

/** The prefs of offline speech (Settings, Voice). */
object VoicePrefs {
    /** Dictation with sherpa-onnx in the Linux system, not with the speech service of the phone. */
    const val OFFLINE = "voice.offline"
    /** The folder of the VITS or Piper voice for Read Aloud, in the Linux system. */
    const val TTS_DIR = "voice.ttsDir"
    const val TTS_SPEED = "voice.ttsSpeed"
}

/** The state of offline speech in mttyd (`voice-status`). */
data class VoiceStatus(val ready: Boolean, val installing: String?, val bytes: Long, val error: String?, val models: List<VoiceModel>, val voices: List<FoundVoice> = emptyList())
data class VoiceModel(val id: String, val label: String, val size: String, val installed: Boolean)
/** A voice that mttyd found in the Linux system (a Doosha runtime folder). */
data class FoundVoice(val name: String, val dir: String)

/** The Read Aloud voice: the folder the user set, else the first voice that mttyd found. Empty: no voice. */
internal fun readAloudDir(prefs: android.content.SharedPreferences, status: VoiceStatus?): String =
    prefs.getString(VoicePrefs.TTS_DIR, "").orEmpty().ifEmpty { status?.voices?.firstOrNull()?.dir.orEmpty() }

/**
 * Offline dictation: the app records 16 kHz mono audio and sends it to mttyd every 100 ms; sherpa-onnx in the Linux system
 * (mttyd/voice.js) sends the words back. Works with no internet. Call every function on the main thread.
 */
class OfflineDictation(private val mttyd: Mttyd) : SpeechInput {
    override val listening = MutableStateFlow(false)
    override val level = MutableStateFlow(0f)
    override val available = true
    @Volatile private var recording = false
    private var thread: Thread? = null
    private var onText: ((String, Boolean) -> Unit)? = null

    @android.annotation.SuppressLint("MissingPermission") // the chat asks for the microphone before it calls start
    override fun start(onText: (text: String, done: Boolean) -> Unit, onError: (String) -> Unit) {
        destroy()
        mttyd.onVoiceText = { text, done -> this.onText?.invoke(text, done); if (done) finish() }
        mttyd.onVoiceError = { finish(); onError(it) }
        this.onText = onText
        val rate = 16000
        val min = android.media.AudioRecord.getMinBufferSize(rate, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
        val rec = runCatching {
            android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, android.media.AudioFormat.CHANNEL_IN_MONO,
                android.media.AudioFormat.ENCODING_PCM_16BIT, maxOf(min, CHUNK * 4))
        }.getOrNull()?.takeIf { it.state == android.media.AudioRecord.STATE_INITIALIZED }
            ?: return onError("The microphone did not start.")
        if (!mttyd.send("voice-start")) { rec.release(); return }
        recording = true
        listening.value = true
        rec.startRecording()
        thread = Thread {
            val buf = ByteArray(CHUNK)
            try {
                while (recording) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    var sum = 0.0
                    for (i in 0 until n / 2) { val s = ((buf[i * 2 + 1].toInt() shl 8) or (buf[i * 2].toInt() and 0xff)).toShort().toDouble(); sum += s * s }
                    level.value = (Math.sqrt(sum / (n / 2)) / 6000.0).toFloat().coerceIn(0f, 1f)
                    mttyd.send("voice-audio", "pcm" to android.util.Base64.encodeToString(buf, 0, n, android.util.Base64.NO_WRAP))
                }
            } finally { rec.stop(); rec.release() }
            mttyd.send("voice-stop")
        }.apply { isDaemon = true; start() }
    }

    /** Stops recording. The end result comes from mttyd a moment later. */
    override fun stop() { recording = false; level.value = 0f }

    override fun destroy() { recording = false; onText = null; finish() }

    private fun finish() { listening.value = false; level.value = 0f }

    private companion object { const val CHUNK = 3200 } // 100 ms of 16 kHz 16-bit audio
}

/**
 * The microphone of voice mode: one open stream for the whole session, with the echo canceller of the phone, so the agent's
 * spoken reply does not count as the user's speech. mttyd cuts the turns (`voice-live-start`, Silero VAD and Moonshine) and
 * sends `speech` when the user starts to talk (barge-in) and `turn` with the words. While it runs the phone is in communication
 * mode on the loudspeaker: the echo canceller then knows what Read Aloud plays. Call every function on the main thread.
 */
class LiveVoice(private val context: Context, private val mttyd: Mttyd) {
    val level = MutableStateFlow(0f)
    @Volatile private var recording = false
    private var thread: Thread? = null
    private val audio = context.getSystemService(android.media.AudioManager::class.java)
    private var oldMode = android.media.AudioManager.MODE_NORMAL

    @android.annotation.SuppressLint("MissingPermission") // voice mode asks for the microphone before it opens
    fun start(onSpeech: () -> Unit, onTurn: (String) -> Unit, onError: (String) -> Unit) {
        stop()
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        mttyd.onVoiceLive = { m ->
            main.post {
                when (m.optString("ev")) {
                    "speech" -> onSpeech()
                    "turn" -> m.optString("text").takeIf { it.isNotBlank() }?.let(onTurn)
                    "error" -> { stop(); onError(m.optString("error")) }
                }
            }
        }
        val rate = 16000
        val min = android.media.AudioRecord.getMinBufferSize(rate, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
        val rec = runCatching {
            android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, android.media.AudioFormat.CHANNEL_IN_MONO,
                android.media.AudioFormat.ENCODING_PCM_16BIT, maxOf(min, CHUNK * 4))
        }.getOrNull()?.takeIf { it.state == android.media.AudioRecord.STATE_INITIALIZED } ?: return onError("The microphone did not start.")
        if (android.media.audiofx.AcousticEchoCanceler.isAvailable()) android.media.audiofx.AcousticEchoCanceler.create(rec.audioSessionId)?.enabled = true
        if (android.media.audiofx.NoiseSuppressor.isAvailable()) android.media.audiofx.NoiseSuppressor.create(rec.audioSessionId)?.enabled = true
        oldMode = audio.mode
        audio.mode = android.media.AudioManager.MODE_IN_COMMUNICATION
        if (android.os.Build.VERSION.SDK_INT >= 31) audio.availableCommunicationDevices.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let { audio.setCommunicationDevice(it) }
        else @Suppress("DEPRECATION") run { audio.isSpeakerphoneOn = true }
        if (!mttyd.send("voice-live-start")) { rec.release(); restoreAudio(); return onError("The chat service is not connected.") }
        recording = true
        rec.startRecording()
        thread = Thread {
            val buf = ByteArray(CHUNK)
            try {
                while (recording) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    var sum = 0.0
                    for (i in 0 until n / 2) { val v = ((buf[i * 2 + 1].toInt() shl 8) or (buf[i * 2].toInt() and 0xff)).toShort().toDouble(); sum += v * v }
                    level.value = (Math.sqrt(sum / (n / 2)) / 6000.0).toFloat().coerceIn(0f, 1f)
                    mttyd.send("voice-audio", "pcm" to android.util.Base64.encodeToString(buf, 0, n, android.util.Base64.NO_WRAP))
                }
            } finally { rec.stop(); rec.release() }
        }.apply { isDaemon = true; start() }
    }

    fun stop() {
        if (recording) mttyd.send("voice-live-stop")
        recording = false
        level.value = 0f
        mttyd.onVoiceLive = null
        restoreAudio()
    }

    private fun restoreAudio() {
        if (android.os.Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice() else @Suppress("DEPRECATION") run { audio.isSpeakerphoneOn = false }
        audio.mode = oldMode
    }

    private companion object { const val CHUNK = 3200 } // 100 ms of 16 kHz 16-bit audio
}

/**
 * Read Aloud: mttyd speaks a text with the voice of Settings, Voice, one sentence at a time (`voice-speech`); this plays the
 * parts in order. A new text or [stop] ends the old one. [speaking] is the id of the text that plays.
 */
class Speaker(private val context: Context, private val mttyd: Mttyd) {
    val speaking = MutableStateFlow<String?>(null)
    /** True during voice mode: the speech plays as a call, so the echo canceller of [LiveVoice] hears it as the far end. */
    @Volatile var call = false
    private var track: android.media.AudioTrack? = null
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
        player = Thread {
            try {
                while (speaking.value == id) {
                    val (pcm, rate) = parts.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS) ?: if (lastQueued) break else continue
                    val t = track?.takeIf { it.sampleRate == rate } ?: run {
                        track?.release()
                        android.media.AudioTrack.Builder()
                            .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(if (call) android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION else android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                            .setAudioFormat(android.media.AudioFormat.Builder().setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build())
                            .setTransferMode(android.media.AudioTrack.MODE_STREAM).build().also { track = it; it.play() }
                    }
                    t.write(pcm, 0, pcm.size) // blocks until the part plays: the next part waits in the queue
                }
            } catch (_: InterruptedException) {}
            // Let the last part play out before the end.
            runCatching { track?.let { Thread.sleep(300); it.stop(); it.release() } }
            track = null
            if (speaking.value == id) speaking.value = null
        }.apply { isDaemon = true; start() }
    }

    fun stop() {
        speaking.value = null
        player?.interrupt(); player = null
        parts.clear()
        runCatching { track?.pause(); track?.flush() }
    }
}

/**
 * Settings, Voice: offline speech with sherpa-onnx (Apache-2.0) in the Linux system. Dictation with a small English model
 * (a download), and Read Aloud with a voice the user picks: a folder with a VITS or Piper voice.
 */
@androidx.compose.runtime.Composable
fun VoiceSettingsPage(mttyd: Mttyd) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = androidx.compose.runtime.remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    val status by mttyd.voiceStatus.collectAsState()
    androidx.compose.runtime.LaunchedEffect(Unit) { mttyd.send("voice-status") }
    val offline = rememberPref(prefs, VoicePrefs.OFFLINE) { it.getBoolean(VoicePrefs.OFFLINE, false) }
    val s = status
    // Voice mode first: the user did not find how to start it.
    val launch = remember { LaunchPrefs(prefs) }
    val voiceOn by launch.voice.collectAsState()
    GlassGroup(header = "Voice mode", footer = "In a chat, tap the wave button at the end of the empty message box: you talk, the agent answers aloud, and it listens again. The microphone button next to it types what you say.") {
        row { GlassToggleRow("Voice buttons", "The microphone and the wave button in the message box.", voiceOn, icon = androidx.compose.material.icons.Icons.Rounded.GraphicEq) { launch.setVoice(it) } }
    }
    GlassGroup(header = "Speech to text", footer = "Offline dictation runs in the Linux system with sherpa-onnx (Apache-2.0): no internet, nothing leaves the phone. The model knows English. Without it, the speech service of the phone listens.") {
        s?.models?.forEach { m ->
            row {
                GlassRow(
                    "Speech model: ${m.label}", copy = false, icon = androidx.compose.material.icons.Icons.Rounded.GraphicEq,
                    detail = s.installing ?: s.error ?: if (m.installed) "Installed · ${sizeText(s.bytes)} with the engine" else "${m.size} and the engine (about 40 MB)",
                    value = if (s.installing != null) "…" else null,
                ) {}
            }
            row {
                when {
                    s.installing != null -> GlassRow("Installing…", enabled = false, copy = false)
                    m.installed -> GlassActionRow("Remove Offline Speech", icon = androidx.compose.material.icons.Icons.Rounded.Delete, destructive = true) {
                        prefs.edit().putBoolean(VoicePrefs.OFFLINE, false).apply(); mttyd.send("voice-remove")
                    }
                    else -> GlassActionRow("Download", icon = androidx.compose.material.icons.Icons.Rounded.Download) { mttyd.send("voice-install", "model" to m.id) }
                }
            }
        }
        if (s == null) row { GlassRow("Waiting for the chat service", enabled = false, copy = false) }
        row {
            GlassToggleRow("Use offline dictation", if (s?.ready == true) "The microphone button uses the model above." else "Download the model first.", offline && s?.ready == true, enabled = s?.ready == true,
                icon = androidx.compose.material.icons.Icons.Rounded.Mic) { prefs.edit().putBoolean(VoicePrefs.OFFLINE, it).apply() }
        }
    }
    var dir by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(prefs.getString(VoicePrefs.TTS_DIR, "") ?: "") }
    val speaker = (context.applicationContext as App).speaker
    val playing by speaker.speaking.collectAsState()
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { speaker.stop() } }
    val found = s?.voices.orEmpty()
    val inUse = dir.ifEmpty { found.firstOrNull()?.dir.orEmpty() }
    GlassGroup(header = "Voice", footer = "The voice of voice mode and of the speaker button under a reply. Doosha runs offline in the Linux system (github.com/spizganed/doosha). Another voice is a folder: a Piper or VITS voice (one .onnx file, tokens.txt and espeak-ng-data) or a Doosha runtime folder.") {
        found.forEach { v ->
            row {
                GlassRow(v.name, detail = v.dir, copy = false, icon = androidx.compose.material.icons.Icons.Rounded.RecordVoiceOver,
                    trailing = { if (inUse == v.dir) androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Check, "In use", androidx.compose.ui.Modifier.size(22.dp), tint = glassPaletteOf().accent) }) {
                    dir = v.dir; prefs.edit().putString(VoicePrefs.TTS_DIR, v.dir).apply()
                }
            }
        }
        if (found.isEmpty()) row { GlassRow("No Doosha voice found", detail = "Put the Doosha runtime in ~/projects/doosha/runtime, or type a voice folder below.", copy = false, enabled = false) }
        row {
            androidx.compose.material3.OutlinedTextField(
                dir, { dir = it.trim(); prefs.edit().putString(VoicePrefs.TTS_DIR, dir).apply() },
                androidx.compose.ui.Modifier.fillMaxWidth().padding(horizontal = GlassTokens.gap, vertical = Space.sm),
                placeholder = { androidx.compose.material3.Text("Other voice folder, for example /root/voices/my-voice") }, singleLine = true,
                isError = dir.isNotEmpty() && !dir.startsWith("/"),
            )
        }
        row {
            if (playing == "test") GlassActionRow("Stop", icon = androidx.compose.material.icons.Icons.Rounded.Stop) { speaker.stop() }
            else GlassActionRow("Test the Voice", icon = androidx.compose.material.icons.Icons.Rounded.PlayArrow, enabled = inUse.startsWith("/")) {
                speaker.say("test", "This is the voice that reads replies aloud in mtty.", inUse, prefs.getFloat(VoicePrefs.TTS_SPEED, 1f))
            }
        }
    }
}
