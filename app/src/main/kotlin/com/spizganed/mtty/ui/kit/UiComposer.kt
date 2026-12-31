package com.spizganed.mtty.ui.kit
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.layout.ime
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Code
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The message box of a chat that has no session yet: its picks, and what Send does ([start]). [ready]: it can start now. */
internal class ChatStart(
    val harness: String, val model: String, val effort: String?, val levels: List<String>, val mode: String?, val modes: List<AgentMode>, val ready: Boolean, val start: () -> Unit,
    /** Sets the permission mode of new chats of this agent. */
    val setMode: (String) -> Unit,
    /** The folder of the new chat, for `@` file autocomplete. */
    val cwd: String? = null,
    /** The harness that the chat starts with (a Claude Code account is one): its slash commands. */
    val commandsOf: String = harness,
)

/**
 * The composer of [UiChat]: attachment chips, slash-command autocomplete, and the message box with `+`, model pill,
 * dictation, and send / stop.
 */
@Composable
internal fun UiComposer(
    mttyd: Mttyd,
    state: SessionScreenState,
    session: Session?,
    working: Working?,
    commands: List<Command>,
    usage: Usage?,
    models: Map<String, Models>,
    dictation: Dictation,
    p: UiTokens.Palette,
    onOpenModel: () -> Unit,
    onOpenImage: (String) -> Unit,
    onSent: () -> Unit,
    /** Runs before a send with the text and the files; it calls `send` to go on (the cold-cache warning of [UiChat] can hold it). */
    beforeSend: (text: String, files: List<String>, send: () -> Unit) -> Unit = { _, _, send -> send() },
    /** A new chat: Send starts it. Null: the box of an open chat. */
    fresh: ChatStart? = null,
    /** Starts voice mode. Null: this box has none (a new chat, a shell). */
    onVoice: (() -> Unit)? = null,
) {
    val window = fresh?.harness ?: session?.window
    // A new chat has no session: it asks for the commands of its agent. The empty session keeps the chat of before out.
    val connected by mttyd.connected.collectAsState()
    LaunchedEffect(fresh?.commandsOf, connected) { fresh?.let { mttyd.send("commands", "harness" to it.commandsOf, "session" to "") } }
    val asked by mttyd.commands.collectAsState()
    val commands = if (fresh != null) asked else commands
    var draft by state::draft
    val attachments = state.attachments
    // Stop shows at once that it was heard: some agents need seconds to end their turn.
    var stopping by remember(state) { mutableStateOf(false) }
    val turn = session?.busy == true
    LaunchedEffect(stopping, turn) { if (!turn) stopping = false else if (stopping) { kotlinx.coroutines.delay(STOPPING_MS); stopping = false } }
    // A Stop ends the subagents of the agent itself. The delegates are programs of their own: ask.
    var stopAsk by remember(state) { mutableStateOf(false) }
    // Counted, not [stopping]: Claude Code ends its turn before the question comes.
    var stops by remember(state) { mutableStateOf(0) }
    LaunchedEffect(stops) { if (stops > 0) { kotlinx.coroutines.delay(STOP_ASK_MS); stopAsk = mttyd.delegates.value.any { !it.done } } }
    val runs by mttyd.delegates.collectAsState()
    val left = runs.filter { !it.done }
    LaunchedEffect(left.isEmpty()) { if (left.isEmpty()) stopAsk = false }
    if (stopAsk && left.isNotEmpty()) StopSubagentsDialog(left, onStop = { left.forEach { mttyd.stopSubagent(it.id) }; stopAsk = false }) { stopAsk = false }
    val context = androidx.compose.ui.platform.LocalContext.current
    // The slash hints and the models come from SessionLinkEffects (the window asks on connect; the link keeps a request while it is down).
    // Uploads and taken-back messages reach the draft through SessionInputEffects (one collector for each window).
    // The picker takes many files: each becomes an attachment chip. mttyd pastes an image as an image.
    val pick = rememberAttachPicker(mttyd, uploadTo(state.name)) { state.uploading = maxOf(0, state.uploading + it) }
    // Voice input (Settings, Voice): a microphone button in the box. Dictation with no dialog: the words go into the box while
    // the user speaks, after the text already there.
    val composerPrefs = remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
    val micOn = rememberPref(composerPrefs, LaunchPrefs.VOICE) { it.getBoolean(LaunchPrefs.VOICE, true) }
    val voiceModeOn = rememberPref(composerPrefs, LaunchPrefs.VOICE_MODE) { it.getBoolean(LaunchPrefs.VOICE_MODE, true) }
    val listening by dictation.listening.collectAsState()
    val hears by dictation.ready.collectAsState()
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(hears) { if (hears) Haptic.confirm(view) }
    val voiceLevel by dictation.level.collectAsState()
    fun listen() {
        val box = DictatedText(draft)
        session?.let { Stt.hints = voiceHints(mttyd, it.name) }
        dictation.start({ words, done -> draft = box.put(draft, words, done) }) {
            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val askMic = rememberPermissionAsk(android.Manifest.permission.RECORD_AUDIO) { ok ->
        if (ok) listen() else android.widget.Toast.makeText(context, "Voice input needs the microphone permission.", android.widget.Toast.LENGTH_SHORT).show()
    }
    // The model and the effort of the chat, first in the row: a tap opens the dialog on the model. The pill is icon first
    // (ModelAgentPill): the agent mark, the short name and the effort mark. No level set: no mark.
    val modelLabel = fresh?.model ?: session?.window?.takeIf { it != "shell" }?.let { w -> usage?.model?.let(::modelName) ?: agentName(w) }
    Column(verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        // Attachments: one chip each; the cross removes it.
        UiReveal(attachments.isNotEmpty()) { UiAttachmentChips(attachments.toList(), mttyd, onOpenImage) { attachments.remove(it) } }
        PastedKeyBar(state)
        // Slash commands: vertical glass list that narrows as you type.
        val matching = if (draft.startsWith("/") && ' ' !in draft) commands.filter { it.name.startsWith(draft.drop(1), true) } else emptyList()
        AnimatedVisibility(matching.isNotEmpty(), enter = fadeIn(UiMotion.fade()), exit = fadeOut(UiMotion.fade())) {
            androidx.compose.foundation.lazy.LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 210.dp).glass(),
            ) {
                items(matching.size) { i ->
                    val c = matching[i]
                    if (i > 0) Box(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin).height(UiTokens.hairline).background(p.separator))
                    Row(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { draft = "/${c.name} " }
                            .padding(horizontal = UiTokens.margin, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            "/${c.name}",
                            style = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                            color = p.accentText,
                            maxLines = 1,
                        )
                        if (c.description.isNotBlank()) Text(
                            c.description,
                            Modifier.weight(1f),
                            style = UiTokens.caption1,
                            color = p.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        // "@" and an agent: that agent helps with the message. Under them, files of the project matching the typed text.
        val agents by mttyd.agentSetup.agents.collectAsState()
        val typed = draft.substringAfterLast(' ').substringAfterLast('\n')
        val atMode = typed.startsWith("@") && window != SHELL
        val helpers = if (atMode) agents.filter { it.installed && it.id in HELPER_AGENTS && it.id != window && it.name.replace(" ", "").startsWith(typed.drop(1), true) } else emptyList()
        val branchInfo by mttyd.branchInfo.collectAsState()
        val lastProject = remember(composerPrefs) { LaunchPrefs(composerPrefs).lastProject }
        val projectCwd = fresh?.cwd ?: session?.path ?: if (fresh != null) branchInfo?.path ?: lastProject else null
        val atQuery = if (atMode) typed.drop(1) else null
        LaunchedEffect(projectCwd, atQuery) {
            if (projectCwd.isNullOrBlank() || atQuery == null) return@LaunchedEffect
            if (atQuery.isNotEmpty()) kotlinx.coroutines.delay(80L)
            mttyd.findProjectFiles(projectCwd, atQuery)
        }
        val foundFiles by mttyd.projectFiles.collectAsState()
        val matchedFiles = remember(atMode, atQuery, projectCwd, foundFiles) {
            if (!atMode || atQuery == null || projectCwd.isNullOrBlank()) emptyList()
            else {
                val pf = foundFiles?.takeIf { it.cwd == projectCwd } ?: return@remember emptyList()
                if (pf.query == atQuery) pf.files else filterProjectFiles(pf.files, atQuery)
            }
        }
        AnimatedVisibility(helpers.isNotEmpty(), enter = fadeIn(UiMotion.fade()), exit = fadeOut(UiMotion.fade())) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                helpers.forEach { a ->
                    Row(
                        Modifier.pressScale(UiMotion.PRESS_PILL).pillLine().clickable { draft = draft.dropLast(typed.length) + "@${a.name.replace(" ", "")} " }
                            .heightIn(min = UiTokens.chip).padding(horizontal = UiTokens.gap),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AgentMark(a.id, p.label, 16.dp)
                        Text(a.name, style = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
                    }
                }
            }
        }
        AnimatedVisibility(matchedFiles.isNotEmpty(), enter = fadeIn(UiMotion.fade()), exit = fadeOut(UiMotion.fade())) {
            androidx.compose.foundation.lazy.LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 210.dp).glass(),
            ) {
                items(matchedFiles.size) { i ->
                    val rel = matchedFiles[i]
                    val fileName = rel.substringAfterLast('/')
                    val dir = rel.substringBeforeLast('/', "")
                    if (i > 0) Box(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin).height(UiTokens.hairline).background(p.separator))
                    Row(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { draft = replaceAtToken(draft, rel) }
                            .padding(horizontal = UiTokens.margin, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            fileName,
                            style = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = p.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (dir.isNotEmpty()) Text(
                            dir,
                            Modifier.weight(1f),
                            style = UiTokens.caption1,
                            color = p.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        // The message box, after the Claude app: one glass card, always two rows: the field on top, and a row under it with +, the
        // model pill (model, effort, permission mode) and the buttons.
        val busy = working != null || session?.busy == true
        val sendShown = draft.isNotBlank() || attachments.isNotEmpty() || busy
        val focusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
        FocusFollowsKeyboard()
        val spots = LocalDialogSpots.current
        Column(Modifier.fillMaxWidth().onGloballyPositioned { spots?.box = it.positionInRoot().y }.glass().padding(COMPOSER_PAD)) {
            Box(
                Modifier.fillMaxWidth().heightIn(min = 44.dp)
                    .clickable(remember { MutableInteractionSource() }, null) { focusRequester.requestFocus() }
                    .padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (draft.isEmpty()) Text(if (session?.external == true) OUTSIDE_LABEL else if (fresh != null) "Ask an agent…" else if (commands.isNotEmpty()) "Type / for commands" else "Message…", style = UiTokens.body, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // Text that does not come from the keyboard (a picked command or helper, dictation, a message taken back): the cursor goes after it.
                // One field for each chat: a late write of the keyboard must not land in the chat that opens next.
                androidx.compose.runtime.key(state) {
                var field by remember { mutableStateOf(TextFieldValue(draft, TextRange(draft.length))) }
                val shown = if (field.text == draft) field else TextFieldValue(draft, TextRange(draft.length))
                val fluid = rememberFluidText()
                val scroll = rememberScrollState()
                // Without the focus the field does not follow its cursor: the new words of a long dictation would be out of sight.
                LaunchedEffect(listening) { if (listening) androidx.compose.runtime.snapshotFlow { scroll.maxValue }.collectLatest { scroll.animateScrollTo(it) } }
                // The field has its full height, and this box scrolls it: so the place of the cursor in the text is its place on screen too.
                Box(Modifier.fillMaxWidth().animateContentSize(UiMotion.drawerClose(), Alignment.BottomStart).heightIn(max = with(LocalDensity.current) { UiTokens.body.lineHeight.toDp() } * MAX_LINES).verticalScroll(scroll)) {
                    BasicTextField(
                        // A key in a paste is found before the draft with it can be saved ([KeepDraft]).
                        shown, { field = it; if (it.text != draft) { state.pasted = state.pasted.filter { k -> k.secret in it.text } + com.spizganed.mtty.keys.pastedKeys(draft, it.text); draft = it.text } },
                        Modifier.fillMaxWidth().focusRequester(focusRequester).semantics { contentDescription = "Message" }.fluidText(fluid, shown.selection, p.accent),
                        textStyle = UiTokens.body.copy(color = p.label), cursorBrush = SolidColor(if (fluid == null) p.accent else Color.Transparent),
                        onTextLayout = { fluid?.laidOut(it) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                    )
                }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
            UiAttachButton(pick, busy = state.uploading > 0) { if (commands.isNotEmpty()) UiMenuItem("Commands", Icons.Rounded.Code) { it(); draft = "/"; focusRequester.requestFocus() } }
            // The model pill sits at the start of the free room, so a long model name ends in "…" only when the row is full.
            Box(Modifier.weight(1f)) { androidx.compose.animation.AnimatedVisibility(
                modelLabel != null,
                enter = fadeIn(UiMotion.fade()) + scaleIn(UiMotion.settle(), initialScale = 0.9f), exit = fadeOut(UiMotion.fade()),
            ) {
                ModelAgentPill(
                    harness = window, name = modelLabel.orEmpty(), effort = if (fresh != null) fresh.effort else usage?.effort,
                    label = "Model and agent", maxWidth = Dp.Infinity, onClick = onOpenModel,
                )
            } }
            // The permission mode shield sits on the right side of the agent/model pill and opens permissions directly.
            val modes = if (fresh != null) fresh.modes else session?.modes.orEmpty()
            // The pick shows at once: an agent that takes a mode only at its start starts again first, which takes seconds.
            var pickedMode by remember(state) { mutableStateOf<String?>(null) }
            LaunchedEffect(pickedMode, session?.mode) {
                if (pickedMode == session?.mode) pickedMode = null else if (pickedMode != null) { kotlinx.coroutines.delay(MODE_WAIT_MS); pickedMode = null }
            }
            // An error of mttyd: the agent refused it.
            LaunchedEffect(Unit) { mttyd.events.collect { if (it is Event.Failed) pickedMode = null } }
            modes.firstOrNull { it.id == (if (fresh != null) fresh.mode else pickedMode ?: session?.mode) }?.let { m ->
                var modeMenu by remember { mutableStateOf(false) }
                Box {
                    ComposerButton("Permission mode: ${m.name}", { modeMenu = true }) {
                        Icon(modeIcon(m.kind), null, Modifier.size(20.dp), tint = modeHue(m.kind).ink())
                    }
                    UiDropdownMenu(modeMenu, { modeMenu = false }, offset = androidx.compose.ui.unit.DpOffset(0.dp, ATTACH_LIFT)) {
                        modes.forEach { o ->
                            val ink = modeHue(o.kind).ink()
                            UiMenuItem(o.name, modeIcon(o.kind), tint = ink, trailing = if (o == m) ({ Icon(androidx.compose.material.icons.Icons.Rounded.Check, "In use", Modifier.size(20.dp), tint = ink) }) else null) {
                                modeMenu = false
                                if (o != m) { if (fresh != null) fresh.setMode(o.id) else { pickedMode = o.id; mttyd.send("mode", "mode" to o.id) } }
                            }
                        }
                    }
                }
            }
            if (micOn) Box(
                Modifier.pressScale().size(UiTokens.composerButton).clip(Corners.pill).clickable(role = Role.Button, enabled = fresh != null || session?.ready == true) {
                    when {
                        listening -> dictation.stop()
                        !dictation.available -> android.widget.Toast.makeText(context, "No speech service on this phone", android.widget.Toast.LENGTH_SHORT).show()
                        androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED -> listen()
                        else -> askMic()
                    }
                }.semantics { contentDescription = if (listening && !hears) "Getting ready, stop" else if (listening) "Stop listening" else "Dictate" },
                contentAlignment = Alignment.Center,
            ) {
                // While it listens: an accent disc behind the mic that grows with the voice.
                val pulse by androidx.compose.animation.core.animateFloatAsState(if (listening && hears) 0.7f + 0.5f * voiceLevel else 0f, UiMotion.fade(), label = "voice")
                if (listening) Box(Modifier.size(UiTokens.composerButton).graphicsLayer { scaleX = pulse; scaleY = pulse; alpha = if (pulse > 0f) 1f else 0f }.clip(CircleShape).background(p.accent.copy(alpha = 0.25f)))
                if (listening && !hears) UiSpinner() else Icon(UiIcons.Mic, null, Modifier.size(20.dp), tint = if (listening) p.accent else p.secondary)
            }
            if (voiceModeOn && onVoice != null) AnimatedVisibility(
                draft.isBlank() && attachments.isEmpty(),
                enter = scaleIn(UiMotion.settle(), initialScale = 0.6f) + fadeIn(UiMotion.fade()) + androidx.compose.animation.expandHorizontally(UiMotion.settle()),
                exit = scaleOut(UiMotion.fade(), targetScale = 0.6f) + fadeOut(UiMotion.fade()) + androidx.compose.animation.shrinkHorizontally(UiMotion.settle()),
            ) {
                Box(
                    Modifier.pressScale().size(UiTokens.composerButton).clip(Corners.pill).clickable(role = Role.Button, onClick = onVoice)
                        .semantics { contentDescription = "Voice mode" },
                    contentAlignment = Alignment.Center,
                ) { Icon(UiIcons.Voice, null, Modifier.size(20.dp), tint = p.accent) }
            }
            AnimatedVisibility(
                sendShown,
                enter = scaleIn(UiMotion.settle(), initialScale = 0.6f) + fadeIn(UiMotion.fade()) + androidx.compose.animation.expandHorizontally(UiMotion.settle()),
                exit = scaleOut(UiMotion.fade(), targetScale = 0.6f) + fadeOut(UiMotion.fade()) + androidx.compose.animation.shrinkHorizontally(UiMotion.settle()),
            ) {
                // While the agent works and the box is empty the button stops the turn (a square); with text it sends.
                val stop = draft.isBlank() && attachments.isEmpty() && busy
                // A pasted key waits for the answer of the user ([PastedKeyBar]): it must not reach the chat by a fast tap.
                val sendable = state.uploading == 0 && fresh?.ready != false && state.undecided.isEmpty()
                Box(
                    // Bare icons: the box has the outline. The square of Stop is big, to be found at once.
                    Modifier.pressScale().size(UiTokens.composerButton).clip(Corners.pill)
                        .clickable(enabled = stop || sendable, role = Role.Button) {
                            if (stop) { stopping = true; stops++; mttyd.send("stop") }
                            else if (fresh != null) { dictation.destroy(); fresh.start() }
                            else {
                                // A message for a working agent waits in the queue; otherwise the bubble shows at once, with its
                                // pictures in it (the user asked): the image items of the transcript take their place later.
                                beforeSend(draft.trim(), attachments.toList()) {
                                    val shown = (listOf(draft.trim()) + attachments.filterNot { GLASS_IMAGE.containsMatchIn(it) }.map { "@$it" }).filter { it.isNotBlank() }.joinToString(" ")
                                    onSent()
                                    mttyd.sendMessage(draft.trim(), attachments.toList(), shown, attachments.filter { GLASS_IMAGE.containsMatchIn(it) })
                                    dictation.destroy() // a late result would put the sent words back into the box
                                    draft = ""; attachments.clear()
                                }
                            }
                        }.semantics { contentDescription = if (stop && stopping) "Stopping" else if (stop) "Stop" else "Send" },
                    contentAlignment = Alignment.Center,
                ) {
                    androidx.compose.animation.Crossfade(stop, animationSpec = UiMotion.fade(), label = "sendStop") { isStop ->
                        if (isStop && stopping) UiSpinner() else if (isStop) Icon(Icons.Rounded.Stop, null, Modifier.size(UiTokens.stopIcon), tint = buttonInk(ButtonKind.Danger))
                        else Icon(Icons.Rounded.ArrowUpward, null, Modifier.size(20.dp), tint = buttonInk(ButtonKind.Agent, sendable))
                    }
                }
            }
            }
        }
    }
}

/** Ours: how long a picked permission mode shows with no answer of the agent. */
private const val MODE_WAIT_MS = 20_000L

/** Ours: how long Stop shows that it works when the turn goes on (a queued message can start the next one). */
private const val STOPPING_MS = 15_000L

/** Ours: a delegate that waits in a command of the agent ends with the Stop: a moment for it before the question. */
private const val STOP_ASK_MS = 600L

@Composable
private fun StopSubagentsDialog(runs: List<DelegateRun>, onStop: () -> Unit, onDismiss: () -> Unit) = UiAlert(
    onDismiss = onDismiss,
    title = { Text(if (runs.size == 1) "Stop the subagent too?" else "Stop ${runs.size} subagents too?") },
    text = { Text(runs.joinToString("\n") { r -> listOf(agentName(r.harness), r.role).filter { it.isNotBlank() }.joinToString(" · ") }) },
    confirm = { UiAlertButton("Stop", destructive = true, onClick = onStop) },
    dismiss = { UiAlertButton("Keep Working", onClick = onDismiss) },
)

/**
 * The pickers of a message box: the system file list, the photo picker and the camera. Each takes many files (the camera one); each goes to mttyd as `upload` (tagged [to]) and comes back as
 * `uploaded` with its path. mttyd pastes an image as an image. [onPending] counts the files on their way: +n at the pick,
 * -1 for a file that could not be read. The `uploaded` reply ends the rest.
 */
@Composable
internal fun rememberAttachPicker(mttyd: Mttyd, to: String? = null, onPending: (Int) -> Unit = {}): AttachPick {
    // The app, not the screen: a pick of many files goes on when the user leaves the chat.
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext as App
    val pending by androidx.compose.runtime.rememberUpdatedState(onPending)
    fun attach(uris: List<Uri>) {
        if (uris.isEmpty()) return
        pending(uris.size)
        // Uploads run off the main thread. Images <= 20 MB are optimized first; all other files stream directly up to 512 MB.
        context.scope.launch {
            for (uri in uris) {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        var file = "file"
                        var size = -1L
                        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                            if (c.moveToFirst()) {
                                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                if (nameIdx >= 0 && !c.isNull(nameIdx)) file = c.getString(nameIdx) ?: "file"
                                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                            }
                        }
                        if (size > STREAM_UPLOAD_MAX) return@runCatching false
                        val mime = context.contentResolver.getType(uri)
                        val isImage = GLASS_IMAGE.containsMatchIn(file) || mime?.startsWith("image/") == true
                        // Size -1: the provider does not name it. The read is bounded, so try it as an image.
                        if (isImage && size <= UPLOAD_MAX) {
                            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBounded(UPLOAD_MAX + 1) }
                            if (bytes == null) false
                            else if (bytes.size > UPLOAD_MAX) mttyd.uploadStream(file, to, size) { context.contentResolver.openInputStream(uri) }
                            else {
                                val (optName, optBytes) = optimizedAttachment(file, bytes)
                                mttyd.uploadStream(optName, to, optBytes.size.toLong()) { optBytes.inputStream() }
                            }
                        } else {
                            mttyd.uploadStream(file, to, size) { context.contentResolver.openInputStream(uri) }
                        }
                    }.getOrDefault(false)
                }
                if (!ok) {
                    pending(-1)
                    android.widget.Toast.makeText(context, "Could not attach file (512 MB max).", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { attach(it) }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { attach(it) }
    // The camera app writes into our cache. The path is saved: Android can stop mtty while the camera is in front.
    var shot by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> shot?.let { if (ok) attach(listOf(Uri.parse(it))) }; shot = null }
    val latest by androidx.compose.runtime.rememberUpdatedState(::attach)
    fun shoot() {
        // Emptied before each photo, so the cache holds one at most.
        val dir = java.io.File(context.cacheDir, "camera").apply { deleteRecursively(); mkdirs() }
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.share", java.io.File(dir, "photo-${System.currentTimeMillis()}.jpg"))
        shot = uri.toString()
        runCatching { camera.launch(uri) }.onFailure { android.widget.Toast.makeText(context, "No camera app on this phone", android.widget.Toast.LENGTH_SHORT).show() }
    }
    // The QR scanner declares the camera permission: then Android wants it for the camera app too.
    val askCamera = rememberPermissionAsk(android.Manifest.permission.CAMERA) { if (it) shoot() }
    return remember(files, photos, camera) {
        AttachPick(
            files = { files.launch(arrayOf("*/*")) },
            photos = { photos.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
            camera = askCamera,
            attach = { latest(it) },
        )
    }
}

/** The chips of the files attached to a message box: an image as a thumbnail, another file as a pill. The X removes it. */
@Composable
internal fun UiAttachmentChips(paths: List<String>, mttyd: Mttyd, onOpenImage: ((String) -> Unit)?, onRemove: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        paths.forEach { path ->
            if (GLASS_IMAGE.containsMatchIn(path)) { UiAttachedImage(path, mttyd, onOpenImage?.let { open -> { open(path) } }) { onRemove(path) }; return@forEach }
            // mttyd adds 6 hex digits before the name so uploads do not collide. The user sees the name only.
            val fileName = path.substringAfterLast('/').replace(UPLOAD_PREFIX, "")
            UiPickPill(fileName, "Remove $fileName", trailing = UiIcons.Close) { onRemove(path) }
        }
    }
}

/** An image in the composer: a small square thumbnail. A tap opens it ([onOpen]; null: no viewer here); the X removes it. */
@Composable
private fun UiAttachedImage(path: String, mttyd: Mttyd, onOpen: (() -> Unit)?, onRemove: () -> Unit) {
    val p = uiPalette()
    // The picture is asked from mttyd (rememberPic): nothing else loads a draft image, so it stayed Loading (a blank square).
    val pic = rememberPic(mttyd, path)
    Box(Modifier.padding(top = 6.dp, end = 6.dp)) {
        Box(Modifier.size(56.dp).clip(Corners.row).background(p.label.copy(alpha = 0.12f)).then(if (onOpen != null) Modifier.clickable(role = Role.Button, onClickLabel = "Open image", onClick = onOpen) else Modifier)) {
            if (pic is Pic.Ready) androidx.compose.foundation.Image(pic.bitmap, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        }
        Box(
            Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-6).dp).size(22.dp).clip(CircleShape).background(p.content)
                .clickable(role = Role.Button, onClickLabel = "Remove image", onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) { Icon(UiIcons.Close, "Remove image", Modifier.size(12.dp), tint = p.label) }
    }
}

/** From the + to the top of a message box with one line in its field. */
private val ATTACH_LIFT = 60.dp

/** The space between the edge of the message box and what is in it. */
internal val COMPOSER_PAD = 10.dp

/** A small button in a message box: an icon with no fill. */
@Composable
internal fun ComposerButton(label: String, onClick: () -> Unit, enabled: Boolean = true, content: @Composable () -> Unit) {
    Box(
        Modifier.pressScale().size(UiTokens.composerButton).clip(Corners.pill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** The color of a permission mode by its [AgentMode.kind], from careful to free. */
internal fun modeHue(kind: String) = when (kind) {
    "full" -> Hue.Red
    "edits" -> Hue.Amber
    "plan" -> Hue.Violet
    "auto" -> Hue.Green
    else -> Hue.Blue
}

/** The mark of a permission mode by its [AgentMode.kind]. */
internal fun modeIcon(kind: String) = when (kind) {
    "full" -> UiIcons.Free
    "edits" -> UiIcons.Pen
    "plan" -> UiIcons.Plan
    "ask", "read" -> UiIcons.Ask
    else -> UiIcons.Guard
}

/**
 * The + of a message box: a menu over the button with Camera, Photos and Files, then the [more] items of the caller after a line.
 * [busy]: files on their way; the button spins and takes no tap.
 */
@Composable
internal fun UiAttachButton(pick: AttachPick, enabled: Boolean = true, busy: Boolean = false, more: (@Composable androidx.compose.foundation.layout.ColumnScope.(close: () -> Unit) -> Unit)? = null) {
    val p = uiPalette()
    var open by remember { mutableStateOf(false) }
    Box {
        ComposerButton(if (busy) "Attaching files" else "Attach", { open = true }, enabled && !busy) {
            if (busy) WorkingSpinner(18) else Icon(Icons.Rounded.Add, null, Modifier.size(UiTokens.barIcon), tint = p.secondary)
        }
        // The offset lifts the menu over the field, so it stands on the message box.
        UiDropdownMenu(open, { open = false }, offset = androidx.compose.ui.unit.DpOffset(0.dp, ATTACH_LIFT)) {
            UiMenuItem("Camera", Icons.Rounded.PhotoCamera) { open = false; pick.camera() }
            UiMenuItem("Photos", Icons.Rounded.Image) { open = false; pick.photos() }
            UiMenuItem("Files", Icons.Rounded.UploadFile) { open = false; pick.files() }
            more?.invoke(this) { open = false }
        }
    }
}

/** The ways to attach something to a message ([rememberAttachPicker]). */
internal class AttachPick(val files: () -> Unit, val photos: () -> Unit, val camera: () -> Unit, val attach: (List<Uri>) -> Unit)

/** Reads at most [max] bytes (readNBytes needs Android 13). */
internal fun java.io.InputStream.readBounded(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (out.size() < max) {
        val n = read(buf, 0, minOf(buf.size, max - out.size())).takeIf { it >= 0 } ?: break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** The largest image that is buffered in memory for resize/compression before upload. */
private const val UPLOAD_MAX = 20 * 1024 * 1024

/** The largest file that mttyd takes over streaming HTTP `/upload`. */
private const val STREAM_UPLOAD_MAX = 512L * 1024 * 1024

/** The prefix that mttyd puts before an uploaded file name (mttyd `chat/mod.rs`, `upload`). */
private val UPLOAD_PREFIX = Regex("^[0-9a-f]{6}-")

/** The agents that `mtty-delegate` can run as a helper. */
private val HELPER_AGENTS = setOf("claude", "codex", "opencode", "antigravity", "pi", "pimono", "hermes")

/** Ours: a change of the keyboard (another language, voice input) hides it for a moment: that is no close. */
private const val KEYBOARD_GONE_MS = 250L

/**
 * The user closed the keyboard: the field gives its focus up. A field that keeps it opens the keyboard again each time its window comes
 * back, so each switch between two bubbles did. A window that only went to the back keeps the focus.
 */
@Composable
private fun FocusFollowsKeyboard() {
    val ime = androidx.compose.foundation.layout.WindowInsets.ime
    val density = androidx.compose.ui.platform.LocalDensity.current
    val window = androidx.compose.ui.platform.LocalWindowInfo.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(ime, density) {
        var shown = false
        androidx.compose.runtime.snapshotFlow { ime.getBottom(density) > 0 }.collectLatest { up ->
            if (up) shown = true
            else if (shown) { kotlinx.coroutines.delay(KEYBOARD_GONE_MS); if (window.isWindowFocused) { shown = false; focus.clearFocus() } }
        }
    }
}

/** Ours: the message box grows up to this many lines, then it scrolls. */
private const val MAX_LINES = 6
