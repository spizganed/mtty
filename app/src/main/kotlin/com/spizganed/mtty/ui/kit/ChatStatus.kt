package com.spizganed.mtty.ui.kit
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.drawWithContent
import com.spizganed.mtty.*
import com.spizganed.mtty.daemon.*

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
    ChatStatus.Working -> if (s.busy) "Working" else if (s.helpers == 1) "1 helper works" else "${s.helpers} helpers work"
    ChatStatus.Failed -> "Stopped with an error"
    ChatStatus.Done -> "Done"
    ChatStatus.Limit -> "At the limit"
    ChatStatus.Idle -> null
}

@Composable
internal fun statusColor(status: ChatStatus): Color {
    val p = uiPaletteOf()
    return when (status) {
        ChatStatus.NeedsYou, ChatStatus.Limit -> p.accentText
        ChatStatus.Done -> p.green
        ChatStatus.Failed -> MaterialTheme.colorScheme.error
        else -> p.secondary
    }
}

/**
 * The face of an open chat: the icon of its project (else the mark of its agent) in a round tile, with the status as a ring round
 * it, as on its bubble: an arc that turns while it works, a full ring in the status colour when it needs you, is done or failed.
 */
@Composable
internal fun ChatFace(harness: String, path: String?, status: ChatStatus, size: Dp = 40.dp) {
    val p = uiPaletteOf()
    StatusRing(status, size) {
        Box(Modifier.size(size - 8.dp).clip(CircleShape).background(p.label.copy(alpha = 0.07f)), contentAlignment = Alignment.Center) { AgentMark(harness, p.label, size * 0.45f) }
        // The project at the corner, as Android puts the app on a bubble.
        Box(Modifier.align(Alignment.BottomEnd)) { ProjectIconAt(path, size * 0.4f) }
    }
}

/** The status as a ring round [content]: an arc that turns while it works, else a full ring in the status colour. Idle: no ring. */
@Composable
internal fun StatusRing(status: ChatStatus, size: Dp, content: @Composable BoxScope.() -> Unit) {
    val p = uiPaletteOf()
    val ring by animateColorAsState(if (status == ChatStatus.Idle) p.label.copy(alpha = 0f) else if (status == ChatStatus.Working) p.accent else statusColor(status), UiMotion.fade(), label = "ring")
    val turn = if (status == ChatStatus.Working && !Motion.reduced()) rememberMarkClock(true, Motion.PULSE) else null
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val w = 2.dp.toPx()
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

/** The mark of the agent [harness], or the terminal for a shell. */
@Composable
internal fun AgentMark(harness: String?, tint: Color, size: Dp, useTint: Boolean = false) {
    val brand = harness?.takeIf { it != SHELL }?.let(::brandOfHarness)
    if (brand != null && hasBrandIcon(brand)) BrandIcon(brand, tint, size, useTint)
    else Icon(UiIcons.Terminal, null, Modifier.size(size), tint = tint)
}

/**
 * An open chat in a list: a sleek row with its [ChatFace], the title, the status in its colour with the folder, and the start of the last
 * reply ([quote]). A chat that needs you has an accent tint and edge; [current] highlights the chat on screen with [UiTokens.Palette.bubble].
 * [trailing]: a button at the end.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OpenChatCard(
    s: Session, status: ChatStatus, modifier: Modifier = Modifier, current: Boolean = false, pinned: Boolean = false, quote: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null, onLongClick: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val p = uiPaletteOf()
    val shape = RoundedCornerShape(UiTokens.fieldRadius)
    val bg by animateColorAsState(
        when {
            current -> p.bubble
            status == ChatStatus.NeedsYou -> p.accent.copy(alpha = UiTokens.TINT_OFF)
            else -> p.group
        },
        UiMotion.fade(), label = "chatBg",
    )
    val edge by animateColorAsState(
        when {
            status == ChatStatus.NeedsYou -> p.accent.copy(alpha = 0.5f)
            current -> p.accent.copy(alpha = UiTokens.FILL)
            else -> Color.Transparent
        },
        UiMotion.fade(), label = "chatEdge",
    )
    val shell = s.window == SHELL
    val time = s.replyAt.takeIf { it > 0 }?.let { historyTime(it, System.currentTimeMillis()) }
    val words = if (s.external) OUTSIDE_LABEL else statusWords(s, status) ?: time ?: if (shell) "Shell" else "Ready"
    Row(
        modifier.pressScale(UiMotion.PRESS_CARD).fillMaxWidth().clip(shape).background(bg)
            .then(if (edge.alpha > 0f) Modifier.border(UiTokens.sheetBorderWidth, edge, shape) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick).heightIn(min = UiTokens.rowHeight)
            .padding(start = Space.sm, end = if (trailing != null) Space.xxs else Space.md, top = Space.xs, bottom = Space.xs),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.md),
    ) {
        ChatFace(s.window, s.path.takeIf { !shell }, status, size = 32.dp)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                if (pinned) Icon(Icons.Rounded.PushPin, "Pinned", Modifier.size(UiTokens.detailIcon), tint = p.secondary)
                Text(s.title.ifBlank { if (shell) s.name else "New chat" }, style = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = if (current) p.accentText else p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val strong = status != ChatStatus.Idle
                UiSwapText(words, UiTokens.footnote.copy(fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal), statusColor(status))
                folderName(s.path)?.let { Text(" · $it", style = UiTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            quote?.takeIf { it.isNotBlank() }?.let { Text(it.replace(SPACES, " "), Modifier.padding(top = Space.xxs), style = UiTokens.footnote, color = p.label.copy(alpha = 0.75f), maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        trailing?.invoke(this)
    }
}

/** A past chat in a list: one line of the box of the past chats ([boxRow]), so it never looks like an open chat. A tap wakes it. [note]: the words at the end, then [time], in the accent when it is of today ([fresh]). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PastChatRow(
    harness: String, title: String, note: String, modifier: Modifier = Modifier, noteColor: Color? = null, pinned: Boolean = false, detail: String? = null,
    time: String? = null, fresh: Boolean = false,
    onLongClick: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val p = uiPaletteOf()
    Row(
        modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .heightIn(min = UiTokens.rowHeight).padding(horizontal = Space.md),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.md),
    ) {
        AgentMark(harness, p.secondary, UiTokens.pillIcon)
        if (pinned) Icon(Icons.Rounded.PushPin, "Pinned", Modifier.size(UiTokens.detailIcon), tint = p.secondary)
        Column(Modifier.weight(1f)) {
            Text(title.ifBlank { "Chat" }, style = UiTokens.subhead, color = p.label.copy(alpha = 0.78f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            detail?.let { Text(it, style = UiTokens.caption1, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Row {
            Text(note, style = UiTokens.caption1, color = noteColor ?: p.secondary, maxLines = 1)
            time?.let { Text(" · ", style = UiTokens.caption1, color = p.secondary); Text(it, style = UiTokens.caption1, color = if (fresh) p.accentText else p.secondary, maxLines = 1) }
        }
    }
}

/**
 * One row of a box in a lazy list: the box is one card with a line round it, and a hairline between its rows. [first] and [last] have
 * the round corners.
 */
@Composable
internal fun Modifier.boxRow(first: Boolean, last: Boolean): Modifier {
    val p = uiPaletteOf()
    val r = UiTokens.fieldRadius
    val shape = RoundedCornerShape(topStart = if (first) r else 0.dp, topEnd = if (first) r else 0.dp, bottomStart = if (last) r else 0.dp, bottomEnd = if (last) r else 0.dp)
    return clip(shape).background(p.group).drawWithContent {
        drawContent()
        val w = UiTokens.sheetBorderWidth.toPx()
        val out = r.toPx() * 2
        // The outline of the whole box, of which this row shows its part.
        val top = if (first) w / 2 else -out
        val bottom = if (last) size.height - w / 2 else size.height + out
        drawRoundRect(p.edge, Offset(w / 2, top), Size(size.width - w, bottom - top), androidx.compose.ui.geometry.CornerRadius(r.toPx() - w / 2), Stroke(w))
        if (!last) { val h = UiTokens.hairline.toPx(); drawRect(p.separator, Offset(Space.md.toPx(), size.height - h), Size(size.width - 2 * Space.md.toPx(), h)) }
    }
}

/** The line between two groups of chats. */
@Composable
internal fun ChatsDivider(modifier: Modifier = Modifier) =
    Box(modifier.fillMaxWidth().padding(vertical = Space.sm), contentAlignment = Alignment.Center) { Box(Modifier.width(UiTokens.hit).height(2.dp).clip(Corners.pill).background(uiPaletteOf().edge)) }

private val SPACES = Regex("\\s+")
