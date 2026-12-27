package com.spizganed.mtty.platform

import ai.moonshine.voice.JNI
import ai.moonshine.voice.Transcriber
import ai.moonshine.voice.TranscriberOption
import ai.moonshine.voice.TranscriptEvent
import android.content.Context
import android.os.Handler
import android.os.Looper

/** What a recognizer hears. The calls come from its own threads, in order: start, words, then the whole line. */
internal interface Heard {
    fun onStart()
    fun onWords(words: String)
    /** The line ended after a short pause. Blank: it was a noise. */
    fun onLine(words: String)
    fun onFail(why: String, e: Throwable?)
}

/** Speech to text on the phone for one open microphone, 16 kHz. Debug and release builds can have another one ([Stt]). */
internal interface Recognizer {
    /** One frame of [Ears]. Called on the audio thread: it must not wait for the model. */
    fun feed(frame: FloatArray)
    /** Ends the line now. [Heard.onLine] still comes, blank when there was no line. */
    fun cut()
    fun close()
}

/** One native model for all that listen. It goes [KEEP_MS] after the last one gave it back. */
internal class SharedModel<T : Any>(private val open: (Context) -> T, private val close: (T) -> Unit) {
    private var one: T? = null
    private var users = 0
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val tidy = Runnable { drop() }

    @Synchronized fun take(context: Context): T {
        main.removeCallbacks(tidy)
        return (one ?: open(context.applicationContext).also { one = it }).also { users++ }
    }

    @Synchronized fun giveBack() { users--; main.removeCallbacks(tidy); main.postDelayed(tidy, KEEP_MS) }

    /** Lets the model go now if nobody listens. */
    @Synchronized fun drop() {
        if (users > 0) return
        main.removeCallbacks(tidy)
        one?.let { runCatching { close(it) } }
        one = null
    }

    private companion object { const val KEEP_MS = 120_000L }
}

/** Moonshine v2 Streaming (`small-streaming-en`). It finds the lines itself and works on the audio thread. */
internal class Moonshine(context: Context, private val heard: Heard) : Recognizer {
    private val engine = model.take(context)
    private val stream = try { synchronized(engine) { engine.createStream() } } catch (e: Throwable) { model.giveBack(); throw e }
    private var started = false
    private var last = ""
    private val listener = java.util.function.Consumer<TranscriptEvent> { ev ->
        when (ev) {
            is TranscriptEvent.LineStarted -> { started = true; last = ""; heard.onStart() }
            is TranscriptEvent.LineTextChanged -> {
                val w = tidySpeech(ev.line.text.orEmpty())
                if (w.isNotEmpty() && w != last) {
                    if (!started) { started = true; heard.onStart() }
                    last = w
                    heard.onWords(w)
                }
            }
            is TranscriptEvent.LineCompleted -> { started = false; last = ""; heard.onLine(tidySpeech(ev.line.text.orEmpty())) }
            is TranscriptEvent.Error -> heard.onFail("Voice recognition error.", ev.cause)
        }
    }

    init { engine.addListener(listener); synchronized(engine) { engine.startStream(stream) } }

    override fun feed(frame: FloatArray) = synchronized(engine) { engine.addAudioToStream(stream, frame, Ears.RATE) }

    override fun cut() = synchronized(engine) {
        engine.stopStream(stream)
        // Moonshine can end without the event of the line: its last words count then.
        val left = if (started) last else ""
        if (started || last.isEmpty()) { started = false; last = ""; heard.onLine(left) }
        engine.startStream(stream)
    }

    override fun close() {
        engine.removeListener(listener)
        synchronized(engine) { runCatching { engine.stopStream(stream) }; runCatching { engine.freeStream(stream) } }
        model.giveBack()
    }

    companion object {
        val model = SharedModel({ context ->
            Transcriber(
                listOf(
                    TranscriberOption("identify_speakers", "false"),
                    TranscriberOption("vad_threshold", "0.5"),
                    TranscriberOption("vad_window_duration", "0.45"),
                ),
            ).apply {
                setUpdateInterval(0.15)
                loadFromFiles(SpeechModel.dir(context).path, JNI.MOONSHINE_MODEL_ARCH_SMALL_STREAMING)
            }
        }, { it.close() })
    }
}

internal val moonshineParts = listOf(
    "adapter.ort" to 2_870_320L, "cross_kv.ort" to 5_356_496L, "decoder_kv.ort" to 82_043_616L, "encoder.ort" to 44_148_536L,
    "frontend.model.ort" to 26_992L, "frontend.weights.ort" to 7_769_416L, "streaming_config.json" to 512L, "tokenizer.bin" to 249_974L,
).map { (name, bytes) -> SpeechModel.Part(name, bytes, "", "https://download.moonshine.ai/model/small-streaming-en/quantized_26_11_02/$name") }
