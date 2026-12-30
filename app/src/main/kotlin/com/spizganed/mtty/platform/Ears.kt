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
private val OPEN_PUNCT = setOf('…', ',', '-', ':')
private val END_PUNCT = setOf('.', '!', '?', '。', '！', '？')

/**
 * The quiet time in ms after [words] that ends the turn. The values come from 190 labelled recordings of `livekit/eot-bench-data` that went
 * through this recognizer: 5 % of the turns were cut off, on the recordings kept apart too. "..." and a comma mean that the user goes on.
 */
internal fun turnWaitMs(words: String): Long {
    val t = words.trim()
    val last = t.substringAfterLast(' ').lowercase().trim { !it.isLetterOrDigit() }
    return when {
        t.endsWith("...") || t.lastOrNull() in OPEN_PUNCT || last in OPEN_WORDS -> 2_600L
        last in NUMBER_WORDS || last.any { it.isDigit() } || last.length == 1 || SPELLED.matches(last) -> 1_800L // a phone number, a name letter by letter
        t.lastOrNull() !in END_PUNCT -> 1_400L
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
    private val line = FloatArray(LONGEST)
    private var count = 0

    /** One frame while the recognizer hears speech. */
    @Synchronized fun frame(rms: Float) { if (count < LONGEST) line[count++] = rms }

    /** The line ended. [words]: it was speech, not a noise. */
    @Synchronized fun lineEnd(words: Boolean) {
        val n = count
        count = 0
        if (!words || n < SHORTEST) return
        java.util.Arrays.sort(line, 0, n)
        // The loud syllables, not the gaps between the words.
        val loud = line[n * 8 / 10]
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
 * The ears of voice mode and of the microphone button: one open microphone with the echo canceller of Android and the recognizer of
 * this build ([Stt]).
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
    /** The microphone and the model are ready: what the user says now is heard. The model takes a moment to load. */
    val open = MutableStateFlow(false)
    /** What the microphone hears, for the wave of voice mode. */
    val meter = VoiceMeter()
    /** The microphone stays open but hears nothing. */
    @Volatile var muted = false
    /** The phone speaks now: only clear speech interrupts it. */
    @Volatile var guarded = false
        set(on) { if (on && !field) talkOver.reset(); field = on }
    @Volatile private var talkOver = TalkOver()
    /** The microphone that Android really uses now. It can change while it is open. Null: none is open. */
    val using = MutableStateFlow<android.media.AudioDeviceInfo?>(null)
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
    }

    /** Ends the turn now: its words still come ([Listener.onTurn]). */
    fun finish() { run?.cut = true }

    fun stop() { run?.live = false; run = null; open.value = false; using.value = null; level.value = 0f; meter.clear() }

    private inner class Run(val listener: Listener) {
        @Volatile var live = true
        @Volatile var cut = false
        /** The recognizer is in a line. */
        @Volatile private var inLine = false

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
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val picked = Microphones.picked(context)
            val filter = VoicePrefs.filter(context)
            Microphones.open(context, picked)
            // VOICE_COMMUNICATION has the noise filter of a phone call in it, VOICE_RECOGNITION has none.
            val source = if (filter) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
            val rec = try { AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, BUFFER)) } catch (_: Exception) { null }
            if (rec?.state != AudioRecord.STATE_INITIALIZED) {
                rec?.release(); Microphones.release(context, picked)
                return fail("The microphone is in use or not allowed.")
            }
            if (picked != null && !picked.call) rec.preferredDevice = picked.device
            val speech = SpeechLevel.of((picked?.key ?: "auto") + filter)
            talkOver = TalkOver(speech)
            val echo = runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
            val noise = if (filter) runCatching { NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull() else null
            val raw = ShortArray(FRAME)
            val silence = FloatArray(FRAME)
            val quiet = ShortArray(FRAME)
            var speechAt = 0L
            val recognizer = try {
                Stt.open(context, object : Heard {
                    override fun onStart() { inLine = true; tell { onStart() } }
                    override fun onWords(words: String) = tell { onWords(words) }
                    override fun onLine(words: String) {
                        inLine = false
                        speech.lineEnd(words.any { it.isLetterOrDigit() })
                        tell { onTurn(words) }
                    }
                    override fun onFail(why: String, e: Throwable?) { if (live) fail(why, e) }
                })
            } catch (e: Throwable) {
                rec.release(); echo?.release(); noise?.release(); Microphones.release(context, picked)
                return fail("The speech model did not open.", e)
            }
            try {
                val tape = Ears.tape
                if (tape == null) rec.startRecording()
                main.post { if (live) this@Ears.open.value = true }
                fun route() { val device = rec.routedDevice; main.post { if (live) using.value = device } }
                rec.addOnRoutingChangedListener(android.media.AudioRouting.OnRoutingChangedListener { route() }, main)
                route()
                val before = ArrayDeque<FloatArray>()
                var open = true
                val gate = VoiceGate(speech)
                val bands = VoiceBands(RATE)
                while (live) {
                    var got = if (tape != null) tape(raw) else 0
                    while (got < raw.size && live) {
                        val n = rec.read(raw, got, raw.size - got)
                        if (n < 0) return fail("The microphone stopped.")
                        got += n
                    }
                    if (!live) break
                    val frame: FloatArray
                    val rms: Float
                    if (muted) {
                        frame = silence
                        rms = 0f
                    } else {
                        var sq = 0f
                        frame = FloatArray(raw.size) { i -> val v = raw[i] / 32768f; sq += v * v; v }
                        rms = sqrt(sq / frame.size)
                    }
                    val at = android.os.SystemClock.elapsedRealtime()
                    if (gate.feed(rms)) voiceAt = at
                    log?.frame(rms, at)
                    if (inLine) speech.frame(rms)
                    level.value = if (rms == 0f) 0f else min(1f, Math.pow((rms * 12.0).coerceAtLeast(0.0), 0.65).toFloat())
                    if (cut) {
                        cut = false
                        recognizer.cut()
                        continue
                    }
                    // While the voice speaks, only a user who talks over it gets through, with the start of the first word.
                    val pass = !guarded || inLine || talkOver.feed(rms, guard)
                    if (pass && !open) while (before.isNotEmpty()) recognizer.feed(before.removeFirst())
                    open = pass
                    if (pass) before.clear() else { if (before.size >= TalkOver.BEFORE) before.removeFirst(); before.addLast(frame) }
                    recognizer.feed(if (pass) frame else silence)
                    // The frame shows over the next 32 ms, slice by slice, and only speech shows: no clock, no car, no echo of the voice.
                    if (pass && !muted && recognizer.speech >= SPEECH) speechAt = at
                    bands.feed(if (at - speechAt < SPEECH_HOLD_MS) raw else quiet, raw.size, SpeechLevel.NORMAL / speech.usual) { i, b -> meter.put(at + i * 1000L / RATE, b) }
                }
            } finally {
                main.post { if (live) this@Ears.open.value = false } // the microphone went away by itself
                recognizer.close()
                runCatching { rec.stop() }; rec.release(); echo?.release(); noise?.release()
                Microphones.release(context, picked)
            }
        }
    }

    internal companion object {
        const val RATE = 16_000
        /** The voice detector is this sure, and so long a word goes on over a soft sound in it. */
        private const val SPEECH = 0.5f
        private const val SPEECH_HOLD_MS = 180L
        /** 2 s, in bytes: a phone that is busy for a moment loses no word. */
        private const val BUFFER = 2 * 2 * RATE
        /** Tests only: fills a frame in place of the microphone, at the pace of real sound, and gives its size. */
        @Volatile var tape: ((ShortArray) -> Int)? = null
    }
}
