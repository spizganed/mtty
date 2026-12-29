package com.spizganed.mtty.platform
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.preferredFrameRate

/**
 * The refresh rate policy of the app (Android 15 and later). The app asks for the fastest rate only while the user touches the
 * screen and for [AFTER_TOUCH_MS] after: a scroll, a fling, the drawer and a screen change move at 120 Hz. At other times the
 * system picks the rate (60 Hz on this phone, lower when nothing draws): an idle chat, a streaming reply and the working mark
 * do not keep the screen at 120 Hz. A hot phone gets no 120 Hz vote ([rememberPhoneHot]).
 * Was: the app pinned the 120 Hz mode for every frame. Is: [fastVote] on the root of each screen.
 * The category "high" maps to 90 Hz on this phone, so the vote is a rate, not a category.
 */
internal object FrameRatePolicy {
    var touching by mutableStateOf(false)
        private set
    @Volatile private var lastTouch = android.os.SystemClock.uptimeMillis()
    /** No touch for a while: the small marks go from 60 to 30 steps a second, and the screen can slow down with them. */
    val calm get() = android.os.SystemClock.uptimeMillis() - lastTouch > CALM_MS
    private val main = Handler(Looper.getMainLooper())
    private val end = Runnable { touching = false }

    /** Call from Activity.dispatchTouchEvent for every event. */
    fun onTouch(e: MotionEvent) {
        main.removeCallbacks(end)
        touching = true
        lastTouch = android.os.SystemClock.uptimeMillis()
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) main.postDelayed(end, AFTER_TOUCH_MS)
    }

    /** Ours: who sent a message or opened a step looks at it closely for about this time. */
    private const val CALM_MS = 10_000L
    /** Ours: a fling and the screen change after a tap end in this time. */
    private const val AFTER_TOUCH_MS = 1500L
    /** The rate of motion: the fastest mode of the phone screens mtty runs on. The system takes the nearest mode it has. */
    const val FAST_HZ = 120f
}

/** The vote of [FrameRatePolicy] for a whole screen: put it on the root. Compose passes it down to every layer. */
@Composable
internal fun Modifier.fastVote(): Modifier {
    if (Build.VERSION.SDK_INT < 35) return this
    val fast = FrameRatePolicy.touching && !rememberPhoneHot()
    return if (fast) preferredFrameRate(FrameRatePolicy.FAST_HZ) else preferredFrameRate(FrameRateCategory.Default)
}

/** The fastest rate with no touch, for a part that always moves (the wave of voice mode). Not while the phone is hot. */
@Composable
internal fun Modifier.fastAlways(): Modifier =
    if (Build.VERSION.SDK_INT < 35 || rememberPhoneHot()) this else preferredFrameRate(FrameRatePolicy.FAST_HZ)

/**
 * An ADPF session (PerformanceHintManager) for the UI thread and the RenderThread: each frame reports its CPU work against
 * its deadline, so the CPU governor raises the clock before a frame is late and lowers it when the app is idle. HWUI makes
 * no session for mtty on this phone (`dumpsys performance_hint` lists none while it draws).
 * The frames come from the FrameMetrics listener of each window ([attach]).
 */
internal object Hint {
    @Volatile private var uiTid = 0
    @Volatile private var power: android.os.PerformanceHintManager? = null
    private var session: android.os.PerformanceHintManager.Session? = null
    private var target = 0L
    private var failed = false
    private val thread by lazy { android.os.HandlerThread("mtty-frames").apply { start() } }

    @androidx.annotation.RequiresApi(31)
    private val listener = android.view.Window.OnFrameMetricsAvailableListener { _, m, _ ->
        frame(m.getMetric(android.view.FrameMetrics.DEADLINE), cpuNanos(m))
    }

    /** The CPU work of a frame on the UI thread and the RenderThread: every stage except the waits and the GPU. */
    @androidx.annotation.RequiresApi(31)
    private fun cpuNanos(m: android.view.FrameMetrics) = m.getMetric(android.view.FrameMetrics.INPUT_HANDLING_DURATION) + m.getMetric(android.view.FrameMetrics.ANIMATION_DURATION) +
        m.getMetric(android.view.FrameMetrics.LAYOUT_MEASURE_DURATION) + m.getMetric(android.view.FrameMetrics.DRAW_DURATION) + m.getMetric(android.view.FrameMetrics.SYNC_DURATION) +
        m.getMetric(android.view.FrameMetrics.COMMAND_ISSUE_DURATION) + m.getMetric(android.view.FrameMetrics.SWAP_BUFFERS_DURATION)

    @androidx.annotation.RequiresApi(31)
    private fun frame(deadline: Long, work: Long) {
        // Without a touch only small marks and streamed text move: they need no higher clock, and each report is a call to the system.
        if (failed || deadline <= 0 || work <= 0 || !FrameRatePolicy.touching) return
        val s = session ?: open(deadline) ?: return
        if (deadline != target) { target = deadline; runCatching { s.updateTargetWorkDuration(deadline) } }
        runCatching { s.reportActualWorkDuration(work) }
    }

    @androidx.annotation.RequiresApi(31)
    private fun open(deadline: Long): android.os.PerformanceHintManager.Session? {
        val render = renderThreadTid()
        val tids = listOf(uiTid, render).filter { it > 0 }.toIntArray()
        val s = if (tids.isEmpty()) null else runCatching { power?.createHintSession(tids, deadline) }.getOrNull()
        if (s == null) { failed = true; return null }
        session = s; target = deadline
        return s
    }

    /** The thread id of HWUI's RenderThread, from /proc/self/task/<tid>/comm. */
    private fun renderThreadTid(): Int = java.io.File("/proc/self/task").listFiles()?.firstOrNull { t ->
        runCatching { java.io.File(t, "comm").readText().trim() == "RenderThread" }.getOrDefault(false)
    }?.name?.toIntOrNull() ?: 0

    /** Follows the frames of [activity] (each activity calls it in onCreate, on the UI thread). */
    fun attach(activity: android.app.Activity) {
        if (Build.VERSION.SDK_INT < 31) return
        if (uiTid == 0) { uiTid = android.os.Process.myTid(); power = activity.getSystemService(android.os.PerformanceHintManager::class.java) }
        runCatching { activity.window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper)) }
    }

    /** Follows the frames of a dialog window (a page is its own window) until the returned call. */
    fun attach(window: android.view.Window): () -> Unit {
        if (Build.VERSION.SDK_INT < 31) return {}
        runCatching { window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper)) }
        return { runCatching { window.removeOnFrameMetricsAvailableListener(listener) } }
    }
}
