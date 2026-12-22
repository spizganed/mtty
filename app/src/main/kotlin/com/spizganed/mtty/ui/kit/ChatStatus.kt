package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.daemon.*

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.rounded.Terminal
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
 * What an open chat is doing, in one place: the drawer, the Chats page, the bar of a chat, a bubble and an alert all say the same.
 * The order is the order of the lists: what needs you is first.
 */
enum class ChatStatus {
    /** It asks for an answer, or for a sign-in. */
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
    s.prompt != null || s.login != null -> ChatStatus.NeedsYou
    s.busy || s.helpers > 0 -> ChatStatus.Working
    s.limit != null -> ChatStatus.Limit
    unread -> if (s.failed) ChatStatus.Failed else ChatStatus.Done
    else -> ChatStatus.Idle
}

/** The words of a status. An idle chat has none: it shows its time. */
fun statusWords(s: Session, status: ChatStatus): String? = when (status) {
    ChatStatus.NeedsYou -> if (s.prompt == null) "Sign in" else "Needs you"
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
    val turn = if (status == ChatStatus.Working && !Motion.reduced())
        rememberInfiniteTransition(label = "face").animateFloat(0f, 360f, infiniteRepeatable(tween(Motion.PULSE, easing = LinearEasing)), label = "faceTurn") else null
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val w = 2.dp.toPx()
            val at = Offset(w / 2, w / 2)
            val area = Size(this.size.width - w, this.size.height - w)
            if (status == ChatStatus.Working) {
                drawArc(ring.copy(alpha = ring.alpha * 0.25f), 0f, 360f, false, at, area, style = Stroke(w))
                drawArc(ring, turn?.value ?: -90f, 100f, false, at, area, style = Stroke(w, cap = StrokeCap.Round))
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
    else Icon(Icons.Rounded.Terminal, null, Modifier.size(size), tint = tint)
}

/**
 * An open chat in a list: a card with its [ChatFace], the title, the status in its colour with the folder, and the start of the last
 * reply ([quote]). A chat that needs you has an accent edge. [current]: the chat on screen. [trailing]: a button at the end.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OpenChatCard(
    s: Session, status: ChatStatus, modifier: Modifier = Modifier, current: Boolean = false, pinned: Boolean = false, quote: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null, onLongClick: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val p = uiPaletteOf()
    val shape = RoundedCornerShape(UiTokens.fieldRadius)
    val edge by animateColorAsState(if (status == ChatStatus.NeedsYou) p.accent.copy(alpha = 0.6f) else if (current) p.label.copy(alpha = 0.35f) else p.edge, UiMotion.fade(), label = "chatEdge")
    val shell = s.window == SHELL
    val time = s.replyAt.takeIf { it > 0 }?.let { historyTime(it, System.currentTimeMillis()) }
    val words = if (s.external) OUTSIDE_LABEL else statusWords(s, status) ?: time ?: if (shell) "Shell" else "Ready"
    Row(
        modifier.pressScale(UiMotion.PRESS_CARD).fillMaxWidth().clip(shape).background(p.group).border(1.dp, edge, shape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick).heightIn(min = 60.dp).padding(start = 10.dp, end = if (trailing != null) 0.dp else 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ChatFace(s.window, s.path.takeIf { !shell }, status)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (pinned) Icon(Icons.Rounded.PushPin, "Pinned", Modifier.size(14.dp), tint = p.secondary)
                Text(s.title.ifBlank { if (shell) s.name else "New chat" }, style = UiTokens.body.copy(fontWeight = FontWeight.SemiBold), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val strong = status != ChatStatus.Idle
                UiSwapText(words, UiTokens.footnote.copy(fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal), statusColor(status))
                folderName(s.path)?.let { Text(" · $it", style = UiTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            quote?.takeIf { it.isNotBlank() }?.let { Text(it.replace(SPACES, " "), Modifier.padding(top = 2.dp), style = UiTokens.footnote, color = p.label.copy(alpha = 0.75f), maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        trailing?.invoke(this)
    }
}

/** A past chat in a list: one quiet line with no card, so it never looks like an open chat. A tap wakes it. [note]: the folder or the time at the end. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PastChatRow(
    harness: String, title: String, note: String, modifier: Modifier = Modifier, noteColor: Color? = null, pinned: Boolean = false, detail: String? = null,
    onLongClick: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val p = uiPaletteOf()
    Row(
        modifier.pressScale(UiMotion.PRESS_CARD).fillMaxWidth().clip(RoundedCornerShape(UiTokens.fieldRadius)).combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .heightIn(min = UiTokens.rowHeight).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AgentMark(harness, p.secondary, 16.dp, useTint = true)
        if (pinned) Icon(Icons.Rounded.PushPin, "Pinned", Modifier.size(14.dp), tint = p.secondary)
        Column(Modifier.weight(1f)) {
            Text(title.ifBlank { "Chat" }, style = UiTokens.subhead, color = p.label.copy(alpha = 0.72f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            detail?.let { Text(it, style = UiTokens.caption1, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Text(note, style = UiTokens.caption1, color = noteColor ?: p.secondary, maxLines = 1)
    }
}

/** The header of a group of chats: "Open" with its count, or a quiet "Earlier". */
@Composable
internal fun ChatsHeader(text: String, count: Int? = null, quiet: Boolean = false, modifier: Modifier = Modifier, end: (@Composable () -> Unit)? = null) {
    val p = uiPaletteOf()
    Row(modifier.fillMaxWidth().padding(start = 4.dp, top = if (quiet) 20.dp else 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, style = if (quiet) UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold) else UiTokens.headline, color = if (quiet) p.secondary else p.label)
        count?.let { UiCountText(it, UiTokens.headline, p.secondary) }
        Box(Modifier.weight(1f))
        end?.invoke()
    }
}

private val SPACES = Regex("\\s+")
