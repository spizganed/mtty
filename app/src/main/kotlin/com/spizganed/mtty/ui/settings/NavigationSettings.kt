package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CallToAction
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SwipeRight
import androidx.compose.material.icons.rounded.TableRows
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

/** Settings, Navigation: the bottom bar and its sets, the foot of the side menu, and the ways to change between chats. */
@Composable
internal fun NavigationSettings() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    val nav = LocalSessionNav.current ?: return
    val tools = remember(nav) { menuTools(nav) }
    val layout = rememberNavLayout(prefs)
    val sets = layout.sets
    val bar = AppTheme.bottomBar.value
    UiGroup {
        row {
            UiToggleRow("Bottom bar", null, bar, icon = Icons.Rounded.CallToAction) {
                AppTheme.bottomBar.value = it
                prefs.edit().putBoolean("bottom_bar", it).apply()
            }
        }
        if (bar) sets.forEachIndexed { i, set ->
            row {
                ToolEditor(if (sets.size > 1) "Set ${i + 1}" else null, set, tools, tools.filter { it.id !in set }, SET_MAX, chat = true, onRemove = { saveSets(prefs, sets.filterIndexed { n, _ -> n != i }) }) { new -> saveSets(prefs, sets.mapIndexed { n, s -> if (n == i) new else s }) }
            }
        }
        if (bar) row { UiActionRow("Add Set", Icons.Rounded.Add) { saveSets(prefs, sets.plusElement(emptyList())) } }
    }
    UiGroup(header = "Side Menu") {
        layout.shownRows.forEachIndexed { i, ids ->
            row {
                val free = tools.filter { t -> layout.shownRows.none { t.id in it } }
                // A tool that waits in the hidden row leaves it when it goes to this one.
                ToolEditor(null, ids, tools, free, ROW_MAX, chat = false) { new -> saveRows(prefs, layout.rows.mapIndexed { n, r -> if (n == i) new else r - new.toSet() }) }
            }
        }
        row {
            val area = rememberPref(prefs, MenuSwipe.AREA) { MenuSwipe.area(it) }
            UiChoiceRow("Swipe to open from", Icons.Rounded.SwipeRight, MenuArea.entries.map { it.label }, area.label, info = "Swipe to the right to open the menu. With the bottom bar on, swipes outside this area change its pages, and a swipe to the left always goes to the next page.") { l ->
                prefs.edit().putString(MenuSwipe.AREA, MenuArea.entries.first { it.label == l }.name).apply()
            }
        }
        row {
            val touch = rememberPref(prefs, MenuSwipe.TOUCH) { MenuSwipe.touch(it) }
            UiChoiceRow("Swipe Feel", Icons.Rounded.Tune, MenuTouch.entries.map { it.label }, touch.label, info = "Light opens the menu with a short, loose swipe. Pick Firm if it opens when you do not want it.") { l ->
                prefs.edit().putString(MenuSwipe.TOUCH, MenuTouch.entries.first { it.label == l }.name).apply()
            }
        }
        row { UiToggleRow("Second shortcut row", null, layout.second, icon = Icons.Rounded.TableRows, info = "Adds a second row of shortcut buttons at the bottom of the side menu.") { saveSecond(prefs, it) } }
    }
    UiGroup(header = "Change Chats") {
        @Composable
        fun way(key: String, title: String, detail: String?, icon: ImageVector) {
            val on = rememberPref(prefs, key) { SwitchWays.on(it, key) }
            UiToggleRow(title, detail, on, icon = icon) { prefs.edit().putBoolean(key, it).apply() }
        }
        row { way(SwitchWays.HOLD, "Hold menu button", "Slide to switch chats.", Icons.Rounded.Menu) }
        row { way(SwitchWays.TITLE, "Swipe title", null, Icons.Rounded.SwapHoriz) }
        row { way(SwitchWays.STRIP, "Chat tabs", null, UiIcons.Chats) }
    }
}

/**
 * One set of the bar or one row of the menu, as it looks there: drag a tool to its place, tap it to take it out. Under it are the tools to
 * add ([free]). [chat]: the chat page stands first, and it stays.
 */
@Composable
private fun ToolEditor(title: String?, ids: List<String>, tools: List<MenuTool>, free: List<MenuTool>, max: Int, chat: Boolean, onRemove: () -> Unit = {}, onChange: (List<String>) -> Unit) {
    val context = LocalContext.current
    val mttyd = (context.applicationContext as App).mttyd
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    val p = uiPaletteOf()
    val change by rememberUpdatedState(onChange)
    // The order under the finger. It is saved when the finger lifts.
    var order by remember(ids) { mutableStateOf(ids) }
    var held by remember { mutableStateOf<String?>(null) }
    var dx by remember { mutableFloatStateOf(0f) }
    val first = if (chat) 1 else 0
    Column(Modifier.fillMaxWidth().padding(vertical = Space.sm)) {
        title?.let {
            Row(Modifier.fillMaxWidth().padding(start = UiTokens.margin, end = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                Text(it, Modifier.weight(1f), style = UiTokens.footnote, color = p.secondary)
                UiIconButton(Icons.Rounded.DeleteOutline, "Remove $it", onRemove, tint = androidx.compose.material3.MaterialTheme.colorScheme.error)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = Space.sm).height(UI_BOTTOM_BAR_HEIGHT)) {
            val cell = maxWidth / (order.size + first).coerceAtLeast(1)
            val cellPx = with(LocalDensity.current) { cell.toPx() }
            if (chat) Box(Modifier.width(cell).fillMaxHeight(), contentAlignment = Alignment.Center) { Icon(UiIcons.Chat, "Chats, always first", Modifier.size(UiTokens.barIcon), tint = p.accentText) }
            order.forEachIndexed { i, id ->
                val tool = tools.firstOrNull { it.id == id } ?: return@forEachIndexed
                key(id) {
                    val mine = held == id
                    val at by animateFloatAsState(i + first + if (mine) dx / cellPx else 0f, if (mine) snap() else UiMotion.settle(), label = "toolPlace")
                    Column(
                        Modifier.zIndex(if (mine) 1f else 0f).offset { IntOffset((at * cellPx).roundToInt(), 0) }.width(cell).fillMaxHeight().clip(Corners.row)
                            .pointerInput(ids, cellPx) {
                                fun drop() { held = null; if (order != ids) change(order) }
                                detectHorizontalDragGestures(onDragStart = { held = id; dx = 0f }, onDragEnd = ::drop, onDragCancel = ::drop) { c, d ->
                                    c.consume()
                                    dx += d
                                    val here = order.indexOf(id)
                                    val to = (here + (dx / cellPx).roundToInt()).coerceIn(order.indices)
                                    if (to != here) { order = order.moved(here, to); dx -= (to - here) * cellPx }
                                }
                            }
                            .clickable(role = Role.Button, onClickLabel = "Remove") { change(order - id) }
                            .semantics(mergeDescendants = true) {
                                contentDescription = tool.name
                                customActions = listOfNotNull(
                                    if (i > 0) CustomAccessibilityAction("Move left") { change(order.moved(i, i - 1)); true } else null,
                                    if (i < order.lastIndex) CustomAccessibilityAction("Move right") { change(order.moved(i, i + 1)); true } else null,
                                    CustomAccessibilityAction("Remove") { change(order - id); true },
                                )
                            },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.xs, Alignment.CenterVertically),
                    ) {
                        Box {
                            ToolIcon(tool, toolUsage(mttyd, prefs, tool), p.label)
                            Icon(UiIcons.Close, null, Modifier.align(Alignment.TopEnd).offset(Space.md, -Space.xs).size(Space.md), tint = p.secondary)
                        }
                        if (!chat) Text(tool.label, style = UiTokens.caption2, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (order.size >= max) UiNote("Full. Remove one to add another.")
        else FlowRow(Modifier.padding(horizontal = UiTokens.margin), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            free.forEach { t ->
                UiPickPill(t.name, "Add ${t.name}", trailing = Icons.Rounded.Add, leading = { Icon(t.icon, null, Modifier.size(UiTokens.pillIcon), tint = p.secondary) }) { change(order + t.id) }
            }
        }
    }
}
