package com.spizganed.meowtty

import android.app.ActivityManager
import android.os.StatFs
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale

/** One moment of the phone: a value is null when Android does not let an app read it. */
private class Reading(
    val cpu: Float?,
    val cpuText: String?,
    val ramUsed: Long,
    val ramTotal: Long,
    val diskUsed: Long,
    val diskTotal: Long,
    val gpu: Float?,
    val gpuFreq: String?,
    val temps: List<Pair<String, Float>>,
)

private fun readText(path: String): String? = runCatching { File(path).readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }

private fun number(path: String): Long? = readText(path)?.let { firstNumber(it) }

/** The first number of a text, as these sysfs files give one or two. */
private fun firstNumber(text: String): Long? = Regex("-?\\d+").find(text)?.value?.toLongOrNull()

/** Android does not give an app the busy time of the CPU. The clock of the cores is the nearest sign of its work. */
private fun cpuClock(): Pair<Float, String>? {
    val cur = (0..15).mapNotNull { number("/sys/devices/system/cpu/cpu$it/cpufreq/scaling_cur_freq") }
    if (cur.isEmpty()) return null
    val top = (0..15).mapNotNull { number("/sys/devices/system/cpu/cpu$it/cpufreq/cpuinfo_max_freq") }.maxOrNull() ?: return null
    val avg = cur.average()
    val cores = if (cur.size == 1) "1 core" else "${cur.size} cores"
    return (100.0 * avg / top).toFloat().coerceIn(0f, 100f) to "${clock(avg)} of ${clock(top.toDouble())} · $cores"
}

/** A clock in Hz, as the cores give it, in MHz or GHz. */
private fun clock(hz: Double) =
    if (hz >= 1_000_000) String.format(Locale.US, "%.1f GHz", hz / 1_000_000) else String.format(Locale.US, "%.0f MHz", hz / 1000)

/** The GPU load in percent, on the paths that Android phones use. Null when no path answers. */
private fun gpuLoad(): Float? {
    number("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage")?.let { return it.toFloat().coerceIn(0f, 100f) }
    // Older Adreno kernels give the busy and the total time.
    readText("/sys/class/kgsl/kgsl-3d0/gpubusy")?.let { text ->
        val n = Regex("\\d+").findAll(text).map { it.value.toLong() }.toList()
        if (n.size >= 2 && n[1] > 0) return (100f * n[0] / n[1]).coerceIn(0f, 100f)
    }
    // Mali kernels have no standard node; the utilisation entry is the nearest truth.
    number("/sys/class/misc/mali0/device/utilisation")?.let { return it.toFloat().coerceAtMost(100f) }
    return null
}

private fun gpuFrequency(): String? {
    val hz = listOf(
        "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
        "/sys/class/kgsl/kgsl-3d0/gpuclk",
        "/sys/class/devfreq/gpufreq/cur_freq",
    ).firstNotNullOfOrNull(::number) ?: return null
    return clock(hz.toDouble())
}

/** The temperatures that the phone lets an app read, one for each name. */
private fun temperatures(): List<Pair<String, Float>> = runCatching {
    File("/sys/class/thermal").listFiles().orEmpty()
        .mapNotNull { zone ->
            val type = readText("${zone.path}/type") ?: return@mapNotNull null
            val raw = number("${zone.path}/temp") ?: return@mapNotNull null
            val c = if (raw > 1000) raw / 1000f else raw.toFloat()
            if (c < -20f || c > 150f) null else type.replace('_', ' ').lowercase() to c
        }
        .distinctBy { it.first }
        .sortedBy { it.first }
}.getOrDefault(emptyList())

private fun gb(bytes: Long) = String.format(Locale.US, "%.1f GB", bytes / 1073741824.0)

/** Reads the phone now. */
private fun read(context: ActivityManager): Reading {
    val mem = ActivityManager.MemoryInfo().also { context.getMemoryInfo(it) }
    val fs = StatFs(android.os.Environment.getDataDirectory().path)
    val total = fs.totalBytes
    val cpu = cpuClock()
    return Reading(
        cpu = cpu?.first,
        cpuText = cpu?.second,
        ramUsed = mem.totalMem - mem.availMem,
        ramTotal = mem.totalMem,
        diskUsed = total - fs.availableBytes,
        diskTotal = total,
        gpu = gpuLoad(),
        gpuFreq = gpuFrequency(),
        temps = temperatures(),
    )
}

/** What this phone does now: the CPU, the GPU, the memory, the storage and the temperatures it shows. */
@Composable
fun SystemScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val am = remember { context.getSystemService(ActivityManager::class.java) }
    var reading by remember { mutableStateOf<Reading?>(null) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    LaunchedEffect(Unit) {
        while (true) {
            reading = read(am)
            delay(2000)
        }
    }
    ScreenFrame("System", onBack) {
        Column(Modifier.padding(horizontal = 16.dp).scrollFaded().padding(bottom = 32.dp)) {
            Text("Readings of this phone, not of the Linux system in the app. A value that Android hides stays empty.", color = muted, fontSize = 13.sp)
            val r = reading
            SectionTitle("CPU")
            if (r?.cpu != null) Gauge(r.cpu, r.cpuText ?: "")
            else Text(if (r == null) "Reading…" else "This phone does not show the CPU clock to apps.", color = muted, fontSize = 13.sp)

            SectionTitle("GPU")
            if (r?.gpu != null) Gauge(r.gpu, "${r.gpu.toInt()} %" + (r.gpuFreq?.let { " · $it" } ?: ""))
            else Text(if (r == null) "Reading…" else "This phone does not show the GPU load to apps.", color = muted, fontSize = 13.sp)

            SectionTitle("Memory")
            Gauge(r?.let { 100f * it.ramUsed / it.ramTotal.coerceAtLeast(1) }, r?.let { "${gb(it.ramUsed)} of ${gb(it.ramTotal)}" } ?: "Reading…")

            SectionTitle("Storage")
            Gauge(r?.let { 100f * it.diskUsed / it.diskTotal.coerceAtLeast(1) }, r?.let { "${gb(it.diskUsed)} of ${gb(it.diskTotal)}" } ?: "Reading…")

            SectionTitle("Temperatures")
            when {
                r == null -> Text("Reading…", color = muted, fontSize = 13.sp)
                r.temps.isEmpty() -> Text("This phone does not show its temperatures to apps.", color = muted, fontSize = 13.sp)
                else -> r.temps.forEach { (name, c) ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp).heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(name, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp)
                        Text(String.format(Locale.US, "%.1f °C", c), color = if (c >= 60f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}

/** A bar with the value in words under it, so a long value keeps the bar wide. */
@Composable
private fun Gauge(percent: Float?, label: String) {
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        LinearProgressIndicator(
            progress = { (percent ?: 0f) / 100f },
            Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surface,
        )
        Spacer(Modifier.height(6.dp))
        Text(label, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp)
    }
}
