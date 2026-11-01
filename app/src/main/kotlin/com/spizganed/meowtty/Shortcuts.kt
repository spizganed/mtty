package com.spizganed.meowtty

import android.content.SharedPreferences
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.roundToInt

/**
 * A shortcut at the foot of the session drawer. [page] opens a page of Settings; no page: [Screen] opens.
 * Settings is locked: it always stays in the row.
 */
enum class Shortcut(val label: String, val icon: ImageVector, val screen: Screen, val page: String? = null) {
    History("History", Icons.Rounded.History, Screen.History),
    Files("Files", Icons.Rounded.Folder, Screen.Files),
    Desktop("Desktop", Icons.Rounded.DesktopWindows, Screen.Settings, "Desktop"),
    Storage("Storage", Icons.Rounded.Storage, Screen.Settings, "Storage"),
    Services("Services", Icons.Rounded.Dns, Screen.Services),
    Linux("Linux", Icons.Rounded.Layers, Screen.Settings, "Linux"),
    LocalAi("Local AI", Icons.Rounded.Memory, Screen.Settings, "Local"),
    Sync("Syncthing", Icons.Rounded.Sync, Screen.Settings, "Sync"),
    Settings("Settings", Icons.Rounded.Settings, Screen.Settings),
}

/** The shortcuts of the drawer, in their order. At most [MAX]: a grid of 4 x 2. Settings is always in the list. */
class ShortcutPrefs(private val prefs: SharedPreferences) {
    val list = MutableStateFlow(load())

    private fun load(): List<Shortcut> {
        val saved = prefs.getString(KEY, null)?.split(',')?.mapNotNull { n -> Shortcut.entries.firstOrNull { it.name == n } }
        val l = (saved ?: DEFAULT).distinct().take(MAX)
        return if (Shortcut.Settings in l) l else l.take(MAX - 1) + Shortcut.Settings
    }

    fun set(l: List<Shortcut>) {
        list.value = l
        prefs.edit().putString(KEY, l.joinToString(",") { it.name }).apply()
    }

    companion object {
        const val MAX = 8
        const val COLUMNS = 4
        private const val KEY = "drawer.shortcuts"
        val DEFAULT = listOf(Shortcut.History, Shortcut.Files, Shortcut.Settings)
    }
}

/**
 * The grid of shortcuts, 4 in a row. In the drawer a tap opens one, and a long press opens the Shortcuts page of Settings.
 * In [editing] (that page) the tiles shake: a drag moves a tile, a tap removes it. Settings has a lock: it cannot go.
 */
@Composable
fun ShortcutGrid(prefs: ShortcutPrefs, editing: Boolean, onOpen: (Shortcut) -> Unit, onEdit: () -> Unit = {}) {
    val cs = MaterialTheme.colorScheme
    val view = LocalView.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val list by prefs.list.collectAsState()
    var dragging by remember { mutableStateOf<Shortcut?>(null) }
    var drag by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val shake = if (editing && !Motion.reduced()) {
        rememberInfiniteTransition(label = "shake").animateFloat(-1.5f, 1.5f, infiniteRepeatable(tween(140), RepeatMode.Reverse), label = "angle").value
    } else 0f
    val cols = ShortcutPrefs.COLUMNS
    val slots = if (editing) ShortcutPrefs.MAX else list.size
    val rows = (slots + cols - 1) / cols
    val gap = Space.sm
    val tileH = 64.dp
    // One layer for all tiles: each tile sits at the place of its index and glides there when the order changes.
    // A dragged tile keeps its gesture while it moves between rows.
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().height(tileH * rows + gap * (rows - 1).coerceAtLeast(0))) {
        val tileW = (maxWidth - gap * (cols - 1)) / cols
        val stepX = with(density) { (tileW + gap).toPx() }
        val stepY = with(density) { (tileH + gap).toPx() }
        fun place(i: Int) = IntOffset(((i % cols) * stepX).roundToInt(), ((i / cols) * stepY).roundToInt())
        // The empty places of the edit mode: a shortcut can go there.
        if (editing) for (i in list.size until slots) {
            Box(
                Modifier.offset { place(i) }.size(tileW, tileH).clip(Corners.large).background(cs.surface.copy(alpha = 0.5f)),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Add, null, tint = cs.onSurfaceVariant) }
        }
        list.forEachIndexed { i, s ->
            androidx.compose.runtime.key(s) {
                val locked = s == Shortcut.Settings
                val moving = dragging == s
                val home by androidx.compose.animation.core.animateIntOffsetAsState(place(i), Motion.settle(), label = "tile")
                Box(
                    Modifier
                        .zIndex(if (moving) 1f else 0f)
                        .offset { if (moving) place(i) + IntOffset(drag.x.roundToInt(), drag.y.roundToInt()) else home }
                        .size(tileW, tileH)
                        .graphicsLayer {
                            rotationZ = if (moving) 0f else if (i % 2 == 0) shake else -shake
                            val up = if (moving) 1.08f else 1f
                            scaleX = up; scaleY = up
                            shadowElevation = if (moving) 8.dp.toPx() else 0f
                            shape = Corners.large; clip = false
                        }
                        .then(
                            if (editing) Modifier.pointerInput(s) {
                                detectDragGestures(
                                    onDragStart = { dragging = s; drag = androidx.compose.ui.geometry.Offset.Zero; view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) },
                                    onDragEnd = { dragging = null; drag = androidx.compose.ui.geometry.Offset.Zero },
                                    onDragCancel = { dragging = null; drag = androidx.compose.ui.geometry.Offset.Zero },
                                ) { change, amount ->
                                    change.consume()
                                    drag += amount
                                    val now = prefs.list.value
                                    val at = now.indexOf(s)
                                    // The place under the finger: the tile goes there, and the others make room.
                                    val col = ((at % cols) + (drag.x / stepX).roundToInt()).coerceIn(0, cols - 1)
                                    val row = ((at / cols) + (drag.y / stepY).roundToInt()).coerceIn(0, (now.size - 1) / cols)
                                    val to = (row * cols + col).coerceIn(0, now.size - 1)
                                    if (to != at) {
                                        prefs.set(now.toMutableList().apply { add(to, removeAt(at)) })
                                        val from = place(at); val dest = place(to)
                                        drag -= androidx.compose.ui.geometry.Offset((dest.x - from.x).toFloat(), (dest.y - from.y).toFloat())
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                }
                            } else Modifier,
                        ),
                ) {
                    Column(
                        Modifier.fillMaxSize().clip(Corners.large).background(cs.surface)
                            .combinedClickable(
                                onLongClick = if (editing) null else ({ view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); onEdit() }),
                                onLongClickLabel = if (editing) null else "Edit the shortcuts",
                            ) {
                                if (!editing) onOpen(s)
                                else if (!locked) { view.performHapticFeedback(HapticFeedbackConstants.CONFIRM); prefs.set(prefs.list.value - s) }
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(s.icon, null, tint = cs.primary)
                        Spacer(Modifier.size(Space.xs))
                        Text(s.label, color = cs.onSurfaceVariant, fontSize = TextSize.caption, maxLines = 1)
                    }
                    // The badge of the edit mode: minus removes the tile, the lock says it stays.
                    androidx.compose.animation.AnimatedVisibility(editing, Modifier.align(Alignment.TopEnd).offset(4.dp, (-4).dp), enter = fadeIn(tween(Motion.SMALL)), exit = fadeOut(tween(Motion.PRESS))) {
                        Box(
                            Modifier.size(22.dp).clip(CircleShape).background(if (locked) cs.surfaceVariant else cs.primary)
                                .semantics { contentDescription = if (locked) "${s.label} stays" else "Remove ${s.label}" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(if (locked) Icons.Rounded.Lock else Icons.Rounded.Remove, null, Modifier.size(14.dp), tint = if (locked) cs.onSurfaceVariant else cs.onPrimary)
                        }
                    }
                }
            }
        }
    }
}


/** Settings, Shortcuts: the grid as the drawer shows it, in the edit mode, and the shortcuts that can go in. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShortcutsSettings(prefs: ShortcutPrefs) {
    val cs = MaterialTheme.colorScheme
    val view = LocalView.current
    val list by prefs.list.collectAsState()
    Spacer(Modifier.size(Space.sm))
    Text("Up to 8. Drag to move, tap to remove.", color = cs.onSurfaceVariant, fontSize = TextSize.small)
    Spacer(Modifier.size(Space.lg))
    ShortcutGrid(prefs, editing = true, onOpen = {})
    SectionTitle("Add")
    val room = list.size < ShortcutPrefs.MAX
    val rest = Shortcut.entries.filter { it !in list }
    if (rest.isEmpty()) Text("Every shortcut is in the grid.", color = cs.onSurfaceVariant, fontSize = TextSize.small)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        rest.forEach { s ->
            Row(
                Modifier.heightIn(min = 48.dp).clip(Corners.pill).background(cs.surface)
                    .combinedClickable(enabled = room) {
                        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        prefs.set(list + s)
                    }
                    .padding(horizontal = Space.lg),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(s.icon, null, Modifier.size(18.dp), tint = if (room) cs.primary else cs.onSurfaceVariant)
                Spacer(Modifier.width(Space.sm))
                Text(s.label, color = if (room) cs.onSurface else cs.onSurfaceVariant, fontSize = TextSize.small)
            }
        }
    }
    if (!room) Text("The grid is full. Remove one to add another.", Modifier.padding(top = Space.sm), color = cs.onSurfaceVariant, fontSize = TextSize.small)
}
