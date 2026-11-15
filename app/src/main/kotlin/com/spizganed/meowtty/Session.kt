package com.spizganed.meowtty

import android.util.Base64
import android.view.View
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * The body of one session: the terminal or the chat, the login and question cards, the model pill and the message box.
 * The main screen and the bubble show the same body.
 */
@Composable
internal fun ColumnScope.SessionPane(
    meowttyd: Meowttyd, term: Term, launch: LaunchPrefs, current: Session?, wanted: String?, connected: Boolean, terminal: Boolean,
    usage: Usage?, chat: List<ChatItem>, snackbar: SnackbarHostState, onModel: () -> Unit, empty: @Composable BoxScope.() -> Unit,
    onAccounts: (() -> Unit)? = null,
    onTerminal: (() -> Unit)? = null,
    covered: Boolean = false,
) {
    val commands by meowttyd.commands.collectAsState()
    // The bubble shows this body too and has no other code that asks: each session asks meowttyd for its slash hints.
    LaunchedEffect(current?.name, current?.window, connected) { if (connected && current != null) meowttyd.send("commands") }
    // The draft and the attached files survive a rebuild of the activity (a rotation of the bubble, a font change).
    var draft by rememberSaveable { mutableStateOf("") }
    // A tap on a queued bubble takes the message back here (Meowttyd.takeBack).
    // A pane that a Glass screen covers ignores it: the Glass chat takes the message back.
    val hiddenPane by androidx.compose.runtime.rememberUpdatedState(covered)
    LaunchedEffect(meowttyd) { meowttyd.backToBox.collect { t -> if (!hiddenPane) draft = if (draft.isBlank()) t else "$draft\n$t" } }
    // A Stop that came before the turn ran gives the prompt back. Claude Code puts it in its input box;
    // the app moves the text from its bubble to its chat box, so the user can edit it there.
    val takenBack by meowttyd.takenBack.collectAsState()
    LaunchedEffect(takenBack) {
        val text = takenBack ?: return@LaunchedEffect
        // A text in the box stays: the taken-back prompt goes after it. Was: the prompt was lost.
        draft = if (draft.isBlank()) text else "$draft\n$text"
        meowttyd.restore(text)
        meowttyd.takenBack.value = null
    }
    // The shells that run in the background now. The footer of Claude Code gives the count, as the terminal shows it:
    // the chat keeps every background call, also the ones that ended. The newest calls are the ones that still run.
    val running = current?.shells ?: 0
    // Chat only names the shells that still run (by tool call id): the chip lists those, never a finished one.
    val shellIds = current?.shellTools.orEmpty()
    val shells = if (running == 0) emptyList() else chat.filterIsInstance<ChatItem.Tool>().filter {
        it.name == "Bash" && it.input["run_in_background"] == "true"
    }.let { all -> if (shellIds.isNotEmpty()) all.filter { it.id in shellIds } else all.takeLast(running) }
    var shellsOpen by remember { mutableStateOf(false) }
    val attachments = rememberSaveable(saver = listSaver(save = { it.toList() }, restore = { it.toMutableStateList() })) { mutableStateListOf<String>() }
    // An upload that meowttyd stored comes back as a path: it becomes a chip of the chat box.
    LaunchedEffect(meowttyd) { meowttyd.events.collect { if (it is Event.Uploaded && !hiddenPane) attachments.add(it.path) } }
    // Each session keeps its own draft and files: a switch stores the old ones and loads the ones of the new session.
    var draftOf by rememberSaveable { mutableStateOf(current?.name) }
    val stash = remember { mutableMapOf<String, Pair<String, List<String>>>() }
    if (draftOf != current?.name) {
        draftOf?.let { stash[it] = draft to attachments.toList() }
        val (d, a) = current?.name?.let { stash.remove(it) } ?: ("" to emptyList())
        draft = d
        attachments.clear()
        attachments.addAll(a)
        draftOf = current?.name
    }
    val voice by launch.voice.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    // Dictation with no dialog: the words go into the message box while the user speaks, after the text already there.
    val dictation = remember { Dictation(context) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { dictation.destroy() } }
    val listening by dictation.listening.collectAsState()
    val voiceLevel by dictation.level.collectAsState()
    fun listen() {
        val before = draft
        dictation.start({ text, _ -> draft = if (before.isBlank()) text else "$before $text" }) {
            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val askMic = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) listen() else android.widget.Toast.makeText(context, "Voice input needs the microphone permission.", android.widget.Toast.LENGTH_SHORT).show()
    }
    // The height of the shown terminal with the keyboard down. Under the chat the terminal keeps it: one size in both
    // views, so a switch does not resize tmux, and the input bar of Claude Code stays where it is.
    var termHeight by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val imeShown = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    Box(
        Modifier.weight(1f).fillMaxWidth().clipToBounds()
            .onSizeChanged { if (terminal && !imeShown && it.height > 0) termHeight = it.height },
    ) {
        if (wanted == null) {
            empty()
        } else {
            // The terminal stays laid out under the chat, so the session stays attached. Under the chat it has a
            // fixed height: the keyboard or the prompt card must not shrink tmux, or Claude Code cuts its dialogs.
            val screenHeight = LocalConfiguration.current.screenHeightDp
            val underHeight = with(androidx.compose.ui.platform.LocalDensity.current) { if (termHeight > 0) termHeight.toDp() else (screenHeight * 0.7f).dp }
            // INVISIBLE keeps the size for tmux but stops the drawing on each byte while the chat or a screen covers it.
            AndroidView(
                { term.hostView() },
                update = { it.visibility = if (terminal && !covered) View.VISIBLE else View.INVISIBLE },
                // The terminal keeps a dark ground in every theme: its default text is white.
                modifier = if (terminal) Modifier.fillMaxSize().background(LocalAppColors.current.terminal).padding(horizontal = Space.sm, vertical = Space.xs)
                else Modifier.align(Alignment.TopStart).fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
                    .requiredHeight(underHeight).padding(horizontal = Space.sm, vertical = Space.xs),
            )
            // A tab switch in Glass: the picture of the old terminal slides out, the live terminal slides in (TermSwitch).
            TermSwitchSlide(term, Modifier.fillMaxSize().padding(horizontal = Space.sm, vertical = Space.xs))
            if (terminal) TermSlider(meowttyd, term, Modifier.align(Alignment.CenterEnd))
            if (terminal) ZoomLock(term, Modifier.align(Alignment.TopEnd))
            if (terminal) TermFindBar(term, Modifier.align(Alignment.TopCenter))
            // The search belongs to the terminal on screen: a switch to the chat or another session ends it.
            LaunchedEffect(terminal, wanted) { if (term.finding.value) { term.finding.value = false; term.view.findClear() } }
            // The switch to the terminal: the chat sinks back while the terminal rolls down from the top, as an old
            // screen that warms up, with a glowing line at its lower edge. The switch back: the chat comes forward.
            val roll = remember { androidx.compose.animation.core.Animatable(if (terminal) 1f else 0f) }
            val reduced = Motion.reduced()
            LaunchedEffect(terminal) {
                if (!terminal) roll.snapTo(0f)
                else if (reduced) roll.snapTo(1f)
                else { roll.snapTo(0f); roll.animateTo(1f, tween(Motion.VIEW, easing = androidx.compose.animation.core.CubicBezierEasing(0.3f, 0.8f, 0.2f, 1f))) }
            }
            if (terminal && roll.value < 1f) {
                val glow = MaterialTheme.colorScheme.primary
                val ground = MaterialTheme.colorScheme.background
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                    val edge = size.height * roll.value
                    // Covers the part of the terminal that is not rolled down yet.
                    drawRect(ground, androidx.compose.ui.geometry.Offset(0f, edge), androidx.compose.ui.geometry.Size(size.width, size.height - edge))
                    val line = 3.dp.toPx()
                    drawRect(
                        androidx.compose.ui.graphics.Brush.verticalGradient(listOf(glow.copy(alpha = 0f), glow.copy(alpha = 0.9f * (1f - roll.value))), edge - 24.dp.toPx(), edge),
                        androidx.compose.ui.geometry.Offset(0f, edge - 24.dp.toPx()), androidx.compose.ui.geometry.Size(size.width, 24.dp.toPx()),
                    )
                    drawRect(glow.copy(alpha = 1f - roll.value), androidx.compose.ui.geometry.Offset(0f, edge - line / 2), androidx.compose.ui.geometry.Size(size.width, line))
                }
            }
            // The chat leaves the screen while the terminal shows. Its scroll place stays here, one for each session.
            val scroll = remember(current?.name) { ChatScroll() }
            androidx.compose.animation.AnimatedVisibility(
                !terminal,
                enter = fadeIn(tween(Motion.VIEW)) + androidx.compose.animation.scaleIn(tween(Motion.VIEW, easing = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0f, 0f, 1f)), 0.92f),
                exit = fadeOut(tween(Motion.VIEW / 2)) + androidx.compose.animation.scaleOut(tween(Motion.VIEW / 2), 0.92f),
            ) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    // One list for each session: the rows of the session before do not stay on screen.
                    androidx.compose.runtime.key(current?.name) {
                        ChatView(
                            meowttyd, chat, current?.busy == true, current?.path, meowttyd.localAi.stats.collectAsState().value,
                            current?.ready == true, meowttyd.working.collectAsState().value, scroll,
                        )
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    val login = current?.login
    AnimatedVisibility(login != null && !terminal, enter = fadeIn(tween(Motion.SMALL)), exit = fadeOut(tween(Motion.PRESS))) {
        login?.let { LoginCard(it, { meowttyd.send("back") }) { code -> meowttyd.send("send", "text" to code) } }
    }
    val prompt = current?.prompt
    AnimatedVisibility(prompt != null && !terminal, enter = fadeIn(tween(Motion.SMALL)), exit = fadeOut(tween(Motion.PRESS))) {
        prompt?.let {
            PromptCard(
                it, { i -> meowttyd.send("answer", "index" to i) },
                { answers -> meowttyd.send("answer", "index" to -1, "answers" to answers?.let { m -> org.json.JSONObject(m) }) },
                { i, text -> meowttyd.send("answer", "index" to i, "text" to text) },
                onTerminal,
            )
        }
    }
    val waiting = current?.waiting
    AnimatedVisibility(waiting != null && prompt == null && login == null && !terminal, enter = fadeIn(tween(Motion.SMALL)), exit = fadeOut(tween(Motion.PRESS))) {
        waiting?.let { WaitingCard(it, onTerminal) { meowttyd.send("report", "session" to current?.name) } }
    }
    // The keys row belongs to a shown terminal: the empty screen has none (a window with no session counts as terminal).
    // Only a fade: a height animation would resize the terminal on each frame, and tmux would redraw each time.
    AnimatedVisibility(terminal && wanted != null, enter = fadeIn(tween(Motion.SMALL)), exit = fadeOut(tween(Motion.PRESS))) {
        KeysRow(term, launch.keys.keys.collectAsState().value)
    }
    // OpenCode lists the models of the accounts that are connected: its sessions get a way to the accounts page.
    if (!terminal && current?.window == "opencode" && onAccounts != null) {
        androidx.compose.material3.TextButton(onAccounts, Modifier.padding(horizontal = Space.xs)) {
            androidx.compose.material3.Text("Accounts and models", fontSize = TextSize.small)
        }
    }
    AnimatedVisibility(!terminal && (usage?.model != null || current?.mode != null || shells.isNotEmpty()), enter = fadeIn(tween(Motion.SMALL)), exit = fadeOut(tween(Motion.PRESS))) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            usage?.takeIf { it.model != null }?.let { ModelPill(it) { onModel() } }
            current?.mode?.let { m -> ModeButton(m) { onModel() } }
            if (shells.isNotEmpty()) ShellPill(shells, Modifier.weight(1f, fill = false)) { shellsOpen = true }
        }
    }
    if (shellsOpen) ShellSheet(shells) { shellsOpen = false }
    // The terminal tab has no chat box: keys and typing go straight to the terminal.
    val busy = current?.busy == true || current?.ready != true
    if (!terminal && wanted != null) Composer(
        draft = draft,
        onDraft = { draft = it },
        commands = commands,
        attachments = attachments,
        meowttyd = meowttyd,
        suggestion = current?.suggestion,
        busy = busy,
        enabled = connected && wanted != null && (current?.ready == true),
        onUpload = { name, bytes ->
            meowttyd.send("upload", "name" to name, "data" to Base64.encodeToString(bytes, Base64.NO_WRAP))
        },
        onSend = {
            val text = (attachments.map { "@$it" } + draft).filter { it.isNotBlank() }.joinToString(" ")
            if (text.isNotBlank()) {
                // A message for a working agent waits in the queue: it shows as a chip, not as a sent bubble.
                // The early bubble shows no image: no tag, no picture. The picture shows in the transcript when it arrives.
                // An image with no words gets no early bubble: it would be empty.
                val shown = (attachments.filterNot { IMAGE_NAME.containsMatchIn(it) }.map { "@$it" } + draft)
                    .filter { it.isNotBlank() }.joinToString(" ")
                // The bubble shows at once, also while the agent works: the message waits in the queue chip, not in the chat.
                if (cleanPaste(shown).isNotBlank()) meowttyd.echo(shown)
                // meowttyd pastes each image alone first, so the agent attaches it as an image (as a dropped file).
                meowttyd.send("send", "text" to draft, "files" to org.json.JSONArray(attachments.toList()))
            }
            draft = ""
            attachments.clear()
        },
        onStop = { meowttyd.send("stop") },
        onVoice = if (voice) {
            {
                when {
                    listening -> dictation.stop()
                    !dictation.available -> android.widget.Toast.makeText(context, "No speech service on this phone", android.widget.Toast.LENGTH_SHORT).show()
                    androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED -> listen()
                    else -> askMic.launch(android.Manifest.permission.RECORD_AUDIO)
                }
            }
        } else null,
        listening = listening,
        voiceLevel = voiceLevel,
    )
}

/** The image files that meowttyd pastes as images (IMAGE_FILE in meowttyd/server.js). */
private val IMAGE_NAME = Regex("""\.(png|jpe?g|gif|webp)$""", RegexOption.IGNORE_CASE)

/** The zoom lock: a small chip that shows for 3 s after a pinch (also one that the lock ignored), and is gone the rest of the time. */
@Composable
private fun ZoomLock(term: Term, modifier: Modifier) {
    val locked by term.zoomLocked.collectAsState()
    val stamp by term.zoomStamp.collectAsState()
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(stamp) { if (stamp > 0) { shown = true; kotlinx.coroutines.delay(3000); shown = false } }
    androidx.compose.animation.AnimatedVisibility(shown, modifier.padding(Space.md), enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) {
        androidx.compose.material3.FilledTonalButton({ term.lockZoom(!locked) }, Modifier.heightIn(min = 48.dp)) {
            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Lock, null, Modifier.size(18.dp))
            Spacer(Modifier.width(Space.sm))
            androidx.compose.material3.Text(if (locked) "Zoom locked" else "Lock zoom")
        }
    }
}

/**
 * Ours: a switch between two terminal tabs (Glass). The old session's screen stays as a picture; the one terminal view shows the
 * new session at once. The picture slides out and the view slides in, with the spring of a chat switch: the bar stays.
 * Was: the terminal changed in one frame.
 */
object TermSwitch {
    var shot by androidx.compose.runtime.mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
    var forward = true
    var serial by androidx.compose.runtime.mutableIntStateOf(0)

    /** Takes the picture of [view] before the switch. [forward]: the new tab is to the right of the old one. */
    fun start(view: View, forward: Boolean) {
        if (view.width <= 0 || view.height <= 0 || view.visibility != View.VISIBLE) return
        val b = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(b))
        shot = b.asImageBitmap(); this.forward = forward; serial++
    }
}

@Composable
private fun TermSwitchSlide(term: Term, modifier: Modifier) {
    val slide = remember { androidx.compose.animation.core.Animatable(1f) }
    val reduced = Motion.reduced()
    val shot = TermSwitch.shot
    LaunchedEffect(TermSwitch.serial) {
        if (TermSwitch.shot == null) return@LaunchedEffect
        if (!reduced) { slide.snapTo(0f); slide.animateTo(1f, GlassMotion.reveal()) }
        term.view.translationX = 0f
        TermSwitch.shot = null
    }
    if (shot == null) return
    val sign = if (TermSwitch.forward) 1f else -1f
    // The live view moves in from the side of the new tab; the picture leaves to the other side.
    val at = slide.value // read here, so each frame of the slide composes again
    androidx.compose.runtime.SideEffect { term.view.translationX = (1f - at) * term.view.width * sign }
    androidx.compose.foundation.Image(
        shot, null, modifier.graphicsLayer { translationX = -slide.value * size.width * sign },
        contentScale = androidx.compose.ui.layout.ContentScale.FillBounds,
    )
}
