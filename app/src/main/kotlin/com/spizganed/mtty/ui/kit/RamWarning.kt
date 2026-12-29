package com.spizganed.mtty.ui.kit

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import com.spizganed.mtty.App
import com.spizganed.mtty.platform.LowMemory
import com.spizganed.mtty.ui.settings.PollWhileResumed
import com.spizganed.mtty.ui.settings.SvcEntry
import com.spizganed.mtty.ui.settings.SvcState
import com.spizganed.mtty.ui.settings.bytesText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val RAM_CHECK_MS = 10_000L
/** Ours: a smaller server frees nothing that the phone would feel. */
private const val RAM_WORTH = 50L shl 20

/**
 * While the phone is short of RAM: the biggest server of the user, with Stop. Only servers: mttyd stops idle build daemons by itself, and
 * nobody can tell for another program if an agent needs it.
 */
@Composable
internal fun RamWarning(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val services = (context.applicationContext as App).services
    val list by services.list.collectAsState()
    val states by services.states.collectAsState()
    val live = list.filter { !it.feature && (states[it.id] == SvcState.Running || states[it.id] == SvcState.Starting) }
    var biggest by remember { mutableStateOf<Pair<SvcEntry, Long>?>(null) }
    var shown by remember { mutableStateOf(biggest) }
    PollWhileResumed(live, everyMs = RAM_CHECK_MS) {
        biggest = withContext(Dispatchers.IO) {
            if (live.isEmpty() || !LowMemory.isLow(context)) null
            else live.map { it to services.memoryBytes(setOf(it.id)) }.maxByOrNull { it.second }?.takeIf { it.second >= RAM_WORTH }
        }
        biggest?.let { shown = it }
    }
    val red = MaterialTheme.colorScheme.error
    AnimatedVisibility(biggest != null, modifier, enter = fadeIn(UiMotion.fade()), exit = fadeOut(UiMotion.fade())) {
        val (s, bytes) = shown ?: return@AnimatedVisibility
        Row(
            Modifier.glass(Corners.row, line = red).heightIn(min = UiTokens.hit).padding(start = UiTokens.margin, end = Space.sm),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Icon(UiIcons.Warning, null, Modifier.size(UiTokens.pillIcon), tint = red)
            Text("Low RAM · ${s.label}, ${bytesText(bytes)}", Modifier.weight(1f, fill = false), style = UiTokens.subhead, color = uiPaletteOf().label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            UiButton("Stop", small = true, destructive = true) { services.stop(s.id) }
        }
    }
}
