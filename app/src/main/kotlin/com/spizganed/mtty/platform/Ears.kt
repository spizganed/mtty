package com.spizganed.mtty.platform

import ai.moonshine.voice.JNI
import ai.moonshine.voice.Transcriber
import ai.moonshine.voice.TranscriberOption
import ai.moonshine.voice.TranscriptEvent
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Finds where the user starts and ends to talk, from the chance of speech in each frame. Plain logic, no Android.
 * Kept for unit test parity and guarded echo-gate helpers.
 */
internal class TurnCutter {
    enum class Event { None, Start, End }
    var talking = false
        private set
    private var hits = 0
    private var quiet = 0

    /** [ended]: the words so far end a sentence, so a short pause is enough. */
    fun feed(chance: Float, guarded: Boolean = false, ended: Boolean = false): Event {
        if (!talking) {
            hits = if (chance >= (if (guarded) GUARDED else OPEN)) hits + 1 else 0
            if (hits < (if (guarded) GUARDED_FRAMES else OPEN_FRAMES)) return Event.None
            talking = true; hits = 0; quiet = 0
            return Event.Start
        }
        quiet = if (chance < SHUT) quiet + 1 else 0
        if (quiet < (if (ended) PAUSE_ENDED else PAUSE_OPEN)) return Event.None
        talking = false; quiet = 0
        return Event.End
    }

    fun reset() { talking = false; hits = 0; quiet = 0 }

    companion object {
        /** One frame of audio: 512 samples at 16 kHz, 32 ms. */
        const val FRAME = 512
        private const val OPEN = 0.5f
        private const val SHUT = 0.35f
        private const val GUARDED = 0.8f
        private const val OPEN_FRAMES = 3
        private const val GUARDED_FRAMES = 8
        const val PAUSE_ENDED = 19
        const val PAUSE_OPEN = 40
    }
}

/** What the model wrote, as words to show. It repeats itself on less than a second of sound: the first time counts. */
internal fun tidySpeech(text: String): String {
    var words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    fun key(w: String) = w.lowercase().trim { !it.isLetterOrDigit() }
    for (n in 2..words.size / 2) {
        val head = words.take(n).map(::key)
        if (words.drop(n).withIndex().all { (i, w) -> key(w) == head[i % n] || (i == words.size - n - 1 && head[i % n].startsWith(key(w))) }) { words = words.take(n); break }
    }
    return words.joinToString(" ")
}

internal fun endsSentence(words: String) = words.trimEnd().lastOrNull() in setOf('.', '!', '?')

/**
 * The ears of voice mode and of the microphone button: one open microphone with Android hardware AEC,
 * feeding true 80 ms incremental Moonshine v2 Streaming (`small-streaming-en`) directly on the phone.
 */
class Ears(private val context: Context) {
    interface Listener {
        /** The user started to talk. */
        fun onStart() {}
        fun onWords(words: String) {}
        /** A whole turn. Blank: it was a noise. */
        fun onTurn(words: String) {}
        fun onError(why: String) {}
    }

    /** The loudness of the microphone, 0 to 1. */
    val level = MutableStateFlow(0f)
    val open = MutableStateFlow(false)
    /** The microphone stays open but hears nothing. */
    @Volatile var muted = false
    /** The phone speaks now: only clear speech interrupts it. */
    @Volatile var guarded = false

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var run: Run? = null

    fun start(listener: Listener) {
        stop()
        run = Run(listener).also { it.start() }
        open.value = true
    }

    /** Ends the turn now: its words still come ([Listener.onTurn]). */
    fun finish() { run?.cut = true }

    fun stop() { run?.live = false; run = null; open.value = false; level.value = 0f }

    private inner class Run(val listener: Listener) {
        @Volatile var live = true
        @Volatile var cut = false
        @Volatile private var startedLine = false
        @Volatile private var lastText = ""

        fun start() {
            Thread(::hear, "mtty-ears").apply { isDaemon = true }.start()
        }

        private fun tell(f: Listener.() -> Unit) { main.post { if (live) listener.f() } }

        private fun fail(why: String, e: Throwable? = null) {
            Logs.w("Ears", why, e)
            tell { onError(why) }
        }

        @SuppressLint("MissingPermission")
        private fun hear() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val engine = try { Moonshine.take(context) } catch (e: Throwable) {
                return fail("The speech model did not open.", e)
            }
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try { AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE)) } catch (_: Exception) { null }
            if (rec?.state != AudioRecord.STATE_INITIALIZED) {
                rec?.release(); Moonshine.giveBack()
                return fail("The microphone is in use or not allowed.")
            }
            val echo = runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
            val noise = runCatching { NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
            val raw = ShortArray(TurnCutter.FRAME)
            val silence = FloatArray(TurnCutter.FRAME)
            val stream = try { engine.openStream() } catch (e: Throwable) {
                rec.release(); echo?.release(); noise?.release(); Moonshine.giveBack()
                return fail("Voice does not work on this phone.", e)
            }
            val onEvent = java.util.function.Consumer<TranscriptEvent> { ev ->
                if (!live) return@Consumer
                when (ev) {
                    is TranscriptEvent.LineStarted -> {
                        startedLine = true; lastText = ""
                        tell { onStart() }
                    }
                    is TranscriptEvent.LineTextChanged -> {
                        val w = tidySpeech(ev.line.text.orEmpty())
                        if (w.isNotEmpty() && w != lastText) {
                            if (!startedLine) { startedLine = true; tell { onStart() } }
                            lastText = w
                            tell { onWords(w) }
                        }
                    }
                    is TranscriptEvent.LineCompleted -> {
                        val w = tidySpeech(ev.line.text.orEmpty())
                        startedLine = false; lastText = ""
                        tell { onTurn(w) }
                    }
                    is TranscriptEvent.Error -> fail("Voice recognition error.", ev.cause)
                }
            }
            engine.addListener(onEvent)
            try {
                engine.startStream(stream)
                rec.startRecording()
                var guardHits = 0
                while (live) {
                    var got = 0
                    while (got < raw.size && live) {
                        val n = rec.read(raw, got, raw.size - got)
                        if (n < 0) return fail("The microphone stopped.")
                        got += n
                    }
                    if (!live) break
                    val frame = FloatArray(raw.size) { if (muted) 0f else raw[it] / 32768f }
                    var sq = 0f
                    for (x in frame) sq += x * x
                    val rms = sqrt(sq / frame.size)
                    level.value = min(1f, Math.pow((rms * 12.0).coerceAtLeast(0.0), 0.65).toFloat())
                    if (cut) {
                        cut = false
                        engine.stopStream(stream)
                        if (startedLine && lastText.isNotEmpty()) {
                            val w = lastText; startedLine = false; lastText = ""
                            tell { onTurn(w) }
                        } else if (!startedLine) {
                            tell { onTurn("") }
                        }
                        if (live) engine.startStream(stream)
                        continue
                    }
                    // While Doosha speaks (guarded), require clear speech above echo floor before feeding the stream.
                    val pass = if (guarded && !startedLine) {
                        if (rms >= GUARD_RMS) guardHits++ else guardHits = 0
                        guardHits >= GUARD_FRAMES
                    } else {
                        guardHits = 0; true
                    }
                    engine.addAudio(stream, if (pass) frame else silence, RATE)
                }
            } finally {
                engine.removeListener(onEvent)
                runCatching { engine.stopStream(stream) }
                runCatching { engine.freeStream(stream) }
                Moonshine.giveBack()
                runCatching { rec.stop() }; rec.release(); echo?.release(); noise?.release()
            }
        }
    }

    private companion object {
        const val RATE = 16_000
        /** While Doosha speaks, require ~128 ms of clear speech above echo floor to barge in. */
        const val GUARD_RMS = 0.055f
        const val GUARD_FRAMES = 4
    }
}

/** The loaded Moonshine v2 Streaming model (`small-streaming-en`). Shared across voice mode and dictation; auto-releases after [KEEP_MS] idle. */
internal class Moonshine private constructor(context: Context) {
    private val transcriber = Transcriber(
        listOf(
            TranscriberOption("identify_speakers", "false"),
            TranscriberOption("vad_threshold", "0.5"),
            TranscriberOption("vad_window_duration", "0.45"),
        ),
    ).apply {
        setUpdateInterval(0.15)
        loadFromFiles(SpeechModel.dir(context).path, JNI.MOONSHINE_MODEL_ARCH_SMALL_STREAMING)
    }

    @Synchronized fun openStream(): Int = transcriber.createStream()
    @Synchronized fun startStream(stream: Int) = transcriber.startStream(stream)
    @Synchronized fun stopStream(stream: Int) = transcriber.stopStream(stream)
    @Synchronized fun freeStream(stream: Int) = transcriber.freeStream(stream)
    @Synchronized fun addAudio(stream: Int, pcm: FloatArray, rate: Int) = transcriber.addAudioToStream(stream, pcm, rate)
    fun addListener(l: java.util.function.Consumer<TranscriptEvent>) = transcriber.addListener(l)
    fun removeListener(l: java.util.function.Consumer<TranscriptEvent>) = transcriber.removeListener(l)

    companion object {
        private const val KEEP_MS = 120_000L
        private var one: Moonshine? = null
        private var users = 0
        private val main = Handler(Looper.getMainLooper())
        private val tidy = Runnable { synchronized(this) { if (users == 0) { runCatching { one?.transcriber?.close() }; one = null } } }

        fun take(context: Context): Moonshine = synchronized(this) {
            main.removeCallbacks(tidy)
            (one ?: Moonshine(context.applicationContext).also { one = it }).also { users++ }
        }

        fun giveBack() = synchronized(this) { users--; main.removeCallbacks(tidy); main.postDelayed(tidy, KEEP_MS); Unit }

        /** Releases the Moonshine recognizer immediately if no voice session is using it. */
        fun releaseIfIdle() = synchronized(this) { if (users == 0) { main.removeCallbacks(tidy); runCatching { one?.transcriber?.close() }; one = null } }
    }
}
