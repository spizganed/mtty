package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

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
 * model limits (mttyd asks the usage API of each now), Codex with the limits of its newest chat, then the token history of all
 * chats. Opens from the Usage page of a chat. Back closes it.
 */
@Composable
fun UsageAllPage(mttyd: Mttyd, onClose: () -> Unit) {
    val list by mttyd.usageAll.collectAsState()
    val history by mttyd.usageHistory.collectAsState()
    LaunchedEffect(Unit) { mttyd.send("usage-history", "days" to USAGE_HISTORY_DAYS) }
    PollWhileResumed(everyMs = USAGE_ALL_POLL_MS) { mttyd.send("usage-all") }
    FadeDialog(onClose, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false), page = true) { close ->
        val p = uiPaletteOf()
        val now by rememberNow(true)
        // The skeleton shows while it loads; the content fades in.
        val shown by androidx.compose.animation.core.animateFloatAsState(if (list != null) 1f else 0f, UiMotion.fade(), label = "usageIn")
        UiFrame("All Usage", subtitle = "Every account, no chat needed", onBack = close) {
            Column(Modifier.fillMaxSize().graphicsLayer { alpha = if (list == null) 1f else shown }.verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin).padding(bottom = uiFoot())) {
                when {
                    list == null -> UiSkeletonRows(3, "Asking each account")
                    list!!.isEmpty() -> UiNote("No account reports limits. Claude Code, Antigravity and Codex do, after you sign in.")
                    else -> list!!.forEach { a ->
                        // A kept limit whose window ended since says nothing now: it has reset. resetsAt == 0 means untouched quota (no active timer).
                        val live = a.usage.copy(
                            fiveHour = a.usage.fiveHour?.takeIf { it.resetsAt == 0L || it.resetsAt > now },
                            sevenDay = a.usage.sevenDay?.takeIf { it.resetsAt == 0L || it.resetsAt > now },
                            windows = a.usage.windows.filter { it.limit.resetsAt == 0L || it.limit.resetsAt > now },
                        )
                        val expired = listOfNotNull(a.usage.fiveHour, a.usage.sevenDay).size + a.usage.windows.size - (listOfNotNull(live.fiveHour, live.sevenDay).size + live.windows.size)
                        val bars = usageBars(live, now).filter { it.key != "context" }
                        val footer = when {
                            !a.signedIn -> "Not signed in."
                            a.at == 0L -> "No numbers yet: a first chat on this account gives them."
                            a.agent == "codex" -> "From the newest Codex chat, ${ago(a.at)}. Codex has no usage service to ask."
                            a.stale -> "Kept numbers from ${ago(a.at)}: the usage service did not answer now."
                            else -> "Updated ${ago(a.at)}."
                        }
                        val agentName = agentLabel(a.harness)
                        val header = if (a.name.isBlank() || a.name.equals(agentName, ignoreCase = true)) agentName else "$agentName · ${a.name}"
                        UiGroup(header = header, footer = footer) {
                            if (bars.isEmpty()) row { UiRow(if (expired > 0) "Reset since the last numbers" else "No limits reported", copy = false, leading = { BrandIcon(a.agent, p.secondary, 24.dp) }) }
                            else if (expired > 0) row { UiRow("Some limits reset since these numbers", copy = false) }
                            bars.forEach { b -> row { LimitRow(b, now) } }
                        }
                    }
                }
                history?.let { UsageStats(it) }
                // Linked accounts have one folder of chats: nothing in it says which account a chat ran on.
                if (history != null && list.orEmpty().count { it.agent == "claude" } > 1) UiNote("Your Claude Code accounts share their chats, so the tokens of all of them count for the first one.")
            }
        }
    }
}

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
            trailing = { Text("${b.percent.toInt()} %", style = UiTokens.title2, color = fill) },
        )
        UiBar(b.percent / 100f, Modifier.padding(horizontal = UiTokens.margin).padding(bottom = UiTokens.rowPad), color = fill, mark = b.pace?.let { it / 100f })
    }
}
