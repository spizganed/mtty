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
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.SmartToy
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
    Storage("Storage", Icons.Rounded.Storage, Screen.Files), // opens the Storage tab of Files
    Desktop("Desktop", Icons.Rounded.DesktopWindows, Screen.Settings, "Desktop"),
    Services("Services", Icons.Rounded.Dns, Screen.Services),
    Linux("Linux", Icons.Rounded.Layers, Screen.Settings, "Linux"),
    Agents("Agents", Icons.Rounded.SmartToy, Screen.Settings, "Agents"),
    Accounts("Accounts", Icons.Rounded.Key, Screen.Settings, "AllAccounts"),
    Models("Models", Icons.Rounded.AutoAwesome, Screen.Settings, "Models"),
    LocalAi("Local AI", Icons.Rounded.Memory, Screen.Settings, "Local"),
    Terminal("Terminal", Icons.Rounded.Terminal, Screen.Settings, "Windows"),
    Appearance("Appearance", Icons.Rounded.Palette, Screen.Settings, "Appearance"),
    Backup("Backup", Icons.Rounded.Save, Screen.Settings, "Backup"),
    Settings("Settings", Icons.Rounded.Settings, Screen.Settings),
}

/**
 * The shortcuts of the drawer: [MAX] places in a grid of 4 x 3. Each place holds a shortcut or is blank, so a user can
 * put a shortcut anywhere and the others do not move. Settings is always in the grid.
 */
class ShortcutPrefs(private val prefs: SharedPreferences) {
    val slots = MutableStateFlow(load())

    // Saved as names with blank places between commas: "History,,Files,Settings". The old form has no blanks.
    private fun load(): List<Shortcut?> {
        val saved = prefs.getString(KEY, null)?.split(',')?.map { n -> Shortcut.entries.firstOrNull { it.name == n } }
        val seen = mutableSetOf<Shortcut>()
        val l = (saved ?: DEFAULT).map { if (it != null && seen.add(it)) it else null }.take(MAX).toMutableList()
        while (l.size < MAX) l += null
        if (Shortcut.Settings !in l) l[l.indexOfFirst { it == null }.takeIf { it >= 0 } ?: (MAX - 1)] = Shortcut.Settings
        return l
    }

    fun set(l: List<Shortcut?>) {
        slots.value = l
        prefs.edit().putString(KEY, l.joinToString(",") { it?.name.orEmpty() }).apply()
    }

    /** Puts [s] in the first blank place. False when the grid is full. */
    fun add(s: Shortcut): Boolean {
        val at = slots.value.indexOfFirst { it == null }
        if (at < 0) return false
        set(slots.value.toMutableList().apply { this[at] = s })
        return true
    }

    /** Makes the place of [s] blank. The other shortcuts stay where they are. */
    fun remove(s: Shortcut) = set(slots.value.map { if (it == s) null else it })

    /** Moves the shortcut at [from] to [to]. A shortcut at [to] goes to [from]: the two swap. */
    fun move(from: Int, to: Int) = set(slots.value.toMutableList().apply { this[to] = this[from].also { this[from] = this[to] } })

    companion object {
        const val MAX = 12
        const val COLUMNS = 4
        private const val KEY = "drawer.shortcuts"
        val DEFAULT = listOf(Shortcut.History, Shortcut.Files, Shortcut.Settings)
    }
}

/**
 * The grid of shortcuts, 4 in a row. In the drawer a tap opens one, and a long press opens the Shortcuts page of Settings.
 * The drawer shows the rows down to the last shortcut; a blank place stays blank.
 * In [editing] (that page) the tiles shake: a drag moves a tile to any place, a tap removes it. Settings has a lock: it cannot go.
 */
@Composable
fun ShortcutGrid(prefs: ShortcutPrefs, editing: Boolean, onOpen: (Shortcut) -> Unit, onEdit: () -> Unit = {}) {
    val cs = MaterialTheme.colorScheme
    val view = LocalView.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val slots by prefs.slots.collectAsState()
    var dragging by remember { mutableStateOf<Shortcut?>(null) }
    var drag by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    var target by remember { mutableIntStateOf(-1) }
    val shake = if (editing && !Motion.reduced()) {
        rememberInfiniteTransition(label = "shake").animateFloat(-1.5f, 1.5f, infiniteRepeatable(tween(140), RepeatMode.Reverse), label = "angle").value
    } else 0f
    val cols = ShortcutPrefs.COLUMNS
    val used = if (editing) ShortcutPrefs.MAX else slots.indexOfLast { it != null } + 1
    val rows = (used + cols - 1) / cols
    val gap = Space.sm
    val tileH = 64.dp
    // One layer for all tiles: each tile sits at the place of its index and glides there when it moves.
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().height(tileH * rows + gap * (rows - 1).coerceAtLeast(0))) {
        val tileW = (maxWidth - gap * (cols - 1)) / cols
        val stepX = with(density) { (tileW + gap).toPx() }
        val stepY = with(density) { (tileH + gap).toPx() }
        fun place(i: Int) = IntOffset(((i % cols) * stepX).roundToInt(), ((i / cols) * stepY).roundToInt())
        // The places of the edit mode. The place under a dragged tile lights up: the tile goes there when the finger lifts.
        if (editing) for (i in 0 until ShortcutPrefs.MAX) {
            val lit = dragging != null && i == target
            val fill by androidx.compose.animation.animateColorAsState(if (lit) cs.primary.copy(alpha = 0.25f) else cs.surface.copy(alpha = 0.5f), tween(Motion.PRESS), label = "place")
            Box(
                Modifier.offset { place(i) }.size(tileW, tileH).clip(Corners.large).background(fill),
                contentAlignment = Alignment.Center,
            ) { if (slots[i] == null) Icon(Icons.Rounded.Add, null, tint = cs.onSurfaceVariant) }
        }
        slots.forEachIndexed { i, s ->
            if (s != null) androidx.compose.runtime.key(s) {
                val locked = s == Shortcut.Settings
                val moving = dragging == s
                val home by androidx.compose.animation.core.animateIntOffsetAsState(place(i), Motion.settle(), label = "tile")
                fun drop() {
                    val at = prefs.slots.value.indexOf(s)
                    if (target in 0 until ShortcutPrefs.MAX && target != at) {
                        prefs.move(at, target)
                        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    }
                    dragging = null; drag = androidx.compose.ui.geometry.Offset.Zero; target = -1
                }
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
                                    onDragStart = { dragging = s; drag = androidx.compose.ui.geometry.Offset.Zero; target = prefs.slots.value.indexOf(s); view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) },
                                    onDragEnd = { drop() },
                                    onDragCancel = { dragging = null; drag = androidx.compose.ui.geometry.Offset.Zero; target = -1 },
                                ) { change, amount ->
                                    change.consume()
                                    drag += amount
                                    // The place under the finger. No tile moves before the drop.
                                    val at = prefs.slots.value.indexOf(s)
                                    val col = ((at % cols) + (drag.x / stepX).roundToInt()).coerceIn(0, cols - 1)
                                    val row = ((at / cols) + (drag.y / stepY).roundToInt()).coerceIn(0, ShortcutPrefs.MAX / cols - 1)
                                    val to = row * cols + col
                                    if (to != target) { target = to; view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                                }
                            } else Modifier,
                        ),
                ) {
                    Column(
                        Modifier.fillMaxSize().clip(Corners.large).background(capColor(cs.surface))
                            .combinedClickable(
                                onLongClick = if (editing) null else ({ view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); onEdit() }),
                                onLongClickLabel = if (editing) null else "Edit the shortcuts",
                            ) {
                                if (!editing) onOpen(s)
                                else if (!locked) { view.performHapticFeedback(HapticFeedbackConstants.CONFIRM); prefs.remove(s) }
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
    val list by prefs.slots.collectAsState()
    Spacer(Modifier.size(Space.sm))
    Text("Up to 8. Drag a shortcut to any place, blank or not. Tap to remove.", color = cs.onSurfaceVariant, fontSize = TextSize.small)
    Spacer(Modifier.size(Space.lg))
    ShortcutGrid(prefs, editing = true, onOpen = {})
    SectionTitle("Add")
    val room = null in list
    val rest = Shortcut.entries.filter { it !in list }
    if (rest.isEmpty()) Text("Every shortcut is in the grid.", color = cs.onSurfaceVariant, fontSize = TextSize.small)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        rest.forEach { s ->
            Row(
                Modifier.heightIn(min = 48.dp).clip(Corners.pill).background(cs.surface)
                    .combinedClickable(enabled = room) {
                        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        prefs.add(s)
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
