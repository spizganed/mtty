package com.spizganed.mtty

import android.app.Activity
import android.content.Intent
import android.content.IntentFilter
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.view.FrameMetrics
import android.view.Window
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Ours: how often the app sends its numbers to mttyd (metrics.js takes one sample a minute). */
private const val APP_METRICS_MS = 60_000L
/** Ours: at most this many frames are kept for one minute (120 Hz for a minute is 7200). */
private const val MAX_FRAMES = 8_000

/**
 * The app's part of the metrics (mttyd metrics.js; the user asked for full, always-on numbers): the time of each frame drawn
 * (Android FrameMetrics: input, layout, draw, sync, GPU, and the frame deadline), by screen; the app memory and GC count;
 * battery current, level and temperature; the thermal state; the network bytes of the app. Once a minute it sends the summary
 * to mttyd as `metrics-app`. Nothing leaves the phone.
 */
object AppMetrics {
    /** The screen on view, for the frame numbers: "chats", "chat", "settings", "bubble", ... Set by the activities. */
    @Volatile var screen: String = "start"
    /** The screen of the main activity: it is on view again when that activity resumes (after a bubble). */
    @Volatile var mainScreen: String = "start"

    private class Frame(
        val screen: String, val total: Float, val delay: Float, val input: Float, val anim: Float, val layout: Float, val draw: Float,
        val sync: Float, val issue: Float, val swap: Float, val gpu: Float, val janky: Boolean,
    )
    private val frames = ArrayList<Frame>()
    private val thread by lazy { HandlerThread("mtty-frames").apply { start() } }
    private val listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
        val ms = { id: Int -> m.getMetric(id) / 1e6f }
        val total = ms(FrameMetrics.TOTAL_DURATION)
        // A frame is janky when it missed its deadline (Android 12+), else when it took longer than one 60 Hz frame.
        val deadline = if (Build.VERSION.SDK_INT >= 31) ms(FrameMetrics.DEADLINE) else 16.7f
        // delay: the main thread was busy before the frame began. anim: Compose recomposes in the animation stage.
        val f = Frame(
            screen, total, ms(FrameMetrics.UNKNOWN_DELAY_DURATION), ms(FrameMetrics.INPUT_HANDLING_DURATION), ms(FrameMetrics.ANIMATION_DURATION),
            ms(FrameMetrics.LAYOUT_MEASURE_DURATION), ms(FrameMetrics.DRAW_DURATION), ms(FrameMetrics.SYNC_DURATION),
            ms(FrameMetrics.COMMAND_ISSUE_DURATION), ms(FrameMetrics.SWAP_BUFFERS_DURATION),
            if (Build.VERSION.SDK_INT >= 31) ms(FrameMetrics.GPU_DURATION) else 0f, total > deadline,
        )
        synchronized(frames) { if (frames.size < MAX_FRAMES) frames.add(f) }
        if (Build.VERSION.SDK_INT >= 31) Hint.frame(m.getMetric(FrameMetrics.DEADLINE), cpuNanos(m))
    }

    /** The CPU work of a frame on the UI thread and the RenderThread: every stage except the waits and the GPU. */
    private fun cpuNanos(m: FrameMetrics) = m.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) + m.getMetric(FrameMetrics.ANIMATION_DURATION) +
        m.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) + m.getMetric(FrameMetrics.DRAW_DURATION) + m.getMetric(FrameMetrics.SYNC_DURATION) +
        m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) + m.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION)

    /**
     * An ADPF session (PerformanceHintManager) for the UI thread and the RenderThread: each frame reports its CPU work against
     * its deadline, so the CPU governor raises the clock before a frame is late and lowers it when the app is idle. HWUI makes
     * no session for mtty on this phone (`dumpsys performance_hint` lists none while it draws).
     */
    @androidx.annotation.RequiresApi(31)
    private object Hint {
        @Volatile var uiTid = 0
        @Volatile var power: android.os.PerformanceHintManager? = null
        private var session: android.os.PerformanceHintManager.Session? = null
        private var target = 0L
        private var failed = false

        fun frame(deadline: Long, work: Long) {
            if (failed || deadline <= 0 || work <= 0) return
            val s = session ?: open(deadline) ?: return
            if (deadline != target) { target = deadline; runCatching { s.updateTargetWorkDuration(deadline) } }
            runCatching { s.reportActualWorkDuration(work) }
        }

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
    }

    /** Follows the frames of [activity] (each activity calls it in onCreate). */
    fun attach(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 31 && Hint.uiTid == 0) { Hint.uiTid = android.os.Process.myTid(); Hint.power = activity.getSystemService(android.os.PerformanceHintManager::class.java) }
        runCatching { activity.window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper)) }
    }

    /** Follows the frames of a dialog window (a page such as Processes is its own window) until the returned call. */
    fun attach(window: Window): () -> Unit {
        runCatching { window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper)) }
        return { runCatching { window.removeOnFrameMetricsAvailableListener(listener) } }
    }

    private var rx = -1L
    private var tx = -1L

    /** Sends the numbers of the last minute to mttyd, every minute, while the app process lives. */
    fun start(app: App, scope: CoroutineScope) {
        scope.launch {
            while (true) {
                delay(APP_METRICS_MS)
                runCatching { app.mttyd.send("metrics-app", "data" to snapshot(app)) }
            }
        }
    }

    private fun pct(sorted: List<Float>, q: Double): Float = if (sorted.isEmpty()) 0f else sorted[(Math.ceil(q * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)]
    private fun r1(v: Float) = Math.round(v * 10) / 10.0

    private fun snapshot(app: App): JSONObject {
        val list = synchronized(frames) { ArrayList(frames).also { frames.clear() } }
        val o = JSONObject()
        if (list.isNotEmpty()) {
            val totals = list.map { it.total }.sorted()
            val p95 = { sel: (Frame) -> Float -> r1(pct(list.map(sel).sorted(), 0.95)) }
            val byScreen = JSONObject()
            list.groupBy { it.screen }.forEach { (s, fs) ->
                val t = fs.map { it.total }.sorted()
                byScreen.put(s, JSONObject().put("n", fs.size).put("p95", r1(pct(t, 0.95))).put("janky", fs.count { it.janky }))
            }
            o.put("frames", JSONObject().put("n", list.size).put("janky", list.count { it.janky })
                .put("p50", r1(pct(totals, 0.5))).put("p95", r1(pct(totals, 0.95))).put("p99", r1(pct(totals, 0.99))).put("max", r1(totals.last()))
                .put("delayP95", p95 { it.delay }).put("inputP95", p95 { it.input }).put("animP95", p95 { it.anim }).put("layoutP95", p95 { it.layout })
                .put("drawP95", p95 { it.draw }).put("syncP95", p95 { it.sync }).put("issueP95", p95 { it.issue }).put("swapP95", p95 { it.swap })
                .put("gpuP95", p95 { it.gpu }).put("screens", byScreen))
        }
        val mem = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        o.put("pssKb", mem.totalPss).put("javaHeapKb", (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1024)
            .put("gc", Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: 0)
        val bm = app.getSystemService(BatteryManager::class.java)
        val sticky = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        // CURRENT_NOW is in microamperes; the sign differs between phones, so the size is what counts.
        bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)?.takeIf { it != Int.MIN_VALUE }?.let { o.put("currentMa", Math.abs(it) / 1000) }
        bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.let { o.put("level", it) }
        sticky?.let {
            o.put("tempC", it.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0)
            o.put("charging", it.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
        }
        app.getSystemService(PowerManager::class.java)?.let { o.put("thermal", it.currentThermalStatus) }
        val uid = Process.myUid()
        val r = TrafficStats.getUidRxBytes(uid)
        val t = TrafficStats.getUidTxBytes(uid)
        if (rx >= 0 && r >= rx) o.put("rxBytes", r - rx).put("txBytes", t - tx)
        rx = r; tx = t
        return o
    }
}
