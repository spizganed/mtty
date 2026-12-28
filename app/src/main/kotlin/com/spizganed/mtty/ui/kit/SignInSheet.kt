package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * One step of a sign-in, the same for every agent. [Link]: a page to open, with the device [code] to type there, and a [field]
 * for a code that the page gives back (Claude Code, Codex). [Key]: an agent with no sign-in takes an API key ([name] is its env var).
 */
internal sealed interface SignInStep {
    data object Starting : SignInStep
    data class Link(val url: String, val code: String?, val field: String? = null, val secret: Boolean = false) : SignInStep
    data class Key(val name: String, val error: String? = null, val saving: Boolean = false) : SignInStep
    data object Done : SignInStep
    data class Failed(val text: String) : SignInStep
}

/**
 * The sign-in sheet: a [UiSheet] (grabber, two detents, swipe down to close) in a window of its own; its content scrolls. The agent mark
 * and the title stay at the top; only the step card changes, with a cross fade. The keyboard pushes the sheet up.
 */
@Composable
internal fun SignInSheet(
    visible: Boolean, agent: String, title: String, step: SignInStep,
    onOpen: (SignInStep.Link) -> Unit, onSend: (String) -> Unit, onRetry: () -> Unit, onDismiss: () -> Unit,
    extra: (@Composable () -> Unit)? = null,
) {
    val p = uiPaletteOf()
    // Its own window: the sheet shows over any screen, also from inside a scrolling page. The window stays until the exit
    // animation of the sheet has run.
    var open by remember { mutableStateOf(false) }
    var keep by remember { mutableStateOf(false) }
    val reduced = Motion.off()
    LaunchedEffect(visible) {
        if (visible) { keep = true; open = true }
        else { open = false; delay(if (reduced) 0L else Motion.SCREEN.toLong()); keep = false }
    }
    if (!visible && !keep) return
    androidx.compose.ui.window.Dialog(onDismiss, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.setDimAmount(0f)
    UiSheet(open, onDismiss = onDismiss) { _ ->
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin).padding(bottom = UiTokens.margin),
            verticalArrangement = Arrangement.spacedBy(UiTokens.gap),
        ) {
            // The header: the mark of the agent, the title, and one line that says what happens now.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                val brand = brandOfHarness(agent)
                if (hasBrandIcon(brand)) BrandIcon(brand!!, p.label, 36.dp) else Icon(Icons.AutoMirrored.Rounded.Login, null, Modifier.size(36.dp), tint = p.label)
                Column(Modifier.weight(1f)) {
                    Text(title, style = UiTokens.headline, color = p.label)
                    Text(statusLine(step), style = UiTokens.footnote, color = p.secondary)
                }
            }
            val fadeSpec = UiMotion.fade<Float>(Motion.SCREEN)
            AnimatedContent(step, transitionSpec = { fadeIn(fadeSpec) togetherWith fadeOut(fadeSpec) }, contentKey = { it::class }, label = "signInStep") { s ->
                Column(verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) { StepBody(s, p, onOpen, onSend, onRetry) }
            }
            extra?.invoke()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiTokens.gap, androidx.compose.ui.Alignment.End)) {
                UiButton(if (step is SignInStep.Done) "Close" else "Cancel", onClick = onDismiss)
            }
        }
    }
    }
}

/** The line under the title: what the user does now. */
private fun statusLine(step: SignInStep) = when (step) {
    SignInStep.Starting -> "Starting sign-in"
    is SignInStep.Link -> if (step.code != null) "Open the page and enter the code" else "Open the page and sign in"
    is SignInStep.Key -> "This agent uses an API key"
    SignInStep.Done -> "Signed in on this phone"
    is SignInStep.Failed -> "Sign-in stopped"
}

@Composable
private fun StepBody(s: SignInStep, p: UiTokens.Palette, onOpen: (SignInStep.Link) -> Unit, onSend: (String) -> Unit, onRetry: () -> Unit) {
    val context = LocalContext.current
    when (s) {
        SignInStep.Starting -> Row(Modifier.fillMaxWidth().padding(vertical = Space.md), horizontalArrangement = Arrangement.Center) { WorkingSpinner() }
        is SignInStep.Link -> {
            // The device code, large, so the user can read it on the page. A tap copies it; Open copies it too.
            s.code?.let { code ->
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(UiTokens.fieldRadius)).background(trayColor())
                        .clickable(onClickLabel = "Copy code") { copyText(context, code) }.padding(vertical = Space.md),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(code, style = UiTokens.title2.copy(fontFamily = FontFamily.Monospace, letterSpacing = 2.sp), color = p.label, textAlign = TextAlign.Center)
                    Text("Tap to copy", style = UiTokens.caption1, color = p.secondary)
                }
            }
            UiButton("Open Sign-In", Modifier.fillMaxWidth(), icon = Icons.AutoMirrored.Rounded.OpenInNew, prominent = true) { onOpen(s) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                WorkingSpinner(14)
                Text("Waiting for browser sign-in.", style = UiTokens.footnote, color = p.secondary)
            }
            s.field?.let { SignInField(it, s.secret, onSend) }
        }
        is SignInStep.Key -> {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                Icon(Icons.Rounded.Key, null, Modifier.size(18.dp), tint = p.secondary)
                Text(s.name, style = UiTokens.footnote.copy(fontFamily = FontFamily.Monospace), color = p.secondary)
            }
            if (s.saving) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { WorkingSpinner() } else SignInField("API key", true, onSend)
            s.error?.let { Text(it, style = UiTokens.footnote, color = MaterialTheme.colorScheme.error) }
            Text("Stored in your Linux system, readable only by you.", style = UiTokens.footnote, color = p.secondary)
        }
        SignInStep.Done -> Column(Modifier.fillMaxWidth().padding(vertical = Space.md), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.CheckCircle, null, Modifier.size(48.dp), tint = p.green)
            Text("Signed In", style = UiTokens.headline, color = p.label)
        }
        is SignInStep.Failed -> {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                Text(s.text, style = UiTokens.subhead, color = p.label)
            }
            UiButton("Try Again", Modifier.fillMaxWidth(), icon = Icons.Rounded.Refresh, prominent = true, onClick = onRetry)
        }
    }
}

/**
 * The sign-in of an agent: an API key uses this sheet, while a browser or CLI login opens a terminal window (`agent-login-start`).
 * [target] and [action]: an OpenCode service, and "login" or "logout".
 */
@Composable
internal fun AgentSignInSheet(
    mttyd: Mttyd, visible: Boolean, id: String, name: String, keyName: String? = null, title: String = if (keyName != null) "API Key for $name" else "Sign In to $name",
    target: String? = null, action: String? = null, /** Before the terminal opens, where no [LocalSessionNav] shows it (a bubble). */ onStart: () -> Unit = {}, onDone: () -> Unit = {}, onDismiss: () -> Unit, extra: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val nav = LocalSessionNav.current
    val out = action == "logout"
    var started by remember(visible, id, target) { mutableStateOf(false) }
    val all by mttyd.agentSetup.login.collectAsState()
    val keyResult by mttyd.agentSetup.keyResult.collectAsState()
    var keySent by remember(visible, id) { mutableStateOf(false) }
    // mttyd answers a sign-in or a key that it cannot start with a plain error: the sheet says it and stops its spinner.
    var failed by remember(visible, id, target) { mutableStateOf<String?>(null) }
    LaunchedEffect(visible, id, target) { if (visible) mttyd.events.collect { if (it is Event.Failed) failed = it.error } }
    fun start() {
        started = false
        failed = null
        if (nav != null) nav.openNew { mttyd.agentSetup.startLogin(id, target, action) }
        else { onStart(); mttyd.agentSetup.startLogin(id, target, action) }
        started = true
    }
    LaunchedEffect(visible, id, target) { if (visible && keyName == null) start() }
    LaunchedEffect(visible, all, started) {
        if (visible && started && keyName == null && all?.id == id && all?.kind == "terminal") {
            onDone()
            onDismiss()
        }
    }
    val step: SignInStep = when {
        keyName != null -> when {
            keySent && keyResult?.first == true -> SignInStep.Done
            keySent && keyResult == null && failed == null -> SignInStep.Key(keyName, saving = true)
            else -> SignInStep.Key(keyName, error = (keyResult?.second ?: failed).takeIf { keySent })
        }
        else -> failed?.let { SignInStep.Failed(it) } ?: SignInStep.Starting
    }
    LaunchedEffect(step) {
        if (step == SignInStep.Done) { onDone(); delay(Motion.SIGNED_IN_MS); onDismiss() }
    }
    SignInSheet(
        visible, id, if (out) "Sign Out of $name" else title, step,
        onOpen = { l -> l.code?.let { copyText(context, it) }; openLink(context, l.url) },
        onSend = { if (keyName != null) { failed = null; keySent = true; mttyd.agentSetup.saveKey(id, it) } },
        onRetry = { keySent = false; start() },
        onDismiss = onDismiss,
        extra = extra,
    )
}

/**
 * The sign-in that a chat shows: the Claude Code login screen of a terminal window, or the sign-in of an ACP agent over ACP
 * ([login] of the session). Its text goes into the window; the sheet closes when mttyd no longer sends a login.
 */
@Composable
internal fun ChatSignInSheet(mttyd: Mttyd, session: Session?) {
    val context = LocalContext.current
    val login = session?.login
    var dismissed by remember(login?.url) { mutableStateOf(false) }
    val step = login?.url?.let { SignInStep.Link(it, login.shown, when { login.key -> "API key"; login.code -> "Code from the page"; else -> null }, login.key) }
    SignInSheet(
        step != null && !dismissed, session?.window.orEmpty(), login?.title ?: "Sign In", step ?: SignInStep.Starting,
        onOpen = { l -> l.code?.let { copyText(context, it) }; openLink(context, l.url) },
        onSend = { mttyd.send("send", "text" to it) }, onRetry = {},
        onDismiss = { dismissed = true },
    )
}

/** A field with a Send button: a key ([secret]), or the code of a page. */
@Composable
internal fun SignInField(placeholder: String, secret: Boolean, onSend: (String) -> Unit) {
    // A key stays out of the saved state of the activity, and the keyboard does not learn it.
    val kept = rememberSaveable { mutableStateOf("") }
    val hidden = remember { mutableStateOf("") }
    var typed by if (secret) hidden else kept
    UiField(
        typed, { typed = it }, Modifier.fillMaxWidth(),
        placeholder = { Text(placeholder) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = if (secret) androidx.compose.foundation.text.KeyboardOptions(autoCorrectEnabled = false, keyboardType = androidx.compose.ui.text.input.KeyboardType.Password) else androidx.compose.foundation.text.KeyboardOptions.Default,
        trailingIcon = { UiButton(if (secret) "Save" else "Send", prominent = true, enabled = typed.isNotBlank()) { onSend(typed.trim()); typed = "" } },
    )
}

private fun copyText(context: android.content.Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Code", text))
}

/** True when a failed turn says that the agent is not signed in: the words of the bridges, of DeepSeek and of Claude Code. */
internal fun needsSignIn(text: String) = NO_SIGN_IN.containsMatchIn(text)
private val NO_SIGN_IN = Regex("is not signed in|not logged in|run /login|has no key|invalid api key|failed to authenticate|authentication_(error|failed)|oauth token (has expired|revoked)", RegexOption.IGNORE_CASE)
