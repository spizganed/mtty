package com.spizganed.mtty

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

/**
 * The sign-in of an agent with a device code (Codex, Grok, Cursor), as a group of rows. mttyd runs the login command of the
 * agent in a hidden window (`agent-login-start`) and reads its link and code from the screen. The page asks for the step each
 * second until the command ends. "Open the Sign-in Page" copies the code first, so the user only pastes it on the page.
 * Settings (the page of the agent, the Claude Code accounts) and the chat (a sign-in error) show it.
 */
@Composable
fun AgentSignIn(mttyd: Mttyd, id: String, name: String, header: String? = "Account", autoStart: Boolean = false, onDone: () -> Unit = {}) {
    val context = LocalContext.current
    val p = glassPaletteOf()
    var running by rememberSaveable(id) { mutableStateOf(false) }
    var typed by rememberSaveable(id) { mutableStateOf("") }
    val all by mttyd.agentSetup.login.collectAsState()
    val step = all?.takeIf { it.id == id }
    // Ask for the step each second while the sign-in runs. The browser page finishes it by itself.
    LaunchedEffect(running) {
        while (running) {
            delay(1000)
            mttyd.agentSetup.refreshLogin(id)
        }
    }
    LaunchedEffect(step?.kind) {
        if (step?.kind == "done") { running = false; onDone() }
        if (step?.kind == "error" || step?.kind == "none") running = false
    }
    // A page that closes while the sign-in waits ends its window: no login command stays behind.
    DisposableEffect(id) { onDispose { if (running) mttyd.agentSetup.cancelLogin() } }
    fun copy(code: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Code", code))
    }
    fun start() { running = true; mttyd.agentSetup.startLogin(id) }
    // [autoStart]: the user tapped Sign In already (a Claude account, the chat): no second tap.
    LaunchedEffect(id) { if (autoStart && !running) start() }

    val footer = when {
        step?.kind == "link" && step.input == "code" -> "Open the page and sign in with your $name account. If the page then shows a code, copy it and paste it here."
        step?.kind == "link" && step.code != null -> "Open the page and sign in with your $name account. The code is copied: paste it when the page asks."
        step?.kind == "link" -> "Open the page and sign in with your $name account. Then come back here."
        step?.kind == "done" -> "$name is signed in on this phone."
        !running -> "Opens the sign-in page of $name in your browser."
        else -> null
    }
    GlassGroup(header = header, footer = footer) {
        when {
            step?.kind == "done" -> row {
                GlassRow("Signed In", leading = { Icon(Icons.Rounded.CheckCircle, null, tint = p.green) })
            }
            running && step?.kind == "link" -> {
                step.code?.let { code ->
                    row {
                        GlassRow(code, detail = "The code for the page. Tap to copy.", copy = false, icon = Icons.Rounded.ContentCopy) { copy(code) }
                    }
                }
                step.url?.let { url ->
                    row { GlassActionRow("Open the Sign-in Page", icon = Icons.AutoMirrored.Rounded.OpenInNew) { step.code?.let(::copy); openLink(context, url) } }
                }
                if (step.input == "code") row {
                    // The page shows a code after the sign-in: the agent waits for it.
                    OutlinedTextField(
                        typed, { typed = it }, Modifier.fillMaxWidth().padding(horizontal = GlassTokens.gap, vertical = Space.sm),
                        placeholder = { Text("Code from the page, if it shows one") }, singleLine = true,
                        trailingIcon = { TextButton({ mttyd.agentSetup.sendLoginCode(typed); typed = "" }, enabled = typed.isNotBlank()) { Text("Send") } },
                    )
                }
                row { GlassRow("Waiting for You on the Page", trailing = { WorkingSpinner() }) }
                row { GlassActionRow("Cancel", icon = Icons.Rounded.Close) { running = false; mttyd.agentSetup.cancelLogin() } }
            }
            running -> row { GlassRow("Starting the Sign-in", trailing = { WorkingSpinner() }) }
            step?.kind == "error" -> {
                row { GlassRow(step.text ?: "The sign-in did not finish.", destructive = true, copy = false) }
                row { GlassActionRow("Try Again", icon = Icons.Rounded.Refresh) { start() } }
            }
            else -> row { GlassActionRow("Sign In", icon = Icons.AutoMirrored.Rounded.Login) { start() } }
        }
    }
}

/** True when a failed turn says that the agent is not signed in (the bridges write "<agent> is not signed in. Tap Sign In."). */
internal fun needsSignIn(text: String) = text.contains("is not signed in", ignoreCase = true)
