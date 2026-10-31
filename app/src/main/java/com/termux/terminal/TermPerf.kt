package com.termux.terminal

import android.util.Log

/** MeowTTY: main-thread time of the terminal, logged once a second while it works. Debug builds only. */
object TermPerf {
    @JvmField var enabled = false
    private var parseNs = 0L
    private var renderNs = 0L
    private var bytes = 0L
    private var frames = 0L
    private var windowStart = 0L

    @JvmStatic fun parse(ns: Long, n: Int) { parseNs += ns; bytes += n; flush() }
    @JvmStatic fun render(ns: Long) { renderNs += ns; frames++; flush() }

    private fun flush() {
        val now = System.nanoTime()
        if (windowStart == 0L) windowStart = now
        if (now - windowStart < 1_000_000_000L) return
        if (bytes > 0 || frames > 0) Log.d("TermPerf", "parse ${parseNs / 1_000_000} ms (${bytes / 1024} KB), render ${renderNs / 1_000_000} ms ($frames frames)")
        parseNs = 0; renderNs = 0; bytes = 0; frames = 0
        windowStart = now
    }
}
