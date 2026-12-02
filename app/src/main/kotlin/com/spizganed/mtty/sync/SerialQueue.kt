package com.spizganed.mtty.sync
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

/**
 * Runs one job at a time: [start] gets an item and a `done` call, and the next item starts only after `done`.
 * NsdManager fails a second `resolveService` with FAILURE_ALREADY_ACTIVE while one runs, so every resolve goes through here.
 * Callbacks come from binder threads, so the state is locked. `done` of an old round does nothing after [clear].
 */
internal class SerialQueue<T>(private val start: (T, () -> Unit) -> Unit) {
    private val waiting = ArrayDeque<T>()
    private var busy = false
    private var round = 0

    fun add(item: T) {
        synchronized(this) { waiting.addLast(item); if (busy) return; busy = true }
        next(round)
    }

    /** Drops the waiting items and forgets the running one. */
    fun clear() = synchronized(this) { waiting.clear(); busy = false; round++ }

    private fun next(at: Int) {
        val item = synchronized(this) {
            if (at != round) return
            waiting.removeFirstOrNull() ?: run { busy = false; return }
        }
        var called = false
        val done = { synchronized(this) { if (called) false else { called = true; true } }.let { first -> if (first) next(at) } }
        runCatching { start(item, done) }.onFailure { done() }
    }
}
