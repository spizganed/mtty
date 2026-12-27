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

/** One frame of audio: 512 samples at 16 kHz, 32 ms. */
private const val FRAME = 512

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

/** Nobody ends a turn with one of these. */
private val OPEN_WORDS = ("a an the and or but because cause so if then than to of in on at for with from by into about as like um uh uhm hmm mm ah er erm my your our " +
    "their his her its i we they he she is are was were be been am will would could should can may might must have has i'm it's that's there's he's she's we're they're " +
    "i'll i'd i've want wanna gonna gotta maybe also just really very which where when while who whose what how every each some any another other please hi hello hey").split(' ').toSet()
private val NUMBER_WORDS = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty " +
    "thirty forty fifty sixty seventy eighty ninety hundred thousand oh").split(' ').toSet()
private val SPELLED = Regex("(\\w-)+\\w")
private val SENTENCE_END = Regex("[.!?]\\s+")

/**
 * The quiet time in ms after [words] that ends the turn. The values come from 190 labelled recordings of `livekit/eot-bench-data` that went
 * through this recognizer: 5 % of the turns were cut off, on the recordings kept apart too. "..." and a comma mean that the user goes on.
 */
internal fun turnWaitMs(words: String): Long {
    val t = words.trim()
    val last = t.substringAfterLast(' ').lowercase().trim { !it.isLetterOrDigit() }
    return when {
        t.endsWith("...") || t.lastOrNull() in setOf('…', ',', '-', ':') || last in OPEN_WORDS -> 2_600L
        last in NUMBER_WORDS || last.any { it.isDigit() } || last.length == 1 || SPELLED.matches(last) -> 1_800L // a phone number, a name letter by letter
        t.lastOrNull() !in setOf('.', '!', '?') -> 1_400L
        t.split(SENTENCE_END).last().split(' ').size <= 2 -> 1_500L // "Yes.", "Sure.": often only the start
        else -> 1_300L
    }
}

/**
 * Says for each frame of the microphone if somebody talks, from its loudness against the noise of the room. The recognizer tells of new speech
 * 1.5 s late at the earliest, so this decides if the user is quiet.
 */
internal class VoiceGate(private val level: SpeechLevel = SpeechLevel()) {
    private var noise = 0.004f
    private var run = 0
    fun feed(rms: Float): Boolean {
        noise = if (rms > noise) minOf(rms, noise * 1.02f + 1e-6f) else rms * 0.3f + noise * 0.7f
        run = if (rms > maxOf(level.usual * SHARE, 3 * noise)) run + 1 else 0
        return run >= 3
    }
    /** A normal voice (0.03) gives 0.008. */
    private companion object { const val SHARE = 0.27f }
}

/**
 * How loud this person is at this microphone. Each line that the recognizer wrote teaches it, so a quiet voice, a loud one, a cheap headset
 * and a good one all work, and nobody sets anything up.
 */
internal class SpeechLevel {
    @Volatile var usual = NORMAL
        private set
    private var taught = false
    private val line = ArrayList<Float>()

    /** One frame while the recognizer hears speech. */
    fun frame(rms: Float) { if (line.size < LONGEST) line += rms }

    /** The line ended. [words]: it was speech, not a noise. */
    fun lineEnd(words: Boolean) {
        val l = line.sorted()
        line.clear()
        if (!words || l.size < SHORTEST) return
        // The loud syllables, not the gaps between the words.
        val loud = l[l.size * 8 / 10]
        // The first line says the most: the start value is only a guess.
        usual = (usual + (loud - usual) * if (taught) 0.4f else 0.85f).coerceIn(0.004f, 0.2f)
        taught = true
    }

    companion object {
        const val NORMAL = 0.03f
        private const val SHORTEST = 12
        private const val LONGEST = 1_000
        /** One for each microphone, for this run of the app: the next voice chat starts with what the last one learned. */
        private val known = java.util.concurrent.ConcurrentHashMap<String, SpeechLevel>()
        fun of(mic: String): SpeechLevel = known.getOrPut(mic) { SpeechLevel() }
    }
}

/**
 * Decides, while the phone speaks, if the user talks over it. [feed] gets each frame of the microphone. Once open it stays open over the
 * short gaps between words, so the recognizer gets whole words and not only their loud parts.
 */
internal class TalkOver(private val level: SpeechLevel = SpeechLevel()) {
    /** What the microphone hears of the voice of the phone, learned while it speaks. */
    private var echo = ECHO_START
    private var run = 0
    private var hold = 0

    /** The phone starts to speak: the loudspeaker can be louder now, or another one. */
    fun reset() { echo = ECHO_START; run = 0; hold = 0 }

    fun feed(rms: Float, kind: Interrupt): Boolean {
        val limit = if (kind == Interrupt.EASY) level.usual * EASY else (echo * OVER_ECHO).coerceIn(minOf(level.usual, HARD_MIN), HARD_MAX)
        run = if (rms >= limit) run + 1 else 0
        if (run >= if (kind == Interrupt.EASY) 3 else 5) hold = HOLD
        else if (hold > 0 && rms >= limit / 2) hold = HOLD
        else if (hold > 0) hold--
        // Up at once with a loud echo, down in about a second. Not while the user talks: that is no echo.
        if (hold == 0 && run == 0) echo = maxOf(rms, echo * 0.965f)
        return hold > 0
    }

    companion object {
        /** The share of the usual loudness that is enough with headphones: soft speech is two thirds of it, a breath a quarter. */
        private const val EASY = 0.43f
        private const val HARD_MIN = 0.03f
        private const val HARD_MAX = 0.11f
        private const val OVER_ECHO = 2.4f
        private const val ECHO_START = 0.05f
        /** 0.6 s, in frames of 32 ms. */
        private const val HOLD = 19
        /** The frames before it opened that the recognizer gets too: the start of the first word. */
        const val BEFORE = 10
    }
}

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
    /** What the microphone hears, for the wave of voice mode. */
    val meter = VoiceMeter()
    /** The microphone stays open but hears nothing. */
    @Volatile var muted = false
    /** The phone speaks now: only clear speech interrupts it. */
    @Volatile var guarded = false
        set(on) { if (on && !field) talkOver.reset(); field = on }
    @Volatile private var talkOver = TalkOver()
    /** The microphone that Android really uses now, for the voice log. */
    @Volatile var mic: String? = null
        private set
    @Volatile var guard = Interrupt.HARD

    /** Gets the loudness of each frame, on the audio thread. */
    @Volatile var log: VoiceLog? = null

    /** When the microphone heard a voice last (elapsedRealtime). */
    @Volatile var voiceAt = 0L
        private set

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var run: Run? = null

    fun start(listener: Listener) {
        stop()
        run = Run(listener).also { it.start() }
        open.value = true
    }

    /** Ends the turn now: its words still come ([Listener.onTurn]). */
    fun finish() { run?.cut = true }

    fun stop() { run?.live = false; run = null; open.value = false; level.value = 0f; meter.clear() }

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
            val picked = Microphones.picked(context)
            val filter = VoicePrefs.filter(context)
            Microphones.open(context, picked)
            // VOICE_COMMUNICATION has the noise filter of a phone call in it, VOICE_RECOGNITION has none.
            val source = if (filter) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
            val rec = try { AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE)) } catch (_: Exception) { null }
            if (rec?.state != AudioRecord.STATE_INITIALIZED) {
                rec?.release(); Microphones.release(context, picked); Moonshine.giveBack()
                return fail("The microphone is in use or not allowed.")
            }
            if (picked != null && !picked.call) rec.preferredDevice = picked.device
            val speech = SpeechLevel.of((picked?.key ?: "auto") + filter)
            talkOver = TalkOver(speech)
            val echo = runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
            val noise = if (filter) runCatching { NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull() else null
            val raw = ShortArray(FRAME)
            val silence = FloatArray(FRAME)
            val stream = try { engine.openStream() } catch (e: Throwable) {
                rec.release(); echo?.release(); noise?.release(); Microphones.release(context, picked); Moonshine.giveBack()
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
                        speech.lineEnd(w.any { it.isLetterOrDigit() })
                        tell { onTurn(w) }
                    }
                    is TranscriptEvent.Error -> fail("Voice recognition error.", ev.cause)
                }
            }
            engine.addListener(onEvent)
            try {
                engine.startStream(stream)
                rec.startRecording()
                mic = rec.routedDevice?.let { "${it.type}:${it.address}:${it.productName}" }
                val before = ArrayDeque<FloatArray>()
                var open = true
                val gate = VoiceGate(speech)
                val loudness = VoiceLoudness(RATE, speech)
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
                    val at = android.os.SystemClock.elapsedRealtime()
                    if (gate.feed(rms)) voiceAt = at
                    log?.frame(rms, at)
                    if (startedLine) speech.frame(rms)
                    // The frame shows over the next 32 ms, slice by slice.
                    if (!muted) loudness.feed(raw, raw.size) { i, b -> meter.put(at + i * 1000L / RATE, b) }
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
                    // While Doosha speaks, only a user who talks over it gets through, with the start of the first word.
                    val pass = !guarded || startedLine || talkOver.feed(rms, guard)
                    if (pass && !open) while (before.isNotEmpty()) engine.addAudio(stream, before.removeFirst(), RATE)
                    open = pass
                    if (pass) before.clear() else { if (before.size >= TalkOver.BEFORE) before.removeFirst(); before.addLast(frame) }
                    engine.addAudio(stream, if (pass) frame else silence, RATE)
                }
            } finally {
                engine.removeListener(onEvent)
                runCatching { engine.stopStream(stream) }
                runCatching { engine.freeStream(stream) }
                Moonshine.giveBack()
                runCatching { rec.stop() }; rec.release(); echo?.release(); noise?.release()
                Microphones.release(context, picked)
            }
        }
    }

    private companion object {
        const val RATE = 16_000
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
