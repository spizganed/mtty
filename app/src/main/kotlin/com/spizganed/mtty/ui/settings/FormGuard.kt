package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.ui.kit.*

import androidx.activity.compose.BackHandler
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** Set while a form holds typed text: the Back of the Settings shell asks first. */
internal object FormGuard { var ask: (() -> Unit)? = null }

/**
 * The Back of a form. With [changed] every way back asks before [leave] drops the typed text. Returns what the back arrow and
 * a Cancel button of the form run.
 */
@Composable
internal fun discardGuard(changed: Boolean, leave: () -> Unit): () -> Unit {
    var asking by remember { mutableStateOf(false) }
    DisposableEffect(changed) {
        if (changed) FormGuard.ask = { asking = true }
        onDispose { FormGuard.ask = null }
    }
    BackHandler(changed) { asking = true }
    if (asking) UiAlert(
        { asking = false }, { Text("Discard your changes?") }, { Text("What you typed on this page is not saved.") },
        { UiAlertButton("Discard", destructive = true, main = true) { asking = false; FormGuard.ask = null; leave() } },
        { UiAlertButton("Keep Editing") { asking = false } },
    )
    return { if (changed) asking = true else leave() }
}
