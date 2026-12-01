package com.spizganed.mtty

import androidx.compose.animation.animateContentSize
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import org.json.JSONObject

/** Ours: how often the Processes page asks mttyd again while it is open. CPU and writes are rates since the last ask. */
private const val PROCS_POLL_MS = 3_000L

/** One process of the Linux system, as mttyd reads it from /proc (procs.js). [cpu] is a share of one core; [writeRate] bytes a minute. */
data class Proc(
    val pid: Int, val name: String, val args: String, val kind: String, val owner: String?, val orphan: Boolean,
    val cpu: Double, val rss: Long, val writes: Long, val writeRate: Double, val idleMs: Long, val age: Long, val nice: Int, val start: Long, val self: Boolean,
)
data class ProcAction(val at: Long, val name: String, val why: String)
data class Procs(val list: List<Proc>, val memTotal: Long, val memAvailable: Long, val swapTotal: Long, val swapFree: Long, val load: List<Double>, val actions: List<ProcAction>)

fun parseProcs(m: JSONObject): Procs {
    val l = m.getJSONArray("list")
    val mem = m.optJSONObject("mem") ?: JSONObject()
    val a = m.optJSONArray("actions")
    val ld = m.optJSONArray("load")
    return Procs(
        (0 until l.length()).map { i ->
            l.getJSONObject(i).let { o ->
                Proc(
                    o.getInt("pid"), o.optString("name"), o.optString("args"), o.optString("kind"), o.optString("owner").ifEmpty { null }.takeIf { !o.isNull("owner") },
                    o.optBoolean("orphan"), o.optDouble("cpu", 0.0), o.optLong("rss"), o.optLong("writes"), o.optDouble("writeRate", 0.0), o.optLong("idleMs"),
                    o.optLong("age"), o.optInt("nice"), o.optLong("start"), o.optBoolean("self"),
                )
            }
        },
        mem.optLong("total"), mem.optLong("available"), mem.optLong("swapTotal"), mem.optLong("swapFree"),
        (0 until (ld?.length() ?: 0)).map { ld!!.optDouble(it, 0.0) },
        (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it).let { o -> ProcAction(o.optLong("at"), o.optString("name"), o.optString("why")) } },
    )
}

/** The groups of the page, in this order: who started the processes. */
private enum class ProcGroup(val title: String, val icon: ImageVector, val footer: String?) {
    Chats("Chats and Shells", Icons.Rounded.SmartToy, "Agents, shells and what they started."),
    Services("Servers", Icons.Rounded.Dns, null),
    Builds("Build Daemons", Icons.Rounded.Build, "mtty stops a build daemon after 15 minutes with no work, and at once when memory is low. The next build starts it again."),
    Mtty("mtty", Icons.Rounded.Sync, "Sync runs on the small cores at a low priority."),
    App("App", Icons.Rounded.Memory, "The Android process of mtty: it draws the screen."),
    Orphans("No Owner", Icons.AutoMirrored.Rounded.HelpOutline, "Their shell or chat is gone. Stop the ones you do not use."),
    Other("Other", Icons.Rounded.Terminal, null),
}

private fun groupOf(p: Proc) = when {
    p.kind == "build" -> ProcGroup.Builds
    p.kind == "service" -> ProcGroup.Services
    p.kind == "chat" -> ProcGroup.Chats
    p.kind == "mtty" -> ProcGroup.Mtty
    p.kind == "app" -> ProcGroup.App
    p.orphan -> ProcGroup.Orphans
    else -> ProcGroup.Other
}

private fun durationText(ms: Long): String {
    val min = ms / 60_000
    return when { min < 1 -> "under 1 min"; min < 60 -> "$min min"; min < 48 * 60 -> "${min / 60} h ${min % 60} min"; else -> "${min / 1440} days" }
}

/**
 * The process manager (the user asked): every process of the Linux system with who started it, its RAM, CPU, disk writes and age,
 * in groups by owner, biggest first. A tap on a row asks, then stops it (SIGTERM, then SIGKILL after 5 s). The head shows RAM, swap and the load; the foot
 * shows what mtty did by itself (an idle build daemon stopped, low memory). Opens from Tools. Back closes it.
 */
@Composable
fun ProcessesPage(mttyd: Mttyd, onClose: () -> Unit) {
    val procs by mttyd.procs.collectAsState()
    var stopping by remember { mutableStateOf<Proc?>(null) }
    LaunchedEffect(Unit) { while (true) { mttyd.send("procs"); kotlinx.coroutines.delay(PROCS_POLL_MS) } }
    FadeDialog(onClose, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false), page = true) { close ->
        val p = glassPaletteOf()
        val red = MaterialTheme.colorScheme.error
        // The skeleton shows while it loads; the content fades in.
        val shown by androidx.compose.animation.core.animateFloatAsState(if (procs != null) 1f else 0f, GlassMotion.fade(), label = "procsIn")
        GlassFrame("Processes", subtitle = "The programs of the Linux system", onBack = close) {
            Column(Modifier.fillMaxSize().graphicsLayer { alpha = if (procs == null) 1f else shown }.verticalScroll(rememberScrollState()).padding(horizontal = GlassTokens.margin).padding(bottom = glassFoot())) {
                val s = procs
                if (s == null) { GlassSkeletonRows(4, "Reading the processes"); return@Column }
                val used = (s.memTotal - s.memAvailable).coerceAtLeast(0)
                val ramShare = if (s.memTotal > 0) used.toFloat() / s.memTotal else 0f
                val swapUsed = (s.swapTotal - s.swapFree).coerceAtLeast(0)
                val ours = s.list.sumOf { it.rss }
                GlassGroup(header = "Memory", footer = "The Linux system uses ${bytesText(ours)} of it. Load ${s.load.joinToString(" ") { "%.2f".format(it) }} (1, 5, 15 min). Tap a process to stop it.") {
                    row {
                        Column(Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap)) {
                            Text("RAM ${bytesText(used)} of ${bytesText(s.memTotal)}", style = GlassTokens.body, color = p.label)
                            Text("Swap ${bytesText(swapUsed)} of ${bytesText(s.swapTotal)}", style = GlassTokens.footnote, color = p.secondary)
                            Spacer(Modifier.height(Space.sm))
                            GlassBar(ramShare, color = if (s.memAvailable < s.memTotal * LOW_MEM_SHARE) red else p.label)
                        }
                    }
                }
                // A group that appears or goes grows or shrinks the list, not a jump.
                Column(Modifier.animateContentSize(GlassMotion.settle())) {
                    val groups = s.list.groupBy(::groupOf)
                    ProcGroup.entries.forEach { g ->
                        val rows = groups[g]?.sortedByDescending { it.rss } ?: return@forEach
                        GlassGroup(header = "${g.title} · ${bytesText(rows.sumOf { it.rss })}", footer = g.footer, flat = true) {
                            rows.forEach { pr -> row { ProcRow(pr, g.icon) { stopping = pr } } }
                        }
                    }
                    if (s.actions.isNotEmpty()) GlassGroup(header = "Done by mtty") {
                        s.actions.forEach { a -> row { GlassInfoRow(a.name, detail = "${a.why} · ${ago(a.at)}", icon = Icons.Rounded.Memory) } }
                    }
                }
            }
        }
        stopping?.let { pr ->
            AlertDialog(
                onDismissRequest = { stopping = null },
                title = { Text("Stop ${pr.name}?") },
                text = { Text("It ends now, and anything it did not save is lost.${pr.owner?.let { o -> " It belongs to ${o.substringAfter(':')}." } ?: ""}") },
                confirmButton = { GlassAlertButton("Stop", destructive = true) { mttyd.send("proc-stop", "pid" to pr.pid, "start" to pr.start); stopping = null } },
                dismissButton = { GlassAlertButton("Cancel") { stopping = null } },
            )
        }
    }
}

/** Ours: the RAM bar turns red when less than this share of RAM is free (mtty acts under 0.08: procs.js LOW_MEM). */
private const val LOW_MEM_SHARE = 0.15

/** One process: its name, owner and command, pills for RAM, CPU and writes. A tap asks to stop it (not mttyd and its helpers). A busy one has the accent pill. */
@Composable
private fun ProcRow(pr: Proc, icon: ImageVector, onStop: () -> Unit) {
    val cpu = (pr.cpu * 100).toInt()
    val facts = listOfNotNull(
        bytesText(pr.rss),
        "CPU $cpu %",
        if (pr.writeRate >= 1_000) "writes ${bytesText(pr.writeRate.toLong())}/min" else null,
        if (pr.writes >= 1_000_000) "wrote ${bytesText(pr.writes)}" else null,
        "runs ${durationText(pr.age)}",
        if (pr.nice > 0) "low priority" else null,
    )
    val owner = pr.owner?.let { o -> if (o.startsWith("service:")) "Server ${o.substringAfter(':')}" else "Chat ${o.substringAfter(':')}" }
    GlassInfoRow(
        pr.name, detail = listOfNotNull(owner, pr.args.takeIf { it.isNotBlank() && it != pr.name }).joinToString(" · "), icon = icon,
        status = when { cpu >= 5 -> "Busy"; pr.idleMs >= 60_000 -> "Idle ${durationText(pr.idleMs)}"; else -> null },
        tone = if (cpu >= 5) PillTone.Act else PillTone.Neutral,
        facts = facts,
        onClick = if (pr.self || pr.kind == "mtty" || pr.kind == "app") null else onStop,
    )
}
