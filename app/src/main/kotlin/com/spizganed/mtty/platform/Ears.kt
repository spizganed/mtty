package com.spizganed.mtty.platform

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
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Finds where the user starts and ends to talk, from the chance of speech in each frame. Plain logic, no Android.
 * While the phone itself speaks ([guarded]) it takes more and surer frames, so the rest of an echo does not count as the user.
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
        /** One frame of the voice detector: 512 samples at 16 kHz, 32 ms. */
        const val FRAME = 512
        private const val OPEN = 0.5f
        private const val SHUT = 0.35f
        private const val GUARDED = 0.8f
        /** Ours: about 100 ms of speech starts a turn, 260 ms while the phone speaks. */
        private const val OPEN_FRAMES = 3
        private const val GUARDED_FRAMES = 8
        /** Ours: the pause that ends a turn, 0.6 s after a whole sentence, else 1.3 s: people stop to think in the middle of one. */
        const val PAUSE_ENDED = 19
        const val PAUSE_OPEN = 40
    }
}

/** What the model wrote, as words to show. It repeats itself on less than a second of sound: the first time counts. */
internal fun tidySpeech(text: String): String {
    var words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    fun key(w: String) = w.lowercase().trim { !it.isLetterOrDigit() }
    // The longest start that comes again right after itself, up to the end of the text.
    for (n in 2..words.size / 2) {
        val head = words.take(n).map(::key)
        if (words.drop(n).withIndex().all { (i, w) -> key(w) == head[i % n] || (i == words.size - n - 1 && head[i % n].startsWith(key(w))) }) { words = words.take(n); break }
    }
    return words.joinToString(" ")
}

internal fun endsSentence(words: String) = words.trimEnd().lastOrNull() in setOf('.', '!', '?')

/**
 * The ears of voice mode and of the microphone button: one open microphone, a voice detector, and Moonshine on the phone. The words of
 * the turn come again and again while the user talks ([Listener.onWords]), then once whole ([Listener.onTurn]).
 * Android takes the voice of the phone out of the microphone (echo canceller), so the user can talk over it.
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
        private val lock = Object()
        /** The sound of the turn so far, under [lock]. */
        private var turn = FloatArray(16_000 * 30)
        private var size = 0
        /** The turns that ended and wait for their words: the sound, and the words settled before it. */
        private val done = ArrayDeque<Pair<FloatArray, String>>()
        /** Changes at each start and end of a turn: live words of an old turn are dropped. */
        private var number = 0
        /** Words of this turn that are settled already (a long turn is read in parts). */
        private var settled = ""
        @Volatile private var shown = ""

        fun start() {
            Thread(::hear, "mtty-ears").apply { isDaemon = true }.start()
            Thread(::read, "mtty-words").apply { isDaemon = true }.start()
        }

        private fun tell(f: Listener.() -> Unit) { main.post { if (live) listener.f() } }

        private fun fail(why: String, e: Throwable? = null) {
            Logs.w("Ears", why, e)
            tell { onError(why) }
        }

        @SuppressLint("MissingPermission") // the callers ask first; a refusal is a SecurityException
        private fun hear() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val vad = try {
                Vad(context.assets, VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(model = "speech/vad.onnx", windowSize = TurnCutter.FRAME), sampleRate = RATE, numThreads = 1))
            } catch (e: Throwable) { return fail("Voice does not work on this phone.", e) }
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try { AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE)) } catch (_: Exception) { null }
            if (rec?.state != AudioRecord.STATE_INITIALIZED) { rec?.release(); vad.release(); return fail("The microphone is in use or not allowed.") }
            val echo = runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
            val noise = runCatching { NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
            val cutter = TurnCutter()
            val raw = ShortArray(TurnCutter.FRAME)
            // The sound just before the start: the first word is not cut.
            val before = ArrayDeque<FloatArray>()
            try {
                rec.startRecording()
                while (live) {
                    var got = 0
                    while (got < raw.size && live) { val n = rec.read(raw, got, raw.size - got); if (n < 0) return fail("The microphone stopped."); got += n }
                    if (!live) break
                    val frame = FloatArray(raw.size) { if (muted) 0f else raw[it] / 32768f }
                    var sq = 0f
                    for (x in frame) sq += x * x
                    val rms = sqrt(sq / frame.size)
                    level.value = min(1f, Math.pow((rms * 12.0).coerceAtLeast(0.0), 0.65).toFloat())
                    val was = cutter.talking
                    var event = cutter.feed(vad.compute(frame), guarded, endsSentence(shown))
                    if (cut) { cut = false; if (was) { cutter.reset(); event = TurnCutter.Event.End } else tell { onTurn("") } }
                    when {
                        event == TurnCutter.Event.Start -> {
                            synchronized(lock) { number++; size = 0; settled = ""; shown = ""; before.forEach(::add); add(frame); lock.notifyAll() }
                            before.clear()
                            tell { onStart() }
                        }
                        was -> synchronized(lock) { 
                            add(frame)
                            if (event == TurnCutter.Event.End) { done.addLast(turn.copyOf(size) to settled); number++; size = 0; settled = ""; shown = "" }
                            lock.notifyAll()
                        }
                        else -> { before.addLast(frame); if (before.size > PRE_FRAMES) before.removeFirst() }
                    }
                }
            } finally {
                runCatching { rec.stop() }; rec.release()
                runCatching { echo?.release() }; runCatching { noise?.release() }
                vad.release()
                synchronized(lock) { lock.notifyAll() }
            }
        }

        private fun add(f: FloatArray) {
            if (size + f.size > turn.size) turn = turn.copyOf(turn.size * 2)
            f.copyInto(turn, size); size += f.size
        }

        private fun read() {
            val model = try { Moonshine.take(context) } catch (e: Throwable) { return fail("The speech model does not load. Remove it in Settings, Look, and download it again.", e) }
            try {
                var seen = 0; var of = -1
                while (live) {
                    var end: Pair<FloatArray, String>? = null
                    var sound = FloatArray(0); var no = 0
                    synchronized(lock) {
                        // A turn that ended comes first, then new sound of the one that goes on.
                        while (live && done.isEmpty() && !(size >= LEAST && size - (if (of == number) seen else 0) >= STEP)) lock.wait(200)
                        end = done.removeFirstOrNull()
                        if (end == null) { sound = turn.copyOf(size); no = number }
                    }
                    if (!live) return
                    end?.let { (all, first) ->
                        val words = if (all.size < SHORTEST) "" else tidySpeech(model.read(all))
                        tell { onTurn(listOf(first, words).filter { it.isNotBlank() }.joinToString(" ")) }
                        return@let
                    }
                    if (end != null) continue
                    seen = sound.size; of = no
                    val words = tidySpeech(model.read(sound))
                    synchronized(lock) {
                        if (no != number) return@synchronized
                        val whole = listOf(settled, words).filter { it.isNotBlank() }.joinToString(" ")
                        shown = whole
                        tell { onWords(whole) }
                        // The model reads about 30 s at most: a long turn goes on from its last whole sentence.
                        if (sound.size > LONG && endsSentence(words)) { settled = whole; turn.copyInto(turn, 0, sound.size, size); size -= sound.size; seen = 0 }
                    }
                }
            } finally { Moonshine.giveBack() }
        }
    }

    private companion object {
        const val RATE = 16_000
        /** 0.4 s before the start. */
        const val PRE_FRAMES = 12
        /** Live words come after each 0.4 s of new sound, from the first second on. */
        const val STEP = RATE * 2 / 5
        const val LEAST = RATE
        const val SHORTEST = RATE / 2
        const val LONG = RATE * 14
    }
}

/** The loaded model. One for the app: it takes about a second and 250 MB, so it goes [KEEP_MS] after its last user. */
internal class Moonshine private constructor(context: Context) {
    private val net = OfflineRecognizer(null, OfflineRecognizerConfig(modelConfig = OfflineModelConfig(
        moonshine = OfflineMoonshineModelConfig(encoder = SpeechModel.file(context, "encoder_model.ort"), mergedDecoder = SpeechModel.file(context, "decoder_model_merged.ort")),
        tokens = SpeechModel.file(context, "tokens.txt"), numThreads = 4,
    )))

    @Synchronized fun read(sound: FloatArray): String {
        val s = net.createStream()
        try { s.acceptWaveform(sound, 16_000); net.decode(s); return net.getResult(s).text } finally { s.release() }
    }

    companion object {
        private const val KEEP_MS = 120_000L
        private var one: Moonshine? = null
        private var users = 0
        private val main = Handler(Looper.getMainLooper())
        private val tidy = Runnable { synchronized(this) { if (users == 0) { one?.net?.release(); one = null } } }

        fun take(context: Context): Moonshine = synchronized(this) {
            main.removeCallbacks(tidy)
            (one ?: Moonshine(context.applicationContext).also { one = it }).also { users++ }
        }

        fun giveBack() = synchronized(this) { users--; main.removeCallbacks(tidy); main.postDelayed(tidy, KEEP_MS); Unit }

        /** Releases the ~250 MB recognizer immediately if no voice session is using it. */
        fun releaseIfIdle() = synchronized(this) { if (users == 0) { main.removeCallbacks(tidy); one?.net?.release(); one = null } }
    }
}
