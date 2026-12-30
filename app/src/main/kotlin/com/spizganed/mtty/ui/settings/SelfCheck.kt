package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.platform.*

import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** One line of "Check mtty". [ok] null: it still runs. [quiet]: no problem, but something the user can open (not signed in). [fix]: the page of Settings, or [ENGINE], that the button of the line opens. */
internal data class CheckLine(val title: String, val ok: Boolean?, val text: String, val fix: String? = null, val quiet: Boolean = false)

/** The fix of a line that restarts the engine. */
internal const val ENGINE = "engine"
/** Ours: a part with no answer after this time counts as failed. */
private const val CHECK_LIMIT_MS = 15_000L
private const val LINUX_LIMIT_MS = 8_000L
/** Ours: under this much free space installs and builds fail. */
private const val LOW_SPACE_MB = 1000L

/** The line of the daemon part [m]. [late]: the time is over, so no answer means no. */
internal fun partLine(title: String, m: JSONObject?, late: Boolean, good: String, bad: String, fix: String?): CheckLine = when {
    m == null && !late -> CheckLine(title, null, "Checking…")
    m?.optBoolean("ok") == true -> CheckLine(title, true, good)
    else -> CheckLine(title, false, bad, fix)
}

/** The line of an installed agent: its version and if it is signed in, where mtty can tell. [free]: it works with no account. */
internal fun agentLine(name: String, m: JSONObject, free: Boolean = false): CheckLine {
    val version = if (m.isNull("version")) null else m.optString("version").ifEmpty { null }
    return when {
        version == null -> CheckLine(name, false, "Won't start. Update it.", "Agents")
        !m.isNull("signedIn") && !m.optBoolean("signedIn") && !free -> CheckLine(name, true, "$version · not signed in", "Agents", quiet = true)
        else -> CheckLine(name, true, version)
    }
}

/** The text of Copy Report: no path, no name, no key. */
internal fun checkReport(app: String, android: String, lines: List<CheckLine>) =
    (listOf("mtty $app, Android $android") + lines.map { "${when (it.ok) { true -> "ok"; false -> "PROBLEM"; null -> "no answer" }}  ${it.title}: ${it.text}" }).joinToString("\n")

/** Settings, Check & logs: one look at everything a chat needs, each line with the one thing to do. [onOpen] opens a page by its name. */
@Composable
internal fun SelfCheckPage(mttyd: Mttyd, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val p = uiPaletteOf()
    val scope = rememberCoroutineScope()
    val parts by mttyd.selfCheck.parts.collectAsState()
    var round by remember { mutableStateOf(0) }
    var late by remember { mutableStateOf(false) }
    var linux by remember { mutableStateOf<Boolean?>(null) }
    var restarting by remember { mutableStateOf(false) }
    LaunchedEffect(round) {
        late = false; linux = null
        mttyd.selfCheck.run()
        launch {
            var process: Process? = null
            val run = app.scope.async(Dispatchers.IO) { app.userland.installed.value?.let { d -> app.userland.runIn(d, "true", { process = it }) {} } == 0 }
            linux = withTimeoutOrNull(LINUX_LIMIT_MS) { run.await() } ?: false.also { process?.let { x -> launch(Dispatchers.IO) { app.userland.killTree(x) } } }
        }
        delay(CHECK_LIMIT_MS)
        late = true
    }
    // The answers of Android: read again when the user comes back from a system page.
    var resumed by remember { mutableStateOf(0) }
    ResumeCheck { resumed++ }
    val phone = remember(round, resumed) { phoneLines(context) }
    val lines = buildList {
        add(partLine("Engine", parts["engine"], late, "OK", "No response", ENGINE))
        add(partLine("Terminals", parts["host"], late, if (parts["host"]?.optBoolean("old") == true) "OK. Update pending" else "OK", "No response", ENGINE))
        add(CheckLine("Ubuntu", linux, when (linux) { null -> "Checking…"; true -> "OK"; false -> "Failed to start. Send logs." }, "ErrorLogs".takeIf { linux == false }))
        add(partLine("Internet", parts["network"], late, "Connected", "Offline. Check Wi-Fi, data, or VPN.", null))
        addAll(phone)
    }
    val agents = parts.filterKeys { it.startsWith("agent:") }.map { (k, m) -> k.removePrefix("agent:").let { id -> agentLine(agentLabel(id), m, free = id == FREE_AGENT) } }.sortedBy { it.title }
    val done = late || ("done" in parts && linux != null)
    val bad = (lines + agents).count { it.ok == false }
    val fix: (String) -> Unit = { to ->
        if (to == ENGINE) { restarting = true; scope.launch { app.userland.restartMttyd()?.let { mttyd.open(it) }; restarting = false; round++ } } else onOpen(to)
    }
    UiGroup {
        row { UiRow(if (!done) "Checking…" else if (bad == 0) "All good" else if (bad == 1) "1 issue" else "$bad issues", copy = false, trailing = if (done) null else ({ UiSpinner() })) }
        row { UiActionRow("Check Again", icon = Icons.Rounded.Refresh, enabled = done && !restarting) { round++ } }
        row {
            UiActionRow("Copy Report", icon = Icons.Rounded.ContentCopy, enabled = done) {
                context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("mtty report", checkReport(BuildConfig.VERSION_NAME, Build.VERSION.RELEASE, lines + agents)))
            }
        }
    }
    @Composable
    fun Line(l: CheckLine) = UiRow(
        l.title, l.text, copy = false,
        chevron = l.quiet, onClick = l.fix?.takeIf { l.quiet }?.let { to -> { fix(to) } },
        leading = {
            if (l.quiet) Icon(Icons.Rounded.RemoveCircleOutline, "Not signed in", Modifier.size(UiTokens.rowIcon), tint = p.secondary)
            else when (l.ok) {
                null -> UiSpinner()
                true -> Icon(Icons.Rounded.CheckCircle, "Good", Modifier.size(UiTokens.rowIcon), tint = p.green)
                false -> Icon(Icons.Rounded.ErrorOutline, "Problem", Modifier.size(UiTokens.rowIcon), tint = MaterialTheme.colorScheme.error)
            }
        },
        trailing = l.fix?.takeIf { l.ok == false }?.let { to -> { UiButton(if (to == ENGINE) (if (restarting) "Restarting…" else "Restart") else "Open", small = true, enabled = !restarting) { fix(to) } } },
    )
    UiGroup(header = "System") { lines.forEach { l -> row { Line(l) } } }
    if (agents.isNotEmpty()) UiGroup(header = "Agents") { agents.forEach { l -> row { Line(l) } } }
}

/** What Android says: the free space, the child process limit, the battery limit and the notifications. */
private fun phoneLines(context: Context): List<CheckLine> = buildList {
    val free = context.filesDir.usableSpace shr 20
    add(CheckLine("Free Space", free >= LOW_SPACE_MB, "%.1f GB".format(free / 1024.0) + if (free >= LOW_SPACE_MB) "" else ". Low space", "Space"))
    if (ChildLimit.readable) childLimitOff(context).let { off ->
        add(CheckLine("Background Programs", off, if (off) "Allowed" else "Android may stop agents.", ChildLimit.PAGE))
    }
    val battery = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    add(CheckLine("Battery", battery, if (battery) "Unrestricted" else "Restricted in background.", "Permissions"))
    val notify = notifyAllowed(context)
    add(CheckLine("Notifications", notify, if (notify) "Allowed" else "Off", "Permissions"))
}
