package com.spizganed.mtty.ui.kit
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.rounded.Check
import androidx.compose.foundation.layout.height
import com.spizganed.mtty.*
import com.spizganed.mtty.daemon.*

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * What an open chat is doing, in one place: the drawer, the home, the bar of a chat, a bubble and an alert all say the same.
 * The order is the order of the lists: what needs you is first.
 */
enum class ChatStatus {
    /** It asks for an answer or a sign-in, or the step limit paused it. */
    NeedsYou,
    /** A turn runs, or helpers work on after it. */
    Working,
    /** The last turn ended with an error that you did not see yet. */
    Failed,
    /** A reply that you did not see yet. */
    Done,
    /** A usage limit stops it. */
    Limit,
    Idle,
}

/** The status of [s]. [unread]: its last turn ended while no window showed it ([Unread]). */
fun chatStatus(s: Session, unread: Boolean): ChatStatus = when {
    s.prompt != null || s.login != null || (s.paused > 0 && !s.busy) -> ChatStatus.NeedsYou
    s.busy || s.helpers > 0 -> ChatStatus.Working
    s.limit != null -> ChatStatus.Limit
    unread -> if (s.failed) ChatStatus.Failed else ChatStatus.Done
    else -> ChatStatus.Idle
}

/** The words of a status. An idle chat has none: it shows its time. */
fun statusWords(s: Session, status: ChatStatus): String? = when (status) {
    ChatStatus.NeedsYou -> if (s.prompt != null) "Needs you" else if (s.login != null) "Sign in" else "Paused"
    ChatStatus.Working -> if (s.busy) "Working" else if (s.helpers == 1) "1 subagent" else "${s.helpers} subagents"
    ChatStatus.Failed -> "Failed"
    ChatStatus.Done -> "Done"
    ChatStatus.Limit -> "At the limit"
    ChatStatus.Idle -> null
}

/** The word of an open chat in a list, with the status that colors it. A list always says one: a seen chat stays "Done" or "Failed", a new one is "Ready". */
internal fun listWords(s: Session, status: ChatStatus): Pair<String, ChatStatus> = statusWords(s, status)?.let { it to status } ?: when {
    s.failed -> "Failed" to ChatStatus.Failed
    s.replyAt > 0 -> "Done" to ChatStatus.Done
    else -> "Ready" to ChatStatus.Idle
}

/** A running clock from 00:00: "00:42", "12:05", "1:02:05", "2d 04:10". */
internal fun openClock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    return when {
        s < 3600 -> "%02d:%02d".format(java.util.Locale.US, m, s % 60)
        s < 86_400 -> "%d:%02d:%02d".format(java.util.Locale.US, h, m, s % 60)
        else -> "%dd %02d:%02d".format(java.util.Locale.US, s / 86_400, h % 24, m)
    }
}

/** How long a chat is open, since [at] (ms). Its own part: only this text changes each second. */
@Composable
internal fun OpenFor(at: Long, color: Color = uiPaletteOf().secondary, before: String = "", active: Boolean = true) {
    val now by rememberNow(active)
    val ink by animateColorAsState(color, UiMotion.fade(), label = "openClock")
    Text(before + openClock(now * 1000 - at), style = UiTokens.caption1.copy(fontFeatureSettings = "tnum"), color = ink, maxLines = 1)
}

/** The words of a chat in a list that has [StatusMark] too: null for what the mark says alone. */
internal fun rowWords(s: Session, status: ChatStatus): String? = if (status == ChatStatus.Idle || status == ChatStatus.Working || status == ChatStatus.Done) null else statusWords(s, status)

@Composable
internal fun statusColor(status: ChatStatus): Color {
    val p = uiPaletteOf()
    return when (status) {
        ChatStatus.NeedsYou -> p.accentText
        ChatStatus.Working -> p.accentText
        ChatStatus.Done -> p.green
        ChatStatus.Failed -> MaterialTheme.colorScheme.error
        else -> p.secondary
    }
}

/**
 * The face of an open chat over the message box ([ChatStrip]): the mark of its agent in a round tile, with the status as a ring round it,
 * as on its bubble: an arc that turns while it works, a full ring in the status colour when it needs you, is done or failed.
 */
@Composable
internal fun ChatFace(harness: String, path: String?, status: ChatStatus, size: Dp = 40.dp) {
    val p = uiPaletteOf()
    StatusRing(status, size) {
        Box(Modifier.size(size - Space.sm).clip(CircleShape).background(p.label.copy(alpha = UiTokens.BUTTON_OFF)), contentAlignment = Alignment.Center) { AgentMark(harness, p.label, size * 0.45f) }
        // The project at the corner, as Android puts the app on a bubble.
        Box(Modifier.align(Alignment.BottomEnd)) { ProjectIconAt(path, size * 0.4f) }
    }
}

/** The status as a ring round [content]: an arc that turns while it works, else a full ring in the status colour. Idle: no ring. */
@Composable
internal fun StatusRing(status: ChatStatus, size: Dp, content: @Composable BoxScope.() -> Unit) {
    val p = uiPaletteOf()
    val ring by animateColorAsState(if (status == ChatStatus.Idle) p.label.copy(alpha = 0f) else statusColor(status), UiMotion.fade(), label = "ring")
    val turn = if (status == ChatStatus.Working && !Motion.off()) rememberMarkClock(true, Motion.PULSE) else null
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size).graphicsLayer {}) {
            val w = Space.xxs.toPx()
            val at = Offset(w / 2, w / 2)
            val area = Size(this.size.width - w, this.size.height - w)
            if (status == ChatStatus.Working) {
                drawArc(ring.copy(alpha = ring.alpha * 0.25f), 0f, 360f, false, at, area, style = Stroke(w))
                drawArc(ring, turn?.let { it.value * 360f } ?: -90f, 100f, false, at, area, style = Stroke(w, cap = StrokeCap.Round))
            } else drawArc(ring, 0f, 360f, false, at, area, style = Stroke(w))
        }
        content()
    }
}

/** The status at the end of a row: the spinner, the check, the X, a dot for "needs you", or a laptop for a chat outside mtty. Idle: nothing. */
@Composable
internal fun StatusMark(status: ChatStatus, external: Boolean = false) {
    val p = uiPaletteOf()
    if (external) Icon(UiIcons.Laptop, null, Modifier.size(UiTokens.detailIcon), tint = p.secondary)
    else if (status == ChatStatus.Working) Box(Modifier.semantics { contentDescription = "Working" }) { StatusRing(status, UiTokens.detailIcon) {} }
    else if (status == ChatStatus.Done || status == ChatStatus.Failed) Icon(if (status == ChatStatus.Done) Icons.Rounded.Check else UiIcons.Close, status.name, Modifier.size(UiTokens.detailIcon), tint = statusColor(status))
    else if (status != ChatStatus.Idle) Box(Modifier.size(UiTokens.statusDot).clip(CircleShape).background(if (status == ChatStatus.NeedsYou) p.accent else statusColor(status)))
}

/** The mark of the agent [harness], or the terminal for a shell. */
@Composable
internal fun AgentMark(harness: String?, tint: Color, size: Dp, useTint: Boolean = false) {
    val brand = harness?.takeIf { it != SHELL }?.let(::brandOfHarness)
    if (brand != null && hasBrandIcon(brand)) BrandIcon(brand, tint, size, useTint)
    else Icon(UiIcons.Terminal, null, Modifier.size(size), tint = tint)
}

/** One flat row of a list of chats: [mark] in its slot, the title (two lines with a large font), [line] under it and [end] at the end. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(
    mark: @Composable () -> Unit, title: String, style: TextStyle, ink: Color, pinned: Boolean, modifier: Modifier,
    onLongClick: (() -> Unit)?, onClick: () -> Unit, line: @Composable () -> Unit, end: @Composable () -> Unit,
) {
    Row(
        modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = onLongClick?.let { "Options" })
            .heightIn(min = UiTokens.hit).padding(horizontal = UiTokens.menuRowPad, vertical = UiTokens.rowPad),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.md),
    ) {
        Box(Modifier.size(UiTokens.menuMarkSlot), contentAlignment = Alignment.Center) { mark() }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                if (pinned) Icon(Icons.Rounded.PushPin, "Pinned", Modifier.size(UiTokens.detailIcon), tint = uiPaletteOf().secondary)
                Text(title, style = style, color = ink, maxLines = if (largeFont()) 2 else 1, overflow = TextOverflow.Ellipsis)
            }
            line()
        }
        end()
    }
}

/** The font of the phone is so large that a title needs two lines, and a terminal the whole width. */
@Composable
internal fun largeFont() = LocalDensity.current.fontScale >= UiTokens.LARGE_FONT_SCALE

@Composable
private fun QuietLine(text: String) = Text(text, style = UiTokens.caption1, color = uiPaletteOf().secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)

/**
 * An open chat: the mark of its agent, the title, its status with the folder, and the [StatusMark]. Only a chat that needs you has the
 * accent; the chat on screen ([current]) has a quiet fill. Each is a box of its own ([glass]).
 */
@Composable
internal fun OpenChatRow(s: Session, status: ChatStatus, current: Boolean = false, pinned: Boolean = false, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val p = uiPaletteOf()
    val needs = status == ChatStatus.NeedsYou
    val shape = Corners.row
    val edge by animateColorAsState(if (needs) p.accent.copy(alpha = UiTokens.BUTTON_LINE) else if (current) p.secondary else p.edge, UiMotion.fade(), label = "chatEdge")
    // The mark at the end says what works and what is done. Words come only for what the user must do something about.
    val words = if (s.external) OUTSIDE_LABEL else rowWords(s, status)
    ChatRow(
        { AgentMark(s.window, if (s.external) p.secondary else p.label, UiTokens.menuMark, useTint = s.external) },
        sessionTitle(s),
        if (current || needs) UiTokens.chatRow.copy(fontWeight = FontWeight.SemiBold) else UiTokens.chatRow, p.label, pinned,
        Modifier.pressScale(UiMotion.PRESS_CARD).glass(shape, line = edge).semantics { selected = current },
        onLongClick, onClick,
        line = {
            val folder = folderName(s.path)
            Row {
                words?.let { UiSwapText(it, UiTokens.caption1.copy(fontWeight = FontWeight.SemiBold), p.label) }
                folder?.let { QuietLine((if (words != null) " · " else "") + it) }
            }
        },
        end = {
            if (s.startedAt > 0) OpenFor(s.startedAt, statusColor(status))
            StatusMark(status, s.external)
        },
    )
}

/**
 * A closed chat: a quiet title, the mark of its agent in its color, and its time at the end in quiet gray, or [note] in its place. [detail]: a line under the title. One that runs outside mtty
 * ([HistoryEntry.external]) looks open.
 */
@Composable
internal fun PastChatRow(e: HistoryEntry, pinned: Boolean, detail: String?, note: String?, onLongClick: () -> Unit, onClick: () -> Unit) {
    val p = uiPaletteOf()
    ChatRow(
        { AgentMark(e.harness, p.label, if (e.external) UiTokens.menuMark else UiTokens.pastMark) },
        e.title.ifBlank { "Chat" }, if (e.external) UiTokens.chatRow else UiTokens.subhead, if (e.external) p.label else p.label.copy(alpha = UiTokens.PAST_TITLE), pinned,
        Modifier.glass(Corners.row), onLongClick, onClick,
        line = { (if (e.external) "${e.whenText()} · ${historyFolder(e.cwd)}" else detail)?.let { QuietLine(it) } },
        end = {
            if (e.external) StatusMark(ChatStatus.Idle, external = true)
            else if (e.failed != null) Text(e.whenText(), style = UiTokens.caption1, color = MaterialTheme.colorScheme.error)
            else Text(note ?: historyTime(e.modified, System.currentTimeMillis()), style = UiTokens.caption1, color = p.secondary, maxLines = 1)
        },
    )
}

private val SHELL_NUMBER = Regex("-shell-(\\d+)$")

/** The title of a session in a list. mttyd titles a shell with its session name ("root-2-shell-2"): that one reads "Terminal 2". */
internal fun sessionTitle(s: Session): String = when {
    s.window != SHELL -> s.title.ifBlank { "New Chat" }
    s.title.isNotBlank() && s.title != s.name -> s.title
    else -> listOfNotNull("Terminal", SHELL_NUMBER.find(s.name)?.groupValues?.get(1)).joinToString(" ")
}

/** An open terminal: a pill with its name, as high to the touch as a row. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TerminalPill(s: Session, status: ChatStatus, current: Boolean, pinned: Boolean, onLongClick: () -> Unit, onClick: () -> Unit) {
    val p = uiPaletteOf()
    val fill by animateColorAsState(if (current) p.control else p.control.copy(alpha = 0f), UiMotion.fade(), label = "pillFill")
    Box(
        Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = UiTokens.hit)
            .combinedClickable(remember { MutableInteractionSource() }, null, onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Options").semantics { selected = current },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.fillMaxWidth().glass(Corners.pill, tint = fill).heightIn(min = UiTokens.composerButton).padding(horizontal = Space.md),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Icon(if (pinned) Icons.Rounded.PushPin else UiIcons.Terminal, if (pinned) "Pinned terminal" else "Terminal", Modifier.size(UiTokens.detailIcon), tint = p.secondary)
            Text(sessionTitle(s), Modifier.weight(1f), style = UiTokens.footnote, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box(Modifier.semantics { statusWords(s, status)?.let { contentDescription = it } }) { StatusMark(status) }
        }
    }
}

/** The head of a part of the chat list: the open chats, the closed ones. */
@Composable
internal fun ListHead(text: String, icon: ImageVector, modifier: Modifier = Modifier) = Row(
    modifier.fillMaxWidth().padding(start = UiTokens.menuRowPad, end = UiTokens.menuRowPad, top = Space.md, bottom = Space.xs).semantics { heading() },
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm),
) {
    Icon(icon, null, Modifier.size(UiTokens.detailIcon), tint = uiPaletteOf().secondary)
    Text(text, style = UiTokens.footnote, color = uiPaletteOf().secondary)
}
