package com.spizganed.meowtty

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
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
import androidx.compose.material3.IconButton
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
    AnimatedVisibility(
        open, modifier,
        enter = if (reduced) fadeIn(tween(Motion.SMALL)) else fadeIn(tween(Motion.SMALL)) + slideInVertically(tween(Motion.SMALL)) { -it / 2 },
        exit = if (reduced) fadeOut(tween(Motion.SMALL)) else fadeOut(tween(Motion.SMALL)) + slideOutVertically(tween(Motion.SMALL)) { -it / 2 },
    ) { FindBar(term) }
}

@Composable
private fun FindBar(term: Term) {
    val cs = MaterialTheme.colorScheme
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
    Row(
        Modifier.fillMaxWidth().padding(Space.sm).clip(Corners.large).background(cs.surface).padding(start = Space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Text("Search the terminal", color = cs.onSurfaceVariant, fontSize = TextSize.body)
            BasicTextField(
                query, { query = it },
                Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Search the terminal" },
                singleLine = true,
                textStyle = TextStyle(color = cs.onSurface, fontSize = TextSize.body),
                cursorBrush = SolidColor(cs.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                // The keyboard key goes to the next older hit, as the up arrow does: the newest one shows first.
                keyboardActions = KeyboardActions(onSearch = { step(false) }),
            )
        }
        if (query.isNotEmpty()) Text(
            if (count == 0) "No match" else "${index + 1} of $count",
            Modifier.padding(horizontal = Space.sm).semantics { liveRegion = LiveRegionMode.Polite },
            color = if (count == 0) cs.error else cs.onSurfaceVariant, fontSize = TextSize.caption,
        )
        IconButton({ step(false) }, enabled = count > 1) { Icon(Icons.Rounded.KeyboardArrowUp, "Older match", tint = if (count > 1) cs.onSurface else cs.onSurfaceVariant) }
        IconButton({ step(true) }, enabled = count > 1) { Icon(Icons.Rounded.KeyboardArrowDown, "Newer match", tint = if (count > 1) cs.onSurface else cs.onSurfaceVariant) }
        IconButton(::close) { Icon(Icons.Rounded.Close, "Close search", tint = cs.onSurface) }
    }
}

/** The pause after the last typed letter before the search runs. */
private const val FIND_PAUSE_MS = 150L
