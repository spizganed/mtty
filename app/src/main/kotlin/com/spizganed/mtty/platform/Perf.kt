package com.spizganed.mtty.platform
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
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

/**
 * Debug build only: the time from a tap to the change that it makes, with the tag Perf. [start] marks the tap of an action
 * (for example "switch:<session>" or "close:<session>"); [mark] logs the time since that tap. `pp perf show` prints the lines.
 */
object Timing {
    private val starts = ConcurrentHashMap<String, Long>()

    fun start(key: String) { if (BuildConfig.DEBUG) starts[key] = android.os.SystemClock.uptimeMillis() }

    fun mark(key: String, what: String) {
        if (!BuildConfig.DEBUG) return
        val t = starts[key] ?: return
        android.util.Log.d("Perf", "$key: $what after ${android.os.SystemClock.uptimeMillis() - t} ms")
    }
}

/** Logs [what] for the action [key] once a frame with [shown] true is on the screen (debug build only). */
@Composable
internal fun MarkDrawn(key: String, what: String, shown: Boolean) {
    if (BuildConfig.DEBUG) androidx.compose.runtime.LaunchedEffect(key, shown) {
        if (!shown) return@LaunchedEffect
        // The effect starts after the frame that composed the change. The next frame starts after that frame drew.
        androidx.compose.runtime.withFrameNanos { }
        Timing.mark(key, what)
    }
}

/**
 * Debug build only: logs [what] for the action [key] in the draw phase of the first frame that has [shown] true: the moment the
 * UI thread puts the rows into a frame. [MarkDrawn] logs at the start of a later frame (its effect starts one frame late).
 */
@Composable
internal fun Modifier.markInFrame(key: String, what: String, shown: Boolean): Modifier {
    if (!BuildConfig.DEBUG) return this
    val done = androidx.compose.runtime.remember(key) { booleanArrayOf(false) }
    return drawWithContent {
        drawContent()
        if (shown && !done[0]) { done[0] = true; Timing.mark(key, what) }
    }
}

/**
 * Dev builds only (also with -PmttyProfile): atrace sections around parts of a composition, so a trace shows what the first frame of a screen costs
 * (`atrace -a com.spizganed.mtty.dev view`). Call [traceBegin] and [traceEnd] in the same composable body.
 */
internal fun traceBegin(name: String) { if (BuildConfig.BUILD_TYPE == "debug") android.os.Trace.beginSection(name) }
internal fun traceEnd() { if (BuildConfig.BUILD_TYPE == "debug") android.os.Trace.endSection() }
