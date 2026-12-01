package com.spizganed.mtty

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Ours: how often the Metrics page asks again while it is open (one sample a minute comes in). */
private const val METRICS_POLL_MS = 60_000L
private val RANGES = listOf("1h", "24h", "7d")
private val GROUP_NAMES = mapOf("app" to "App", "chat" to "Chats", "service" to "Servers", "build" to "Builds", "mttyd" to "mttyd", "sync" to "Sync", "other" to "Other")

private fun cpuText(v: Double) = "%.1f %%".format(v * 100)
private fun rateText(v: Double) = "${bytesText(v.toLong())}/min"

/**
 * The metrics of mtty (the user asked: full numbers, always on): CPU and disk writes of the Linux system by group, the top
 * processes, memory, the event loop delay of mttyd, the frame times of the app, battery current and temperature, over the last
 * hour, day or week (mttyd metrics.js, one sample a minute, kept 7 days on the phone). "What Grew" lists the numbers whose newer
 * half is more than twice the older half. A tap on a bar shows its numbers. Opens from Tools.
 */
@Composable
fun MetricsPage(mttyd: Mttyd, onClose: () -> Unit) {
    var range by rememberSaveable { mutableStateOf("24h") }
    val m by mttyd.metrics.collectAsState()
    LaunchedEffect(range) { while (true) { mttyd.send("metrics", "range" to range); kotlinx.coroutines.delay(METRICS_POLL_MS) } }
    FadeDialog(onClose, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false), page = true) { close ->
        // The skeleton shows while it loads; the content fades in.
        val loaded = m?.optString("range") == range
        val shown by androidx.compose.animation.core.animateFloatAsState(if (loaded) 1f else 0f, GlassMotion.fade(), label = "metricsIn")
        GlassFrame("Metrics", subtitle = "What mtty costs the phone", onBack = close) {
            Column(Modifier.fillMaxSize().graphicsLayer { alpha = if (!loaded) 1f else shown }.verticalScroll(rememberScrollState()).padding(horizontal = GlassTokens.margin).padding(bottom = glassFoot())) {
                GlassSegmented(RANGES, range, copy = false) { range = it }
                val d = m?.takeIf { it.optString("range") == range }
                if (d == null) { GlassSkeletonRows(4, "Reading the metrics"); return@Column }
                val sum = d.optJSONObject("summary") ?: JSONObject()
                if (sum.optInt("samples") == 0) { GlassNote("No samples yet. mtty takes one a minute while it runs."); return@Column }
                Grew(sum.optJSONArray("grew"))
                val clock = SimpleDateFormat(if (range == "7d") "EEE HH:mm" else "HH:mm", Locale.getDefault())
                val times = d.optJSONArray("cpu").times(clock)
                ByGroupChart("CPU", d.optJSONArray("cpu"), times, scale = 10_000.0, text = ::cpuText,
                    footer = "A share of one core, by group. The phone has 8 cores.")
                TopRows("Top CPU", sum.optJSONArray("topCpu"), ::cpuText)
                ByGroupChart("Disk Writes", d.optJSONArray("writes"), times, scale = 1.0, text = ::rateText,
                    footer = "What reaches the flash, a minute. Flash wears with writes.")
                TopRows("Top Writes", sum.optJSONArray("topWrites"), ::rateText)
                OneChart("Frames", d.optJSONArray("frames"), times, "p95", 10.0, { "%.1f ms".format(it) },
                    detail = { o -> "p50 %.1f ms, p99 %.1f ms, %.0f %% janky".format(o.optDouble("p50", 0.0), o.optDouble("p99", 0.0), o.optDouble("janky", 0.0)) },
                    footer = "The time of a frame of the app at the 95th percentile. A janky frame missed its deadline.")
                OneChart("mttyd Delay", d.optJSONArray("loop"), times, "p99", 10.0, { "%.1f ms".format(it) },
                    detail = { o -> "p50 %.1f ms, max %.1f ms".format(o.optDouble("p50", 0.0), o.optDouble("max", 0.0)) },
                    footer = "How late mttyd runs its work (the event loop delay, 99th percentile). Over 50 ms the app feels slow.")
                OneChart("Free RAM", d.optJSONArray("mem"), times, "available", 1.0, { bytesText(it.toLong()) },
                    detail = { o -> "swap used ${bytesText(o.optDouble("swapUsed", 0.0).toLong())}" }, footer = null)
                OneChart("Battery", d.optJSONArray("battery"), times, "currentMa", 1.0, { "%.0f mA".format(it) },
                    detail = { o -> "%.1f °C".format(o.optDouble("tempC", 0.0)) }, footer = "The current of the whole phone while mtty runs.")
            }
        }
    }
}

private fun JSONArray?.times(clock: SimpleDateFormat): List<String> = if (this == null) emptyList() else List(length()) { clock.format(Date(getJSONObject(it).optLong("t"))) }
private fun JSONObject.numbers(): Map<String, Double> = keys().asSequence().filter { it != "t" }.associateWith { optDouble(it, 0.0) }

/** The numbers that grew in this range, or nothing when none did. */
@Composable
private fun Grew(a: JSONArray?) {
    if (a == null || a.length() == 0) return
    GlassGroup(header = "What Grew", footer = "The newer half of the range is more than twice the older half.") {
        for (i in 0 until a.length()) {
            val g = a.getJSONObject(i)
            row { GlassInfoRow(g.optString("what"), detail = "${g.optDouble("before")} before, ${g.optDouble("now")} now", icon = Icons.AutoMirrored.Rounded.TrendingUp) }
        }
    }
}

/** A bar for each step: the sum of the groups. A tap shows the step's time and each group. [scale] turns a value into a bar height unit. */
@Composable
private fun ByGroupChart(title: String, a: JSONArray?, times: List<String>, scale: Double, text: (Double) -> String, footer: String) {
    if (a == null || a.length() == 0) return
    val steps = List(a.length()) { a.getJSONObject(it).numbers() }
    GlassGroup(header = title, footer = footer) {
        row {
            // The headline starts on the newest step with numbers (the newest minute may have none yet).
            BarChart(steps.map { (it.values.sum() * scale).toLong() }, times, pickFirst = steps.indexOfLast { it.isNotEmpty() }.coerceAtLeast(0)) { i ->
                val s = steps[i]
                val parts = s.entries.filter { it.value > 0 }.sortedByDescending { it.value }.joinToString(", ") { "${GROUP_NAMES[it.key] ?: it.key} ${text(it.value)}" }
                "${text(s.values.sum())} at ${times[i]}" to parts.ifEmpty { "No samples in this step" }
            }
        }
    }
}

/** One number over time ([key] of each step), with more numbers of the step in [detail]. */
@Composable
private fun OneChart(title: String, a: JSONArray?, times: List<String>, key: String, scale: Double, text: (Double) -> String, detail: (JSONObject) -> String, footer: String?) {
    if (a == null || a.length() == 0) return
    val steps = List(a.length()) { a.getJSONObject(it) }
    if (steps.none { it.has(key) }) return
    GlassGroup(header = title, footer = footer) {
        row {
            BarChart(steps.map { (it.optDouble(key, 0.0) * scale).toLong() }, times, pickFirst = steps.indexOfLast { it.has(key) }.coerceAtLeast(0)) { i ->
                val s = steps[i]
                if (!s.has(key)) "No samples at ${times[i]}" to "" else "${text(s.optDouble(key))} at ${times[i]}" to detail(s)
            }
        }
    }
}

/** The processes with the highest mean over the range. */
@Composable
private fun TopRows(title: String, a: JSONArray?, text: (Double) -> String) {
    if (a == null || a.length() == 0) return
    GlassGroup(header = title) {
        for (i in 0 until minOf(a.length(), 5)) {
            val r = a.getJSONObject(i)
            row { GlassInfoRow(r.optString("name"), detail = GROUP_NAMES[r.optString("group")] ?: r.optString("group"), status = text(r.optDouble("mean")), copy = false) }
        }
    }
}
