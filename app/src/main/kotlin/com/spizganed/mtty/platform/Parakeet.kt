package com.spizganed.mtty.platform

import android.content.Context
import android.os.Process
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/** Where speech starts, pauses and ends, from the voice probability of each frame (32 ms). */
internal class SpeechEdges(private val end: Int = END) {
    enum class Edge { START, PAUSE, END }
    var open = false
        private set
    private var loud = 0
    private var quiet = 0
    /** Open, but nobody talked for a moment. */
    val pausing get() = quiet >= PAUSE

    fun feed(voice: Float): Edge? {
        if (!open) {
            loud = if (voice >= ON) loud + 1 else 0
            if (loud < START) return null
            open = true; quiet = 0
            return Edge.START
        }
        if (voice >= OFF) { quiet = 0; return null }
        return when (++quiet) {
            PAUSE -> Edge.PAUSE
            end -> { reset(); Edge.END }
            else -> null
        }
    }

    fun reset() { open = false; loud = 0; quiet = 0 }

    companion object {
        private const val ON = 0.6f
        private const val OFF = 0.5f
        const val START = 3
        /** The last pass can start here: when the pause goes on, the words are ready at [END]. */
        const val PAUSE = 8
        const val END = 14
    }
}

/**
 * The place to cut [n] samples of a long line: the middle of the quietest 0.2 s between [from] and [to], so no word is cut in two
 * where the speaker leaves any gap.
 */
internal fun quietCut(pcm: FloatArray, from: Int, to: Int): Int {
    val w = Ears.RATE / 5
    var sum = 0.0
    for (i in from until from + w) sum += abs(pcm[i])
    var best = sum
    var at = from
    for (i in from + 1..to - w) {
        sum += abs(pcm[i + w - 1]) - abs(pcm[i - 1])
        if (sum < best) { best = sum; at = i }
    }
    return at + w / 2
}

/** [phrase] in the fewest pieces that the model knows, as a line of the hint file. Null: it has a letter the model does not know. */
internal fun hintLine(phrase: String, pieces: Set<String>): String? {
    val s = "\u2581" + phrase.replace(' ', '\u2581')
    val best = arrayOfNulls<List<String>>(s.length + 1)
    best[0] = emptyList()
    for (i in s.indices) {
        val b = best[i] ?: continue
        for (j in i + 1..s.length) {
            val p = s.substring(i, j)
            if (p in pieces && (best[j]?.size ?: Int.MAX_VALUE) > b.size + 1) best[j] = b + p
        }
    }
    return best[s.length]?.joinToString(" ")
}

/** The sound of one line of [Parakeet]. [done]: the words of what was read for good and dropped from [pcm]. */
internal class SpeechLine {
    var pcm = FloatArray(Ears.RATE * 8)
        private set
    var n = 0
        private set
    var done = ""
        private set
    var paused = false
    var closed = false
    var told = false
    /** What the last pass read, and up to where. */
    var read = 0
    var words = ""

    fun add(frame: FloatArray) {
        if (n + frame.size > pcm.size) pcm = pcm.copyOf(pcm.size * 2)
        frame.copyInto(pcm, n)
        n += frame.size
    }

    /** [words] are the last word on the first [upTo] samples: they go. A line with no pause (a TV) can last for hours. */
    fun drop(upTo: Int, words: String) {
        done = "$done $words".trim()
        pcm.copyInto(pcm, 0, upTo, n)
        n -= upTo
        read = 0
        this.words = ""
    }

    fun text() = "$done $words".trim()
}

/**
 * Parakeet TDT 110M reads a whole line at once, so it gets better words than a streaming model. Silero VAD finds the lines on the audio
 * thread; a thread of its own reads the line again and again while the user talks (the live words), and a last time at the pause.
 */
internal class Parakeet(context: Context, private val heard: Heard, private val sharedVad: Vad? = null) : SpeechRecognizerEngine {
    private val engine = model.take(context)
    private val vad = sharedVad ?: try {
        Vad(null, VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(model = SpeechModel.file(context, "silero_vad_v5.onnx"), windowSize = FRAME), sampleRate = Ears.RATE, numThreads = 1))
    } catch (e: Throwable) { model.giveBack(); throw e }
    private val window = FloatArray(CONTEXT + FRAME)
    private val edges = SpeechEdges()
    private val before = ArrayDeque<FloatArray>()
    private val lock = Object()
    // Guarded by [lock]. The last one is open while the user talks.
    private val lines = ArrayDeque<SpeechLine>()
    private var live = true

    private val reader = Thread(::read, "mtty-parakeet").apply { isDaemon = true; start() }

    @Volatile override var speech = 0f
        private set

    /** One frame of [Ears], on the audio thread: it never waits for the model. */
    override fun feed(frame: FloatArray) {
        // v5 wants the end of the frame before in front of each frame.
        window.copyInto(window, 0, FRAME)
        frame.copyInto(window, CONTEXT)
        speech = vad.compute(window)
        val edge = edges.feed(speech)
        synchronized(lock) {
            if (edge == SpeechEdges.Edge.START) {
                val line = SpeechLine()
                before.forEach(line::add); before.clear()
                lines.addLast(line)
                if (lines.size == 1) { line.told = true; heard.onStart() }
            }
            val line = lines.lastOrNull()?.takeIf { !it.closed }
            if (line == null) {
                if (before.size >= BEFORE) before.removeFirst()
                before.addLast(frame)
                return
            }
            line.add(frame)
            line.closed = edge == SpeechEdges.Edge.END
            line.paused = line.closed || edges.pausing
            lock.notifyAll()
        }
    }

    /** Ends the line now. [Heard.onLine] still comes, blank when there was no line. */
    override fun cut() = synchronized(lock) {
        edges.reset()
        val line = lines.lastOrNull()?.takeIf { !it.closed }
        if (line != null) { line.closed = true; lock.notifyAll() }
        else if (lines.isEmpty()) heard.onLine("")
    }

    override fun close() {
        synchronized(lock) { live = false; lock.notifyAll() }
        if (sharedVad == null) vad.release()
        // The reader can be in the middle of a pass: it gives the model back itself.
    }

    /** What the reader does next: a pass over [pcm], the last one of the line or not. */
    private class Pass(val line: SpeechLine, val pcm: FloatArray, val upTo: Int, val keep: Boolean)

    private fun read() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        try {
            var took = 0L
            while (true) {
                val pass = synchronized(lock) { next(took) } ?: break
                val t = SystemClock.elapsedRealtime()
                val words = decode(pass.pcm)
                took = SystemClock.elapsedRealtime() - t
                android.util.Log.i("Parakeet", "${pass.pcm.size * 1000L / Ears.RATE} ms of sound in $took ms")
                synchronized(lock) { if (live) took(pass, words) }
            }
        } catch (e: Throwable) {
            heard.onFail("Voice recognition error.", e)
        } finally { model.giveBack() }
    }

    /** Waits for the next pass. Null: closed. Closed lines whose words are ready go out here. Holds [lock]. */
    private fun next(took: Long): Pass? {
        while (live) {
            val line = lines.firstOrNull()
            if (line == null) { lock.wait(); continue }
            val fresh = line.n - line.read
            if (line.n > LONG) {
                val cut = quietCut(line.pcm, LONG / 2, line.n - Ears.RATE / 2)
                return Pass(line, line.pcm.copyOf(cut), cut, keep = true)
            }
            // Read since the user paused: the silence after it changes nothing.
            val settled = line.read >= line.n - (SpeechEdges.END - SpeechEdges.PAUSE + 1) * FRAME && line.read > 0 && line.paused
            if (line.closed) {
                if (!settled && fresh > 0) return Pass(line, line.pcm.copyOf(line.n), line.n, keep = false)
                lines.removeFirst()
                heard.onLine(line.text())
                lines.firstOrNull()?.takeIf { !it.told }?.let { it.told = true; heard.onStart() }
                continue
            }
            // Live words: a third of the time at the most, so a slow phone reads less often and does not fall behind.
            val wait = max(STEP, (took * 3 * Ears.RATE / 1000).toInt())
            if (fresh >= wait || (line.paused && !settled)) return Pass(line, line.pcm.copyOf(line.n), line.n, keep = false)
            lock.wait()
        }
        return null
    }

    private fun took(pass: Pass, words: String) {
        val line = pass.line
        if (pass.keep) line.drop(pass.upTo, words) else { line.read = pass.upTo; line.words = words }
        if (!line.closed) line.text().let { if (it.isNotEmpty()) heard.onWords(it) }
    }

    private fun decode(pcm: FloatArray): String {
        val s = engine.createStream()
        return try {
            s.acceptWaveform(pcm, Ears.RATE)
            engine.decode(s)
            engine.getResult(s).text.trim()
        } finally { s.release() }
    }

    companion object {
        private const val FRAME = 512
        private const val CONTEXT = 64
        /** The sound before the detector noticed the voice, in frames: the soft start of the first word. */
        private const val BEFORE = 16
        private const val STEP = Ears.RATE / 2
        /** A line longer than this is read in parts, so a pass never gets slow. */
        private const val LONG = Ears.RATE * 14
        private const val HINT_SCORE = 1.5f
        private val HINTS = listOf("Claude", "Claude Code", "OpenCode", "Codex", "Gemini", "Antigravity", "GitHub", "Kotlin", "Gradle", "APK", "CLI", "Tailscale", "mtty", "Doosha")

        val model = SharedModel({ context ->
            fun f(name: String) = SpeechModel.file(context, name)
            val pieces = File(f("tokens.txt")).readLines().mapTo(HashSet()) { it.substringBeforeLast(' ') }
            val hints = File(f("hints.txt")).apply { writeText(HINTS.mapNotNull { hintLine(it, pieces) }.joinToString("\n", postfix = "\n")) }
            OfflineRecognizer(
                null,
                OfflineRecognizerConfig(
                    modelConfig = OfflineModelConfig(
                        transducer = OfflineTransducerModelConfig(f("encoder.int8.onnx"), f("decoder.int8.onnx"), f("joiner.int8.onnx")),
                        tokens = f("tokens.txt"), modelType = "nemo_transducer", numThreads = 4,
                    ),
                    decodingMethod = "modified_beam_search", maxActivePaths = 4, hotwordsFile = hints.path, hotwordsScore = HINT_SCORE,
                ),
            )
        }, { it.release() })
    }
}
