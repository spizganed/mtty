package com.spizganed.mtty.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/**
 * Each part of the kit, live, with its states: what a new app can use, and a look at what a change does. Debug builds only.
 * [more]: the parts of the app itself. A new part of the kit gets its place here.
 */
@Composable
fun KitGallery(onBack: () -> Unit, more: @Composable ColumnScope.() -> Unit = {}) {
    var open by remember { mutableStateOf<String?>(null) }
    val close = { open = null }
    Box {
        UiPage("Kit", onBack = onBack) {
            Colors()
            Type()
            Buttons()
            Rows()
            Inputs()
            Pills()
            Marks()
            Moving()
            UiGroup(header = "Over the screen") {
                row { UiRow("Alert", chevron = true) { open = "alert" } }
                row { UiRow("Alert that deletes", chevron = true) { open = "delete" } }
                row { UiRow("Dialog", chevron = true) { open = "dialog" } }
                row { UiRow("Page over the screen", chevron = true) { open = "cover" } }
                row { Menu() }
            }
            more()
            Icons()
        }
        UiDialog(open == "dialog", close) {
            Text("Quick look", style = UiTokens.headline)
            UiGroup { row { UiRow("Bare rows", value = "In the box") }; row { UiToggleRow("A switch", checked = true) {} } }
        }
        UiCover(open == "cover", "Cover", close) { UiGroup { row { UiRow("A page of its own", detail = "Back or a swipe closes it") } } }
    }
    if (open == "alert") UiAlert(close, { Text("Restart the engine?") }, { Text("The chats go on.") }, { UiAlertButton("Restart", main = true, onClick = close) }, { UiAlertButton("Cancel", onClick = close) })
    if (open == "delete") UiAlert(close, { Text("Delete the chat?") }, null, { UiAlertButton("Delete", destructive = true, onClick = close) }, { UiAlertButton("Cancel", onClick = close) })
}

/** A group whose content is not rows. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Shelf(title: String, content: @Composable () -> Unit) = UiGroup(header = title) {
    row { FlowRow(Modifier.fillMaxWidth().padding(UiTokens.margin), horizontalArrangement = Arrangement.spacedBy(UiTokens.gap), verticalArrangement = Arrangement.spacedBy(UiTokens.gap), itemVerticalAlignment = Alignment.CenterVertically) { content() } }
}

@Composable
private fun Named(name: String, content: @Composable () -> Unit) = Column(Modifier.width(72.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    Box(Modifier.height(40.dp), contentAlignment = Alignment.Center) { content() }
    Text(name, style = UiTokens.caption2, color = uiPaletteOf().secondary, maxLines = 1)
}

@Composable
private fun Swatch(name: String, color: Color) = Named(name) { Box(Modifier.size(40.dp).glass(Corners.small).background(color, Corners.small)) }

@Composable
private fun Colors() {
    val p = uiPaletteOf()
    Shelf("Colors") {
        listOf("content" to p.content, "group" to p.group, "control" to p.control, "edge" to p.edge, "label" to p.label, "secondary" to p.secondary, "accent" to p.accent, "blue" to p.blue, "green" to p.green)
            .forEach { (n, c) -> Swatch(n, c) }
        Hue.entries.forEach { Swatch("Hue.${it.name}", it.ink()) }
    }
}

@Composable
private fun Type() = UiGroup(header = "Type") {
    listOf("title2" to UiTokens.title2, "headline" to UiTokens.headline, "body" to UiTokens.body, "subhead" to UiTokens.subhead, "footnote" to UiTokens.footnote, "caption1" to UiTokens.caption1, "caption2" to UiTokens.caption2)
        .forEach { (n, s) -> row { Row(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = Space.sm), verticalAlignment = Alignment.CenterVertically) { Text("The quick fox", Modifier.weight(1f), style = s); Text(n, style = UiTokens.caption1, color = uiPaletteOf().secondary) } } }
}

@Composable
private fun Buttons() {
    Shelf("Buttons") {
        UiButton("Main", prominent = true) {}
        UiButton("Plain") {}
        UiButton("With icon", icon = UiIcons.Pen) {}
        UiButton("Delete", destructive = true) {}
        UiButton("Go", go = true) {}
        UiButton("Off", enabled = false) {}
        UiButton("Small", small = true) {}
        UiIconButton(UiIcons.Settings, "Settings", {})
        UiIconButton(UiIcons.NewChat, "New", {}, prominent = true)
    }
}

@Composable
private fun Rows() {
    var on by remember { mutableStateOf(true) }
    var pick by remember { mutableStateOf("Two") }
    var fold by remember { mutableStateOf(false) }
    UiGroup(header = "Rows") {
        row { UiRow("Row", detail = "With a detail line", icon = UiIcons.Folder, chevron = true) {} }
        row { UiRow("Row with a value", icon = UiIcons.Clock, value = "10 min") }
        row { UiToggleRow("Switch", checked = on, icon = UiIcons.Volume, info = "What the info button of a row shows.") { on = it } }
        row { UiChoiceRow("Choice", UiIcons.Look, listOf("One", "Two", "Three"), pick) { pick = it } }
        row { UiExpandRow("Row that unfolds", if (fold) null else "3 parts", fold, { fold = !fold }, UiIcons.Layers) { repeat(3) { UiRow("Part ${it + 1}", compact = true) } } }
        row { UiActionRow("Action", UiIcons.Rewind) {} }
        row { UiActionRow("Action that deletes", UiIcons.Close, destructive = true) {} }
        row { UiInfoRow("Server", detail = "Port 8080", icon = UiIcons.Servers, status = "Running", tone = PillTone.Good, facts = listOf("2 h", "41 MB"), actions = listOf(RowAction("Open") {}, RowAction("Stop", destructive = true) {})) }
        row { UiInfoRow("Server", icon = UiIcons.Servers, status = "Failed", tone = PillTone.Bad, error = "The port is taken.", actions = listOf(RowAction("Try Again") {})) }
    }
    UiNote("A note for one short line.")
    UiNote("A note for what went wrong.", error = true)
}

@Composable
private fun Inputs() {
    var text by remember { mutableStateOf("Some text") }
    var query by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf("Day") }
    var n by remember { mutableIntStateOf(2) }
    UiGroup(header = "Input") {
        row {
            Column(Modifier.padding(UiTokens.margin), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                UiField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text("Name") }, singleLine = true)
                UiField("Wrong", {}, Modifier.fillMaxWidth(), isError = true, supportingText = { Text("This name is taken.") }, singleLine = true)
                UiSearchField(query, { query = it })
                UiSegmented(listOf("Day", "Week", "Month"), tab) { tab = it }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) { UiStepper(n > 0, n < 5, { n-- }, { n++ }); UiCountText(n, UiTokens.headline, uiPaletteOf().label) }
            }
        }
    }
}

@Composable
private fun Pills() = Shelf("Pills") {
    PillTone.entries.forEach { UiPill(it.name, it) }
    UiPill("With icon", icon = UiIcons.Clock)
    UiPickPill(androidx.compose.ui.text.AnnotatedString("Pick"), "Pick") {}
    UiBadge { Text("3", style = UiTokens.caption1) }
}

@Composable
private fun Marks() {
    val p = uiPaletteOf()
    Shelf("Marks") {
        Named("Working") { WorkingMark(28.dp) }
        Named("Hourglass") { HourglassMark(24.dp) }
        Named("Spinner") { UiSpinner() }
        Named("Done") { AnimatedCheckMark(24.dp, p.green, animate = true) }
        Named("Failed") { AnimatedErrorXMark(24.dp, androidx.compose.material3.MaterialTheme.colorScheme.error, animate = true) }
        Named("Download") { DownloadArrowMark(24.dp, p.accent) }
        ShimmerText("Text that shimmers", UiTokens.body, p.secondary)
    }
}

@Composable
private fun Moving() {
    var step by remember { mutableIntStateOf(0) }
    val p = uiPaletteOf()
    UiGroup(header = "Motion") {
        row { UiRow("Next step", trailing = { UiSwapText(listOf("Waiting", "Working", "Done")[step % 3], UiTokens.body, p.secondary) }) { step++ } }
        row { Box(Modifier.padding(UiTokens.margin)) { UiBar((step % 5) / 4f, color = p.accent) } }
        row { UiReveal(step % 2 == 1) { UiRow("It comes and goes", detail = "UiReveal") } }
    }
    UiSkeletonRows(2, header = "Loading")
}

@Composable
private fun Menu() {
    var open by remember { mutableStateOf(false) }
    Box {
        UiRow("Menu", chevron = true) { open = true }
        UiDropdownMenu(open, { open = false }) {
            UiMenuItem("Rename", UiIcons.Pen) { open = false }
            UiMenuItem("Branch", UiIcons.Branch) { open = false }
            MenuLine()
            UiMenuItem("Delete", UiIcons.Close, destructive = true) { open = false }
        }
    }
}

@Composable
private fun Icons() {
    // The getters of UiIcons: a new icon shows here by itself.
    val all = remember { UiIcons::class.java.methods.filter { it.returnType == ImageVector::class.java && it.parameterCount == 0 }.map { it.name.removePrefix("get") to it.invoke(UiIcons) as ImageVector }.sortedBy { it.first } }
    Shelf("Icons") { all.forEach { (n, i) -> Named(n) { Icon(i, null, Modifier.size(24.dp), tint = uiPaletteOf().label) } } }
}
