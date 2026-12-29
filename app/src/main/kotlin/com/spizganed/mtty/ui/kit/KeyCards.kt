package com.spizganed.mtty.ui.kit

import android.app.Activity
import android.app.KeyguardManager
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.spizganed.mtty.App
import com.spizganed.mtty.Notify
import com.spizganed.mtty.keys.KeyAsk
import com.spizganed.mtty.keys.KeyError
import com.spizganed.mtty.keys.KeyKinds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun keyAskTitle(a: KeyAsk) = if (a.form != null) "Key needed: ${a.name}" else if (a.sign) "Sign with ${a.name}?" else "Use ${a.name}?"

/** Who asks and why, in the words of the program. "Says": nothing proves them. */
internal fun keyAskWords(a: KeyAsk) = listOf(if (a.from.isBlank()) "A program in Linux" else "Says it is from ${a.from}", a.why).filter { it.isNotBlank() }.joinToString("\n")

/** The questions of agents for a key: those of the chat [session], or all of them (null). */
@Composable
internal fun KeyCards(session: String?) {
    val desk = (LocalContext.current.applicationContext as App).keys
    val asks by desk.asks.collectAsState()
    asks.filter { session == null || it.session == session }.forEach { a -> key(a) { KeyCard(a) } }
}

@Composable
private fun KeyCard(a: KeyAsk) {
    val p = uiPaletteOf()
    val context = LocalContext.current
    val desk = (context.applicationContext as App).keys
    val unlock = rememberScreenLock()
    // In memory only: a new activity asks again.
    val form = remember { a.form?.let(::KeyForm) }
    // The card can land under a finger that types: its buttons wait half a second.
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(ARM_MS); armed = true }
    LifecycleResumeEffect(a) { a.seen = true; Notify.keyDone(context, a); onPauseOrDispose {} }
    Column(
        Modifier.fillMaxWidth().glass(Corners.row).padding(UiTokens.margin),
        verticalArrangement = Arrangement.spacedBy(UiTokens.gap),
    ) {
        val service = a.form?.service
            ?: if (a.sign) KeyKinds.SSH
            else desk.vault.keys.value.firstOrNull { it.name == a.name || it.name == a.name.substringBefore(", ") }?.service ?: KeyKinds.OTHER
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            KeyMark(service)
            Text(keyAskTitle(a), Modifier.weight(1f), style = UiTokens.headline, color = p.label)
            a.staysInMtty?.let { stays ->
                val tint = if (stays) p.green else p.accent
                Row(
                    Modifier.clip(Corners.pill).background(p.control).padding(horizontal = Space.sm, vertical = Space.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.xs),
                ) {
                    Icon(if (stays) UiIcons.Lock else UiIcons.Warning, null, Modifier.size(12.dp), tint = tint)
                    Text(if (stays) "Stays in mtty" else "Given to command", style = UiTokens.caption1, color = tint)
                }
            }
        }
        Text(keyAskWords(a), style = UiTokens.footnote, color = p.secondary)
        a.command?.let { c ->
            Text(c, Modifier.fillMaxWidth().heightIn(max = UiTokens.voiceWave).clip(Corners.small).background(trayColor()).verticalScroll(rememberScrollState()).padding(UiTokens.gap), style = UiTokens.footnote.copy(fontFamily = FontFamily.Monospace), color = p.label)
        }
        if (form != null) Column(Modifier.heightIn(max = UiTokens.menuTitle).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
            form.fields.forEach { f -> KeyFieldInput(f, { f.text = it }, onFile = f::take) }
        }
        val full = form != null && form.fields.any { it.full }
        fun give(keep: Boolean) { if (armed && form != null) desk.give(a, form.draft(), keep) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
            if (form == null) {
                UiButton("No", Modifier.weight(1f)) { if (armed) desk.refuse(a) }
                UiButton("Allow", Modifier.weight(1f), prominent = true) { if (armed) unlock(keyAskTitle(a)) { desk.allow(a) } }
            } else {
                UiButton("Only Now", Modifier.weight(1f), enabled = full) { give(false) }
                UiButton("Keep in mtty", Modifier.weight(1f), prominent = true, enabled = full) { give(true) }
            }
        }
        if (form != null) UiButton("No", Modifier.fillMaxWidth()) { if (armed) desk.refuse(a) }
    }
}

private const val ARM_MS = 500L

/** A field for a secret: masked, no word of it goes to the keyboard's memory, and no screenshot shows it. */
@Composable
internal fun SecretField(value: String, label: String, lines: Boolean = false, onChange: (String) -> Unit) {
    SecureWindow()
    UiField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = !lines, maxLines = if (lines) 4 else 1, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
    )
}

private val secured = java.util.WeakHashMap<Window, Int>()

/** While it is composed, no screenshot, no recording and no picture in the list of recent apps shows this window. */
@Composable
internal fun SecureWindow() {
    val view = LocalView.current
    DisposableEffect(view) {
        // Not in mtty dev: a hidden test screen (pp) takes no taps while a window is secure.
        if (com.spizganed.mtty.devApp) return@DisposableEffect onDispose { }
        val window = (view.parent as? DialogWindowProvider)?.window ?: generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()?.window
        if (window != null) { secured.merge(window, 1, Int::plus); window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        onDispose {
            if (window != null && secured.merge(window, -1, Int::plus) == 0) { secured.remove(window); window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        }
    }
}

/** Runs an action after the screen lock of the phone. A phone with no lock runs it at once. */
@Composable
internal fun rememberScreenLock(): (title: String, go: () -> Unit) -> Unit {
    val context = LocalContext.current
    var waits by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val go = waits
        waits = null
        if (r.resultCode == Activity.RESULT_OK) go?.invoke()
    }
    return { title, go ->
        // The one way that works from Android 9 on, with the finger, the face and the PIN.
        @Suppress("DEPRECATION")
        val lock = (context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).createConfirmDeviceCredentialIntent(title, null)
        if (lock == null) go() else { waits = go; ask.launch(lock) }
    }
}

/** Over the message box: a pasted text looks like a key. Until the user picks, the draft with it is not saved ([KeepDraft]). */
@Composable
internal fun PastedKeyBar(state: SessionScreenState) {
    val p = uiPaletteOf()
    val app = LocalContext.current.applicationContext as App
    var menu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    fun keepOut(inMtty: Boolean) {
        menu = false
        val keys = state.undecided
        busy = true
        app.scope.launch {
            try {
                val words = withContext(Dispatchers.IO) { app.keys.takeOut(keys, inMtty) }
                state.draft = words.fold(state.draft) { text, (secret, word) -> text.replace(secret, word) }
                state.pasted -= keys.toSet()
                val clip = app.getSystemService(ClipboardManager::class.java)
                val held = clip.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text ?: ""
                if (keys.any { it.secret in held }) clip.clearPrimaryClip()
            } catch (e: KeyError) {
                Toast.makeText(app, e.message, Toast.LENGTH_LONG).show()
            } finally { busy = false }
        }
    }
    UiReveal(state.undecided.isNotEmpty()) {
        Row(
            Modifier.fillMaxWidth().glass(Corners.row).padding(start = UiTokens.margin, end = UiTokens.gap),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap),
        ) {
            Text("Looks like a key", Modifier.weight(1f), style = UiTokens.subhead, color = p.label)
            UiButton("Leave", small = true, enabled = !busy) { state.pasted = emptyList() }
            Box {
                UiButton("Keep Out of Chat", small = true, prominent = true, enabled = !busy) { menu = true }
                UiDropdownMenu(menu, { menu = false }) {
                    UiMenuItem("Only Now", UiIcons.Clock) { keepOut(false) }
                    UiMenuItem("Keep in mtty", UiIcons.Lock) { keepOut(true) }
                }
            }
        }
    }
}
