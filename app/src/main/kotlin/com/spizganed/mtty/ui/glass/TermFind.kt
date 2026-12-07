package com.spizganed.mtty.ui.glass
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.alpha
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

/**
 * Search in the terminal: a bar over the top of the terminal, opened from the session menu. It finds the text in the history
 * and on the screen (TermView.find), shows "3 of 12", and goes to the newer or older hit. Back or Close ends the search.
 */
@Composable
internal fun TermFindBar(term: Term, modifier: Modifier = Modifier) {
    val open by term.finding.collectAsState()
    val reduced = Motion.reduced()
    val slide = GlassMotion.settle<androidx.compose.ui.unit.IntOffset>()
    AnimatedVisibility(
        open, modifier,
        enter = if (reduced) fadeIn(GlassMotion.fade()) else fadeIn(GlassMotion.fade()) + slideInVertically(slide) { -it / 2 },
        exit = if (reduced) fadeOut(GlassMotion.fade()) else fadeOut(GlassMotion.fade()) + slideOutVertically(GlassMotion.collapse()) { -it / 2 },
    ) { FindBar(term) }
}

@Composable
private fun FindBar(term: Term) {
    val cs = MaterialTheme.colorScheme
    val p = glassPaletteOf()
    var query by remember { mutableStateOf("") }
    var count by remember { mutableIntStateOf(0) }
    var index by remember { mutableIntStateOf(-1) }
    val focus = remember { FocusRequester() }
    fun close() { term.view.findClear(); term.finding.value = false; term.view.requestFocus() }
    fun step(forward: Boolean) { term.view.findStep(forward); index = term.view.findIndex }
    androidx.activity.compose.BackHandler { close() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    // A short pause while the user types: one search for the word, not one for each letter.
    LaunchedEffect(query) {
        if (query.isEmpty()) { term.view.findClear(); count = 0; index = -1; return@LaunchedEffect }
        kotlinx.coroutines.delay(FIND_PAUSE_MS)
        count = term.view.find(query)
        index = term.view.findIndex
    }
    val shape = RoundedCornerShape(14.dp)
    val stroke = if (p.content.red < 0.5f) GlassTokens.sheetBorder else p.separator
    Row(
        Modifier.fillMaxWidth().padding(Space.sm).clip(shape).background(p.group, shape).border(1.dp, stroke, shape).padding(start = GlassTokens.margin),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Text("Search the terminal", style = GlassTokens.body, color = p.secondary)
            BasicTextField(
                query, { query = it },
                Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Search the terminal" },
                singleLine = true,
                textStyle = GlassTokens.body.copy(color = p.label),
                cursorBrush = SolidColor(p.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                // The keyboard key goes to the next older hit, as the up arrow does: the newest one shows first.
                keyboardActions = KeyboardActions(onSearch = { step(false) }),
            )
        }
        if (query.isNotEmpty()) Text(
            if (count == 0) "No match" else "${index + 1} of $count",
            Modifier.padding(horizontal = Space.sm).semantics { liveRegion = LiveRegionMode.Polite },
            style = GlassTokens.caption1, color = if (count == 0) cs.error else p.secondary,
        )
        val moveAlpha by androidx.compose.animation.core.animateFloatAsState(if (count > 1) 1f else 0.4f, GlassMotion.fade(), label = "findMove")
        GlassIconButton(Icons.Rounded.KeyboardArrowUp, "Older match", { if (count > 1) step(false) }, Modifier.alpha(moveAlpha))
        GlassIconButton(Icons.Rounded.KeyboardArrowDown, "Newer match", { if (count > 1) step(true) }, Modifier.alpha(moveAlpha))
        GlassIconButton(Icons.Rounded.Close, "Close search", ::close)
    }
}

/** The pause after the last typed letter before the search runs. */
private const val FIND_PAUSE_MS = 150L
