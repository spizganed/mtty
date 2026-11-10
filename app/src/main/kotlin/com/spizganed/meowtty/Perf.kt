package com.spizganed.meowtty

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Debug build only: counts the redraws (recompositions) of chat parts and logs the counts each 2 s with the tag Perf.
 * `pp perf show` prints them. A row that redraws on each key or tool call shows a high count: that is a flash.
 * A release build does nothing here: `BuildConfig.DEBUG` is false and R8 removes the code.
 */
object Redraws {
    private val counts = ConcurrentHashMap<String, AtomicInteger>()
    private val started = java.util.concurrent.atomic.AtomicBoolean(false)

    fun hit(part: String) {
        counts.getOrPut(part) { AtomicInteger() }.incrementAndGet()
        if (!started.compareAndSet(false, true)) return
        Thread({
            while (true) {
                Thread.sleep(2000)
                val line = counts.entries.mapNotNull { (k, v) -> v.getAndSet(0).takeIf { it > 0 }?.let { "$k=$it" } }.sorted().joinToString(" ")
                if (line.isNotEmpty()) android.util.Log.d("Perf", "redraws in 2 s: $line")
            }
        }, "redraws").apply { isDaemon = true }.start()
    }
}

/** Count one redraw of [part] in a debug build. Put it at the top of a composable. */
@Composable
internal fun CountRedraws(part: String) {
    if (BuildConfig.DEBUG) SideEffect { Redraws.hit(part) }
}
