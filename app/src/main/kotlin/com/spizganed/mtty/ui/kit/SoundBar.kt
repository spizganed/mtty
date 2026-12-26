package com.spizganed.mtty.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import com.spizganed.mtty.App
import com.spizganed.mtty.platform.SoundStream

/** A program that this chat started plays sound: it is muted until the user asks for it. A program with no chat shows in every chat. */
@Composable
internal fun SoundBar(session: String?) {
    val p = uiPaletteOf()
    val sound = (LocalContext.current.applicationContext as App).sound
    val state by sound.state.collectAsState()
    val here = state.list.filter { !it.agent && (it.session == null || it.session == session) }
    // The muted ones ask first. One bar, so a script with many sounds does not fill the chat.
    val now = here.firstOrNull { !it.on } ?: here.firstOrNull()
    val last = remember { arrayOfNulls<SoundStream>(1) }
    if (now != null) last[0] = now
    UiReveal(now != null) {
        val s = last[0] ?: return@UiReveal
        val shape = RoundedCornerShape(UiTokens.groupRadius)
        Row(
            Modifier.fillMaxWidth().clip(shape).background(p.group).border(UiTokens.sheetBorderWidth, p.edge, shape).padding(start = UiTokens.margin, end = UiTokens.gap, top = Space.sm, bottom = Space.sm),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap),
        ) {
            Icon(if (s.on) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff, null, Modifier.size(UiTokens.compactMark), tint = p.secondary)
            Column(Modifier.weight(1f)) {
                Text("${s.name} plays sound", style = UiTokens.subhead, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                UiSwapText(if (s.on) "You hear it" else if (here.size > 1) "Muted, and ${here.size - 1} more" else "Muted", UiTokens.caption1, p.secondary)
            }
            UiButton(if (s.on) "Mute" else "Unmute", small = true, prominent = !s.on) { sound.hear(s, !s.on) }
        }
    }
}
