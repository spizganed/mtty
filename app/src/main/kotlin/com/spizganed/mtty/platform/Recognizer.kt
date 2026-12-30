package com.spizganed.mtty.platform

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

    private companion object { const val KEEP_MS = 600_000L }
}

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
        const val PAUSE = 8
        const val END = 14
    }
}
