package com.spizganed.mtty.platform

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.spizganed.doosha.Engine
import com.spizganed.mtty.daemon.ChatItem
import com.spizganed.mtty.daemon.Mttyd
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlin.math.sqrt

enum class VoiceState { OFF, LOADING, LISTENING, THINKING, SPEAKING }

data class VoiceStats(
    val sttMs: Long = 0,
    val llmMs: Long = 0,
    val ttsMs: Long = 0,
    val note: String = "",
)

/**
 * In-process 48 kHz Doosha streaming TTS player with sentence queue and ~15 ms barge-in.
 * Uses USAGE_VOICE_COMMUNICATION so Android hardware AEC cancels Doosha from the mic.
 */
class DooshaStreamPlayer(private val context: Context) {
    companion object {
        private const val SR = 48000
        private const val FRAME = 3840
        private const val BUFFER = 8 * FRAME
        private val CODE_BLOCK = Regex("```[\\s\\S]*?```")
        private val OPEN_CODE = Regex("```[\\s\\S]*$")
        private val MD_LINK = Regex("\\[([^\\]]+)]\\([^)]+\\)")
        private val URL = Regex("https?://\\S+|file://\\S+")
        private val MD_NOISE = Regex("[`*_~#>]")
        private val SENT_END = Regex("[.!?\\n](?:\\s+|$)")
    }

    val ready = MutableStateFlow(false)
    val speaking = MutableStateFlow(false)
    val level = MutableStateFlow(0f)
    val loadError = MutableStateFlow<String?>(null)

    private val queue = LinkedBlockingQueue<Pair<Int, String>>()
    private val gen = AtomicInteger(0)
    private val turnStartMs = AtomicLong(0)
    @Volatile private var engine: Engine? = null
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var closed = false
    private var onFirstSound: ((Long) -> Unit)? = null
    private var onDrained: (() -> Unit)? = null
    private var spokenRawLen = 0
    private var sentAny = false

    private val worker = Thread({
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        try {
            android.util.Log.i("doosha-voice", "Loading Doosha 48 kHz engine...")
            engine = Engine(context.assets)
            ready.value = true
            android.util.Log.i("doosha-voice", "Doosha 48 kHz engine loaded OK")
        } catch (e: Throwable) {
            android.util.Log.e("doosha-voice", "Failed to load Doosha", e)
            loadError.value = "${e.javaClass.simpleName}: ${e.message ?: "Failed to load Doosha"}"
            return@Thread
        }
        val pcm = ShortArray(FRAME)
        val gap = ShortArray(3 * FRAME) // 240 ms inter-sentence pause
        while (!closed) {
            val item = try { queue.take() } catch (_: InterruptedException) { break }
            if (item.first != gen.get()) continue
            speakChunk(item.first, item.second, pcm, gap)
            if (queue.isEmpty() && item.first == gen.get()) {
                speaking.value = false
                level.value = 0f
                onDrained?.invoke()
            }
        }
        engine?.close()
        engine = null
    }, "doosha-voice").apply { isDaemon = true; start() }

    fun setCallbacks(firstSound: (Long) -> Unit, drained: () -> Unit) {
        onFirstSound = firstSound
        onDrained = drained
    }

    fun startTurn() {
        bargeIn()
        spokenRawLen = 0
        sentAny = false
        turnStartMs.set(SystemClock.elapsedRealtime())
    }

    /** Strip code blocks, URLs, and markdown noise for spoken delivery. */
    private fun cleanForSpeech(raw: String, allowIncompleteCode: Boolean): String {
        var s = CODE_BLOCK.replace(raw, " ")
        if (allowIncompleteCode) s = OPEN_CODE.replace(s, " ")
        s = MD_LINK.replace(s, "$1")
        s = URL.replace(s, " ")
        s = MD_NOISE.replace(s, "")
        return s.replace(Regex("\\s+"), " ").trim()
    }

    /** Feed cumulative assistant text as Claude streams; queues complete sentences immediately. */
    fun feedDelta(rawText: String) {
        if (!ready.value) return
        // Don't speak inside an unclosed fenced code block
        val cleaned = cleanForSpeech(rawText, allowIncompleteCode = true)
        if (cleaned.length <= spokenRawLen) return
        val tail = cleaned.substring(spokenRawLen)
        val m = SENT_END.find(tail)
        if (m != null) {
            val cut = m.range.last + 1
            val piece = tail.substring(0, cut).trim()
            spokenRawLen += cut
            if (piece.any { it.isLetterOrDigit() }) enqueue(piece)
        } else if (!sentAny && tail.length >= 65) {
            // Front-load first clause on comma/colon so first sound fires fast even on long first sentences
            val comma = tail.indexOf(", ", startIndex = 30)
            if (comma > 0) {
                val piece = tail.substring(0, comma + 1).trim()
                spokenRawLen += comma + 2
                if (piece.any { it.isLetterOrDigit() }) enqueue(piece)
            }
        }
    }

    /** Flush any remaining tail when the assistant finishes its turn. */
    fun flush(rawText: String) {
        if (!ready.value) return
        val cleaned = cleanForSpeech(rawText, allowIncompleteCode = false)
        if (cleaned.length > spokenRawLen) {
            val piece = cleaned.substring(spokenRawLen).trim()
            spokenRawLen = cleaned.length
            if (piece.any { it.isLetterOrDigit() }) enqueue(piece)
        }
        if (!sentAny && queue.isEmpty()) onDrained?.invoke()
    }

    private fun enqueue(text: String) {
        sentAny = true
        speaking.value = true
        queue.offer(gen.get() to text)
    }

    /** Stop playback in ~15 ms and drop queued sentences (barge-in). */
    fun bargeIn() {
        gen.incrementAndGet()
        queue.clear()
        speaking.value = false
        level.value = 0f
        activeTrack?.let { tr ->
            runCatching {
                tr.setVolume(0f)
                SystemClock.sleep(15)
                tr.pause()
                tr.flush()
            }
        }
    }

    private fun speakChunk(myGen: Int, text: String, pcm: ShortArray, gap: ShortArray) {
        val eng = engine ?: return
        val parts = runCatching { eng.sentences(text) }.getOrNull().orEmpty()
        if (parts.isEmpty()) return

        val attr = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val fmt = AudioFormat.Builder()
            .setSampleRate(SR)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val track = AudioTrack.Builder()
            .setAudioAttributes(attr)
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(2 * BUFFER)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (Build.VERSION.SDK_INT >= 31) track.setStartThresholdInFrames(2 * FRAME - 256)
        activeTrack = track

        var samples = 0L
        var firedFirst = false
        val tChunk = SystemClock.elapsedRealtime()
        try {
            Engine.reset(eng.handle)
            for (i in parts.indices) {
                if (myGen != gen.get() || closed) break
                if (i > 0) {
                    track.write(gap, 0, gap.size)
                    samples += gap.size
                }
                val s = parts[i]
                val ids = eng.encode(s)
                if (ids.isEmpty()) continue
                val tail = if (s.split(' ').size <= 4) 3 else 2
                if (!Engine.start(eng.handle, ids, tail, SystemClock.elapsedRealtimeNanos())) break
                while (myGen == gen.get() && !closed) {
                    val n = Engine.next(eng.handle, pcm)
                    if (n <= 0) break
                    if (track.write(pcm, 0, n) < 0) break
                    if (!firedFirst) {
                        firedFirst = true
                        onFirstSound?.invoke(SystemClock.elapsedRealtime() - tChunk)
                    }
                    // Compute RMS for UI orb pulse
                    var sq = 0.0
                    var k = 0
                    while (k < n) { val v = pcm[k] / 32768.0; sq += v * v; k += 16 }
                    level.value = min(1f, (sqrt(sq / (n / 16).coerceAtLeast(1)) * 3.5).toFloat())
                    samples += n
                    if (samples >= 2 * FRAME - 256 && track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
                }
            }
            if (myGen == gen.get() && !closed && samples > 0) {
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
                track.stop()
                val end = SystemClock.elapsedRealtime() + 1200
                while (myGen == gen.get() && !closed &&
                    (track.playbackHeadPosition.toLong() and 0xffffffffL) < samples &&
                    SystemClock.elapsedRealtime() < end
                ) {
                    SystemClock.sleep(15)
                }
            }
        } finally {
            activeTrack = null
            runCatching {
                if (myGen != gen.get()) { track.setVolume(0f); SystemClock.sleep(15) }
                track.pause(); track.flush(); track.release()
            }
        }
    }

    fun close() {
        closed = true
        bargeIn()
        worker.interrupt()
    }
}

/**
 * Full-duplex Voice Mode controller for mtty:
 * - Hands-free listen -> Claude stream-json -> sentence-streaming Doosha 48 kHz -> auto-listen
 * - Hardware AEC (VOICE_COMMUNICATION) barge-in detector while Doosha speaks
 * - Voice-mode prompt overlay sent in wireText while displayText stays clean in chat
 */
class VoiceModeController(
    private val context: Context,
    private val mttyd: Mttyd,
    private val dictation: Dictation,
) {
    companion object {
        private const val VOICE_PROMPT =
            "[Voice mode: reply in 1-3 short, natural spoken sentences. Lead with a crisp 5-12 word sentence so speech starts immediately. " +
            "Never read code blocks, diffs, file paths, or URLs aloud—put code in chat and summarize verbally. " +
            "Tolerate raw speech-to-text typos, missing punctuation, dev terms, and mid-sentence self-corrections.]\n"
    }

    val state = MutableStateFlow(VoiceState.OFF)
    val partial = MutableStateFlow("")
    val stats = MutableStateFlow(VoiceStats())
    val player = DooshaStreamPlayer(context)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var bargeThread: Thread? = null
    @Volatile private var bargeRunning = false
    private var turnSentAt = 0L
    private var sttStartAt = 0L
    private var gotFirstToken = false
    private var baselineReplies = 0
    private var streamJob: Job? = null

    init {
        player.setCallbacks(
            firstSound = { ttsMs ->
                stats.value = stats.value.copy(ttsMs = ttsMs)
                if (state.value == VoiceState.THINKING) state.value = VoiceState.SPEAKING
                startBargeInMonitor()
            },
            drained = {
                stopBargeInMonitor()
                scope.launch {
                    if (state.value == VoiceState.SPEAKING) {
                        // Assistant finished speaking -> hands-free resume listening
                        beginListening()
                    }
                }
            },
        )
    }

    fun toggle() {
        if (state.value == VoiceState.OFF) start() else stop()
    }

    fun start() {
        android.util.Log.i("doosha-voice", "start() called, state=${state.value}, ready=${player.ready.value}, err=${player.loadError.value}")
        if (state.value != VoiceState.OFF) return
        if (!player.ready.value) {
            state.value = VoiceState.LOADING
            scope.launch {
                while (!player.ready.value && player.loadError.value == null && state.value == VoiceState.LOADING) {
                    delay(80)
                }
                if (player.loadError.value != null) {
                    val err = player.loadError.value ?: "Doosha load error"
                    android.util.Log.e("doosha-voice", "start() aborted: $err")
                    android.widget.Toast.makeText(context, "Doosha: $err", android.widget.Toast.LENGTH_LONG).show()
                    stats.value = VoiceStats(note = err)
                    state.value = VoiceState.OFF
                } else if (state.value == VoiceState.LOADING) {
                    beginListening()
                }
            }
        } else {
            state.value = VoiceState.LISTENING
            beginListening()
        }
    }

    fun stop() {
        state.value = VoiceState.OFF
        partial.value = ""
        stopBargeInMonitor()
        listenWatchJob?.cancel()
        listenWatchJob = null
        streamJob?.cancel()
        streamJob = null
        dictation.stop()
        player.bargeIn()
    }

    fun interrupt() {
        if (state.value == VoiceState.SPEAKING || state.value == VoiceState.THINKING) {
            stopBargeInMonitor()
            player.bargeIn()
            beginListening()
        }
    }

    private var listenWatchJob: Job? = null

    private fun beginListening() {
        if (state.value == VoiceState.OFF) return
        android.util.Log.i("doosha-voice", "beginListening() available=${dictation.available}")
        stopBargeInMonitor()
        player.bargeIn()
        state.value = VoiceState.LISTENING
        partial.value = ""
        sttStartAt = SystemClock.elapsedRealtime()
        dictation.start(
            onText = { text, done ->
                if (state.value != VoiceState.LISTENING) return@start
                partial.value = text
                if (done && text.isNotBlank()) {
                    listenWatchJob?.cancel()
                    val sttMs = (SystemClock.elapsedRealtime() - sttStartAt).coerceAtLeast(1)
                    sendVoiceTurn(text.trim(), sttMs)
                }
            },
            onError = { err ->
                android.util.Log.w("doosha-voice", "dictation error: $err")
                if (state.value == VoiceState.LISTENING) {
                    stats.value = stats.value.copy(note = err)
                    if (err.contains("permission", ignoreCase = true)) {
                        android.widget.Toast.makeText(context, err, android.widget.Toast.LENGTH_SHORT).show()
                        state.value = VoiceState.OFF
                    }
                }
            },
        )
        // Auto-restart if Android SpeechRecognizer silently times out (ERROR_NO_MATCH / ERROR_SPEECH_TIMEOUT)
        listenWatchJob?.cancel()
        listenWatchJob = scope.launch {
            delay(500)
            while (state.value == VoiceState.LISTENING) {
                if (!dictation.listening.value) {
                    android.util.Log.i("doosha-voice", "SpeechRecognizer timed out; restarting listener")
                    delay(250)
                    if (state.value == VoiceState.LISTENING && !dictation.listening.value) {
                        beginListening()
                        return@launch
                    }
                }
                delay(250)
            }
        }
    }

    private fun sendVoiceTurn(transcript: String, sttMs: Long) {
        state.value = VoiceState.THINKING
        partial.value = transcript
        turnSentAt = SystemClock.elapsedRealtime()
        gotFirstToken = false
        stats.value = VoiceStats(sttMs = sttMs)
        baselineReplies = mttyd.chat.value.count { it is ChatItem.Reply && it.id != "live" }
        player.startTurn()

        // Send voice-mode prompt in wireText while showing clean transcript in chat UI
        mttyd.sendMessage(VOICE_PROMPT + transcript, emptyList(), transcript)

        streamJob?.cancel()
        streamJob = scope.launch {
            var lastReplyText = ""
            mttyd.chat.collect { items ->
                if (state.value != VoiceState.THINKING && state.value != VoiceState.SPEAKING) return@collect
                val settled = items.filterIsInstance<ChatItem.Reply>().filter { it.id != "live" }
                val live = items.filterIsInstance<ChatItem.Reply>().lastOrNull { it.id == "live" }
                val current = when {
                    settled.size > baselineReplies -> settled.last()
                    live != null -> live
                    else -> null
                }
                if (current != null && current.text.isNotBlank()) {
                    if (!gotFirstToken) {
                        gotFirstToken = true
                        stats.value = stats.value.copy(llmMs = SystemClock.elapsedRealtime() - turnSentAt)
                    }
                    lastReplyText = current.text
                    player.feedDelta(lastReplyText)
                }
                // Settled reply arrived -> flush remaining tail
                if (settled.size > baselineReplies && live == null) {
                    player.flush(lastReplyText)
                    streamJob?.cancel()
                }
            }
        }
    }

    /** Hardware-AEC mic watcher while Doosha speaks: interrupts in ~15 ms when user talks over her. */
    private fun startBargeInMonitor() {
        if (bargeRunning) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        bargeRunning = true
        bargeThread = Thread({
            val sr = 16000
            val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) { bargeRunning = false; return@Thread }
            val rec = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
            } catch (_: SecurityException) { bargeRunning = false; return@Thread }
            if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); bargeRunning = false; return@Thread }
            val aec = if (AcousticEchoCanceler.isAvailable()) runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull() else null
            val ns = if (NoiseSuppressor.isAvailable()) runCatching { NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull() else null
            val buf = ShortArray(320) // 20 ms
            var loudFrames = 0
            try {
                rec.startRecording()
                // Ignore first 300 ms while AEC converges
                val warmupEnd = SystemClock.elapsedRealtime() + 300
                while (bargeRunning && state.value == VoiceState.SPEAKING) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    if (SystemClock.elapsedRealtime() < warmupEnd) continue
                    var sq = 0.0
                    for (i in 0 until n) { val v = buf[i] / 32768.0; sq += v * v }
                    val rms = sqrt(sq / n)
                    if (rms > 0.085) loudFrames++ else loudFrames = (loudFrames - 1).coerceAtLeast(0)
                    if (loudFrames >= 10) { // ~200 ms sustained user speech over AEC
                        bargeRunning = false
                        scope.launch { interrupt() }
                        break
                    }
                }
            } finally {
                runCatching { rec.stop(); rec.release() }
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                bargeRunning = false
            }
        }, "mtty-barge-in").apply { isDaemon = true; start() }
    }

    private fun stopBargeInMonitor() {
        bargeRunning = false
        bargeThread?.interrupt()
        bargeThread = null
    }

    fun destroy() {
        stop()
        scope.cancel()
        player.close()
    }
}
