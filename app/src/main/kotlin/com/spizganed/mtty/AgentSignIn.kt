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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

/**
 * The sign-in of an agent, as a group of rows. mttyd runs the login command of the agent in a hidden window
 * (`agent-login-start`) and reads its screen: a list to pick from, a text or key to type, a link with a code, or the end. The page
 * asks for the step each second until the command ends, and sends each pick (`agent-login-choose`) and text (`agent-login-text`).
 * "Open the Sign-in Page" copies a code first, so the user only pastes it on the page.
 * Settings (the page of an agent, the Claude Code accounts, the OpenCode accounts) and the chat (a sign-in error) show it.
 * [target] and [action]: the service of OpenCode, and "login" or "logout".
 */
@Composable
fun AgentSignIn(
    mttyd: Mttyd, id: String, name: String, header: String? = "Account", autoStart: Boolean = false,
    target: String? = null, action: String? = null, onDone: () -> Unit = {}, onCancel: () -> Unit = {},
) {
    val context = LocalContext.current
    val p = glassPaletteOf()
    val key = "$id/${target.orEmpty()}/${action.orEmpty()}"
    var running by rememberSaveable(key) { mutableStateOf(false) }
    val all by mttyd.agentSetup.login.collectAsState()
    val step = all?.takeIf { it.id == id }?.takeIf { running || it.kind == "done" || it.kind == "error" }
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
    DisposableEffect(key) { onDispose { if (running) mttyd.agentSetup.cancelLogin() } }
    fun start() { running = true; mttyd.agentSetup.startLogin(id, target, action) }
    fun cancel() { running = false; mttyd.agentSetup.cancelLogin(); onCancel() }
    // [autoStart]: the user tapped Sign In already (a Claude account, an OpenCode service, the chat): no second tap.
    LaunchedEffect(key) { if (autoStart && !running) start() }
    val out = action == "logout"

    val footer = when {
        running && step?.kind == "choice" -> "Pick one. $name asks this itself."
        running && step?.kind == "text" && step.secret -> "The key goes to $name only. mtty does not keep a copy."
        running && step?.kind == "link" && step.input == "code" -> "Open the page and sign in with your $name account. If the page then shows a code, copy it and paste it here."
        running && step?.kind == "link" && step.code != null -> "Open the page and sign in with your $name account. The code is copied: paste it when the page asks."
        running && step?.kind == "link" -> "Open the page and sign in with your $name account. Then come back here."
        step?.kind == "done" -> if (out) "Signed out of $name." else "$name is signed in on this phone."
        !running -> "Opens the sign-in of $name. A page opens in your browser where it needs one."
        else -> null
    }
    val title = step?.title?.takeIf { running && (step.kind == "choice" || step.kind == "text") }
    GlassGroup(header = title ?: header, footer = footer) {
        when {
            step?.kind == "done" -> row {
                GlassRow(if (out) "Signed Out" else "Signed In", leading = { Icon(Icons.Rounded.CheckCircle, null, tint = p.green) })
            }
            running && step?.kind == "choice" -> {
                step.options.forEachIndexed { i, option ->
                    row { GlassRow(option, copy = false, chevron = true) { mttyd.agentSetup.chooseLogin(i) } }
                }
                row { GlassActionRow("Cancel", icon = Icons.Rounded.Close) { cancel() } }
            }
            running && step?.kind == "text" -> {
                row { SignInField(if (step.secret) "Key" else "Answer", step.secret) { mttyd.agentSetup.sendLoginText(it) } }
                row { GlassActionRow("Cancel", icon = Icons.Rounded.Close) { cancel() } }
            }
            running && step?.kind == "link" -> {
                signInLinkRows(step.code, step.url, if (step.input == "code") "Code from the page, if it shows one" else null, secret = false) { mttyd.agentSetup.sendLoginText(it) }
                row { GlassRow("Waiting for You on the Page", trailing = { WorkingSpinner() }) }
                row { GlassActionRow("Cancel", icon = Icons.Rounded.Close) { cancel() } }
            }
            running -> {
                row { GlassRow(if (out) "Signing Out" else "Starting the Sign-in", trailing = { WorkingSpinner() }) }
                row { GlassActionRow("Cancel", icon = Icons.Rounded.Close) { cancel() } }
            }
            step?.kind == "error" -> {
                row { GlassRow(step.text ?: "The sign-in did not finish.", destructive = true, copy = false) }
                row { GlassActionRow("Try Again", icon = Icons.Rounded.Refresh) { start() } }
            }
            else -> row { GlassActionRow(if (out) "Sign Out" else "Sign In", icon = Icons.AutoMirrored.Rounded.Login) { start() } }
        }
    }
}

/**
 * The rows of a sign-in page: the [code] to copy, "Open the Sign-in Page" (it copies the code first), and a field for a text that the
 * page gives back ([field] is its placeholder, null for none; [secret] for a key). The shared page and the Claude Code card of the
 * chat (LoginCard) use them.
 */
internal fun GlassGroupScope.signInLinkRows(code: String?, url: String?, field: String?, secret: Boolean, onSend: (String) -> Unit) {
    code?.let { c ->
        row {
            val context = LocalContext.current
            GlassRow(c, detail = "The code for the page. Tap to copy.", copy = false, icon = Icons.Rounded.ContentCopy) { copyCode(context, c) }
        }
    }
    url?.let { u ->
        row {
            val context = LocalContext.current
            GlassActionRow("Open the Sign-in Page", icon = Icons.AutoMirrored.Rounded.OpenInNew) { code?.let { copyCode(context, it) }; openLink(context, u) }
        }
    }
    field?.let { f -> row { SignInField(f, secret, onSend) } }
}

/** A field with a Send button: a key ([secret]), an answer, or the code of a page. */
@Composable
internal fun SignInField(placeholder: String, secret: Boolean, onSend: (String) -> Unit) {
    var typed by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(
        typed, { typed = it }, Modifier.fillMaxWidth().padding(horizontal = GlassTokens.gap, vertical = Space.sm),
        placeholder = { Text(placeholder) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = { TextButton({ onSend(typed.trim()); typed = "" }, enabled = typed.isNotBlank()) { Text(if (secret) "Save" else "Send") } },
    )
}

private fun copyCode(context: android.content.Context, code: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Code", code))
}

/** True when a failed turn says that the agent is not signed in (the bridges write "<agent> is not signed in. Tap Sign In."). */
internal fun needsSignIn(text: String) = text.contains("is not signed in", ignoreCase = true)
