package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.Icons
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Ours: how often the Usage page of all agents asks mttyd again while it is open. The Claude usage API allows about 30 s. */
private const val USAGE_ALL_POLL_MS = 60_000L

/**
 * The usage of all agents and accounts, with no chat open (the user asked): each Claude Code account with its 5-hour, 7-day and
 * model limits (mttyd asks the usage API of each now), Codex with the limits of its newest chat, and the way to the statistics of all
 * chats. Opens from the Usage page of a chat. Back closes it.
 */
@Composable
fun UsageAllPage(mttyd: Mttyd, onClose: () -> Unit) {
    val list by mttyd.usageAll.collectAsState()
    var stats by remember { mutableStateOf(false) }
    PollWhileResumed(everyMs = USAGE_ALL_POLL_MS) { mttyd.send("usage-all") }
    FadeDialog(onClose, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false), page = true) { close ->
        val p = uiPaletteOf()
        val now by rememberNow(true)
        // A limit whose window ended: ask for the new numbers at that moment, once for each such end.
        val ended = list.orEmpty().flatMap { a ->
            (listOfNotNull(a.usage.fiveHour, a.usage.sevenDay) + a.usage.windows.map { it.limit }).filter { it.resetsAt in 1..now }.map { a.harness to it.resetsAt }
        }
        LaunchedEffect(ended) { if (ended.isNotEmpty()) mttyd.send("usage-all") }
        // The skeleton shows while it loads; the content fades in.
        val shown by androidx.compose.animation.core.animateFloatAsState(if (list != null) 1f else 0f, UiMotion.fade(), label = "usageIn")
        UiFrame("Usage", onBack = close) {
            Column(Modifier.fillMaxSize().graphicsLayer { alpha = if (list == null) 1f else shown }.verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin).padding(bottom = uiFoot())) {
                when {
                    list == null -> UiSkeletonRows(3, "Checking accounts")
                    list!!.isEmpty() -> UiNote("No limits reported yet.")
                    else -> list!!.forEach { a ->
                        val bars = usageBars(a.usage, now).filter { it.key != "context" }
                        // The keys of the limits that still count; a signed-out account gets no new numbers, so its ended ones go.
                        val live = usageBars(a.usage.live(now), now).mapTo(HashSet()) { it.key }
                        val footer = when {
                            !a.signedIn -> "Not signed in."
                            a.at == 0L -> "No data until first chat."
                            a.agent == "codex" -> "From latest chat, ${ago(a.at)}."
                            a.oldSignIn -> "From ${ago(a.at)}. A chat with this account updates it."
                            a.stale -> "Cached from ${ago(a.at)}."
                            else -> "Updated ${ago(a.at)}."
                        }
                        val agentName = agentLabel(a.harness)
                        val header = if (a.name.isBlank() || a.name.equals(agentName, ignoreCase = true)) agentName else "$agentName · ${a.name}"
                        val shownBars = bars.filter { it.key in live || a.signedIn }
                        // The header of UiGroup with the mark of the agent in its line.
                        Row(Modifier.padding(start = UiTokens.margin, top = Space.xs, bottom = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                            if (hasBrandIcon(a.agent)) { BrandIcon(a.agent, p.secondary, UiTokens.pillIcon); Spacer(Modifier.width(Space.xs)) }
                            Text(uiTitle(header), style = UiTokens.footnote, color = p.secondary)
                        }
                        UiGroup(footer = footer) {
                            if (shownBars.isEmpty()) row { UiRow("No limits reported", copy = false) }
                            shownBars.forEach { b -> row { if (b.key in live) LimitRow(b, now) else LoadingLimitRow(b, a.oldSignIn) } }
                        }
                    }
                }
                UiGroup { row { UiRow("Usage Stats", icon = Icons.Rounded.BarChart, chevron = true, copy = false) { stats = true } } }
                if (stats) UsageStatsPage(mttyd) { stats = false }
            }
        }
    }
}

/** The limits that still count at [now] (epoch s). A kept one whose window ended has reset. resetsAt == 0 means untouched quota (no active timer). */
internal fun Usage.live(now: Long) = copy(
    fiveHour = fiveHour?.takeIf { it.resetsAt == 0L || it.resetsAt > now },
    sevenDay = sevenDay?.takeIf { it.resetsAt == 0L || it.resetsAt > now },
    windows = windows.filter { it.limit.resetsAt == 0L || it.limit.resetsAt > now },
)

/** A limit whose window ended, until its new numbers come. An account that gives none in time says so. [oldSignIn]: none come before a chat renews the login. */
@Composable
private fun LoadingLimitRow(b: UsageBar, oldSignIn: Boolean) {
    var late by remember(b.key) { mutableStateOf(false) }
    val waits = !late && !oldSignIn
    LaunchedEffect(b.key) { kotlinx.coroutines.delay(LOADING_MS); late = true }
    UiRow(b.label, detail = if (waits) "Loading" else if (oldSignIn) "Has reset" else "No new numbers yet", leading = { Icon(usageIcon(b.key), null, Modifier.size(UiTokens.rowIcon), tint = uiPaletteOf().secondary) }, trailing = { if (waits) UiSpinner() })
}

/** Ours: longer than mttyd waits for the answers of the accounts (8 s). */
private const val LOADING_MS = 15_000L

/** One limit of an account: its icon, name, reset, the percent, and a bar with the even-rate mark. Red at a high use. */
@Composable
private fun LimitRow(b: UsageBar, now: Long) {
    val p = uiPaletteOf()
    val high = b.percent >= GLASS_USAGE_HIGH
    val fill = if (high) MaterialTheme.colorScheme.error else p.label
    Column {
        UiRow(
            b.label, detail = b.detail + (b.runsOut?.let { " · runs out ${forecastClock(it, now)}" } ?: ""),
            leading = { Icon(usageIcon(b.key), null, Modifier.size(UiTokens.rowIcon), tint = if (high) fill else p.secondary) },
            trailing = { Text("${b.percent.toInt()}%", style = UiTokens.title2, color = fill) },
        )
        UiBar(b.percent / 100f, Modifier.padding(horizontal = UiTokens.margin).padding(bottom = UiTokens.rowPad), color = fill, mark = b.pace?.let { it / 100f })
    }
}
